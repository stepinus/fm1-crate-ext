package fm1.core

import ai.koog.agents.core.tools.ToolArgs
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The FM-1 tool surface against a fake device: name mapping, argument validation, the x0x honesty
 * rules, release semantics, status/events and the 250-operation per-turn budget.
 */
class AssistantToolsTest {
    private class FakeDevice(var fw: Fm1Firmware = Fm1Firmware.LOOM8, var connected: Boolean = true) : AssistantDevice {
        val presses = ArrayList<Pair<Int, Boolean>>()
        val turns = ArrayList<Pair<Int, Int>>()
        val masters = ArrayList<Int>()
        val events = ArrayDeque<AssistantEvent>()
        var released = 0
        var disconnects = 0
        var connects = 0
        var plays = 0
        var stops = 0
        var snapshotReads = 0
        var firmwareSet: Fm1Firmware? = null
        var lastSnapshot = snapshotValue()

        private fun caps() = if (fw == Fm1Firmware.LOOM8) {
            Fm1Capabilities(buttons = true, encoders = true, keys = true, notes = true, transport = true, menuGuard = true, firmware = Fm1Firmware.LOOM8, stateText = true, master = true)
        } else {
            Fm1Capabilities(buttons = false, encoders = false, keys = true, notes = true, transport = true, menuGuard = false, firmware = Fm1Firmware.X0X)
        }

        private fun snapshotValue() = DeviceSnapshot(
            connected = connected, name = "FM-1", firmware = fw.id, version = "v0.46", source = "sr", capabilities = caps(),
            page = "Steps", menu = "SEQ", track = "T1", knobs = listOf("64", "30"), listRow = null, playing = false, tempo = 128,
            rawText = "Steps page 2 of 5, T1, stopped, tempo 128. 64, 30", lastEventAt = 10,
        )

        override suspend fun connect(): DeviceSnapshot { connects++; connected = true; lastSnapshot = snapshotValue(); return lastSnapshot }
        override suspend fun disconnect() { disconnects++; connected = false; lastSnapshot = snapshotValue() }
        override suspend fun snapshot(): DeviceSnapshot { snapshotReads++; lastSnapshot = lastSnapshot.copy(connected = connected); return lastSnapshot }
        override suspend fun drainEvents(): List<AssistantEvent> { val out = events.toList(); events.clear(); return out }
        override suspend fun press(id: Int, down: Boolean): Boolean {
            presses += id to down
            return fw == Fm1Firmware.LOOM8 || id in 14..40
        }
        override suspend fun turn(encoder: Int, clicks: Int): Boolean { turns += encoder to clicks; return fw == Fm1Firmware.LOOM8 }
        override suspend fun master(value: Int): Boolean { masters += value; return fw == Fm1Firmware.LOOM8 }
        override suspend fun releaseAll() { released++ }
        override suspend fun play(): Boolean { plays++; return true }
        override suspend fun stop(): Boolean { stops++; return true }
        override suspend fun setFirmware(fw: Fm1Firmware) { firmwareSet = fw; this.fw = fw; lastSnapshot = snapshotValue() }
    }

    private val empty = ToolArgs.Empty()

