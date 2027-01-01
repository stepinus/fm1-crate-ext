package com.toonvank.crate

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import fm1.core.SampleGenerateRequest
import fm1.core.SampleGenerateResult
import fm1.core.SampleGenerator
import fm1.core.TinyGrooveManifest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.abs
import kotlin.math.pow

/**
 * On-device tinygroove v2 drum generator on ONNX Runtime Android (CPU, 4 intra-op threads).
 *
 * Reads `flow.onnx`, `decoder.onnx` and `meta.json` from [modelDir] (filesDir/models/tinygroove,
 * downloaded on demand in Settings → Assistant → Генеративные модели; never bundled in the APK).
 * One flow call (1 step) + one decoder call produce 1 s mono 44.1 kHz; the result is normalized to
 * 0.89 peak with a 10 ms tail fade. Sessions load lazily once under a [Mutex]; a missing model is
 * an honest error with a hint to download it, never a crash.
 */
class TinyGrooveEngine(private val modelDir: File) : SampleGenerator {
    private val mutex = Mutex()
    private var env: OrtEnvironment? = null
    private var flow: OrtSession? = null
    private var decoder: OrtSession? = null
    private var meta: Meta? = null

    @Serializable
    private data class Meta(
        val categories: List<String>,
        val tags: List<String>,
        val scale: Float,
        @SerialName("knob_range") val knobRange: Map<String, List<List<Float>>>,
        @SerialName("K") val k: Int,
        @SerialName("D") val d: Int,
        val tokens: Int,
        @SerialName("len_mean") val lenMean: Float,
        @SerialName("len_std") val lenStd: Float,
        val n: Int,
        val sr: Int,
    )

    private val json = Json { ignoreUnknownKeys = true }

    private fun missingMessage(): String =
        "Модель tinygroove не скачана. Скачай модель в настройках: Settings → Assistant → Генеративные модели → «Скачать tinygroove (${TinyGrooveManifest.SIZE_LABEL})»."

    private fun filesPresent(): Boolean =
        TinyGrooveManifest.FILES.all { val f = File(modelDir, it.name); f.isFile && f.length() == it.sizeBytes }

    private fun load() {
        val dirFiles = TinyGrooveManifest.FILES.map { File(modelDir, it.name) }
        if (!filesPresent()) throw IllegalStateException(missingMessage())
        val parsed = json.decodeFromString(Meta.serializer(), File(modelDir, "meta.json").readText())
        if (parsed.k != 21 || parsed.tokens != 20 || parsed.sr <= 0 || parsed.n <= 0) {
            throw IllegalStateException("неподдерживаемая версия модели tinygroove: нужна v2 (meta.json K=${parsed.k}, tokens=${parsed.tokens})")
        }
        val o = OrtSession.SessionOptions().apply {
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            setIntraOpNumThreads(4)
        }
        val e = OrtEnvironment.getEnvironment()
        val fl = try {
            e.createSession(dirFiles[0].absolutePath, o)
        } catch (t: Throwable) {
            runCatching { o.close() }
            throw t
        }
        val de = try {
            e.createSession(dirFiles[1].absolutePath, o)
        } catch (t: Throwable) {
            runCatching { fl.close() }
            runCatching { o.close() }
            throw t
        }
        runCatching { o.close() }
        env = e
        flow = fl
        decoder = de
        meta = parsed
    }

