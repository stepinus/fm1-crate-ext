package fm1.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.text.Normalizer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * TinyAudio-MF 2-second int8/fp16-weight ONNX export (community, MIT; base junxiliu/TinyAudio, MIT).
 *
 * 3 ONNX graphs + Ettin tokenizer files, ~128.1 MB, downloaded on demand into
 * `filesDir/models/tinyaudio-mf2s`; never bundled in the APK. Output: 2.0 s mono 44.1 kHz
 * (`[1,1,88200]`); the assistant tool trims it to one shot and post-processes it to the
 * 22.05 kHz 16-bit Samples inbox WAV.
 */
object TinyAudioManifest {
    const val DIR = "models/tinyaudio-mf2s"
    const val VERSION = "mf-2s"
    const val SIZE_LABEL = "128 МБ"
    const val SAMPLE_RATE = 44_100
    const val AUDIO_SAMPLES = 88_200
    const val PROMPT_MAX_LENGTH = 77
    const val LATENT_SEQ = 87
    const val LATENT_DIM = 64
    private const val BASE =
        "https://huggingface.co/emojiiii98/magekit-tinyaudio-mf-2s-webgpu-onnx/resolve/main"

    val FILES: List<ModelFileSpec> = listOf(
        ModelFileSpec("text_encoder.onnx", "$BASE/onnx/text_encoder.onnx", 32_566_522L,
            "cc0855f92a22d85abd75c5a6802c7eb9f2f0be4d2088542c07ffdf6c812abbf1"),
        ModelFileSpec("meanflow_step.onnx", "$BASE/onnx/meanflow_step.onnx", 50_896_328L,
            "16a78173d05a14a8087a4497077c60b3713f711ff5ad1d88ba5f755706bcae0a"),
        ModelFileSpec("vae_decode.onnx", "$BASE/onnx/vae_decode.onnx", 42_546_076L,
            "a50a4245f035a117ccd5e5ad8022a2ee87f5e7a939fa0cf4f821d81ae841e68c"),
        ModelFileSpec("tokenizer.json", "$BASE/tokenizer.json", 2_132_967L,
            "9fd55248d51d33976b324fc11592e28071da7d41e0e9401dfb7082e30574b7b1"),
        ModelFileSpec("tokenizer_config.json", "$BASE/tokenizer_config.json", 20_810L,
            "3cd2017ff46d0a527e5d39cae39272eccfa1f19bb9f89b05d166aab2e38354e2"),
        ModelFileSpec("special_tokens_map.json", "$BASE/special_tokens_map.json", 694L,
            "ea97ecdbcc73713039d8d64dbb05e3689495c96657fbd9a18f5bed381be81049"),
        ModelFileSpec("pipeline.json", "$BASE/pipeline.json", 743L,
            "c34ef58117a5b1735e54f6143de0a72a66e9e629e6131d54ab40da7a0605cbbb"),
    )
    val TOTAL_BYTES: Long = FILES.sumOf { it.sizeBytes }
}

/** On-demand store for the TinyAudio-MF files: same `.part` + size + SHA-256 + atomic logic as tinygroove. */
class TinyAudioModelStore(
    val dir: File,
    val specs: List<ModelFileSpec> = TinyAudioManifest.FILES,
    fetch: ModelFetcher = defaultModelFetcher,
) {
    private val inner = TinyGrooveModelStore(dir, specs, fetch)
    val totalBytes: Long get() = inner.totalBytes
    fun ready(): Boolean = inner.ready()
    fun present(): Boolean = inner.present()
    fun presentBytes(): Long = inner.presentBytes()
    suspend fun ensure(
        progress: (done: Long, total: Long, file: String) -> Unit = { _, _, _ -> },
        cancelled: () -> Boolean = { false },
    ): Long = inner.ensure(progress, cancelled)
}

/** Result of a texture generator: mono floats in -1..1 at [sampleRate] Hz (44.1 kHz, 2.0 s for TinyAudio-MF). */
data class TextureGenerateResult(
    val ok: Boolean,
    val samples: DoubleArray = DoubleArray(0),
    val sampleRate: Int = TinyAudioManifest.SAMPLE_RATE,
    val error: String? = null,
)

