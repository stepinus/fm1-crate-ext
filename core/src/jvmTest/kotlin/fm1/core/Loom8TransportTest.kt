package fm1.core

import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** LOOM-8 v0.46 wire protocol: LC remote frames and SR screen-reader parsing. */
class Loom8TransportTest {
    private fun hex(b: ByteArray): List<Int> = b.map { it.toInt() and 0xFF }

    private class FakeLink : SysexLink {
        val sent = ArrayList<ByteArray>()
        val inbox = ArrayDeque<ByteArray>()
        override suspend fun send(message: ByteArray) { sent += message.copyOf() }
        override suspend fun receive(timeoutMs: Long): ByteArray? = inbox.removeFirstOrNull()
        override fun close() {}
    }

    @Test fun capabilitiesDescribeLoom8Remote() {
        val t = Loom8Fm1Transport(MidiByteLink {})
        assertEquals(Fm1Target.PHYSICAL, t.target)
        val c = t.capabilities
        assertTrue(c.buttons && c.encoders && c.keys && c.notes && c.transport && c.menuGuard)
        assertEquals(Fm1Firmware.LOOM8, c.firmware)
        assertTrue(c.stateText && c.master)
        assertTrue(c.all)
    }

    @Test fun lcButtonsSendCompleteHeldMaskOnPressAndRelease() = runTest {
        val frames = ArrayList<ByteArray>()
        val t = Loom8Fm1Transport(MidiByteLink { frames += it })
        // App button 8 HOME -> B_HOME bit 6 = 0x40.
        assertTrue(t.press(8, true))
        assertEquals(listOf(0xF0, 0x7D, 0x4C, 0x43, 0x01, 0x40, 0x00, 0xF7), hex(frames.last()))
        assertEquals(0x40, t.heldButtons)
        // Pressing FX (app 2 -> B_FX bit 0) while HOME is held keeps both bits.
        assertTrue(t.press(2, true))
        assertEquals(listOf(0xF0, 0x7D, 0x4C, 0x43, 0x01, 0x41, 0x00, 0xF7), hex(frames.last()))
        // Releasing HOME leaves FX held, releasing FX sends the all-zero mask.
        assertTrue(t.press(8, false))
        assertEquals(listOf(0xF0, 0x7D, 0x4C, 0x43, 0x01, 0x01, 0x00, 0xF7), hex(frames.last()))
        assertTrue(t.press(2, false))
        assertEquals(listOf(0xF0, 0x7D, 0x4C, 0x43, 0x01, 0x00, 0x00, 0xF7), hex(frames.last()))
        assertEquals(0, t.heldButtons)

        // Every face button maps to its B_* bit exactly as base/include/plat.h numbers them.
        val expected = mapOf(
            0 to 12, 1 to 13, // OCT-, OCT+
            2 to 0, // FX
            3 to 1, // SCL/SEL -> B_SEL
            4 to 2, // ENV
            5 to 3, // LFO
            6 to 4, // EDIT
            7 to 5, // GLO
            8 to 6, // HOME
            9 to 7, // SAVE
            10 to 8, // ARP
            11 to 9, // SEQ
            12 to 10, // PLAY
            13 to 11, // REC
        )
        assertTrue(expected.keys.all { Loom8Fm1Transport.buttonBit(it) in 0..13 })
        for ((app, bit) in expected) {
            frames.clear()
            assertTrue(t.press(app, true))
            val f = hex(frames.single())
            val mask = f[5] or (f[6] shl 7)
            assertEquals(1 shl bit, mask, "app button $app -> bit $bit")
            assertTrue(t.press(app, false))
            assertEquals(0, t.heldButtons)
            assertEquals(listOf(0xF0, 0x7D, 0x4C, 0x43, 0x01, 0x00, 0x00, 0xF7), hex(frames.last()))
        }
    }

