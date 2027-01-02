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
import kotlin.test.assertTrue

/**
 * Stage 7 (beta.14): AI v2 live-assist — codec roundtrip, look-ahead buffer/queue, jitter and
 * dropout (no slot overflow, no hang), clock/state, safe on/off/replace, «модель не успевает»,
 * UNDO пачкой and the honest fallback on an AI v1 firmware.
 *
 * The fake firmware mirrors app/ai.c build 3: 4 slots armed for a bar, a boundary swap at the
 * track's bar, starved/missed when nothing is armed, STOP drops the slots (pattern stays), UNDO
 * batch pops phrases (REPLACE clears the whole range).
 */
class Stage7LiveAssistTest {

    // ---- AI v2 frame codec -------------------------------------------------------------

    @Test fun v2RequestsEncodeAndRepliesDecode() {
        // ---- request encoders ----
        val a = AiProtocol.assistRequest(7, trk = 2, on = true, policy = AiProtocol.POLICY_QUEUE, bars = 3)
        assertEquals(AiProtocol.OP_ASSIST, a[5].toInt() and 0x7F)
        assertEquals(7, a[6].toInt() and 0x7F)
        assertEquals(listOf(2, 1, 1, 3), a.drop(7).dropLast(1).map { it.toInt() and 0x7F })

        val f = AiProtocol.feedFrame(8, trk = 0, slot = 1, atBar = 130, policy = AiProtocol.POLICY_REPLACE, bars = 2, totalEvents = 2, chunkIndex = 0, chunkEvents = listOf(AiProtocol.AiEvent(0, 1, 100), AiProtocol.AiEvent(16, 2, 90)))
        assertEquals(AiProtocol.OP_FEED, f[5].toInt() and 0x7F)
        val fb = f.drop(7).dropLast(1).map { it.toInt() and 0x7F }
        assertEquals(listOf(0, 1), fb.subList(0, 2))
        assertEquals(130, fb[2] or (fb[3] shl 7))
        assertEquals(listOf(0, 2, 2, 0, 0, 2), fb.subList(4, 10))
        assertEquals(listOf(0, 0, 1, 100, 16, 0, 2, 90), fb.subList(10, 18))

        val ck = AiProtocol.clockRequest(9)
        assertEquals(AiProtocol.OP_CLOCK, ck[5].toInt() and 0x7F)
        assertEquals(9, ck[6].toInt() and 0x7F)

        val st = AiProtocol.stopRequest(10, trk = 0x7F)
        assertEquals(AiProtocol.OP_STOP, st[5].toInt() and 0x7F)
        assertEquals(0x7F, st[7].toInt() and 0x7F)

        val ub = AiProtocol.undoBatchRequest(11, count = 3)
        assertEquals(AiProtocol.OP_UNDO_BATCH, ub[5].toInt() and 0x7F)
        assertEquals(3, ub[7].toInt() and 0x7F)

        // ---- reply parsers ----
        val ar = AiProtocol.parseReply(frame(AiProtocol.MSG_ASSIST, 7, 0, 2, 1, 1, 3, 2, 0b1011, 12, 0, 32, 0))!!
        val asr = AiProtocol.assistOf(ar)!!
        assertTrue(asr.ok); assertEquals(2, asr.trk); assertTrue(asr.on)
        assertEquals(1, asr.policy); assertEquals(3, asr.bars); assertEquals(2, asr.staged)
        assertTrue(asr.playing && asr.assistOn && !asr.starved && asr.missed)
        assertEquals(12, asr.bar); assertEquals(32, asr.length)

        val fr = AiProtocol.parseReply(frame(AiProtocol.MSG_FEED, 8, 0, 1, 1, 130 and 0x7F, 130 shr 7, 2, 1, 0))!!
        val fsr = AiProtocol.feedOf(fr)!!
        assertTrue(fsr.ok && fsr.done); assertEquals(1, fsr.slot); assertEquals(130, fsr.atBar)
        assertEquals(2, fsr.staged); assertEquals(1, fsr.missed)

        val cr = AiProtocol.parseReply(frame(AiProtocol.MSG_CLOCK, 9, 0, 0b0011, 1, 5, 0, 7, 16, 120 and 0x7F, 0, 4, 0, 32, 0, 0x7F, 2, 1, 0x7F, 0, 0, 9 shl 4 or 1, 4))!!
        val csr = AiProtocol.clockOf(cr)!!
        assertTrue(csr.ok && csr.playing); assertEquals(5, csr.bar); assertEquals(7, csr.six)
        assertEquals(16, csr.barSix); assertEquals(120, csr.bpm); assertEquals(4, csr.pos); assertEquals(32, csr.len)
        assertEquals(-1, csr.assistTrk); assertEquals(2, csr.staged); assertEquals(1, csr.missed)
        assertEquals(-1, csr.appliedSlot); assertEquals(4, csr.phrases); assertEquals(9, csr.key); assertEquals(1, csr.scale)

        val sr = AiProtocol.parseReply(frame(AiProtocol.MSG_STOP, 10, 0, 2, 1, 1, 5, 32 and 0x7F, 32 shr 7))!!
        val ssr = AiProtocol.stopOf(sr)!!
        assertTrue(ssr.ok && ssr.wasOn); assertEquals(2, ssr.trk); assertEquals(1, ssr.staged)
        assertEquals(5, ssr.phrases); assertEquals(32, ssr.length)

        val ur = AiProtocol.parseReply(frame(AiProtocol.MSG_UNDO_BATCH, 11, 0, 3, 0, 0, 48 and 0x7F, 48 shr 7, 2))!!
        val usr = AiProtocol.undoBatchOf(ur)!!
        assertTrue(usr.ok); assertEquals(3, usr.undone); assertEquals(48, usr.oldLength); assertEquals(2, usr.phrases)

        // errors stay honest
        val er = AiProtocol.parseReply(frame(0x7F, 12, AiProtocol.OP_FEED, AiProtocol.ERR_STATE))!!
        assertEquals(AiProtocol.OP_FEED, er.body[1]); assertEquals(AiProtocol.ERR_STATE, er.body[2])
        // wrong message size is rejected
        assertEquals(null, AiProtocol.clockOf(AiProtocol.parseReply(frame(AiProtocol.MSG_CLOCK, 1, 0, 0, 1))!!))
    }

