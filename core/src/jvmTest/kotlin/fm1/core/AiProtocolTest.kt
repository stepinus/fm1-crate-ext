package fm1.core

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Stage 5 (beta.12): AI v1 codec, chunking and the honest fallback when a stock LOOM-8 ignores CAPS. */
class AiProtocolTest {

    private fun capsFrame(req: Int = 1): ByteArray = byteArrayOf(
        0xF0.toByte(), 0x7D, 0x4C, 0x41, 0x01, 0x41,
        req.toByte(), 0x01, 0x0F, 0x00, 0x00, 0x2F, 0x01, 0x08, 0x08, 0x00, 0x01, 0x10, 0x10, 0x08, 0xF7.toByte(),
    )

    private fun infoFrame(req: Int, trk: Int = 0, len: Int = 16, phrases: Int = 1): ByteArray = byteArrayOf(
        0xF0.toByte(), 0x7D, 0x4C, 0x41, 0x01, 0x44,
        req.toByte(), 0x00, trk.toByte(), 0x00, phrases.toByte(), (len and 0x7F).toByte(), ((len shr 7) and 0x7F).toByte(),
        0x00, 0x00, 0x01, 0x01, 0x00, 0x2F, 0xF7.toByte(),
    )

    private fun appendFrame(req: Int, chunk: Int, done: Boolean, len: Int, phrases: Int, status: Int = 0): ByteArray = byteArrayOf(
        0xF0.toByte(), 0x7D, 0x4C, 0x41, 0x01, 0x42,
        req.toByte(), status.toByte(), chunk.toByte(), (if (done) 1 else 0).toByte(),
        (len and 0x7F).toByte(), ((len shr 7) and 0x7F).toByte(), phrases.toByte(), 0xF7.toByte(),
    )

    @Test fun capsFrameDecodesAllFields() {
        val r = AiProtocol.parseReply(capsFrame())
        assertNotNull(r)
        val c = AiProtocol.capsOf(r)!!
        assertEquals(1, c.version)
        assertEquals(0x0F, c.ops)
        assertEquals(0, c.fwMajor)
        assertEquals(47, c.fwMinor)
        assertEquals(1, c.build)
        assertEquals(8, c.ntrk)
        assertEquals(8, c.npat)
        assertEquals(128, c.maxEvents)
        assertEquals(16, c.maxChunk)
        assertEquals(16, c.maxBars)
        assertEquals(8, c.maxUndo)
        assertTrue(c.hasCaps && c.hasAppend && c.hasUndo && c.hasInfo)
        assertFalse(c.hasCaps && (c.ops and AiProtocol.OPBIT_GET_PHRASE) != 0)
        assertTrue(c.versionLabel().contains("AI v1"))
    }

    @Test fun infoAndAppendAndUndoDecode() {
        val info = AiProtocol.infoOf(AiProtocol.parseReply(infoFrame(2, 3, 32, 2))!!)!!
        assertEquals(3, info.trk); assertEquals(2, info.phrases); assertEquals(32, info.length)
        assertEquals(1, info.aiVersion); assertEquals(1, info.build)

        val a = AiProtocol.appendOf(AiProtocol.parseReply(appendFrame(10, 0, false, 48, 1))!!)!!
        assertTrue(a.ok); assertFalse(a.done); assertEquals(0, a.chunkIndex); assertEquals(48, a.length); assertEquals(1, a.phrases)
        val a2 = AiProtocol.appendOf(AiProtocol.parseReply(appendFrame(11, 2, true, 80, 2))!!)!!
        assertTrue(a2.done); assertEquals(2, a2.chunkIndex); assertEquals(80, a2.length)

        val err = AiProtocol.parseReply(byteArrayOf(0xF0.toByte(), 0x7D, 0x4C, 0x41, 0x01, 0x7F, 5, 2, AiProtocol.ERR_NO_SPACE.toByte(), 0xF7.toByte()))!!
        assertEquals(AiProtocol.ERR_NO_SPACE, AiProtocol.errorStatus(err))
        assertEquals("NO SPACE", AiProtocol.errName(AiProtocol.errorStatus(err)!!))

        val u = AiProtocol.undoOf(
            AiProtocol.parseReply(
                byteArrayOf(0xF0.toByte(), 0x7D, 0x4C, 0x41, 0x01, 0x43, 3, 0, 2, 0, 16, 0, 1, 0xF7.toByte()),
            )!!,
        )!!
        assertTrue(u.ok); assertEquals(2, u.trk); assertEquals(16, u.oldLength); assertEquals(1, u.phrases)
    }

