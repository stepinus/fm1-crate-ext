package fm1.core

import kotlinx.serialization.Serializable

/**
 * What the assistant knows about the connected FM-1 right now: its identity, firmware and
 * capabilities, plus the last state read from the device (SR text for LOOM-8, mirror input/lights
 * when the firmware answers the fm1-base mirror protocol). Pure data, no Android.
 */
@Serializable
data class DeviceSnapshot(
    val connected: Boolean = false,
    val name: String = "",
    /** `loom8` or `x0x`. */
    val firmware: String = "",
    val version: String = "",
    /** Where the firmware guess came from: `sr`, `usb-name`, `none` or `saved`. */
    val source: String = "",
    val capabilities: Fm1Capabilities? = null,
    val page: String? = null,
    val menu: String? = null,
    val track: String? = null,
    val knobs: List<String> = emptyList(),
    val listRow: String? = null,
    val playing: Boolean? = null,
    val tempo: Int? = null,
    /** Raw screen-reader text last spoken by the unit (LOOM-8 SR SAY). */
    val rawText: String? = null,
    val input: MirrorInput? = null,
    val lights: MirrorFsLights? = null,
    /** True when the LOOM-8 answered LCP HELLO (LOOM-8 Control firmware); false for stock LOOM-8/x0x. */
    val lcp: Boolean = false,
    /** Why the LCP handshake ended so: `ok`, `no_hello_reply`, `send_failed`, `not_loom8` or null if not tried. */
    val lcpReason: String? = null,
    /** Link the unit is attached over: `usb`, `ble` (TransportKind.id) or blank when not connected. */
    val transport: String = "",
    val lastEventAt: Long = 0,
) {
    val isX0x: Boolean get() = firmware == Fm1Firmware.X0X.id
    val isLoom8: Boolean get() = firmware == Fm1Firmware.LOOM8.id
    /** SHRUB MIDI profile is active (explicit selection or a port that names itself SHRUB). */
    val isShrub: Boolean get() = ShrubProfile.isShrub(this)
}

/** One short line in the device event journal (screen text, panel input, connection changes). */
@Serializable
data class AssistantEvent(
    val at: Long = 0,
    /** `screen`, `input`, `ack`, `connection`, ... */
    val kind: String,
    val text: String,
)

/**
 * What one received SysEx frame meant. Only the parts an assistant cares about are filled in;
 * unknown, incomplete or damaged frames parse to null and are ignored.
 */
data class DeviceFrame(
    val srHello: Loom8SrMessage.Hello? = null,
    /** Raw SAY text of this frame. */
    val srSay: String? = null,
    /** Parsed LOOM-8 screen state from the SAY text. */
    val text: Loom8ScreenState? = null,
    /** LC remote acknowledgement op (1 buttons, 2 keys, 3 turn, 4 master). */
    val lcAck: Int? = null,
    val input: MirrorInput? = null,
    val lights: MirrorFsLights? = null,
    /** fm1-base mirror hello (0x50) or Big Screen hello (FS 01 short frame). */
    val mirrorHello: Boolean = false,
    /** Mirror pixel data arrived (the caller may want to refresh its picture). */
    val pixels: Boolean = false,
    val remoteAck: Pair<Int, Boolean>? = null,
    val sound: String? = null,
)

/**
 * Parses one complete USB-MIDI SysEx frame from the FM-1:
 * - LOOM-8 SR HELLO/SAY (via [Loom8SysEx.parseSr] + [Loom8ScreenParser]);
 * - LOOM-8 LC remote acknowledgement `F0 7D 4C 43 op F7`;
 * - fm1-base mirror / Big Screen frames through [ScreenMirrorDecoder] (input 0x53, lights, pixels...).
 * Anything else, including a damaged frame, returns null.
 */
