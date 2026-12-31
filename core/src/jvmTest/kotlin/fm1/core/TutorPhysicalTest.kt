package fm1.core

import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** A fake transport: records every call and accepts what its capabilities allow. */
private class FakeTransport(
    override val target: Fm1Target = Fm1Target.EMULATOR,
    private val caps: Fm1Capabilities = Fm1Capabilities(buttons = true, encoders = true, keys = true, notes = true, transport = true, menuGuard = true),
) : Fm1Transport {
    override val capabilities: Fm1Capabilities get() = caps
    val calls = ArrayList<String>()
    val sent = ArrayList<String>()

    override suspend fun press(id: Int, down: Boolean): Boolean {
        val ok = when {
            id in 0..13 -> caps.buttons || (caps.transport && id == PhysicalFm1Transport.PLAY_BUTTON)
            id in 14..40 -> caps.keys
            else -> false
        }
        calls += "press $id ${if (down) "down" else "up"}${if (ok) "" else " (skipped)"}"
        if (!ok) return false
        sent += "press:$id:${if (down) "d" else "u"}"
        return true
    }

    override suspend fun turn(encoder: Int, clicks: Int): Boolean {
        val ok = caps.encoders
        calls += "turn $encoder $clicks${if (ok) "" else " (skipped)"}"
        if (!ok) return false
        sent += "turn:$encoder:$clicks"
        return true
    }
}

private fun step(
    id: String = "s",
    menu: String? = "HOME",
    enter: List<String> = emptyList(),
    vararg actions: TutorAction,
) = TutorStep(text = "Do it", id = id, targets = listOf("PLAY"), actions = actions.toList(), menu = menu, enter = enter)

class TutorPhysicalTest {
    private fun assertResetPrefix(ops: List<TutorOp>) {
        val labels = ops.filterIsInstance<TutorOp.Press>().take(TutorPipeline.RESET_ROUTE.size).map { it.label }
        assertEquals(TutorPipeline.RESET_ROUTE, labels, "prologue starts by resetting to the HOME root")
        assertTrue(ops.take(TutorPipeline.RESET_ROUTE.size).all { it is TutorOp.Press })
    }

    @Test fun prologueAlwaysResetsAndEntersTheTargetMenu() {
        // menu EDIT, actions that do not open EDIT themselves: reset + EDIT before the actions.
        val edit = step("edit", menu = "EDIT", actions = arrayOf(TutorAction(key = "K1", clicks = 2)))
        val autoEdit = TutorPipeline.autoOps(edit)
        assertResetPrefix(autoEdit)
        assertEquals(listOf("HOME", "SEQ", "HOME", "EDIT", "K1"), autoEdit.filterIsInstance<TutorOp.Press>().map { it.label } + autoEdit.filterIsInstance<TutorOp.Turn>().map { it.label })
        assertEquals(TutorPipeline.ops(edit), autoEdit.drop(TutorPipeline.prologue(edit).size), "actions stay after the prologue")

        // menu SONG: reset + HOME reaches SONG from the HOME root.
        val song = step("song", menu = "SONG", actions = arrayOf(TutorAction(key = "PLAY", down = true)))
        assertEquals(listOf("HOME", "SEQ", "HOME", "HOME"), TutorPipeline.prologue(song).filterIsInstance<TutorOp.Press>().map { it.label })

        // menu HOME: reset is the whole prologue.
        val home = step("home", menu = "HOME", actions = arrayOf(TutorAction(note = "C4")))
        assertEquals(TutorPipeline.RESET_ROUTE, TutorPipeline.prologue(home).filterIsInstance<TutorOp.Press>().map { it.label })
    }

