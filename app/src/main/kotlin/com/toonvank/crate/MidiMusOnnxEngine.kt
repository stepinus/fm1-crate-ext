package com.toonvank.crate

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import fm1.core.MidiMusModelStore
import fm1.core.MidiMusPrefill
import fm1.core.MidiMusRuntime
import fm1.core.MidiMusRuntimeFactory
import fm1.core.MidiMusState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer

/**
 * On-device MidiMus-GPT v2 inference over ONNX Runtime Android (single-graph KV cache).
 *
 * The model (`midimus_v2_kv.onnx`, 48 MB, Apache-2.0) is downloaded on demand into
 * `filesDir/models/midimus-v2` with SHA-256 verification ([MidiMusModelStore]) — never in the APK.
 * [open] creates one ORT session, runs the prompt and token-by-token decoding, and the generator
 * calls [close] right after generation, so only one MIDI model is in memory at a time and memory is
 * returned before the next generation. Honest null when the model isn't downloaded yet.
 */
class MidiMusOnnxEngine(
    private val modelDir: File,
    private val store: MidiMusModelStore,
) : MidiMusRuntimeFactory {
    override fun open(): MidiMusRuntime? {
        if (!store.ready()) return null
        val env = OrtEnvironment.getEnvironment()
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(4)
            setInterOpNumThreads(1)
            runCatching { setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT) }
            runCatching { setCPUArenaAllocator(false) }
            runCatching { setMemoryPatternOptimization(false) }
        }
        var session: OrtSession? = null
        try {
            session = env.createSession(File(modelDir, fm1.core.MidiLoopCatalog.MIDIMUS_ONNX).absolutePath, opts)
        } finally {
            runCatching { opts.close() }
        }
        return OrtMidiMusRuntime(session, env)
    }

    private class OrtState(var k: FloatArray, var v: FloatArray, var length: Int) : MidiMusState

    class OrtMidiMusRuntime(private val session: OrtSession, private val env: OrtEnvironment) : MidiMusRuntime {
        private val nl = 6
        private val heads = 6
        private val hd = 64

        private fun run(idx: LongArray, k: FloatArray, v: FloatArray, len: Int, start: Long): Triple<FloatArray, FloatArray, FloatArray> {
            val t = idx.size
            val tensors = ArrayList<OnnxTensor>(4)
            try {
                val idxT = OnnxTensor.createTensor(env, LongBuffer.wrap(idx), longArrayOf(1, t.toLong())).also { tensors += it }
                val kT = OnnxTensor.createTensor(env, FloatBuffer.wrap(k), longArrayOf(nl.toLong(), 1, heads.toLong(), len.toLong(), hd.toLong())).also { tensors += it }
                val vT = OnnxTensor.createTensor(env, FloatBuffer.wrap(v), longArrayOf(nl.toLong(), 1, heads.toLong(), len.toLong(), hd.toLong())).also { tensors += it }
                val sT = OnnxTensor.createTensor(env, start).also { tensors += it }
                val inputs = mapOf("idx" to idxT, "past_k" to kT, "past_v" to vT, "start" to sT)
                val result = session.run(inputs, setOf("logits", "present_k", "present_v"))
                try {
                    val logits = FloatArray(VOCAB)
                    (result.get(0) as OnnxTensor).floatBuffer.get(logits)
                    val pk = result.get(1) as OnnxTensor
                    val pv = result.get(2) as OnnxTensor
                    val newLen = pk.info.shape[3].toInt()
                    val kOut = FloatArray(nl * heads * newLen * hd)
                    val vOut = FloatArray(nl * heads * newLen * hd)
                    pk.floatBuffer.get(kOut)
                    pv.floatBuffer.get(vOut)
                    return Triple(logits, kOut, vOut)
                } finally {
                    result.close()
                }
            } finally {
                for (tensor in tensors) runCatching { tensor.close() }
            }
        }

        override suspend fun prefill(ids: IntArray): MidiMusPrefill = withContext(Dispatchers.Default) {
            val empty = FloatArray(0)
            val (logits, k, v) = run(ids.map { it.toLong() }.toLongArray(), empty, empty, 0, 0L)
            MidiMusPrefill(OrtState(k, v, ids.size), logits)
        }

        override suspend fun next(state: MidiMusState, token: Int, pos: Int): FloatArray = withContext(Dispatchers.Default) {
            val st = state as OrtState
            val (logits, k, v) = run(longArrayOf(token.toLong()), st.k, st.v, st.length, pos.toLong())
            st.k = k; st.v = v; st.length = pos + 1
            logits
        }

        override fun close() {
            runCatching { session.close() }
        }
    }

    companion object {
        const val VOCAB = 1262
    }
}