    @Test fun rejectsForeignAndShortFrames() {
        assertNull(AiProtocol.parseReply(ByteArray(0)))
        assertNull(AiProtocol.parseReply(byteArrayOf(0xF0.toByte(), 0x7D, 0x4C, 0x50, 0x01, 0x01, 0x01, 0xF7.toByte())))
        assertNull(AiProtocol.parseReply(byteArrayOf(0xF0.toByte(), 0x7D, 0x4C, 0x41, 0x02, 0x41, 0xF7.toByte())))
    }

    @Test fun appendFrameEncodesHeaderStepsAndEvents() {
        val f = AiProtocol.appendFrame(
            req = 10, trk = 0x7F, flags = 1, bars = 2, totalEvents = 3, chunkIndex = 0,
            chunkEvents = listOf(AiProtocol.AiEvent(0, 36, 100), AiProtocol.AiEvent(31, 2, 90), AiProtocol.AiEvent(5, 42, 120)),
        )
        val b = f.map { it.toInt() and 0xFF }
        assertEquals(0xF0, b.first()); assertEquals(0xF7, b.last())
        assertEquals(listOf(0x7D, 0x4C, 0x41, 0x01, AiProtocol.OP_APPEND, 10, 0x7F, 0x01, 2, 32, 0, 3, 0, 0, 3), b.subList(1, 16))
        // event 0: pos 0, note 36, vel 100
        assertEquals(listOf(0, 0, 36, 100), b.subList(16, 20))
        // event 1: pos 31 (2 bytes), note 2, vel 90
        assertEquals(listOf(31, 0, 2, 90), b.subList(20, 24))
        // round-trip parse: the request is a valid AI frame with the same req byte at index 6
        assertEquals(AiProtocol.OP_APPEND, AiProtocol.parseReply(f)!!.msg)
    }

    // ---- chunking / fallback against a fake device ----

    private class FakeAiDevice : AssistantDevice {
        val sent = ArrayList<ByteArray>()
        /** Reply builder per request index (0-based). */
        var reply: (ByteArray) -> ByteArray? = { null }
        var calls = 0
        override suspend fun connect(): DeviceSnapshot = DeviceSnapshot(connected = true, name = "fake-ai", firmware = Fm1Firmware.LOOM8.id)
        override suspend fun disconnect() {}
        override suspend fun snapshot(): DeviceSnapshot = DeviceSnapshot(connected = true, name = "fake-ai", firmware = Fm1Firmware.LOOM8.id)
        override suspend fun drainEvents(): List<AssistantEvent> = emptyList()
        override suspend fun press(id: Int, down: Boolean): Boolean = false
        override suspend fun turn(encoder: Int, clicks: Int): Boolean = false
        override suspend fun master(value: Int): Boolean = false
        override suspend fun releaseAll() {}
        override suspend fun play(): Boolean = false
        override suspend fun stop(): Boolean = false
        override suspend fun setFirmware(fw: Fm1Firmware) {}
        override suspend fun aiRequest(frame: ByteArray, timeoutMs: Long): AiProtocol.AiReply {
            calls++
            sent += frame
            val f = reply(frame)
            if (f == null) return AiProtocol.AiReply(0, emptyList(), timeout = true, error = "AI timeout")
            return AiProtocol.parseReply(f) ?: AiProtocol.AiReply(0, emptyList(), error = "bad reply")
        }
    }

    private fun capsOf(c: FakeAiDevice): AiProtocol.AiCaps {
        c.reply = { capsFrame(it[6].toInt() and 0x7F) }
        return runBlocking { AiClient.caps(c, timeoutMs = 10) }.caps!!
    }