    @Test fun toolSetOffersExactlyTheFm1Tools() {
        val set = AssistantToolSet(FakeDevice())
        assertEquals(
            listOf(
                "fm1_manual_outline", "fm1_manual_read", "fm1_manual_search",
                "fm1_connect", "fm1_disconnect", "fm1_status", "fm1_events", "fm1_button", "fm1_turn", "fm1_note",
                "fm1_play", "fm1_stop", "fm1_master", "fm1_release_all", "fm1_wait",
                "fm1_lcp_status", "fm1_lcp_get_state", "fm1_lcp_menu", "fm1_lcp_menu_action", "fm1_lcp_confirm", "fm1_lcp_ui_nav",
                "fm1_lcp_param_set", "fm1_lcp_param_delta", "fm1_lcp_param_options", "fm1_lcp_select_track",
                "fm1_lcp_transport", "fm1_lcp_tempo",
                "fm1_lcp_scene_select", "fm1_lcp_scene_create", "fm1_lcp_scene_clear", "fm1_lcp_scene_page",
                "fm1_lcp_preset_step", "fm1_lcp_record_set", "fm1_lcp_mute_set", "fm1_lcp_brain_key",
                "fm1_lcp_pattern_select", "fm1_lcp_pattern_clear", "fm1_lcp_pattern_clone", "fm1_lcp_pattern_length", "fm1_lcp_clip_paste",
                "fm1_lcp_step_toggle", "fm1_lcp_track_steps", "fm1_lcp_drum_steps", "fm1_lcp_drum_step_toggle",
                "fm1_lcp_project_list", "fm1_lcp_project_save", "fm1_lcp_project_load",
                "fm1_lcp_song_play", "fm1_lcp_song_edit_slot", "fm1_lcp_song_action", "fm1_lcp_song_stop",
                "fm1_bank_info", "fm1_bank_read", "fm1_bank_list_staged", "fm1_bank_plan_add_sample", "fm1_bank_plan_remove_sample", "fm1_bank_plan_replace_sample", "fm1_bank_commit", "fm1_bank_abort",
                "fm1_audio_analyze", "review_audio",
                "fm1_template_list", "fm1_template_plan", "fm1_template_apply",
                "fm1_midi_note", "fm1_midi_cc", "fm1_midi_record_steps", "fm1_midi_listen",
                "fm1_sample_generate",
                "fm1_pattern_generate",
                "fm1_texture_generate",
                "fm1_midi_loop_generate", "fm1_midi_loop_play", "fm1_midi_loop_stop",
                "fm1_sample_pack_generate", "fm1_kit_build", "fm1_generated_library",
                "shrub_cc", "shrub_nrpn", "shrub_program", "shrub_transport", "shrub_seq_select",
                "shrub_drum_pattern", "shrub_macro", "shrub_clock", "shrub_listen", "shrub_arrangement",
                "fm1_ai_append", "fm1_ai_undo", "fm1_ai_track_info",
                "fm1_ai_get_phrase", "fm1_ai_develop", "fm1_ai_ab_diff", "fm1_ai_assist",
            ),
            set.tools.map { it.name },
        )
        assertEquals(set.tools.map { it.name }.toSet(), set.registry().tools.map { it.name }.toSet())
        assertTrue(set.tools.all { it.description.isNotBlank() }, "every tool is described for the model")
        // There are no flashing/flashing-adjacent/shell/file/network tools. review_audio is the one
        // non-fm1_ name (the required self-review audio tool); everything else is fm1_* or shrub_*
        // (stage 4: the SHRUB MIDI-profile tools, gated on the SHRUB profile at call time).
        for (name in set.tools.map { it.name }) assertTrue(name.startsWith("fm1_") || name.startsWith("shrub_") || name == "review_audio", name)
    }

    @Test fun buttonMapsNameToIdHoldsAndReleases() = runBlocking {
        val d = FakeDevice()
        val set = AssistantToolSet(d)
        val out = set.button.execute(Fm1ButtonArgs("HOME", 80))
        assertTrue(out.contains("HOME"), out)
        assertEquals(listOf(8 to true, 8 to false), d.presses, "HOME is button id 8, press then release")
        assertEquals(listOf(ToolTrace("fm1_button", """{"button":"HOME","holdMs":80}""", out)), set.traces)

        d.presses.clear()
        val clamped = set.button.execute(Fm1ButtonArgs("play", 99999))
        assertTrue(clamped.contains("for 2000 ms"), clamped)
        assertEquals(listOf(12 to true, 12 to false), d.presses, "PLAY is button id 12")

        d.presses.clear()
        val bad = set.button.execute(Fm1ButtonArgs("PLAY", 80).copy(button = "WAT"))
        assertTrue(bad.contains("unknown button 'WAT'", ignoreCase = true), bad)
        assertTrue(d.presses.isEmpty(), "unknown button must not press anything")
    }

    @Test fun turnClampsClicksAndKnobZeroIsNoOp() = runBlocking {
        val d = FakeDevice()
        val set = AssistantToolSet(d)
        val out = set.turn.execute(Fm1TurnArgs("K1", 3))
        assertTrue(out.contains("K1"), out)
        assertEquals(listOf(2 to 3), d.turns, "K1 is encoder id 2")

        d.turns.clear()
        set.turn.execute(Fm1TurnArgs("K1", 100))
        assertEquals(listOf(2 to 32), d.turns, "clicks are clamped to -32..32")
        d.turns.clear()
        val zero = set.turn.execute(Fm1TurnArgs("SELECT", 0))
        assertTrue(zero.contains("no-op"), zero)
        assertTrue(d.turns.isEmpty(), "0 clicks must not turn anything")
        val bad = set.turn.execute(Fm1TurnArgs("K9", 1))
        assertTrue(bad.contains("unknown knob"), bad)
        assertTrue(d.turns.isEmpty())
    }