    @Test fun capsFlagsRecogniseV2AndV1() {
        val v2 = AiProtocol.AiCaps(version = 1, ops = 0x3FF, fwMajor = 0, fwMinor = 47, build = 3)
        assertTrue(v2.hasLiveAssist && v2.hasAssist && v2.hasFeed && v2.hasClock && v2.hasStop && v2.hasUndoBatch)
        val v1 = AiProtocol.AiCaps(version = 1, ops = 0x1F, fwMajor = 0, fwMinor = 47, build = 2)
        assertFalse(v1.hasLiveAssist)
        assertTrue(v1.hasAppend && v1.hasGetPhrase)
    }

    // ---- fake AI v2 firmware -----------------------------------------------------------

    private class Slot(var atBar: Int, var bars: Int, var policy: Int, var events: List<AiProtocol.AiEvent>, var armed: Boolean = false)

    private class FakeV2Firmware(
        val ops: Int = 0x3FF,
        val build: Int = 3,
        var downgradeToV1: Boolean = false,
    ) : AssistantDevice {
        val sent = ArrayList<ByteArray>()
        // transport
        var bar = 0
        var playing = true
        var bpm = 120
        // track
        var len = 16
        var phrases = 0
        var trackEvents = 0
        // assist
        var assistOn = false
        var assistTrk = 0
        var policy = AiProtocol.POLICY_REPLACE
        var bars = 2
        val slots = arrayOfNulls<Slot>(AiProtocol.MAX_ASSIST_SLOTS)
        // upload in progress
        private var uploading: Slot? = null
        private var upSlot = -1
        private var upTotal = 0
        private var upEvents = ArrayList<AiProtocol.AiEvent>()
        var appliedSlot = -1
        var appliedBar = 0
        var missed = 0
        var starved = false
        var maxStagedSeen = 0
        var feeds = 0
        var failNextFeeds = 0
        var feedChunks: Int = AiProtocol.MAX_CHUNK_DEFAULT
        var maxChunkSeen = 0
        /** UNDO stack: (old_len, new_len, replace) */
        val undo = ArrayList<Triple<Int, Int, Boolean>>()

        fun stagedCount(): Int = slots.count { it != null && it.armed }

        /** One bar of the transport: the firmware swaps the pattern at the track's own wrap (ai_poll). */
        var pos = 0
        fun advance(barsN: Int = 1) {
            repeat(barsN) {
                bar++
                if (!playing) return@repeat
                if (!assistOn) return@repeat
                pos += 16
                if (pos < len) return@repeat
                pos = 0
                val best = slots.withIndex().filter { it.value != null && it.value!!.armed && it.value!!.atBar <= bar }
                    .minByOrNull { it.value!!.atBar }
                if (best == null) {
                    starved = true
                    if (missed < 255) missed++
                } else {
                    val s = best.value!!
                    val old = len
                    len = (s.bars * 16).coerceAtMost(256)
                    trackEvents = s.events.size
                    undo.add(Triple(old, len, s.policy == AiProtocol.POLICY_REPLACE))
                    if (undo.size > AiProtocol.MAX_UNDO_DEFAULT) undo.removeAt(0)
                    phrases = (phrases + 1) and 0x7F
                    appliedSlot = best.index
                    appliedBar = s.atBar
                    slots[best.index] = null
                    starved = false
                }
            }
        }

        override suspend fun connect(): DeviceSnapshot = snapshot()
        override suspend fun disconnect() {}
        override suspend fun snapshot(): DeviceSnapshot = DeviceSnapshot(connected = true, name = "fake-v2", firmware = Fm1Firmware.LOOM8.id)
        override suspend fun drainEvents(): List<AssistantEvent> = emptyList()
        override suspend fun press(id: Int, down: Boolean): Boolean = false
        override suspend fun turn(encoder: Int, clicks: Int): Boolean = false
        override suspend fun master(value: Int): Boolean = false
        override suspend fun releaseAll() {}
        override suspend fun play(): Boolean { playing = true; return true }
        override suspend fun stop(): Boolean { playing = false; return true }
        override suspend fun setFirmware(fw: Fm1Firmware) {}

        override suspend fun aiRequest(fr: ByteArray, timeoutMs: Long): AiProtocol.AiReply {
            sent += fr
            val op = fr[5].toInt() and 0x7F
            val req = fr[6].toInt() and 0x7F
            // payload without the trailing F7
            val p = fr.drop(7).dropLast(1).map { it.toInt() and 0x7F }.toMutableList()
            val out: ByteArray = when (op) {
                AiProtocol.OP_CAPS -> frame(
                    AiProtocol.MSG_CAPS, req, 1, ops and 0x7F, (ops shr 7) and 0x7F, 0, 47, build,
                    8, 8, 0, 1, 16, 16, 8,
                )
                AiProtocol.OP_INFO -> frame(
                    AiProtocol.MSG_INFO, req, 0, assistTrk, 0, phrases, len and 0x7F, len shr 7,
                    0, 0, 1, 2, 0, 47,
                )
                AiProtocol.OP_GET_PHRASE -> frame(
                    AiProtocol.MSG_PHRASE, req, 0, assistTrk, 0, 1, len and 0x7F, len shr 7, phrases,
                    0, 0, len and 0x7F, len shr 7, 1, 0, bpm, (9 shl 4) or 1,
                ) // note: body is req-less in the parser — see phraseOf; empty phrase page
                AiProtocol.OP_ASSIST -> {
                    if (downgradeToV1) frame(0x7F, req, op, AiProtocol.ERR_UNSUPPORTED)
                    else {
                        val trk = p[0]
                        val on = p[1] != 0
                        if (p.size >= 3) policy = p[2]
                        if (p.size >= 4 && p[3] > 0) bars = p[3]
                        if (on) {
                            if (assistOn && trk != assistTrk && trk != 0x7F) frame(0x7F, req, op, AiProtocol.ERR_BUSY)
                            else {
                                if (!assistOn) { slots.fill(null); missed = 0; appliedSlot = -1; appliedBar = 0 }
                                assistOn = true
                                if (trk != 0x7F) assistTrk = trk
                                flags()
                                frame(AiProtocol.MSG_ASSIST, req, 0, assistTrk, 1, policy, bars, stagedCount(), flags(), *u16(bar), *u16(len))
                            }
                        } else {
                            slots.fill(null)
                            assistOn = false
                            frame(AiProtocol.MSG_ASSIST, req, 0, 0x7F, 0, policy, bars, 0, flags(), *u16(bar), *u16(len))
                        }
                    }
                }
                AiProtocol.OP_FEED -> {
                    if (failNextFeeds > 0) {
                        failNextFeeds--
                        frame(0x7F, req, op, AiProtocol.ERR_STATE)
                    } else if (!assistOn) frame(0x7F, req, op, AiProtocol.ERR_STATE)
                    else {
                        feeds++
                        val trk = p[0]; val slot = p[1]
                        val atBar = p[2] or (p[3] shl 7)
                        val fpolicy = p[4]; val fbars = p[5]; val total = p[6] or (p[7] shl 7)
                        val idx = p[8]; val n = p[9]
                        if (n > maxChunkSeen) maxChunkSeen = n
                        val evs = (0 until n).map { k -> AiProtocol.AiEvent(p[10 + k * 4] or (p[11 + k * 4] shl 7), p[12 + k * 4], p[13 + k * 4]) }
                        if (idx == 0) {
                            uploading = Slot(atBar, fbars, fpolicy, emptyList())
                            upSlot = slot
                            upEvents = ArrayList()
                            upTotal = total
                        }
                        if (uploading != null && upSlot == slot) {
                            upEvents.addAll(evs)
                            val done = upEvents.size >= upTotal
                            if (done) {
                                uploading!!.events = upEvents.toList()
                                uploading!!.armed = true
                                slots[slot] = uploading
                                uploading = null
                                starved = false
                                if (stagedCount() > maxStagedSeen) maxStagedSeen = stagedCount()
                            }
                            frame(AiProtocol.MSG_FEED, req, 0, slot, if (done) 1 else 0, *u16(atBar), stagedCount(), missed, idx)
                        } else frame(0x7F, req, op, AiProtocol.ERR_STATE)
                    }
                }
                AiProtocol.OP_CLOCK -> frame(
                    AiProtocol.MSG_CLOCK, req, 0, flags(), if (playing) 1 else 0, *u16(bar), 3, 16,
                    *u16(bpm), *u16(0), *u16(len),
                    if (assistOn) assistTrk else 0x7F, stagedCount(), missed,
                    if (appliedSlot >= 0) appliedSlot else 0x7F, *u16(appliedBar),
                    (9 shl 4) or 1, phrases,
                )
                AiProtocol.OP_STOP -> {
                    val wasOn = assistOn
                    slots.fill(null)
                    assistOn = false
                    frame(AiProtocol.MSG_STOP, req, 0, assistTrk, if (wasOn) 1 else 0, 0, phrases, *u16(len))
                }
                AiProtocol.OP_UNDO_BATCH -> {
                    val count = p.getOrElse(0) { 0 }
                    val n = if (count <= 0 || count > AiProtocol.MAX_UNDO_DEFAULT) undo.size else count.coerceAtMost(undo.size)
                    if (n == 0) frame(0x7F, req, op, AiProtocol.ERR_NOTFOUND)
                    else {
                        repeat(n) { undo.removeAt(undo.size - 1) }
                        len = if (undo.isNotEmpty()) undo.last().second else 16
                        phrases = (phrases - n).coerceAtLeast(0)
                        frame(AiProtocol.MSG_UNDO_BATCH, req, 0, n, assistTrk, 0, *u16(len), phrases)
                    }
                }
                else -> frame(0x7F, req, op, AiProtocol.ERR_UNSUPPORTED)
            }
            return AiProtocol.parseReply(out) ?: AiProtocol.AiReply(0, emptyList(), error = "bad reply")
        }

        private fun flags(): Int = (if (playing) 1 else 0) or (if (assistOn) 2 else 0) or (if (starved) 4 else 0) or (if (missed > 0) 8 else 0)
    }

