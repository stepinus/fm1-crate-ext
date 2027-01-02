package fm1.core

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Real MidiMus-GPT v2 ONNX inference over the JVM ONNX Runtime (opt-in: set FM1_MIDIMUS_ONNX to
 * `midimus_v2_kv.onnx`). Skipped (returns) when the env var is unset so offline CI stays green.
 * Mirrors the app's `MidiMusOnnxEngine` (same single-graph KV-cache protocol).
 */
class MidiMusOnnxTest {
    private class OrtState(var k: FloatArray, var v: FloatArray, var length: Int, var logits: FloatArray) : MidiMusState

    private class OrtRuntime(val session: OrtSession, val env: OrtEnvironment) : MidiMusRuntime {
        private val nl = 6; private val heads = 6; private val hd = 64

        private fun run(idx: LongArray, k: FloatArray, v: FloatArray, len: Int, start: Long): Triple<FloatArray, FloatArray, FloatArray> {
            val t = idx.size
            val tensors = ArrayList<OnnxTensor>()
            try {
                val idxT = OnnxTensor.createTensor(env, LongBuffer.wrap(idx), longArrayOf(1, t.toLong())).also { tensors += it }
                val kT = OnnxTensor.createTensor(env, FloatBuffer.wrap(k), longArrayOf(nl.toLong(), 1, heads.toLong(), len.toLong(), hd.toLong())).also { tensors += it }
                val vT = OnnxTensor.createTensor(env, FloatBuffer.wrap(v), longArrayOf(nl.toLong(), 1, heads.toLong(), len.toLong(), hd.toLong())).also { tensors += it }
                val sT = OnnxTensor.createTensor(env, start).also { tensors += it }
                val inputs = mapOf("idx" to idxT, "past_k" to kT, "past_v" to vT, "start" to sT)
                val result = session.run(inputs, setOf("logits", "present_k", "present_v"))
                try {
                    val logits = FloatArray(1262)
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

        override suspend fun prefill(ids: IntArray): MidiMusPrefill {
            val empty = FloatArray(0)
            val (logits, k, v) = run(ids.map { it.toLong() }.toLongArray(), empty, empty, 0, 0L)
            return MidiMusPrefill(OrtState(k, v, ids.size, logits), logits)
        }

        override suspend fun next(state: MidiMusState, token: Int, pos: Int): FloatArray {
            val st = state as OrtState
            val (logits, k, v) = run(longArrayOf(token.toLong()), st.k, st.v, st.length, pos.toLong())
            st.k = k; st.v = v; st.length = pos + 1; st.logits = logits
            return logits
        }

        override fun close() {
            session.close()
        }
    }

    @Test fun realOnnxGeneratesDeterministicLoopAndCloses() = runBlocking {
        val path = System.getenv("FM1_MIDIMUS_ONNX")?.takeIf { it.isNotBlank() }
        if (path == null || !File(path).isFile) {
            println("MidiMusOnnxTest: FM1_MIDIMUS_ONNX не задан — ONNX-тест пропущен (модель 48 МБ не в репозитории)")
            return@runBlocking
        }
        var opened = 0
        var closed = 0
        val factory = MidiMusRuntimeFactory {
            opened++
            val env = OrtEnvironment.getEnvironment()
            val opts = OrtSession.SessionOptions()
            opts.setIntraOpNumThreads(4)
            val session = env.createSession(path, opts)
            object : MidiMusRuntime by OrtRuntime(session, env) {
                override fun close() { closed++; session.close() }
            }
        }
        val gen = MidiMusGenerator(factory)
        val req = MidiLoopGenerateRequest(
            modelId = "midimus-v2", bars = 4, bpm = 124, key = "A", scale = "minor",
            prompt = "syncopated melody", instrument = "Electric Piano", noteCount = 24, seed = 7,
        )
        var lastProgress = 0f
        val a = gen.generate(req, progress = { p -> lastProgress = p })
        assertTrue(a.ok, a.error ?: "no error")
        val loop = a.loop!!
        assertEquals(4, loop.bars)
        assertEquals(124, loop.bpm)
        assertEquals("midimus-v2", loop.modelId)
        assertTrue(loop.noteCount > 0, "generated loop has notes")
        assertTrue(loop.parts.all { p -> p.notes.all { it.pitch in 0..127 && it.startTick >= 0 && it.startTick < loop.totalTicks } })
        assertTrue(loop.parts.any { it.role == "melody" })
        assertEquals(1f, lastProgress)
        assertEquals(1, opened)
        assertEquals(1, closed, "ONNX session is closed right after generation")

        // Same seed + params -> identical MIDI.
        val b = gen.generate(req)
        assertTrue(b.ok, b.error)
        assertEquals(loop.parts, b.loop!!.parts, "identical seed -> identical MIDI")
        assertEquals(2, opened); assertEquals(2, closed)

        // Same seed with a different prompt yields a different loop.
        val c = gen.generate(req.copy(prompt = "slow blues bass line", instrument = "Acoustic Bass", seed = 7))
        assertTrue(c.ok, c.error)
        assertTrue(c.loop!!.parts != loop.parts)
    }
}