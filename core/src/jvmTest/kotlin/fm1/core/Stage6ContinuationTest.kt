package fm1.core

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Stage 6 (beta.13): GET PHRASE codec/roundtrip, loop context, deterministic continuation vs
 * variation, A/B diff, library pair persistence, tool gating and honest fallbacks.
 */
class Stage6ContinuationTest {

    // ---- helpers ----
    private fun tmpDir(): File = File(System.getProperty("java.io.tmpdir"), "fm1-stage6-" + System.nanoTime()).apply { mkdirs() }

    private fun phraseFrame(
        req: Int, events: List<AiProtocol.AiEvent>, start: Int, next: Int, done: Boolean,
        trk: Int = 0, pat: Int = 0, drum: Boolean = true, len: Int = 64, phrases: Int = 0,
        tempo: Int = 120, keyScale: Int = 0, status: Int = 0,
    ): ByteArray {
        val out = ArrayList<Byte>()
        out += 0xF0.toByte(); out += 0x7D; out += 0x4C; out += 0x41; out += 0x01; out += 0x45
        out += req.toByte(); out += status.toByte(); out += trk.toByte(); out += pat.toByte()
        out += (if (drum) 1 else 0).toByte()
        out += (len and 0x7F).toByte(); out += ((len shr 7) and 0x7F).toByte()
        out += phrases.toByte()
        out += (start and 0x7F).toByte(); out += ((start shr 7) and 0x7F).toByte()
        out += (next and 0x7F).toByte(); out += ((next shr 7) and 0x7F).toByte()
        out += (if (done) 1 else 0).toByte(); out += events.size.toByte()
        out += tempo.toByte(); out += keyScale.toByte()
        for (e in events) {
            out += (e.step and 0x7F).toByte(); out += ((e.step shr 7) and 0x7F).toByte()
            out += (e.note and 0x7F).toByte(); out += (e.velocity and 0x7F).toByte()
        }
        out += 0xF7.toByte()
        return out.toByteArray()
    }

    private fun capsFrame(req: Int = 1, ops: Int = 0x1F, build: Int = 2): ByteArray = byteArrayOf(
        0xF0.toByte(), 0x7D, 0x4C, 0x41, 0x01, 0x41,
        req.toByte(), 0x01, (ops and 0x7F).toByte(), ((ops shr 7) and 0x7F).toByte(), 0x00, 0x2F, build.toByte(),
        0x08, 0x08, 0x00, 0x01, 0x10, 0x10, 0x08, 0xF7.toByte(),
    )

    private fun infoFrame(req: Int, trk: Int = 0, len: Int = 16, phrases: Int = 0, pat: Int = 0): ByteArray = byteArrayOf(
        0xF0.toByte(), 0x7D, 0x4C, 0x41, 0x01, 0x44,
        req.toByte(), 0x00, trk.toByte(), pat.toByte(), phrases.toByte(),
        (len and 0x7F).toByte(), ((len shr 7) and 0x7F).toByte(),
        0x00, 0x00, 0x01, 0x02, 0x00, 0x2F, 0xF7.toByte(),
    )

    private fun appendFrame(req: Int, chunk: Int, done: Boolean, len: Int, phrases: Int, status: Int = 0): ByteArray = byteArrayOf(
        0xF0.toByte(), 0x7D, 0x4C, 0x41, 0x01, 0x42,
        req.toByte(), status.toByte(), chunk.toByte(), (if (done) 1 else 0).toByte(),
        (len and 0x7F).toByte(), ((len shr 7) and 0x7F).toByte(), phrases.toByte(), 0xF7.toByte(),
    )

