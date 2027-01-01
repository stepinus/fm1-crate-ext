package fm1.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.math.exp
import kotlin.math.tanh

/**
 * OptimAI Drums Edge — on-device 2026 drum pattern generator (https://huggingface.co/optimainetwork/OptimAI-Drums-Edge,
 * Apache-2.0). The whole model is one 453,380-byte file `drums.bin` (bundled in core jvmMain resources as
 * `drums_edge/drums.bin`, inside the APK, no download, no WebView, no network, no keys).
 *
 * Exact Kotlin port of the 50-line numpy reference `example.py` (`Drummer.play`):
 *  - input: style one-hot among the 22 styles in the file header, `(bpm - 110) / 40`, fill 0/1;
 *  - 2-layer GRU (hidden 192): per sixteenth step the previous 9 drums' (hit, loudness, lateness),
 *    the step one-hot (32 steps) and the 3 control values feed both layers;
 *  - `hit` head decides each drum (chain-aware: drum d sees the decisions of drums < d), scaled by `heat`;
 *  - `feel` head produces 16-bin categoricals for loudness and lateness (microtiming) per drum.
 *  - PRNG: numpy `default_rng(seed)` = SeedSequence + PCG64 (XSL-RR 128/64), reproduced bit-exactly
 *    (including `Generator.random()` = `(next_u64 >> 11) * 2^-53` and `choice(p)` = searchsorted on the
 *    normalized CDF with side='right'). Same seed + style + bpm + heat + fill + bar => same pattern.
 *  - 2 bars = 32 sixteenths in 4/4; [generate] keeps one 16-step bar (`bar` 1 or 2) as 9 class masks
 *    compatible with [MagentaPattern] (`kick, snare, hat_closed, hat_open, tom_low, tom_mid, tom_high,
 *    crash, ride`) and the FM-1 kit mapping [MagentaPattern.KIT_MAP].
 */
object DrumsEdge {
    /** Drum classes of the model, in tensor / output order (identical to [MagentaPattern.CLASSES]). */
    val CLASSES: List<String> = MagentaPattern.CLASSES

    /** Model drum names from the `drums.bin` header; index-aligned with [CLASSES]. */
    val DRUMS: List<String> = listOf("kick", "snare", "hat", "open", "low tom", "mid tom", "high tom", "crash", "ride")

    /** Model -> Magenta class label (same order). */
    val DRUM_TO_CLASS: Map<String, String> = DRUMS.zip(CLASSES).toMap()

    /** Styles the model plays well (README: "the ones it heard enough of"), used by the UI. */
    val STYLES: List<String> = listOf("rock", "funk", "jazz", "latin", "hiphop", "soul", "afrocuban", "neworleans")

    /** Every style name in the model's header (one-hot order); styles outside [STYLES] had few/no examples. */
    val ALL_STYLES: List<String> = listOf(
        "afrobeat", "afrocuban", "blues", "country", "dance", "funk", "gospel", "highlife", "hiphop", "jazz",
        "latin", "middleeastern", "neworleans", "pop", "punk", "reggae", "rock", "soul", "lofi", "house",
        "trap", "dnb",
    )

    const val STEPS_PER_BAR = 16
    const val GENERATED_BARS = 2
    const val GENERATED_STEPS = STEPS_PER_BAR * GENERATED_BARS
    const val HIDDEN = 192
    const val BINS = 16
    const val MODEL_BYTES = 453_380
    const val MODEL_SHA256 = "4f1a18679d81de5937037cdf87c0526f29490fdd1a418a1bda40075880f11ac3"
    const val RESOURCE_PATH = "drums_edge/drums.bin"

    const val BPM_MIN = 60.0
    const val BPM_MAX = 200.0
    const val DEFAULT_BPM = 110.0
    const val HEAT_MIN = 0.1
    const val HEAT_MAX = 2.0
    const val DEFAULT_HEAT = 0.9

    val SEED_NOTE: String =
        "seed — детерминированный PRNG numpy PCG64 (SeedSequence); одинаковые style/bpm/heat/fill/seed/bar дают " +
            "тот же паттерн. Генерация полностью на устройстве: модель OptimAI Drums Edge (Apache-2.0, 453 КБ) в APK, без сети и ключей."