    @Test fun clientSplitsAppendIntoChunksAndStopsOnLastDone() = runBlocking {
        val d = FakeAiDevice()
        val caps = capsOf(d)
        d.sent.clear()
        val events = (0 until 40).map { AiProtocol.AiEvent(step = it % 32, note = 1 + (it % 8), velocity = 100) }
        var chunk = 0
        d.reply = { frame ->
            val req = frame[6].toInt() and 0x7F
            val idx = frame[14].toInt() and 0x7F // chunk_idx in payload (op/req + trk, flags, bars, steps(2), total(2))
            assertTrue(frame[15].toInt() and 0x7F in 1..16)
            val ack = appendFrame(req, idx, done = idx == 2, len = 48, phrases = 1)
            chunk++
            ack
        }
        val out = AiClient.append(d, caps, trk = 0, bars = 2, events = events, timeoutMs = 10)
        assertTrue(out.ok, "append ok: $out")
        assertEquals(3, out.chunks); assertEquals(40, out.events); assertEquals(48, out.length)
        // 3 frames: 16 + 16 + 8 events
        d.sent.forEach { f ->
            val n = f[15].toInt() and 0x7F // chunk_n at 6+9? (op/req, trk, flags, bars, steps(2), total(2), chunk_idx, chunk_n)
            assertEquals(0xF0, f[0].toInt() and 0xFF)
            if (f !== d.sent.last()) assertEquals(16, n) else assertEquals(8, n)
        }
        assertEquals(3, d.sent.size)
    }

    @Test fun clientStopsOnErrorAndReportsItsCode() = runBlocking {
        val d = FakeAiDevice()
        val caps = capsOf(d)
        d.sent.clear()
        d.reply = { frame ->
            val req = frame[6].toInt() and 0x7F
            byteArrayOf(0xF0.toByte(), 0x7D, 0x4C, 0x41, 0x01, 0x7F, req.toByte(), AiProtocol.OP_APPEND.toByte(), AiProtocol.ERR_BUSY.toByte(), 0xF7.toByte())
        }
        val out = AiClient.append(d, caps, trk = 0, bars = 1, events = listOf(AiProtocol.AiEvent(0, 1, 100)), timeoutMs = 10)
        assertFalse(out.ok); assertEquals(AiProtocol.ERR_BUSY, out.status); assertTrue(out.error!!.endsWith("BUSY"), out.error)
        assertEquals(1, d.sent.size)
    }

    @Test fun stockDeviceFallbackDoesNotHangAndIsExplicit() = runBlocking {
        // A device whose aiRequest always times out — exactly what a stock LOOM-8 does.
        val d = FakeAiDevice()
        val set = AssistantToolSet(d, gated = false, maxOps = 400)
        val t0 = System.currentTimeMillis()
        val info = set.aiTrackInfo.execute(Fm1AiTrackInfoArgs())
        val append = set.aiAppend.execute(Fm1AiAppendArgs(confirm = true))
        assertTrue(System.currentTimeMillis() - t0 < 3000, "CAPS fallback must not block")
        for (out in listOf(info, append)) {
            val j = Json.parseToJsonElement(out).jsonObject
            assertFalse(j["ok"]!!.jsonPrimitive.boolean, out)
            assertTrue(j["fallback"]!!.jsonPrimitive.boolean, out)
            assertEquals("cap_unavailable", j["status"]!!.jsonPrimitive.content, out)
            assertTrue(out.contains(AI_FALLBACK_HINT), out)
        }
        assertFalse(Json.parseToJsonElement(append).jsonObject["ok"]!!.jsonPrimitive.boolean)
    }

    @Test fun trackInfoReadsCapsAndInfoOverAi() = runBlocking {
        val d = FakeAiDevice()
        d.reply = { frame ->
            when (frame[5].toInt() and 0x7F) {
                AiProtocol.OP_CAPS -> capsFrame(frame[6].toInt() and 0x7F)
                AiProtocol.OP_INFO -> infoFrame(frame[6].toInt() and 0x7F, len = 32, phrases = 1)
                else -> null
            }
        }
        val set = AssistantToolSet(d, gated = true, maxOps = 400)
        val out = set.aiTrackInfo.execute(Fm1AiTrackInfoArgs(trk = 0))
        val j = Json.parseToJsonElement(out).jsonObject
        assertTrue(j["ok"]!!.jsonPrimitive.boolean, out)
        assertEquals(32, j["length"]!!.jsonPrimitive.int)
        assertEquals("AI v1 / build 1 (LOOM-8 0.47)", j["caps"]!!.jsonObject["label"]!!.jsonPrimitive.content)
    }

