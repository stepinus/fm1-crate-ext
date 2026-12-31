package fm1.core

import kotlin.math.max
import kotlin.math.min

/** A rectangle in pixels, top-left origin. Shared by the FM-1 face layout and the tutor overlay. */
data class TutorRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f

    /** True when the point is inside (with a small tolerance on the right/bottom edge). */
    fun contains(x: Float, y: Float): Boolean = x >= left && x <= right && y >= top && y <= bottom

    fun intersects(other: TutorRect): Boolean =
        left < other.right && right > other.left && top < other.bottom && bottom > other.top

    fun expanded(by: Float): TutorRect = TutorRect(left - by, top - by, right + by, bottom + by)

    fun clamped(width: Float, height: Float, margin: Float = 0f): TutorRect {
        val w = min(width - 2 * margin, max(0f, right - left))
        val h = min(height - 2 * margin, max(0f, bottom - top))
        val l = left.coerceIn(margin, max(margin, width - margin - w))
        val t = top.coerceIn(margin, max(margin, height - margin - h))
        return TutorRect(l, t, l + w, t + h)
    }
}

/**
 * Geometry for the full-screen FM-1 tutor: where every control of the face sits in a given
 * screen size, and where the annotation card goes so it points at the control without covering it.
 * Kept platform-free so both the Compose face drawing and the JVM tests use the same numbers.
 */
object TutorOverlay {
    /** Pads of the FM-1 face, top to bottom as drawn. */
    val KNOB_ROW: List<String> = listOf("SELECT", "PRESET", "ALGO", "K1", "K2", "K3", "K4")
    val BUTTON_ROW_1: List<String> = listOf("OCT-", "FX", "SCL", "ENV", "LFO", "EDIT", "GLO")
    val BUTTON_ROW_2: List<String> = listOf("OCT+", "HOME", "SAVE", "ARP", "SEQ", "PLAY", "REC")

    /** All controls that have an anchor rect; KEY covers the keyboard. */
    val CONTROLS: List<String> = KNOB_ROW + BUTTON_ROW_1 + BUTTON_ROW_2 + listOf("KEY")

    private fun row(y: Float, h: Float, width: Float, margin: Float, names: List<String>): Map<String, TutorRect> {
        val usable = width - 2 * margin
        val cell = usable / names.size
        val gap = cell * 0.08f
        return names.mapIndexed { i, n ->
            val l = margin + i * cell + gap / 2
            n to TutorRect(l, y, l + cell - gap, y + h)
        }.toMap()
    }

    /**
     * Lays out the whole FM-1 face in a screen [width] x [height]:
     * LCD square at the top, a row of 7 knobs, two rows of 7 buttons, the keyboard at the bottom.
     */
    fun faceLayout(width: Float, height: Float): Map<String, TutorRect> {
        val margin = width * 0.03f
        val lcdSide = min(width - 2 * margin, height * 0.40f)
        val lcdLeft = (width - lcdSide) / 2f
        val out = LinkedHashMap<String, TutorRect>()
        out["LCD"] = TutorRect(lcdLeft, height * 0.005f, lcdLeft + lcdSide, height * 0.005f + lcdSide)
        out += row(height * 0.42f, height * 0.11f, width, margin, KNOB_ROW)
        out += row(height * 0.545f, height * 0.07f, width, margin, BUTTON_ROW_1)
        out += row(height * 0.625f, height * 0.07f, width, margin, BUTTON_ROW_2)
        out["KEY"] = TutorRect(margin, height * 0.71f, width - margin, height * 0.97f)
        return out
    }

    /** Anchor for one control name (or "LCD"); null for a name the FM-1 does not have. */
    fun anchor(control: String?, width: Float, height: Float): TutorRect? {
        val name = control?.trim()?.uppercase()?.replace("−", "-")?.replace("–", "-") ?: return null
        return faceLayout(width, height)[name]
    }

    /** Highlight ring around a control: the anchor enlarged, kept on screen. */
    fun halo(anchor: TutorRect?, width: Float, height: Float, pad: Float): TutorRect? {
        if (anchor == null) return null
        val p = min(pad, width * 0.04f)
        return anchor.expanded(p).clamped(width, height, margin = 2f)
    }

