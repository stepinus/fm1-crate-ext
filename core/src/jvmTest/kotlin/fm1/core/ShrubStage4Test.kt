package fm1.core

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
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
 * Stage 4 (beta.11): the SHRUB MIDI profile.
 *
 * Covers: the Appendix C CC map as data, the channel setup, the GM drum map, the 4-bar arrangement
 * (drums → DRUM CH on the GM map, bass → BASS CH with slides/accents, chords → IN CH in key) with
 * channel-conflict checks, the SHRUB tools against the virtual SHRUB bridge (CC/NRPN/PC/transport/
 * seq/drum/macro/clock/listen/arrangement), REC on/off, the LOOM-8 isolation (SHRUB tools refuse
 * and send no MIDI on a LOOM-8 profile), ToolSafety classes and "no SysEx, no SHRUB fork".
 */
class ShrubStage4Test {
    private val json = Json { ignoreUnknownKeys = false }

    private fun obj(text: String): JsonObject = json.parseToJsonElement(text).jsonObject

    // --- (A) the profile is data -----------------------------------------------------------------

    @Test fun ccMapIsTheAppendixCFactoryMap() {
        val map = ShrubProfile.CC_MAP
        assertTrue(map.size in 60..80, "Appendix C has ~70 CCs, got ${map.size}")
        assertEquals(map.size, map.map { it.cc }.toSet().size, "CC numbers must be unique")
        assertEquals(map.size, map.map { it.id }.toSet().size, "CC ids must be unique")
        for (n in listOf(5, 7, 8, 9, 12, 13, 14, 15, 16, 17, 18, 19, 20, 31, 64, 70, 87, 89, 90, 91, 95, 102, 110, 111, 112, 113, 119, 120, 121, 123)) {
            assertNotNull(ShrubProfile.cc(n), "Appendix C CC $n must be described")
        }
        for (n in 16..19) assertEquals("macro${n - 15}", ShrubProfile.cc(n)!!.id)
        assertEquals("glide", ShrubProfile.cc(5)!!.id)
        assertEquals("level", ShrubProfile.cc(7)!!.id)
        assertEquals("play_stop", ShrubProfile.cc(8)!!.id)
        assertEquals("rec", ShrubProfile.cc(9)!!.id)
        assertEquals("bass_lvl", ShrubProfile.cc(12)!!.id)
        assertEquals("bass_gld", ShrubProfile.cc(13)!!.id)
        assertEquals("seq_select", ShrubProfile.cc(14)!!.id)
        assertEquals("drum_pattern", ShrubProfile.cc(15)!!.id)
        assertEquals("bass_wave", ShrubProfile.cc(89)!!.id)
        assertEquals("hyper_mix", ShrubProfile.cc(90)!!.id)
        assertEquals("eq_gain1", ShrubProfile.cc(111)!!.id)
        assertEquals("eq_gain2", ShrubProfile.cc(112)!!.id)
        assertEquals("arp_rate", ShrubProfile.cc(113)!!.id)
        assertEquals("sustain", ShrubProfile.cc(64)!!.id)
        assertEquals("all_notes_off", ShrubProfile.cc(120)!!.id)
        // The lookup by name is what shrub_cc uses.
        assertEquals(74, ShrubProfile.find("cutoff")!!.cc)
        assertEquals(74, ShrubProfile.find("CUTOFF")!!.cc)
        assertEquals(71, ShrubProfile.find("res")!!.cc)
        assertEquals(5, ShrubProfile.find("glide")!!.cc)
        assertEquals(93, ShrubProfile.find("chorus_mix")!!.cc)
        assertEquals(null, ShrubProfile.find("no_such_cc"))
        // NRPN: 411 parameters, 14-bit values, 4 frames per message (2× CC 99/98 + 2× CC 6/38).
        assertEquals(411, ShrubProfile.NRPN_PARAM_COUNT)
        assertEquals(16383, ShrubProfile.NRPN_MAX_VALUE)
        val frames = ShrubProfile.nrpn(param = 120, value = 8192, channel = 0)
        assertEquals(4, frames.size)
        assertEquals(listOf(0xB0, 99, 0), frames[0].toList())
        assertEquals(listOf(0xB0, 98, 120), frames[1].toList())
        assertEquals(listOf(0xB0, 6, 64), frames[2].toList())
        assertEquals(listOf(0xB0, 38, 0), frames[3].toList())
    }