    private inner class FakeDev(
        private val capsOps: Int = 0x1F,
        private val capsBuild: Int = 2,
        private val phrase: List<AiProtocol.AiEvent> = defaultPhrase(),
        private val phraseLen: Int = 32,
        private val phraseDrum: Boolean = true,
        private val trackLen: Int = 16,
    ) : AssistantDevice {
        val sent = ArrayList<ByteArray>()
        var appendedEvents = 0
        var appendBars = 0
        var currentLen = trackLen
        var phrases = 0
        override suspend fun connect(): DeviceSnapshot = snapshot()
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
            sent += frame
            val op = frame[5].toInt() and 0x7F
            val req = frame[6].toInt() and 0x7F
            val reply: ByteArray? = when (op) {
                AiProtocol.OP_CAPS -> capsFrame(req, ops = capsOps, build = capsBuild)
                AiProtocol.OP_INFO -> infoFrame(req, trk = 0, pat = 0, len = currentLen, phrases = phrases)
                AiProtocol.OP_GET_PHRASE -> {
                    if ((capsOps and 0x10) == 0) {
                        byteArrayOf(0xF0.toByte(), 0x7D, 0x4C, 0x41, 0x01, 0x7F, req.toByte(), 0x05, 0x03, 0xF7.toByte())
                    } else {
                        val start = (frame[8].toInt() and 0x7F) or ((frame[9].toInt() and 0x7F) shl 7)
                        val maxEv = (frame[10].toInt() and 0x7F).coerceIn(1, 9)
                        val byStep = phrase.filter { it.step >= start }
                            .sortedWith(compareBy({ it.step }, { it.note }))
                            .groupBy { it.step }.toSortedMap()
                        val clean = ArrayList<AiProtocol.AiEvent>()
                        var nxt = start
                        for ((step, evs) in byStep) {
                            if (clean.size + evs.size > maxEv) break
                            clean += evs
                            nxt = step + 1
                        }
                        if (clean.isEmpty()) nxt = phraseLen
                        val done = nxt >= phraseLen
                        phraseFrame(
                            req, clean, start, nxt, done,
                            trk = 0, pat = 0, drum = phraseDrum, len = phraseLen, phrases = phrases,
                            tempo = 128, keyScale = (9 shl 4) or 1,
                        )
                    }
                }
                AiProtocol.OP_APPEND -> {
                    val bars = frame[9].toInt() and 0x7F
                    val total = (frame[12].toInt() and 0x7F) or ((frame[13].toInt() and 0x7F) shl 7)
                    val idx = frame[14].toInt() and 0x7F
                    val n = frame[15].toInt() and 0x7F
                    // the fake treats each chunk as independent; the test checks the total on the last chunk
                    if (idx == 0) { appendedEvents = 0; appendBars = 0 }
                    appendedEvents += n
                    appendBars = bars
                    val chunkN = (appendedEvents + 15) / 16
                    val done = appendedEvents >= total
                    if (done) {
                        currentLen += bars * 16
                        phrases++
                    }
                    appendFrame(req, chunkN - 1, done, currentLen, phrases)
                }
                AiProtocol.OP_UNDO -> byteArrayOf(0xF0.toByte(), 0x7D, 0x4C, 0x41, 0x01, 0x43, req.toByte(), 0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0xF7.toByte())
                else -> byteArrayOf(0xF0.toByte(), 0x7D, 0x4C, 0x41, 0x01, 0x7F, req.toByte(), op.toByte(), 0x03, 0xF7.toByte())
            }
            if (reply == null) return AiProtocol.AiReply(0, emptyList(), timeout = true, error = "timeout")
            return AiProtocol.parseReply(reply) ?: AiProtocol.AiReply(0, emptyList(), error = "bad reply")
        }

    }

    private fun defaultPhrase(): List<AiProtocol.AiEvent> = listOf(
        AiProtocol.AiEvent(0, 1, 110), AiProtocol.AiEvent(4, 2, 100), AiProtocol.AiEvent(8, 1, 100),
        AiProtocol.AiEvent(12, 2, 100), AiProtocol.AiEvent(16, 1, 100), AiProtocol.AiEvent(20, 2, 100),
        AiProtocol.AiEvent(24, 1, 100), AiProtocol.AiEvent(28, 2, 100),
        AiProtocol.AiEvent(2, 9, 80), AiProtocol.AiEvent(6, 9, 80), AiProtocol.AiEvent(10, 9, 80),
        AiProtocol.AiEvent(14, 9, 80), AiProtocol.AiEvent(18, 9, 80), AiProtocol.AiEvent(22, 9, 80),
        AiProtocol.AiEvent(26, 9, 80), AiProtocol.AiEvent(30, 9, 80),
    )

    private fun devSource(): LoopContext = LoopContext(
        notes = listOf(
            MidiLoopNote(pitch = 36, velocity = 110, startTick = 0, durTick = 60, channel = 9),
            MidiLoopNote(pitch = 38, velocity = 100, startTick = 480, durTick = 60, channel = 9),
            MidiLoopNote(pitch = 36, velocity = 100, startTick = 960, durTick = 60, channel = 9),
            MidiLoopNote(pitch = 38, velocity = 100, startTick = 1440, durTick = 60, channel = 9),
            MidiLoopNote(pitch = 42, velocity = 80, startTick = 240, durTick = 60, channel = 9),
            MidiLoopNote(pitch = 42, velocity = 80, startTick = 720, durTick = 60, channel = 9),
            MidiLoopNote(pitch = 42, velocity = 80, startTick = 1200, durTick = 60, channel = 9),
            MidiLoopNote(pitch = 42, velocity = 80, startTick = 1680, durTick = 60, channel = 9),
        ),
        bpm = 128, key = "A", scale = "minor", bars = 2, steps = 32, channel = 0, drums = true,
        seed = 11, style = "rock", modelId = MidiLoopModels.DRUMS_EDGE, source = "device", track = 0,
    )

    private fun eventsKey(ctx: LoopContext): List<String> = ctx.gridEvents().map { "${it.step}:${it.note}:${it.velocity}" }

    // ---- GET PHRASE codec ----

    @Test fun phraseFrameDecodesHeaderAndEvents() {
        val ev = listOf(AiProtocol.AiEvent(0, 1, 100), AiProtocol.AiEvent(4, 2, 90))
        val f = phraseFrame(req = 20, events = ev, start = 0, next = 16, done = true, trk = 2, pat = 1, drum = true, len = 64, phrases = 3, tempo = 128, keyScale = (9 shl 4) or 1)
        val r = AiProtocol.parseReply(f)
        assertNotNull(r)
        val ch = AiProtocol.phraseOf(r)!!
        assertTrue(ch.ok && ch.done)
        assertEquals(2, ch.trk); assertEquals(1, ch.pat); assertTrue(ch.drum)
        assertEquals(64, ch.length); assertEquals(3, ch.phrases); assertEquals(16, ch.next); assertEquals(0, ch.start)
        assertEquals(20, r.req)
        assertEquals(128, ch.tempo); assertEquals(9, ch.key); assertEquals(1, ch.scale)
        assertEquals("A", ch.keyName); assertEquals("minor", ch.scaleName)
        assertEquals(ev, ch.events)
        // request encoding: trk, start 14-bit, max_ev
        val rq = AiProtocol.phraseRequest(20, trk = 0x7F, start = 130, maxEvents = 9)
        assertEquals(0x05, rq[5].toInt() and 0x7F)
        assertEquals(0x7F, rq[7].toInt() and 0x7F)
        assertEquals(130 and 0x7F, rq[8].toInt() and 0x7F)
        assertEquals(130 shr 7, rq[9].toInt() and 0x7F)
        assertEquals(9, rq[10].toInt() and 0x7F)
    }

    @Test fun phraseErrorFrameMapsToStatus() {
        val f = byteArrayOf(0xF0.toByte(), 0x7D, 0x4C, 0x41, 0x01, 0x7F, 7, 0x05, 0x03, 0xF7.toByte())
        val r = AiProtocol.parseReply(f)!!
        assertEquals(3, AiProtocol.errorStatus(r))
        assertEquals("UNSUPPORTED", AiProtocol.errName(3))
        assertNull(AiProtocol.phraseOf(r))
    }

    @Test fun clientReadsPhraseInChunksUntilDone() = runBlocking {
        val d = FakeDev(phrase = defaultPhrase(), phraseLen = 32)
        val caps = AiClient.caps(d).caps!!
        assertTrue(caps.hasGetPhrase)
        val p = AiClient.phrase(d, 0)
        assertTrue(p.ok, p.error)
        assertEquals(16, p.events.size)
        assertEquals(32, p.length)
        assertTrue(p.chunks >= 2, "16 events at 9 per reply = 2+ chunks, got ${p.chunks}")
        assertEquals(defaultPhrase().sortedWith(compareBy({ it.step }, { it.note })), p.events)
        assertEquals(128, p.tempo)
        assertEquals("A", p.keyName); assertEquals("minor", p.scaleName)
    }

    @Test fun clientStopsHonestlyOnLoopingCursor() = runBlocking {
        // A broken firmware keeps returning next=start: the client must stop with an error, not spin.
        val d = object : AssistantDevice by FakeDev() {
            override suspend fun aiRequest(frame: ByteArray, timeoutMs: Long): AiProtocol.AiReply {
                val req = frame[6].toInt() and 0x7F
                return AiProtocol.parseReply(phraseFrame(req, emptyList(), 0, 0, false, len = 16))!!
            }
        }
        val p = AiClient.phrase(d, 0, maxChunks = 5)
        assertFalse(p.ok)
        assertTrue(p.error!!.contains("курсор"))
        assertEquals(1, p.chunks)
    }

    @Test fun phraseRoundtripToLoopContextAndGridEvents() = runBlocking {
        val d = FakeDev()
        val p = AiClient.phrase(d, 0)
        val ctx = LoopContext.fromPhrase(p, track = 0)
        assertTrue(ctx.drums)
        assertEquals(2, ctx.bars); assertEquals(32, ctx.steps); assertEquals(128, ctx.bpm)
        assertEquals("A", ctx.key); assertEquals("minor", ctx.scale)
        assertEquals(16, ctx.noteCount)
        // kit keys back to GM pitches and forward again: lossless
        assertEquals(
            listOf(1, 9, 2, 9, 1, 9, 2, 9, 1, 9, 2, 9, 1, 9, 2, 9),
            ctx.gridEvents().sortedWith(compareBy({ it.step }, { it.note })).map { it.note },
        )
        for (k in 1..11) assertEquals(k, AiPhraseMapper.drumKitKey(AiPhraseMapper.kitPitch(k)), "kit key $k roundtrip")
        // toLoop keeps notes and drum channel
        val loop = ctx.toLoop("loop-x")
        assertTrue(AiPhraseMapper.isDrumLoop(loop))
        assertEquals(16, loop.noteCount)
        assertEquals(128, loop.bpm)
        assertTrue(loop.parts.all { it.channel == 9 })
    }

    // ---- deterministic continuation vs variation ----

    @Test fun continuationIsDeterministicAndBuildsNextBarsInContext() = runBlocking {
        val src = devSource()
        val a = LoopContinuation.generate(src, LoopMode.CONTINUATION, MidiLoopModels.DRUMS_EDGE, bars = 4, seed = 7)
        val b = LoopContinuation.generate(src, LoopMode.CONTINUATION, MidiLoopModels.DRUMS_EDGE, bars = 4, seed = 7)
        assertTrue(a.ok && b.ok, a.error ?: b.error ?: "")
        val la = a.loop!!; val lb = b.loop!!
        assertEquals(eventsKey(a.result!!), eventsKey(b.result!!), "same input+seed -> same phrase")
        assertEquals(4, la.bars)
        assertEquals(src.bpm, la.bpm)
        assertEquals(a.result!!.steps, 64)
        assertEquals(src.key, a.result!!.key); assertEquals(src.scale, a.result!!.scale)
        assertEquals(LoopMode.CONTINUATION, LoopMode.parse("continuation"))
        // diff: all result notes are added after the source; length grows by 4 bars
        val d = a.diff!!
        assertEquals("continuation", d.mode)
        assertEquals(32, d.sourceLengthSteps)
        assertEquals(96, d.newLengthSteps)
        assertTrue(d.added.isNotEmpty() && d.added.all { it.step >= 32 })
        assertEquals(d.added.size, a.result!!.gridEvents().size)
        assertEquals(0, d.removed.size)
        assertTrue(d.summary.contains("+"), d.summary)
        assertNotEquals(0L, d.effectiveSeed)
        // a different seed gives a different continuation
        val c = LoopContinuation.generate(src, LoopMode.CONTINUATION, MidiLoopModels.DRUMS_EDGE, bars = 4, seed = 8)
        assertNotEquals(eventsKey(a.result), eventsKey(c.result!!))
        // a different source phrase gives a different continuation even with the same seed
        val other = src.copy(notes = src.notes.dropLast(2))
        val o = LoopContinuation.generate(other, LoopMode.CONTINUATION, MidiLoopModels.DRUMS_EDGE, bars = 4, seed = 7)
        assertNotEquals(eventsKey(a.result), eventsKey(o.result!!))
    }

    @Test fun variationChangesTheSourceWithTheSameLength() = runBlocking {
        val src = devSource()
        // strip the hat layer so the edit pass has room to add/move notes
        val srcClean = src.copy(notes = src.notes.filterIndexed { i, _ -> i < 4 }.mapIndexed { i, n -> n.copy(startTick = i * 480) })
        val a = LoopContinuation.generate(srcClean, LoopMode.VARIATION, MidiLoopModels.DRUMS_EDGE, bars = 2, seed = 11)
        val b = LoopContinuation.generate(srcClean, LoopMode.VARIATION, MidiLoopModels.DRUMS_EDGE, bars = 2, seed = 11)
        assertTrue(a.ok && b.ok, a.error ?: b.error ?: "")
        assertEquals(eventsKey(a.result!!), eventsKey(b.result!!), "variation is deterministic")
        assertEquals(2, a.loop!!.bars)
        assertEquals(srcClean.steps, a.result!!.steps)
        assertEquals(srcClean.bpm, a.result!!.bpm)
        assertNotEquals(srcClean.gridEvents(), a.result!!.gridEvents(), "variation must differ from the source")
        val d = a.diff!!
        assertEquals("variation", d.mode)
        assertEquals(32, d.sourceLengthSteps)
        assertEquals(32, d.newLengthSteps)
        assertEquals(0, d.added.count { it.step !in 0..31 })
        assertTrue(d.added.isNotEmpty() || d.removed.isNotEmpty() || d.shifted.isNotEmpty())
        // continuation and variation with the same inputs are different in kind: continuation is 2 bars after,
        // variation stays 2 bars and is not equal to a fresh new-loop either
        val cont = LoopContinuation.generate(srcClean, LoopMode.CONTINUATION, MidiLoopModels.DRUMS_EDGE, bars = 2, seed = 11)
        assertEquals(64, cont.diff!!.newLengthSteps)
        assertNotEquals(eventsKey(a.result), eventsKey(cont.result!!))
        val nw = LoopContinuation.generate(srcClean, LoopMode.NEW, MidiLoopModels.DRUMS_EDGE, bars = 2, seed = 11)
        assertNotEquals(eventsKey(a.result), eventsKey(nw.result!!))
    }

    @Test fun modelMustBeExplicitAndSupported() = runBlocking {
        val src = devSource()
        // no auto-selection: unknown / empty model -> honest error
        assertFalse(LoopContinuation.generate(src, LoopMode.CONTINUATION, "", bars = 2, seed = 1).ok)
        assertFalse(LoopContinuation.generate(src, LoopMode.CONTINUATION, "auto", bars = 2, seed = 1).ok)
        // MidiMus without a wired model -> honest error, no silent Drums Edge fallback
        val r = LoopContinuation.generate(src, LoopMode.CONTINUATION, MidiLoopModels.MIDIMUS_V2, bars = 2, seed = 1, model = null)
        assertFalse(r.ok); assertTrue(r.error!!.contains("MidiMus"))
        // bars outside 2..8 rejected for continuation
        assertFalse(LoopContinuation.generate(src, LoopMode.CONTINUATION, MidiLoopModels.DRUMS_EDGE, bars = 1, seed = 1).ok)
        assertFalse(LoopContinuation.generate(src, LoopMode.CONTINUATION, MidiLoopModels.DRUMS_EDGE, bars = 9, seed = 1).ok)
    }

    @Test fun variationOfMelodicPhraseStaysInRange() = runBlocking {
        val mel = LoopContext(
            notes = listOf(
                MidiLoopNote(pitch = 60, velocity = 100, startTick = 0, durTick = 240, channel = 0),
                MidiLoopNote(pitch = 63, velocity = 90, startTick = 480, durTick = 240, channel = 0),
                MidiLoopNote(pitch = 67, velocity = 90, startTick = 960, durTick = 240, channel = 0),
                MidiLoopNote(pitch = 65, velocity = 90, startTick = 1440, durTick = 240, channel = 0),
            ),
            bpm = 100, key = "C", scale = "minor", bars = 2, steps = 32, channel = 0, drums = false, seed = 3, style = "pad",
        )
        val r = LoopContinuation.generate(mel, LoopMode.VARIATION, MidiLoopModels.DRUMS_EDGE, bars = 2, seed = 3)
        assertTrue(r.ok, r.error)
        assertFalse(r.result!!.drums)
        assertTrue(r.result!!.notes.all { it.pitch in 1..127 })
        assertNotEquals(mel.gridEvents(), r.result!!.gridEvents())
    }

    // ---- library pair persistence ----

    @Test fun pairSurvivesLibraryReopenAndDiffCanBeRebuilt() = runBlocking {
        val dir = tmpDir()
        val lib = MidiLoopLibrary(File(dir, "loops"))
        val src = devSource()
        val out = LoopContinuation.generate(src, LoopMode.CONTINUATION, MidiLoopModels.DRUMS_EDGE, bars = 2, seed = 5)
        assertTrue(out.ok)
        val srcLoop = src.toLoop("loop-src-1", name = "Исходник", tags = listOf("stage6", "source"))
        val saved = lib.savePair(srcLoop, out.loop!!, mode = "continuation", modelId = MidiLoopModels.DRUMS_EDGE, seed = 5, summary = out.diff!!.summary)
        assertEquals(2, lib.list().size)
        // simulate an app restart: a new library instance over the same directory
        val reopened = MidiLoopLibrary(File(dir, "loops"))
        val pairs = reopened.pairs()
        assertEquals(1, pairs.size)
        val p = pairs.first()
        assertEquals(saved.pairId, p.pairId)
        assertEquals("continuation", p.mode)
        assertEquals(MidiLoopModels.DRUMS_EDGE, p.modelId)
        assertEquals(5L, p.seed)
        assertTrue(p.summary.contains("seed"))
        val (a, b) = reopened.pairLoops(p)!!
        assertEquals("loop-src-1", a.id)
        assertEquals(out.loop!!.id, b.id)
        assertTrue(b.tags.contains(LoopPair.ROLE_RESULT))
        // the stored result is playable again: events round-trip through the loop
        assertEquals(out.result!!.gridEvents(), LoopContext.fromLoop(b).gridEvents())
        // lastLoopOrNull skips pair results (fallback should offer the original, not the development)
        assertEquals("loop-src-1", reopened.lastLoopOrNull()!!.id)
        // deleting both sides drops the pair
        reopened.delete(a.id); reopened.delete(b.id)
        assertTrue(reopened.pairs().isEmpty())
    }

    @Test fun midFileForShrubImportIsWritten() {
        val dir = tmpDir()
        val src = devSource()
        val out = runBlocking { LoopContinuation.generate(src, LoopMode.CONTINUATION, MidiLoopModels.DRUMS_EDGE, bars = 2, seed = 2) }
        val f = writeMidiForImport(out.loop!!, dir, "dev.mid")
        assertTrue(f.isFile && f.length() > 14)
        assertEquals("MThd", f.readBytes().copyOfRange(0, 4).toString(Charsets.US_ASCII))
        assertEquals("dev.mid", f.name)
    }

    // ---- tools with a fake AI device ----

    @Test fun getPhraseToolReadsDeviceAndDecodesContext() = runBlocking {
        val d = FakeDev()
        val set = AssistantToolSet(d, maxOps = 100)
        val out = set.aiGetPhrase.execute(Fm1AiGetPhraseArgs(trk = 0))
        val j = Json.parseToJsonElement(out).jsonObject
        assertTrue(j["ok"]!!.jsonPrimitive.boolean, out)
        assertEquals("device", j["source"]!!.jsonPrimitive.content)
        assertEquals(16, j["notes"]!!.jsonPrimitive.int)
        assertEquals(32, j["length"]!!.jsonPrimitive.int)
        assertEquals(128, j["bpm"]!!.jsonPrimitive.int)
        assertEquals("A", j["key"]!!.jsonPrimitive.content)
        assertEquals("minor", j["scale"]!!.jsonPrimitive.content)
        assertTrue(j["drums"]!!.jsonPrimitive.boolean)
        assertEquals(16, j["events"]!!.jsonArray.size)
        assertNotNull(set.lastSourceContext)
    }

    @Test fun getPhraseFallsBackToLibraryHonestlyWithoutFork() = runBlocking {
        // Old fork: CAPS without GET PHRASE bit; library empty -> honest fallback error + hint.
        val oldDev = FakeDev(capsOps = 0x0F, capsBuild = 1)
        val emptySet = AssistantToolSet(oldDev, maxOps = 100)
        val e = Json.parseToJsonElement(emptySet.aiGetPhrase.execute(Fm1AiGetPhraseArgs())).jsonObject
        assertFalse(e["ok"]!!.jsonPrimitive.boolean, e.toString())
        assertTrue(e["fallback"]!!.jsonPrimitive.boolean, e.toString())
        assertEquals("cap_unavailable", e["status"]!!.jsonPrimitive.content, e.toString())
        assertTrue(e["message"]!!.jsonPrimitive.content.contains("Фолбэк"), e.toString())
        // With a loop in the library the fallback returns that loop's phrase context.
        val dir = tmpDir()
        val lib = MidiLoopLibrary(File(dir, "loops"))
        val loop = devSource().toLoop("loop-lib-1", name = "Мой луп", tags = listOf("user"))
        lib.save(loop)
        val set = AssistantToolSet(oldDev, maxOps = 100, loopLibrary = lib)
        val j = Json.parseToJsonElement(set.aiGetPhrase.execute(Fm1AiGetPhraseArgs())).jsonObject
        assertTrue(j["ok"]!!.jsonPrimitive.boolean, j.toString())
        assertTrue(j["fallback"]!!.jsonPrimitive.boolean)
        assertEquals("library", j["source"]!!.jsonPrimitive.content)
        assertEquals("loop-lib-1", j["loop_id"]!!.jsonPrimitive.content)
        assertEquals(8, j["notes"]!!.jsonPrimitive.int)
        assertEquals(32, j["length"]!!.jsonPrimitive.int)
        assertEquals(128, j["bpm"]!!.jsonPrimitive.int)
        // the device never received a GET PHRASE frame
        assertTrue(oldDev.sent.none { (it[5].toInt() and 0x7F) == AiProtocol.OP_GET_PHRASE })
    }

    @Test fun developPlansThenAppendsAndSavesPair() = runBlocking {
        val dir = tmpDir()
        val lib = MidiLoopLibrary(File(dir, "loops"))
        val d = FakeDev()
        val set = AssistantToolSet(d, maxOps = 300, loopLibrary = lib)
        val planOut = set.aiDevelop.execute(
            Fm1AiDevelopArgs(trk = 0, mode = "continuation", model = MidiLoopModels.DRUMS_EDGE, bars = 4, seed = 21, confirm = false),
        )
        val pj = Json.parseToJsonElement(planOut).jsonObject
        assertTrue(pj["ok"]!!.jsonPrimitive.boolean, planOut)
        assertEquals("plan", if (pj["plan"]!!.jsonPrimitive.boolean) "plan" else "run")
        assertEquals(16, pj["old_length"]!!.jsonPrimitive.int)
        assertEquals(16 + 64, pj["new_length"]!!.jsonPrimitive.int)
        assertEquals(32, pj["diff"]!!.jsonObject["source_length"]!!.jsonPrimitive.int)
        assertEquals(96, pj["diff"]!!.jsonObject["new_length"]!!.jsonPrimitive.int)
        assertTrue(pj["diff"]!!.jsonObject["added"]!!.jsonPrimitive.int > 0)
        val pairId = pj["ab"]!!.jsonObject["pair_id"]!!.jsonPrimitive.content
        assertTrue(pairId.startsWith("pair-"))
        assertEquals(2, lib.list().size, "source + result saved as a pair")
        assertEquals(1, lib.pairs().size)
        // plan does not write to the device
        assertTrue(d.sent.none { (it[5].toInt() and 0x7F) == AiProtocol.OP_APPEND })

        // confirm=true performs APPEND PHRASE on the AI fork
        val runOut = set.aiDevelop.execute(
            Fm1AiDevelopArgs(trk = 0, mode = "continuation", model = MidiLoopModels.DRUMS_EDGE, bars = 4, seed = 21, confirm = true),
        )
        val rj = Json.parseToJsonElement(runOut).jsonObject
        assertTrue(rj["ok"]!!.jsonPrimitive.boolean, runOut)
        assertEquals("device", rj["written"]!!.jsonPrimitive.content)
        assertEquals(80, rj["new_length"]!!.jsonPrimitive.int)
        assertTrue(rj["events"]!!.jsonPrimitive.int > 0)
        assertTrue(d.sent.any { (it[5].toInt() and 0x7F) == AiProtocol.OP_APPEND })

        // «покажи, что изменилось» reads the saved pair back
        val diffOut = set.aiAbDiff.execute(Fm1AiAbDiffArgs(pairId = pairId))
        val dj = Json.parseToJsonElement(diffOut).jsonObject
        assertTrue(dj["ok"]!!.jsonPrimitive.boolean, diffOut)
        assertEquals(pairId, dj["pair_id"]!!.jsonPrimitive.content)
        assertEquals("continuation", dj["diff"]!!.jsonObject["mode"]!!.jsonPrimitive.content)
        assertTrue(dj["diff"]!!.jsonObject["added_notes"]!!.jsonArray.isNotEmpty())
        assertEquals(96, dj["diff"]!!.jsonObject["new_length"]!!.jsonPrimitive.int)
    }

    @Test fun developVariationOfDevicePhraseAndDiffReportsChanges() = runBlocking {
        val dir = tmpDir()
        val lib = MidiLoopLibrary(File(dir, "loops"))
        val d = FakeDev()
        val set = AssistantToolSet(d, maxOps = 300, loopLibrary = lib)
        val out = set.aiDevelop.execute(
            Fm1AiDevelopArgs(trk = 0, mode = "variation", model = MidiLoopModels.DRUMS_EDGE, bars = 2, seed = 11, confirm = true, target = "library"),
        )
        val j = Json.parseToJsonElement(out).jsonObject
        assertTrue(j["ok"]!!.jsonPrimitive.boolean, out)
        assertEquals("variation", j["mode"]!!.jsonPrimitive.content)
        assertEquals("library", j["written"]!!.jsonPrimitive.content)
        val diff = j["diff"]!!.jsonObject
        assertEquals(32, diff["source_length"]!!.jsonPrimitive.int)
        assertEquals(32, diff["new_length"]!!.jsonPrimitive.int)
        val added = diff["added"]!!.jsonPrimitive.int
        val removed = diff["removed"]!!.jsonPrimitive.int
        val shifted = diff["shifted"]!!.jsonPrimitive.int
        assertTrue(added + removed + shifted > 0, "variation diff must show changes: $diff")
        assertEquals(1, lib.pairs().size)
        // same seed + same source -> same stored notes (deterministic through the tool)
        val out2 = set.aiDevelop.execute(
            Fm1AiDevelopArgs(trk = 0, mode = "variation", model = MidiLoopModels.DRUMS_EDGE, bars = 2, seed = 11, confirm = false),
        )
        val j2 = Json.parseToJsonElement(out2).jsonObject
        assertEquals(added, j2["diff"]!!.jsonObject["added"]!!.jsonPrimitive.int)
        assertEquals(removed, j2["diff"]!!.jsonObject["removed"]!!.jsonPrimitive.int)
        assertEquals(shifted, j2["diff"]!!.jsonObject["shifted"]!!.jsonPrimitive.int)
    }

    @Test fun developWithoutForkWritesMidAndKeepsLibraryPair() = runBlocking {
        val dir = tmpDir()
        val lib = MidiLoopLibrary(File(dir, "loops"))
        lib.save(devSource().toLoop("loop-lib-1", name = "Исходник"))
        // Stock LOOM-8 (no AI CAPS at all): the library fallback is used and no AI frame is appended.
        val stock = FakeDev(capsOps = 0, capsBuild = 1)
        val set = AssistantToolSet(stock, maxOps = 300, loopLibrary = lib, shrubDir = File(dir, "exports"))
        val out = set.aiDevelop.execute(
            Fm1AiDevelopArgs(trk = 0, mode = "continuation", model = MidiLoopModels.DRUMS_EDGE, bars = 2, seed = 4, confirm = true),
        )
        val j = Json.parseToJsonElement(out).jsonObject
        assertTrue(j["ok"]!!.jsonPrimitive.boolean, out)
        assertEquals("mid_fallback", j["written"]!!.jsonPrimitive.content)
        assertTrue(j["fallback"]!!.jsonPrimitive.boolean)
        val mid = File(j["mid_file"]!!.jsonPrimitive.content)
        assertTrue(mid.isFile && mid.length() > 14, "IMPORT-compatible .mid written: $mid")
        assertTrue(mid.readBytes().decodeToString(0, 4) == "MThd")
        assertTrue(lib.pairs().isNotEmpty())
        assertTrue(stock.sent.none { (it[5].toInt() and 0x7F) == AiProtocol.OP_APPEND })
    }

    @Test fun developRequiresExplicitModelAndMode() = runBlocking {
        val d = FakeDev()
        val set = AssistantToolSet(d, maxOps = 100)
        val missing = Json.parseToJsonElement(set.aiDevelop.execute(Fm1AiDevelopArgs(model = "", mode = "continuation"))).jsonObject
        assertFalse(missing["ok"]!!.jsonPrimitive.boolean)
        assertTrue(missing["error"]!!.jsonPrimitive.content.contains("model"), missing.toString())
        val badMode = Json.parseToJsonElement(set.aiDevelop.execute(Fm1AiDevelopArgs(model = "drumsedge", mode = "auto"))).jsonObject
        assertFalse(badMode["ok"]!!.jsonPrimitive.boolean)
        assertTrue(badMode["error"]!!.jsonPrimitive.content.contains("режим"))
        val badModel = Json.parseToJsonElement(set.aiDevelop.execute(Fm1AiDevelopArgs(model = "magenta", mode = "continuation"))).jsonObject
        assertFalse(badModel["ok"]!!.jsonPrimitive.boolean)
        // MidiMus is never auto-substituted: without the ONNX model it reports honestly
        val noOnnx = Json.parseToJsonElement(set.aiDevelop.execute(Fm1AiDevelopArgs(model = MidiLoopModels.MIDIMUS_V2, mode = "continuation", bars = 2, seed = 1))).jsonObject
        assertFalse(noOnnx["ok"]!!.jsonPrimitive.boolean)
        assertTrue(noOnnx["error"]!!.jsonPrimitive.content.contains("MidiMus"))
    }

    @Test fun toolSafetyClassifiesStage6Tools() {
        assertEquals(ToolClass.READ, ToolSafety.classOf("fm1_ai_get_phrase"))
        assertEquals(ToolClass.READ, ToolSafety.classOf("fm1_ai_ab_diff"))
        assertEquals(ToolClass.DESTRUCTIVE, ToolSafety.classOf("fm1_ai_develop"))
        assertFalse(ToolSafety.wouldMutate("fm1_ai_get_phrase", "{}"))
        assertFalse(ToolSafety.wouldMutate("fm1_ai_develop", "{\"mode\":\"continuation\",\"model\":\"drumsedge\"}"))
        assertFalse(ToolSafety.wouldMutate("fm1_ai_develop", "{\"mode\":\"continuation\",\"model\":\"drumsedge\",\"confirm\":true,\"target\":\"library\"}"))
        assertTrue(ToolSafety.wouldMutate("fm1_ai_develop", "{\"mode\":\"continuation\",\"model\":\"drumsedge\",\"confirm\":true}"))
        assertTrue(ToolSafety.targets("fm1_ai_develop", "{\"mode\":\"variation\",\"model\":\"drumsedge\",\"confirm\":true,\"trk\":1}").isNotEmpty())
        assertTrue(ToolSafety.targets("fm1_ai_develop", "{\"mode\":\"variation\",\"model\":\"drumsedge\",\"target\":\"mid\"}").first().contains(".mid"))
    }

    @Test fun abDiffWithoutPairsExplainsItself() = runBlocking {
        val set = AssistantToolSet(FakeDev(), maxOps = 50)
        val j = Json.parseToJsonElement(set.aiAbDiff.execute(Fm1AiAbDiffArgs())).jsonObject
        assertFalse(j["ok"]!!.jsonPrimitive.boolean)
        assertTrue(j["error"]!!.jsonPrimitive.content.contains("fm1_ai_develop"))
    }
}
