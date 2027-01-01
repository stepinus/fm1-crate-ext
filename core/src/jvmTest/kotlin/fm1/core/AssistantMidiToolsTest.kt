package fm1.core

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Raw MIDI tools against a fake device: exact MIDI byte sequences, validation ranges, the
 * step-record LCP/note sequence (with and without confirm), honest unsupported/error paths, and
 * the operation budget / repeat guard.
 */
class AssistantMidiToolsTest {
    private open class FakeMidiDevice(
        var lcpAvailable: Boolean = true,
        var connected: Boolean = true,
        var playing: Int = 0,
        var failNoteOnAt: Int = -1,
        var failNoteOffAt: Int = -1,
    ) : AssistantDevice {
        val ops = ArrayList<String>()
        val rawSent = ArrayList<List<Int>>()
        val noteCalls = ArrayList<Pair<List<MidiNoteSpec>, Pair<Int, Boolean>>>()
        val ccCalls = ArrayList<Triple<Int, Int, Int>>()
        val midiIn = ArrayDeque<MidiInMessage>()
        var noteOnCount = 0
        var noteOffCount = 0
        var dropFirstDrain = false
        var drainCalls = 0

        var state = LcpState(
            available = lcpAvailable,
            transport = LcpReply.TransportState(rev = 1, play = playing, rec = 0, rmode = 0, cin = 0, clk = 0, songOn = 0, bpmX10 = 1200),
            selected = LcpReply.TrackSelected(rev = 1, uiTrk = 0, instTrk = 0, dsound = 0, r2Page = 0),
        )

        override suspend fun connect(): DeviceSnapshot = snapshot()
        override suspend fun disconnect() { connected = false }
        override suspend fun snapshot(): DeviceSnapshot = DeviceSnapshot(
            connected = connected, name = "FM-1", firmware = Fm1Firmware.LOOM8.id, version = "0.47", source = "usb",
        )
        override suspend fun drainEvents(): List<AssistantEvent> = emptyList()
        override suspend fun press(id: Int, down: Boolean): Boolean = true
        override suspend fun turn(encoder: Int, clicks: Int): Boolean = true
        override suspend fun master(value: Int): Boolean = true
        override suspend fun releaseAll() {}
        override suspend fun play(): Boolean = true
        override suspend fun stop(): Boolean = true
        override suspend fun setFirmware(fw: Fm1Firmware) {}

        override suspend fun lcpState(): LcpState = state

        override suspend fun lcpCommand(cmd: Int, args: IntArray, timeoutMs: Long): LcpCommandResult {
            val name = when (cmd) {
                Lcp.CMD_SELECT_TRACK -> "SELECT_TRACK"
                Lcp.CMD_TRANSPORT_SET -> "TRANSPORT_SET"
                Lcp.CMD_RECORD_SET -> "RECORD_SET"
                else -> "CMD_$cmd"
            }
            ops += "lcp:$name(${args.joinToString(",")})"
            when (cmd) {
                Lcp.CMD_TRANSPORT_SET -> state = state.copy(transport = state.transport!!.copy(play = args[0]))
                Lcp.CMD_SELECT_TRACK -> state = state.copy(selected = LcpReply.TrackSelected(1, args[0], args[0], 0, 0))
                Lcp.CMD_RECORD_SET -> state = state.copy(transport = state.transport!!.copy(rmode = args[0], rec = if (args[0] == 0) 0 else 1))
            }
            return LcpCommandResult(ok = true, ack = LcpReply.Ack(1, cmd, Lcp.ERR_OK, 1))
        }

        override suspend fun midiRaw(bytes: ByteArray): DeviceResult {
            rawSent += bytes.map { it.toInt() and 0xFF }
            ops += "raw:" + bytes.joinToString(",") { (it.toInt() and 0xFF).toString(16) }
            return DeviceResult(true)
        }

        override suspend fun midiNote(notes: List<MidiNoteSpec>, channel: Int, on: Boolean): DeviceResult {
            noteCalls += notes.toList() to (channel to on)
            if (on) {
                noteOnCount++
                if (failNoteOnAt == noteOnCount) return DeviceResult(false, "noteOn failed")
                ops += "note:on:$channel:" + notes.joinToString(",") { "${it.note}:${it.velocity}" }
            } else {
                noteOffCount++
                if (failNoteOffAt == noteOffCount) return DeviceResult(false, "noteOff failed")
                ops += "note:off:$channel:" + notes.joinToString(",") { it.note.toString() }
            }
            rawSent += MidiRaw.chord(notes, channel, on).map { it.toInt() and 0xFF }
            return DeviceResult(true)
        }

        override suspend fun midiCc(channel: Int, cc: Int, value: Int): DeviceResult {
            ccCalls += Triple(channel, cc, value)
            ops += "cc:$channel:$cc:$value"
            rawSent += MidiRaw.cc(channel, cc, value).map { it.toInt() and 0xFF }
            return DeviceResult(true)
        }

        override suspend fun drainMidiIn(): List<MidiInMessage> {
            drainCalls++
            if (dropFirstDrain && drainCalls == 1) return emptyList()
            val out = midiIn.toList()
            midiIn.clear()
            return out
        }
    }

