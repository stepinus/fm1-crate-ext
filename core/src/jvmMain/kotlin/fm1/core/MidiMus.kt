package fm1.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlin.coroutines.coroutineContext

/**
 * MidiMus-GPT v2 tokenizer (port of `midimus-v2/midigpt.py`, Apache-2.0).
 *
 * Sequence: [BOS] prompt words [SEP] music events [EOS]; each note is
 * SHIFT_k (k/12 beat since previous onset) TRK_t (0 melody / 1 bass) P_p D_d (d/12 beat).
 * Vocabulary: 5 special + SHIFT 0..48 + TRK 0/1 + P 0..127 + D 1..96 + `w:<text word>`.
 */
class MidiMusTokenizer(textVocab: List<String>) {
    val itos: List<String>
    val stoi: Map<String, Int>
    val vocabSize: Int

    init {
        val music = ArrayList<String>()
        for (k in 0..MAX_SHIFT) music += "SHIFT_$k"
        music += "TRK_0"; music += "TRK_1"
        for (p in 0..127) music += "P_$p"
        for (d in 1..MAX_DUR) music += "D_$d"
        itos = SPECIAL + music + textVocab.map { "w:$it" }
        stoi = itos.withIndex().associate { (i, s) -> s to i }
        vocabSize = itos.size
    }

    fun id(s: String): Int = stoi[s] ?: error("в словаре нет токена '$s'")
    val bos: Int get() = id("<bos>")
    val sep: Int get() = id("<sep>")
    val eos: Int get() = id("<eos>")
    val unk: Int get() = id("<unk>")

    fun encodeText(prompt: String): IntArray {
        val words = words(prompt)
        val out = IntArray(words.size + 2)
        out[0] = bos
        for ((i, w) in words.withIndex()) out[i + 1] = stoi["w:$w"] ?: unk
        out[out.size - 1] = sep
        return out
    }

    /** Encodes a loop's notes to token ids (round-trip/decoder tests; same ordering as Python). */
    fun encodeMidi(loop: MidiLoop): IntArray {
        data class N(val s: Int, val trk: Int, val p: Int, val d: Int)
        val notes = ArrayList<N>()
        for (part in loop.parts) for (n in part.notes) {
            val s = Math.round(n.startTick.toDouble() * GRID / loop.ticksPerBeat).toInt()
            val d = Math.round(n.durTick.toDouble() * GRID / loop.ticksPerBeat).toInt().coerceAtLeast(1)
            val trk = minOf(1, n.channel.coerceAtLeast(0))
            notes += N(s, trk, n.pitch.coerceIn(0, 127), d.coerceAtMost(MAX_DUR))
        }
        notes.sortWith(compareBy<N> { it.s }.thenBy { it.trk }.thenBy { it.p })
        val ids = ArrayList<Int>()
        var prev = 0
        for (n in notes) {
            var gap = n.s - prev
            while (gap > MAX_SHIFT) { ids += id("SHIFT_$MAX_SHIFT"); gap -= MAX_SHIFT }
            // Negative gaps (overlapping notes) clamp to SHIFT_0 — decoder only advances time forward.
            ids += id("SHIFT_${gap.coerceIn(0, MAX_SHIFT)}")
            ids += id("TRK_${n.trk}")
            ids += id("P_${n.p}")
            ids += id("D_${n.d.coerceIn(1, MAX_DUR)}")
            prev = maxOf(prev, n.s)
        }
        ids += eos
        return ids.toIntArray()
    }