    fun styleOf(style: String): String? = style.trim().lowercase().takeIf { it in ALL_STYLES }

    /** One stroke of the generated groove. [loudness] 0..1, [lateness] is a share of a sixteenth (-0.5..+0.5). */
    data class Stroke(
        val drum: String,
        val cls: String,
        val loudness: Double,
        val lateness: Double,
    ) {
        /** MIDI-style velocity 1..127 (1 for the quietest stroke). */
        val velocity: Int get() = (loudness * 127.0 + 0.5).toInt().coerceIn(1, 127)
    }

    /**
     * Result of one generation: the raw 32-step groove plus the 9x16 mask of the selected bar and the
     * full 9x32 masks. `masks` uses the [MagentaPattern.CLASSES] keys so [MagentaPattern.kitTargets],
     * [GeneratedPattern] and `fm1_template_apply` work unchanged.
     */
    data class Pattern(
        val style: String,
        val bpm: Double,
        val heat: Double,
        val fill: Boolean,
        val seed: Long,
        val bar: Int,
        /** 32 sixteenths (2 bars of 4/4), each with its strokes in drum order. */
        val steps: List<List<Stroke>>,
        /** Class -> 32-bit mask (bit i = step i of the 2 bars). */
        val masks32: Map<String, Int>,
        /** Class -> 16-bit mask of the selected bar (bit i = step i of the bar). */
        val masks: Map<String, Int>,
        /** Class -> 16 velocities (0 = no hit) of the selected bar. */
        val velocities: Map<String, List<Int>>,
        /** Class -> 16 lateness values (share of a sixteenth; 0.0 when off) of the selected bar. */
        val lateness: Map<String, List<Double>>,
        val stepsOn: Int,
        val seedNote: String = SEED_NOTE,
    ) {
        /** 16 booleans (0/1) of [cls]'s mask, step 0 = bit 0. */
        fun stepsOf(cls: String): List<Int> = MagentaPattern.stepsOf(masks[cls] ?: 0)
    }

    /** Loads `drums_edge/drums.bin` from the classpath (core jvmMain resources, packed into the APK). */
    fun loadModelBytes(): ByteArray {
        val cl = Thread.currentThread().contextClassLoader ?: DrumsEdge::class.java.classLoader
        val stream = cl?.getResourceAsStream(RESOURCE_PATH)
            ?: DrumsEdge::class.java.classLoader?.getResourceAsStream(RESOURCE_PATH)
            ?: error("модель Drums Edge не найдена в ресурсах ($RESOURCE_PATH)")
        return stream.use { it.readBytes() }
    }

    /** Parsed model: header (styles, drums, tensor layout) + 8-bit weights with 32-bit row scales. */
    class Model(bytes: ByteArray) {
        val styles: List<String>
        val drums: List<String>
        val hidden: Int
        val bins: Int
        val steps: Int
        val tensors: Map<String, Tensor>

        /** One tensor decoded to float32 values widened to double (same as numpy float32 weights @ float64 inputs). */
        class Tensor(val shape: List<Int>, val rows: Int, val cols: Int, val values: DoubleArray, val scale: FloatArray = FloatArray(0)) {
            /** Row-major matrix row [r]; for a 1-D tensor rows = 1. */
            fun row(r: Int): DoubleArray = values.copyOfRange(r * cols, r * cols + cols)
            operator fun get(r: Int, c: Int): Double = values[r * cols + c]
        }