fun parseDeviceFrame(frame: ByteArray, decoder: ScreenMirrorDecoder = ScreenMirrorDecoder()): DeviceFrame? {
    if (frame.size < 4 || (frame[0].toInt() and 0xFF) != 0xF0 || (frame[frame.lastIndex].toInt() and 0xFF) != 0xF7) return null
    Loom8SysEx.parseSr(frame)?.let { msg ->
        return when (msg) {
            is Loom8SrMessage.Hello -> DeviceFrame(srHello = msg)
            is Loom8SrMessage.Say -> {
                val state = runCatching { Loom8ScreenParser.parse(msg.text) }.getOrNull()
                DeviceFrame(srSay = msg.text, text = state)
            }
            // SR WHERE/BYE and other SR commands carry no state.
            is Loom8SrMessage.Other -> null
        }
    }
    val payload = Loom8SysEx.payload(frame) ?: return null
    // LC ack: the same op byte the host sent, with no operands.
    if (payload.size == 4 && payload[0].toInt() == 0x7D && payload[1].toInt() == 0x4C && payload[2].toInt() == 0x43) {
        return DeviceFrame(lcAck = payload[3].toInt() and 0x7F)
    }
    return when (val ev = runCatching { decoder.feed(frame) }.getOrNull()) {
        is ScreenMirrorEvent.Input -> DeviceFrame(input = ev.input)
        is ScreenMirrorEvent.FsLights -> DeviceFrame(lights = ev.lights)
        is ScreenMirrorEvent.BaseHello -> DeviceFrame(mirrorHello = true)
        is ScreenMirrorEvent.RemoteAck -> DeviceFrame(remoteAck = ev.seq to ev.ok)
        is ScreenMirrorEvent.Pixels -> DeviceFrame(pixels = true)
        is ScreenMirrorEvent.Text -> DeviceFrame(srSay = ev.state.raw, text = ev.state)
        is ScreenMirrorEvent.FsHello -> DeviceFrame(mirrorHello = true)
        is ScreenMirrorEvent.FsSound -> DeviceFrame(sound = ev.name)
        ScreenMirrorEvent.Gap -> null
        null -> null
    }
}

/** One raw MIDI note with its velocity, used for [AssistantDevice.midiNote] chords. */
@Serializable
data class MidiNoteSpec(
    val note: Int,
    val velocity: Int = 100,
)

/** Result of one raw MIDI operation (send/set): ok plus a human-readable error when it failed. */
data class DeviceResult(
    val ok: Boolean,
    val error: String? = null,
)

/** One received non-SysEx MIDI message kept for `fm1_midi_listen` (channel messages, real-time, system common). */
@Serializable
data class MidiInMessage(
    /** `note_on`, `note_off`, `cc`, `pitch_bend`, `program`, `channel_pressure`, `poly_pressure`, `clock`, `start`, `continue`, `stop`, `active_sense`, `reset`, `system` or `other`. */
    val kind: String,
    /** Raw bytes as unsigned 0..255. */
    val bytes: List<Int> = emptyList(),
    val channel: Int? = null,
    val data1: Int? = null,
    val data2: Int? = null,
)

const val MIDI_UNAVAILABLE = "raw MIDI недоступен: транспорт не умеет отправлять/принимать MIDI-сообщения (нужен USB-MIDI на FM-1)"

/** Result of one LCP request/response exchange (see [AssistantDevice.lcpCommand]). */
data class LcpCommandResult(
    val ok: Boolean,
    val ack: LcpReply.Ack? = null,
    val timeout: Boolean = false,
    val error: String? = null,
)

const val LCP_UNAVAILABLE = "LCP недоступен: установи/перешей LOOM-8 Control (0.47)"

/** How long the controller waits for the firmware's LCP HELLO_REPLY right after opening the link. */
const val LCP_HELLO_TIMEOUT_MS = 1200L

const val BANK_UNAVAILABLE = "сэмпл-банк недоступен: нужна прошивка LOOM-8 (stock или LOOM-8 Control)"

/** Result of a LOOM-8 backup restore over USB-MIDI (see [AssistantDevice.restoreLoom8]). */
data class RestoreResult(
    val ok: Boolean,
    /** `awaiting_sel` (data sent and checked, user must confirm SEL on the FM-1), `restored`, `invalid`, `timeout`, `error` or `unsupported`. */
    val stage: String = "error",
    /** The FM-1 received and verified the image and now asks RESTORE FROM USB?; the user confirms SEL on the device. */
    val awaitingSel: Boolean = false,
    val timeout: Boolean = false,
    val bytesSent: Int = 0,
    val error: String? = null,
)

const val RESTORE_UNAVAILABLE = "restore .loom8 недоступен: нужен физический FM-1 с LOOM-8 (Control 0.47) по USB-MIDI"
/** Honest answer for `.loom8` restore over Bluetooth MIDI (firmware does not carry it over BLE). */
const val BLE_RESTORE_UNAVAILABLE = "restore .loom8 недоступен по Bluetooth MIDI — подключите FM-1 по USB"
/** Honest answer for sample-bank traffic over Bluetooth MIDI (firmware drops 7D 46 4C on BLE). */
const val BLE_BANK_UNAVAILABLE = "сэмпл-банк недоступен по Bluetooth MIDI — подключите FM-1 по USB"
/** Honest answer when the firmware does not answer AI v1 CAPS (stock LOOM-8 or an older fork). */
const val AI_UNAVAILABLE = "AI v1 недоступен: прошивка не ответила на CAPS (нужен LOOM-8 AI fork v0.8.0+ или загруженный AI-форк .fwsc)"
/** Honest answer for AI v1 over Bluetooth MIDI (the app sends AI v1 only over USB). */
const val BLE_AI_UNAVAILABLE = "AI v1 работает только по USB-MIDI — подключите FM-1 по USB"
/** What the assistant should offer when AI v1 CAPS gets no answer: do not hang, fall back explicitly. */
const val AI_FALLBACK_HINT = "Фолбэк без AI v1: fm1_template_apply (готовый шаблон .loom8, перезапись слота 1) или fm1_midi_loop_play (проиграть луп по raw MIDI, без записи в паттерн) / fm1_midi_record_steps"