    @Test fun twoSequentialStepsInTheSameMenuBothGetTheTransitionPrologue() {
        val a = step("a", menu = "EDIT", actions = arrayOf(TutorAction(key = "K1", clicks = 1)))
        val b = step("b", menu = "EDIT", actions = arrayOf(TutorAction(key = "K2", clicks = 1)))
        val opsA = TutorPipeline.autoOps(a)
        val opsB = TutorPipeline.autoOps(b)
        // Even though step B's menu equals step A's, B still starts with the full reset + entry.
        assertResetPrefix(opsA)
        assertResetPrefix(opsB)
        assertTrue(opsA.filterIsInstance<TutorOp.Press>().any { it.label == "EDIT" })
        assertTrue(opsB.filterIsInstance<TutorOp.Press>().any { it.label == "EDIT" })
        val tracker = TutorMenuTracker()
        opsA.forEach(tracker::observe)
        assertEquals("EDIT", tracker.current)
        opsB.forEach(tracker::observe)
        assertEquals("EDIT", tracker.current)
    }

    @Test fun autoRunReturnsToTheTargetMenuWhenTheUserWanderedOff() {
        // The owner left EDIT and went to the mixer (LFO).
        val tracker = TutorMenuTracker()
        tracker.moveTo("LFO")
        assertEquals("LFO", tracker.current)

        val edit = step("edit", menu = "EDIT", actions = arrayOf(TutorAction(key = "K1", clicks = 2)))
        val ops = TutorPipeline.autoOps(edit)
        ops.forEach(tracker::observe)
        assertEquals("EDIT", tracker.current, "auto-run brings the unit back to the step's menu")
        assertTrue(tracker.isAt("EDIT"))
    }

    @Test fun resetLandsOnHomeFromEveryScreenOverlayAndQuestion() {
        val states = listOf(null, "HOME", "SONG", "EDIT", "SEQ", "ARP", "LFO", "FX", "GLO", "UNKNOWN")
        for (state in states) {
            val t = TutorMenuTracker(state)
            TutorPipeline.resetOps().forEach(t::observe)
            assertTrue(t.atRoot, "reset from $state must land on the HOME root, got ${t.current}")
            // And the target menu reached after that reset is deterministic.
            val t2 = TutorMenuTracker(state)
            (TutorPipeline.resetOps() + TutorPipeline.routeFor("EDIT").map { label ->
                val id = TutorPipeline.buttonId(label)!!
                TutorOp.Press(id = id, label = label)
            }).forEach(t2::observe)
            assertEquals("EDIT", t2.current, "reset+route from $state must end in EDIT")
        }
        // SEL opens a list; HOME closes the list without toggling to SONG; reset still lands on HOME.
        val list = TutorMenuTracker("HOME")
        list.onButton("SEL")
        TutorPipeline.resetOps().forEach(list::observe)
        assertTrue(list.atRoot)
    }

    @Test fun aMenuButtonAlreadyInTheActionsIsNotPressedTwice() {
        // Actions begin by pressing EDIT themselves: the prologue resets to HOME but leaves the
        // EDIT press to the actions, so the EDIT page does not flip.
        val edit = step("edit", menu = "EDIT", actions = arrayOf(TutorAction(key = "EDIT", down = true), TutorAction(key = "K1", clicks = 2)))
        val auto = TutorPipeline.autoOps(edit)
        assertEquals(TutorPipeline.RESET_ROUTE, TutorPipeline.prologue(edit).filterIsInstance<TutorOp.Press>().map { it.label })
        assertEquals(1, auto.filterIsInstance<TutorOp.Press>().count { it.label == "EDIT" }, "EDIT pressed once")
        val tracker = TutorMenuTracker()
        auto.forEach(tracker::observe)
        assertEquals("EDIT", tracker.current)
    }