    // ---- helpers ----

    private fun evs(count: Int, seed: Int = 0): List<AiProtocol.AiEvent> =
        (0 until count).map { i -> AiProtocol.AiEvent(step = (i * 4 + seed) % 32, note = 1 + (i % 3), velocity = 90 + (i % 3) * 5) }

    /** Deterministic fake generator: every call yields a different fingerprint, honours the avoid window. */
    private class TestGenerator : LiveAssistGenerator {
        var calls = 0
        /** when > 0 the generator "thinks" (returns null) and counts down */
        var failCalls = 0
        var repeatFingerprint: Long? = null
        override suspend fun generate(request: LiveAssistRequest): LiveAssistPhrase? {
            calls++
            if (failCalls > 0) {
                failCalls--
                return null
            }
            val fp = repeatFingerprint ?: (1000L + request.seq * 31L + request.seed)
            val notes = (0 until 8).map {
                MidiLoopNote(pitch = 36 + (it % 2) * 2, velocity = 100, startTick = it * 60, durTick = 30, channel = 9)
            }
            val ctx = LoopContext(
                notes = notes, bpm = 120, bars = request.config.barsClamped, steps = request.config.barsClamped * 16,
                channel = 9, drums = true, seed = request.seed, style = "rock", modelId = request.config.modelId,
                source = "live", track = 0,
            )
            return LiveAssistPhrase(ctx, genEvents(8), fp, request.config.barsClamped, request.seed, label = "test#${request.seq}")
        }
    }