    @Test fun drumsEdgePhraseMapsToKitKeysAndPlansBeforeConfirm() = runBlocking {
        val d = FakeAiDevice()
        var appendReq: ByteArray? = null
        d.reply = { frame ->
            when (frame[5].toInt() and 0x7F) {
                AiProtocol.OP_CAPS -> capsFrame(frame[6].toInt() and 0x7F)
                AiProtocol.OP_INFO -> infoFrame(frame[6].toInt() and 0x7F, len = 16, phrases = 0)
                AiProtocol.OP_APPEND -> {
                    if (appendReq == null) appendReq = frame
                    val total = (frame[12].toInt() and 0x7F) or ((frame[13].toInt() and 0x7F) shl 7)
                    val idx = frame[14].toInt() and 0x7F
                    val done = (idx + 1) * 16 >= total
                    appendFrame(frame[6].toInt() and 0x7F, idx, done, 48, 1)
                }
                else -> null
            }
        }
        val set = AssistantToolSet(d, gated = false, maxOps = 400)
        val plan = set.aiAppend.execute(Fm1AiAppendArgs(trk = 0, model = "drumsedge", bars = 2, bpm = 120, style = "rock", seed = 7, confirm = false))
        val pj = Json.parseToJsonElement(plan).jsonObject
        assertTrue(pj["ok"]!!.jsonPrimitive.boolean, plan)
        assertTrue(pj["plan"]!!.jsonPrimitive.boolean, plan)
        assertEquals(16, pj["old_length"]!!.jsonPrimitive.int)
        assertEquals(48, pj["new_length"]!!.jsonPrimitive.int)
        assertNull(appendReq, "confirm=false must not send APPEND")
        val events = pj["events"]!!.jsonPrimitive.int
        assertTrue(events in 1..48, "Drums Edge event count $events")

        val done = set.aiAppend.execute(Fm1AiAppendArgs(trk = 0, model = "drumsedge", bars = 2, bpm = 120, style = "rock", seed = 7, confirm = true))
        val dj = Json.parseToJsonElement(done).jsonObject
        assertTrue(dj["ok"]!!.jsonPrimitive.boolean, done)
        assertNotNull(appendReq)
        val f = appendReq!!.map { it.toInt() and 0xFF }
        assertEquals(AiProtocol.OP_APPEND, f[5])
        // The Drums Edge phrase carries kit keys 1..11 (not GM pitches) on a drum track.
        val chunkN = f[15]
        assertTrue(chunkN > 0)
        for (i in 0 until chunkN) {
            val note = f[16 + i * 4 + 2]
            assertTrue(note in 1..11, "drum kit key $note")
        }
    }

    @Test fun phraseMapperHandlesLoopsAndLimits() {
        val notes = listOf(
            MidiLoopNote(pitch = 36, velocity = 100, startTick = 0, durTick = 60, channel = 9),
            MidiLoopNote(pitch = 51, velocity = 80, startTick = 480, durTick = 60, channel = 9),
            MidiLoopNote(pitch = 38, velocity = 120, startTick = 0, durTick = 60, channel = 9),
            MidiLoopNote(pitch = 60, velocity = 90, startTick = 0, durTick = 60, channel = 9),
        )
        val loop = MidiLoop(id = "l1", modelId = MidiLoopModels.DRUMS_EDGE, bars = 1, parts = listOf(MidiLoopPart(role = "drums", channel = 9, notes = notes)))
        val b = AiPhraseMapper.fromLoop(loop, maxEvents = 16)!!
        assertTrue(b.drums)
        assertEquals(3, b.events.size, "GM 60 is ignored on drums; kick+snare on step 0 merge to the louder")
        assertEquals(AiProtocol.AiEvent(0, 1, 100), b.events[0])
        assertEquals(AiProtocol.AiEvent(0, 2, 120), b.events[1])
        assertEquals(AiProtocol.AiEvent(4, 5, 80), b.events[2])
        assertNull(AiPhraseMapper.fromLoop(loop, maxEvents = 2), "event limit enforced")
    }
}
