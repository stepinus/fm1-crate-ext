package fm1.core

/**
 * What the app does on the virtual FM-1 for one tutor step. The pipeline is plain data so it can
 * be tested without an emulator: the app turns each op into calls on the emulator's real MIDI API
 * (`key`/`turn` in `crate_emu`).
 */
sealed interface TutorOp {
    /** Label shown while the op runs, e.g. "PLAY" or "C4". */
    val label: String
    /** Pause after the op so a person can follow the demonstration. */
    val gapMs: Int

    /** Press and release a physical button (id 0..13) or a keyboard key (id 14..40). */
    data class Press(
        val id: Int,
        override val label: String,
        val holdMs: Int = 90,
        override val gapMs: Int = 150,
        val note: String? = null,
    ) : TutorOp

    /** Turn a knob/encoder by [clicks] detents (positive = clockwise). */
    data class Turn(
        val encoder: Int,
        override val label: String,
        val clicks: Int,
        override val gapMs: Int = 240,
    ) : TutorOp
}

/**
 * What the owner wants out of the lesson. Saved as `tutor_goal`; the planner and every section
 * writer build the course around it.
 * - [LIVE]: a 2–3 minute live performance that walks through every x0x function (house/techno).
 * - [PRODUCTION]: make a track from scratch: sound design, pattern, bass/chords, arrangement, FX/mix.
 * - [OTHER]: a general tour of the controls and main features.
 */
enum class TutorGoal(val id: String, val title: String) {
    LIVE("live", "LIVE"),
    PRODUCTION("production", "PRODUCTION"),
    OTHER("other", "OTHER");

    companion object {
        val DEFAULT: TutorGoal = LIVE
        fun parse(raw: String?): TutorGoal {
            val s = raw?.trim()?.lowercase().orEmpty()
            return entries.firstOrNull { it.id == s || it.name.lowercase() == s } ?: DEFAULT
        }
        fun of(id: String?): TutorGoal = parse(id)
    }
}

/** Keyboard notes F3..G5 (27 keys) as the FM-1 emulator numbers them: key id = 14 + index. */
object TutorNote {
    private val pattern = Regex("^([A-G])([#B]?)(-?\\d)$")

    private fun midi(name: String): Int? {
        val m = pattern.matchEntire(name.trim().uppercase()) ?: return null
        val (letter, accidental, octave) = m.destructured
        val base = when (letter) { "C" -> 0; "D" -> 2; "E" -> 4; "F" -> 5; "G" -> 7; "A" -> 9; else -> 11 }
        val shift = when (accidental) { "#" -> 1; "B" -> -1; else -> 0 }
        return (octave.toInt() + 1) * 12 + base + shift
    }

    /** F3 is the lowest key of the FM-1 keyboard. */
    const val LOWEST_MIDI = 53 // F3
    const val KEY_COUNT = 27
    const val HIGHEST_MIDI = LOWEST_MIDI + KEY_COUNT - 1 // G5

    /** Normalizes a note name ("c4", "F#3") to "C4"/"F#3"; null when it is not a key on the FM-1. */
    fun normalize(raw: String?): String? {
        val s = raw?.trim()?.uppercase() ?: return null
        if (s.isEmpty()) return null
        val p = pattern.matchEntire(s) ?: return null
        val (letter, accidental, octave) = p.destructured
        val name = letter + (if (accidental == "B") "" else accidental) + octave
        val m = midi(name) ?: return null
        if (m < LOWEST_MIDI || m > HIGHEST_MIDI) return null
        return name
    }

    /** 0..26 keyboard index, or null when the note is outside F3..G5. */
    fun keyIndex(note: String): Int? {
        val normalized = normalize(note) ?: return null
        val m = midi(normalized) ?: return null
        return (m - LOWEST_MIDI).takeIf { it in 0 until KEY_COUNT }
    }

    /** Emulator key id: 14 + keyboard index. */
    fun keyId(note: String): Int? = keyIndex(note)?.let { 14 + it }

    /** Keyboard index 0..26 back to its note name (F3..G5, sharps spelled with #). */
    fun nameForKeyIndex(index: Int): String? {
        if (index !in 0 until KEY_COUNT) return null
        val midi = LOWEST_MIDI + index
        val names = listOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")
        return names[midi % 12] + ((midi / 12) - 1)
    }