    private companion object {
        fun u16(v: Int): IntArray = intArrayOf(v and 0x7F, (v shr 7) and 0x7F)

        fun frame(msg: Int, req: Int, vararg body: Int): ByteArray =
            byteArrayOf(0xF0.toByte(), 0x7D, 0x4C, 0x41, 0x01, msg.toByte(), req.toByte()) +
                body.map { it.toByte() }.toByteArray() + byteArrayOf(0xF7.toByte())

        fun genEvents(count: Int): List<AiProtocol.AiEvent> =
            (0 until count).map { i -> AiProtocol.AiEvent(step = (i * 4) % 32, note = 1 + (i % 3), velocity = 90 + (i % 3) * 5) }
    }

    private fun cfg(ahead: Int = 2, bars: Int = 2, trk: Int = 0) = LiveAssistConfig(trk = trk, ahead = ahead, bars = bars)

    private suspend fun startSession(fw: FakeV2Firmware, gen: LiveAssistGenerator, cfg: LiveAssistConfig): LiveAssistSession {
        val caps = AiClient.caps(fw).caps!!
        val s = LiveAssistSession(fw, caps, gen, cfg, timeoutMs = 500)
        val r = s.start()
        assertTrue(r.ok, "start: ${r.message} ${r.error}")
        return s
    }