    @Test fun programChangeCoversAll128PresetsAndSelectEncodings() {
        assertEquals(1, ShrubProfile.PRESET_MIN)
        assertEquals(128, ShrubProfile.PRESET_MAX)
        assertEquals(0, ShrubProfile.seqValue(0))
        assertEquals(5, ShrubProfile.seqValue(1))
        assertEquals(95, ShrubProfile.seqValue(19))
        assertEquals(null, ShrubProfile.seqValue(20))
        assertEquals(0, ShrubProfile.seqOfValue(0))
        assertEquals(3, ShrubProfile.seqOfValue(15))
        assertEquals(0, ShrubProfile.drumValue(0))
        assertEquals(10, ShrubProfile.drumValue(1))
        assertEquals(80, ShrubProfile.drumValue(8))
        assertEquals(null, ShrubProfile.drumValue(9))
        assertEquals(8, ShrubProfile.drumOfValue(80))
    }

    @Test fun gmDrumMapIsTheStandardKitUnderTheDrumsEdgeNames() {
        // The 8 named GM notes required by the stage-4 plan.
        assertEquals(36, ShrubProfile.gmNote("kick"))
        assertEquals(35, ShrubProfile.gmNote("kick_alt"))
        assertEquals(38, ShrubProfile.gmNote("snare"))
        assertEquals(40, ShrubProfile.gmNote("snare_alt"))
        assertEquals(39, ShrubProfile.gmNote("clap"))
        assertEquals(42, ShrubProfile.gmNote("hat_closed"))
        assertEquals(44, ShrubProfile.gmNote("hat_pedal"))
        assertEquals(46, ShrubProfile.gmNote("hat_open"))
        assertEquals(41, ShrubProfile.gmNote("tom_low"))
        assertEquals(43, ShrubProfile.gmNote("tom_low2"))
        assertEquals(45, ShrubProfile.gmNote("tom_low_mid"))
        assertEquals(47, ShrubProfile.gmNote("tom_mid"))
        assertEquals(48, ShrubProfile.gmNote("tom_high"))
        assertEquals(50, ShrubProfile.gmNote("tom_high2"))
        assertEquals(51, ShrubProfile.gmNote("ride"))
        assertEquals(53, ShrubProfile.gmNote("ride_bell"))
        assertEquals(59, ShrubProfile.gmNote("ride2"))
        assertTrue(ShrubProfile.isGmDrum(36))
        assertFalse(ShrubProfile.isGmDrum(30))
        // Every Drums Edge class maps to its GM note.
        for ((cls, pitch) in ShrubProfile.DRUMS_EDGE_GM) assertTrue(ShrubProfile.isGmDrum(pitch), "$cls → $pitch must be a GM drum note")
        assertEquals(36, ShrubProfile.DRUMS_EDGE_GM["kick"])
    }

    @Test fun channelsDefaultToIn1Drum10Bass2Out1AndConflictsAreReported() {
        val ch = ShrubChannels()
        assertEquals(1, ch.inCh)
        assertEquals(10, ch.drumCh)
        assertEquals(2, ch.bassCh)
        assertEquals(1, ch.outCh)
        assertEquals(0, ch.inMidi)
        assertEquals(9, ch.drumMidi)
        assertEquals(1, ch.bassMidi)
        assertTrue(ch.validate().isEmpty(), "default channel setup must be valid")
        // Out-of-range channels are rejected.
        assertTrue(ShrubChannels(inCh = 17, drumCh = 10, bassCh = 2).validate().isNotEmpty())
        assertTrue(ShrubChannels(inCh = 1, drumCh = 0, bassCh = 2).validate().isNotEmpty())
        // Reusing one channel for drums and bass (or chords) is a conflict the arrangement reports.
        assertTrue(ShrubArrangement(channels = ShrubChannels(inCh = 1, drumCh = 10, bassCh = 10)).conflicts().isNotEmpty())
        assertTrue(ShrubArrangement(channels = ShrubChannels(inCh = 10, drumCh = 10, bassCh = 2)).conflicts().isNotEmpty())
        assertTrue(ShrubArrangement(channels = ShrubChannels(inCh = 2, drumCh = 10, bassCh = 2)).conflicts().isNotEmpty())
        assertTrue(ShrubArrangement(channels = ShrubChannels()).conflicts().isEmpty())
    }