    override suspend fun generate(request: SampleGenerateRequest): SampleGenerateResult = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                if (!filesPresent()) return@withLock SampleGenerateResult(false, error = missingMessage())
                if (meta == null) load()
                val m = meta!!
                val catIndex = m.categories.indexOf(request.category)
                if (catIndex < 0) {
                    return@withLock SampleGenerateResult(false, error = "неизвестная категория сэмпла '${request.category}'")
                }
                val wav = synth(m, request, catIndex)
                SampleGenerateResult(true, wav, m.sr)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                SampleGenerateResult(false, error = "ошибка tinygroove: ${(e.message ?: e::class.simpleName ?: "unknown").take(240)}")
            }
        }
    }

    /** v2 demo graph: x[1,21,16] gaussian noise, t=0, dt=1, cat, tags[1,4], knobs[1,3], kmask[1,3]. */
    private fun synth(m: Meta, request: SampleGenerateRequest, catIndex: Int): DoubleArray {
        val e = env ?: error("ONNX Runtime не инициализирован")
        val flowSession = flow ?: error("flow.onnx не загружен")
        val decSession = decoder ?: error("decoder.onnx не загружен")
        val k = m.k
        val d = m.d
        val tokens = m.tokens
        val rnd = java.util.Random(request.seed)
        val x = FloatArray(k * d) { rnd.nextGaussian().toFloat() }

        val knobs = FloatArray(3)
        val kmask = FloatArray(3)
        val requested = listOf(request.decay, request.brightness, request.pitch)
        for (i in 0..2) {
            val v = requested[i] ?: continue
            knobs[i] = knob(m, request.category, i, v.coerceIn(0f, 1f))
            kmask[i] = 1f
        }

        val padTag = m.tags.size.toLong()
        val tagIds = LongArray(4) { padTag }
        var ti = 0
        for (t in request.tags) {
            if (ti >= 4) break
            val idx = m.tags.indexOf(t)
            if (idx >= 0) tagIds[ti++] = idx.toLong()
        }

        val shape1 = longArrayOf(1)
        val tensors = ArrayList<OnnxTensor>()
        try {
            val xT = OnnxTensor.createTensor(e, FloatBuffer.wrap(x), longArrayOf(1, k.toLong(), d.toLong()))
            val tT = OnnxTensor.createTensor(e, FloatBuffer.wrap(floatArrayOf(0f)), shape1)
            val dtT = OnnxTensor.createTensor(e, FloatBuffer.wrap(floatArrayOf(1f)), shape1)
            val catT = OnnxTensor.createTensor(e, LongBuffer.wrap(longArrayOf(catIndex.toLong())), shape1)
            val tagsT = OnnxTensor.createTensor(e, LongBuffer.wrap(tagIds), longArrayOf(1, 4))
            val knobsT = OnnxTensor.createTensor(e, FloatBuffer.wrap(knobs), longArrayOf(1, 3))
            val kmaskT = OnnxTensor.createTensor(e, FloatBuffer.wrap(kmask), longArrayOf(1, 3))
            tensors += listOf(xT, tT, dtT, catT, tagsT, knobsT, kmaskT)

            val v = FloatArray(k * d)
            val flowResult = flowSession.run(
                mapOf(
                    "x" to xT, "t" to tT, "dt" to dtT, "cat" to catT,
                    "tags" to tagsT, "knobs" to knobsT, "kmask" to kmaskT,
                ),
                setOf("v"),
            )
            try {
                (flowResult.get(0) as OnnxTensor).floatBuffer.get(v)
            } finally {
                flowResult.close()
            }

            val y = FloatArray(k * d) { x[it] + v[it] }
            val z = FloatArray(tokens * d) { (y[it] * m.scale).coerceIn(-1f, 1f) }
            val ms = 2.0.pow((y[tokens * d] * m.lenStd + m.lenMean).coerceIn(4.5f, 10f).toDouble()).toFloat()
            val frames = floatArrayOf(ms * m.sr / 1000f / 128f)

            val zT = OnnxTensor.createTensor(e, FloatBuffer.wrap(z), longArrayOf(1, tokens.toLong(), d.toLong()))
            val framesT = OnnxTensor.createTensor(e, FloatBuffer.wrap(frames), shape1)
            tensors += listOf(zT, framesT)
            val w = FloatArray(m.n)
            val decResult = decSession.run(mapOf("z" to zT, "frames" to framesT), setOf("wave"))
            try {
                (decResult.get(0) as OnnxTensor).floatBuffer.get(w)
            } finally {
                decResult.close()
            }

            // Same as the reference demo: 4th-order Butterworth high-pass at 25 Hz strips sub-20 Hz
            // decoder artifacts and DC drift BEFORE peak normalization so kicks keep mix headroom.
            cleanSub(w, m.sr)

            // Normalize to 0.89 peak and fade the last 10 ms (same as the reference demo).
            var peak = 1e-6f
            for (s in w) if (s.isFinite() && abs(s) > peak) peak = abs(s)
            val fade = (m.sr * 10 / 1000).coerceAtLeast(1)
            val out = DoubleArray(w.size)
            for (i in w.indices) {
                var s = if (w[i].isFinite()) w[i] else 0f
                s *= 0.89f / peak
                if (i >= w.size - fade) s *= (w.size - i).toFloat() / fade
                out[i] = s.toDouble()
            }
            return out
        } finally {
            for (t in tensors) runCatching { t.close() }
        }
    }

    /** 4th-order Butterworth high-pass (two cascaded biquads, fc = 25 Hz), in place. */
    private fun cleanSub(y: FloatArray, sr: Int, fc: Double = 25.0) {
        if (sr <= 0 || y.isEmpty()) return
        val w0 = 2.0 * Math.PI * fc / sr
        val c = kotlin.math.cos(w0)
        val s = kotlin.math.sin(w0)
        fun stage(q: Double): DoubleArray {
            val a = s / (2.0 * q)
            val a0 = 1.0 + a
            return doubleArrayOf((1.0 + c) / 2.0 / a0, -(1.0 + c) / a0, (1.0 + c) / 2.0 / a0, -2.0 * c / a0, (1.0 - a) / a0)
        }
        val st1 = stage(0.5 / kotlin.math.cos(Math.PI / 8.0))
        val st2 = stage(0.5 / kotlin.math.cos(3.0 * Math.PI / 8.0))
        var z1 = 0.0; var z2 = 0.0; var w1 = 0.0; var w2 = 0.0
        for (i in y.indices) {
            val x = if (y[i].isFinite()) y[i].toDouble() else 0.0
            val o1 = st1[0] * x + z1
            z1 = st1[1] * x - st1[3] * o1 + z2
            z2 = st1[2] * x - st1[4] * o1
            val o2 = st2[0] * o1 + w1
            w1 = st2[1] * o1 - st2[3] * o2 + w2
            w2 = st2[2] * o1 - st2[4] * o2
            y[i] = o2.toFloat()
        }
    }

    /** Closes the ONNX sessions (called when the AssistantManager is closed). Safe to call twice. */
    fun close() {
        runCatching { flow?.close() }
        runCatching { decoder?.close() }
        flow = null
        decoder = null
        meta = null
    }

    /** Standardized knob scale from meta.json: 0..0.5 mixes lo..mid, 0.5..1 mixes mid..hi. */
    private fun knob(m: Meta, category: String, k: Int, v: Float): Float {
        val range = m.knobRange[category]?.getOrNull(k)
            ?: error("в meta.json нет knob_range для категории '$category'")
        if (range.size < 3) error("в meta.json knob_range для '$category' неполный")
        val lo = range[0]
        val mid = range[1]
        val hi = range[2]
        return if (v < 0.5f) lo + (mid - lo) * v * 2f else mid + (hi - mid) * (v - 0.5f) * 2f
    }
}