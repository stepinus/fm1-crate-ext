package fm1.core

/**
 * Tracks which x0x screen/menu the unit is on from the face buttons it receives. It follows the
 * firmware's own rules (`ui.c: button_tap`, `set_view`, `close_overlay`):
 * - HOME closes an open list/question/GLO; otherwise it toggles HOME <-> SONG;
 * - EDIT, SEQ, ARP, LFO, FX always set their screen (and close any overlay);
 * - GLO opens the settings and closes back to the previous screen;
 * - SEL opens a list overlay; SELECT/ALGO/OCT/keystrokes do not change the screen.
 *
 * The Tutor uses this to know the target menu of every step and whether the unit is still there:
 * auto-run always sends [TutorPipeline.prologue] first, so a user who wandered to another menu is
 * returned to the step's menu; manual mode compares [current] with [TutorPipeline.targetMenu].
 */
class TutorMenuTracker(initial: String? = null) {
    /** Canonical menu the unit is on (HOME, SONG, EDIT, SEQ, ARP, LFO, FX, GLO, ...), or null when unknown. */
    var current: String? = initial
        private set
    private var previous: String? = null
    private var overlay: Boolean = false

    val atRoot: Boolean get() = current == "HOME" && !overlay

    /** Feeds one operation the unit performed (only presses of face buttons move the menu). */
    fun observe(op: TutorOp) {
        if (op is TutorOp.Press && op.id in 0..13) onButton(op.label)
        else if (op is TutorOp.Press) {
            // A keyboard press on a question/list chooses/answers; the screen itself does not change.
        }
    }

    /** Feeds a named face button (HOME, SEQ, EDIT, ARP, LFO, FX, GLO, SEL, ...). */
    fun onButton(name: String) {
        when (name) {
            "HOME" -> {
                if (current == "GLO" && overlay) {
                    current = previous ?: "HOME"
                    overlay = false
                } else if (overlay) {
                    overlay = false
                } else if (current == "HOME") {
                    current = "SONG"
                } else {
                    current = "HOME"
                }
            }
            "SEL", "SCL" -> overlay = true
            "EDIT", "SEQ", "ARP", "LFO", "FX" -> {
                previous = current
                current = name
                overlay = false
            }
            "GLO" -> {
                if (current == "GLO") {
                    current = previous ?: "UNKNOWN"
                    overlay = false
                } else {
                    previous = current
                    current = "GLO"
                    overlay = true
                }
            }
        }
    }

    /** True when the unit is known to be in [menu]. */
    fun isAt(menu: String?): Boolean = menu != null && current == menu && !overlay

    /** Test/UI hook: records that the unit ended up somewhere else. */
    fun moveTo(menu: String?) {
        previous = current
        current = menu
        overlay = false
    }
}