        init {
            require(bytes.size >= 4) { "drums.bin слишком короткий" }
            val headerLen = (bytes[0].toLong() and 0xFF) or ((bytes[1].toLong() and 0xFF) shl 8) or
                ((bytes[2].toLong() and 0xFF) shl 16) or ((bytes[3].toLong() and 0xFF) shl 24)
            require(headerLen in 0..(bytes.size - 4).toLong()) { "некорректная длина заголовка drums.bin" }
            val headerText = bytes.copyOfRange(4, 4 + headerLen.toInt()).toString(Charsets.UTF_8)
            val head = Json.parseToJsonElement(headerText).jsonObject
            hidden = head["hidden"]?.jsonPrimitive?.int ?: HIDDEN
            bins = head["bins"]?.jsonPrimitive?.int ?: BINS
            steps = head["steps"]?.jsonPrimitive?.int ?: GENERATED_STEPS
            styles = head["styles"]!!.jsonArray.map { it.jsonPrimitive.content }
            drums = head["drums"]!!.jsonArray.map { it.jsonPrimitive.content }
            val payloadStart = 4 + headerLen.toInt()
            val parsed = LinkedHashMap<String, Tensor>()
            val tensorsObj: JsonObject = head["tensors"]!!.jsonObject
            for ((name, el) in tensorsObj) {
                val obj = el.jsonObject
                val shape = obj["shape"]!!.jsonArray.map { it.jsonPrimitive.int }
                val at = obj["at"]!!.jsonPrimitive.long.toInt()
                val rows = if (shape.size > 1) shape[0] else 1
                val width = if (shape.size > 1) shape[1] else shape[0]
                val start = payloadStart + at
                require(start >= 0 && start + rows * 4 + rows * width <= bytes.size) { "тензор $name за пределами drums.bin" }
                val scales = FloatArray(rows)
                for (r in 0 until rows) {
                    val o = start + r * 4
                    val bits = (bytes[o].toInt() and 0xFF) or ((bytes[o + 1].toInt() and 0xFF) shl 8) or
                        ((bytes[o + 2].toInt() and 0xFF) shl 16) or ((bytes[o + 3].toInt() and 0xFF) shl 24)
                    scales[r] = Float.fromBits(bits)
                }
                val values = DoubleArray(rows * width)
                val wob = start + rows * 4
                for (r in 0 until rows) {
                    val s = scales[r].toDouble()
                    val base = r * width
                    for (c in 0 until width) {
                        values[base + c] = bytes[wob + base + c].toDouble() * s
                    }
                }
                parsed[name] = Tensor(shape, rows, width, values, scales)
            }
            tensors = parsed
        }

        fun requireTensor(name: String): Tensor = tensors[name] ?: error("в drums.bin нет тензора $name")
    }

    /** Lazily parsed bundled model. */
    val model: Model by lazy { Model(loadModelBytes()) }

