package fm1.core

import ai.koog.agents.core.tools.ToolArgs
import ai.koog.agents.core.tools.annotations.LLMDescription
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** Parsed tinygroove prompt: drum category, applied model tags and optional standardized knobs. */
data class TinyGroovePrompt(
    val category: String,
    val tags: List<String>,
    val decay: Float? = null,
    val brightness: Float? = null,
    val pitch: Float? = null,
)

/**
 * Deterministic prompt parser for the tinygroove vocabulary: free text is NOT supported by the
 * model, so words are matched against the 16 drum categories and 172 fixed tags of
 * [TinyGrooveCatalog]; unknown words are ignored. Modifier words (tight/short/dry/bright/dark/
 * long/high/low/...) also set the standardized decay/brightness/pitch knobs (0..1, 0.5 = mid).
 */
object TinyGroovePromptParser {
    /** Normalizes text to lowercase words separated by single spaces (punctuation dropped). */
    fun normalize(s: String): String =
        s.lowercase().replace(Regex("[^a-z0-9]+"), " ").trim().replace(Regex("\\s+"), " ")

    private val CATEGORY_ALIASES: List<Pair<String, String>> = listOf(
        "kick" to "kick", "bass drum" to "kick", "bd" to "kick",
        "snare" to "snare", "snare drum" to "snare", "sd" to "snare",
        "clap" to "clap", "handclap" to "clap", "hand clap" to "clap",
        "hat closed" to "hat_closed", "closed hat" to "hat_closed", "closed hihat" to "hat_closed",
        "closed hi hat" to "hat_closed", "chh" to "hat_closed",
        "hat open" to "hat_open", "open hat" to "hat_open", "open hihat" to "hat_open",
        "open hi hat" to "hat_open", "ohh" to "hat_open",
        "rim" to "rim", "rimshot" to "rim", "rim shot" to "rim",
        "shaker" to "shaker", "shakr" to "shaker",
        "tom" to "tom", "toms" to "tom",
        "conga" to "conga", "congas" to "conga",
        "cowbell" to "cowbell", "cow bell" to "cowbell",
        "clave" to "clave",
        "crash" to "crash", "crash cymbal" to "crash",
        "ride" to "ride", "ride cymbal" to "ride",
        "snap" to "snap", "finger snap" to "snap", "finger snaps" to "snap", "snaps" to "snap",
        "tambourine" to "tambourine", "tamb" to "tambourine",
        "bongo" to "bongo", "bongos" to "bongo",
        "hat" to "hat_closed", "hihat" to "hat_closed", "hi hat" to "hat_closed",
    )

    private val SOURCE_EXTRAS: List<Pair<String, String>> = listOf(
        "909" to "source:TR-909", "tr909" to "source:TR-909",
        "808" to "source:TR-808", "tr808" to "source:TR-808",
        "606" to "source:TR-606", "tr606" to "source:TR-606",
        "707" to "source:TR-707", "tr707" to "source:TR-707",
        "727" to "source:TR-727", "tr727" to "source:TR-727",
        "cr78" to "source:CR-78",
        "linn" to "source:LinnDrum",
        "mpc 60" to "source:MPC60",
        "dmx" to "source:Oberheim DMX",
        "sp1200" to "source:SP-1200",
        "simmons" to "source:Simmons electronic",
    )

    /** normalized alias -> full tag string; longer aliases win over overlapping shorter ones. */
    private val TAG_ALIASES: Map<String, String> = buildMap {
        val firstTokenCounts = HashMap<String, Int>()
        for (tag in TinyGrooveCatalog.TAGS) {
            val value = normalize(tag.substringAfter(':'))
            val first = value.substringBefore(' ')
            firstTokenCounts[first] = (firstTokenCounts[first] ?: 0) + 1
        }
        for (tag in TinyGrooveCatalog.TAGS) {
            val value = normalize(tag.substringAfter(':'))
            putIfAbsent(value, tag)
        }
        // A single first word is a safe alias only when it points at exactly one tag.
        for (tag in TinyGrooveCatalog.TAGS) {
            val value = normalize(tag.substringAfter(':'))
            val first = value.substringBefore(' ')
            if (firstTokenCounts[first] == 1 && first.length >= 3) putIfAbsent(first, tag)
        }
        for ((alias, tag) in SOURCE_EXTRAS) putIfAbsent(normalize(alias), tag)
    }

