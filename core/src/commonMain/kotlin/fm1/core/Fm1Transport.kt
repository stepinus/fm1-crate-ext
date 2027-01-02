package fm1.core

import kotlinx.serialization.Serializable

/**
 * Which FM-1 a tutor step is played on: the built-in emulator or a real unit over USB-MIDI.
 * The chosen target is saved as `tutor_physical` (true = physical).
 */
@Serializable
enum class Fm1Target(val id: String, val title: String) {
    EMULATOR("emulator", "Эмулятор FM-1"),
    PHYSICAL("physical", "Физический FM-1");

    companion object {
        fun parse(raw: String?): Fm1Target =
            entries.firstOrNull { it.id == raw?.trim()?.lowercase() } ?: EMULATOR
    }
}

/** Which firmware family runs on the target: x0x (notes + clock over MIDI) or LOOM-8 (LC remote + SR text). */
@Serializable
/** Firmware family on the FM-1: stock x0x, LOOM-8, or the SHRUB wavetable firmware (MIDI-only profile). */
enum class Fm1Firmware(val id: String, val title: String) {
    X0X("x0x", "x0x"),
    LOOM8("loom8", "LOOM-8"),
    SHRUB("shrub", "SHRUB");

    companion object {
        fun parse(raw: String?): Fm1Firmware {
            val compact = raw?.trim()?.lowercase().orEmpty().replace("-", "").replace(" ", "").replace("_", "")
            return when {
                "loom8" in compact || "fm1loom" in compact || compact == "loom" -> LOOM8
                "shrub" in compact -> SHRUB
                else -> X0X
            }
        }
    }
}

/**
 * What a transport really can do on its target. This is intentionally honest: the x0x firmware on a
 * physical FM-1 is a plain USB-MIDI device that only listens to real-time (clock/start/stop) and
 * notes on each part's MIDI channel; it has no CC, no button or encoder messages and no SysEx
 * command for menu navigation, so [menuGuard] is false there. LOOM-8 v0.46 answers the platform
 * `LC` remote for buttons/keys/encoders/MASTER and speaks its state as text over `SR`.
 */
