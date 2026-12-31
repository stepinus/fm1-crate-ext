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

    /** Knob ordinal 1..7 (as the model writes `turn`) to its encoder id and control name. */
    fun knobAt(ordinal: Int): Pair<String, Int>? = KNOBS.getOrNull(ordinal - 1)

    fun knobLabel(encoder: Int): String? = KNOBS.firstOrNull { it.second == encoder }?.first

    /** The ops for one step, in order. */
    fun ops(step: TutorStep): List<TutorOp> {
        val out = ArrayList<TutorOp>()
        for (a in step.demo) {
            a.note?.let { note ->
                TutorNote.keyId(note)?.let { id ->
                    out += TutorOp.Press(id = id, label = note, holdMs = 180, gapMs = 220, note = note)
                }
            }
            a.turn?.let { ordinal ->
                knobAt(ordinal)?.let { (name, encoder) ->
                    out += TutorOp.Turn(encoder = encoder, label = name, clicks = (a.clicks ?: 1).coerceIn(-8, 8).let { if (it == 0) 1 else it })
                }
            }
            a.key?.let { raw ->
                val key = Tutor.normalizeControl(raw) ?: return@let
                when {
                    buttonId(key) != null -> if (a.down != false) out += TutorOp.Press(id = buttonId(key)!!, label = key)
                    knobId(key) != null && a.turn == null -> out += TutorOp.Turn(encoder = knobId(key)!!, label = key, clicks = (a.clicks ?: 1).coerceIn(-8, 8).let { if (it == 0) 1 else it })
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
}