    private data class Modifier(
        val phrase: String,
        val tag: String? = null,
        val decay: Float? = null,
        val brightness: Float? = null,
        val pitch: Float? = null,
    )

    private val MODIFIERS: List<Modifier> = listOf(
        Modifier("tight", "tail:tight", decay = 0.30f),
        Modifier("dry", "tail:tight", decay = 0.30f),
        Modifier("short", "tail:short", decay = 0.30f),
        Modifier("fast decay", "tail:fast decay", decay = 0.30f),
        Modifier("long", "tail:long", decay = 0.75f),
        Modifier("sustained", "tail:long", decay = 0.75f),
        Modifier("sustain", "tail:long", decay = 0.75f),
        Modifier("slow decay", "tail:slow decay", decay = 0.75f),
        Modifier("bright", "tone:bright", brightness = 0.75f),
        Modifier("brightly", "tone:bright", brightness = 0.75f),
        Modifier("dark", "tone:dark", brightness = 0.25f),
        Modifier("high", "pitch:high-pitched", pitch = 0.75f),
        Modifier("higher", "pitch:high-pitched", pitch = 0.75f),
        Modifier("pitched up", "pitch:high-pitched", pitch = 0.75f),
        Modifier("low", "pitch:low-pitched", pitch = 0.25f),
        Modifier("deep", "pitch:low-pitched", pitch = 0.25f),
        Modifier("pitched down", "pitch:low-pitched", pitch = 0.25f),
    )

    /** Detect one drum category in [text] (earliest match; ties go to the longer phrase). */
    fun categoryOf(text: String): String? {
        val p = " ${normalize(text)} "
        data class Hit(val index: Int, val len: Int, val category: String)
        var best: Hit? = null
        for ((phrase, cat) in CATEGORY_ALIASES) {
            val i = p.indexOf(" $phrase ")
            if (i < 0) continue
            val h = Hit(i, phrase.length, cat)
            val cur = best
            if (cur == null || h.index < cur.index || (h.index == cur.index && h.len > cur.len)) best = h
        }
        return best?.category
    }

    private fun containsPhrase(padded: String, phrase: String): Boolean = padded.contains(" $phrase ")

    /**
     * Parses [prompt] into a [TinyGroovePrompt]. [forcedCategory] (the explicit `kind` argument)
     * overrides category detection from the prompt. Returns null when no valid category is found.
     */
    fun parse(prompt: String, forcedCategory: String? = null): TinyGroovePrompt? {
        val category = forcedCategory ?: categoryOf(prompt) ?: return null
        if (category !in TinyGrooveCatalog.CATEGORIES) return null
        val norm = normalize(prompt)
        val padded = " $norm "

        // 1) Exact tag vocabulary matches (longest non-overlapping phrases first).
        data class Hit(val index: Int, val len: Int, val tag: String)
        val hits = ArrayList<Hit>()
        for ((alias, tag) in TAG_ALIASES) {
            val needle = " $alias "
            var from = 0
            while (true) {
                val i = padded.indexOf(needle, from)
                if (i < 0) break
                hits += Hit(i + 1, alias.length, tag)
                from = i + 1
            }
        }
        hits.sortWith(compareBy({ -it.len }, { it.index }))
        val occupied = BooleanArray(padded.length)
        val accepted = ArrayList<Hit>()
        for (h in hits) {
            if (h.index < 0 || h.index + h.len > occupied.size) continue
            var clash = false
            for (k in h.index until h.index + h.len) if (occupied[k]) { clash = true; break }
            if (clash) continue
            for (k in h.index until h.index + h.len) occupied[k] = true
            accepted += h
        }
        accepted.sortBy { it.index }
        val tags = ArrayList<String>()
        for (h in accepted) if (h.tag !in tags) tags += h.tag

        // 2) Modifier words: add a matching real tag and set the standardized knob.
        var decay: Float? = null
        var brightness: Float? = null
        var pitch: Float? = null
        for (m in MODIFIERS) {
            if (!containsPhrase(padded, m.phrase)) continue
            m.tag?.let { t -> if (t !in tags) tags += t }
            if (decay == null) decay = m.decay
            if (brightness == null) brightness = m.brightness
            if (pitch == null) pitch = m.pitch
        }
        return TinyGroovePrompt(category, tags.take(4), decay, brightness, pitch)
    }
}