    @Test fun physicalTransportSpeaksOnlyTheFirmwareProtocol() = runTest {
        val bytes = ArrayList<ByteArray>()
        val t = PhysicalFm1Transport(MidiByteLink { bytes += it }, channel = 1)
        assertEquals(Fm1Target.PHYSICAL, t.target)
        assertFalse(t.capabilities.buttons)
        assertFalse(t.capabilities.encoders)
        assertFalse(t.capabilities.menuGuard)
        assertTrue(t.capabilities.keys && t.capabilities.notes && t.capabilities.transport)

        // Keyboard key 14 = F3 = MIDI 53 on 303A (0-based channel 1): 0x91.
        assertTrue(t.press(14, true))
        assertTrue(t.press(14, false))
        assertTrue(t.press(40, true)) // G5 = MIDI 79
        assertEquals(listOf(0x91, 53, 100), bytes[0].map { it.toInt() and 0xFF })
        assertEquals(listOf(0x81, 53, 0), bytes[1].map { it.toInt() and 0xFF })
        assertEquals(listOf(0x91, 79, 100), bytes[2].map { it.toInt() and 0xFF })

        // PLAY (id 12) toggles MIDI Start 0xFA / Stop 0xFC; release does not send anything.
        assertTrue(t.press(12, true))
        assertEquals(listOf(0xFA), bytes[3].map { it.toInt() and 0xFF })
        assertTrue(t.playing)
        assertTrue(t.press(12, false))
        assertEquals(4, bytes.size)
        assertTrue(t.press(12, true))
        assertEquals(listOf(0xFC), bytes[4].map { it.toInt() and 0xFF })
        assertFalse(t.playing)

        // Face buttons other than PLAY and every encoder are unsupported: no bytes, returns false.
        for (id in listOf(0, 1, 2, 3, 6, 7, 8, 10, 11, 13)) assertFalse(t.press(id, true), "button $id")
        assertEquals(5, bytes.size, "unsupported buttons send no MIDI")
        for (enc in 0..6) assertFalse(t.turn(enc, 2), "encoder $enc")
        assertEquals(5, bytes.size, "encoder turns send no MIDI")
    }

    @Test fun runnerReportsSkippedPrologueOnPhysicalAndPlaysNotes() = runTest {
        val bytes = ArrayList<ByteArray>()
        val physical = PhysicalFm1Transport(MidiByteLink { bytes += it })
        val runner = TutorRunner(physical, pause = {})
        val edit = step("edit", menu = "EDIT", actions = arrayOf(TutorAction(key = "K1", clicks = 2)))
        val res = runner.run(TutorPipeline.autoOps(edit))
        assertFalse(res.supported)
        assertTrue(res.needsManualControl)
        assertTrue(res.played.isEmpty(), "nothing is playable for a knob-only EDIT step on a physical unit")
        assertEquals(TutorPipeline.RESET_ROUTE, res.skipped.filterIsInstance<TutorOp.Press>().take(3).map { it.label })
        assertTrue(bytes.isEmpty(), "no invented protocol messages")

        // A note/PLAY step does work over MIDI while its menu prologue is still reported skipped.
        val play = step("play", menu = "HOME", actions = arrayOf(TutorAction(note = "C4"), TutorAction(key = "PLAY", down = true)))
        val res2 = runner.run(TutorPipeline.autoOps(play))
        val played = res2.played
        assertEquals(2, played.size, "C4 and PLAY are sent: $played")
        assertTrue(played.first() is TutorOp.Press && played.first().let { (it as TutorOp.Press).label } == "C4")
        assertTrue(played.last() is TutorOp.Press && (played.last() as TutorOp.Press).label == "PLAY")
        assertTrue(res2.skipped.isNotEmpty(), "the HOME reset prologue is not possible over MIDI")
    }

    @Test fun runnerPlaysEverythingOnTheEmulatorTransport() = runTest {
        val fake = FakeTransport()
        val runner = TutorRunner(fake, pause = {})
        val edit = step("edit", menu = "EDIT", actions = arrayOf(TutorAction(key = "K1", clicks = 2)))
        val res = runner.run(TutorPipeline.autoOps(edit))
        assertTrue(res.supported)
        assertTrue(res.skipped.isEmpty())
        assertTrue(fake.sent.contains("press:8:d")) // HOME reset
        assertTrue(fake.sent.contains("press:6:d")) // EDIT route
        assertTrue(fake.sent.contains("turn:2:2"))
        val tracker = TutorMenuTracker()
        TutorPipeline.autoOps(edit).forEach(tracker::observe)
        assertEquals("EDIT", tracker.current)
    }