    /** A transport without raw MIDI at all: only the default AssistantDevice methods answer. */
    private class BareDevice : AssistantDevice {
        override suspend fun connect(): DeviceSnapshot = DeviceSnapshot(connected = true, name = "fake", firmware = Fm1Firmware.LOOM8.id)
        override suspend fun disconnect() {}
        override suspend fun snapshot(): DeviceSnapshot = DeviceSnapshot(connected = true, name = "fake", firmware = Fm1Firmware.LOOM8.id)
        override suspend fun drainEvents(): List<AssistantEvent> = emptyList()
        override suspend fun press(id: Int, down: Boolean): Boolean = false
        override suspend fun turn(encoder: Int, clicks: Int): Boolean = false
        override suspend fun master(value: Int): Boolean = false
        override suspend fun releaseAll() {}
        override suspend fun play(): Boolean = false
        override suspend fun stop(): Boolean = false
        override suspend fun setFirmware(fw: Fm1Firmware) {}
    }

    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    @Test fun midiNoteSendsChordThenOffWithRealVelocityAndValidates() = runBlocking {
        val d = FakeMidiDevice()
        val set = AssistantToolSet(d)
        val out = set.midiNote.execute(Fm1MidiNoteArgs(notes = "60:100,64:90", channel = 13, durationMs = 1))
        val j = json(out)
        assertTrue(j["ok"]!!.jsonPrimitive.boolean, out)
        assertEquals(13, j["channel"]!!.jsonPrimitive.int)
        assertEquals(2, j["notes"]!!.jsonArray.size)

        // Exact wire bytes: note-on both notes (status 0x90|13 = 0x9D), then note-off both (0x80|13 = 0x8D, velocity 0).
        assertEquals(listOf(0x9D, 60, 100, 0x9D, 64, 90), d.rawSent[0])
        assertEquals(listOf(0x8D, 60, 0, 0x8D, 64, 0), d.rawSent[1])
        assertEquals(2, d.noteCalls.size)
        assertEquals(listOf(MidiNoteSpec(60, 100), MidiNoteSpec(64, 90)), d.noteCalls[0].first)
        assertEquals(13 to true, d.noteCalls[0].second)
        assertEquals(13 to false, d.noteCalls[1].second)

        // Defaults: channel 13, velocity 100 for notes without :velocity.
        d.noteCalls.clear(); d.rawSent.clear()
        val defaults = json(set.midiNote.execute(Fm1MidiNoteArgs(notes = "36", durationMs = 1)))
        assertTrue(defaults["ok"]!!.jsonPrimitive.boolean)
        assertEquals(listOf(0x9D, 36, 100), d.rawSent[0])
        assertEquals(13 to true, d.noteCalls[0].second)

        // Validation: nothing is sent on bad input.
        d.noteCalls.clear(); d.rawSent.clear()
        for ((args, needle) in listOf(
            Fm1MidiNoteArgs(notes = "60", channel = 16) to "channel must be 0..15",
            Fm1MidiNoteArgs(notes = "60", channel = -1) to "channel must be 0..15",
            Fm1MidiNoteArgs(notes = "60", velocity = 0) to "velocity must be 1..127",
            Fm1MidiNoteArgs(notes = "60", velocity = 128) to "velocity must be 1..127",
            Fm1MidiNoteArgs(notes = "60", durationMs = 0) to "durationMs must be 1..2000",
            Fm1MidiNoteArgs(notes = "60", durationMs = 2001) to "durationMs must be 1..2000",
            Fm1MidiNoteArgs(notes = "") to "notes пуст",
            Fm1MidiNoteArgs(notes = "128") to "0..127",
            Fm1MidiNoteArgs(notes = "-1") to "0..127",
            Fm1MidiNoteArgs(notes = "60:0") to "1..127",
            Fm1MidiNoteArgs(notes = "60:abc") to "плохая velocity",
            Fm1MidiNoteArgs(notes = "60:100:1") to "плохой токен",
            Fm1MidiNoteArgs(notes = (0..16).joinToString(",")) to "слишком много нот",
        )) {
            val res = json(set.midiNote.execute(args))
            assertFalse(res["ok"]!!.jsonPrimitive.boolean, "$args -> $res")
            assertTrue(res["error"]!!.jsonPrimitive.content.contains(needle), "$args -> $res")
        }
        assertTrue(d.noteCalls.isEmpty(), "invalid args must not reach the device")
    }

