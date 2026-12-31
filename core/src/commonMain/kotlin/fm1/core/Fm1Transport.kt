package fm1.core

/**
 * Which FM-1 a tutor step is played on: the built-in emulator or a real unit over USB-MIDI.
 * The chosen target is saved as `tutor_physical` (true = physical).
 */
enum class Fm1Target(val id: String, val title: String) {
    EMULATOR("emulator", "Эмулятор FM-1"),
    PHYSICAL("physical", "Физический FM-1");

    companion object {
        fun parse(raw: String?): Fm1Target =
            entries.firstOrNull { it.id == raw?.trim()?.lowercase() } ?: EMULATOR
    }
}

/**
 * What a transport really can do on its target. This is intentionally honest: the x0x firmware on a
 * physical FM-1 is a plain USB-MIDI device that only listens to real-time (clock/start/stop) and
 * notes on each part's MIDI channel; it has no CC, no button or encoder messages and no SysEx
 * command for menu navigation. [menuGuard] is therefore false on [Fm1Target.PHYSICAL].
 */
data class Fm1Capabilities(
    /** Face buttons 0..13 (HOME, EDIT, SEQ, PLAY, ...). */
    val buttons: Boolean,
    /** Encoders/knobs 0..6 (SELECT, ALGO, K1..K4, PRESET). */
    val encoders: Boolean,
    /** Keyboard keys 14..40 (F3..G5: the 27 physical keys). */
    val keys: Boolean,
    /** Pitched notes on the 303 channels. */
    val notes: Boolean,
    /** MIDI Start/Stop for PLAY (0xFA / 0xFC). */
    val transport: Boolean,
    /** The transport can put the device into a known menu on its own. */
    val menuGuard: Boolean,
) {
    val all: Boolean get() = buttons && encoders && keys && menuGuard
}

/** One sink of raw MIDI bytes (USB-MIDI host link). */
fun interface MidiByteLink {
    suspend fun send(bytes: ByteArray)
}

/**
 * The transport a tutor step runs on. Button ids, knob ids and key ids are the app's FM-1 layout
 * (`TutorPipeline.BUTTON_IDS` / `KNOBS`, keyboard ids 14..40), the same numbering the emulator's
 * MIDI API (`key`/`turn`) and the shared step model use.
 *
 * Each method returns whether the target accepted the call; a physical unit silently ignores
 * everything it has no message for, so unsupported ops must be reported, never faked.
 */
interface Fm1Transport {
    val target: Fm1Target
    val capabilities: Fm1Capabilities
    /** Press/release a face button (0..13) or a keyboard key (14..40); false when unsupported. */
    suspend fun press(id: Int, down: Boolean): Boolean
    /** Turn a knob/encoder by [clicks] detents; false when unsupported. */
    suspend fun turn(encoder: Int, clicks: Int): Boolean
    suspend fun close() {}
}

/**
 * Physical FM-1 backend: sends raw MIDI messages over [link] to a unit running x0x firmware.
 *
 * What x0x actually accepts on USB-MIDI IN (verified in the firmware, `engine.c: midi_in`):
 * - 0xF8 clock, 0xFA start, 0xFB continue, 0xFC stop — real-time messages;
 * - 0x90/0x80 notes on the part's channel: 909 = ch 10 (GM drum notes), 808 = ch 11,
 *   303A = ch 2, 303B = ch 3, BREAK = ch 4 (slices 36..43).
 * Everything else (CC, program change, SysEx) is either ignored or belongs to the update loader,
 * so face buttons and encoders cannot be driven. This backend therefore:
 * - plays keyboard keys 14..40 as MIDI notes 53..79 (F3..G5) on the 303A channel;
 * - maps the PLAY button (id 12) to MIDI Start/Stop (0xFA/0xFC), tracking its own playing flag;
 * - reports every other face button and every encoder turn as unsupported (returns false).
 */
class PhysicalFm1Transport(
    private val link: MidiByteLink,
    /** 0-based MIDI channel that receives the keyboard notes; 1 = ch 2, x0x's default for 303A. */
    private val channel: Int = 1,
    /** Velocity for note-on. */
    private val velocity: Int = 100,
) : Fm1Transport {
    override val target: Fm1Target get() = Fm1Target.PHYSICAL
    override val capabilities: Fm1Capabilities = Fm1Capabilities(
        buttons = false, encoders = false, keys = true, notes = true, transport = true, menuGuard = false,
    )

    /** Last transport state this backend set with 0xFA/0xFC. */
    var playing: Boolean = false
        private set

    override suspend fun press(id: Int, down: Boolean): Boolean {
        when {
            id in 14..40 -> {
                val note = TutorNote.LOWEST_MIDI + (id - 14)
                val status = (if (down) 0x90 else 0x80) or (channel and 0x0F)
                link.send(byteArrayOf(status.toByte(), note.toByte(), (if (down) velocity else 0).toByte()))
                return true
            }
            id == PLAY_BUTTON -> {
                // Only act on the press edge; the release is the second half of the same gesture.
                if (down) {
                    playing = !playing
                    link.send(byteArrayOf((if (playing) 0xFA else 0xFC).toByte()))
                }
                return true
            }
            else -> return false
        }
    }

    override suspend fun turn(encoder: Int, clicks: Int): Boolean = false

    companion object {
        const val PLAY_BUTTON = 12
    }
}