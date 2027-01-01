package fm1.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.Base64

/** One cloud SFX request. [durationSec] is in SECONDS (never a `seconds` field on the wire). */
data class SfxRequest(
    val prompt: String,
    val durationSec: Float = 1.0f,
    val steps: Int = 8,
    val seed: Long = 0,
    val cfgScale: Double = 1.0,
    val sampler: String = "auto",
)

/** Result of a cloud SFX backend: WAV bytes (base64 `audio_data` or downloaded `audio.url`) + seed used. */
data class SfxResult(
    val ok: Boolean,
    val wav: ByteArray? = null,
    val seed: Long? = null,
    val provider: String = "",
    val error: String? = null,
)

/** A cloud SFX backend (sa3.cpp self-host or fal.ai stable-audio-3/small/sfx). Keys/URLs never in errors. */
interface SfxBackend {
    val name: String
    suspend fun generate(request: SfxRequest): SfxResult
}

/** Raw HTTP reply for the injectable transport used by mock tests. */
data class SfxHttpReply(val code: Int, val body: ByteArray) {
    fun text(): String = body.toString(Charsets.UTF_8)
}

interface SfxTransport {
    suspend fun request(
        method: String,
        url: String,
        headers: Map<String, String>,
        body: String?,
        maxBytes: Long,
        timeoutMs: Int,
    ): SfxHttpReply
}

/** Real HTTP through the app's checked URL policy: https only (http only for local/private hosts). */
object DefaultSfxTransport : SfxTransport {
    override suspend fun request(
        method: String,
        url: String,
        headers: Map<String, String>,
        body: String?,
        maxBytes: Long,
        timeoutMs: Int,
    ): SfxHttpReply {
        require(UrlPolicy.allowed(url)) { "Ссылка заблокирована политикой URL: $url" }
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = minOf(timeoutMs, 30_000)
            c.readTimeout = timeoutMs
            c.instanceFollowRedirects = false
            c.setRequestProperty("User-Agent", "FM-1-Crate (+https://github.com/toonvank/fm1-crate)")
            for ((k, v) in headers) c.setRequestProperty(k, v)
            if (method == "POST") {
                c.requestMethod = "POST"
                c.doOutput = true
                c.outputStream.use { it.write((body ?: "").toByteArray(Charsets.UTF_8)) }
            } else {
                c.requestMethod = method
            }
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else (c.errorStream ?: c.inputStream)
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            if (stream != null) stream.use { ins ->
                while (out.size() < maxBytes) {
                    val r = ins.read(buf, 0, minOf(buf.size.toLong(), maxBytes - out.size()).toInt())
                    if (r < 0) break
                    out.write(buf, 0, r)
                }
            }
            return SfxHttpReply(code, out.toByteArray())
        } finally {
            c.disconnect()
        }
    }
}

/** Shared JSON/HTTP helpers for the cloud SFX backends. */
internal object SfxHttp {
    val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    const val MAX_JSON_BYTES = 8L * 1024 * 1024
    const val MAX_AUDIO_BYTES = 32L * 1024 * 1024

    fun sanitize(text: String, secret: String?): String {
        var out = text
        if (!secret.isNullOrBlank()) out = out.replace(secret, "***")
        return out.replace(Regex("[\\r\\n]+"), " ").take(300)
    }

    suspend fun with429(
        transport: SfxTransport,
        method: String,
        url: String,
        headers: Map<String, String>,
        body: String?,
        maxBytes: Long,
        timeoutMs: Int,
        retryDelayMs: Long,
        secret: String? = null,
    ): SfxHttpReply {
        var attempts = 0
        while (true) {
            val reply = try {
                transport.request(method, url, headers, body, maxBytes, timeoutMs)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                throw IllegalStateException(sanitize(e.message ?: e::class.simpleName ?: "сетевая ошибка", secret))
            }
            if (reply.code == 429 && attempts < 2) {
                attempts++
                if (retryDelayMs > 0) delay(retryDelayMs * attempts)
                continue
            }
            return reply
        }
    }