@Serializable
data class Fm1SampleGenerateArgs(
    @property:LLMDescription("Drum sample description, e.g. \"909 techno kick, tight decay\", \"microhouse rimshot, dry\", \"shaker loop\", \"warehouse clap\". The tinygroove model has no free text: category words (kick, snare, clap, hat_closed, hat_open, rim, shaker, tom, conga, cowbell, clave, crash, ride, snap, tambourine, bongo) and fixed tags (909/808, techno, microhouse, warehouse, tight, dry, bright, dark, long, high, low...) are matched; unknown words are ignored.")
    val prompt: String,
    @property:LLMDescription("Optional explicit drum category override from the 16 tinygroove categories (kick, snare, clap, hat_closed, hat_open, rim, shaker, tom, conga, cowbell, clave, crash, ride, snap, tambourine, bongo). Empty = detect from prompt.")
    val kind: String = "",
    @property:LLMDescription("Noise seed (Long, default 0). Same seed + same prompt = the same drum; new seed = a different sound.")
    val seed: Long = 0,
) : ToolArgs

/**
 * `fm1_sample_generate`: generates one 1 s drum sample on-device with the tinygroove ONNX model
 * (downloaded on demand in Settings → Assistant → Генеративные модели; the APK ships no model and
 * the tool never uses the network or API keys). Prompt words map onto the model's 16 categories
 * and fixed tag vocabulary; the result is trimmed, resampled to 22.05 kHz mono 16-bit WAV, faded
 * (2 ms in / 10 ms out), normalized to 0.89 peak and written to the Samples inbox for the existing
 * fm1_bank_list_staged → fm1_bank_plan_add_sample → fm1_bank_commit workflow. Counts as one
 * operation of the 250 budget and is NOT in REPEAT_EXEMPT; never touches the FM-1.
 */
@LLMDescription("Generates one 1 s drum sample on-device (tinygroove model, ONNX Runtime) from a short prompt such as \"909 techno kick, tight decay\", \"microhouse rimshot, dry\", \"shaker loop\", \"warehouse clap\" and writes a 22.05 kHz mono 16-bit WAV into the Samples inbox, ready for fm1_bank_list_staged / fm1_bank_plan_add_sample / fm1_bank_commit. Offline, no keys, never touches the FM-1; if the model is not downloaded the tool honestly says to download it in Settings -> Assistant -> Генеративные модели.")
class Fm1SampleGenerateTool(set: AssistantToolSet) : AssistantArgsTool<Fm1SampleGenerateArgs>(set) {
    override val argsSerializer: KSerializer<Fm1SampleGenerateArgs> = Fm1SampleGenerateArgs.serializer()
    override val name: String = "fm1_sample_generate"
    override val description: String =
        "Generate one 1 s drum sample on-device (tinygroove ONNX) from a prompt like \"909 techno kick, tight decay\" / " +
            "\"microhouse rimshot, dry\" / \"shaker loop\" / \"warehouse clap\" and stage it as a 22.05 kHz mono WAV in the Samples inbox " +
            "for fm1_bank_list_staged -> fm1_bank_plan_add_sample -> fm1_bank_commit. Offline, no keys, never touches the FM-1. " +
            "Model is downloaded on demand in Settings -> Assistant -> Генеративные модели."

    override fun summary(args: Fm1SampleGenerateArgs): String = buildJsonObject {
        put("prompt", args.prompt.trim().replace(Regex("\\s+"), " ").take(80))
        put("kind", args.kind.trim().take(20))
        put("seed", args.seed)
    }.toString()

