package fm1.core

import kotlin.random.Random
import kotlin.test.*

/** Synthetic vectors for the screen streaming protocols: fm1-base mirror, Big Screen FS v1 and SR text fallback. */
class ScreenMirrorTest {
    private fun hex(s: String): ByteArray = s.trim().split(Regex("\\s+")).map { it.toInt(16).toByte() }.toByteArray()
    private fun b(vararg v: Int): ByteArray = ByteArray(v.size) { v[it].toByte() }
    private fun fs(body: String): ByteArray = byteArrayOf(0xF0.toByte(), 0x7D, 0x46, 0x53) + hex(body) + byteArrayOf(0xF7.toByte())

    @Test fun packAndUnpackSevenBitRoundTrip() {
        val r = Random(7)
        for (n in 0..300) {
            val d = r.nextBytes(n)
            val p = ScreenMirror.pack7(d)
            assertTrue(p.all { it.toInt() and 0x80 == 0 })
            assertContentEquals(d, ScreenMirror.unpack7(p).copyOf(n))
        }
    }

    @Test fun fm1MirrorRequestsMatchTheDeviceFraming() {
        for (op in 0..2) {
            val f = ScreenMirror.fm1Request(op)
            assertEquals(0xF0, f.first().toInt() and 0xFF)
            assertEquals(0xF7, f.last().toInt() and 0xFF)
            // the device's ota_take reads F0 (00 59 50 01 00 00 op ~op) F7
            assertEquals(listOf(0, 0x59, 0x50, 1, 0, 0, op, op.inv() and 0xFF), ScreenMirror.unpack7(f.copyOfRange(1, f.size - 1)).map { it.toInt() and 0xFF })
        }
        assertContentEquals(ScreenMirror.fm1Off(), ScreenMirror.fm1Request(0))
        assertContentEquals(ScreenMirror.fm1KeepAlive(), ScreenMirror.fm1Request(1))
        assertContentEquals(ScreenMirror.fm1Refresh(), ScreenMirror.fm1Request(2))
    }

    @Test fun rectRleDecodesCacheRunsAndRejectsBadFrames() {
        val fb = MirrorFramebuffer()
        val red = 0xF800
        val h = ScreenMirror.hash565(red)
        // 6 x 1: 4 red, 1 more red (run), 1 red through the 64-colour cache
        val body = byteArrayOf(2, 3, 6, 1, 9, (0xC0 or 3).toByte(), 0xF8.toByte(), 0x00, 0x00, (0x80 or h).toByte())
        assertTrue(fb.rect(body))
        assertEquals(1L, fb.revision)
        for (i in 0 until 6) assertEquals(red, fb.rgb565(2 + i, 3), "pixel $i")
        assertEquals(0, fb.rgb565(1, 3))
        assertEquals(0, fb.rgb565(8, 3))

        // (the cache is per frame: a lone colour reference would read cache[h] = 0)
        assertFalse(fb.rect(byteArrayOf(0, 0, 1, 1, 10, 0xC0.toByte(), 0xF8.toByte(), 0x00, 0x00, 0x00))) // too many pixels
        assertFalse(fb.rect(byteArrayOf(0, 0, 1, 1, 10, 0xC0.toByte(), 0xF8.toByte()))) // truncated colour
        assertFalse(fb.rect(b(238, 0, 3, 1, 10, 0x00)))                 // outside 240 wide
        assertFalse(fb.rect(byteArrayOf(0, 0, 0, 1, 10, 0x00)))                  // zero width
        // none of those wrote anything
        assertEquals(red, fb.rgb565(2, 3))
        assertEquals(0, fb.rgb565(8, 3))
        assertEquals(1L, fb.revision)
        // a cache reference alone reads cache[hash] = 0 (per-frame cache starts empty)
        assertTrue(fb.rect(byteArrayOf(0, 0, 1, 1, 10, (0x80 or h).toByte())))
        assertEquals(0, fb.rgb565(0, 0))
        assertEquals(1L, fb.revision)                       // (already black: the picture did not change)

        // draws a 2 x 1 rect at the origin
        assertTrue(fb.rect(byteArrayOf(0, 0, 2, 1, 11, 0xC1.toByte(), 0xF8.toByte(), 0x00)))
        assertEquals(2L, fb.revision)
        assertEquals(red, fb.rgb565(0, 0))
        assertEquals(red, fb.rgb565(1, 0))
        assertEquals(0, fb.rgb565(2, 0))
    }