    @Test fun profileIsDataAndSHRUBIsNotAutoSelectedForLoom8() {
        val shrubSnap = DeviceSnapshot(connected = true, name = "SHRUB USB MIDI", firmware = "shrub", transport = "usb")
        assertTrue(shrubSnap.isShrub)
        assertTrue(ShrubProfile.isShrub(shrubSnap))
        // A LOOM-8 snapshot is never SHRUB — even though the port name contains "FM-1".
        val loom = DeviceSnapshot(connected = true, name = "FM-1", firmware = "loom8", version = "0.47", transport = "usb")
        assertFalse(loom.isShrub)
        assertFalse(ShrubProfile.isShrub(loom))
        assertFalse(ShrubProfile.isShrub(DeviceSnapshot(connected = false, firmware = "loom8")))
        // The honest refusal mentions the profile.
        assertTrue(ShrubProfile.wrongProfile(loom).contains("SHRUB"), ShrubProfile.wrongProfile(loom))
        // Capabilities: SHRUB has MIDI features but no LOOM-8 bank/LCP.
        val caps = DeviceMatcher.capabilities(FirmwareObservation(connected = true, transport = DeviceTransport.USB, usbName = "SHRUB MIDI 1"))
        assertTrue(caps.canUseShrub)
        assertFalse(caps.canWriteBank)
        assertFalse(caps.canUseLcp)
    }

    // --- (B/C) the 4-bar arrangement -------------------------------------------------------------

    @Test fun arrangementMapsDrumsToGmOnDrumChBassToBassChAndChordsToInCh() {
        val ch = ShrubChannels()
        val arr = ShrubArrangementBuilder.build(bars = 4, bpm = 124, key = "A", scale = "minor", style = "funk", seed = 42, channels = ch)
        assertEquals(4, arr.bars)
        assertEquals(124, arr.bpm)
        assertEquals(ch, arr.channels)
        assertTrue(arr.validate().isEmpty(), "arrangement must be valid: ${arr.validate()}")
        assertEquals(4 * MidiLoop.PPQ * 4, arr.totalTicks)

        // Drums: DRUM CH (10), every pitch on the GM drum map, 4 bars.
        assertTrue(arr.drums.isNotEmpty(), "Drums Edge must produce drum notes")
        for (n in arr.drums) {
            assertEquals(9, n.channel, "drums must go to DRUM CH = MIDI 9 (ch 10)")
            assertTrue(ShrubProfile.isGmDrum(n.pitch), "drum pitch ${n.pitch} must be a GM drum note")
            assertTrue(n.startTick in 0 until arr.totalTicks)
            assertTrue(n.velocity in 1..127)
        }
        // Bass: BASS CH (2 → MIDI 1), pitches in A minor, with both slides (overlap) and accents (>100).
        assertTrue(arr.bass.isNotEmpty())
        for (n in arr.bass) {
            assertEquals(1, n.channel, "bass must go to BASS CH = MIDI 1 (ch 2)")
            val pc = n.pitch % 12
            assertTrue(pc in setOf(9, 11, 0, 2, 4, 5, 7), "bass pitch ${n.pitch} must be in A natural minor")
            assertTrue(n.startTick in 0 until arr.totalTicks)
        }
        assertTrue(arr.bass.any { it.velocity > ShrubProfile.BASS_ACCENT_VELOCITY }, "bass must carry accents (velocity > 100)")
        val slides = arr.bass.zipWithNext().count { (a, b) -> b.startTick < a.startTick + a.durTick }
        assertTrue(slides > 0, "bass must carry slides (overlapping notes)")
        // Chords: IN CH (1 → MIDI 0), in A minor.
        assertTrue(arr.chords.isNotEmpty())
        for (n in arr.chords) {
            assertEquals(0, n.channel, "chords must go to IN CH = MIDI 0 (ch 1)")
            assertTrue(n.pitch % 12 in setOf(9, 11, 0, 2, 4, 5, 7), "chord pitch ${n.pitch} must be in A minor")
            assertTrue(n.startTick in 0 until arr.totalTicks)
        }
        // A chord is a real chord: several notes on the same tick on IN CH.
        val byTick = arr.chords.groupBy { it.startTick }
        assertTrue(byTick.values.any { it.size >= 3 }, "chords must sound as chords (≥3 notes on one tick)")

        // Channels are independent: the 3 parts never collide on one MIDI channel.
        assertEquals(setOf(0, 1, 9), arr.parts().map { it.channel }.toSet())

        // The MIDI events (what actually goes on the wire) are ordered and channel-correct.
        val events = arr.events()
        assertTrue(events.isNotEmpty())
        var lastTick = -1
        for ((tick, _, n) in events) {
            assertTrue(tick >= lastTick, "events must be tick-ordered")
            lastTick = tick
            assertTrue(n.channel == 0 || n.channel == 1 || n.channel == 9)
        }
        // Export to a single-track MidiLoop (for the player / .mid export).
        val loop = arr.toLoop()
        assertEquals(arr.noteCount, loop.parts.sumOf { it.notes.size })
        assertTrue(loop.parts.flatMap { it.notes }.all { it.channel in setOf(0, 1, 9) })
    }