    /**
     * Exact port of `Drummer.play`: validates the inputs against the model and returns 32 steps of strokes.
     */
    fun play(
        style: String = "rock",
        bpm: Double = DEFAULT_BPM,
        heat: Double = DEFAULT_HEAT,
        fill: Boolean = false,
        seed: Long = 0,
        model: Model = this.model,
    ): List<List<Stroke>> {
        val s = styleOf(style) ?: throw IllegalArgumentException(
            "неизвестный style '$style'. Допустимые: ${ALL_STYLES.joinToString(", ")}")
        require(bpm.isFinite() && bpm in BPM_MIN..BPM_MAX) { "bpm должен быть ${BPM_MIN.toInt()}..${BPM_MAX.toInt()}, получено $bpm" }
        require(heat.isFinite() && heat in HEAT_MIN..HEAT_MAX) { "heat должен быть $HEAT_MIN..$HEAT_MAX, получено $heat" }
        require(seed >= 0) { "seed должен быть неотрицательным целым (0..${Long.MAX_VALUE}), получено $seed" }
        require(styleIndex(model, s) >= 0) { "стиль $s отсутствует в заголовке drums.bin" }

        val hidden = model.hidden
        val bins = model.bins
        val steps = model.steps
        val count = model.drums.size
        require(count == CLASSES.size && hidden == HIDDEN && bins == BINS && steps == GENERATED_STEPS) {
            "неожиданная архитектура drums.bin: drums=$count hidden=$hidden bins=$bins steps=$steps"
        }

        val rng = DrumsEdgeRng(seed)
        val w = model.tensors
        val chain = model.requireTensor("chain")
        val hitW = model.requireTensor("hit.weight")
        val hitB = model.requireTensor("hit.bias")
        val feelW = model.requireTensor("feel.weight")
        val feelB = model.requireTensor("feel.bias")

        val styleCount = model.styles.size
        val about = DoubleArray(styleCount + 2)
        about[styleIndex(model, s)] = 1.0
        about[styleCount] = (bpm - 110.0) / 40.0
        about[styleCount + 1] = if (fill) 1.0 else 0.0

        val states = arrayOf(DoubleArray(hidden), DoubleArray(hidden))
        var before = DoubleArray(count * 3)
        val inputSize = w["rnn.weight_ih_l0"]!!.cols
        val xBuf = DoubleArray(inputSize)
        val hitIn = DoubleArray(hidden + count)
        val groove = ArrayList<List<Stroke>>(steps)

        val rnnLayers = Array(2) { n ->
            Layer(
                wih = model.requireTensor("rnn.weight_ih_l$n"),
                whh = model.requireTensor("rnn.weight_hh_l$n"),
                bih = model.requireTensor("rnn.bias_ih_l$n"),
                bhh = model.requireTensor("rnn.bias_hh_l$n"),
            )
        }

        for (step in 0 until steps) {
            // x = concat(before, eye(steps)[step], about)
            xBuf.fill(0.0)
            System.arraycopy(before, 0, xBuf, 0, before.size)
            xBuf[before.size + step] = 1.0
            System.arraycopy(about, 0, xBuf, before.size + steps, about.size)
            var x: DoubleArray = xBuf
            for (n in 0 until 2) {
                val layer = rnnLayers[n]
                val a = matvec(layer.wih, x, layer.bih)
                val b = matvec(layer.whh, states[n], layer.bhh)
                val st = states[n]
                val next = DoubleArray(hidden)
                for (j in 0 until hidden) {
                    val reset = sigmoid(a[j] + b[j])
                    val keep = sigmoid(a[hidden + j] + b[hidden + j])
                    next[j] = (1.0 - keep) * tanh(a[2 * hidden + j] + reset * b[2 * hidden + j]) + keep * st[j]
                }
                states[n] = next
                x = next
            }
            val base = matvec(hitW, x, hitB)
            val hits = DoubleArray(count)
            for (drum in 0 until count) {
                var pre = base[drum]
                for (k in 0 until drum) pre += chain[drum, k] * hits[k]
                hits[drum] = if (rng.random() < sigmoid(pre / heat)) 1.0 else 0.0
            }
            System.arraycopy(x, 0, hitIn, 0, hidden)
            System.arraycopy(hits, 0, hitIn, hidden, count)
            val feel = matvec(feelW, hitIn, feelB)
            before = DoubleArray(count * 3)
            val strokes = ArrayList<Stroke>()
            for (drum in 0 until count) {
                if (hits[drum] == 0.0) continue
                val off = drum * 2 * bins
                val loudScores = DoubleArray(bins) { feel[off + it] }
                val lateScores = DoubleArray(bins) { feel[off + bins + it] }
                val loud = pick(rng, loudScores, heat)
                val late = pick(rng, lateScores, heat) - 0.5
                before[drum * 3] = 1.0
                before[drum * 3 + 1] = loud
                before[drum * 3 + 2] = late
                val drumName = model.drums[drum]
                strokes += Stroke(drum = drumName, cls = DRUM_TO_CLASS.getValue(drumName), loudness = loud, lateness = late)
            }
            groove += strokes
        }
        return groove
    }

    /**
     * Generates a pattern and keeps one 16-step bar (`bar` 1 = steps 0..15, 2 = steps 16..31).
     * Throws IllegalArgumentException with a readable Russian message for invalid arguments.
     */
    fun generate(
        style: String = "rock",
        bpm: Double = DEFAULT_BPM,
        heat: Double = DEFAULT_HEAT,
        fill: Boolean = false,
        seed: Long = 0,
        bar: Int = 1,
        model: Model = this.model,
    ): Pattern {
        require(bar in 1..GENERATED_BARS) { "bar должен быть 1 или 2 (такт 2-барной генерации), получено $bar" }
        val s = styleOf(style) ?: throw IllegalArgumentException(
            "неизвестный style '$style'. Допустимые: ${ALL_STYLES.joinToString(", ")}")
        val steps = play(s, bpm, heat, fill, seed, model)
        val masks32 = LinkedHashMap<String, Int>()
        val masks = LinkedHashMap<String, Int>()
        val velocities = LinkedHashMap<String, List<Int>>()
        val lateness = LinkedHashMap<String, List<Double>>()
        for (c in CLASSES) {
            var m32 = 0
            var m16 = 0
            val v = MutableList(STEPS_PER_BAR) { 0 }
            val l = MutableList(STEPS_PER_BAR) { 0.0 }
            for (step in 0 until GENERATED_STEPS) {
                val stroke = steps[step].firstOrNull { it.cls == c } ?: continue
                m32 = m32 or (1 shl step)
                val inBar = step % STEPS_PER_BAR
                if (step / STEPS_PER_BAR == bar - 1) {
                    m16 = m16 or (1 shl inBar)
                    v[inBar] = stroke.velocity
                    l[inBar] = stroke.lateness
                }
            }
            masks32[c] = m32
            masks[c] = m16
            velocities[c] = v
            lateness[c] = l
        }
        val on = MagentaPattern.totalOn(masks)
        return Pattern(
            style = s, bpm = bpm, heat = heat, fill = fill, seed = seed, bar = bar,
            steps = steps, masks32 = masks32, masks = masks, velocities = velocities, lateness = lateness,
            stepsOn = on,
        )
    }