    /**
     * Where the annotation card sits: above the anchor when there is room, else below, else in
     * whichever side has more room (clamped to the screen). Horizontally centred on the anchor,
     * clamped to the margins. It does not overlap the anchor when there is any room for that.
     */
    fun callout(
        anchor: TutorRect?,
        width: Float,
        height: Float,
        calloutWidth: Float,
        calloutHeight: Float,
        margin: Float,
        gap: Float,
    ): TutorRect {
        val cw = min(calloutWidth, max(0f, width - 2 * margin))
        val ch = min(calloutHeight, max(0f, height - 2 * margin))
        if (anchor == null) {
            return TutorRect((width - cw) / 2f, height - margin - ch, (width + cw) / 2f, height - margin).clamped(width, height, margin)
        }
        val aboveTop = anchor.top - gap - ch
        val belowTop = anchor.bottom + gap
        val fitsAbove = aboveTop >= margin
        val fitsBelow = belowTop + ch <= height - margin
        val top = when {
            fitsAbove -> aboveTop
            fitsBelow -> belowTop
            anchor.centerY > height / 2f -> anchor.top - gap - ch
            else -> belowTop
        }
        val left = (anchor.centerX - cw / 2f).coerceIn(margin, max(margin, width - margin - cw))
        val t = top.coerceIn(margin, max(margin, height - margin - ch))
        return TutorRect(left, t, left + cw, t + ch)
    }

    /**
     * A small label chip next to a control: just above the anchor when there is room, else just
     * below it, centred on the anchor and kept inside the screen margins. It never covers the
     * anchor when either side has room. Null without an anchor.
     */
    fun tag(
        anchor: TutorRect?,
        width: Float,
        height: Float,
        tagWidth: Float,
        tagHeight: Float,
        margin: Float,
        gap: Float,
    ): TutorRect? {
        if (anchor == null) return null
        val tw = min(tagWidth, max(0f, width - 2 * margin))
        val th = min(tagHeight, max(0f, height - 2 * margin))
        val aboveTop = anchor.top - gap - th
        val belowTop = anchor.bottom + gap
        val rawTop = when {
            aboveTop >= margin -> aboveTop
            belowTop + th <= height - margin -> belowTop
            else -> if (anchor.centerY > height / 2f) aboveTop else belowTop
        }
        val left = (anchor.centerX - tw / 2f).coerceIn(margin, max(margin, width - margin - tw))
        val top = rawTop.coerceIn(margin, max(margin, height - margin - th))
        return TutorRect(left, top, left + tw, top + th)
    }

    /** The label of the tiny manual link in the annotation; the raw URL is never shown. */
    const val MANUAL_LABEL: String = "Мануал ↗"

    /**
     * Opacity of the full-screen black dim outside the spotlight window. 0.60 is dark enough
     * that the light annotation text stays readable over the bright FM-1 face, while the
     * spotlight window still shows the target control at full brightness.
     */
    const val DIM_ALPHA: Float = 0.60f

    /** The point where the ray from a rectangle's centre towards ([towardX], [towardY]) leaves it. */
    fun boundaryPoint(rect: TutorRect, towardX: Float, towardY: Float): Pair<Float, Float> {
        val dx = towardX - rect.centerX
        val dy = towardY - rect.centerY
        if (dx == 0f && dy == 0f) return rect.centerX to rect.centerY
        val tx = if (dx != 0f) (rect.width / 2f) / kotlin.math.abs(dx) else Float.MAX_VALUE
        val ty = if (dy != 0f) (rect.height / 2f) / kotlin.math.abs(dy) else Float.MAX_VALUE
        val t = min(tx, ty)
        return (rect.centerX + dx * t) to (rect.centerY + dy * t)
    }

    /**
     * A thin leader line from the annotation to the control it explains: both ends sit on the
     * rectangle boundaries facing each other, so the line starts at the text block and its
     * arrowhead stops on the spotlight edge without covering the control itself.
     */
    fun connector(callout: TutorRect, anchor: TutorRect): TutorSegment {
        val (fx, fy) = boundaryPoint(callout, anchor.centerX, anchor.centerY)
        val (tx, ty) = boundaryPoint(anchor, callout.centerX, callout.centerY)
        return TutorSegment(fx, fy, tx, ty)
    }
}

/** A straight leader line in pixels from the annotation edge to the target edge. */
data class TutorSegment(val fromX: Float, val fromY: Float, val toX: Float, val toY: Float)