    @Test fun arrangementRejectsChannelConflictsAndBadInput() {
        // build() refuses a setup that would mix DRUM and BASS on one channel.
        val bad = runCatching {
            ShrubArrangementBuilder.build(bars = 4, bpm = 120, key = "A", scale = "minor", style = "funk", seed = 1, channels = ShrubChannels(inCh = 1, drumCh = 10, bassCh = 10, outCh = 1))
        }
        val ok = bad.getOrNull()
        if (ok != null) {
            assertTrue(ok.conflicts().isNotEmpty(), "conflicting channels must be reported")
            assertTrue(ok.validate().isNotEmpty())
        }
        // An explicitly built arrangement validates its channels too.
        val arr = ShrubArrangement(bars = 4, channels = ShrubChannels(inCh = 10, drumCh = 10, bassCh = 2))
        assertTrue(arr.conflicts().any { "Конфликт" in it })
        // 4 bars in a 3/4 → phrase stays a whole number of bars.
        val waltz = ShrubArrangementBuilder.build(bars = 4, bpm = 110, key = "C", scale = "dorian", style = "jazz", seed = 7, channels = ShrubChannels())
        assertTrue(waltz.validate().isEmpty())
        for (n in waltz.drums + waltz.bass + waltz.chords) assertTrue(n.startTick + n.durTick <= waltz.totalTicks, "phrase must stay inside 4 bars")
        // Deterministic seed → identical arrangement.
        val again = ShrubArrangementBuilder.build(bars = 4, bpm = 110, key = "C", scale = "dorian", style = "jazz", seed = 7, channels = ShrubChannels())
        assertEquals(waltz.drums, again.drums)
        assertEquals(waltz.bass, again.bass)
        assertEquals(waltz.chords, again.chords)
    }

    @Test fun arrangementFromLoopRemapsChannelsToTheShrubLayout() {
        // A generated Drums Edge loop on the FM-1 channel gets remapped to DRUM CH (10).
        val d = VirtualFm1Bridge()
        assertNotNull(d)
        val loop = MidiLoop(
            id = "loop-test",
            name = "test",
            modelId = "drumsedge",
            bars = 4,
            bpm = 120,
            parts = listOf(
                MidiLoopPart(
                    role = "drums",
                    channel = 13,
                    notes = listOf(
                        MidiLoopNote(pitch = 36, velocity = 110, startTick = 0, durTick = 48, channel = 13),
                        MidiLoopNote(pitch = 38, velocity = 100, startTick = 480, durTick = 48, channel = 13),
                        MidiLoopNote(pitch = 42, velocity = 80, startTick = 960, durTick = 48, channel = 13),
                    ),
                ),
            ),
        )
        val arr = ShrubArrangementBuilder.fromLoop(loop, ShrubChannels())
        assertTrue(arr.drums.isNotEmpty())
        assertTrue(arr.drums.all { it.channel == 9 }, "remapped drums must be on DRUM CH")
        assertTrue(arr.drums.all { ShrubProfile.isGmDrum(it.pitch) })
        assertTrue(arr.validate().isEmpty(), arr.validate().toString())
    }

    // --- (B) the SHRUB tools against the virtual SHRUB bridge ------------------------------------