/** One texture request: free-text prompt + noise seed (TinyAudio-MF is 2 s, 1 step, CFG internal). */
data class TextureGenerateRequest(
    val prompt: String,
    val seed: Long = 0,
)

/** On-device texture generator implemented in the app (TinyAudioEngine over ONNX Runtime Android). */
fun interface TextureGenerator {
    suspend fun generate(request: TextureGenerateRequest): TextureGenerateResult
}

/** One-shot trimming and shared WAV post-processing for generated textures. */
object TinyAudioPost {
    const val MIN_DURATION_MS = 80
    const val RMS_FRAME_MS = 5
    const val TAIL_MS = 20
    /** -45 dBFS linear amplitude. */
    private const val ABS_FLOOR = 0.005623413251903491

    /**
     * Trims a generated clip to one shot: 5 ms RMS frames, the last frame whose RMS is at least
     * `max(peak*0.02, -45 dBFS)` — i.e. the frame must be above BOTH the peak-relative gate and the
     * absolute noise floor — plus a 20 ms tail, at least 80 ms, and clamped to [durationMs].
     * Returns an empty array for silence.
     */
    fun trimOneShot(samples: DoubleArray, sampleRate: Int, durationMs: Int): DoubleArray {
        if (samples.isEmpty() || sampleRate <= 0) return DoubleArray(0)
        val frameLen = max(1, sampleRate * RMS_FRAME_MS / 1000)
        val frames = (samples.size + frameLen - 1) / frameLen
        val rms = DoubleArray(frames)
        var peakRms = 0.0
        for (f in 0 until frames) {
            val from = f * frameLen
            val to = min(samples.size, from + frameLen)
            var sum = 0.0
            for (i in from until to) {
                val v = if (samples[i].isFinite()) samples[i] else 0.0
                sum += v * v
            }
            val r = sqrt(sum / max(1, to - from))
            rms[f] = r
            if (r > peakRms) peakRms = r
        }
        if (peakRms <= 1e-6) return DoubleArray(0)
        val threshold = max(peakRms * 0.02, ABS_FLOOR)
        var last = -1
        for (f in 0 until frames) if (rms[f] >= threshold) last = f
        if (last < 0) return DoubleArray(0)
        val wantMs = durationMs.coerceIn(200, 2000).coerceAtMost((samples.size * 1000L / sampleRate).toInt().coerceAtLeast(0))
        val minMs = min(MIN_DURATION_MS, wantMs)
        val tail = sampleRate * TAIL_MS / 1000
        val endFromTail = (last + 1) * frameLen + tail
        var end = max(endFromTail, sampleRate * minMs / 1000)
        end = min(end, min(samples.size, sampleRate * wantMs / 1000))
        if (end <= 0) return DoubleArray(0)
        return DoubleArray(end) { i ->
            val v = samples[i]
            if (v.isFinite()) v else 0.0
        }
    }
}

/**
 * Exact port of the Hugging Face fast tokenizer from TinyAudio's `tokenizer.json`:
 * NFC normalizer, ByteLevel pre-tokenizer (add_prefix_space=false, use_regex=true GPT-2 regex),
 * GPT-2 byte-to-unicode alphabet, BPE (vocab 50280, merges 50009), 116 added tokens, and the
 * `[CLS] A [SEP]` template with truncation to 77 and padding to 77 with id 50283.
 */
