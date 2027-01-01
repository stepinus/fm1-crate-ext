package fm1.core

import ai.koog.agents.core.tools.ToolArgs
import ai.koog.agents.core.tools.annotations.LLMDescription
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.File
import java.io.RandomAccessFile
import java.util.Base64
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Where the assistant audio tool gets its model/credentials and the two WAV directories it may read.
 * [model] is the dedicated `Assistant audio model` setting: blank means "not configured" (the tool
 * never falls back to the chat model, so it cannot silently send audio to a text-only model).
 */
data class AudioAnalysisConfig(
    val model: String = "",
    val endpoint: String = Tutor.DEFAULT_ENDPOINT,
    val apiKey: String = "",
    val inbox: File? = null,
    val recordings: File? = null,
)

/** One HTTP POST for the audio analysis request; injectable so tests stay offline. */
typealias AudioPost = (url: String, body: String, headers: Map<String, String>, maxBytes: Long, readTimeoutMs: Int) -> String

@Serializable
data class Fm1AudioAnalyzeArgs(
    @property:LLMDescription("Where the WAV file is: \"inbox\" (Samples panel staged inbox) or \"recording\" (Recordings of previews). Default: inbox.")
    val source: String = "inbox",
    @property:LLMDescription("Plain WAV file name from the listing. Empty returns the list of available WAV files with sizes and durations.")
    val file: String = "",
    @property:LLMDescription("What to check or describe in the sound (e.g. rhythm, instruments, timbre, what to improve). Empty = general audio analysis.")
    val question: String = "",
) : ToolArgs

/**
 * `fm1_audio_analyze`: sends a WAV from the Samples inbox or the preview Recordings to an
 * audio-capable OpenAI-compatible chat model (RouterAI `input_audio`, e.g. google/gemini-2.5-flash)
 * and returns a short text analysis. Never touches the FM-1, never auto-sends, and counts as one
 * operation of the 250 budget (and is NOT in REPEAT_EXEMPT, so identical calls are blocked on the
 * third try to protect against repeated paid requests). All network I/O goes through
 * [Http.postJson] (the injectable [AudioPost]); the base64 audio is never put into args/summary,
 * traces or error text.
 */
@LLMDescription("Analyzes a WAV file (Samples inbox or preview recording, first 60 s, 16 kHz mono) with the configured cloud audio model (Settings -> Assistant -> Assistant audio model) and returns a short text analysis. Only call when the user explicitly asks to analyze sound: the audio is uploaded to RouterAI. Empty file lists available WAV files without network.")
class Fm1AudioAnalyzeTool(set: AssistantToolSet) : AssistantArgsTool<Fm1AudioAnalyzeArgs>(set) {
    override val argsSerializer: KSerializer<Fm1AudioAnalyzeArgs> = Fm1AudioAnalyzeArgs.serializer()
    override val name: String = "fm1_audio_analyze"
    override val description: String =
        "Analyze a WAV from the Samples inbox or preview recordings with the cloud audio model (Settings -> Assistant -> Assistant audio model). " +
            "Only on an explicit user request; audio goes to RouterAI. Empty file lists available WAV files."

    /** Short args for the trace: source/file and at most 60 chars of the question; never audio. */
    override fun summary(args: Fm1AudioAnalyzeArgs): String = buildJsonObject {
        put("source", args.source.trim().take(16))
        put("file", args.file.trim().take(80))
        put("question", args.question.trim().replace(Regex("\\s+"), " ").take(60))
    }.toString()