    @Test fun fillAndArgbConversion() {
        val fb = MirrorFramebuffer()
        assertTrue(fb.fill(b(10, 20, 4, 2, 1, 0x07, 0xE0)))
        assertEquals(1L, fb.revision)
        for (y in 20..21) for (x in 10..13) assertEquals(0x07E0, fb.rgb565(x, y))
        assertEquals(0, fb.rgb565(9, 20))
        assertEquals(0, fb.rgb565(14, 20))
        // green 0x07E0 -> ARGB 0xFF00FF00; red 0xF800 -> 0xFFFF0000
        assertEquals(0x07E0, fb.pixels[20 * 240 + 10].toInt() and 0xFFFF)
        assertEquals(0xFF00FF00.toInt(), ScreenMirror.argb565(0x07E0))
        assertEquals(0xFFFF0000.toInt(), ScreenMirror.argb565(0xF800))
        assertEquals(0xFFFFFFFF.toInt(), ScreenMirror.argb565(0xFFFF))
        assertEquals(0xFF000000.toInt(), ScreenMirror.argb565(0))
        // bounds
        assertFalse(fb.fill(b(238, 0, 3, 1, 2, 0, 0)))
        assertFalse(fb.fill(b(0, 0, 1, 241, 2, 0, 0)))
        assertFalse(fb.fill(byteArrayOf(0, 0, 1, 1, 2)))
        assertEquals(1L, fb.revision)
        assertTrue(fb.fill(byteArrayOf(0, 0, 1, 1, 2, 0, 0)))
        assertEquals(2L, fb.revision)
    }

    @Test fun decoderSeqGapAsksForRefresh() {
        val d = ScreenMirrorDecoder()
        val rect = { seq: Int -> ScreenMirror.fm1Frame(0x51, byteArrayOf(0, 0, 1, 1, seq.toByte(), 0xC0.toByte(), 0x12, 0x34)) }
        assertIs<ScreenMirrorEvent.Pixels>(d.feed(rect(4)))
        assertEquals(0, d.gaps)
        assertFalse(d.needsRefresh)
        assertIs<ScreenMirrorEvent.Pixels>(d.feed(rect(6)))      // 5 missing
        assertEquals(1, d.gaps)
        assertTrue(d.needsRefresh)
        d.consumeRefresh()
        assertFalse(d.needsRefresh)
        assertIs<ScreenMirrorEvent.Pixels>(d.feed(rect(7)))
        assertEquals(1, d.gaps)
        assertEquals(3, d.rects)
        assertEquals(0, d.badFrames)
        assertEquals(MirrorProtocol.FM1_BASE, d.protocol)
    }

