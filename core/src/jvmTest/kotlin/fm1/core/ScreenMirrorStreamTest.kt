package fm1.core

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.GZIPInputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The fm1-base mirror decoder against a real device session, recorded by fm1-base's
 * `tests/mirror_test.c --out DIR` (its `device/mirror.c`: a screen drawn, partly again, a ring too small;
 * SEL held with keys 5 and 9, K1 +3, PRESETS -2, K2 +4, MASTER 3000, PLAY lit, SEL dim, key 12 dim, then
 * everything let go; two remote requests answered). `screen.bin` is the screen the device had at the end
 * (RGB565, high byte first). The same stream is checked by fm1-base's `tests/mirror_test.mjs`.
 */
class ScreenMirrorStreamTest {
    private fun resource(name: String): ByteArray {
        val raw = javaClass.getResourceAsStream("/screenmirror/$name") ?: error("missing fixture $name")
        val input: InputStream = if (name.endsWith(".gz")) GZIPInputStream(raw) else raw
        return input.use { s -> ByteArrayOutputStream().also { s.copyTo(it) }.toByteArray() }
    }

    private fun split(stream: ByteArray): List<ByteArray> {
        val out = ArrayList<ByteArray>()
        var start = -1
        for (i in stream.indices) {
            val v = stream[i].toInt() and 0xFF
            if (v == 0xF0) start = i
            else if (v == 0xF7 && start >= 0) { out += stream.copyOfRange(start, i + 1); start = -1 }
        }
        return out
    }

    @Test fun recordedFm1BaseSessionRebuildsTheDeviceScreenAndPanel() {
        val decoder = ScreenMirrorDecoder()
        val messages = split(resource("stream.syx.gz"))
        assertEquals(432, messages.size)

        val inputs = ArrayList<MirrorInput>()
        var hellos = 0
        var remoteAcks = 0
        for (m in messages) {
            val ev = decoder.feed(m)
            when (ev) {
                is ScreenMirrorEvent.BaseHello -> hellos++
                is ScreenMirrorEvent.Input -> inputs += ev.input
                is ScreenMirrorEvent.RemoteAck -> remoteAcks++
                is ScreenMirrorEvent.Pixels -> {}
                else -> assertNotNull(ev, "every recorded frame decoded as a mirror frame")
            }
        }
        assertEquals(MirrorProtocol.FM1_BASE, decoder.protocol)
        assertEquals(1, hellos)
        assertEquals(ScreenMirrorEvent.BaseHello(7, true, 240, 240), decoder.hello)
        assertEquals(414, decoder.rects)
        assertEquals(3, decoder.fills)
        assertEquals(12, decoder.inputs)
        assertEquals(2, remoteAcks)
        assertEquals(0, decoder.gaps)
        assertEquals(0, decoder.badFrames)
        assertEquals(false, decoder.needsRefresh)

        // the rebuilt picture equals what the device itself showed at the end of the session
        val ref = resource("screen.bin.gz")
        assertEquals(240 * 240 * 2, ref.size)
        var diff = 0
        for (i in 0 until 240 * 240) {
            val expected = ((ref[2 * i].toInt() and 0xFF) shl 8) or (ref[2 * i + 1].toInt() and 0xFF)
            if (decoder.framebuffer.pixels[i].toInt() and 0xFFFF != expected) diff++
        }
        assertEquals(0, diff, "$diff pixels differ from the device's screen")

        // the panel: SEL held with keys 5 and 9, K1 +3, PRESETS -2, K2 +4, MASTER 3000, PLAY lit, SEL dim, key 12 dim
        assertTrue(inputs.any { it.buttons and 0x2 != 0 && it.keys and 0x220 == 0x220 })
        val turns = IntArray(7)
        for (i in inputs) for (k in 0 until 7) turns[k] += i.encoders[k]
        assertEquals(listOf(0, 0, -2, 3, 4, 0, 0), turns.toList())
        assertEquals(3000, inputs.last().master)
        assertTrue(inputs.any { it.litButtons and 0x400 != 0 })
        assertTrue(inputs.any { it.dimButtons == 0x2 && it.dimKeys == 0x1000 })
        assertEquals(0, inputs.last().buttons)
        assertEquals(0, inputs.last().keys)
        assertEquals(listOf("PLAY"), decoder.input!!.litButtonNames)
    }
}