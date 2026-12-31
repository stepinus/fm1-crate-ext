package fm1.core

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * UI contract of the tutor overlay: the annotation is a transparent text block, never a card;
 * the screen dims with a spotlight window around the target, a thin leader line connects the
 * annotation to the target, and the copy never shows raw emulator commands or a bare URL.
 */
class TutorUiContractTest {
    private val screens = listOf(
        1080f to 2400f, // 411dp x 915dp at ~2.75x
        720f to 1280f,  // small 360dp x 640dp
        1440f to 3120f, // 2K phone
    )

    @Test fun annotationNeverCoversAnyControlOnAnyScreen() {
        for ((w, h) in screens) {
            val face = TutorOverlay.faceLayout(w, h)
            val margin = w * 0.04f
            val gap = h * 0.008f
            val noteW = (w - 2 * margin).coerceAtMost(w * 0.82f)
            for (noteH in listOf(h * 0.10f, h * 0.18f, h * 0.26f, h * 0.34f, h * 0.42f)) {
                for (name in TutorOverlay.CONTROLS + "LCD") {
                    val a = face.getValue(name)
                    val note = TutorOverlay.callout(a, w, h, noteW, noteH, margin, gap)
                    assertFalse(note.intersects(a), "${w}x$h $name: annotation $note covers target $a (h=$noteH)")
                    assertTrue(note.left >= margin - .5f && note.right <= w - margin + .5f, "${w}x$h $name: annotation leaves screen horizontally: $note")
                    assertTrue(note.top >= margin - .5f && note.bottom <= h - margin + .5f, "${w}x$h $name: annotation leaves screen vertically: $note")
                    assertEquals(noteW, note.width, .5f, "${w}x$h $name: annotation width")
                }
            }
        }
    }

    @Test fun annotationStaysOnScreenAtCornersAndWithoutTarget() {
        val w = 1080f
        val h = 2400f
        val margin = 32f
        val corners = listOf(
            TutorRect(0f, 0f, 60f, 60f),
            TutorRect(w - 60f, 0f, w, 60f),
            TutorRect(0f, h - 60f, 60f, h),
            TutorRect(w - 60f, h - 60f, w, h),
        )
        for (c in corners) {
            val note = TutorOverlay.callout(c, w, h, 800f, 400f, margin, 16f)
            assertFalse(note.intersects(c), "corner annotation covers target: $c vs $note")
            assertTrue(note.left >= margin && note.right <= w - margin && note.top >= margin && note.bottom <= h - margin)
        }
        val none = TutorOverlay.callout(null, w, h, 800f, 400f, margin, 16f)
        assertTrue(none.left >= margin && none.right <= w - margin && none.top >= margin && none.bottom <= h - margin)
        assertEquals(w / 2f, none.centerX, 1f)
    }

    @Test fun leaderLineConnectsAnnotationEdgeToTargetEdge() {
        val w = 1080f
        val h = 2400f
        val face = TutorOverlay.faceLayout(w, h)
        val margin = 24f
        for (name in TutorOverlay.CONTROLS + "LCD") {
            val a = face.getValue(name)
            val note = TutorOverlay.callout(a, w, h, 880f, 420f, margin, 18f)
            val s = TutorOverlay.connector(note, a)
            // Start point on the annotation border.
            val onNote = abs(s.fromX - note.left) < 1.5f || abs(s.fromX - note.right) < 1.5f ||
                abs(s.fromY - note.top) < 1.5f || abs(s.fromY - note.bottom) < 1.5f
            assertTrue(onNote && note.contains(s.fromX, s.fromY) || onNote, "$name: leader start not on annotation edge: $s")
            // End point on the target border (arrowhead touches the spotlight, not its centre).
            val onTarget = abs(s.toX - a.left) < 1.5f || abs(s.toX - a.right) < 1.5f ||
                abs(s.toY - a.top) < 1.5f || abs(s.toY - a.bottom) < 1.5f
            assertTrue(onTarget, "$name: arrow tip not on target edge: $s vs $a")
            assertTrue(a.contains(s.toX, s.toY), "$name: arrow tip outside target: $s")
            assertTrue(s.fromX in 0f..w && s.toX in 0f..w && s.fromY in 0f..h && s.toY in 0f..h, "$name: leader leaves screen: $s")
            val len = kotlin.math.sqrt((s.toX - s.fromX) * (s.toX - s.fromX) + (s.toY - s.fromY) * (s.toY - s.fromY))
            assertTrue(len > 1f, "$name: leader collapsed: $s")
        }
    }