    override suspend fun run(args: Fm1SampleGenerateArgs): String = withContext(Dispatchers.IO) {
        val prompt = args.prompt.trim()
        val allowed = TinyGrooveCatalog.CATEGORIES.joinToString(", ")
        if (prompt.isEmpty() && args.kind.isBlank()) {
            return@withContext "не задан prompt: укажи описание сэмпла, например \"909 techno kick, tight decay\". Допустимые категории: $allowed"
        }
        val kindRaw = args.kind.trim()
        val forced = if (kindRaw.isEmpty()) null else {
            TinyGroovePromptParser.categoryOf(kindRaw)
                ?: return@withContext "неизвестный kind '$kindRaw'. Допустимые категории: $allowed"
        }
        val parsed = TinyGroovePromptParser.parse(prompt, forced)
            ?: return@withContext "не удалось определить категорию сэмпла из \"${prompt.take(80)}\". Допустимые категории: $allowed. " +
                "Укажи категорию словом (например kick, snare, clap, rim, shaker) или параметром kind."

        val generator = set.sampleGenerator
            ?: return@withContext "Генератор сэмплов tinygroove недоступен в этой сборке: движок не подключён. Скачай модель в настройках (Settings → Assistant → Генеративные модели) и повтори."
        val request = SampleGenerateRequest(
            category = parsed.category,
            tags = parsed.tags,
            decay = parsed.decay,
            brightness = parsed.brightness,
            pitch = parsed.pitch,
            seed = args.seed,
        )
        val res = try {
            generator.generate(request)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return@withContext "ошибка генератора tinygroove: ${(e.message ?: e::class.simpleName ?: "ошибка").take(240)}"
        }
        if (!res.ok || res.samples.isEmpty()) {
            val why = res.error?.take(400)?.ifBlank { null } ?: "генератор вернул пустой звук"
            return@withContext "Генерация не удалась: $why"
        }
        val processed = postProcess(res.samples, res.sampleRate)
            ?: return@withContext "Генерация не удалась: генератор вернул пустой/бессмысленный звук (нет сигнала)."
        val inbox = set.audioConfig.inbox
        if (inbox == null || (!inbox.isDirectory && !inbox.mkdirs())) {
            return@withContext "Samples inbox недоступен (нет папки staged inbox). Добавь WAV в панели Samples и повтори."
        }
        val seedPart = if (args.seed < 0) "m${-args.seed}" else args.seed.toString()
        val base = "tg_${parsed.category}_${seedPart}"
        val file = try {
            writeNewWav(inbox, base, processed.wavBytes)
        } catch (e: Throwable) {
            return@withContext "не удалось записать WAV в Samples inbox: ${(e.message ?: e::class.simpleName ?: "ошибка").take(200)}"
        }
        buildJsonObject {
            put("ok", true)
            put("file", file.name)
            put("path", file.absolutePath)
            put("relative", file.name)
            put("prompt", prompt)
            put("category", parsed.category)
            putJsonArray("tags") { for (t in parsed.tags) add(JsonPrimitive(t)) }
            putJsonObject("knobs") {
                put("decay", parsed.decay?.let { JsonPrimitive(it.toDouble()) } ?: JsonNull)
                put("brightness", parsed.brightness?.let { JsonPrimitive(it.toDouble()) } ?: JsonNull)
                put("pitch", parsed.pitch?.let { JsonPrimitive(it.toDouble()) } ?: JsonNull)
            }
            put("seed", args.seed)
            put("rate", processed.rate)
            put("samples", processed.frames)
            put("durationMs", processed.durationMs)
            put("bytes", processed.wavBytes.size)
            put("hint", "Файл в Samples inbox. Вызови fm1_bank_list_staged, затем fm1_bank_plan_add_sample({\"file\":\"${file.name}\"}), покажи план пользователю; только после явного согласия — fm1_bank_commit({\"planId\":\"...\",\"confirm\":true}).")
        }.toString()
    }

    private data class Processed(val wavBytes: ByteArray, val rate: Int, val frames: Int, val durationMs: Double)