    override suspend fun run(args: Fm1AudioAnalyzeArgs): String = withContext(Dispatchers.IO) {
        val cfg = set.audioConfig
        val source = args.source.trim().lowercase()
        val dir = when (source) {
            "inbox", "samples" -> cfg.inbox
            "recording", "recordings" -> cfg.recordings
            else -> return@withContext "неизвестный source '${args.source.take(20)}'; используй \"inbox\" (Samples) или \"recording\" (Recordings)"
        }
        val dirHint = if (source == "inbox" || source == "samples") "Samples inbox" else "Recordings"
        val file = args.file.trim()
        if (file.isEmpty()) return@withContext listWavs(dir, source, dirHint)

        // Misconfiguration is reported before any file/network work: the tool never sends audio to a
        // blank model/key or an invalid endpoint.
        val model = cfg.model.trim()
        if (model.isEmpty()) {
            return@withContext "Модель анализа звука не задана: Settings → Assistant → Assistant audio model (например, google/gemini-2.5-flash)."
        }
        val base = cfg.endpoint.trim().trimEnd('/')
        if (base.isEmpty() || !(base.startsWith("https://") || base.startsWith("http://"))) {
            return@withContext "Endpoint ассистента не задан или неверен: Settings → Assistant → Assistant endpoint (например, https://routerai.ru/api/v1)."
        }
        val key = cfg.apiKey.trim()
        if (key.isEmpty()) {
            return@withContext "API key ассистента не задан: Settings → Assistant → Assistant API key (ключ тот же, что для чата)."
        }
        if (dir == null || !dir.isDirectory) {
            return@withContext "$dirHint недоступен. " + if (source == "inbox" || source == "samples")
                "Добавь WAV в панели Samples (кнопка «Добавить файл») и повтори." else
                "Запиши превью в эмуляторе (Recordings), чтобы появились WAV."
        }
        val safe = checkFileName(file, dir)
        if (safe != null) return@withContext safe
        val f = File(dir, file)
        if (!f.isFile) {
            return@withContext "файл '$file' не найден в $dirHint. Вызови fm1_audio_analyze без file, чтобы увидеть список доступных WAV."
        }
        if (!file.lowercase().endsWith(".wav")) {
            return@withContext "файл '$file' не WAV; анализ звука работает только с WAV (конвертируй в панели Samples)."
        }
        if (f.length() > MAX_AUDIO_BYTES) {
            return@withContext "файл '$file' больше ${MAX_AUDIO_BYTES / (1024 * 1024)} MB (${f.length()} B) — слишком большой для отправки."
        }

        val wav = try {
            encodeForModel(f)
        } catch (e: Throwable) {
            return@withContext "не удалось прочитать WAV '$file': ${check(e.message ?: e::class.simpleName ?: "ошибка").take(160)}"
        }
        if (wav == null) return@withContext "файл '$file' пустой или без звука — анализировать нечего."

        val question = args.question.trim().take(MAX_QUESTION_CHARS).ifBlank { DEFAULT_QUESTION }
        val url = if (base.endsWith("/chat/completions")) base else "$base/chat/completions"
        val body = buildJsonObject {
            put("model", model)
            put("temperature", 0.2)
            putJsonArray("messages") {
                addJsonObject { put("role", "system"); put("content", SYSTEM_PROMPT) }
                addJsonObject {
                    put("role", "user")
                    put("content", buildJsonArray {
                        addJsonObject { put("type", "text"); put("text", question) }
                        addJsonObject {
                            put("type", "input_audio")
                            putJsonObject("input_audio") {
                                put("data", wav.base64)
                                put("format", "wav")
                            }
                        }
                    })
                }
            }
        }.toString()
        val headers = mapOf("Authorization" to "Bearer $key")
        val raw = try {
            set.audioPost(url, body, headers, MAX_RESPONSE_BYTES, READ_TIMEOUT_MS)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return@withContext "ошибка анализа звука (сеть/endpoint): ${redact(e.message ?: e::class.simpleName ?: "ошибка", key, wav.base64).take(240)}"
        }
        val answer = try {
            parseContent(raw)
        } catch (e: Throwable) {
            return@withContext "не удалось разобрать ответ модели анализа звука: ${redact(e.message ?: "ошибка", key, wav.base64).take(160)}"
        }?.trim().orEmpty()
        if (answer.isEmpty()) {
            return@withContext "модель анализа звука ($model) вернула пустой ответ. Проверь, что модель поддерживает аудио (например, google/gemini-2.5-flash)."
        }
        "Анализ звука '$file' (${dirHint}, ${wav.seconds} с, 16 kHz mono):\n" + answer.take(MAX_ANSWER_CHARS)
    }

    /** Safe-name validation; returns an error message or null when [file] is a plain WAV name in [dir]. */
    private fun checkFileName(file: String, dir: File): String? {
        if (file.contains('/') || file.contains('\\') || file.contains("..") || file == "." || file.startsWith(".")) {
            return "имя файла должно быть простым именем из списка (без путей, '..' и скрытых файлов), получено '${file.take(40)}'"
        }
        if (!file.lowercase().endsWith(".wav")) {
            return "файл '$file' не WAV; анализ звука работает только с WAV (конвертируй в панели Samples)."
        }
        val canonicalDir = runCatching { dir.canonicalFile }.getOrNull() ?: return "директория источника недоступна"
        val canonicalFile = runCatching { File(dir, file).canonicalFile }.getOrNull() ?: return "не удалось проверить путь файла '$file'"
        if (canonicalFile.parentFile != canonicalDir) return "путь файла '$file' выходит за пределы директории источника"
        return null
    }