    /** Note name for an emulator key id 14..40; null outside the keyboard. */
    fun nameFor(keyId: Int): String? = nameForKeyIndex(keyId - 14)
}

/**
 * Turns a [TutorStep] into the ordered ops for the virtual FM-1.
 *
 * Button ids and knob ids match the app's FM-1 layout (`PreviewScreen.KNOBS` / `BUTTONS`), which is
 * the same numbering `crate_emu` uses for `key(id, down)` and `turn(encoder, clicks)`.
 * If a step has no `demo` but highlights a knob (SELECT, PRESET, ALGO, K1..K4), the pipeline turns
 * that knob one click so the value visibly changes; buttons are never pressed without a demo
 * action (SAVE, PLAY and friends change state and must only move when the lesson says so).
 */
object TutorPipeline {
    /** Button ids 0..13 for the 14 pads of the FM-1 face. */
    val BUTTON_IDS: Map<String, Int> = linkedMapOf(
        "OCT-" to 0, "OCT+" to 1, "FX" to 2, "SCL" to 3, "ENV" to 4, "LFO" to 5, "EDIT" to 6, "GLO" to 7,
        "HOME" to 8, "SAVE" to 9, "ARP" to 10, "SEQ" to 11, "PLAY" to 12, "REC" to 13,
    )

    /** Knobs in face order, with the encoder id `crate_emu` expects. */
    val KNOBS: List<Pair<String, Int>> = listOf(
        "SELECT" to 0, "PRESET" to 6, "ALGO" to 1, "K1" to 2, "K2" to 3, "K3" to 4, "K4" to 5,
    )

    val KNOB_IDS: Map<String, Int> = KNOBS.toMap()

    fun knobId(control: String): Int? = KNOB_IDS[control.trim().uppercase()]
    fun buttonId(control: String): Int? = BUTTON_IDS[control.trim().uppercase()]
    fun buttonLabel(id: Int): String? = BUTTON_IDS.entries.firstOrNull { it.value == id }?.key

    /** Knob ordinal 1..7 (as the model writes `turn`) to its encoder id and control name. */
    fun knobAt(ordinal: Int): Pair<String, Int>? = KNOBS.getOrNull(ordinal - 1)

    fun knobLabel(encoder: Int): String? = KNOBS.firstOrNull { it.second == encoder }?.first

    /** The ops for one step, in order. Steps from JSON carry canonical `actions`; legacy `demo` is the same list. */
    fun ops(step: TutorStep): List<TutorOp> {
        val out = ArrayList<TutorOp>()
        for (raw in step.actions) {
            val a = Tutor.normalizeAction(raw) ?: continue
            when (a.op) {
                "turn" -> {
                    val encoder = a.id ?: continue
                    out += TutorOp.Turn(
                        encoder = encoder,
                        label = a.label ?: knobLabel(encoder) ?: "KNOB",
                        clicks = a.clicks ?: 1,
                        gapMs = a.gapMs ?: 240,
                    )
                }
                "note" -> {
                    val id = a.id ?: TutorNote.keyId(a.note ?: "") ?: continue
                    out += TutorOp.Press(
                        id = id, label = a.label ?: a.note ?: "NOTE", holdMs = a.holdMs ?: 180,
                        gapMs = a.gapMs ?: 220, note = a.note,
                    )
                }
                "key" -> {
                    val id = a.id ?: continue
                    out += TutorOp.Press(
                        id = id, label = a.label ?: a.note ?: TutorNote.nameFor(id) ?: "KEY",
                        holdMs = a.holdMs ?: 180, gapMs = a.gapMs ?: 220, note = a.note,
                    )
                }
                "press" -> {
                    val id = a.id ?: continue
                    out += TutorOp.Press(
                        id = id, label = a.label ?: buttonLabel(id) ?: "BUTTON $id",
                        holdMs = a.holdMs ?: 90, gapMs = a.gapMs ?: 150,
                    )
                }
            }
        }
        if (out.isEmpty()) {
            step.highlight?.let { h ->
                val key = Tutor.normalizeControl(h)
                val knob = key?.let { knobId(it) }
                if (key != null && knob != null) out += TutorOp.Turn(encoder = knob, label = key, clicks = 1)
            }
        }
        return out
    }