    fun httpError(code: Int, body: String, secret: String? = null): String = when (code) {
        401, 403 -> "API-ключ не принят или не задан (HTTP $code). Проверь ключ/доступ в Settings → Assistant → Stable Audio 3 (облако)."
        429 -> "Слишком много запросов (HTTP 429): лимит сервиса, повтори позже."
        else -> "сервер вернул HTTP $code: ${sanitize(body, secret)}"
    }

    fun parseObject(text: String): JsonObject? =
        runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
}

/** sa3.cpp local/self-host server (`small-sfx`, GGUF): async job API, `duration` in SECONDS. */
class Sa3CppBackend(
    baseUrl: String = Sa3Defaults.BASE_SA3CPP,
    private val timeoutMs: Int = Sa3Defaults.TIMEOUT_MS,
    private val transport: SfxTransport = DefaultSfxTransport,
    private val pollIntervalMs: Long = 500,
    private val retryDelayMs: Long = 300,
    private val now: () -> Long = System::currentTimeMillis,
) : SfxBackend {
    override val name: String = "sa3cpp"
    private val base: String = baseUrl.trim().trimEnd('/')

    override suspend fun generate(request: SfxRequest): SfxResult {
        val err = validateSa3Base(base)
        if (err != null) return SfxResult(ok = false, provider = name, error = err)
        val prompt = request.prompt.trim()
        if (prompt.isEmpty()) return SfxResult(ok = false, provider = name, error = "пустой prompt")
        val body = buildJsonObject {
            put("prompt", prompt)
            put("duration", request.durationSec.toDouble())
            put("steps", request.steps)
            put("seed", if (request.seed < 0) -1L else request.seed)
            put("cfg_scale", request.cfgScale)
            put("sampler", request.sampler)
        }.toString()
        return try {
            val post = SfxHttp.with429(transport, "POST", "$base/generate", mapOf("Content-Type" to "application/json", "Accept" to "application/json"), body, SfxHttp.MAX_JSON_BYTES, timeoutMs, retryDelayMs)
            if (post.code !in 200..299) return SfxResult(ok = false, provider = name, error = SfxHttp.httpError(post.code, post.text()))
            val root = SfxHttp.parseObject(post.text())
            val sid = root?.get("session_id")?.jsonPrimitive?.contentOrNull
            if (sid.isNullOrBlank()) {
                val why = root?.get("error")?.jsonPrimitive?.contentOrNull ?: root?.get("message")?.jsonPrimitive?.contentOrNull
                return SfxResult(ok = false, provider = name, error = "sa3cpp не вернул session_id${why?.let { ": ${it.take(200)}" } ?: ""}")
            }
            val deadline = now() + timeoutMs
            while (true) {
                val poll = SfxHttp.with429(transport, "GET", "$base/poll_status/$sid?consume=1", mapOf("Accept" to "application/json"), null, SfxHttp.MAX_JSON_BYTES, timeoutMs, retryDelayMs)
                if (poll.code !in 200..299) return SfxResult(ok = false, provider = name, error = SfxHttp.httpError(poll.code, poll.text()))
                val p = SfxHttp.parseObject(poll.text())
                    ?: return SfxResult(ok = false, provider = name, error = "sa3cpp вернул не JSON")
                val status = p["status"]?.jsonPrimitive?.contentOrNull?.lowercase() ?: ""
                when (status) {
                    "completed" -> {
                        val b64 = p["audio_data"]?.jsonPrimitive?.contentOrNull
                            ?: return SfxResult(ok = false, provider = name, error = "sa3cpp: completed без audio_data")
                        val wav = try {
                            Base64.getDecoder().decode(b64)
                        } catch (e: Throwable) {
                            return SfxResult(ok = false, provider = name, error = "sa3cpp: audio_data не base64")
                        }
                        if (wav.isEmpty() || wav.size > SfxHttp.MAX_AUDIO_BYTES) {
                            return SfxResult(ok = false, provider = name, error = "sa3cpp: пустой или слишком большой WAV")
                        }
                        val seed = (p["meta"] as? JsonObject)?.get("seed")?.jsonPrimitive?.contentOrNull?.toLongOrNull()
                        return SfxResult(ok = true, wav = wav, seed = seed, provider = name)
                    }
                    "failed" -> {
                        val why = p["error"]?.jsonPrimitive?.contentOrNull ?: p["message"]?.jsonPrimitive?.contentOrNull ?: "generation failed"
                        return SfxResult(ok = false, provider = name, error = "sa3cpp: генерация не удалась: ${why.take(200)}")
                    }
                    else -> {
                        if (now() >= deadline) {
                            return SfxResult(ok = false, provider = name, error = "sa3cpp: таймаут ожидания (${timeoutMs / 1000} с), последний статус '${status.ifBlank { "?" }}'")
                        }
                        if (pollIntervalMs > 0) delay(pollIntervalMs)
                    }
                }
            }
            throw IllegalStateException("unreachable")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            SfxResult(ok = false, provider = name, error = "sa3cpp: ${SfxHttp.sanitize(e.message ?: e::class.simpleName ?: "ошибка", null)}")
        }
    }

    companion object {
        /** sa3.cpp allows https anywhere; plain http only for local/emulator hosts. */
        fun validateSa3Base(url: String): String? {
            if (url.isBlank()) return "не задан base URL sa3cpp (по умолчанию ${Sa3Defaults.BASE_SA3CPP})"
            val u = runCatching { URI(url) }.getOrNull() ?: return "неверный base URL sa3cpp"
            val host = u.host?.lowercase() ?: return "неверный base URL sa3cpp"
            val scheme = u.scheme?.lowercase()
            return when {
                scheme == "https" -> null
                scheme == "http" && (host == "localhost" || host == "127.0.0.1" || host == "10.0.2.2") -> null
                scheme == "http" -> "sa3cpp: http разрешён только для localhost/127.0.0.1/10.0.2.2, используй https"
                else -> "sa3cpp: base URL должен быть https (или http для локального сервера)"
            }
        }
    }
}