    /** Decodes generated ids into a [MidiLoop] (480 PPQ, melody ch 0 program [melodyProgram], bass ch 1 GM 32). */
    fun decodeMidi(
        ids: IntArray,
        tempoBpm: Int,
        melodyProgram: Int = 0,
        id: String = "not-saved",
        name: String = "",
        barsOverride: Int? = null,
    ): MidiLoop {
        data class Raw(val start: Int, val trk: Int, val pitch: Int, val dur: Int)
        val raw = ArrayList<Raw>()
        var t = 0
        var trk = -1
        var pitch = -1
        for (i in ids) {
            val s = itos.getOrNull(i) ?: continue
            if (s == "<eos>") break
            when {
                s.startsWith("SHIFT_") -> { t += s.substring(6).toInt(); trk = -1; pitch = -1 }
                s.startsWith("TRK_") -> { trk = s.substring(4).toInt(); pitch = -1 }
                s.startsWith("P_") && trk >= 0 -> pitch = s.substring(2).toInt()
                s.startsWith("D_") && pitch >= 0 -> {
                    raw += Raw(t, trk, pitch, s.substring(2).toInt())
                    pitch = -1
                }
            }
        }
        val tickPerGrid = MidiLoop.PPQ / GRID // 40
        val melody = ArrayList<MidiLoopNote>()
        val bass = ArrayList<MidiLoopNote>()
        for (r in raw) {
            val (ch, dst) = if (r.trk == 1) 1 to bass else 0 to melody
            dst += MidiLoopNote(
                pitch = r.pitch.coerceIn(0, 127), velocity = 90,
                startTick = r.start * tickPerGrid, durTick = r.dur.coerceAtLeast(1) * tickPerGrid, channel = ch,
            )
        }
        val maxTick = raw.maxOfOrNull { it.start * tickPerGrid + it.dur * tickPerGrid } ?: 0
        val barTicks = MidiLoop.PPQ * 4
        val bars = barsOverride ?: maxOf(1, (maxTick + barTicks - 1) / barTicks)
        val parts = ArrayList<MidiLoopPart>()
        if (melody.isNotEmpty()) parts += MidiLoopPart("melody", 0, melodyProgram, melody)
        if (bass.isNotEmpty()) parts += MidiLoopPart("bass", 1, 32, bass)
        return MidiLoop(id = id, name = name, modelId = MidiLoopModels.MIDIMUS_V2, bars = bars, bpm = tempoBpm, parts = parts)
    }

    companion object {
        const val GRID = 12
        const val MAX_SHIFT = 48
        const val MAX_DUR = 96
        val SPECIAL: List<String> = listOf("<pad>", "<bos>", "<sep>", "<eos>", "<unk>")
        private val WORD_RX = Regex("[a-z#]+|\\d|[^\\sa-z\\d]")

        fun words(text: String): List<String> {
            val t = text.lowercase().replace("–", " - ")
            return WORD_RX.findAll(t).map { it.value }.toList()
        }

        /** Loads the bundled `midimus/text_vocab.json` resource (edit-safe for JVM/Android). */
        fun load(): MidiMusTokenizer {
            val cl = Thread.currentThread().contextClassLoader ?: MidiMusTokenizer::class.java.classLoader
            val stream = cl?.getResourceAsStream("midimus/text_vocab.json")
                ?: MidiMusTokenizer::class.java.getResourceAsStream("/midimus/text_vocab.json")
                ?: error("в ресурсах нет midimus/text_vocab.json")
            val text = stream.use { it.readBytes().toString(Charsets.UTF_8) }
            val vocab: List<String> = Json { ignoreUnknownKeys = true }.decodeFromString(text)
            return MidiMusTokenizer(vocab)
        }
    }
}

/**
 * Deterministic PRNG for sampling (SplitMix64). Same seed gives the same token stream on every
 * run and device — the honest guarantee behind «Повторить с тем же seed».
 */
class MidiLoopRng(seed: Long) {
    private var state: Long = seed xor 0x9E3779B97F4A7C15UL.toLong()

    fun nextLong(): Long {
        state += 0x9E3779B97F4A7C15UL.toLong()
        var z = state
        z = (z xor (z ushr 30)) * 0xBF58476D1CE4E5B9UL.toLong()
        z = (z xor (z ushr 27)) * 0x94D049BB133111EBUL.toLong()
        return z xor (z ushr 31)
    }

    /** Uniform double in [0, 1). */
    fun nextDouble(): Double = (nextLong() ushr 11).toDouble() * (1.0 / 9007199254740992.0)