    /** Trim trailing silence, resample to 22.05 kHz, normalize to 0.89 peak, 2 ms fade-in + 10 ms fade-out. */
    private fun postProcess(samples: DoubleArray, srcRate: Int): Processed? {
        if (srcRate !in 1..384000) return null
        var peak = 0.0
        for (v in samples) if (v.isFinite()) peak = max(peak, abs(v))
        if (peak <= 1e-5) return null
        val threshold = max(peak * 0.001, 1e-4)
        var last = -1
        for (i in samples.indices) {
            val v = if (samples[i].isFinite()) samples[i] else 0.0
            if (abs(v) > threshold) last = i
        }
        if (last < 0) return null
        val keepTail = max(1, srcRate * 10 / 1000) // keep a 10 ms tail for the fade-out
        val end = minOf(samples.size, last + 1 + keepTail)
        val trimmed = DoubleArray(end) { val v = samples[it]; if (v.isFinite()) v else 0.0 }

        val rate = TARGET_RATE
        val resampled = Bank.resample(trimmed, srcRate, rate)
        if (resampled.isEmpty()) return null
        var p2 = 0.0
        for (v in resampled) p2 = max(p2, abs(v))
        if (p2 <= 1e-6) return null
        val norm = DoubleArray(resampled.size) { resampled[it] / p2 * TARGET_PEAK }
        val fadeIn = max(1, rate * FADE_IN_MS / 1000)
        val fadeOut = max(1, rate * FADE_OUT_MS / 1000)
        for (i in norm.indices) {
            var s = norm[i]
            if (i < fadeIn) s *= i.toDouble() / fadeIn
            val fromEnd = norm.size - 1 - i
            if (fromEnd < fadeOut) s *= (norm.size - i).toDouble() / fadeOut.coerceAtLeast(1)
            norm[i] = s
        }
        val pcm = IntArray(norm.size) { (norm[it] * 32767.0).roundToInt().coerceIn(-32768, 32767) }
        val wav = wav16(pcm, rate)
        return Processed(wav, rate, pcm.size, pcm.size * 1000.0 / rate)
    }

    private fun wav16(pcm: IntArray, rate: Int): ByteArray {
        val dataLen = pcm.size * 2
        val out = ByteArray(44 + dataLen)
        fun ascii(o: Int, s: String) { for (i in s.indices) out[o + i] = s[i].code.toByte() }
        fun le16(o: Int, v: Int) { out[o] = (v and 0xFF).toByte(); out[o + 1] = ((v shr 8) and 0xFF).toByte() }
        fun le32(o: Int, v: Int) {
            out[o] = (v and 0xFF).toByte(); out[o + 1] = ((v shr 8) and 0xFF).toByte()
            out[o + 2] = ((v shr 16) and 0xFF).toByte(); out[o + 3] = ((v shr 24) and 0xFF).toByte()
        }
        ascii(0, "RIFF"); le32(4, 36 + dataLen); ascii(8, "WAVE")
        ascii(12, "fmt "); le32(16, 16); le16(20, 1); le16(22, 1)
        le32(24, rate); le32(28, rate * 2); le16(32, 2); le16(34, 16)
        ascii(36, "data"); le32(40, dataLen)
        var p = 44
        for (v in pcm) { le16(p, v and 0xFFFF); p += 2 }
        return out
    }

    /** Claims a fresh file name (never overwrites an existing file) and writes the WAV into [dir]. */
    private fun writeNewWav(dir: File, base: String, bytes: ByteArray): File {
        var n = 1
        while (true) {
            val f = File(dir, "${base}_$n.wav")
            if (!f.exists()) {
                if (f.createNewFile()) {
                    try {
                        f.writeBytes(bytes)
                    } catch (e: Throwable) {
                        f.delete()
                        throw e
                    }
                    return f
                }
            }
            n++
            if (n > 10_000) throw IllegalStateException("не удалось подобрать свободное имя файла для $base")
        }
    }

    companion object {
        const val TARGET_RATE = 22_050
        const val TARGET_PEAK = 0.89
        const val FADE_IN_MS = 2
        const val FADE_OUT_MS = 10
    }
}