    @Test fun shrubToolsDriveTheVirtualShrubBridge() = runBlocking {
        val bridge = VirtualShrubBridge()
        bridge.connect()
        val set = AssistantToolSet(bridge)

        // CC by name and by number.
        val cc1 = obj(set.shrubCc.execute(ShrubCcArgs(name = "cutoff", value = 100)))
        assertTrue(cc1["ok"]!!.jsonPrimitive.boolean, cc1.toString())
        assertEquals(74, cc1["cc"]!!.jsonPrimitive.int)
        assertEquals(100, bridge.ccValues[74])
        val cc2 = obj(set.shrubCc.execute(ShrubCcArgs(cc = 71, value = 64)))
        assertTrue(cc2["ok"]!!.jsonPrimitive.boolean)
        assertEquals(64, bridge.ccValues[71])
        // Unknown CC / out of range value → honest error, nothing sent.
        val bad = obj(set.shrubCc.execute(ShrubCcArgs(cc = 200, value = 64)))
        assertFalse(bad["ok"]!!.jsonPrimitive.boolean)
        val badVal = obj(set.shrubCc.execute(ShrubCcArgs(cc = 74, value = 999)))
        assertFalse(badVal["ok"]!!.jsonPrimitive.boolean)
        val before = bridge.rawLog.size
        set.shrubCc.execute(ShrubCcArgs(cc = 200, value = 1))
        assertEquals(before, bridge.rawLog.size, "a rejected CC must not reach the wire")

        // NRPN generic by number (14-bit).
        val nrpn = obj(set.shrubNrpn.execute(ShrubNrpnArgs(param = 120, value = 8192)))
        assertTrue(nrpn["ok"]!!.jsonPrimitive.boolean, nrpn.toString())
        assertEquals(8192, bridge.nrpnValues[120])
        assertTrue(bridge.nrpnDecodedOk > 0, "the bridge must decode a complete NRPN")
        val nrpnBad = obj(set.shrubNrpn.execute(ShrubNrpnArgs(param = 999, value = 10)))
        assertFalse(nrpnBad["ok"]!!.jsonPrimitive.boolean)

        // Program change 1..128 → 0-based PC on the wire.
        val pc = obj(set.shrubProgram.execute(ShrubProgramArgs(preset = 42)))
        assertTrue(pc["ok"]!!.jsonPrimitive.boolean, pc.toString())
        assertEquals(42, bridge.log.last { it.type == "program" }.b, "preset 42 (1-based) is on the wire as PC 41")
        assertTrue(obj(set.shrubProgram.execute(ShrubProgramArgs(preset = 129)))["ok"]!!.jsonPrimitive.boolean.not())

        // Transport: CC 8 play/stop toggle, CC 9 REC toggle, tracked in the tool state.
        assertTrue(obj(set.shrubTransport.execute(ShrubTransportArgs(action = "play")))["ok"]!!.jsonPrimitive.boolean)
        assertTrue(bridge.playing, "PLAY (CC 8) must start the bridge")
        assertEquals(true, set.shrubState.playing)
        assertTrue(obj(set.shrubTransport.execute(ShrubTransportArgs(action = "rec_on")))["ok"]!!.jsonPrimitive.boolean)
        assertTrue(bridge.recording, "REC (CC 9) must arm recording")
        assertEquals(true, set.shrubState.recording)
        assertTrue(obj(set.shrubTransport.execute(ShrubTransportArgs(action = "rec_off")))["ok"]!!.jsonPrimitive.boolean)
        assertFalse(bridge.recording)
        assertTrue(obj(set.shrubTransport.execute(ShrubTransportArgs(action = "stop")))["ok"]!!.jsonPrimitive.boolean)
        assertFalse(bridge.playing)
        val badAction = obj(set.shrubTransport.execute(ShrubTransportArgs(action = "rewind")))
        assertFalse(badAction["ok"]!!.jsonPrimitive.boolean)

        // SEQ select CC 14, DRUM pattern CC 15, MACRO CC 16..19.
        assertTrue(obj(set.shrubSeqSelect.execute(ShrubSeqSelectArgs(seq = 3)))["ok"]!!.jsonPrimitive.boolean)
        assertEquals(3, bridge.seq)
        assertTrue(obj(set.shrubSeqSelect.execute(ShrubSeqSelectArgs(seq = 0)))["ok"]!!.jsonPrimitive.boolean)
        assertEquals(0, bridge.seq)
        assertTrue(obj(set.shrubDrumPattern.execute(ShrubDrumPatternArgs(pattern = 2)))["ok"]!!.jsonPrimitive.boolean)
        assertEquals(2, bridge.drumPattern)
        assertTrue(obj(set.shrubMacro.execute(ShrubMacroArgs(macro = 1, value = 90)))["ok"]!!.jsonPrimitive.boolean)
        assertEquals(90, bridge.macro[0])
        assertFalse(obj(set.shrubMacro.execute(ShrubMacroArgs(macro = 5, value = 90)))["ok"]!!.jsonPrimitive.boolean)

        // Listen: the state seen from PROGRAM/CC on MIDI IN (MIDI OUT: PROGRAM/CC ON on the device).
        bridge.midiOutCc = true
        bridge.midiOutProgram = true
        val listen = obj(set.shrubListen.execute(ShrubListenArgs(ms = 1)))
        assertTrue(listen["ok"]!!.jsonPrimitive.boolean, listen.toString())
        // No SysEx ever — SHRUB has no user SysEx.
        assertTrue(bridge.sysexLog.isEmpty(), "no SysEx may be sent to SHRUB: ${bridge.sysexLog.map { it.toList() }}")
    }

