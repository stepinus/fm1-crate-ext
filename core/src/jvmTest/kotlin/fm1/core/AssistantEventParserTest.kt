package fm1.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Synthetic device frames: LOOM-8 SR HELLO/SAY, LC acks, fm1-base mirror input/hello, Big Screen lights, junk. */
class AssistantEventParserTest {
    private fun srHello(version: Int = 1, name: String = "LOOM-8 v0.46", words: String = "") =
        (byteArrayOf(0xF0.toByte(), 0x7D, 0x53, 0x52, 0x01, version.toByte()) + name.toByteArray() + byteArrayOf(0) + words.toByteArray() + byteArrayOf(0xF7.toByte()))

    private fun srSay(flags: Int, text: String) =
        (byteArrayOf(0xF0.toByte(), 0x7D, 0x53, 0x52, 16, flags.toByte()) + text.toByteArray() + byteArrayOf(0xF7.toByte()))

    @Test fun srHelloCarriesTheFirmwareNameAndVersion() {
        val frame = parseDeviceFrame(srHello(1, "LOOM-8 v0.46", "https://example.com/manual"))
        assertNotNull(frame)
        val hello = frame.srHello
        assertNotNull(hello)
        assertEquals(1, hello.version)
        assertEquals("LOOM-8 v0.46", hello.name)
        assertEquals("https://example.com/manual", hello.wordsUrl)
        assertNull(frame.text)
    }

    @Test fun srSayIsParsedIntoLoom8ScreenState() {
        val say = "Steps page 2 of 5, T1, stopped, tempo 128. Filter: 64, Res: 30."
        val frame = parseDeviceFrame(srSay(0, say))
        assertNotNull(frame)
        assertEquals(say, frame.srSay)
        val state = frame.text
        assertNotNull(state)
        assertEquals(say, state.raw)
        assertEquals("Steps", state.page)
        assertEquals("SEQ", state.menu)
        assertEquals(2, state.pageIndex)
        assertEquals(5, state.pageCount)
        assertEquals("T1", state.track)
        assertEquals(false, state.playing)
        assertEquals(128, state.tempo)
        assertEquals(listOf("64", "Res: 30"), state.knobs)

        val playing = parseDeviceFrame(srSay(0, "Arrange page 1 of 3, playing, tempo 120. 1, 2"))!!.text!!
        assertEquals("Arrange", playing.page)
        assertEquals("HOME", playing.menu)
        assertEquals(true, playing.playing)
    }

    @Test fun lcRemoteAcksAreRecognised() {
        val ack = parseDeviceFrame(byteArrayOf(0xF0.toByte(), 0x7D, 0x4C, 0x43, 0x03, 0xF7.toByte()))
        assertNotNull(ack)
        assertEquals(3, ack.lcAck)
        for (op in 1..4) {
            val f = parseDeviceFrame(byteArrayOf(0xF0.toByte(), 0x7D, 0x4C, 0x43, op.toByte(), 0xF7.toByte()))
            assertEquals(op, f?.lcAck)
        }
        // The full LC buttons frame sent by the host is not an ack.
        assertNull(parseDeviceFrame(Loom8SysEx.lcButtons(0)))
    }

    @Test fun mirrorInputReportBecomesPanelState() {
        val body = ByteArray(21)
        body[0] = 0x02 // buttons: SEL
        body[2] = 0x20; body[3] = 0x02 // keys 0x220
        body[8] = 3 // encoder K1 (slot 2) +3
        body[13] = 0xB8.toByte(); body[14] = 0x0B // master 3000
        body[15] = 0x00; body[16] = 0x04 // lit buttons 0x400 = PLAY
        body[17] = 0x00; body[18] = 0x10 // lit keys 0x1000
        val frame = ScreenMirror.fm1Frame(ScreenMirror.FM1_INPUT, body)
        val parsed = parseDeviceFrame(frame)
        assertNotNull(parsed)
        val input = parsed.input
        assertNotNull(input)
        assertEquals(0x2, input.buttons)
        assertEquals(0x220, input.keys)
        assertEquals(3, input.encoders[2])
        assertEquals(3000, input.master)
        assertEquals(0x400, input.litButtons)
        assertEquals(0x1000, input.litKeys)
        assertEquals(listOf("PLAY"), input.litButtonNames)
    }

    @Test fun mirrorHelloAndRemoteAckAreRecognised() {
        val hello = parseDeviceFrame(ScreenMirror.fm1Frame(ScreenMirror.FM1_REQ, byteArrayOf(7, 1, 239.toByte(), 239.toByte())))
        assertNotNull(hello)
        assertTrue(hello.mirrorHello)
        assertNull(hello.input)

        val ack = parseDeviceFrame(ScreenMirror.fm1Frame(ScreenMirror.FM1_REMOTE, byteArrayOf(1, 3, 1)))
        assertNotNull(ack)
        assertEquals(1 to true, ack.remoteAck)

        val pixels = parseDeviceFrame(ScreenMirror.fm1Frame(ScreenMirror.FM1_FILL, byteArrayOf(0, 0, 10, 10, 0, 0x12, 0x34)))
        assertNotNull(pixels)
        assertTrue(pixels.pixels)
    }

    @Test fun bigScreenLightsAreDecoded() {
        val frame = byteArrayOf(
            0xF0.toByte(), 0x7D, 0x46, 0x53, 0x05,
            0x02, 0x00, 0x00, 0x00, // keys: key 1 lit (bytes 5..8)
            0x01, 0x00, // buttons: button 0 lit (bytes 9..10)
            0xF7.toByte(),
        )
        val parsed = parseDeviceFrame(frame)
        assertNotNull(parsed)
        val lights = parsed.lights
        assertNotNull(lights)
        assertEquals(setOf(1), lights.litKeys)
        assertEquals(setOf(0), lights.litButtons)
    }

    @Test fun brokenUnknownAndTruncatedFramesAreIgnored() {
        assertNull(parseDeviceFrame(ByteArray(0)))
        assertNull(parseDeviceFrame(byteArrayOf(1, 2, 3)))
        assertNull(parseDeviceFrame(byteArrayOf(0xF0.toByte(), 0x7D, 0x01, 0x02, 0xF7.toByte())), "not SR/LC/mirror")
        // Truncated SR SAY (no F7).
        assertNull(parseDeviceFrame(byteArrayOf(0xF0.toByte(), 0x7D, 0x53, 0x52, 0x16, 0x41)))
        // SR WHERE echoed back carries no state.
        assertNull(parseDeviceFrame(Loom8SysEx.srWhere()))
        // Plain SR SAY with garbage bytes that are not valid SysEx body: no crash.
        assertNull(parseDeviceFrame(byteArrayOf(0xF0.toByte(), 0x7D, 0x53, 0x52, 0xF7.toByte())))
        // A mirror frame with a corrupted body fails its checksum and is ignored.
        val good = ScreenMirror.fm1Frame(ScreenMirror.FM1_INPUT, ByteArray(21))
        val bad = good.copyOf().also { it[5] = (it[5].toInt() xor 0x01).toByte() }
        assertNull(parseDeviceFrame(bad), "damaged mirror frame must not decode")
        assertNotNull(parseDeviceFrame(good), "the intact frame still decodes")
        // A valid fm1-base frame for an unrelated command is ignored.
        assertNull(parseDeviceFrame(ScreenMirror.fm1Frame(0x60, ByteArray(2))))
    }
}