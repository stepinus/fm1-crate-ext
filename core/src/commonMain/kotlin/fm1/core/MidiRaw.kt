package fm1.core

/**
 * Raw MIDI message streams (USB-MIDI without SysEx framing): channel messages (notes, CC, pitch
 * bend, program change), system common and real-time bytes next to SysEx frames.
 *
 * [MidiStreamParser] is the single demultiplexer both transports use (Android `MidiTransport`,
 * web `WebMidi`): it splits the byte stream the device sends into complete messages so SysEx frames
 * keep reaching LCP/SR/mirror/restore unchanged while notes/CC/clock are delivered separately.
 */
sealed interface MidiMessage {
    val bytes: ByteArray

    /** Complete SysEx frame including F0 and F7. */
    class SysEx(override val bytes: ByteArray) : MidiMessage

    /** Channel message: status 0x80..0xEF plus its data bytes (3 bytes for notes/CC/pitch bend, 2 for program/channel pressure). */
    class Channel(override val bytes: ByteArray) : MidiMessage

    /** System common message (F1..F6) including its data bytes. */
    class System(override val bytes: ByteArray) : MidiMessage

    /** Single-byte real-time message (F8..FF: clock, start, stop, active sensing...). */
    class Realtime(val status: Int) : MidiMessage {
        override val bytes: ByteArray get() = byteArrayOf(status.toByte())
    }
}

/**
 * Splits a raw MIDI byte stream into complete messages. Real-time bytes (0xF8..0xFF) may interleave
 * any other message and are emitted immediately without disturbing the parser; a SysEx frame runs
 * from 0xF0 to 0xF7 (other status bytes abort it); channel/system-common messages are collected by
 * their data length and emitted once complete. Stray data bytes outside a message are ignored.
 *
 * Not thread-safe: feed it from the single MIDI receive callback.
 */
class MidiStreamParser {
    private var buf = ByteArray(256)
    private var len = 0
    private var inSysex = false
    private var status = -1
    private var need = 0
    private val data = IntArray(2)
    private var have = 0

    /** Feeds [count] bytes starting at [offset] and returns every message completed by them, in order. */
    fun feed(bytes: ByteArray, offset: Int = 0, count: Int = bytes.size - offset): List<MidiMessage> {
        val out = ArrayList<MidiMessage>()
        for (i in offset until offset + count) {
            val b = bytes[i].toInt() and 0xFF
            // Real-time may appear between any two bytes, including inside SysEx: never changes state.
            if (b >= 0xF8) { out += MidiMessage.Realtime(b); continue }
            if (inSysex) {
                if (b == 0xF7) {
                    push(b)
                    out += MidiMessage.SysEx(take())
                    inSysex = false
                } else if (b >= 0x80) {
                    inSysex = false // another status aborts the incomplete SysEx
                    startStatus(b, out)
                } else {
                    push(b)
                }
                continue
            }
            when {
                b == 0xF0 -> {
                    len = 0
                    push(b)
                    inSysex = true
                }
                b == 0xF7 -> {} // stray EOX: ignore
                b >= 0x80 -> startStatus(b, out)
                status >= 0 -> {
                    data[have++] = b
                    if (have == need) {
                        val m = ByteArray(1 + need)
                        m[0] = status.toByte()
                        for (k in 0 until need) m[1 + k] = data[k].toByte()
                        out += if (status < 0xF0) MidiMessage.Channel(m) else MidiMessage.System(m)
                        status = -1
                        have = 0
                    }
                }
                else -> {} // stray data byte
            }
        }
        return out
    }

    private fun startStatus(b: Int, out: MutableList<MidiMessage>) {
        status = -1
        have = 0
        when {
            b < 0xF0 -> {
                // Channel message: C/D have one data byte, the rest two.
                need = if ((b and 0xF0) == 0xC0 || (b and 0xF0) == 0xD0) 1 else 2
                status = b
            }
            b == 0xF1 || b == 0xF3 -> { status = b; need = 1 }
            b == 0xF2 -> { status = b; need = 2 }
            b == 0xF6 -> out += MidiMessage.System(byteArrayOf(b.toByte())) // tune request: no data
            else -> {} // F4/F5 undefined: ignore
        }
    }