    /** Samples one index from unnormalised [logits] (softmax with temperature, no top-k). */
    fun sampleLogits(logits: FloatArray, temperature: Double = 1.0, topK: Int = 0): Int {
        require(logits.isNotEmpty())
        val t = if (temperature.isFinite() && temperature > 0.0) temperature else 1.0
        var max = Double.NEGATIVE_INFINITY
        for (v in logits) { val x = v / t; if (x > max) max = x }
        val probs = DoubleArray(logits.size)
        var sum = 0.0
        for (i in logits.indices) {
            val x = logits[i] / t
            val p = if (x.isNaN()) 0.0 else kotlin.math.exp(x - max)
            probs[i] = p; sum += p
        }
        if (!(sum > 0.0) || sum.isInfinite()) return (logits.indices).maxByOrNull { logits[it] } ?: 0
        var cutoff = Double.NEGATIVE_INFINITY
        if (topK in 1..logits.size) {
            val sorted = logits.sortedArrayDescending()
            cutoff = sorted[topK - 1] / t
        }
        var total = 0.0
        for (i in probs.indices) {
            if (logits[i] / t < cutoff) { probs[i] = 0.0; continue }
            total += probs[i]
        }
        var r = nextDouble() * total
        var acc = 0.0
        for (i in probs.indices) {
            acc += probs[i]
            if (r < acc) return i
        }
        // Fallback: last index with non-zero probability.
        for (i in probs.indices.reversed()) if (probs[i] > 0.0) return i
        return 0
    }
}

/** Runtime state of the KV-cache inference engine (owned by the app's ONNX engine). */
interface MidiMusState

/** Result of prompt prefill: KV-cache state + logits for the last prompt token. */
data class MidiMusPrefill(val state: MidiMusState, val logits: FloatArray)

/** On-device inference runtime: prefill the prompt, then feed one token at a time. */
interface MidiMusRuntime : AutoCloseable {
    suspend fun prefill(ids: IntArray): MidiMusPrefill
    suspend fun next(state: MidiMusState, token: Int, pos: Int): FloatArray
    override fun close()
}

/** Opens a fresh runtime (loads the ONNX model into memory); null when the model isn't downloaded. */
fun interface MidiMusRuntimeFactory {
    fun open(): MidiMusRuntime?
}

/** Builds the MidiMus text prompt from the form/chat parameters (keeps user prompt verbatim). */
object MidiMusPrompt {
    private val GM: List<Pair<String, Int>> = listOf(
        "electric piano" to 4, "piano" to 0, "vibraphone" to 11, "organ" to 19, "accordion" to 21,
        "nylon" to 24, "steel" to 25, "electric guitar" to 27, "guitar" to 25, "synth bass" to 38,
        "acoustic bass" to 32, "violin" to 40, "cello" to 42, "harp" to 46, "string" to 48,
        "choir" to 52, "trumpet" to 56, "trombone" to 57, "french horn" to 60, "brass" to 61,
        "sax" to 65, "oboe" to 68, "clarinet" to 71, "flute" to 73, "ocarina" to 79,
        "square" to 80, "sawtooth" to 81, "new age" to 88, "warm" to 89, "bowed" to 92,
    )

    /** First instrument named in [prompt] → GM program of the melody track (same as generate.py). */
    fun melodyProgram(prompt: String): Int {
        val t = prompt.lowercase()
        var bestPos = Int.MAX_VALUE
        var bestLen = 0
        var bestProg = 0
        for ((k, p) in GM) {
            val i = t.indexOf(k)
            if (i < 0) continue
            if (i < bestPos || (i == bestPos && k.length > bestLen)) { bestPos = i; bestLen = k.length; bestProg = p }
        }
        return bestProg
    }

    private val BPM_RX = Regex("(\\d+)\\s*(?:BPM|beats per minute)", RegexOption.IGNORE_CASE)

    fun bpmInPrompt(prompt: String): Int? = BPM_RX.find(prompt)?.groupValues?.get(1)?.toIntOrNull()

    /** Exactly what is fed to the tokenizer; params missing from a custom prompt are appended as a clause. */
    fun build(request: MidiLoopGenerateRequest): String {
        val raw = request.prompt.trim()
        val base = raw.trimEnd('.', '!', ' ').ifBlank { "A short electronic loop" }
        val lower = base.lowercase()
        val sb = StringBuilder(base)
        val key = request.key.trim()
        val scale = request.scale.trim().lowercase()
        if ((key.isNotEmpty() && !lower.contains(key.lowercase())) || (scale.isNotEmpty() && !lower.contains(scale))) {
            val tonic = listOf(key, scale).filter { it.isNotBlank() }.joinToString(" ")
            if (tonic.isNotBlank()) sb.append(" in ").append(tonic)
        }
        if (request.bpm > 0 && bpmInPrompt(base) == null) sb.append(", ").append(request.bpm).append(" BPM")
        val inst = request.instrument.trim()
        if (inst.isNotEmpty() && !lower.contains(inst.lowercase())) sb.append(", on ").append(inst)
        if (request.noteCount > 0) sb.append(", ").append(request.noteCount).append(" notes")
        return sb.toString().trimEnd() + "."
    }
}