/** Result of one sample-bank SysEx request (F0 7D 46 4C cmd ... F7), see [AssistantDevice.bankRequest]. */
data class BankReply(
    val ok: Boolean,
    /** Reply data bytes after the cmd byte, 7-bit decoded. */
    val data: List<Int> = emptyList(),
    val error: String? = null,
    val timeout: Boolean = false,
    /** Last byte of the reply (rc/status) when applicable. */
    val rc: Int? = null,
)

/**
 * The device side of the assistant: everything the Koog tools may do to a physical FM-1.
 *
 * v1 covers LOOM-8 LC/SR and x0x MIDI (buttons, encoders, keys, notes, MASTER, PLAY/STOP, state).
 * Phase 2A adds LOOM-8 Control LCP: [lcpState], [lcpCommand] and [lcpAwait]. The default methods
 * report LCP as unavailable (stock LOOM-8/x0x or a fake without Control), so the phase-1 fakes and
 * implementations stay honest.
 */
interface AssistantDevice {
    /** Link kind of the device right now; BLE gates USB-only operations (restore, sample bank). */
    val kind: TransportKind get() = TransportKind.USB_MIDI
    /** Opens the USB-MIDI link (releasing other owners first), probes the firmware and starts reading. */
    suspend fun connect(): DeviceSnapshot
    /** Releases held controls and closes the link. */
    suspend fun disconnect()
    /** Last known snapshot; cheap, does not do I/O. */
    suspend fun snapshot(): DeviceSnapshot
    /** Returns and clears the pending device events (newest last). */
    suspend fun drainEvents(): List<AssistantEvent>
    suspend fun press(id: Int, down: Boolean): Boolean
    suspend fun turn(encoder: Int, clicks: Int): Boolean
    suspend fun master(value: Int): Boolean
    suspend fun releaseAll()
    suspend fun play(): Boolean
    suspend fun stop(): Boolean
    /** Saves the firmware family for the physical FM-1 and reconnects when a unit is open. */
    suspend fun setFirmware(fw: Fm1Firmware)

    /** Current LCP cache; [LcpState.available] is false unless the unit answered LCP HELLO (Control). */
    suspend fun lcpState(): LcpState = LcpState()

    /**
     * Sends one LCP command with a fresh req id and waits (bounded by [timeoutMs]) for its ACK and
     * any expected follow-up state reply. State frames are merged into [lcpState] by the device.
     * Never sends LCP to a stock/x0x unit: returns a timeout=false error instead.
     */
    suspend fun lcpCommand(
        cmd: Int,
        args: IntArray,
        timeoutMs: Long = 900,
    ): LcpCommandResult = LcpCommandResult(ok = false, error = LCP_UNAVAILABLE)

    /**
     * Polls [lcpState] until [predicate] is true or [timeoutMs] elapses; returns the state when the
     * predicate matched, null on timeout (or when LCP is unavailable).
     */
    suspend fun lcpAwait(timeoutMs: Long, predicate: (LcpState) -> Boolean): LcpState? = null

    /**
     * Sample-bank transport (F0 7D 46 4C): sends one request on the same MIDI link and waits for the
     * reply frame with the same cmd. Available on LOOM-8 (stock and Control); the default reports the
     * bank as unavailable (x0x or a fake without bank).
     */
    suspend fun bankRequest(cmd: Int, args: IntArray, timeoutMs: Long): BankReply =
        BankReply(ok = false, error = BANK_UNAVAILABLE)

    /**
     * Sends one AI v1 SysEx frame (`F0 7D 4C 41 ... F7`) over USB-MIDI and waits for a reply frame
     * with the same request id (`req` byte). The default reports AI as unavailable (stock firmware
     * or a fake without AI); the call is bounded by [timeoutMs] and never hangs the UI.
     */
    suspend fun aiRequest(frame: ByteArray, timeoutMs: Long = 500): AiProtocol.AiReply =
        AiProtocol.AiReply(msg = 0, body = emptyList(), timeout = true, error = AI_UNAVAILABLE)