    @Test fun midiCcSendsExactBytesAndValidates() = runBlocking {
        val d = FakeMidiDevice()
        val set = AssistantToolSet(d)
        val out = json(set.midiCc.execute(Fm1MidiCcArgs(cc = 74, value = 64)))
        assertTrue(out["ok"]!!.jsonPrimitive.boolean, out.toString())
        assertEquals(13, out["channel"]!!.jsonPrimitive.int)
        assertEquals(listOf(0xBD, 74, 64), d.rawSent.single(), "0xB0|13 = 0xBD, CC 74, value 64")
        assertEquals(listOf(Triple(13, 74, 64)), d.ccCalls)

        d.ccCalls.clear(); d.rawSent.clear()
        set.midiCc.execute(Fm1MidiCcArgs(cc = 7, value = 127, channel = 0))
        assertEquals(listOf(0xB0, 7, 127), d.rawSent.single())
        assertEquals(listOf(Triple(0, 7, 127)), d.ccCalls)

        d.ccCalls.clear(); d.rawSent.clear()
        for ((args, needle) in listOf(
            Fm1MidiCcArgs(cc = 128, value = 1) to "cc must be 0..127",
            Fm1MidiCcArgs(cc = -1, value = 1) to "cc must be 0..127",
            Fm1MidiCcArgs(cc = 7, value = 128) to "value must be 0..127",
            Fm1MidiCcArgs(cc = 7, value = 0, channel = 16) to "channel must be 0..15",
        )) {
            val res = json(set.midiCc.execute(args))
            assertFalse(res["ok"]!!.jsonPrimitive.boolean, "$args -> $res")
            assertTrue(res["error"]!!.jsonPrimitive.content.contains(needle), "$args -> $res")
        }
        assertTrue(d.ccCalls.isEmpty(), "invalid args must not reach the device")
    }