    @Test fun baseHelloAndInputReport() {
        val d = ScreenMirrorDecoder()
        val hello = d.feed(ScreenMirror.fm1Frame(0x50, byteArrayOf(7, 1, 239.toByte(), 239.toByte())))
        assertEquals(ScreenMirrorEvent.BaseHello(7, true, 240, 240), hello)
        assertEquals(hello, d.hello)

        // 27-byte input report: SEL + keys 5 and 9, K1 +3 / PRESET -2 / K2 +4, MASTER 3000, PLAY lit, SEL dim, key 12 dim
        val body = ByteArray(27)
        body[0] = 0x02                                   // buttons: B_SEL
        body[2] = 0x20; body[3] = 0x02                   // keys 5 and 9
        body[6 + 3] = 3; body[6 + 2] = (-2).toByte(); body[6 + 4] = 4
        body[13] = (3000 and 0xFF).toByte(); body[14] = (3000 shr 8).toByte()
        body[15] = 0x00; body[16] = 0x04                 // lit buttons: B_PLAY (bit 10)
        body[21] = 0x02                                  // dim buttons: B_SEL
        body[23] = 0x00; body[24] = 0x10                 // dim keys: key 12
        val ev = d.feed(ScreenMirror.fm1Frame(0x53, body)) as ScreenMirrorEvent.Input
        assertEquals(0x02, ev.input.buttons)
        assertEquals(0x220, ev.input.keys)
        assertEquals(listOf(0, 0, -2, 3, 4, 0, 0), ev.input.encoders)
        assertEquals(3000, ev.input.master)
        assertEquals(0x400, ev.input.litButtons)
        assertEquals(listOf("PLAY"), ev.input.litButtonNames)
        assertEquals(0x2, ev.input.dimButtons)
        assertEquals(0x1000, ev.input.dimKeys)
        assertEquals(1, d.inputs)
        assertEquals(ev.input, d.input)

        // version 2-3 reports (21 bytes) have no dim lights; other sizes are refused
        val legacy = d.feed(ScreenMirror.fm1Frame(0x53, body.copyOfRange(0, 21))) as ScreenMirrorEvent.Input
        assertEquals(0, legacy.input.dimButtons)
        assertEquals(0, legacy.input.dimKeys)
        assertEquals(3000, legacy.input.master)
        assertNull(d.feed(ScreenMirror.fm1Frame(0x53, ByteArray(20))))
        assertEquals(1, d.badFrames)
    }

    @Test fun remoteAckIsParsed() {
        val d = ScreenMirrorDecoder()
        assertEquals(ScreenMirrorEvent.RemoteAck(7, 1, true), d.feed(ScreenMirror.fm1Frame(0x54, byteArrayOf(7, 1, 1))))
        assertEquals(ScreenMirrorEvent.RemoteAck(8, 3, false), d.feed(ScreenMirror.fm1Frame(0x54, byteArrayOf(8, 3, 0))))
        assertNull(d.feed(ScreenMirror.fm1Frame(0x54, byteArrayOf(1, 2))))
    }

    @Test fun bigScreenFsRowDecodesRgb565Runs() {
        val d = ScreenMirrorDecoder()
        val row = fs("01 00 00 00 00 01 00 00 00 01 7f 7f 03 01 00 70 03 01 60 0f 00 01 1f 00 00")
        val ev = d.feed(row)
        assertIs<ScreenMirrorEvent.Pixels>(ev)
        assertEquals(MirrorProtocol.BIG_SCREEN, d.protocol)
        val fb = d.framebuffer
        assertEquals(0x0000, fb.rgb565(0, 0))
        assertEquals(0xFFFF, fb.rgb565(1, 0))
        assertEquals(0xF800, fb.rgb565(2, 0))
        assertEquals(0x07E0, fb.rgb565(3, 0))
        assertEquals(0x001F, fb.rgb565(4, 0))
        assertEquals(0x0000, fb.rgb565(5, 0))
        assertEquals(0xFF000000.toInt(), ScreenMirror.argb565(fb.rgb565(0, 0)))
        assertEquals(0xFFFFFFFF.toInt(), ScreenMirror.argb565(fb.rgb565(1, 0)))
        assertEquals(0xFFFF0000.toInt(), ScreenMirror.argb565(fb.rgb565(2, 0)))
        assertEquals(0xFF00FF00.toInt(), ScreenMirror.argb565(fb.rgb565(3, 0)))
        assertEquals(0xFF0000FF.toInt(), ScreenMirror.argb565(fb.rgb565(4, 0)))
        assertEquals(1, d.rects)
        assertEquals(0, d.badFrames)

        val corner = fs("01 6f 01 6f 01 01 00 70 03")
        assertIs<ScreenMirrorEvent.Pixels>(d.feed(corner))
        assertEquals(0xF800, fb.rgb565(239, 239))
        assertEquals(0, fb.rgb565(238, 239))          // corner colour is 0xF800 (one pixel at 239,239)
    }

