package fm1.core

import kotlinx.coroutines.delay

/**
 * What a step run did on its transport: the ops the target accepted and the ops it ignored.
 * On the emulator everything is accepted; on a physical FM-1 the menu prologue and any button or
 * knob action are [skipped] (x0x has no MIDI message for them) and the app shows the user what to
 * do by hand instead.
 */
data class TutorRunResult(
    val played: List<TutorOp>,
    val skipped: List<TutorOp>,
) {
    val supported: Boolean get() = skipped.isEmpty()

    /** True when at least one skipped op is a face button (menu navigation or a control press). */
    val needsManualControl: Boolean get() = skipped.any { it is TutorOp.Press && it.id in 0..13 }
}

/**
 * Executes a list of [TutorOp] on any [Fm1Transport] (emulator or physical FM-1). Timings come
 * from each op; [pause] is injectable so tests run without real delays.
 */
class TutorRunner(
    private val transport: Fm1Transport,
    private val pause: suspend (Long) -> Unit = { delay(it) },
    private val onOp: (TutorOp) -> Unit = {},
) {
    suspend fun run(ops: List<TutorOp>): TutorRunResult {
        val played = ArrayList<TutorOp>()
        val skipped = ArrayList<TutorOp>()
        for (op in ops) {
            onOp(op)
            val ok = when (op) {
                is TutorOp.Press -> {
                    if (!transport.press(op.id, true)) {
                        false
                    } else {
                        if (op.holdMs > 0) pause(op.holdMs.toLong())
                        transport.press(op.id, false)
                        true
                    }
                }
                is TutorOp.Turn -> transport.turn(op.encoder, op.clicks)
            }
            if (ok) played += op else skipped += op
            if (op.gapMs > 0) pause(op.gapMs.toLong())
        }
        return TutorRunResult(played, skipped)
    }
}