    @Test fun recordStepsWithoutConfirmOnlyReturnsPlanAndTouchesNothing() = runBlocking {
        val d = FakeMidiDevice()
        val set = AssistantToolSet(d)
        val out = json(set.midiRecordSteps.execute(Fm1MidiRecordStepsArgs(track = 0, chords = "60:100; 63:90,67:100")))
        assertTrue(out["ok"]!!.jsonPrimitive.boolean)
        assertEquals("not_sent", out["status"]!!.jsonPrimitive.content)
        assertEquals(false, out["confirm"]!!.jsonPrimitive.boolean)
        assertEquals(false, out["sent"]!!.jsonPrimitive.boolean)
        assertEquals(0, out["track"]!!.jsonPrimitive.int)
        assertEquals(13, out["channel"]!!.jsonPrimitive.int)
        assertEquals(2, out["chords"]!!.jsonPrimitive.int)
        assertEquals(3, out["notes"]!!.jsonPrimitive.int)
        val steps = out["steps"]!!.jsonArray
        assertEquals(2, steps.size)
        assertEquals(1, steps[0].jsonObject["notes"]!!.jsonArray.size)
        assertEquals(2, steps[1].jsonObject["notes"]!!.jsonArray.size)
        assertEquals(60, steps[0].jsonObject["notes"]!!.jsonArray[0].jsonObject["note"]!!.jsonPrimitive.int)
        assertEquals(100, steps[0].jsonObject["notes"]!!.jsonArray[0].jsonObject["velocity"]!!.jsonPrimitive.int)
        assertTrue(out["requires"]!!.jsonArray.size >= 4)
        assertTrue(d.ops.isEmpty(), "confirm=false must not send LCP or MIDI: ${d.ops}")
        assertTrue(d.noteCalls.isEmpty() && d.rawSent.isEmpty())

        // Validation.
        for ((args, needle) in listOf(
            Fm1MidiRecordStepsArgs(track = 8, chords = "60") to "track must be 0..7",
            Fm1MidiRecordStepsArgs(track = -1, chords = "60") to "track must be 0..7",
            Fm1MidiRecordStepsArgs(track = 0, chords = "60", channel = 16) to "channel must be 0..15",
            Fm1MidiRecordStepsArgs(track = 0, chords = "") to "chords пуст",
            Fm1MidiRecordStepsArgs(track = 0, chords = "60:0") to "1..127",
            Fm1MidiRecordStepsArgs(track = 0, chords = "60; 128") to "0..127",
            Fm1MidiRecordStepsArgs(track = 0, chords = (0 until 65).joinToString(";") { "60" }) to "слишком много аккордов",
            Fm1MidiRecordStepsArgs(track = 0, chords = (0..8).joinToString(",") { "60" }) to "слишком много нот",
        )) {
            val res = json(set.midiRecordSteps.execute(args))
            assertFalse(res["ok"]!!.jsonPrimitive.boolean, "$args -> $res")
            assertTrue(res["error"]!!.jsonPrimitive.content.contains(needle), "$args -> $res")
        }
        assertTrue(d.ops.isEmpty())
    }