    /** Short human text for a plan, e.g. "turn K1 +2, press PLAY". */
    fun describe(ops: List<TutorOp>): String = ops.joinToString(", ") { op ->
        when (op) {
            is TutorOp.Turn -> "turn ${op.label} ${if (op.clicks >= 0) "+" else ""}${op.clicks}"
            is TutorOp.Press -> if (op.note != null) "play ${op.note}" else "press ${op.label}"
        }
    }

    /**
     * The same plan written for the lesson annotation: short Russian copy, never the raw
     * emulator commands ("play F#3, play F3…") and never a bare URL.
     */
    fun narrate(ops: List<TutorOp>): String {
        if (ops.isEmpty()) return ""
        val notes = ops.filterIsInstance<TutorOp.Press>().mapNotNull { it.note }
        val allNotes = notes.size == ops.size
        if (allNotes) return "сыграет: " + notes.joinToString(" · ")
        return ops.joinToString(", ") { op ->
            when (op) {
                is TutorOp.Turn -> "поворот ${op.label} ${if (op.clicks >= 0) "+" else ""}${op.clicks}"
                is TutorOp.Press -> if (op.note != null) "нота ${op.note}" else "нажатие ${op.label}"
            }
        }
    }

    /**
     * Canonical menus (screens) shared by x0x and LOOM-8: HOME (x0x pattern / LOOM-8 Arrange),
     * SONG, EDIT (part sound / LOOM-8 Engine), SEQ (steps), ENV (LOOM-8 envelopes and filter,
     * also a face button on x0x), ARP (generator / LOOM-8 Players), LFO (x0x mixer/master /
     * LOOM-8 LFO), FX, GLO (settings / LOOM-8 Mix and Master). A step's `menu` is one of these.
     */
    val MENUS: List<String> = listOf("HOME", "SONG", "EDIT", "SEQ", "ENV", "ARP", "LFO", "FX", "GLO")

    /** Screen buttons whose press always lands on their own screen (unlike HOME/GLO, which toggle). */
    private val OPEN_BUTTONS: Set<String> = setOf("EDIT", "SEQ", "ENV", "ARP", "LFO", "FX")

    /**
     * Deterministic reset to the HOME root from ANY screen, overlay or question: HOME dismisses an
     * open list/question/settings, SEQ always sets the part's step screen, HOME then opens the
     * pattern/Arrange screen (never toggling into SONG). Always the same three presses, so it is
     * idempotent. Works on both x0x and LOOM-8.
     */
    val RESET_ROUTE: List<String> = listOf("HOME", "SEQ", "HOME")

    /**
     * Route of control names from the HOME root to [menu].
     * - x0x: [] for HOME, ["HOME"] for SONG (HOME toggles), [menu] otherwise.
     * - LOOM-8: HOME always opens Arrange, the other buttons open the last-used page under them
     *   and a second press of the same button is its first page, so every page group is entered
     *   with a double press (deterministic first page: Steps, Engine, Amp Env, LFO, Insert 1,
     *   Players, Mix); SONG is a second HOME (["HOME"]).
     */
    fun routeFor(menu: String, firmware: Fm1Firmware = Fm1Firmware.X0X): List<String> {
        val canonical = Tutor.normalizeMenu(menu, firmware)
        if (canonical == null || canonical == "HOME") return emptyList()
        if (firmware == Fm1Firmware.LOOM8) {
            return if (canonical == "SONG") listOf("HOME") else listOf(canonical, canonical)
        }
        return when (canonical) {
            "SONG" -> listOf("HOME")
            else -> listOf(canonical)
        }
    }

    /** Target menu of a step; legacy steps without `menu` are treated as HOME. */
    fun targetMenu(step: TutorStep, firmware: Fm1Firmware = Fm1Firmware.X0X): String =
        Tutor.normalizeMenu(step.menu, firmware) ?: "HOME"