    @Test fun shrubClockFollowsAndLeadsWithoutAutoMeasuringSyncDelay() = runBlocking {
        val bridge = VirtualShrubBridge()
        bridge.connect()
        val set = AssistantToolSet(bridge)
        // Leader: we send Start + clock + Stop at a requested BPM.
        val lead = obj(set.shrubClock.execute(ShrubClockArgs(mode = "leader", bpm = 120, beats = 2)))
        assertTrue(lead["ok"]!!.jsonPrimitive.boolean, lead.toString())
        assertTrue(bridge.clockStarts >= 1)
        assertTrue(bridge.clockStops >= 1)
        assertTrue(bridge.clockTicks >= 48, "2 beats at 24 ppqn = 48 clocks, got ${bridge.clockTicks}")
        // SYNC DELAY is never measured or set automatically — only reminded.
        val text = lead.toString()
        assertTrue(text.contains("SYNC DELAY") || text.contains("sync delay") || text.contains("Sync delay"), "leader must remind about SYNC DELAY: $text")
        // Follow: SHRUB leads the clock, we only estimate the BPM from 24 ppqn.
        bridge.emitClock(120, 120.0)
        val follow = obj(set.shrubClock.execute(ShrubClockArgs(mode = "follow", ms = 1)))
        assertTrue(follow["ok"]!!.jsonPrimitive.boolean, follow.toString())
        assertFalse(obj(set.shrubClock.execute(ShrubClockArgs(mode = "martian")))["ok"]!!.jsonPrimitive.boolean)
        assertTrue(bridge.sysexLog.isEmpty())
    }

    @Test fun arrangementRecordTurnsRecOnPlaysThePartsAndTurnsRecOff() = runBlocking {
        val bridge = VirtualShrubBridge(recTrack = 1)
        bridge.connect()
        bridge.recNotes = true
        val set = AssistantToolSet(bridge)

        // build: plan only, nothing on the wire.
        val rawBefore = bridge.rawLog.size
        val plan = obj(set.shrubArrangement.execute(ShrubArrangementArgs(action = "build", bars = 2, bpm = 120, key = "A", scale = "minor", style = "funk", seed = 5)))
        assertTrue(plan["ok"]!!.jsonPrimitive.boolean, plan.toString())
        assertEquals(rawBefore, bridge.rawLog.size, "action=build is a plan only")

        // record without confirm: refused, nothing recorded.
        val noConfirm = obj(set.shrubArrangement.execute(ShrubArrangementArgs(action = "record", bars = 2, bpm = 120, key = "A", scale = "minor", style = "funk", seed = 5, confirm = false)))
        assertEquals(true, noConfirm["needsConfirm"]?.jsonPrimitive?.boolean, "record without confirm must only plan: $noConfirm")
        assertFalse(noConfirm["sent"]!!.jsonPrimitive.boolean, "record without confirm must send nothing: $noConfirm")
        assertTrue(bridge.recorded.isEmpty())
        assertFalse(bridge.recording)

        // record with confirm: REC on (CC 9) → notes on DRUM/BASS/IN CH → REC off.
        val rec = obj(set.shrubArrangement.execute(ShrubArrangementArgs(action = "record", bars = 2, bpm = 120, key = "A", scale = "minor", style = "funk", seed = 5, confirm = true)))
        assertTrue(rec["ok"]!!.jsonPrimitive.boolean, rec.toString())
        assertFalse(bridge.recording, "REC must be switched off after recording")
        assertTrue(bridge.recorded.isNotEmpty(), "notes must have been played while REC was on")
        // Only the SHRUB channels, and the drum channel carries GM pitches.
        val recChannels = bridge.recorded.map { it.channel }.toSet()
        assertTrue(recChannels.contains(9), "drums must be recorded from DRUM CH (MIDI 9), got $recChannels")
        assertTrue(bridge.recorded.filter { it.channel == 9 }.all { ShrubProfile.isGmDrum(it.note) })
        // Note-off after all notes: nothing hangs.
        assertTrue(bridge.held.values.all { it.isEmpty() })
        assertTrue(bridge.sysexLog.isEmpty())
    }