    private fun listWavs(dir: File?, source: String, dirHint: String): String {
        val files = if (dir == null || !dir.isDirectory) emptyList() else runCatching {
            dir.listFiles { f -> f.isFile && !f.name.startsWith(".") && f.name.lowercase().endsWith(".wav") }
                ?.sortedBy { it.name } ?: emptyList()
        }.getOrDefault(emptyList())
        val src = if (source == "inbox" || source == "samples") "inbox" else "recording"
        if (files.isEmpty()) {
            val hint = if (src == "inbox") "Добавь WAV в панели Samples (кнопка «Добавить файл»)." else "Запиши превью в эмуляторе (Recordings), чтобы появились WAV."
            return "$dirHint: WAV-файлов нет. $hint Затем вызови fm1_audio_analyze с source и file."
        }
        val lines = files.take(MAX_LIST_FILES).map { f -> val info = wavInfo(f); "- ${f.name} — ${sizeText(f.length())}" + (info?.let { ", %.2f с, %d Hz, %d ch, %d bit".format(Locale.US, it.seconds, it.rate, it.channels, it.bits) } ?: ", не читается как WAV") }
        val more = if (files.size > MAX_LIST_FILES) "\n… и ещё ${files.size - MAX_LIST_FILES} файл(ов)" else ""
        return "$dirHint (${files.size} WAV):\n" + lines.joinToString("\n") + more +
            "\nВызови fm1_audio_analyze({\"source\":\"$src\",\"file\":\"<имя>\",\"question\":\"...\"}) чтобы проанализировать один файл."
    }

    /** Decodes the WAV, keeps the first [MAX_SECONDS] seconds, resamples to 16 kHz mono and packs a canonical 44-byte WAV. */
    private fun encodeForModel(f: File): Encoded? {
        val bytes = f.readBytes()
        val w = Bank.readWav(bytes)
        if (w.rate !in 1..384000) throw IllegalArgumentException("неверная частота ${w.rate}")
        val first = min(w.x.size, w.rate * MAX_SECONDS)
        if (first <= 0) return null
        val head = if (first == w.x.size) w.x else w.x.copyOfRange(0, first)
        val resampled = Bank.resample(head, w.rate, TARGET_RATE)
        if (resampled.isEmpty()) return null
        val pcm = clampInt16(resampled)
        val wavBytes = wav44(pcm)
        return Encoded(Base64.getEncoder().encodeToString(wavBytes), first.toDouble() / w.rate)
    }

    private data class Encoded(val base64: String, val seconds: Double)

    /** Fixed-point clamp conversion (no peak auto-gain, so quiet/loud audio is sent as recorded). */
    private fun clampInt16(x: DoubleArray): ByteArray {
        val out = ByteArray(x.size * 2)
        for (i in x.indices) {
            val v = (x[i] * 32767.0).roundToInt().coerceIn(-32768, 32767)
            out[i * 2] = (v and 0xFF).toByte()
            out[i * 2 + 1] = ((v shr 8) and 0xFF).toByte()
        }
        return out
    }

    /** Canonical 44-byte PCM WAV header (mono, 16-bit, 16 kHz) + data. */
    private fun wav44(pcm: ByteArray): ByteArray {
        val out = ByteArray(44 + pcm.size)
        fun ascii(o: Int, s: String) { for (i in s.indices) out[o + i] = s[i].code.toByte() }
        fun le16(o: Int, v: Int) { out[o] = (v and 0xFF).toByte(); out[o + 1] = ((v shr 8) and 0xFF).toByte() }
        fun le32(o: Int, v: Int) {
            out[o] = (v and 0xFF).toByte(); out[o + 1] = ((v shr 8) and 0xFF).toByte()
            out[o + 2] = ((v shr 16) and 0xFF).toByte(); out[o + 3] = ((v shr 24) and 0xFF).toByte()
        }
        val dataLen = pcm.size
        ascii(0, "RIFF"); le32(4, 36 + dataLen); ascii(8, "WAVE")
        ascii(12, "fmt "); le32(16, 16); le16(20, 1); le16(22, 1)
        le32(24, TARGET_RATE); le32(28, TARGET_RATE * 2); le16(32, 2); le16(34, 16)
        ascii(36, "data"); le32(40, dataLen)
        System.arraycopy(pcm, 0, out, 44, dataLen)
        return out
    }

    private data class WavInfo(val rate: Int, val channels: Int, val bits: Int, val seconds: Double)