/** fal.ai queue API for `fal-ai/stable-audio-3/small/sfx/text-to-audio` (small-sfx, 459M). */
class FalBackend(
    baseUrl: String = Sa3Defaults.BASE_FAL,
    modelPath: String = Sa3Defaults.FAL_MODEL_PATH,
    private val apiKey: String,
    private val timeoutMs: Int = Sa3Defaults.TIMEOUT_MS,
    private val transport: SfxTransport = DefaultSfxTransport,
    private val pollIntervalMs: Long = 500,
    private val retryDelayMs: Long = 300,
    private val now: () -> Long = System::currentTimeMillis,
) : SfxBackend {
    override val name: String = "fal"
    private val base: String = baseUrl.trim().trimEnd('/')
    private val path: String = modelPath.trim().trimStart('/')

    override suspend fun generate(request: SfxRequest): SfxResult {
        val err = validateFalBase(base)
        if (err != null) return SfxResult(ok = false, provider = name, error = err)
        if (apiKey.isBlank()) return SfxResult(ok = false, provider = name, error = "не задан API-ключ fal: Settings → Assistant → Stable Audio 3 (облако)")
        if (path.isEmpty()) return SfxResult(ok = false, provider = name, error = "не задан путь модели fal (${Sa3Defaults.FAL_MODEL_PATH})")
        val prompt = request.prompt.trim()
        if (prompt.isEmpty()) return SfxResult(ok = false, provider = name, error = "пустой prompt")
        val duration = request.durationSec.coerceIn(1f, 10f).toDouble()
        val body = buildJsonObject {
            put("prompt", prompt)
            put("duration", duration)
            put("num_inference_steps", request.steps.coerceIn(1, 100))
            if (request.seed >= 0) put("seed", request.seed) else put("seed", JsonNull)
            put("output_format", "wav")
            put("negative_prompt", "")
            put("guidance_scale", 1)
            put("bitrate", "192k")
            put("enable_safety_checker", true)
            put("enable_prompt_expansion", false)
            put("sync_mode", false)
        }.toString()
        val headers = mapOf(
            "Authorization" to "Key $apiKey",
            "Content-Type" to "application/json",
            "Accept" to "application/json",
        )
        return try {
            val post = SfxHttp.with429(transport, "POST", "$base/$path", headers, body, SfxHttp.MAX_JSON_BYTES, timeoutMs, retryDelayMs, apiKey)
            if (post.code !in 200..299) return SfxResult(ok = false, provider = name, error = SfxHttp.httpError(post.code, post.text(), apiKey))
            val root = SfxHttp.parseObject(post.text())
                ?: return SfxResult(ok = false, provider = name, error = "fal вернул не JSON")
            val statusUrl = root["status_url"]?.jsonPrimitive?.contentOrNull
                ?: return SfxResult(ok = false, provider = name, error = "fal не вернул status_url")
            val responseUrl = root["response_url"]?.jsonPrimitive?.contentOrNull
                ?: return SfxResult(ok = false, provider = name, error = "fal не вернул response_url")
            val auth = mapOf("Authorization" to "Key $apiKey", "Accept" to "application/json")
            val deadline = now() + timeoutMs
            while (true) {
                val poll = SfxHttp.with429(transport, "GET", statusUrl, auth, null, SfxHttp.MAX_JSON_BYTES, timeoutMs, retryDelayMs, apiKey)
                if (poll.code == 401 || poll.code == 403) return SfxResult(ok = false, provider = name, error = SfxHttp.httpError(poll.code, poll.text(), apiKey))
                if (poll.code != 200 && poll.code != 202) {
                    return SfxResult(ok = false, provider = name, error = SfxHttp.httpError(poll.code, poll.text(), apiKey))
                }
                val p = SfxHttp.parseObject(poll.text())
                val status = p?.get("status")?.jsonPrimitive?.contentOrNull?.uppercase() ?: ""
                when {
                    status == "COMPLETED" || (poll.code == 200 && status.isEmpty()) -> break
                    status == "IN_QUEUE" || status == "IN_PROGRESS" || poll.code == 202 -> {
                        if (now() >= deadline) {
                            return SfxResult(ok = false, provider = name, error = "fal: таймаут ожидания (${timeoutMs / 1000} с), статус '${status.ifBlank { "?" }}'")
                        }
                        if (pollIntervalMs > 0) delay(pollIntervalMs)
                    }
                    else -> {
                        if (now() >= deadline) {
                            return SfxResult(ok = false, provider = name, error = "fal: таймаут/неизвестный статус '${status.ifBlank { "?" }}'")
                        }
                        if (pollIntervalMs > 0) delay(pollIntervalMs)
                    }
                }
            }
            val resp = SfxHttp.with429(transport, "GET", responseUrl, auth, null, SfxHttp.MAX_JSON_BYTES, timeoutMs, retryDelayMs, apiKey)
            if (resp.code !in 200..299) return SfxResult(ok = false, provider = name, error = SfxHttp.httpError(resp.code, resp.text(), apiKey))
            val out = SfxHttp.parseObject(resp.text())
                ?: return SfxResult(ok = false, provider = name, error = "fal вернул не JSON в response_url")
            val audioUrl = ((out["audio"] as? JsonObject)?.get("url"))?.jsonPrimitive?.contentOrNull
                ?: return SfxResult(ok = false, provider = name, error = "fal ответ без audio.url")
            val dl = SfxHttp.with429(transport, "GET", audioUrl, emptyMap(), null, SfxHttp.MAX_AUDIO_BYTES, timeoutMs, retryDelayMs, apiKey)
            if (dl.code !in 200..299) return SfxResult(ok = false, provider = name, error = SfxHttp.httpError(dl.code, dl.text(), apiKey))
            if (dl.body.isEmpty() || dl.body.size > SfxHttp.MAX_AUDIO_BYTES) {
                return SfxResult(ok = false, provider = name, error = "fal: пустой или слишком большой аудиофайл")
            }
            val seed = out["seed"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()
            SfxResult(ok = true, wav = dl.body, seed = seed, provider = name)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            SfxResult(ok = false, provider = name, error = "fal: ${SfxHttp.sanitize(e.message ?: e::class.simpleName ?: "ошибка", apiKey)}")
        }
    }

    companion object {
        fun validateFalBase(url: String): String? {
            if (url.isBlank()) return "не задан base URL fal (по умолчанию ${Sa3Defaults.BASE_FAL})"
            val u = runCatching { URI(url) }.getOrNull() ?: return "неверный base URL fal"
            if (!u.scheme.equals("https", ignoreCase = true)) return "fal: base URL должен быть https"
            if (u.host.isNullOrBlank()) return "неверный base URL fal"
            return null
        }
    }
}