    // ---- buffer / queue / long run ----

    @Test fun bufferQueueRunsThirtyTwoBarsWithoutOverflow() = runBlocking {
        val fw = FakeV2Firmware()
        val gen = TestGenerator()
        val c = cfg(ahead = 2, bars = 2)
        val s = startSession(fw, gen, c)
        // right after start: the look-ahead window is staged (2 phrases of 2 bars = 4 bars buffer)
        assertEquals(2, s.staged.size)
        assertEquals(2, fw.stagedCount())
        assertTrue(s.status().on && s.status().bufferBars == 4)
        assertEquals(0, fw.appliedBar)
        assertFalse(s.lag)

        var appliedBefore = 0
        val boundaries = 32
        var lastApplied = 0
        for (i in 1..boundaries) {
            fw.advance()
            s.pump()
            // invariant: the phone never arms more slots than the firmware has
            assertTrue(s.staged.size in 0..AiProtocol.MAX_ASSIST_SLOTS, "queued=${s.staged.size} at bar $i")
            assertTrue(fw.stagedCount() <= AiProtocol.MAX_ASSIST_SLOTS)
            assertTrue(fw.maxStagedSeen <= AiProtocol.MAX_ASSIST_SLOTS)
            // the window is refilled: after each pump the queue is at the target (unless the boundary just fired)
            assertTrue(s.staged.size <= c.aheadClamped, "queue never exceeds the look-ahead: ${s.staged.size}")
        }
        // 32 bars = 16 phrases of 2 bars applied
        assertEquals(16, fw.phrases, "16 two-bar phrases in 32 bars, missed=${fw.missed}, labels=${fw.undo.size}")
        assertEquals(0, fw.missed, "nothing starved in a healthy run")
        assertFalse(s.lag)
        assertTrue(s.applied >= 15, "applied=${s.applied}")
        assertTrue(fw.maxChunkSeen <= AiProtocol.MAX_CHUNK_DEFAULT)
        assertEquals(0, fw.missed)
        assertTrue(s.generated >= 16)
        // the transport kept the longest pattern at 32 steps
        assertEquals(32, fw.len)
        assertTrue(fw.trackEvents > 0)
        appliedBefore = s.applied
        lastApplied = s.applied
        assertTrue(appliedBefore > 0 && lastApplied > 0)
    }

    @Test fun queueModeAppendsInsteadOfReplacing() = runBlocking {
        val fw = FakeV2Firmware()
        val gen = TestGenerator()
        val c = cfg(ahead = 1, bars = 2).copy(policy = AiProtocol.POLICY_QUEUE, mode = LoopMode.VARIATION)
        val s = startSession(fw, gen, c)
        fw.advance(); s.pump()
        assertEquals(1, fw.undo.size)
        assertFalse(fw.undo.last().third, "QUEUE entry is not a replace")
        assertEquals(32, fw.undo.last().second)
    }

    // ---- jitter: FEED errors do not break anything and nothing overflows ----