    /** Index of [style] in the model's one-hot list (or -1). */
    fun styleIndex(model: Model, style: String): Int = model.styles.indexOf(style.trim().lowercase())

    // ---- math helpers (double precision, same order as the numpy reference) ----

    private class Layer(
        val wih: Model.Tensor,
        val whh: Model.Tensor,
        val bih: Model.Tensor,
        val bhh: Model.Tensor,
    )

    /** Matrix-vector product y = W x + b (row-major W, same accumulation order as numpy matmul). */
    private fun matvec(w: Model.Tensor, x: DoubleArray, bias: Model.Tensor): DoubleArray {
        val rows = w.rows
        val cols = w.cols
        val out = DoubleArray(rows)
        val b = bias.values
        for (r in 0 until rows) {
            var sum = 0.0
            val base = r * cols
            for (c in 0 until cols) sum += w.values[base + c] * x[c]
            out[r] = sum + b[r]
        }
        return out
    }

    private fun sigmoid(x: Double): Double = 1.0 / (1.0 + exp(-x))

    /** Softmax sample at temperature [heat] over [BINS] bins plus a uniform jitter inside the bin. */
    private fun pick(rng: DrumsEdgeRng, scores: DoubleArray, heat: Double): Double {
        val bins = scores.size
        var mx = scores[0]
        for (i in 1 until bins) if (scores[i] > mx) mx = scores[i]
        val share = DoubleArray(bins)
        var total = 0.0
        for (i in 0 until bins) {
            share[i] = exp((scores[i] - mx) / heat)
            total += share[i]
        }
        for (i in 0 until bins) share[i] = share[i] / total
        return (rng.choice(bins, share) + rng.random()) / bins
    }
}

/**
 * Bit-exact port of numpy's `np.random.default_rng(seed)` (= SeedSequence + PCG64, XSL-RR 128/64) as used
 * by OptimAI Drums Edge's `example.py`. `nextU64`/`random`/`choice` reproduce `Generator.random()` and
 * `Generator.choice(n, p=probs)` (normalized cumsum + searchsorted side='right').
 */
class DrumsEdgeRng(seed: Long) {
    private var stateHi: ULong = 0u
    private var stateLo: ULong = 0u
    private var incHi: ULong = 0u
    private var incLo: ULong = 0u

    init {
        require(seed >= 0) { "seed должен быть неотрицательным" }
        val words = seedSequence(seed.toULong())
        val sHi = words[0]
        val sLo = words[1]
        val iHi = words[2]
        val iLo = words[3]
        incHi = (iHi shl 1) or (iLo shr 63)
        incLo = (iLo shl 1) or 1uL
        step()
        val lo = stateLo + sLo
        val carry = if (lo < stateLo) 1uL else 0uL
        stateHi = stateHi + sHi + carry
        stateLo = lo
        step()
    }

    private fun step() {
        val loLo = stateLo * PCG_MUL_LO
        val loHi = mulHi(stateLo, PCG_MUL_LO)
        val resLo = loLo
        var resHi = loHi + stateHi * PCG_MUL_LO + stateLo * PCG_MUL_HI
        val newLo = resLo + incLo
        val carry = if (newLo < resLo) 1uL else 0uL
        val newHi = resHi + incHi + carry
        stateHi = newHi
        stateLo = newLo
    }