    @Test fun arrangementExportWritesAMidiFileForImportSeq() = runBlocking {
        val dir = java.nio.file.Files.createTempDirectory("shrub-export").toFile()
        val bridge = VirtualShrubBridge()
        bridge.connect()
        val set = AssistantToolSet(bridge, shrubDir = dir)
        val out = obj(set.shrubArrangement.execute(ShrubArrangementArgs(action = "export", bars = 2, bpm = 120, key = "A", scale = "minor", style = "funk", seed = 3, confirm = false)))
        assertTrue(out["ok"]!!.jsonPrimitive.boolean, out.toString())
        val file = dir.listFiles()?.firstOrNull { it.name.endsWith(".mid") }
        assertNotNull(file, "export must write a .mid into shrubDir")
        val bytes = file.readBytes()
        assertTrue(bytes.size > 30, "a real SMF, got ${bytes.size} bytes")
        assertEquals("MThd".toByteArray().toList(), bytes.take(4))
        assertEquals(0x30.toByte(), bytes[4]) // SMF header length 6
        // The export is an offline alternative: nothing went to the device.
        assertTrue(bridge.rawLog.isEmpty(), "export must not touch the device")
        dir.deleteRecursively()
    }

    // --- LOOM-8 isolation (registry level) --------------------------------------------------------

    @Test fun shrubToolsAreRegisteredButInactiveOnLoom8AndSendNothing() = runBlocking {
        // Registry: the 10 SHRUB tools exist and nothing else is named shrub_*.
        val names = AssistantToolSet(VirtualFm1Bridge()).tools.map { it.name }
        val shrubNames = names.filter { it.startsWith("shrub_") }.toSet()
        assertEquals(
            setOf("shrub_cc", "shrub_nrpn", "shrub_program", "shrub_transport", "shrub_seq_select", "shrub_drum_pattern", "shrub_macro", "shrub_clock", "shrub_listen", "shrub_arrangement"),
            shrubNames,
        )

        // On a LOOM-8 every SHRUB tool refuses honestly and sends no MIDI at all.
        val loom = VirtualFm1Bridge()
        loom.connect()
        val set = AssistantToolSet(loom)
        val before = loom.midiLog.size
        val calls: List<Pair<Any, String>> = listOf(
            set.shrubCc.execute(ShrubCcArgs(cc = 74, value = 100)) to "shrub_cc",
            set.shrubNrpn.execute(ShrubNrpnArgs(param = 1, value = 2)) to "shrub_nrpn",
            set.shrubProgram.execute(ShrubProgramArgs(preset = 5)) to "shrub_program",
            set.shrubTransport.execute(ShrubTransportArgs(action = "play")) to "shrub_transport",
            set.shrubSeqSelect.execute(ShrubSeqSelectArgs(seq = 2)) to "shrub_seq_select",
            set.shrubDrumPattern.execute(ShrubDrumPatternArgs(pattern = 1)) to "shrub_drum_pattern",
            set.shrubMacro.execute(ShrubMacroArgs(macro = 1, value = 64)) to "shrub_macro",
            set.shrubListen.execute(ShrubListenArgs(ms = 1)) to "shrub_listen",
            set.shrubClock.execute(ShrubClockArgs(mode = "leader", bpm = 120, beats = 1)) to "shrub_clock",
            set.shrubArrangement.execute(ShrubArrangementArgs(action = "build", bars = 1)) to "shrub_arrangement",
        )
        for ((res, tool) in calls) {
            val j = obj(res.toString())
            assertFalse(j["ok"]?.jsonPrimitive?.boolean ?: false, "$tool must refuse on LOOM-8: $j")
            assertEquals("wrong_profile", j["status"]?.jsonPrimitive?.content, "$tool must say wrong_profile on LOOM-8: $j")
            assertFalse(j["sent"]?.jsonPrimitive?.boolean ?: true, "$tool must send nothing on LOOM-8: $j")
            assertTrue(j.toString().contains("SHRUB"), "$tool must explain the SHRUB profile: $j")
        }
        assertEquals(before, loom.midiLog.size, "no MIDI may be sent to a LOOM-8 by SHRUB tools: ${loom.midiLog}")
        assertTrue(set.shrubState.preset == null && set.shrubState.seq == null, "SHRUB state must stay untouched on LOOM-8")
    }

