package fm1.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TutorPipelineTest {
    private fun step(highlight: String? = null, vararg demo: TutorAction) = TutorStep(text = "Do it", highlight = highlight, demo = demo.toList())

    @Test fun buttonIdsMatchTheEmulatorFace() {
        assertEquals(0, TutorPipeline.buttonId("OCT-"))
        assertEquals(1, TutorPipeline.buttonId("OCT+"))
        assertEquals(7, TutorPipeline.buttonId("GLO"))
        assertEquals(8, TutorPipeline.buttonId("HOME"))
        assertEquals(12, TutorPipeline.buttonId("PLAY"))
        assertEquals(13, TutorPipeline.buttonId("REC"))
        assertEquals(14, TutorPipeline.BUTTON_IDS.size)
        assertNull(TutorPipeline.buttonId("K1"))
        assertNull(TutorPipeline.buttonId("KEY"))
    }

    @Test fun knobIdsMatchTheEmulatorFace() {
        assertEquals(0, TutorPipeline.knobId("SELECT"))
        assertEquals(6, TutorPipeline.knobId("PRESET"))
        assertEquals(1, TutorPipeline.knobId("ALGO"))
        assertEquals(listOf(2, 3, 4, 5), listOf("K1", "K2", "K3", "K4").map { TutorPipeline.knobId(it) })
        assertEquals(7, TutorPipeline.KNOBS.size)
        assertEquals("K4" to 5, TutorPipeline.knobAt(7))
        assertNull(TutorPipeline.knobAt(0))
        assertNull(TutorPipeline.knobAt(8))
    }

    @Test fun demoActionsBecomeOrderedEmulatorOps() {
        val ops = TutorPipeline.ops(
            step(
                highlight = "PLAY",
                TutorAction(key = "PLAY", down = true),
                TutorAction(key = "K1"),
                TutorAction(turn = 5, clicks = 2),
            )
        )
        assertEquals(
            listOf(
                TutorOp.Press(id = 12, label = "PLAY"),
                TutorOp.Turn(encoder = 2, label = "K1", clicks = 1),
                TutorOp.Turn(encoder = 3, label = "K2", clicks = 2),
            ),
            ops,
        )
        assertEquals("press PLAY, turn K1 +1, turn K2 +2", TutorPipeline.describe(ops))
    }

    @Test fun notesPlayAKeyboardKeyAndOutOfRangeNotesAreDropped() {
        val ops = TutorPipeline.ops(step(null, TutorAction(note = "C4")))
        // C4 is MIDI 60: index 7 on the F3..G5 keyboard, key id 14 + 7 = 21.
        assertEquals(7, TutorNote.keyIndex("C4"))
        assertEquals(listOf(TutorOp.Press(id = 21, label = "C4", holdMs = 180, gapMs = 220, note = "C4")), ops)
        assertEquals("play C4", TutorPipeline.describe(ops))
        // F3 is index 0, G5 is index 26 → key ids 14 and 40.
        assertEquals(14, TutorNote.keyId("F3"))
        assertEquals(40, TutorNote.keyId("G5"))
        assertEquals("F#3", TutorNote.normalize(" f#3 "))
        assertNull(TutorNote.normalize("C2"))
        assertNull(TutorNote.normalize("A6"))
        assertNull(TutorNote.normalize("H4"))
        assertTrue(TutorPipeline.ops(step(null, TutorAction(note = "C2"))).isEmpty())
    }

    @Test fun knobHighlightTurnsTheKnobWhenThereIsNoDemo() {
        assertEquals(listOf(TutorOp.Turn(encoder = 2, label = "K1", clicks = 1)), TutorPipeline.ops(step(highlight = "K1")))
        assertEquals(listOf(TutorOp.Turn(encoder = 0, label = "SELECT", clicks = 1)), TutorPipeline.ops(step(highlight = "SELECT")))
        // Buttons are never pressed on their own: SAVE or PLAY without a demo must not change state.
        assertTrue(TutorPipeline.ops(step(highlight = "PLAY")).isEmpty())
        assertTrue(TutorPipeline.ops(step(highlight = "SAVE")).isEmpty())
        assertTrue(TutorPipeline.ops(step(highlight = null)).isEmpty())
    }

    @Test fun releaseOnlyAndUnknownActionsAreIgnored() {
        assertTrue(TutorPipeline.ops(step(null, TutorAction(key = "PLAY", down = false))).isEmpty())
        assertTrue(TutorPipeline.ops(step(null, TutorAction(key = "ALIEN", down = true), TutorAction(turn = 9, clicks = 3))).isEmpty())
        val clamped = TutorPipeline.ops(step(null, TutorAction(turn = 1, clicks = 99)))
        assertEquals(8, clamped.single().let { (it as TutorOp.Turn).clicks })
    }

    @Test fun sanitizeKeepsValidNotesAndDropsOthers() {
        val raw = """{"modules":[{"title":"S","steps":[{"text":"Play a C4","highlight":"KEY","demo":[{"note":"c4"},{"note":"C9"},{"key":"PLAY"}]}]}]}"""
        val course = Tutor.sanitize(Tutor.parse(raw))
        val demo = course.modules.single().steps.single().demo
        assertEquals(listOf("C4", "PLAY"), demo.map { it.note ?: it.key })
        assertEquals(listOf(TutorOp.Press(14 + 7, "C4", 180, 220, "C4"), TutorOp.Press(12, "PLAY")), TutorPipeline.ops(course.modules.single().steps.single()))
    }

    @Test fun defaultEndpointAndModelPointAtRouteraiWithDeepseekFlash() {
        assertEquals("https://routerai.ru/api/v1", Tutor.DEFAULT_ENDPOINT)
        assertEquals("~deepseek/deepseek-v4-flash-latest", Tutor.DEFAULT_MODEL)
    }

    @Test fun goalDefaultsAndParsesFromStoredId() {
        assertEquals(TutorGoal.LIVE, TutorGoal.DEFAULT)
        assertEquals(TutorGoal.LIVE, TutorGoal.parse("live"))
        assertEquals(TutorGoal.PRODUCTION, TutorGoal.parse("PRODUCTION"))
        assertEquals(TutorGoal.OTHER, TutorGoal.parse(" other "))
        assertEquals(TutorGoal.LIVE, TutorGoal.parse(null))
        assertEquals(TutorGoal.LIVE, TutorGoal.parse("nonsense"))
    }

    @Test fun matcherCreditsTheOwnersMatchingPressAndTurnInOrder() {
        // Expected: press PLAY (id 12), then turn K1 (encoder 2) +2 clicks.
        val ops = TutorPipeline.ops(step(highlight = "PLAY", TutorAction(key = "PLAY", down = true), TutorAction(turn = 4, clicks = 2)))
        val m = TutorMatcher(ops)
        assertFalse(m.done)
        assertEquals(0, m.matched)
        // Wrong pad and a knob turn while a press is expected are ignored.
        assertFalse(m.onPress(11))
        assertFalse(m.onTurn(2, 2))
        assertFalse(m.onPress(12))
        assertEquals(1, m.matched)
        // Turn the wrong knob, or the right knob the wrong way: ignored.
        assertFalse(m.onTurn(3, 2))
        assertFalse(m.onTurn(2, -1))
        // One click is not enough for +2; the second completes the step.
        assertFalse(m.onTurn(2, 1))
        assertTrue(m.onTurn(2, 1))
        assertTrue(m.done)
    }

    @Test fun matcherCompletesImmediatelyForASinglePressAndEmptyOpsAreDone() {
        val single = TutorMatcher(TutorPipeline.ops(step(highlight = "K1")))
        assertFalse(single.done)
        assertTrue(single.onTurn(2, 1))
        assertTrue(single.done)
        val empty = TutorMatcher(emptyList())
        assertTrue(empty.done && empty.total == 0)
    }
}