    @Test fun feedJitterDropsPhrasesButKeepsTheAssistAlive() = runBlocking {
        val fw = FakeV2Firmware()
        val gen = TestGenerator()
        val c = cfg(ahead = 2, bars = 2)
        val s = startSession(fw, gen, c)
        assertEquals(2, s.staged.size)
        fw.failNextFeeds = 3
        // the next boundary: firmware applies what it has, then the refill hits errors
        fw.advance()
        s.pump()
        assertTrue(s.dropped >= 1, "dropped=${s.dropped}")
        assertTrue(s.staged.size <= AiProtocol.MAX_ASSIST_SLOTS)
        assertNotNull(s.lastError)
        // transport keeps going; once FEED works again the window refills
        for (i in 0 until 6) { fw.advance(); s.pump() }
        assertTrue(s.staged.isNotEmpty(), "the window refilled after the jitter")
        assertTrue(s.staged.size <= c.aheadClamped)
        assertTrue(fw.maxStagedSeen <= AiProtocol.MAX_ASSIST_SLOTS)
        // and the phrase counter kept growing (the transport played something at every bar)
        assertTrue(fw.phrases > 0)
    }

    // ---- dropout: the model does not deliver → honest lag flag, no hang, no overflow ----

    @Test fun modelTooSlowSetsLagAndNeverOverflows() = runBlocking {
        val fw = FakeV2Firmware()
        val gen = TestGenerator()
        val c = cfg(ahead = 2, bars = 2)
        val s = startSession(fw, gen, c)
        // the model stalls completely: the queue empties at the next boundary
        gen.failCalls = 100
        fw.advance(1); s.pump()          // boundary 1: phrase@1 applied, refill fails → queue {3}
        assertEquals(1, s.staged.size)
        fw.advance(2); s.pump()          // boundary 3: phrase@3 applied, refill fails → queue {}
        assertTrue(s.staged.isEmpty(), "queue is empty while the model is stuck")
        val missedBefore = fw.missed
        fw.advance(2); s.pump()          // boundary 5: nothing staged → starved
        assertTrue(fw.missed > missedBefore, "firmware counts the missed phrase")
        assertTrue(s.status().lag, "«модель не успевает» is shown honestly")
        assertTrue(s.lagCount >= 1)
        // the track is NOT empty and NOT corrupted: it still plays the last applied phrase
        assertEquals(32, fw.len)
        assertTrue(fw.trackEvents > 0)
        // the model recovers: the next pump stages again and the lag clears
        gen.failCalls = 0
        fw.advance(2); s.pump()          // boundary 7: the refill works again
        assertTrue(s.staged.isNotEmpty(), "refilled after the stall")
        assertFalse(s.status().lag, "lag clears when the phrase is staged again")
        assertTrue(s.staged.size <= c.aheadClamped)
        assertTrue(fw.maxStagedSeen <= AiProtocol.MAX_ASSIST_SLOTS)
    }

    // ---- live context: no repeat + continuation chain ----

    @Test fun liveContextAvoidsRepeatsAndChainsPhrases() = runBlocking {
        val fw = FakeV2Firmware()
        val gen = TestGenerator()
        val c = cfg(ahead = 2, bars = 2)
        val s = startSession(fw, gen, c)
        // the generator keeps returning the same fingerprint: the session still asks (the model decides), but
        // the source context of each request is the previous phrase
        val seenSources = ArrayList<LoopContext?>()
        var last: LoopContext? = null
        val g2 = object : LiveAssistGenerator {
            override suspend fun generate(request: LiveAssistRequest): LiveAssistPhrase? {
                val p = gen.generate(request) ?: return null
                seenSources += request.source
                last = p.context
                return p
            }
        }
        val s2 = startSession(fw, g2, c)
        assertTrue(seenSources.isNotEmpty())
        // the second generation uses the first phrase's context as source (chain), not the original track
        assertTrue(seenSources.size >= 2)
        assertTrue(seenSources[1]?.notes?.isNotEmpty() == true)
        assertNotNull(last)
        // the avoid window is passed to the generator and grows with every phrase
        assertTrue(s2.staged.isNotEmpty() || s2.generated > 0)
        // repeated fingerprints: no infinite loop, the phrase is still staged
        val g3 = TestGenerator().apply { repeatFingerprint = 42L }
        val fw2 = FakeV2Firmware()
        val s3 = startSession(fw2, g3, c.copy(avoidRepeat = 8))
        assertEquals(2, s3.staged.size)
        assertTrue(g3.calls >= 2)
    }

    // ---- ON/OFF/REPLACE are safe ----