    private fun pressOps(controls: List<String>): List<TutorOp> = controls.mapNotNull { c ->
        val id = buttonId(c) ?: return@mapNotNull null
        TutorOp.Press(id = id, label = c, holdMs = 90, gapMs = 150)
    }

    /** The universal reset prologue: dismiss any overlay, land on the HOME root. */
    fun resetOps(): List<TutorOp> = pressOps(RESET_ROUTE)

    /**
     * Route controls pressed after the reset to reach the step's menu. A non-toggling screen
     * button (EDIT/SEQ/ARP/LFO/FX) that the step's own actions already press opens the menu from
     * the reset root itself, so the prologue leaves that press to the actions (pressing twice
     * would flip the screen's page).
     */
    fun enterRoute(
        step: TutorStep,
        actions: List<TutorOp> = ops(step),
        firmware: Fm1Firmware = Fm1Firmware.X0X,
    ): List<String> {
        val menu = targetMenu(step, firmware)
        val explicit = step.enter.mapNotNull { Tutor.normalizeControl(it) }
            .filter { it != "HOME" || menu == "SONG" }
        val route = if (explicit.isNotEmpty()) explicit else routeFor(menu, firmware)
        val open = route.lastOrNull()?.takeIf { it in OPEN_BUTTONS && it == menu }
        val actionsOpen = open != null && actions.any { a -> a is TutorOp.Press && a.id == buttonId(open) }
        return if (actionsOpen) route.dropLast(1) else route
    }

    /**
     * Prologue of every auto-run step: reset to the HOME root + route to the step's target menu.
     * Always emitted, even when the menu equals the previous step's, so a user who switched
     * screens (or a stale state) can never leave the step running in the wrong menu.
     */
    fun prologue(step: TutorStep, firmware: Fm1Firmware = Fm1Firmware.X0X): List<TutorOp> =
        resetOps() + pressOps(enterRoute(step, firmware = firmware))

    /** Everything "Выполнить за меня" plays for a step: prologue first, then the step's actions. */
    fun autoOps(step: TutorStep, firmware: Fm1Firmware = Fm1Firmware.X0X): List<TutorOp> {
        val actions = ops(step)
        if (actions.isEmpty()) return emptyList()
        return prologue(step, firmware) + actions
    }
}

/**
 * Watches what the owner does on the virtual FM-1 by hand and credits it against a step's
 * expected ops, in order. The app only reports gestures made on the on-screen controls, never the
 * pipeline's own key/turn calls, so a demonstration can never count as the owner's action.
 *
 * A press matches a [TutorOp.Press] with the same key id (buttons 0..13 and keyboard 14..40).
 * Turns accumulate in one direction until the expected number of detents is reached. Unrelated
 * or wrong-direction gestures are ignored; the matcher completes once every op is matched.
 */
class TutorMatcher(
    expected: List<TutorOp>,
    /** The menu the step runs in; manual mode can check [TutorMenuTracker.isAt] before crediting. */
    val targetMenu: String? = null,
) {
    private val ops: List<TutorOp> = expected.toList()
    private var at = 0
    private var turned = 0

    /** How many expected ops have been matched so far. */
    val matched: Int get() = at
    val total: Int get() = ops.size

    /** True when the step has no expected ops or all of them were matched. */
    val done: Boolean get() = at >= ops.size

    /** The op still expected next, or null when done. */
    val next: TutorOp? get() = ops.getOrNull(at)

    /** Reports a press the owner made on a pad or key. Returns [done]. */
    fun onPress(id: Int): Boolean {
        if (done) return true
        val op = ops[at]
        if (op is TutorOp.Press && op.id == id) {
            at++
            turned = 0
        }
        return done
    }

    /** Reports a knob drag the owner made (`clicks` > 0 clockwise). Returns [done]. */
    fun onTurn(encoder: Int, clicks: Int): Boolean {
        if (done || clicks == 0) return done
        val op = ops[at]
        if (op !is TutorOp.Turn || op.encoder != encoder) return done
        if ((op.clicks > 0) != (clicks > 0)) return done
        turned += clicks
        if (kotlin.math.abs(turned) >= kotlin.math.abs(op.clicks)) {
            at++
            turned = 0
        }
        return done
    }
}