    /** Marks a bank upload session active; the device suppresses poll traffic and LCP commands meanwhile. */
    suspend fun setBankBusy(busy: Boolean) {}

    /**
     * Enters a bank operation session (info/read/plan/commit), refcounted by the device: while any session is
     * open the controller pauses SR/mirror/keep-alive poll traffic and refuses LCP commands so the shared MIDI
     * link carries only F0 7D 46 4C frames. Always paired with [endBankSession] in finally.
     */
    suspend fun beginBankSession() {}

    /** Leaves a bank operation session (see [beginBankSession]). */
    suspend fun endBankSession() {}

    /** Upload progress hook for the UI (stage, done, total). */
    suspend fun bankProgress(planId: String, stage: String, done: Int, total: Int) {}

    /**
     * Restores one LOOM-8 LM8B v2 backup image over USB-MIDI using the fm1-base backup protocol
     * (host request cmd 0x41, device read requests 0x30, replies 0x30, control addresses OK/ASK/FAIL).
     * The image's CRC-32 is computed here. Returns when the data is verified and the FM-1 shows the
     * RESTORE FROM USB? question ([RestoreResult.awaitingSel], the user confirms SEL on the device),
     * or on error/timeout. The default reports restore as unavailable (fake device, x0x, no transport).
     */
    suspend fun restoreLoom8(data: ByteArray, timeoutMs: Long = 20_000L): RestoreResult =
        RestoreResult(ok = false, stage = "unsupported", error = RESTORE_UNAVAILABLE)

    /**
     * Sends one raw MIDI message over the same USB-MIDI link (channel message, real-time or SysEx).
     * Works on x0x and LOOM-8; refused while a bank session/restore owns the wire or when not
     * connected. The default reports raw MIDI as unavailable (fake device or transport without it).
     */
    suspend fun midiRaw(bytes: ByteArray): DeviceResult = DeviceResult(ok = false, error = MIDI_UNAVAILABLE)

    /**
     * Sends note-on ([on] = true, velocity from each [MidiNoteSpec]) or note-off ([on] = false) for
     * all [notes] on a zero-based MIDI [channel] (0..15) in one block, so a chord sounds together.
     */
    suspend fun midiNote(notes: List<MidiNoteSpec>, channel: Int, on: Boolean): DeviceResult =
        DeviceResult(ok = false, error = MIDI_UNAVAILABLE)

    /** Sends one MIDI Control Change (0xB0 | channel, controller 0..127, value 0..127). */
    suspend fun midiCc(channel: Int, cc: Int, value: Int): DeviceResult =
        DeviceResult(ok = false, error = MIDI_UNAVAILABLE)

    /**
     * Returns and clears the raw MIDI messages received from the device since the last call
     * (channel messages, real-time and system common; SysEx frames go to the normal event path and
     * are not included). Empty when the transport does not deliver raw input.
     */
    suspend fun drainMidiIn(): List<MidiInMessage> = emptyList()
}

/**
 * Wraps any [AssistantDevice] and answers USB-only operations honestly when it is connected over
 * Bluetooth MIDI, BEFORE any frame is sent: `.loom8` restore and the sample bank (7D 46 4C) are
 * not delivered by the firmware over BLE. Everything that does work over BLE (LCP, notes, CC,
 * patterns, buttons, status) is delegated untouched.
 */
class UsbOnlyGuard(private val delegate: AssistantDevice) : AssistantDevice by delegate {
    override val kind: TransportKind get() = delegate.kind

    override suspend fun restoreLoom8(data: ByteArray, timeoutMs: Long): RestoreResult =
        if (TransportLcpProfile.usbOnlyTransport(kind)) RestoreResult(ok = false, stage = "unsupported", error = BLE_RESTORE_UNAVAILABLE)
        else delegate.restoreLoom8(data, timeoutMs)

    override suspend fun bankRequest(cmd: Int, args: IntArray, timeoutMs: Long): BankReply =
        if (TransportLcpProfile.usbOnlyTransport(kind)) BankReply(false, error = BLE_BANK_UNAVAILABLE)
        else delegate.bankRequest(cmd, args, timeoutMs)

    override suspend fun aiRequest(frame: ByteArray, timeoutMs: Long): AiProtocol.AiReply =
        if (TransportLcpProfile.usbOnlyTransport(kind))
            AiProtocol.AiReply(msg = 0, body = emptyList(), timeout = false, error = BLE_AI_UNAVAILABLE)
        else delegate.aiRequest(frame, timeoutMs)
}