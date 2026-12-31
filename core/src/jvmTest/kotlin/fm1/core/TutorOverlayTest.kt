package fm1.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TutorOverlayTest {
    private val w = 1080f
    private val h = 2400f

    @Test fun everyControlOfTheFaceHasAnAnchorInsideTheScreen() {
        val face = TutorOverlay.faceLayout(w, h)
        for (name in TutorOverlay.CONTROLS + "LCD") {
            val r = face[name] ?: error("no anchor for $name")
            assertTrue(r.width > 0 && r.height > 0, "$name has an empty rect")
            assertTrue(r.left >= 0 && r.top >= 0 && r.right <= w && r.bottom <= h, "$name leaves the screen: $r")
        }
        assertEquals(TutorOverlay.KNOB_ROW.size, 7)
        assertEquals(14 + 7 + 1, TutorOverlay.CONTROLS.size)
    }

    @Test fun rowsAreOrderedAndDoNotOverlap() {
        val face = TutorOverlay.faceLayout(w, h)
        val knobs = TutorOverlay.KNOB_ROW.map { face.getValue(it) }
        for (i in knobs.indices) {
            if (i < knobs.lastIndex) assertTrue(knobs[i].centerX < knobs[i + 1].centerX, "knob $i is not left of knob ${i + 1}")
            for (j in i + 1 until knobs.size) assertFalse(knobs[i].intersects(knobs[j]), "knobs $i and $j overlap")
        }
        val row1 = TutorOverlay.BUTTON_ROW_1.map { face.getValue(it) }
        val row2 = TutorOverlay.BUTTON_ROW_2.map { face.getValue(it) }
        for (a in row1) for (b in row2) assertFalse(a.intersects(b), "button rows overlap")
        assertTrue(face.getValue("LCD").bottom <= knobs.first().top)
        assertTrue(knobs.first().bottom <= row1.first().top)
        assertTrue(row2.first().bottom <= face.getValue("KEY").top)
    }

    @Test fun anchorLookupNormalizesTheNameAndIgnoresUnknownControls() {
        val a = TutorOverlay.anchor("oct−", w, h)
        val b = TutorOverlay.faceLayout(w, h).getValue("OCT-")
        assertEquals(b, a)
        assertNull(TutorOverlay.anchor("ALIEN", w, h))
        assertNull(TutorOverlay.anchor(null, w, h))
        assertEquals("KEY", TutorOverlay.anchor("key", w, h)?.let { "KEY" })
    }

    @Test fun calloutSitsAboveAnAnchorInTheLowerHalfAndBelowOneAtTheTop() {
        val face = TutorOverlay.faceLayout(w, h)
        val play = face.getValue("PLAY") // lower half: row 2
        val card = TutorOverlay.callout(play, w, h, calloutWidth = 980f, calloutHeight = 420f, margin = 24f, gap = 20f)
        assertFalse(card.intersects(play), "the card covers PLAY: $card")
        assertTrue(card.bottom <= play.top + 1f, "the card should be above PLAY")
        assertTrue(card.left >= 24f && card.right <= w - 24f)

        val lcd = face.getValue("LCD")
        val topCard = TutorOverlay.callout(lcd, w, h, calloutWidth = 980f, calloutHeight = 420f, margin = 24f, gap = 20f)
        assertFalse(topCard.intersects(lcd), "the card covers the LCD: $topCard")
        assertTrue(topCard.top >= lcd.bottom + 20f - 1f || topCard.top - 0f < lcd.top, "the card should be below the LCD")
        assertTrue(topCard.left >= 24f && topCard.right <= w - 24f && topCard.bottom <= h - 24f)
    }

    @Test fun calloutStaysOnScreenAtTheEdgesAndWithoutAnAnchor() {
        val edge = TutorRect(0f, 0f, 80f, 80f)
        val card = TutorOverlay.callout(edge, w, h, calloutWidth = 980f, calloutHeight = 420f, margin = 24f, gap = 20f)
        assertTrue(card.left >= 24f && card.right <= w - 24f && card.top >= 24f && card.bottom <= h - 24f)
        val bottom = TutorRect(w - 60f, h - 60f, w, h)
        val card2 = TutorOverlay.callout(bottom, w, h, calloutWidth = 980f, calloutHeight = 420f, margin = 24f, gap = 20f)
        assertTrue(card2.left >= 24f && card2.right <= w - 24f && card2.top >= 24f && card2.bottom <= h - 24f)
        assertFalse(card2.intersects(bottom))
        val none = TutorOverlay.callout(null, w, h, calloutWidth = 980f, calloutHeight = 420f, margin = 24f, gap = 20f)
        assertEquals(h - 24f, none.bottom, 0.01f)
        assertTrue(none.left >= 24f && none.right <= w - 24f)
    }

    @Test fun haloSurroundsTheControlAndStaysInsideTheScreen() {
        val face = TutorOverlay.faceLayout(w, h)
        val k1 = face.getValue("K1")
        val halo = TutorOverlay.halo(k1, w, h, pad = 12f)!!
        assertTrue(halo.contains(k1.left, k1.top) && halo.contains(k1.right, k1.bottom))
        assertTrue(halo.left < k1.left && halo.right > k1.right && halo.top < k1.top && halo.bottom > k1.bottom)
        assertNull(TutorOverlay.halo(null, w, h, 12f))
        // An anchor on the screen edge is clamped, not pushed off-screen.
        val corner = TutorOverlay.halo(TutorRect(0f, 0f, 10f, 10f), w, h, pad = 100f)!!
        assertTrue(corner.left >= 0f && corner.top >= 0f)
    }

    @Test fun tagSitsNextToTheControlAndNeverCoversIt() {
        val face = TutorOverlay.faceLayout(w, h)
        for (name in listOf("PLAY", "K1", "OCT-", "LCD")) {
            val a = face.getValue(name)
            val t = TutorOverlay.tag(a, w, h, tagWidth = 300f, tagHeight = 80f, margin = 24f, gap = 12f)!!
            assertFalse(t.intersects(a), "tag covers $name: $t vs $a")
            assertTrue(t.left >= 24f && t.right <= w - 24f && t.top >= 24f && t.bottom <= h - 24f)
        }
        assertNull(TutorOverlay.tag(null, w, h, 300f, 80f, 24f, 12f))
        // A control near the bottom edge: the tag stays inside the screen.
        val bottom = TutorOverlay.tag(TutorRect(0f, h - 40f, w, h), w, h, 300f, 80f, 24f, 12f)!!
        assertTrue(bottom.top >= 24f && bottom.bottom <= h - 24f)
    }
}