/**
 * On-device MidiMus-GPT v2 loop model: builds the prompt, runs the ONNX KV-cache runtime, samples
 * with a deterministic seed, decodes tokens to a [MidiLoop] and slices it to the requested bars.
 * The runtime is opened for one generation and closed right after (one model in memory). Failures
 * are honest ([MidiLoopGenerateResult.error]), including "model not downloaded".
 */
class MidiMusGenerator(
    private val runtimeFactory: MidiMusRuntimeFactory,
    private val tokenizer: MidiMusTokenizer = MidiMusTokenizer.load(),
    private val maxNewTokens: Int = 600,
) : MidiLoopModel {
    override val id: String = MidiLoopModels.MIDIMUS_V2
    override val capabilities: MidiLoopCapabilities = MidiLoopCatalog.MIDIMUS_V2

    override suspend fun generate(
        request: MidiLoopGenerateRequest,
        progress: (Float) -> Unit,
        cancelled: () -> Boolean,
    ): MidiLoopGenerateResult = withContext(Dispatchers.Default) {
        val err = MidiLoopCatalog.validate(request, capabilities)
        if (err != null) return@withContext MidiLoopGenerateResult(false, error = err)
        if (cancelled()) return@withContext MidiLoopGenerateResult(false, error = "Генерация отменена")
        val prompt = MidiMusPrompt.build(request)
        val promptIds = tokenizer.encodeText(prompt)
        val runtime = try {
            runtimeFactory.open()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return@withContext MidiLoopGenerateResult(false, error = "ONNX-модель не загружена: ${(e.message ?: e::class.simpleName ?: "ошибка").take(200)}")
        } ?: return@withContext MidiLoopGenerateResult(false, error = "Модель MidiMus-GPT v2 не скачана. Скачай её в разделе «Лупы (MIDI)» (48 МБ, ONNX).")
        try {
            progress(0.05f)
            val prefill = runtime.prefill(promptIds)
            val state = prefill.state
            val rng = MidiLoopRng(request.seed)
            val out = ArrayList<Int>()
            val limit = minOf(maxNewTokens, 1024 - promptIds.size, 1024)
            var logits = prefill.logits
            var pos = promptIds.size
            for (step in 0 until limit) {
                coroutineContext.ensureActive()
                if (cancelled()) return@withContext MidiLoopGenerateResult(false, error = "Генерация отменена")
                val tok = rng.sampleLogits(logits, temperature = 1.0, topK = 0)
                out += tok
                if (tok == tokenizer.eos) break
                logits = runtime.next(state, tok, pos)
                pos += 1
                if (step % 8 == 0) progress((0.05f + 0.85f * (step + 1) / limit).coerceAtMost(0.9f))
            }
            progress(0.92f)
            val ids = out.toIntArray()
            val prog = MidiMusPrompt.melodyProgram(prompt)
            val decoded = tokenizer.decodeMidi(ids, tempoBpm = request.bpm, melodyProgram = prog).let { MidiLoopOps.sliceBars(it, request.bars) }
            if (decoded.noteCount == 0) {
                return@withContext MidiLoopGenerateResult(false, error = "MidiMus не сгенерировала нот (seed ${request.seed}); попробуй другой seed или промпт")
            }
            val loop = decoded.copy(
                id = "not-saved",
                name = "MidiMus-GPT v2 ${request.bars} такта, ${request.bpm} BPM, seed ${request.seed}",
                modelId = id, bpm = request.bpm, key = request.key, scale = request.scale,
                style = request.style, prompt = request.prompt, instrument = request.instrument, requestedNotes = request.noteCount,
                heat = request.heat, fill = request.fill, seed = request.seed,
                tags = listOf("midimus-v2", "melody", "bass") + request.key.trim().takeIf { it.isNotBlank() }?.let { listOf(it) }.orEmpty(),
                createdAt = System.currentTimeMillis(),
            )
            progress(1f)
            MidiLoopGenerateResult(true, loop = loop)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            MidiLoopGenerateResult(false, error = "Ошибка генерации MidiMus: ${(e.message ?: e::class.simpleName ?: "ошибка").take(240)}")
        } finally {
            runCatching { runtime.close() }
        }
    }
}