    @Test fun lcKeysEncodeThe27KeyHeldMaskAcrossFourSevenBitBytes() = runTest {
        val frames = ArrayList<ByteArray>()
        val t = Loom8Fm1Transport(MidiByteLink { frames += it })
        // Key 14 = physical key 0 = F3 -> bit 0 of k0.
        assertTrue(t.press(14, true))
        assertEquals(listOf(0xF0, 0x7D, 0x4C, 0x43, 0x02, 0x01, 0x00, 0x00, 0x00, 0xF7), hex(frames.last()))
        // Key 40 = physical key 26 = G5 -> bit 26 = bit 5 of k3.
        assertTrue(t.press(40, true))
        assertEquals(listOf(0xF0, 0x7D, 0x4C, 0x43, 0x02, 0x01, 0x00, 0x00, 0x20, 0xF7), hex(frames.last()))
        assertTrue(t.press(40, false))
        assertEquals(listOf(0xF0, 0x7D, 0x4C, 0x43, 0x02, 0x01, 0x00, 0x00, 0x00, 0xF7), hex(frames.last()))
        // Key 21 = C4 = bit 7 -> 0x01 in k1.
        assertTrue(t.press(21, true))
        assertEquals(listOf(0xF0, 0x7D, 0x4C, 0x43, 0x02, 0x01, 0x01, 0x00, 0x00, 0xF7), hex(frames.last()))
        assertTrue(t.press(14, false))
        assertTrue(t.press(21, false))
        assertEquals(0, t.heldKeys)
        assertEquals(listOf(0xF0, 0x7D, 0x4C, 0x43, 0x02, 0x00, 0x00, 0x00, 0x00, 0xF7), hex(frames.last()))
        // Out of range ids are refused with no bytes.
        val before = frames.size
        assertFalse(t.press(13 + 100, true))
        assertEquals(before, frames.size)
        assertFalse(t.press(41, true))
    }

    @Test fun lcTurnUsesLoomEncoderRolesAndDeltaPlus64() = runTest {
        val frames = ArrayList<ByteArray>()
        val t = Loom8Fm1Transport(MidiByteLink { frames += it })
        // app K2=3 -> EN_K2=4, +2 -> delta byte 0x42.
        assertTrue(t.turn(3, 2))
        assertEquals(listOf(0xF0, 0x7D, 0x4C, 0x43, 0x03, 0x04, 0x42, 0xF7), hex(frames.last()))
        assertTrue(t.turn(3, -2))
        assertEquals(listOf(0xF0, 0x7D, 0x4C, 0x43, 0x03, 0x04, 0x3E, 0xF7), hex(frames.last()))
        val roles = mapOf(0 to 0, 1 to 1, 2 to 3, 3 to 4, 4 to 5, 5 to 6, 6 to 2)
        for ((app, role) in roles) {
            frames.clear()
            assertTrue(t.turn(app, 1))
            assertEquals(listOf(0xF0, 0x7D, 0x4C, 0x43, 0x03, role, 0x41, 0xF7), hex(frames.last()), "encoder $app")
        }
        // More than 63 detents is split into valid frames, never a wrapped delta byte.
        frames.clear()
        assertTrue(t.turn(2, 65)) // K1 -> role 3
        assertEquals(2, frames.size)
        assertEquals(listOf(0xF0, 0x7D, 0x4C, 0x43, 0x03, 0x03, 0x7F, 0xF7), hex(frames[0]))
        assertEquals(listOf(0xF0, 0x7D, 0x4C, 0x43, 0x03, 0x03, 0x42, 0xF7), hex(frames[1]))
        assertFalse(t.turn(9, 1))
    }