    @Test fun spotlightWindowSurroundsTheTargetWithHalo() {
        val w = 1080f
        val h = 2400f
        val face = TutorOverlay.faceLayout(w, h)
        val a = face.getValue("K2")
        val spot = TutorOverlay.halo(a, w, h, 12f)!!
        assertTrue(spot.left < a.left && spot.right > a.right && spot.top < a.top && spot.bottom > a.bottom)
        // Bigger than the target by at most a small soft margin (thin spotlight, not a card).
        assertTrue(spot.width - a.width <= 24.01f && spot.height - a.height <= 24.01f)
    }

    @Test fun dimAlphaIsDarkEnoughToReadTheAnnotationOverTheFace() {
        // 0.36 was too light: the bright FM-1 face washed out the light annotation text.
        // The dim must stay clearly darker than the old value while the spotlight window remains
        // a hole in the same even-odd dim (not a card, not a new layer).
        assertTrue(TutorOverlay.DIM_ALPHA in 0.55f..0.65f, "dim alpha ${TutorOverlay.DIM_ALPHA} must be ~0.60")
        assertTrue(TutorOverlay.DIM_ALPHA > 0.36f, "the overlay must be darker than 0.36")
    }

    @Test fun tutorButtonLabelsFollowTheFirmwareFamily() {
        // LOOM-8 must never be labelled "x0x tutor"; x0x keeps its name; unknown names are generic.
        val loom = Tutor.tutorLabel(Fm1Firmware.LOOM8)
        assertTrue("LOOM-8" in loom, "LOOM-8 tutor label: $loom")
        assertFalse("x0x" in loom.lowercase(), "LOOM-8 label must not mention x0x: $loom")
        assertEquals(loom, Tutor.tutorLabel("LOOM-8", "fm1-loom"))
        assertEquals(loom, Tutor.tutorLabel("fm1-loom"))
        val x0x = Tutor.tutorLabel(Fm1Firmware.X0X)
        assertTrue("x0x" in x0x.lowercase(), "x0x label: $x0x")
        assertEquals(x0x, Tutor.tutorLabel("X0X", "x0x-rmx"))
        assertEquals("Тутор FM-1", Tutor.tutorLabel("Some Firmware"))
        // The hardware-tutor entries also carry the firmware family.
        assertTrue("LOOM-8" in Tutor.physicalLabel(Fm1Firmware.LOOM8))
        assertFalse("x0x" in Tutor.physicalLabel(Fm1Firmware.LOOM8).lowercase())
        assertTrue("x0x" in Tutor.physicalLabel(Fm1Firmware.X0X).lowercase())
        assertTrue("FM-1" in Tutor.physicalLabel(Fm1Firmware.LOOM8))
    }

    @Test fun annotationCopyHasNoRawCommandsAndNoBareUrl() {
        // The manual is a tiny text link, never the raw URL.
        assertEquals("Мануал ↗", TutorOverlay.MANUAL_LABEL)
        assertFalse(TutorOverlay.MANUAL_LABEL.contains("http"))
        assertTrue(TutorOverlay.MANUAL_LABEL.contains("Мануал"))

        val ops = listOf(
            TutorOp.Press(14 + 6, "F#3", note = "F#3"),
            TutorOp.Press(14 + 5, "F3", note = "F3"),
            TutorOp.Press(14 + 9, "C4", note = "C4"),
            TutorOp.Press(14 + 12, "G4", note = "G4"),
            TutorOp.Press(14 + 17, "D5", note = "D5"),
        )
        val narr = TutorPipeline.narrate(ops)
        assertFalse(narr.contains("play "), "raw emulator command leaked: $narr")
        assertFalse(narr.contains("http"), "bare URL leaked: $narr")
        assertTrue(narr.startsWith("сыграет:"), "notes should read as a Russian phrase: $narr")
        assertTrue(narr.contains("F#3") && narr.contains("D5"))

        val mixed = listOf(
            TutorOp.Turn(0, "K1", clicks = 2),
            TutorOp.Press(12, "PLAY"),
        )
        val mixNarr = TutorPipeline.narrate(mixed)
        assertFalse(mixNarr.contains("turn "), "raw turn command leaked: $mixNarr")
        assertFalse(mixNarr.contains("press "), "raw press command leaked: $mixNarr")
        assertTrue(mixNarr.contains("K1") && mixNarr.contains("PLAY"))
    }
}