    @Test fun noteMapsNameToKeyIdAndValidatesArguments() = runBlocking {
        val d = FakeDevice()
        val set = AssistantToolSet(d)
        val out = set.note.execute(Fm1NoteArgs("C4"))
        val c4 = TutorNote.keyId("C4")!!
        assertEquals(21, c4, "C4 is key id 21")
        assertTrue(out.contains("C4"), out)
        assertEquals(listOf(c4 to true, c4 to false), d.presses)

        d.presses.clear()
        val bad = set.note.execute(Fm1NoteArgs("H9"))
        assertTrue(bad.contains("unknown note"), bad)
        assertTrue(d.presses.isEmpty())
        val badVelocity = set.note.execute(Fm1NoteArgs("C4", velocity = 200))
        assertTrue(badVelocity.contains("velocity must be 0..127"), badVelocity)
        assertTrue(d.presses.isEmpty())
        val short = set.note.execute(Fm1NoteArgs("C4", durationMs = 1))
        assertTrue(short.contains("for 20 ms"), "duration is clamped to 20..2000: $short")

        // Velocity is validated but the physical transport sends a fixed 100; the tool says so honestly.
        val soft = set.note.execute(Fm1NoteArgs("C4", velocity = 40))
        assertTrue(soft.contains("velocity 100") && soft.contains("requested velocity 40 is not applied"), soft)
        val fixed = set.note.execute(Fm1NoteArgs("C4", velocity = 100))
        assertTrue(fixed.contains("velocity 100") && !fixed.contains("not applied"), fixed)
    }

    @Test fun x0xReportsUnsupportedButtonsEncodersAndMasterButPlaysNotesAndTransport() = runBlocking {
        val d = FakeDevice(fw = Fm1Firmware.X0X)
        val set = AssistantToolSet(d)
        val button = set.button.execute(Fm1ButtonArgs("HOME"))
        assertEquals("unsupported by x0x firmware (notes and start/stop only): button HOME", button)
        assertTrue(set.turn.execute(Fm1TurnArgs("K1", 2)).contains("unsupported by x0x firmware (notes and start/stop only)"))
        assertTrue(set.master.execute(Fm1MasterArgs(100)).contains("unsupported by x0x firmware (notes and start/stop only)"))
        assertTrue(d.masters == listOf(100))

        d.presses.clear()
        assertTrue(set.note.execute(Fm1NoteArgs("C4")).contains("played C4"))
        assertEquals(listOf(TutorNote.keyId("C4")!! to true, TutorNote.keyId("C4")!! to false), d.presses)
        assertTrue(set.play.execute(empty).contains("started playback"))
        assertTrue(set.stop.execute(empty).contains("stopped playback"))
        assertEquals(1, d.plays); assertEquals(1, d.stops)

        val released = set.releaseAll.execute(empty)
        assertTrue(released.contains("released"), released)
        assertEquals(1, d.released)
        assertEquals(0, d.disconnects, "release_all never closes the link")
    }

    @Test fun masterRangeIncludesThePotHandbackValue() = runBlocking {
        val d = FakeDevice()
        val set = AssistantToolSet(d)
        assertTrue(set.master.execute(Fm1MasterArgs(4096)).contains("4096"))
        assertTrue(set.master.execute(Fm1MasterArgs(4097)).contains("physical pot"))
        assertEquals(listOf(4096, 4097), d.masters)
        val bad = set.master.execute(Fm1MasterArgs(5000))
        assertTrue(bad.contains("0..4096") && bad.contains("4097"), bad)
        assertEquals(2, d.masters.size, "out-of-range value is not sent")
    }