    private fun push(b: Int) {
        if (len == buf.size) buf = buf.copyOf(buf.size * 2)
        buf[len++] = b.toByte()
    }

    private fun take(): ByteArray = buf.copyOf(len)
}

/** Byte builders and human-readable labels for raw MIDI messages. */
object MidiRaw {
    /** Event kinds used by [MidiInMessage.kind]. */
    const val KIND_NOTE_ON = "note_on"
    const val KIND_NOTE_OFF = "note_off"
    const val KIND_CC = "cc"
    const val KIND_PITCH_BEND = "pitch_bend"
    const val KIND_PROGRAM = "program"
    const val KIND_CHANNEL_PRESSURE = "channel_pressure"
    const val KIND_POLY_PRESSURE = "poly_pressure"
    const val KIND_CLOCK = "clock"
    const val KIND_START = "start"
    const val KIND_CONTINUE = "continue"
    const val KIND_STOP = "stop"
    const val KIND_ACTIVE_SENSE = "active_sense"
    const val KIND_RESET = "reset"
    const val KIND_SYSTEM = "system"
    const val KIND_OTHER = "other"

    fun noteOn(channel: Int, note: Int, velocity: Int): ByteArray =
        byteArrayOf((0x90 or (channel and 0x0F)).toByte(), (note and 0x7F).toByte(), (velocity and 0x7F).toByte())

    fun noteOff(channel: Int, note: Int, velocity: Int = 0): ByteArray =
        byteArrayOf((0x80 or (channel and 0x0F)).toByte(), (note and 0x7F).toByte(), (velocity and 0x7F).toByte())

    fun cc(channel: Int, controller: Int, value: Int): ByteArray =
        byteArrayOf((0xB0 or (channel and 0x0F)).toByte(), (controller and 0x7F).toByte(), (value and 0x7F).toByte())

    /** All notes of a chord in one byte block: note-ons, or note-offs with velocity 0. */
    fun chord(notes: List<MidiNoteSpec>, channel: Int, on: Boolean): ByteArray {
        val out = ByteArray(notes.size * 3)
        for ((i, n) in notes.withIndex()) {
            val b = if (on) noteOn(channel, n.note, n.velocity) else noteOff(channel, n.note)
            out[i * 3] = b[0]; out[i * 3 + 1] = b[1]; out[i * 3 + 2] = b[2]
        }
        return out
    }

    /** Describes one received raw MIDI message for the assistant; null for empty input. */
    fun describe(bytes: ByteArray): MidiInMessage? {
        if (bytes.isEmpty()) return null
        val list = bytes.map { it.toInt() and 0xFF }
        val st = list[0]
        val d1 = list.getOrNull(1)
        val d2 = list.getOrNull(2)
        if (st >= 0xF8) {
            val kind = when (st) {
                0xF8 -> KIND_CLOCK
                0xF9 -> KIND_OTHER // tick
                0xFA -> KIND_START
                0xFB -> KIND_CONTINUE
                0xFC -> KIND_STOP
                0xFE -> KIND_ACTIVE_SENSE
                0xFF -> KIND_RESET
                else -> KIND_OTHER
            }
            return MidiInMessage(kind = kind, bytes = list, channel = null, data1 = d1, data2 = d2)
        }
        if (st >= 0xF0) return MidiInMessage(kind = KIND_SYSTEM, bytes = list, channel = null, data1 = d1, data2 = d2)
        val ch = st and 0x0F
        return when (st and 0xF0) {
            0x80 -> MidiInMessage(KIND_NOTE_OFF, list, ch, d1, d2)
            0x90 -> MidiInMessage(if ((d2 ?: 0) == 0) KIND_NOTE_OFF else KIND_NOTE_ON, list, ch, d1, d2)
            0xA0 -> MidiInMessage(KIND_POLY_PRESSURE, list, ch, d1, d2)
            0xB0 -> MidiInMessage(KIND_CC, list, ch, d1, d2)
            0xC0 -> MidiInMessage(KIND_PROGRAM, list, ch, d1, d2)
            0xD0 -> MidiInMessage(KIND_CHANNEL_PRESSURE, list, ch, d1, d2)
            0xE0 -> MidiInMessage(KIND_PITCH_BEND, list, ch, d1, d2)
            else -> MidiInMessage(KIND_OTHER, list, ch, d1, d2)
        }
    }
}