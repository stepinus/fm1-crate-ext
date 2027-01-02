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
 * Where the assistant audio tools get their model/credentials and the WAV directories they may read.
 * [model] is the dedicated `Аудио модель` setting (`assistant_audio_model`): blank means "not
 * configured" (the tools never fall back to the chat model, so audio cannot silently be sent to a
 * text-only model). [review] is the folder for user-imported takes used by `review_audio`.
 */
data class AudioAnalysisConfig(
    val model: String = "",
    val endpoint: String = Tutor.DEFAULT_ENDPOINT,
    val apiKey: String = "",
    val inbox: File? = null,
    val recordings: File? = null,
    val review: File? = null,
)

/** One HTTP POST for the audio analysis request; injectable so tests stay offline. */
typealias AudioPost = (url: String, body: String, headers: Map<String, String>, maxBytes: Long, readTimeoutMs: Int) -> String

/** Shared WAV -> 16 kHz mono -> base64 pipeline, file validation, listing and RouterAI JSON. */
internal object AudioTooling {
    data class Encoded(val base64: String, val seconds: Double)
    data class WavInfo(val rate: Int, val channels: Int, val bits: Int, val seconds: Double)

    /** Decodes the WAV, keeps the first [Fm1AudioAnalyzeTool.MAX_SECONDS] seconds, resamples to 16 kHz mono and packs a canonical 44-byte WAV. */
    fun encodeForModel(f: File): Encoded? {
        val bytes = f.readBytes()
        val w = Bank.readWav(bytes)
        if (w.rate !in 1..384000) throw IllegalArgumentException("неверная частота ${w.rate}")
        val first = min(w.x.size, w.rate * Fm1AudioAnalyzeTool.MAX_SECONDS)
        if (first <= 0) return null
        val head = if (first == w.x.size) w.x else w.x.copyOfRange(0, first)
        val resampled = Bank.resample(head, w.rate, Fm1AudioAnalyzeTool.TARGET_RATE)
        if (resampled.isEmpty()) return null
        val pcm = clampInt16(resampled)
        val wavBytes = wav44(pcm)
        return Encoded(Base64.getEncoder().encodeToString(wavBytes), first.toDouble() / w.rate)
    }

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
        le32(24, Fm1AudioAnalyzeTool.TARGET_RATE); le32(28, Fm1AudioAnalyzeTool.TARGET_RATE * 2); le16(32, 2); le16(34, 16)
        ascii(36, "data"); le32(40, dataLen)
        System.arraycopy(pcm, 0, out, 44, dataLen)
        return out
    }

    /** Safe-name validation; returns an error message or null when [file] is a plain WAV name in [dir]. */
    fun checkFileName(file: String, dir: File): String? {
        if (file.contains('/') || file.contains('\\') || file.contains("..") || file == "." || file.startsWith(".")) {
            return "имя файла должно быть простым именем из списка (без путей, '..' и скрытых файлов), получено '${file.take(40)}'"
        }
        if (!file.lowercase().endsWith(".wav")) {
            return "файл '$file' не WAV; работа со звуком поддерживает только WAV (конвертируй в панели Samples или импортируй аудио)."
        }
        val canonicalDir = runCatching { dir.canonicalFile }.getOrNull() ?: return "директория источника недоступна"
        val canonicalFile = runCatching { File(dir, file).canonicalFile }.getOrNull() ?: return "не удалось проверить путь файла '$file'"
        if (canonicalFile.parentFile != canonicalDir) return "путь файла '$file' выходит за пределы директории источника"
        return null
    }

    fun listWavs(dir: File?, src: String, dirHint: String, tool: String, missingHint: String, callExample: String): String {
        val files = if (dir == null || !dir.isDirectory) emptyList() else runCatching {
            dir.listFiles { f -> f.isFile && !f.name.startsWith(".") && f.name.lowercase().endsWith(".wav") }
                ?.sortedBy { it.name } ?: emptyList()
        }.getOrDefault(emptyList())
        if (files.isEmpty()) {
            return "$dirHint: WAV-файлов нет. $missingHint Затем вызови $tool с source и file."
        }
        val lines = files.take(Fm1AudioAnalyzeTool.MAX_LIST_FILES).map { f ->
            val info = wavInfo(f)
            "- ${f.name} — ${sizeText(f.length())}" +
                (info?.let { ", %.2f с, %d Hz, %d ch, %d bit".format(Locale.US, it.seconds, it.rate, it.channels, it.bits) } ?: ", не читается как WAV")
        }
        val more = if (files.size > Fm1AudioAnalyzeTool.MAX_LIST_FILES) "\n… и ещё ${files.size - Fm1AudioAnalyzeTool.MAX_LIST_FILES} файл(ов)" else ""
        return "$dirHint (${files.size} WAV):\n" + lines.joinToString("\n") + more +
            "\nВызови $callExample чтобы обработать один файл."
    }

    fun wavInfo(f: File): WavInfo? {
        return runCatching {
            if (f.length() > Fm1AudioAnalyzeTool.MAX_AUDIO_BYTES) return null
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

    fun parseContent(raw: String): String? {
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

    fun redact(text: String, key: String, audioB64: String): String {
        var t = text
        if (key.isNotEmpty()) t = t.replace(key, "<key>")
        if (audioB64.isNotEmpty()) t = t.replace(audioB64, "<audio>")
        return t.replace(Regex("Bearer\\s+\\S+"), "Bearer <key>")
    }

    fun sizeText(bytes: Long): String = when {
        bytes >= 1024 * 1024 -> "%.2f MB".format(Locale.US, bytes / (1024.0 * 1024.0))
        bytes >= 1024 -> "%.1f KB".format(Locale.US, bytes / 1024.0)
        else -> "$bytes B"
    }

    /** OpenAI-compatible chat-completions body with a system message and a user text + `input_audio` WAV. */
    fun requestBody(model: String, systemPrompt: String, text: String, wavBase64: String): String = buildJsonObject {
        put("model", model)
        put("temperature", 0.2)
        putJsonArray("messages") {
            addJsonObject { put("role", "system"); put("content", systemPrompt) }
            addJsonObject {
                put("role", "user")
                put("content", buildJsonArray {
                    addJsonObject { put("type", "text"); put("text", text) }
                    addJsonObject {
                        put("type", "input_audio")
                        putJsonObject("input_audio") {
                            put("data", wavBase64)
                            put("format", "wav")
                        }
                    }
                })
            }
        }
    }.toString()
}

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
@LLMDescription("Analyzes a WAV file (Samples inbox or preview recording, first 60 s, 16 kHz mono) with the configured cloud audio model (Settings -> Assistant -> Аудио модель) and returns a short text analysis. Only call when the user explicitly asks to analyze sound: the audio is uploaded to RouterAI. Empty file lists available WAV files without network.")
class Fm1AudioAnalyzeTool(set: AssistantToolSet) : AssistantArgsTool<Fm1AudioAnalyzeArgs>(set) {
    override val argsSerializer: KSerializer<Fm1AudioAnalyzeArgs> = Fm1AudioAnalyzeArgs.serializer()
    override val name: String = "fm1_audio_analyze"
    override val description: String =
        "Analyze a WAV from the Samples inbox or preview recordings with the cloud audio model (Settings -> Assistant -> Аудио модель). " +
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
        val src = when (source) {
            "inbox", "samples" -> "inbox"
            "recording", "recordings" -> "recording"
            else -> return@withContext "неизвестный source '${args.source.take(20)}'; используй \"inbox\" (Samples) или \"recording\" (Recordings)"
        }
        val dir = if (src == "inbox") cfg.inbox else cfg.recordings
        val dirHint = if (src == "inbox") "Samples inbox" else "Recordings"
        val file = args.file.trim()
        if (file.isEmpty()) {
            val missing = if (src == "inbox") "Добавь WAV в панели Samples (кнопка «Добавить файл»)."
            else "Запиши превью в эмуляторе (Recordings), чтобы появились WAV."
            return@withContext AudioTooling.listWavs(
                dir, src, dirHint, "fm1_audio_analyze", missing,
                "fm1_audio_analyze({\"source\":\"$src\",\"file\":\"<имя>\",\"question\":\"...\"})",
            )
        }

        // Misconfiguration is reported before any file/network work: the tool never sends audio to a
        // blank model/key or an invalid endpoint.
        val model = cfg.model.trim()
        if (model.isEmpty()) {
            return@withContext "Аудио модель не задана: Settings → Assistant → Аудио модель (например, google/gemini-2.5-flash)."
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
            return@withContext "$dirHint недоступен. " + if (src == "inbox")
                "Добавь WAV в панели Samples (кнопка «Добавить файл») и повтори." else
                "Запиши превью в эмуляторе (Recordings), чтобы появились WAV."
        }
        val safe = AudioTooling.checkFileName(file, dir)
        if (safe != null) return@withContext safe
        val f = File(dir, file)
        if (!f.isFile) {
            return@withContext "файл '$file' не найден в $dirHint. Вызови fm1_audio_analyze без file, чтобы увидеть список доступных WAV."
        }
        if (f.length() > MAX_AUDIO_BYTES) {
            return@withContext "файл '$file' больше ${MAX_AUDIO_BYTES / (1024 * 1024)} MB (${f.length()} B) — слишком большой для отправки."
        }

        val wav = try {
            AudioTooling.encodeForModel(f)
        } catch (e: Throwable) {
            return@withContext "не удалось прочитать WAV '$file': ${AudioTooling.redact(e.message ?: e::class.simpleName ?: "ошибка", "", "").take(160)}"
        }
        if (wav == null) return@withContext "файл '$file' пустой или без звука — анализировать нечего."

        val question = args.question.trim().take(MAX_QUESTION_CHARS).ifBlank { DEFAULT_QUESTION }
        val url = if (base.endsWith("/chat/completions")) base else "$base/chat/completions"
        val body = AudioTooling.requestBody(model, SYSTEM_PROMPT, question, wav.base64)
        val headers = mapOf("Authorization" to "Bearer $key")
        val raw = try {
            set.audioPost(url, body, headers, MAX_RESPONSE_BYTES, READ_TIMEOUT_MS)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return@withContext "ошибка анализа звука (сеть/endpoint): ${AudioTooling.redact(e.message ?: e::class.simpleName ?: "ошибка", key, wav.base64).take(240)}"
        }
        val answer = try {
            AudioTooling.parseContent(raw)
        } catch (e: Throwable) {
            return@withContext "не удалось разобрать ответ модели анализа звука: ${AudioTooling.redact(e.message ?: "ошибка", key, wav.base64).take(160)}"
        }?.trim().orEmpty()
        if (answer.isEmpty()) {
            return@withContext "модель анализа звука ($model) вернула пустой ответ. Проверь, что модель поддерживает аудио (например, google/gemini-2.5-flash)."
        }
        "Анализ звука '$file' ($dirHint, ${wav.seconds} с, 16 kHz mono):\n" + answer.take(MAX_ANSWER_CHARS)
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

@Serializable
data class Fm1ReviewAudioArgs(
    @property:LLMDescription("Where the WAV is: \"review\" (user-imported takes for self-review, default) or \"recording\" (preview Recordings of the built-in emulator) or \"inbox\" (Samples panel staged inbox).")
    val source: String = "review",
    @property:LLMDescription("Plain WAV file name from the listing. Empty returns the list of available WAV files with sizes and durations without network.")
    val file: String = "",
    @property:LLMDescription("What to check / the expected result for this iteration (e.g. kick density, offbeat hats, mix balance). Empty = general self-review of the loop render.")
    val goal: String = "",
    @property:LLMDescription("Optional pack prefix (e.g. \"pack_\" / \"tg_\" / \"txt_\") or kit-filter in the source folder: reviews every matching WAV (up to limit) and returns a combined packet review. file must be empty.")
    val pack: String = "",
    @property:LLMDescription("Max WAVs reviewed when pack is set (1..16, default 8). Each WAV is sent to the audio model separately.")
    val limit: Int = 8,
) : ToolArgs

/**
 * `review_audio`: self-review loop for the assistant's own audio output. Sends a WAV from the
 * review folder (user-imported takes / external recording of the real FM-1), the emulator preview
 * Recordings, or the Samples inbox to the configured cloud audio model (RouterAI `input_audio`)
 * with a producer-reviewer prompt and returns a structured self-review (what is heard, what works,
 * problems by priority, concrete next FM-1/LOOM-8 changes, accept/iterate verdict).
 *
 * The real FM-1 does not stream audio over USB: the user records it externally and imports the
 * WAV into `filesDir/assistant/review-audio` via Settings → Assistant ("Добавить WAV для
 * review_audio"), while emulator previews are already available as `source=recording`. Counts as one
 * operation of the 250 budget, is NOT in REPEAT_EXEMPT (identical paid calls are blocked on the
 * third try), never touches the FM-1, and never leaks the key or base64 audio into args/traces.
 */
@LLMDescription("Self-reviews a WAV (review folder with imported/recorded takes, preview Recordings, or Samples inbox; first 60 s, 16 kHz mono) with the configured cloud audio model (Settings -> Assistant -> Аудио модель) and returns a structured self-review for iterative improvement of loops/patterns/samples: what is heard, what works, problems by priority, concrete next FM-1/LOOM-8 changes, accept/iterate verdict. The real FM-1 does not send audio over USB; use the emulator Recordings or a user-imported recording. Empty file lists available WAV files without network; audio goes to RouterAI only for this review.")
class Fm1ReviewAudioTool(set: AssistantToolSet) : AssistantArgsTool<Fm1ReviewAudioArgs>(set) {
    override val argsSerializer: KSerializer<Fm1ReviewAudioArgs> = Fm1ReviewAudioArgs.serializer()
    override val name: String = "review_audio"
    override val description: String =
        "Self-review a rendered/recorded WAV (source: review = imported/recorded takes, recording = emulator previews, inbox = Samples) " +
            "with the cloud audio model (Settings -> Assistant -> Аудио модель) and return a structured self-review for the next iteration. " +
            "Audio goes to RouterAI. The real FM-1 does not stream audio over USB: record externally and import into review. Empty file lists WAVs."

    /** Short args for the trace: source/file and at most 60 chars of the goal; never audio. */
    override fun summary(args: Fm1ReviewAudioArgs): String = buildJsonObject {
        put("source", args.source.trim().take(16))
        put("file", args.file.trim().take(80))
        put("pack", args.pack.trim().take(40))
        put("goal", args.goal.trim().replace(Regex("\\s+"), " ").take(60))
    }.toString()

    override suspend fun run(args: Fm1ReviewAudioArgs): String = withContext(Dispatchers.IO) {
        val cfg = set.audioConfig
        val source = args.source.trim().lowercase()
        val src = when (source) {
            "review", "review-audio", "takes" -> "review"
            "recording", "recordings" -> "recording"
            "inbox", "samples" -> "inbox"
            else -> return@withContext "неизвестный source '${args.source.take(20)}'; используй \"review\" (импортированные записи), \"recording\" (Recordings превью) или \"inbox\" (Samples)"
        }
        val dir = when (src) {
            "review" -> cfg.review
            "recording" -> cfg.recordings
            else -> cfg.inbox
        }
        val dirHint = when (src) {
            "review" -> "Review-записи"
            "recording" -> "Recordings"
            else -> "Samples inbox"
        }
        val missingHint = when (src) {
            "review" -> "Добавь WAV кнопкой «Добавить WAV для review_audio» в Settings → Assistant (внешняя запись FM-1 или своя запись)."
            "recording" -> "Запиши превью в эмуляторе (Recordings) — или импортируй внешнюю запись FM-1 в review."
            else -> "Добавь WAV в панели Samples (кнопка «Добавить файл»)."
        }
        val file = args.file.trim()
        val packPrefix = args.pack.trim()
        if (file.isEmpty() && packPrefix.isEmpty()) {
            return@withContext AudioTooling.listWavs(
                dir, src, dirHint, "review_audio", missingHint,
                "review_audio({\"source\":\"$src\",\"file\":\"<имя>\",\"goal\":\"...\"})",
            )
        }

        // Configuration errors are honest and happen before file/network work.
        val model = cfg.model.trim()
        if (model.isEmpty()) {
            return@withContext "Аудио модель не задана: Settings → Assistant → Аудио модель (например, google/gemini-2.5-flash). Без неё review_audio не ходит в сеть."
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
            return@withContext "$dirHint недоступен. $missingHint"
        }
        val goal = args.goal.trim().take(MAX_GOAL_CHARS).ifBlank { DEFAULT_GOAL }
        if (packPrefix.isNotEmpty()) {
            if (file.isNotEmpty()) return@withContext "укажи либо file, либо pack — не оба одновременно."
            val files = dir.listFiles { f -> f.isFile && f.name.lowercase().endsWith(".wav") && f.name.startsWith(packPrefix) }
                ?.sortedBy { it.name }?.take(args.limit.coerceIn(1, 16)) ?: emptyList()
            if (files.isEmpty()) return@withContext "в $dirHint нет WAV с префиксом '$packPrefix' (source=$src)."
            val parts = ArrayList<String>()
            var ok = 0
            for (f in files) {
                val r = reviewOne(dir, dirHint, f.name, goal, model, base, key)
                if (r.startsWith("Self-review")) ok++
                parts += r
            }
            return@withContext "Пакет «$packPrefix» ($dirHint): review $ok из ${files.size} WAV.\n" +
                parts.joinToString("\n\n").take(MAX_PACK_ANSWER_CHARS)
        }
        return@withContext reviewOne(dir, dirHint, file, goal, model, base, key)
    }

    /** Reviews one WAV from [dir] with the configured audio model; returns the text for the model/chat. */
    private suspend fun reviewOne(dir: File, dirHint: String, file: String, goal: String, model: String, base: String, key: String): String {
        val safe = AudioTooling.checkFileName(file, dir)
        if (safe != null) return safe
        val f = File(dir, file)
        if (!f.isFile) {
            return "файл '$file' не найден в $dirHint. Вызови review_audio без file, чтобы увидеть список доступных WAV."
        }
        if (f.length() > Fm1AudioAnalyzeTool.MAX_AUDIO_BYTES) {
            return "файл '$file' больше ${Fm1AudioAnalyzeTool.MAX_AUDIO_BYTES / (1024 * 1024)} MB (${f.length()} B) — слишком большой для отправки."
        }

        val wav = try {
            AudioTooling.encodeForModel(f)
        } catch (e: Throwable) {
            return "не удалось прочитать WAV '$file': ${AudioTooling.redact(e.message ?: e::class.simpleName ?: "ошибка", "", "").take(160)}"
        }
        if (wav == null) return "файл '$file' пустой или без звука — ревьюить нечего."

        val userText = "Цель self-review: $goal\nЗапись: '$file' ($dirHint, формат ${wav.seconds} с, 16 kHz mono). " +
            "Прослушай запись и дай структурированный self-review по пунктам 1–5, строго по тому, что реально слышно."
        val url = if (base.endsWith("/chat/completions")) base else "$base/chat/completions"
        val body = AudioTooling.requestBody(model, SYSTEM_PROMPT, userText, wav.base64)
        val headers = mapOf("Authorization" to "Bearer $key")
        val raw = try {
            set.audioPost(url, body, headers, Fm1AudioAnalyzeTool.MAX_RESPONSE_BYTES, Fm1AudioAnalyzeTool.READ_TIMEOUT_MS)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return "ошибка self-review звука (сеть/endpoint): ${AudioTooling.redact(e.message ?: e::class.simpleName ?: "ошибка", key, wav.base64).take(240)}"
        }
        val answer = try {
            AudioTooling.parseContent(raw)
        } catch (e: Throwable) {
            return "не удалось разобрать ответ модели self-review звука: ${AudioTooling.redact(e.message ?: "ошибка", key, wav.base64).take(160)}"
        }?.trim().orEmpty()
        if (answer.isEmpty()) {
            return "модель self-review ($model) вернула пустой ответ. Проверь, что модель поддерживает аудио (например, google/gemini-2.5-flash)."
        }
        return "Self-review '$file' ($dirHint, ${wav.seconds} с, 16 kHz mono):\n" + answer.take(Fm1AudioAnalyzeTool.MAX_ANSWER_CHARS)
    }

    companion object {
        const val MAX_GOAL_CHARS = 1000
        const val MAX_PACK_ANSWER_CHARS = 12000
        const val DEFAULT_GOAL =
            "Оцени результат после создания/генерации/переноса лупов: темп и ритм, баланс и тембр инструментов, чистота; " +
                "предложи конкретные следующие правки для FM-1/LOOM-8 и что проверить в следующей итерации."
        const val SYSTEM_PROMPT =
            "Ты — продюсер-ревизор звука для синтезатора FM-1 (LOOM-8). Прослушай присланный WAV и дай структурированный self-review на русском: " +
                "1) что слышно (темп/ритм, инструменты, тембр); 2) что хорошо; 3) проблемы по важности; " +
                "4) конкретные следующие изменения для FM-1/LOOM-8 (шаги/параметры/сцены/сэмплы) и что проверить в следующей итерации; " +
                "5) вердикт accept/iterate. Учитывай цель пользователя. Не выдумывай то, чего в записи не слышно; " +
                "если запись тихая/пустая/шум — скажи об этом."
    }
}