    @Test fun lcMasterAndReleaseAll() = runTest {
        val frames = ArrayList<ByteArray>()
        val t = Loom8Fm1Transport(MidiByteLink { frames += it })
        assertTrue(t.master(0))
        assertEquals(listOf(0xF0, 0x7D, 0x4C, 0x43, 0x04, 0x00, 0x00, 0xF7), hex(frames.last()))
        assertTrue(t.master(4096))
        assertEquals(listOf(0xF0, 0x7D, 0x4C, 0x43, 0x04, 0x00, 0x20, 0xF7), hex(frames.last()))
        assertTrue(t.master(4097))
        assertEquals(listOf(0xF0, 0x7D, 0x4C, 0x43, 0x04, 0x01, 0x20, 0xF7), hex(frames.last()))
        frames.clear()
        t.press(8, true)
        t.press(14, true)
        frames.clear()
        t.releaseAll()
        assertEquals(3, frames.size)
        assertEquals(listOf(0xF0, 0x7D, 0x4C, 0x43, 0x01, 0x00, 0x00, 0xF7), hex(frames[0]))
        assertEquals(listOf(0xF0, 0x7D, 0x4C, 0x43, 0x02, 0x00, 0x00, 0x00, 0x00, 0xF7), hex(frames[1]))
        assertEquals(listOf(0xF0, 0x7D, 0x4C, 0x43, 0x04, 0x01, 0x20, 0xF7), hex(frames[2]))
    }

    @Test fun srHelloWhereByeAndSayParseFromBaseWireFormat() {
        assertEquals(listOf(0xF0, 0x7D, 0x53, 0x52, 0x01, 0x01, 0xF7), hex(Loom8SysEx.srHello()))
        assertEquals(listOf(0xF0, 0x7D, 0x53, 0x52, 0x02, 0xF7), hex(Loom8SysEx.srBye()))
        assertEquals(listOf(0xF0, 0x7D, 0x53, 0x52, 0x03, 0xF7), hex(Loom8SysEx.srWhere()))

        val hello = Loom8SysEx.payload(hello0Frame())
        assertNotNull(hello)
        assertEquals(listOf(0x7D, 0x53, 0x52, 0x01, 0x01), hex(hello).take(5))
        assertEquals(Loom8SrMessage.Hello(1, "FM-1", "url"), Loom8SysEx.parseSr(hello0Frame()))
        assertEquals(Loom8SrMessage.Hello(1, "FM-1", "url"), Loom8SysEx.parseSr(hello))

        val say = Loom8SysEx.parseSr(sayFrame(1, "Hello screen"))
        assertEquals(Loom8SrMessage.Say("Hello screen", 1), say)
        assertTrue((say as Loom8SrMessage.Say).cutsOff)
        assertFalse(say.warning)
        val warn = Loom8SysEx.parseSr(sayFrame(2, "Error")) as Loom8SrMessage.Say
        assertTrue(warn.warning)
        assertEquals(Loom8SrMessage.Other(3), Loom8SysEx.parseSr(Loom8SysEx.srWhere()))
    }

    private fun hello0Frame(): ByteArray {
        val body = intArrayOf(0x7D, 0x53, 0x52, 0x01, 0x01) + "FM-1".map { it.code } + listOf(0) + "url".map { it.code }
        val out = ByteArray(body.size + 2)
        out[0] = 0xF0.toByte()
        for (i in body.indices) out[1 + i] = body[i].toByte()
        out[out.lastIndex] = 0xF7.toByte()
        return out
    }

    private fun sayFrame(flags: Int, text: String): ByteArray {
        val body = intArrayOf(0x7D, 0x53, 0x52, 0x10, flags) + text.map { it.code }
        val out = ByteArray(body.size + 2)
        out[0] = 0xF0.toByte()
        for (i in body.indices) out[1 + i] = body[i].toByte()
        out[out.lastIndex] = 0xF7.toByte()
        return out
    }