    /** Next raw 64-bit output (numpy `random_raw`). */
    fun nextU64(): ULong {
        step()
        val x = stateHi xor stateLo
        val rot = (stateHi shr 58).toInt()
        if (rot == 0) return x
        return (x shr rot) or (x shl (64 - rot))
    }

    /** numpy `Generator.random()` — 53-bit double in [0, 1). */
    fun random(): Double = (nextU64() shr 11).toDouble() * (1.0 / 9007199254740992.0)

    /** numpy `Generator.choice(bins, p=probs)` for normalized probabilities [p]. */
    fun choice(bins: Int, p: DoubleArray): Int {
        require(p.size == bins)
        val cdf = DoubleArray(bins)
        var acc = 0.0
        for (i in 0 until bins) {
            acc += p[i]
            cdf[i] = acc
        }
        val last = cdf[bins - 1]
        for (i in 0 until bins) cdf[i] = cdf[i] / last
        val u = random()
        var idx = 0
        while (idx < bins && !(cdf[idx] > u)) idx++
        return if (idx >= bins) bins - 1 else idx
    }

    companion object {
        private val PCG_MUL_HI: ULong = 0x2360ed051fc65da4uL
        private val PCG_MUL_LO: ULong = 0x4385df649fccf645uL

        private const val INIT_A = 0x43b0d7e5u
        private const val MULT_A = 0x931e8875u
        private const val INIT_B = 0x8b51f9ddu
        private const val MULT_B = 0x58f38dedu
        private const val MIX_MULT_L = 0xca01f9ddu
        private const val MIX_MULT_R = 0x4973f715u
        private const val XSHIFT = 16

        /** high 64 bits of the unsigned 64x64 product */
        private fun mulHi(a: ULong, b: ULong): ULong {
            val a0 = a and 0xFFFFFFFFuL
            val a1 = a shr 32
            val b0 = b and 0xFFFFFFFFuL
            val b1 = b shr 32
            val p00 = a0 * b0
            val p01 = a0 * b1
            val p10 = a1 * b0
            val p11 = a1 * b1
            val mid = (p00 shr 32) + (p01 and 0xFFFFFFFFuL) + (p10 and 0xFFFFFFFFuL)
            return p11 + (p01 shr 32) + (p10 shr 32) + (mid shr 32)
        }

        private fun hashmix(value: UInt, hc: UIntArray): UInt {
            var v = value xor hc[0]
            hc[0] = hc[0] * MULT_A
            v *= hc[0]
            v = v xor (v shr XSHIFT)
            return v
        }

        private fun mix(x: UInt, y: UInt): UInt {
            var r = MIX_MULT_L * x - MIX_MULT_R * y
            r = r xor (r shr XSHIFT)
            return r
        }

        private fun seedSequence(seed: ULong): ULongArray {
            // int -> uint32 words, lowest first; 0 -> [0]
            val entropy = ArrayList<UInt>()
            if (seed == 0uL) entropy += 0u
            else {
                var n = seed
                while (n > 0uL) {
                    entropy += (n and 0xFFFFFFFFuL).toUInt()
                    n = n shr 32
                }
            }
            val pool = UIntArray(4)
            val hc = uintArrayOf(INIT_A.toUInt())
            for (i in 0 until 4) pool[i] = hashmix(if (i < entropy.size) entropy[i] else 0u, hc)
            for (iSrc in 0 until 4) for (iDst in 0 until 4) if (iSrc != iDst) {
                pool[iDst] = mix(pool[iDst], hashmix(pool[iSrc], hc))
            }
            for (iSrc in 4 until entropy.size) for (iDst in 0 until 4) {
                pool[iDst] = mix(pool[iDst], hashmix(entropy[iSrc], hc))
            }
            // generate_state(4, uint64): 8 uint32 words, paired little-endian
            var hb = INIT_B.toUInt()
            val words = UIntArray(8)
            for (iDst in 0 until 8) {
                var data = pool[iDst % 4]
                data = data xor hb
                hb *= MULT_B
                data *= hb
                data = data xor (data shr XSHIFT)
                words[iDst] = data
            }
            return ULongArray(4) { i ->
                words[2 * i].toULong() or (words[2 * i + 1].toULong() shl 32)
            }
        }
    }
}