    @Test fun matcherAndSanitizeKnowTheStepsTargetMenu() {
        val raw = """{"firmware":"X0X","goal":"other","title":"M","steps":[
            {"id":"a","text":"Kick","targets":["K1"],"menu":"edit","enter":["EDIT"],"actions":[{"op":"turn","knob":4,"clicks":2,"label":"K1"}]},
            {"id":"b","text":"Legacy step without menu","targets":["PLAY"],"actions":[{"op":"press","id":12,"label":"PLAY"}]},
            {"id":"c","text":"Song","targets":["HOME"],"menu":"song","actions":[{"op":"press","id":12,"label":"PLAY"}]}
        ]}""".trimIndent()
        val course = Tutor.sanitize(Tutor.parse(raw), goal = "other")
        val (a, b, c) = course.steps
        assertEquals("EDIT", a.menu)
        assertEquals(listOf("EDIT"), a.enter)
        assertEquals("HOME", TutorPipeline.targetMenu(b), "legacy steps default to the HOME root")
        assertEquals(emptyList(), b.enter)
        assertEquals("SONG", c.menu)
        assertEquals(listOf("HOME"), c.enter)
        assertEquals("EDIT", TutorMatcher(TutorPipeline.ops(a), TutorPipeline.targetMenu(a)).targetMenu)
        assertEquals("LFO", Tutor.normalizeMenu("mixer"))
        assertEquals("ARP", Tutor.normalizeMenu("generator"))
        assertEquals("GLO", Tutor.normalizeMenu("settings"))
        assertEquals("SEQ", Tutor.normalizeMenu("steps"))
        assertEquals("HOME", Tutor.normalizeMenu("pattern"))
        assertEquals(null, Tutor.normalizeMenu("PLAY"))
    }

    @Test fun everyBundledX0xStepCarriesItsMenuAndRoute() {
        val dir = File(System.getProperty("user.dir")).absoluteFile.let { start ->
            var d: File? = start
            var found: File? = null
            while (d != null && found == null) {
                val f = File(d, "app/src/main/assets/tutor")
                if (f.isDirectory) found = f
                d = d.parentFile
            }
            found ?: error("assets/tutor not found from $start")
        }
        val files = listOf("x0x_live.json", "x0x_production.json", "x0x_tour.json")
        var checked = 0
        for (name in files) {
            val course = Tutor.sanitize(Tutor.parse(File(dir, name).readText()))
            assertTrue(course.steps.size >= 12, "$name is a full lesson")
            for (s in course.steps) {
                val menu = s.menu
                assertNotNull(menu, "$name/${s.id}: menu is required")
                assertTrue(menu in TutorPipeline.MENUS, "$name/${s.id}: menu $menu is canonical")
                assertEquals(TutorPipeline.routeFor(menu), s.enter, "$name/${s.id}: enter is the canonical route to $menu")
                val auto = TutorPipeline.autoOps(s)
                if (s.actions.isNotEmpty()) {
                    assertResetPrefix(auto)
                    // Target menus are reached: for non-toggling menus (and SONG) the tracker ends there.
                    if (menu != "HOME") {
                        val t = TutorMenuTracker()
                        auto.forEach(t::observe)
                        assertEquals(menu, t.current, "$name/${s.id}: auto-run ends in $menu")
                        val m = TutorMatcher(TutorPipeline.ops(s), TutorPipeline.targetMenu(s))
                        assertEquals(menu, m.targetMenu)
                    }
                } else {
                    assertTrue(TutorPipeline.prologue(s).isNotEmpty(), "$name/${s.id}: prologue still exists")
                    if (auto.isNotEmpty()) assertResetPrefix(auto)
                }
                checked++
            }
        }
        assertTrue(checked >= 45, "all bundled steps checked, got $checked")
    }
}