@Serializable
data class Fm1Capabilities(
    /** Face buttons 0..13 (HOME, EDIT, SEQ, PLAY, ...). */
    val buttons: Boolean,
    /** Encoders/knobs 0..6 (SELECT, ALGO, K1..K4, PRESET). */
    val encoders: Boolean,
    /** Keyboard keys 14..40 (F3..G5: the 27 physical keys). */
    val keys: Boolean,
    /** Pitched notes on the 303 channels (x0x) or the keyboard (LOOM-8). */
    val notes: Boolean,
    /** MIDI Start/Stop for PLAY (0xFA / 0xFC) or the LOOM-8 PLAY button. */
    val transport: Boolean,
    /** The transport can put the device into a known menu on its own. */
    val menuGuard: Boolean,
    /** Firmware family this transport drives. */
    val firmware: Fm1Firmware = Fm1Firmware.X0X,
    /** The target can report its screen state as text (LOOM-8 SR SAY/WHERE). */
    val stateText: Boolean = false,
    /** MASTER can be set remotely (LOOM-8 LC op 4). */
    val master: Boolean = false,
) {
    val all: Boolean get() = buttons && encoders && keys && menuGuard
    /** Alias: the target can report its screen state as text (LOOM-8 SR). */
    val state: Boolean get() = stateText
    val textState: Boolean get() = stateText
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
 * Physical FM-1 backend for LOOM-8 v0.46 official firmware: sends the platform `LC` remote
 * frames (`F0 7D 4C 43 ... F7`) over USB-MIDI, exactly as `base/device/main_fm1.c: remote_frame`
 * expects and `base/tools/fm1_remote.py` drives.
 *
 * The app numbers the controls for its own layout; this backend translates to the firmware's
 * numbering:
 * - face buttons: app OCT-=0..REC=13 -> LC `B_*` bits (FX=0, SEL=1, ENV=2, LFO=3, EDIT=4,
 *   GLO=5, HOME=6, SAVE=7, ARP=8, SEQ=9, PLAY=10, REC=11, OCTDN=12, OCTUP=13);
 * - keyboard keys: app id 14..40 -> LC key bit id-14 (key 0 = F3);
 * - encoders: app SELECT=0, ALGO=1, K1..K4=2..5, PRESET=6 -> LC role SELECT=0, ALGO=1,
 *   PRESET=2, K1..K4=3..6.
 *
 * `LC` carries complete held masks (not press/release edges), so the transport keeps the held
 * button/key masks and sends the updated mask on every press and release; releasing the last
 * button therefore sends mask 0.
 */
class Loom8Fm1Transport(private val link: MidiByteLink) : Fm1Transport {
    /** Convenience for an already open USB-MIDI link. */
    constructor(openLink: SysexLink) : this(MidiByteLink { bytes -> openLink.send(bytes) })

    override val target: Fm1Target get() = Fm1Target.PHYSICAL
    override val capabilities: Fm1Capabilities = Fm1Capabilities(
        buttons = true, encoders = true, keys = true, notes = true, transport = true, menuGuard = true,
        firmware = Fm1Firmware.LOOM8, stateText = true, master = true,
    )

    private var buttonsHeld: Int = 0
    private var keysHeld: Int = 0

    val heldButtons: Int get() = buttonsHeld
    val heldKeys: Int get() = keysHeld

    override suspend fun press(id: Int, down: Boolean): Boolean {
        when {
            id in 0..13 -> {
                val bit = 1 shl buttonBit(id)
                buttonsHeld = if (down) buttonsHeld or bit else buttonsHeld and bit.inv()
                link.send(Loom8SysEx.lcButtons(buttonsHeld))
                return true
            }
            id in 14..40 -> {
                val bit = 1 shl (id - 14)
                keysHeld = if (down) keysHeld or bit else keysHeld and bit.inv()
                link.send(Loom8SysEx.lcKeys(keysHeld))
                return true
            }
            else -> return false
        }
    }

    override suspend fun turn(encoder: Int, clicks: Int): Boolean {
        val role = encoderRole(encoder) ?: return false
        if (clicks == 0) return true
        var left = clicks
        while (left != 0) {
            val step = left.coerceIn(-63, 63)
            link.send(Loom8SysEx.lcTurn(role, step))
            left -= step
        }
        return true
    }

    /** Sets MASTER (0..4096); 4097+ hands it back to the physical pot. */
    suspend fun master(value: Int): Boolean {
        link.send(Loom8SysEx.lcMaster(if (value < 0) 4097 else value))
        return true
    }

    /** Releases every remote button and key, and gives MASTER back to the pot. */
    suspend fun releaseAll() {
        buttonsHeld = 0
        keysHeld = 0
        link.send(Loom8SysEx.lcButtons(0))
        link.send(Loom8SysEx.lcKeys(0))
        link.send(Loom8SysEx.lcMaster(4097))
    }

    companion object {
        /** App button id -> LC B_* bit (see TutorPipeline.BUTTON_IDS). */
        private val BUTTON_BITS = intArrayOf(
            12, // 0 OCT-  -> B_OCTDN
            13, // 1 OCT+  -> B_OCTUP
            0,  // 2 FX
            1,  // 3 SCL   -> B_SEL
            2,  // 4 ENV
            3,  // 5 LFO
            4,  // 6 EDIT
            5,  // 7 GLO
            6,  // 8 HOME
            7,  // 9 SAVE
            8,  // 10 ARP
            9,  // 11 SEQ
            10, // 12 PLAY
            11, // 13 REC
        )

        /** App encoder id -> LC EN_* role. */
        private val ENCODER_ROLES = intArrayOf(
            0, // 0 SELECT -> EN_SELECT
            1, // 1 ALGO   -> EN_ALGO
            3, // 2 K1     -> EN_K1
            4, // 3 K2     -> EN_K2
            5, // 4 K3     -> EN_K3
            6, // 5 K4     -> EN_K4
            2, // 6 PRESET -> EN_PRESET
        )

        fun buttonBit(buttonId: Int): Int = BUTTON_BITS.getOrNull(buttonId) ?: error("button $buttonId")
        fun encoderRole(encoderId: Int): Int? = ENCODER_ROLES.getOrNull(encoderId)
    }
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