    @Test fun screenParserReadsPageMenuTrackKnobsAndTransport() {
        val steps = Loom8ScreenParser.parse(
            "Steps page 1 of 3: Pattern 1, Length 16, Scale Major. Playing. tempo 126 scene 1."
        )
        assertEquals("Steps", steps.page)
        assertEquals("SEQ", steps.menu)
        assertEquals(1, steps.pageIndex)
        assertEquals(3, steps.pageCount)
        assertEquals(listOf("Pattern 1", "Length 16", "Scale Major"), steps.knobs)
        assertEquals(true, steps.playing)
        assertEquals(126, steps.tempo)

        val env = Loom8ScreenParser.parse(
            "Filter Env page 2 of 5: Attack 20, Decay 60, Sustain 80, Release 40. Stopped."
        )
        assertEquals("Filter Env", env.page)
        assertEquals("ENV", env.menu)
        assertEquals(2, env.pageIndex)
        assertEquals(5, env.pageCount)
        assertEquals(false, env.playing)
        assertEquals(4, env.knobs.size)

        val engine = Loom8ScreenParser.parse("Engine page 1 of 4: T2 Knit, Cutoff 120. Playing. tempo 128")
        assertEquals("Engine", engine.page)
        assertEquals("EDIT", engine.menu)
        assertEquals("T2", engine.track)
        assertTrue("Cutoff 120" in engine.knobs)
        assertEquals(128, engine.tempo)

        assertEquals("HOME", Loom8Pages.menuFor("Arrange"))
        assertEquals("SONG", Loom8Pages.menuFor("Song"))
        assertEquals("FX", Loom8Pages.menuFor("Throws"))
        assertEquals("ARP", Loom8Pages.menuFor("Players"))
        assertEquals("GLO", Loom8Pages.menuFor("Master Out"))
        assertEquals("LFO", Loom8Pages.menuFor("LFO 2"))
        assertEquals("SEQ", Loom8Pages.menuFor("Feel"))
    }

    @Test fun screenReaderSendsHelloWhereAndCollectsSay() = runTest {
        val link = FakeLink()
        link.inbox += sayFrame(1, "LFO page 1 of 2: Shape triangle, Rate 3. Playing. tempo 124")
        val state = Loom8ScreenReader(link).screen(100)
        assertNotNull(state)
        assertEquals("LFO", state.page)
        assertEquals("LFO", state.menu)
        assertEquals(2, state.knobs.size)
        assertEquals(true, state.playing)
        assertEquals(124, state.tempo)
        assertEquals(2, link.sent.size)
        assertEquals(hex(Loom8SysEx.srHello()), hex(link.sent[0]))
        assertEquals(hex(Loom8SysEx.srWhere()), hex(link.sent[1]))
    }