    @Test fun recordStepsWithConfirmSendsExactSequenceAndDisarms() = runBlocking {
        val d = FakeMidiDevice(playing = 1) // playing: the tool must STOP first
        val set = AssistantToolSet(d)
        val out = json(set.midiRecordSteps.execute(Fm1MidiRecordStepsArgs(track = 0, chords = "60:100; 63:90,67:100", confirm = true)))
        assertTrue(out["ok"]!!.jsonPrimitive.boolean, out.toString())
        assertEquals("recorded", out["status"]!!.jsonPrimitive.content)
        assertEquals(true, out["sent"]!!.jsonPrimitive.boolean)
        assertEquals(2, out["recorded"]!!.jsonPrimitive.int)
        assertEquals(true, out["disarmed"]!!.jsonPrimitive.boolean)
        assertEquals(2, out["steps"]!!.jsonArray.size)
        assertEquals(
            listOf(0x9D, 63, 90, 0x9D, 67, 100),
            out["steps"]!!.jsonArray[1].jsonObject["noteOnBytes"]!!.jsonArray.map { it.jsonPrimitive.int },
        )
        assertEquals(
            listOf(0x8D, 63, 0, 0x8D, 67, 0),
            out["steps"]!!.jsonArray[1].jsonObject["noteOffBytes"]!!.jsonArray.map { it.jsonPrimitive.int },
        )

        // Exact LCP + note order: STOP → SELECT_TRACK(0) → RECORD_SET(2) → per chord noteOn/noteOff → RECORD_SET(0).
        assertEquals(
            listOf(
                "lcp:TRANSPORT_SET(0)",
                "lcp:SELECT_TRACK(0)",
                "lcp:RECORD_SET(2)",
                "note:on:13:60:100",
                "note:off:13:60",
                "note:on:13:63:90,67:100",
                "note:off:13:63,67",
                "lcp:RECORD_SET(0)",
            ),
            d.ops,
        )
        assertEquals(
            listOf(
                listOf(0x9D, 60, 100),
                listOf(0x8D, 60, 0),
                listOf(0x9D, 63, 90, 0x9D, 67, 100),
                listOf(0x8D, 63, 0, 0x8D, 67, 0),
            ),
            d.rawSent,
        )
        assertEquals(4, d.noteCalls.size)
        assertTrue(d.noteCalls.all { it.second.first == 13 }, "default channel 13 = selected track")
        assertEquals(0, d.state.transport!!.rmode, "step record disarmed at the end")
        assertEquals(0, d.state.selected!!.uiTrk, "track 0 (T1) selected")

        // Explicit track 2 with explicit channel 2: SELECT_TRACK(2) and notes on channel 2.
        val d2 = FakeMidiDevice()
        val set2 = AssistantToolSet(d2)
        val out2 = json(set2.midiRecordSteps.execute(Fm1MidiRecordStepsArgs(track = 2, chords = "36", confirm = true, channel = 2)))
        assertTrue(out2["ok"]!!.jsonPrimitive.boolean, out2.toString())
        assertEquals(
            listOf("lcp:TRANSPORT_SET(0)", "lcp:SELECT_TRACK(2)", "lcp:RECORD_SET(2)", "note:on:2:36:100", "note:off:2:36", "lcp:RECORD_SET(0)"),
            d2.ops,
        )
        assertEquals(listOf(0x92, 36, 100), d2.rawSent[0])
    }

    @Test fun recordStepsReportsHonestFailuresAndAlwaysDisarms() = runBlocking {
        // LCP unavailable (x0x / stock firmware): honest error, nothing sent.
        val noLcp = FakeMidiDevice(lcpAvailable = false)
        noLcp.state = LcpState(available = false)
        val res = json(AssistantToolSet(noLcp).midiRecordSteps.execute(Fm1MidiRecordStepsArgs(track = 0, chords = "60", confirm = true)))
        assertFalse(res["ok"]!!.jsonPrimitive.boolean)
        assertEquals("lcp_unavailable", res["status"]!!.jsonPrimitive.content)
        assertTrue(res["error"]!!.jsonPrimitive.content.contains("LCP недоступен"), res.toString())
        assertTrue(noLcp.ops.isEmpty())

        // noteOff fails on the 2nd chord: recorded=1 reported, step record still disarmed.
        val offFail = FakeMidiDevice(failNoteOffAt = 2)
        val r2 = json(AssistantToolSet(offFail).midiRecordSteps.execute(Fm1MidiRecordStepsArgs(track = 1, chords = "60; 62; 64", confirm = true)))
        assertFalse(r2["ok"]!!.jsonPrimitive.boolean)
        assertEquals("error", r2["status"]!!.jsonPrimitive.content)
        assertEquals(1, r2["recorded"]!!.jsonPrimitive.int)
        assertTrue(r2["error"]!!.jsonPrimitive.content.contains("noteOff"), r2.toString())
        assertEquals("lcp:RECORD_SET(0)", offFail.ops.last(), "must disarm even after failure")
        assertEquals(0, offFail.state.transport!!.rmode)

        // noteOn fails on the 1st chord: recorded=0, disarmed.
        val onFail = FakeMidiDevice(failNoteOnAt = 1)
        val r3 = json(AssistantToolSet(onFail).midiRecordSteps.execute(Fm1MidiRecordStepsArgs(track = 0, chords = "60; 62", confirm = true)))
        assertFalse(r3["ok"]!!.jsonPrimitive.boolean)
        assertEquals(0, r3["recorded"]!!.jsonPrimitive.int)
        assertTrue(r3["error"]!!.jsonPrimitive.content.contains("noteOn"), r3.toString())
        assertEquals("lcp:RECORD_SET(0)", onFail.ops.last())

        // Play did not stop (state keeps reporting play=1): fail before arming record.
        val stillPlaying = FakeMidiDevice(playing = 1)
        val selRes = AssistantToolSet(stillPlaying).midiRecordSteps.execute(Fm1MidiRecordStepsArgs(track = 0, chords = "60", confirm = true))
        // Fake updates play on TRANSPORT_SET(0), so this one succeeds; verify stop were first ops.
        assertTrue(json(selRes)["ok"]!!.jsonPrimitive.boolean, selRes)
        assertEquals("lcp:TRANSPORT_SET(0)", stillPlaying.ops.first())
    }