    @Test fun statusRequiresConnectionAndEventsAreDrained() = runBlocking {
        val d = FakeDevice(connected = false)
        val set = AssistantToolSet(d)
        assertEquals("not connected; call fm1_connect first", set.status.execute(empty))
        assertTrue(set.events.execute(empty).contains("not connected"))

        d.connected = true
        d.events += AssistantEvent(1, "screen", "Steps page 2 of 5, T1, stopped, tempo 128. 64, 30")
        d.events += AssistantEvent(2, "ack", "remote ack op 1")
        val status = set.status.execute(empty)
        assertTrue(status.contains("\"connected\":true"), status)
        assertTrue(status.contains("\"page\":\"Steps\""), status)
        assertTrue(status.contains("\"menu\":\"SEQ\""), status)
        assertTrue(status.contains("\"playing\":false"), status)
        assertTrue(status.contains("\"tempo\":128"), status)
        assertTrue(status.contains("[screen] Steps page 2 of 5"), status)
        assertTrue(status.contains("[ack] remote ack op 1"), status)
        assertTrue(status.contains("\"capabilities\""), "status carries capabilities: $status")

        // Status drained the events; fm1_events now reports none and still appends the snapshot.
        val events = set.events.execute(empty)
        assertEquals("no new events", events.lines().first())
        assertTrue(events.contains("\"connected\":true"), events)

        d.events += AssistantEvent(3, "input", "keys 0, buttons 0")
        val fresh = set.events.execute(empty)
        assertTrue(fresh.contains("[input] keys 0, buttons 0"), fresh)
        assertTrue(set.events.execute(empty).startsWith("no new events"))
    }

    @Test fun connectDisconnectAndSetFirmwareGoThroughTheDevice() = runBlocking {
        val d = FakeDevice(connected = false)
        val set = AssistantToolSet(d)
        assertTrue(set.connect.execute(empty).contains("\"connected\":true"))
        assertEquals(1, d.connects)
        assertTrue(set.disconnect.execute(empty).contains("disconnected"))
        assertEquals(1, d.released)
        assertEquals(1, d.disconnects)

        // A missing unit still yields a friendly message, not an exception.
        val gone = object : AssistantDevice by FakeDevice() {
            override suspend fun connect(): DeviceSnapshot = DeviceSnapshot(connected = false)
        }
        val missing = AssistantToolSet(gone).connect.execute(empty)
        assertTrue(missing.contains("not found"), missing)
    }

    @Test fun twoHundredFiftiethOperationIsAllowedAndTheTwoHundredFiftyFirstIsRefused() = runBlocking {
        val d = FakeDevice()
        assertEquals(250, AssistantToolSet.DEFAULT_MAX_OPS)
        val set = AssistantToolSet(d)
        var last = ""
        for (i in 1..250) {
            last = set.status.execute(empty)
            assertFalse(last.contains("limit reached"), "op $i: $last")
            assertEquals(i, d.snapshotReads)
        }
        val refused = set.status.execute(empty)
        assertEquals("Device operation limit reached (250). Ask the user before continuing.", refused)
        assertEquals(250, d.snapshotReads, "the refused call must not touch the device")
        assertEquals(251, set.traces.size, "refusals are still recorded as traces")
        assertEquals(refused, set.traces.last().result)

        // Even connect/status/wait count toward the limit.
        val d2 = FakeDevice()
        val set2 = AssistantToolSet(d2, maxOps = 3)
        set2.wait.execute(Fm1WaitArgs(-10))
        set2.status.execute(empty)
        set2.connect.execute(empty)
        assertEquals("Device operation limit reached (3). Ask the user before continuing.", set2.status.execute(empty))
        assertEquals(1, d2.connects)
    }

    @Test fun identicalRepeatCallsAreStoppedOnTheThirdTry() = runBlocking {
        val d = FakeDevice()
        val set = AssistantToolSet(d)
        val a = Fm1ButtonArgs("HOME", 80)
        assertFalse(set.button.execute(a).contains("повторный вызов"))
        assertFalse(set.button.execute(a).contains("повторный вызов"))
        val before = d.presses.size
        val third = set.button.execute(a)
        assertTrue(third.contains("повторный вызов"), third)
        assertTrue(third.contains("без прогресса"), third)
        assertEquals(before, d.presses.size, "the blocked third call must not touch the device")
    }

    @Test fun waitClampsAndReturnsQuickly() = runBlocking {
        val set = AssistantToolSet(FakeDevice())
        assertTrue(set.wait.execute(Fm1WaitArgs(-5)).contains("waited 0 ms"))
        assertTrue(set.wait.execute(Fm1WaitArgs(5000)).contains("waited 2000 ms"))
    }
}