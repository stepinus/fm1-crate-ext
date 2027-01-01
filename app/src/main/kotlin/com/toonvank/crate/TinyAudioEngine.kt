package com.toonvank.crate

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import fm1.core.EttinBpeTokenizer
import fm1.core.TextureGenerateRequest
import fm1.core.TextureGenerateResult
import fm1.core.TextureGenerator
import fm1.core.TinyAudioManifest
import fm1.core.TinyAudioModelStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.Random

/**
 * Experimental on-device TinyAudio-MF texture generator (2 s int8/fp16-weight ONNX export, MIT,
 * base junxiliu/TinyAudio). Reads `text_encoder.onnx`, `meanflow_step.onnx`, `vae_decode.onnx` and
 * `tokenizer.json` from [modelDir] (filesDir/models/tinyaudio-mf2s, downloaded on demand in
 * Settings → Assistant → Генеративные модели; never bundled in the APK).
 *
 * Pipeline: Ettin BPE (77 tokens, [CLS]/[SEP]/[PAD]) -> text_encoder -> text_hidden[1,77,384] ->
 * meanflow_step (1 step, CFG 7.0 internal, t=1, r=0) -> x_next[1,87,64] -> vae_decode ->
 * audio[1,1,88200] mono 44.1 kHz (2 s). Sessions load lazily under a [Mutex]; honest errors when
 * the model is missing or memory runs out, never a crash.
 */