    @Test fun recordStepsRefusesWhenTransportStaysPlaying() = runBlocking {
        val d = object : FakeMidiDevice(playing = 1) {
            override suspend fun lcpCommand(cmd: Int, args: IntArray, timeoutMs: Long): LcpCommandResult {
                if (cmd == Lcp.CMD_TRANSPORT_SET) return LcpCommandResult(ok = true, ack = LcpReply.Ack(1, cmd, Lcp.ERR_OK, 1))
                return super.lcpCommand(cmd, args, timeoutMs)
            }
        }
        val out = json(AssistantToolSet(d).midiRecordSteps.execute(Fm1MidiRecordStepsArgs(track = 0, chords = "60", confirm = true)))
        assertFalse(out["ok"]!!.jsonPrimitive.boolean, out.toString())
        assertEquals("stop_failed", out["status"]!!.jsonPrimitive.content)
        assertTrue(out["error"]!!.jsonPrimitive.content.contains("не остановился"), out.toString())
        assertTrue(d.ops.none { it.startsWith("note:") || it.contains("RECORD_SET") }, "must not arm/record when still playing: ${d.ops}")
    }

    @Test fun unsupportedTransportReportsHonestError() = runBlocking {
        val set = AssistantToolSet(BareDevice())
        val note = json(set.midiNote.execute(Fm1MidiNoteArgs(notes = "60", durationMs = 1)))
        assertFalse(note["ok"]!!.jsonPrimitive.boolean)
        assertEquals("send_failed", note["status"]!!.jsonPrimitive.content)
        assertTrue(note["error"]!!.jsonPrimitive.content.contains("недоступен"), note.toString())

        val cc = json(set.midiCc.execute(Fm1MidiCcArgs(cc = 74, value = 64)))
        assertFalse(cc["ok"]!!.jsonPrimitive.boolean)
        assertEquals("send_failed", cc["status"]!!.jsonPrimitive.content)
        assertTrue(cc["error"]!!.jsonPrimitive.content.contains("недоступен"), cc.toString())

        val rec = json(set.midiRecordSteps.execute(Fm1MidiRecordStepsArgs(track = 0, chords = "60", confirm = true)))
        assertFalse(rec["ok"]!!.jsonPrimitive.boolean)
        assertEquals("lcp_unavailable", rec["status"]!!.jsonPrimitive.content)
    }