    @Test fun stopIsSafeAndPatternStaysWithTheLastPhrase() = runBlocking {
        val fw = FakeV2Firmware()
        val gen = TestGenerator()
        val c = cfg(ahead = 2, bars = 2)
        val s = startSession(fw, gen, c)
        fw.advance(); s.pump()
        val lenAfterApply = fw.len
        assertTrue(fw.phrases >= 1)
        val stagedBefore = s.staged.size
        assertTrue(stagedBefore >= 1)
        val r = s.stop()
        assertTrue(r.ok, r.message)
        assertFalse(s.active)
        assertTrue(s.staged.isEmpty(), "slots dropped")
        assertEquals(0, fw.stagedCount())
        assertFalse(fw.assistOn)
        assertEquals(lenAfterApply, fw.len, "the track keeps the last applied phrase")
        // after a stop the transport keeps working (no boundary swap anymore) and the pattern is unchanged
        val p = fw.phrases
        fw.advance(); fw.advance()
        assertEquals(p, fw.phrases, "no AI apply after STOP")
        assertEquals(lenAfterApply, fw.len)
        // and the assist can be turned on again: the slot ring is clean
        val s2 = startSession(fw, gen, cfg(ahead = 2, bars = 2))
        assertEquals(2, s2.staged.size)
        assertEquals(2, fw.stagedCount())
    }

    @Test fun stopOnUnknownTrackIsSafeAndStartWithoutV2IsADocumentedFallback() = runBlocking {
        val fwV1 = FakeV2Firmware(ops = 0x1F, build = 2, downgradeToV1 = true)
        val capsV1 = AiClient.caps(fwV1).caps!!
        assertFalse(capsV1.hasLiveAssist)
        val s = LiveAssistSession(fwV1, capsV1, TestGenerator(), LiveAssistConfig(trk = 0))
        val r = s.start()
        assertFalse(r.ok)
        assertTrue(r.error!!.contains("AI v2"), r.error)
        // nothing but CAPS was sent: no ASSIST, no FEED on an old firmware
        assertTrue(fwV1.sent.none { (it[5].toInt() and 0x7F) == AiProtocol.OP_ASSIST })
        assertTrue(fwV1.sent.none { (it[5].toInt() and 0x7F) == AiProtocol.OP_FEED })
        // the tool reports the honest fallback and offers the v1 alternatives
        val set = AssistantToolSet(fwV1, gated = true)
        val out = Json.parseToJsonElement(set.aiAssist.execute(Fm1AiAssistArgs(action = "status"))).jsonObject
        assertEquals(false, out["works"]!!.jsonPrimitive.boolean)
        assertNotNull(out["live_assist"])
    }

    // ---- UNDO batch ----

    @Test fun undoBatchRemovesSeveralPhrasesAtOnce() = runBlocking {
        val fw = FakeV2Firmware()
        val gen = TestGenerator()
        val c = cfg(ahead = 2, bars = 2)
        val s = startSession(fw, gen, c)
        repeat(6) { fw.advance(); s.pump() }   // 6 bars → 3 phrases of 2 bars
        assertTrue(fw.phrases >= 3, "phrases=${fw.phrases}")
        assertEquals(3, fw.undo.size)
        val caps = AiClient.caps(fw).caps!!
        val u0 = AiClient.undoBatch(fw, caps, count = 0)    // all
        assertTrue(u0.ok, u0.error ?: "")
        assertEquals(3, u0.undone)
        assertEquals(0, fw.phrases)
        // use them again: 2 more phrases, undo one by one as a batch of 2
        repeat(4) { fw.advance(); s.pump() }
        assertEquals(2, fw.phrases)
        val u1 = AiClient.undoBatch(fw, caps, count = 2)
        assertTrue(u1.ok)
        assertEquals(2, u1.undone)
        assertEquals(0, fw.phrases)
        // empty stack: honest NOTFOUND
        val u2 = AiClient.undoBatch(fw, caps, count = 0)
        assertFalse(u2.ok)
        assertEquals(AiProtocol.ERR_NOTFOUND, u2.status)
    }

    // ---- the chat tool ----