    @Test fun prologueOnLoom8ReallyPressesTheMenuRouteBeforeActions() = runTest {
        // x0x routes are unchanged.
        assertEquals(listOf("EDIT"), TutorPipeline.routeFor("EDIT"))
        assertEquals(listOf("HOME"), TutorPipeline.routeFor("SONG"))
        // LOOM-8 opens page groups with a double press: first press opens the last page,
        // the second lands on the group's first page (Steps, Engine, Amp Env, LFO, Insert 1, Players, Mix).
        assertEquals(listOf("EDIT", "EDIT"), TutorPipeline.routeFor("EDIT", Fm1Firmware.LOOM8))
        assertEquals(listOf("SEQ", "SEQ"), TutorPipeline.routeFor("Steps", Fm1Firmware.LOOM8))
        assertEquals(listOf("ENV", "ENV"), TutorPipeline.routeFor("Filter Env", Fm1Firmware.LOOM8))
        assertEquals(listOf("HOME"), TutorPipeline.routeFor("Song", Fm1Firmware.LOOM8))
        assertEquals(emptyList(), TutorPipeline.routeFor("Arrange", Fm1Firmware.LOOM8))

        val edit = TutorStep(
            text = "Turn K1", id = "e", targets = listOf("K1"),
            actions = listOf(TutorAction(op = "turn", id = 2, label = "K1", clicks = 2)),
            menu = "ENGINE", enter = emptyList(),
        )
        val auto = TutorPipeline.autoOps(edit, Fm1Firmware.LOOM8)
        assertEquals(
            listOf("HOME", "SEQ", "HOME", "EDIT", "EDIT"),
            auto.filterIsInstance<TutorOp.Press>().map { it.label },
            "menu-guard resets to HOME, then enters the LOOM page group",
        )
        assertEquals(listOf("K1"), auto.filterIsInstance<TutorOp.Turn>().map { it.label })

        // The tracker follows the LOOM page_button rules: every non-HOME group opens regardless of state.
        for (menu in listOf("HOME", "SONG", "EDIT", "SEQ", "ENV", "ARP", "LFO", "FX", "GLO")) {
            val step = TutorStep(
                text = "read", id = menu, targets = listOf("PLAY"),
                actions = listOf(TutorAction(op = "press", id = 12, label = "PLAY")),
                menu = menu, enter = emptyList(),
            )
            val tracker = TutorMenuTracker("LFO", Fm1Firmware.LOOM8)
            TutorPipeline.autoOps(step, Fm1Firmware.LOOM8).forEach(tracker::observe)
            assertEquals(menu, tracker.current, "auto-run ends in $menu")
            val direct = TutorPipeline.autoOps(step, Fm1Firmware.LOOM8)
            assertEquals(listOf("HOME", "SEQ", "HOME") + TutorPipeline.routeFor(menu, Fm1Firmware.LOOM8),
                direct.filterIsInstance<TutorOp.Press>().map { it.label }.dropLast(1), "prologue for $menu")
        }

        // Real LC frames on the wire for the auto-run: masks for HOME, SEQ, HOME, EDIT, EDIT and K1 +2.
        val frames = ArrayList<ByteArray>()
        val link = MidiByteLink { frames += it }
        val transport = Loom8Fm1Transport(link)
        val result = TutorRunner(transport, pause = {}).run(auto)
        assertTrue(result.supported)
        assertTrue(result.skipped.isEmpty())
        assertEquals(11, frames.size, "5 button taps x press/release = 10 LC op1 frames + 1 turn")
        val masks = frames.take(10).chunked(2).map { pair -> hex(pair[0])[5] or (hex(pair[0])[6] shl 7) }
        assertEquals(listOf(1 shl 6, 1 shl 9, 1 shl 6, 1 shl 4, 1 shl 4), masks)
        for (pair in frames.take(10).chunked(2)) {
            assertEquals(listOf(0xF0, 0x7D, 0x4C, 0x43, 0x01, 0x00, 0x00, 0xF7), hex(pair[1]), "release sends mask 0")
        }
        assertEquals(listOf(0xF0, 0x7D, 0x4C, 0x43, 0x03, 0x03, 0x42, 0xF7), hex(frames.last()), "K1 app encoder -> LC role 3, +2")
        assertEquals(0, transport.heldButtons)
        assertEquals(0, transport.heldKeys)
    }

