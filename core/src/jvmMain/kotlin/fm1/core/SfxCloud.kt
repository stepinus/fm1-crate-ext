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

/**
 * Real HTTP through the app's URL policy: https only (http only for local/private hosts).
 *
 * Redirects are followed by hand, at most [MAX_REDIRECTS] hops: every hop must pass
 * [UrlPolicy.redirectAllowed] (no https -> http downgrade, no leaving the allowed hosts), 307/308
 * keep the method and body, 301/302/303 continue as GET without a body, and `Authorization` is
 * dropped whenever the scheme/host/port changes so a key never leaks to a foreign origin.
 */
object DefaultSfxTransport : SfxTransport {
    const val MAX_REDIRECTS = 3
    private const val UA = "FM-1-Crate (+https://github.com/toonvank/fm1-crate)"

    private fun origin(url: String): Triple<String, String, Int>? {
        val u = runCatching { URI(url) }.getOrNull() ?: return null
        val host = u.host?.lowercase() ?: return null
        return Triple(u.scheme?.lowercase().orEmpty(), host, u.port)
    }

    override suspend fun request(
        method: String,
        url: String,
        headers: Map<String, String>,
        body: String?,
        maxBytes: Long,
        timeoutMs: Int,
    ): SfxHttpReply {
        var curUrl = url
        var curMethod = method
        var curBody = body
        var curHeaders = headers
        var hops = 0
        while (true) {
            require(UrlPolicy.allowed(curUrl)) { "Ссылка заблокирована политикой URL: $curUrl" }
            val c = URL(curUrl).openConnection() as HttpURLConnection
            var code: Int
            var nextUrl: String? = null
            var keepMethod = false
            try {
                c.connectTimeout = minOf(timeoutMs, 30_000)
                c.readTimeout = timeoutMs
                c.instanceFollowRedirects = false
                c.setRequestProperty("User-Agent", UA)
                for ((k, v) in curHeaders) c.setRequestProperty(k, v)
                if (curMethod == "POST") {
                    c.requestMethod = "POST"
                    c.doOutput = true
                    c.outputStream.use { it.write((curBody ?: "").toByteArray(Charsets.UTF_8)) }
                } else {
                    c.requestMethod = curMethod
                }
                code = c.responseCode
                if (code in 300..399 && code != 304) {
                    val loc = c.getHeaderField("Location")
                    if (!loc.isNullOrBlank()) {
                        nextUrl = runCatching { URI(curUrl).resolve(loc).toString() }.getOrNull()
                            ?: throw IllegalStateException("DefaultSfxTransport: неверный редирект ($loc)")
                        keepMethod = code == 307 || code == 308
                    }
                }
                if (nextUrl == null) {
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
                }
            } finally {
                c.disconnect()
            }
            // Follow a redirect hop.
            val next = nextUrl!!
            if (hops >= MAX_REDIRECTS) {
                throw IllegalStateException("DefaultSfxTransport: слишком много редиректов (больше $MAX_REDIRECTS)")
            }
            if (!UrlPolicy.redirectAllowed(curUrl, next)) {
                throw IllegalStateException("DefaultSfxTransport: редирект заблокирован политикой URL: $next")
            }
            hops++
            if (origin(curUrl) != origin(next)) {
                curHeaders = curHeaders.filterKeys { !it.equals("Authorization", ignoreCase = true) }
            }
            if (!keepMethod) {
                curMethod = "GET"
                curBody = null
                curHeaders = curHeaders.filterKeys {
                    !it.equals("Content-Type", ignoreCase = true) && !it.equals("Content-Length", ignoreCase = true)
                }
            }
            curUrl = next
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
        private fun isPrivateIpv4(host: String): Boolean {
            val m = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""").matchEntire(host) ?: return false
            val o = m.groupValues.drop(1).map { it.toInt() }
            if (o.any { it > 255 }) return false
            return o[0] == 10 || o[0] == 127 ||
                (o[0] == 192 && o[1] == 168) ||
                (o[0] == 172 && o[1] in 16..31)
        }

        /** sa3.cpp allows https anywhere; plain http only for localhost and the private LAN (RFC1918). */
        fun validateSa3Base(url: String): String? {
            if (url.isBlank()) return "не задан base URL sa3cpp (по умолчанию ${Sa3Defaults.BASE_SA3CPP})"
            val u = runCatching { URI(url) }.getOrNull() ?: return "неверный base URL sa3cpp"
            val host = u.host?.lowercase() ?: return "неверный base URL sa3cpp"
            val scheme = u.scheme?.lowercase()
            return when {
                scheme == "https" -> null
                scheme == "http" && (host == "localhost" || host == "10.0.2.2" ||
                    host.endsWith(".lan") || host.endsWith(".local") || isPrivateIpv4(host)) -> null
                scheme == "http" -> "sa3cpp: http разрешён только для localhost и приватной сети (10/8, 172.16/12, 192.168/16), используй https"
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