class EttinBpeTokenizer private constructor(
    private val vocab: Map<String, Int>,
    private val idToToken: Map<Int, String>,
    private val mergeRanks: Map<String, Int>,
    private val added: List<AddedToken>,
) {
    data class AddedToken(
        val content: String,
        val id: Int,
        val special: Boolean = false,
        val lstrip: Boolean = false,
        val rstrip: Boolean = false,
        val singleWord: Boolean = false,
        val normalized: Boolean = true,
    )

    data class Encoded(val ids: IntArray, val attentionMask: IntArray, val tokens: List<String>)

    private val addedByLength: List<AddedToken> = added.filter { it.content.isNotEmpty() }
        .sortedWith(compareByDescending<AddedToken> { it.content.length }.thenBy { it.id })
    private val clsId = added.firstOrNull { it.content == "[CLS]" }?.id ?: 50281
    private val sepId = added.firstOrNull { it.content == "[SEP]" }?.id ?: 50282
    private val padId = added.firstOrNull { it.content == "[PAD]" }?.id ?: 50283
    private val unkId = added.firstOrNull { it.content == "[UNK]" }?.id ?: 50280

    /** Encodes [text] to exactly [maxLength] ids (default 77) with [CLS] / [SEP] and padding. */
    fun encode(text: String, maxLength: Int = TinyAudioManifest.PROMPT_MAX_LENGTH): Encoded {
        val content = encodeContent(text).take((maxLength - 2).coerceAtLeast(0))
        val ids = IntArray(maxLength) { padId }
        val mask = IntArray(maxLength) { 0 }
        ids[0] = clsId
        mask[0] = 1
        var pos = 1
        for (id in content) {
            if (pos >= maxLength - 1) break
            ids[pos] = id
            mask[pos] = 1
            pos++
        }
        if (pos < maxLength) {
            ids[pos] = sepId
            mask[pos] = 1
            pos++
        }
        val toks = ids.map { idToToken[it] ?: "[PAD]" }
        return Encoded(ids, mask, toks)
    }

    /** Word-piece ids WITHOUT [CLS]/[SEP]/padding. */
    fun encodeContent(text: String): List<Int> {
        val normalized = Normalizer.normalize(text, Normalizer.Form.NFC)
        val out = ArrayList<Int>()
        // Added tokens are split out first (isolated, longest match); everything else goes through
        // the ByteLevel pre-tokenizer + BPE.
        var i = 0
        val plain = StringBuilder()
        fun flushPlain() {
            if (plain.isNotEmpty()) {
                out += encodePlain(plain.toString())
                plain.setLength(0)
            }
        }
        while (i < normalized.length) {
            val hit = matchAdded(normalized, i)
            if (hit != null) {
                flushPlain()
                out += hit.id
                i += hit.content.length
            } else {
                plain.append(normalized[i])
                i++
            }
        }
        flushPlain()
        return out
    }

    private fun matchAdded(text: String, at: Int): AddedToken? {
        for (t in addedByLength) {
            if (!text.startsWith(t.content, at)) continue
            if (!t.normalized && t.special) {
                // still matched literally; NFC did not touch ASCII special tokens
            }
            if (t.singleWord) {
                val beforeAlnum = at > 0 && isWordChar(text[at - 1])
                val end = at + t.content.length
                val afterAlnum = end < text.length && isWordChar(text[end])
                if (beforeAlnum || afterAlnum) continue
            }
            return t
        }
        return null
    }

    private fun isWordChar(c: Char): Boolean = c.isLetterOrDigit() || c == '_'

    private fun encodePlain(text: String): List<Int> {
        if (text.isEmpty()) return emptyList()
        val ids = ArrayList<Int>()
        for (m in PRETOKEN_RE.findAll(text)) {
            val piece = m.value
            if (piece.isEmpty()) continue
            val mapped = buildString {
                for (b in piece.toByteArray(Charsets.UTF_8)) append(byteToChar[b.toInt() and 0xFF])
            }
            for (sym in bpeSymbols(mapped)) {
                ids += vocab[sym] ?: added.firstOrNull { it.content == sym }?.id ?: unkId
            }
        }
        return ids
    }

    private fun bpeSymbols(mapped: String): List<String> {
        var symbols = mapped.map { it.toString() }.toMutableList()
        if (symbols.size <= 1) return symbols
        while (symbols.size > 1) {
            var bestRank = Int.MAX_VALUE
            var bestIdx = -1
            for (i in 0 until symbols.size - 1) {
                val rank = mergeRanks[symbols[i] + " " + symbols[i + 1]]
                if (rank != null && rank < bestRank) {
                    bestRank = rank
                    bestIdx = i
                }
            }
            if (bestIdx < 0) break
            val a = symbols[bestIdx]
            val b = symbols[bestIdx + 1]
            val merged = a + b
            val next = ArrayList<String>(symbols.size)
            var i = 0
            while (i < symbols.size) {
                if (i + 1 < symbols.size && symbols[i] == a && symbols[i + 1] == b) {
                    next += merged
                    i += 2
                } else {
                    next += symbols[i]
                    i++
                }
            }
            symbols = next
        }
        return symbols
    }

    companion object {
        /** GPT-2/ByteLevel regex used by HF `tokenizers` when `use_regex=true`. */
        private val PRETOKEN_RE: kotlin.text.Regex = kotlin.text.Regex(
            "'s|'t|'re|'ve|'m|'ll|'d| ?\\p{L}+| ?\\p{N}+| ?[^\\s\\p{L}\\p{N}]+|\\s+(?!\\S)|\\s+",
        )

        /** GPT-2 byte -> unicode char table (bytes_to_unicode from the original encoder). */
        val byteToChar: CharArray = run {
            val out = CharArray(256)
            val direct = BooleanArray(256)
            val visible = ArrayList<Int>()
            visible += 33..126
            visible += 161..172
            visible += 174..255
            for (b in visible) {
                out[b] = b.toChar()
                direct[b] = true
            }
            var n = 0
            for (b in 0 until 256) {
                if (!direct[b]) {
                    out[b] = (256 + n).toChar()
                    n++
                }
            }
            out
        }

        private val json = Json { ignoreUnknownKeys = true }

        fun fromFile(file: File): EttinBpeTokenizer = fromJson(file.readText())

        fun fromJson(text: String): EttinBpeTokenizer {
            val root = json.parseToJsonElement(text).jsonObject
            val model = root.getValue("model").jsonObject
            val vocab = HashMap<String, Int>(60000)
            for ((k, v) in model.getValue("vocab").jsonObject) {
                val id = v.jsonPrimitive.intOrNull ?: continue
                vocab[k] = id
            }
            val idToToken = HashMap<Int, String>(70000)
            for ((k, v) in vocab) idToToken[v] = k
            val ranks = HashMap<String, Int>(60000)
            val merges = model["merges"] as? JsonArray
            if (merges != null) {
                var rank = 0
                for (el in merges) {
                    val s = when (el) {
                        is JsonPrimitive -> el.contentOrNull ?: continue
                        is JsonArray -> el.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.joinToString(" ")
                        else -> continue
                    }
                    // "a b" (new HF format) or a [a, b] pair. Byte-level tokens never contain spaces.
                    val idx = s.lastIndexOf(' ')
                    if (idx <= 0) continue
                    val pair = s.substring(0, idx) + " " + s.substring(idx + 1)
                    ranks.putIfAbsent(pair, rank)
                    rank++
                }
            }
            val added = ArrayList<AddedToken>()
            val addedArr = root["added_tokens"] as? JsonArray
            if (addedArr != null) {
                for (el in addedArr) {
                    val o = el.jsonObject
                    val content = o["content"]?.jsonPrimitive?.contentOrNull ?: continue
                    val id = o["id"]?.jsonPrimitive?.intOrNull ?: continue
                    added += AddedToken(
                        content = content,
                        id = id,
                        special = o["special"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() ?: false,
                        lstrip = o["lstrip"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() ?: false,
                        rstrip = o["rstrip"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() ?: false,
                        singleWord = o["single_word"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() ?: false,
                        normalized = o["normalized"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() ?: true,
                    )
                }
            }
            // Added tokens also resolve as literal tokens in outputs.
            for (t in added) idToToken.putIfAbsent(t.id, t.content)
            return EttinBpeTokenizer(vocab, idToToken, ranks, added)
        }
    }
}