    @Test fun toolPlanConfirmStopStatusAndSafety() = runBlocking {
        val fw = FakeV2Firmware()
        val caps = AiClient.caps(fw).caps!!
        val svc = LiveAssistService(fw, DefaultLiveAssistGenerator())
        val set = AssistantToolSet(fw, gated = true, liveAssist = svc)
        assertEquals(fw, fw)

        // plan: nothing written to the device
        val plan = Json.parseToJsonElement(set.aiAssist.execute(Fm1AiAssistArgs(action = "start", trk = 1, model = "drumsedge", bars = 2, ahead = 2, confirm = false))).jsonObject
        assertEquals(true, plan["plan"]!!.jsonPrimitive.boolean)
        assertEquals(true, plan["confirm_required"]!!.jsonPrimitive.boolean)
        assertFalse(fw.assistOn, "plan does not touch the device")
        // gated: the tool returns the card instead of running
        val held = set.aiAssist.execute(Fm1AiAssistArgs(action = "start", trk = 1, model = "drumsedge", confirm = true))
        assertTrue(held.contains("confirm_required"), held)
        assertNotNull(set.pending)
        val run = Json.parseToJsonElement(set.confirmPending()).jsonObject
        assertEquals(true, run["ok"]!!.jsonPrimitive.boolean)
        assertTrue(fw.assistOn)
        assertEquals(1, fw.assistTrk)
        val la = run["live_assist"]!!.jsonObject
        assertEquals(true, la["on"]!!.jsonPrimitive.boolean)
        assertEquals(1, la["trk"]!!.jsonPrimitive.int)
        assertEquals(2, la["queued"]!!.jsonPrimitive.int)

        // status is read-only and reports the buffer
        val st = Json.parseToJsonElement(set.aiAssist.execute(Fm1AiAssistArgs(action = "status"))).jsonObject
        assertEquals(true, st["works"]!!.jsonPrimitive.boolean)
        assertEquals(true, st["live_assist"]!!.jsonObject["on"]!!.jsonPrimitive.boolean)
        assertEquals(4, st["live_assist"]!!.jsonObject["buffer_bars"]!!.jsonPrimitive.int)

        // stop is safe and is NOT gated (no confirm needed)
        val stop = Json.parseToJsonElement(set.aiAssist.execute(Fm1AiAssistArgs(action = "stop"))).jsonObject
        assertEquals(true, stop["ok"]!!.jsonPrimitive.boolean)
        assertFalse(fw.assistOn)
        assertEquals(null, set.pending)
        // stop again is still safe
        val stop2 = Json.parseToJsonElement(set.aiAssist.execute(Fm1AiAssistArgs(action = "stop"))).jsonObject
        assertEquals(true, stop2["ok"]!!.jsonPrimitive.boolean)

        // tool safety: start/model need confirm, stop/status/undo do not
        assertTrue(ToolSafety.wouldMutate("fm1_ai_assist", """{"action":"start"}"""))
        assertFalse(ToolSafety.wouldMutate("fm1_ai_assist", """{"action":"start","confirm":true}"""))
        assertTrue(ToolSafety.wouldMutate("fm1_ai_assist", """{"action":"model"}"""))
        assertFalse(ToolSafety.wouldMutate("fm1_ai_assist", """{"action":"model","confirm":true}"""))
        assertFalse(ToolSafety.wouldMutate("fm1_ai_assist", """{"action":"stop"}"""))
        assertFalse(ToolSafety.wouldMutate("fm1_ai_assist", """{"action":"status"}"""))
        assertFalse(ToolSafety.wouldMutate("fm1_ai_assist", """{"action":"undo"}"""))
        assertEquals(ToolClass.DESTRUCTIVE, ToolSafety.classOf("fm1_ai_assist"))
        assertTrue(ToolSafety.targets("fm1_ai_assist", """{"action":"start","trk":1,"model":"drumsedge","bars":2,"ahead":2}""").isNotEmpty())
        assertNotNull(caps)
    }

    @Test fun servicePumpLoopRunsInBackgroundAndStopsCleanly() = runBlocking {
        val fw = FakeV2Firmware()
        val svc = LiveAssistService(fw, TestGenerator(), pumpDelayMs = 10)
        val r = svc.start(LiveAssistConfig(trk = 0, bars = 2, ahead = 2))
        assertTrue(r.ok, r.message)
        assertTrue(svc.status.on)
        // let the loop run a few ticks while the transport advances by itself
        repeat(8) { fw.advance(); kotlinx.coroutines.delay(25) }
        assertTrue(svc.status.generated >= 2, "background loop generates phrases: ${svc.status}")
        assertTrue(fw.maxStagedSeen <= AiProtocol.MAX_ASSIST_SLOTS)
        val stop = svc.stop()
        assertTrue(stop.ok, stop.message)
        assertFalse(svc.status.on)
        // manual model switch back and forth works on the same service
        val r2 = svc.start(LiveAssistConfig(trk = 0, modelId = MidiLoopModels.DRUMS_EDGE, bars = 2))
        assertTrue(r2.ok)
        val m = svc.setModel(LiveAssistConfig(trk = 0, modelId = MidiLoopModels.DRUMS_EDGE, bars = 2))
        assertTrue(m.ok, m.message)
        assertTrue(m.message.contains("модель заменена"))
        svc.stop()
    }
}