    @Test fun midiListenCollectsIncomingMessagesAndChecksConnection() = runBlocking {
        val d = FakeMidiDevice()
        d.dropFirstDrain = true // first drain inside the tool drops stale messages
        d.midiIn += MidiInMessage(MidiRaw.KIND_NOTE_ON, listOf(0x9D, 60, 100), 13, 60, 100)
        d.midiIn += MidiInMessage(MidiRaw.KIND_CC, listOf(0xBD, 74, 64), 13, 74, 64)
        d.midiIn += MidiInMessage(MidiRaw.KIND_CLOCK, listOf(0xF8), null, null, null)
        val set = AssistantToolSet(d)
        val out = json(set.midiListen.execute(Fm1MidiListenArgs(ms = 50)))
        assertTrue(out["ok"]!!.jsonPrimitive.boolean, out.toString())
        assertEquals(50, out["listenedMs"]!!.jsonPrimitive.int)
        val msgs = out["messages"]!!.jsonArray
        assertEquals(3, msgs.size)
        assertEquals(out["count"]!!.jsonPrimitive.int, msgs.size)
        assertEquals("note_on", msgs[0].jsonObject["kind"]!!.jsonPrimitive.content)
        assertEquals(13, msgs[0].jsonObject["channel"]!!.jsonPrimitive.int)
        assertEquals(60, msgs[0].jsonObject["data1"]!!.jsonPrimitive.int)
        assertEquals(100, msgs[0].jsonObject["data2"]!!.jsonPrimitive.int)
        assertEquals("cc", msgs[1].jsonObject["kind"]!!.jsonPrimitive.content)
        assertEquals("clock", msgs[2].jsonObject["kind"]!!.jsonPrimitive.content)

        // Not connected: honest error, no waiting.
        val off = FakeMidiDevice(connected = false)
        val offOut = json(AssistantToolSet(off).midiListen.execute(Fm1MidiListenArgs(ms = 50)))
        assertFalse(offOut["ok"]!!.jsonPrimitive.boolean)
        assertEquals("not_connected", offOut["status"]!!.jsonPrimitive.content)
        assertEquals(0, off.drainCalls)
    }

    @Test fun budgetCountsEachMidiCallOnceAndRepeatGuardApplies() = runBlocking {
        val d = FakeMidiDevice()
        val set = AssistantToolSet(d)
        set.midiNote.execute(Fm1MidiNoteArgs(notes = "60", durationMs = 1))
        set.midiCc.execute(Fm1MidiCcArgs(cc = 74, value = 1))
        set.midiRecordSteps.execute(Fm1MidiRecordStepsArgs(track = 0, chords = "60", confirm = false))
        assertEquals(3, set.traces.size, "each MIDI tool call is exactly one budgeted operation")
        assertTrue("fm1_midi_note" !in AssistantToolSet.REPEAT_EXEMPT)
        assertTrue("fm1_midi_cc" !in AssistantToolSet.REPEAT_EXEMPT)
        assertTrue("fm1_midi_record_steps" !in AssistantToolSet.REPEAT_EXEMPT)
        assertTrue("fm1_midi_listen" in AssistantToolSet.REPEAT_EXEMPT)

        // 3rd identical mutation call is refused by the repeat guard (2 calls reach the device).
        val d2 = FakeMidiDevice()
        val set2 = AssistantToolSet(d2)
        set2.midiRecordSteps.execute(Fm1MidiRecordStepsArgs(track = 0, chords = "60", confirm = false))
        set2.midiRecordSteps.execute(Fm1MidiRecordStepsArgs(track = 0, chords = "60", confirm = false))
        val third = set2.midiRecordSteps.execute(Fm1MidiRecordStepsArgs(track = 0, chords = "60", confirm = false))
        assertTrue(third.contains("повторный вызов fm1_midi_record_steps"), third)
        assertEquals(3, set2.traces.size, "the refused call is traced as refused, like other tools")
        assertTrue(set2.traces.last().result.contains("повторный вызов fm1_midi_record_steps"), set2.traces.last().result)

        // Budget limit: 2 ops per turn, 3rd call refused and nothing reaches the device.
        val d3 = FakeMidiDevice()
        val set3 = AssistantToolSet(d3, maxOps = 2)
        assertTrue(json(set3.midiNote.execute(Fm1MidiNoteArgs(notes = "60", durationMs = 1)))["ok"]!!.jsonPrimitive.boolean)
        assertTrue(json(set3.midiCc.execute(Fm1MidiCcArgs(cc = 74, value = 1)))["ok"]!!.jsonPrimitive.boolean)
        val limit = set3.midiCc.execute(Fm1MidiCcArgs(cc = 75, value = 2))
        assertTrue(limit.contains("Device operation limit reached (2)"), limit)
        assertEquals(1, d3.ccCalls.size, "the over-budget call must not be sent")
    }
}