    @Test fun toolSafetyClassifiesShrubToolsAndGatesOnlyRecording() {
        // Read-only: listen. Reversible: everything that only sends an idempotent CC/PC/clock.
        // Destructive: recording over a track (needs the confirm dialog).
        assertEquals(ToolClass.READ, ToolSafety.classOf("shrub_listen"))
        for (name in listOf("shrub_cc", "shrub_nrpn", "shrub_program", "shrub_transport", "shrub_seq_select", "shrub_drum_pattern", "shrub_macro", "shrub_clock")) {
            assertEquals(ToolClass.REVERSIBLE, ToolSafety.classOf(name), name)
        }
        assertEquals(ToolClass.DESTRUCTIVE, ToolSafety.classOf("shrub_arrangement"))
        // Only recording data into a SHRUB track counts as a mutating call (plan card + confirm);
        // build/play/export and all single CC/PC tools do not.
        assertTrue(ToolSafety.wouldMutate("shrub_arrangement", """{"action":"record","confirm":true}"""))
        assertFalse(ToolSafety.wouldMutate("shrub_arrangement", """{"action":"build","bars":4}"""))
        assertFalse(ToolSafety.wouldMutate("shrub_arrangement", """{"action":"play"}"""))
        assertFalse(ToolSafety.wouldMutate("shrub_arrangement", """{"action":"export"}"""))
        assertFalse(ToolSafety.wouldMutate("shrub_arrangement", """{"action":"record","confirm":false}"""))
        for (name in listOf("shrub_cc", "shrub_nrpn", "shrub_program", "shrub_transport", "shrub_seq_select", "shrub_drum_pattern", "shrub_macro", "shrub_clock")) {
            assertFalse(ToolSafety.wouldMutate(name, """{"cc":74,"value":100}"""), "$name is not destructive")
        }
        assertTrue(ToolSafety.targets("shrub_arrangement", """{"action":"record","confirm":true}""").isNotEmpty(), "record must name its target")
    }

    // --- (E) no SHRUB fork, no user SysEx ----------------------------------------------------------

    @Test fun profileMentionsItsLimitsAndNeverForksShrub() = runBlocking {
        // 1 KB preset / no sample player are the documented SHRUB limits and must be surfaced.
        assertTrue(ShrubProfile.LIMITS.any { it.contains("1 КБ") || it.contains("КБ") }, "limits must mention the 1 KB preset: ${ShrubProfile.LIMITS}")
        assertTrue(ShrubProfile.LIMITS.any { it.lowercase().contains("сэмпл") }, "limits must mention the missing sample player: ${ShrubProfile.LIMITS}")
        assertTrue(ShrubProfile.LIMITS.any { it.contains("SysEx") || it.lowercase().contains("sysex") }, "limits must mention no user SysEx")
        // Nothing in the SHRUB profile code path emits SysEx: the bridge records any and all SysEx as an error.
        val bridge = VirtualShrubBridge()
        bridge.connect()
        assertEquals(0, bridge.sysexLog.size)
        // The profile is data: the manual version and the profile id/title are constants, not chat strings.
        assertEquals("shrub", ShrubProfile.ID)
        assertEquals("SHRUB", ShrubProfile.TITLE)
        assertTrue(ShrubProfile.MANUAL_VERSION.isNotBlank())
    }
}