class TinyAudioEngine(
    private val modelDir: File,
    private val store: TinyAudioModelStore = TinyAudioModelStore(modelDir),
) : TextureGenerator {
    private val mutex = Mutex()
    private var env: OrtEnvironment? = null
    private var textEncoder: OrtSession? = null
    private var meanflow: OrtSession? = null
    private var vae: OrtSession? = null
    private var tokenizer: EttinBpeTokenizer? = null

    private fun missingMessage(): String =
        "Модель TinyAudio-MF не скачана. Скачай модель в настройках: Settings → Assistant → Генеративные модели → «Скачать TinyAudio-MF (эксперим., ${TinyAudioManifest.SIZE_LABEL})»."

    private fun fileOf(name: String): File = File(modelDir, name)

    private fun load() {
        if (!store.ready()) throw IllegalStateException(missingMessage())
        val tok = EttinBpeTokenizer.fromFile(fileOf("tokenizer.json"))
        val opts = OrtSession.SessionOptions().apply {
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            setIntraOpNumThreads(4)
            setInterOpNumThreads(1)
            // Keep RSS lower on phones: no arena / memory pattern preallocation across sessions.
            runCatching { setCPUArenaAllocator(false) }
            runCatching { setMemoryPatternOptimization(false) }
        }
        val e = OrtEnvironment.getEnvironment()
        val opened = ArrayList<OrtSession>(3)
        try {
            opened += e.createSession(fileOf("text_encoder.onnx").absolutePath, opts)
            opened += e.createSession(fileOf("meanflow_step.onnx").absolutePath, opts)
            opened += e.createSession(fileOf("vae_decode.onnx").absolutePath, opts)
        } catch (t: Throwable) {
            for (s in opened) runCatching { s.close() }
            runCatching { opts.close() }
            throw t
        }
        runCatching { opts.close() }
        env = e
        textEncoder = opened[0]
        meanflow = opened[1]
        vae = opened[2]
        tokenizer = tok
    }

    override suspend fun generate(request: TextureGenerateRequest): TextureGenerateResult = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                if (textEncoder == null || meanflow == null || vae == null || tokenizer == null) load()
                val prompt = request.prompt.trim()
                if (prompt.isEmpty()) return@withLock TextureGenerateResult(false, error = "пустой prompt")
                val e = env ?: error("ONNX Runtime не инициализирован")
                val enc = tokenizer!!.encode(prompt)
                val x = FloatArray(TinyAudioManifest.LATENT_SEQ * TinyAudioManifest.LATENT_DIM)
                val rnd = Random(request.seed)
                for (i in x.indices) x[i] = rnd.nextGaussian().toFloat()

                val ids = LongArray(enc.ids.size) { enc.ids[it].toLong() }
                val mask = LongArray(enc.attentionMask.size) { enc.attentionMask[it].toLong() }
                val boolMask = ByteArray(enc.attentionMask.size) { if (enc.attentionMask[it] != 0) 1 else 0 }

                val textHidden = FloatArray(TinyAudioManifest.PROMPT_MAX_LENGTH * TEXT_DIM)
                val tensors = ArrayList<OnnxTensor>()
                try {
                    val idsT = OnnxTensor.createTensor(e, LongBuffer.wrap(ids), longArrayOf(1, 77))
                    val maskT = OnnxTensor.createTensor(e, LongBuffer.wrap(mask), longArrayOf(1, 77))
                    tensors += idsT; tensors += maskT
                    val encRes = textEncoder!!.run(
                        mapOf("input_ids" to idsT, "attention_mask" to maskT),
                        setOf("text_hidden", "text_padding_mask"),
                    )
                    try {
                        val hidden = encRes.get(0) as OnnxTensor
                        val buf = hidden.floatBuffer
                        if (buf.remaining() < textHidden.size) {
                            return@withLock TextureGenerateResult(false, error = "неожиданный размер text_hidden (${buf.remaining()} != ${textHidden.size})")
                        }
                        buf.get(textHidden, 0, textHidden.size)
                    } finally {
                        encRes.close()
                    }

                    val hiddenT = OnnxTensor.createTensor(e, FloatBuffer.wrap(textHidden), longArrayOf(1, 77, TEXT_DIM.toLong()))
                    val padT = OnnxTensor.createTensor(e, ByteBuffer.wrap(boolMask), longArrayOf(1, 77), OnnxJavaType.BOOL)
                    val xT = OnnxTensor.createTensor(e, FloatBuffer.wrap(x), longArrayOf(1, TinyAudioManifest.LATENT_SEQ.toLong(), TinyAudioManifest.LATENT_DIM.toLong()))
                    val tT = OnnxTensor.createTensor(e, FloatBuffer.wrap(floatArrayOf(1f)), longArrayOf(1))
                    val rT = OnnxTensor.createTensor(e, FloatBuffer.wrap(floatArrayOf(0f)), longArrayOf(1))
                    val cfgT = OnnxTensor.createTensor(e, FloatBuffer.wrap(floatArrayOf(7f)), longArrayOf(1))
                    val cfgMinT = OnnxTensor.createTensor(e, FloatBuffer.wrap(floatArrayOf(0f)), longArrayOf(1))
                    val cfgMaxT = OnnxTensor.createTensor(e, FloatBuffer.wrap(floatArrayOf(1f)), longArrayOf(1))
                    tensors += listOf(hiddenT, padT, xT, tT, rT, cfgT, cfgMinT, cfgMaxT)

                    val latSize = TinyAudioManifest.LATENT_SEQ * TinyAudioManifest.LATENT_DIM
                    val xNext = FloatArray(latSize)
                    val mfRes = meanflow!!.run(
                        mapOf(
                            "text_hidden" to hiddenT,
                            "text_padding_mask" to padT,
                            "x" to xT,
                            "t" to tT,
                            "r" to rT,
                            "cfg_strength" to cfgT,
                            "cfg_interval_min" to cfgMinT,
                            "cfg_interval_max" to cfgMaxT,
                        ),
                        setOf("x_next"),
                    )
                    try {
                        val out = mfRes.get(0) as OnnxTensor
                        val b = out.floatBuffer
                        if (b.remaining() < latSize) {
                            return@withLock TextureGenerateResult(false, error = "неожиданный размер x_next (${b.remaining()} != $latSize)")
                        }
                        b.get(xNext, 0, latSize)
                    } finally {
                        mfRes.close()
                    }

                    val xNextT = OnnxTensor.createTensor(e, FloatBuffer.wrap(xNext), longArrayOf(1, TinyAudioManifest.LATENT_SEQ.toLong(), TinyAudioManifest.LATENT_DIM.toLong()))
                    tensors += xNextT
                    val audio = FloatArray(TinyAudioManifest.AUDIO_SAMPLES)
                    val vaeRes = vae!!.run(mapOf("x" to xNextT), setOf("audio"))
                    try {
                        val out = vaeRes.get(0) as OnnxTensor
                        val b = out.floatBuffer
                        if (b.remaining() < audio.size) {
                            return@withLock TextureGenerateResult(false, error = "неожиданный размер audio (${b.remaining()} != ${audio.size})")
                        }
                        b.get(audio, 0, audio.size)
                    } finally {
                        vaeRes.close()
                    }
                    val samples = DoubleArray(audio.size) { i ->
                        val v = audio[i]
                        if (v.isFinite()) v.toDouble().coerceIn(-1.0, 1.0) else 0.0
                    }
                    TextureGenerateResult(true, samples, TinyAudioManifest.SAMPLE_RATE)
                } finally {
                    for (t in tensors) runCatching { t.close() }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: OutOfMemoryError) {
                TextureGenerateResult(false, error = "TinyAudio-MF: не хватает памяти на генерацию (закрой другие приложения и повтори)")
            } catch (e: Throwable) {
                val msg = (e.message ?: e::class.simpleName ?: "unknown").take(240)
                TextureGenerateResult(false, error = "ошибка TinyAudio-MF: $msg")
            }
        }
    }

    /** Closes the ONNX sessions (called when the AssistantManager is closed). Safe to call twice. */
    fun close() {
        runCatching { textEncoder?.close() }
        runCatching { meanflow?.close() }
        runCatching { vae?.close() }
        textEncoder = null
        meanflow = null
        vae = null
        tokenizer = null
    }

    companion object {
        const val TEXT_DIM = 384
    }
}