    @Test fun bigScreenFsValidatesAndHandlesHelloKeepAliveSoundLights() {
        assertEquals(ScreenMirrorEvent.FsHello, ScreenMirrorDecoder().feed(fs("01")))
        assertNull(ScreenMirrorDecoder().feed(fs("00")))
        assertEquals(ScreenMirrorEvent.FsSound("Electric Piano"), ScreenMirrorDecoder().feed(fs("02 " + "Electric Piano".toByteArray().joinToString(" ") { "%02x".format(it.toInt() and 0xFF) })))
        assertContentEquals(hex("F0 7D 46 53 01 F7"), ScreenMirror.fsHello(true))
        assertContentEquals(hex("F0 7D 46 53 00 F7"), ScreenMirror.fsKeepAlive())

        val d = ScreenMirrorDecoder()
        for (bad in listOf(
            hex("F0 7D 42 53 01 00 00 F7"),
            fs("01 00 00 00 00 00 00 00 00"),
            fs("01 00 00 00 00 01 00 00"),
            fs("01 70 01 00 00 01 00 00 00"),
            fs("01 00 00 00 00 01 7f 7f 03 01 00 00 04"),
            fs("01 00 00 6f 01 01 7f 7f 03 01 00 00 00"),
        )) assertNull(d.feed(bad), "bad frame ${bad.joinToString(" ") { "%02X".format(it) }}")
        assertTrue(d.badFrames >= 3)
        assertTrue(d.needsRefresh)

        val lights = d.feed(fs("05 01 00 00 20 00 02")) as ScreenMirrorEvent.FsLights
        assertEquals(setOf(0, 26), lights.lights.litKeys)
        assertEquals(setOf(8), lights.lights.litButtons)
        assertTrue(lights.lights.dimKeys.isEmpty())
        val dim = d.feed(fs("05 01 00 00 00 00 00 00 00 00 00 01 00")) as ScreenMirrorEvent.FsLights
        assertEquals(setOf(0), dim.lights.dimButtons)
        assertEquals(setOf(0), dim.lights.litKeys)
        assertTrue(dim.lights.litButtons.isEmpty())
        assertEquals(dim.lights, d.fsLights)
        assertNull(d.feed(fs("05 01 00 00")))
    }

    @Test fun srTextFallbackParsesSayState() {
        fun sr(text: String) = byteArrayOf(0xF0.toByte(), 0x7D, 0x53, 0x52, 0x10, 0x00) +
            text.toByteArray() + byteArrayOf(0xF7.toByte())
        val d = ScreenMirrorDecoder()
        d.beginTextTurn()
        val ev = d.feed(sr("Steps. Page 2 of 9. Track T2. Knobs: Tempo 128, Swing 12, Length 16, Gate 50, Vel 90, Oct 0, Div 4. Playing."))
        assertIs<ScreenMirrorEvent.Text>(ev)
        assertEquals(MirrorProtocol.SR_TEXT, d.protocol)
        assertEquals("Steps", ev.state.page)
        assertEquals(2, ev.state.pageIndex)
        assertEquals(9, ev.state.pageCount)
        assertEquals("T2", ev.state.track)
        assertEquals(7, ev.state.knobs.size)
        assertEquals("Tempo 128", ev.state.knobs[0])
        assertEquals(true, ev.state.playing)
        assertEquals(128, ev.state.tempo)
        assertEquals(ev.state, d.text)
        assertEquals(1, d.textMessages)
        // another turn starts from scratch
        d.beginTextTurn()
        val stop = d.feed(sr("Stopped.")) as ScreenMirrorEvent.Text
        assertEquals(false, stop.state.playing)
        assertNull(stop.state.page)
    }
}