    @Test fun bundledLoom8LessonsParseWithMenusAndRealControls() {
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
        val lessons = listOf(
            "loom8_live.json" to TutorGoal.LIVE,
            "loom8_production.json" to TutorGoal.PRODUCTION,
            "loom8_tour.json" to TutorGoal.OTHER,
        )
        var total = 0
        for ((name, goal) in lessons) {
            val parsed = Tutor.parse(File(dir, name).readText())
            assertEquals(goal.id, parsed.goal, "$name goal")
            assertEquals("LOOM-8", parsed.firmware, "$name firmware")
            assertTrue(Tutor.supportsFirmware(parsed.firmware))
            val course = Tutor.sanitize(parsed, goal = goal.id)
            assertTrue(course.steps.size >= 12, "$name has a full lesson")
            assertEquals(course.steps.size, course.steps.map { it.id }.distinct().size)
            var actionSteps = 0
            var autoSteps = 0
            for (s in course.steps) {
                val menu = s.menu
                assertNotNull(menu, "$name/${s.id}: menu required")
                assertTrue(menu in TutorPipeline.MENUS, "$name/${s.id}: $menu canonical")
                assertEquals(TutorPipeline.routeFor(menu, Fm1Firmware.LOOM8), s.enter, "$name/${s.id}: enter is the LOOM route")
                assertTrue(s.text.length in 40..Tutor.MAX_TEXT, "$name/${s.id}: text length")
                assertTrue(s.targets.isNotEmpty() && s.targets.all { it in Tutor.CONTROLS }, "$name/${s.id}: targets")
                assertNotNull(s.highlight, "$name/${s.id}: highlight")
                assertTrue(s.highlight in s.targets)
                assertTrue(s.expect.isNullOrBlank().not(), "$name/${s.id}: expect")
                assertTrue(s.source?.startsWith("https://charlesvestal.github.io/fm1-loom/") == true, "$name/${s.id}: source")
                assertTrue(s.actions.size <= Tutor.MAX_ACTIONS)
                for (copy in listOf(s.title, s.text, s.expect.orEmpty(), s.humanHint.orEmpty())) {
                    assertFalse(copy.contains("play "), "$name/${s.id}: raw play in copy")
                    assertFalse(copy.contains("http"), "$name/${s.id}: bare URL in copy")
                }
                val ops = TutorPipeline.ops(s)
                for (a in s.actions) assertEquals(a, Tutor.normalizeAction(a), "$name/${s.id}: action round-trips")
                if (s.actions.isNotEmpty()) {
                    actionSteps++
                    if (s.autoCredit) autoSteps++
                    val auto = TutorPipeline.autoOps(s, Fm1Firmware.LOOM8)
                    assertEquals(TutorPipeline.RESET_ROUTE, auto.filterIsInstance<TutorOp.Press>().take(3).map { it.label }, "$name/${s.id}: reset prefix")
                    val tracker = TutorMenuTracker("LFO", Fm1Firmware.LOOM8)
                    auto.forEach(tracker::observe)
                    assertEquals(menu, tracker.current, "$name/${s.id}: auto-run ends in $menu")
                    val matcher = TutorMatcher(ops)
                    for (op in ops) when (op) {
                        is TutorOp.Press -> assertTrue(matcher.onPress(op.id) || !matcher.done, "$name/${s.id}: press matched")
                        is TutorOp.Turn -> assertTrue(matcher.onTurn(op.encoder, op.clicks) || !matcher.done, "$name/${s.id}: turn matched")
                    }
                    assertTrue(matcher.done, "$name/${s.id}: ops matched in order")
                } else {
                    assertFalse(s.autoCredit, "$name/${s.id}: reading step does not auto-credit")
                    assertTrue(TutorPipeline.prologue(s, Fm1Firmware.LOOM8).isNotEmpty())
                }
                total++
            }
            assertTrue(actionSteps >= 10, "$name needs doing steps, got $actionSteps")
            assertTrue(autoSteps >= 6, "$name needs auto-credit steps, got $autoSteps")
        }
        assertTrue(total >= 39, "all LOOM-8 bundled steps checked, got $total")

        val liveText = Tutor.sanitize(Tutor.parse(File(dir, "loom8_live.json").readText())).steps.joinToString("\n") { it.title + " " + it.text }.lowercase()
        assertTrue("loom-8" in liveText && "кик" in liveText && "хэт" in liveText && "save" in liveText)
        val prodText = Tutor.sanitize(Tutor.parse(File(dir, "loom8_production.json").readText())).steps.joinToString("\n") { it.title + " " + it.text }.lowercase()
        for (w in listOf("бас", "аккорд", "огибающ", "эффект", "сцен", "song", "мастер", "сохран")) assertTrue(w in prodText, "production missing $w")
        val tourText = Tutor.sanitize(Tutor.parse(File(dir, "loom8_tour.json").readText())).steps.joinToString("\n") { it.title + " " + it.text }.lowercase()
        assertTrue("обзор" in tourText || "тур" in tourText)
        assertTrue("seq" in tourText && "edit" in tourText && "env" in tourText && "lfo" in tourText && "fx" in tourText && "arp" in tourText && "glo" in tourText)
    }
}