    private fun wavInfo(f: File): WavInfo? {
        return runCatching {
        if (f.length() > MAX_AUDIO_BYTES) return null
        RandomAccessFile(f, "r").use { raf ->
            val len = raf.length()
            if (len < 12) return null
            fun readAt(o: Long, n: Int): ByteArray {
                if (o < 0 || n < 0 || o + n > len) throw IllegalArgumentException("truncated")
                val b = ByteArray(n); raf.seek(o); raf.readFully(b); return b
            }
            fun ascii(o: Long): String = String(readAt(o, 4), Charsets.US_ASCII)
            fun u16(b: ByteArray, o: Int): Int = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
            fun u32(b: ByteArray, o: Long): Long =
                (b[o.toInt()].toLong() and 0xFF) or ((b[o.toInt() + 1].toLong() and 0xFF) shl 8) or
                    ((b[o.toInt() + 2].toLong() and 0xFF) shl 16) or ((b[o.toInt() + 3].toLong() and 0xFF) shl 24)
            if (ascii(0) != "RIFF" || ascii(8) != "WAVE") return null
            var pos = 12L
            var fmt: ByteArray? = null
            var dataSize: Long? = null
            while (pos + 8 <= len) {
                val id = ascii(pos)
                val n = u32(readAt(pos + 4, 4), 0)
                if (id == "fmt " && fmt == null) {
                    if (n < 16 || pos + 24 > len) return null
                    fmt = readAt(pos + 8, min(n, 64L).toInt())
                }
                if (id == "data" && dataSize == null) dataSize = n
                val step = 8L + n + (n and 1L)
                if (step <= 8L) return null
                if (pos + step > len) break
                pos += step
            }
            val fb = fmt ?: return null
            var tag = u16(fb, 0)
            val ch = u16(fb, 2)
            val rate = u32(fb, 4L).toInt()
            val bits = u16(fb, 14)
            if (tag == 0xFFFE && fb.size >= 26) tag = u16(fb, 24)
            val bps = bits / 8
            if ((tag != 1 && tag != 3) || bps == 0 || ch <= 0 || rate <= 0) return null
            val frames = (dataSize ?: 0L) / (bps * ch)
            WavInfo(rate, ch, bits, frames.toDouble() / rate)
        }
        }.getOrNull()
    }

    private fun parseContent(raw: String): String? {
        val root = Json.parseToJsonElement(raw).jsonObject
        val content = root["choices"]?.jsonArray?.firstOrNull()?.jsonObject?.get("message")?.jsonObject?.get("content")
        return when (content) {
            is JsonPrimitive -> {
                val text = content.contentOrNull
                // Some OpenAI-compatible providers return content parts as a JSON-encoded string.
                if (text != null && text.trimStart().startsWith("[")) {
                    runCatching { partsText(Json.parseToJsonElement(text).jsonArray) }.getOrNull()?.takeIf { it.isNotBlank() } ?: text
                } else text
            }
            is JsonArray -> partsText(content).takeIf { it.isNotBlank() }
            else -> null
        }
    }

    private fun partsText(parts: JsonArray): String = parts.joinToString("") { part ->
        (part as? kotlinx.serialization.json.JsonObject)?.get("text")?.let { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
    }

    private fun redact(text: String, key: String, audioB64: String): String {
        var t = text
        if (key.isNotEmpty()) t = t.replace(key, "<key>")
        if (audioB64.isNotEmpty()) t = t.replace(audioB64, "<audio>")
        return t.replace(Regex("Bearer\\s+\\S+"), "Bearer <key>")
    }

    private fun check(text: String): String = redact(text, "", "")

    private fun sizeText(bytes: Long): String = when {
        bytes >= 1024 * 1024 -> "%.2f MB".format(Locale.US, bytes / (1024.0 * 1024.0))
        bytes >= 1024 -> "%.1f KB".format(Locale.US, bytes / 1024.0)
        else -> "$bytes B"
    }

    companion object {
        const val MAX_AUDIO_BYTES = 64L * 1024 * 1024
        const val MAX_SECONDS = 60
        const val TARGET_RATE = 16000
        const val MAX_QUESTION_CHARS = 1000
        const val MAX_ANSWER_CHARS = 4000
        const val MAX_RESPONSE_BYTES = 1_000_000L
        const val READ_TIMEOUT_MS = 180000
        const val MAX_LIST_FILES = 50
        const val DEFAULT_QUESTION =
            "Проанализируй этот звук: опиши характер, ритм и темп (если есть), инструменты/тембр, качество и что можно улучшить."
        const val SYSTEM_PROMPT =
            "Ты — аудио-аналитик для синтезатора FM-1 (LOOM-8). По присланному WAV опиши ритм и темп (если есть), " +
                "инструменты/тембр, характер звука, качество записи и что можно улучшить. Отвечай кратко и по делу, по-русски."
    }
}