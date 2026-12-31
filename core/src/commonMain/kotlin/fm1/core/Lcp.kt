package fm1.core

/**
 * LOOM Control Protocol (LCP v1) — framing, constants, command builders and reply parsing.
 *
 * Wire framing (7-bit payload): `F0 7D 4C 50 01 <msg> <payload...> F7`.
 * Controller -> FM-1 commands are `0x01..0x3F`; FM-1 -> Controller replies/state are `0x40..0x7F`.
 * Commands carry `req` right after the command id; the firmware's ACK/replies echo `req`.
 * HELLO_REPLY / ACK / STATE_BOUNDARY start with `req`; state messages `0x43..0x53` (except meters,
 * drum hits and playhead) carry a leading `rev` byte.
 *
 * Source of truth: `app/controller.h` / `app/controller.c` (loom-control @50992e4) and
 * fm1-loom-full-control-research.md. Only commands that exist there are encoded; 0x05/0x06/0x12
 * and SONG_STATE are deliberately absent (unsupported by the firmware in this fork).
 */
object Lcp {
    const val VER = 0x01
    val HEADER = intArrayOf(0xF0, 0x7D, 0x4C, 0x50, 0x01)

    // Capability bits
    const val CAP_STATE = 1 shl 0
    const val CAP_METERS = 1 shl 1
    const val CAP_DRUM_HITS = 1 shl 2
    const val CAP_AUTO_SNAP = 1 shl 3
    const val CAP_PATSONG = 1 shl 4
    const val CAP_SHIFT_PRM = 1 shl 5
    const val CAP_PRESETCAT = 1 shl 6
    const val CAP_MENU = 1 shl 7
    const val CAP_MIRROR = 1 shl 8
    const val CAP_ALL = 0x1FF
    const val DEFAULT_CAPS = 0x9F // STATE|METERS|DRUM_HITS|AUTO_SNAP|PATSONG|MENU
    /**
     * Caps advertised by LOOM-8 Control: official lc-0.46 and lc-0.47 answer 0x9F (no CAP_MIRROR);
     * the mirror-enabled fork build (fm1-mirror-ble-047) additionally sets CAP_MIRROR -> 0x19F.
     */
    const val CAPS_046 = 0x9F
    const val CAPS_047 = 0x19F

    // Controller -> firmware commands
    const val CMD_HELLO = 0x01
    const val CMD_GET_STATE = 0x02
    const val CMD_SELECT_TRACK = 0x03
    const val CMD_PRESET_STEP = 0x04
    const val CMD_PARAM_DELTA = 0x07
    const val CMD_PARAM_SET = 0x08
    const val CMD_SCENE_SELECT = 0x09
    const val CMD_SCENE_CREATE = 0x0A
    const val CMD_SCENE_PAGE = 0x0B
    const val CMD_TRANSPORT_SET = 0x0C
    const val CMD_RECORD_SET = 0x0D
    const val CMD_PANIC = 0x0E
    const val CMD_TEMPO_SET = 0x0F
    const val CMD_MUTE_SET = 0x10
    const val CMD_PATTERN_SELECT = 0x11
    const val CMD_BYE = 0x13
    const val CMD_DRUM_STEPS_GET = 0x14
    const val CMD_DRUM_STEP_TOGGLE = 0x15
    const val CMD_SCENE_CLEAR = 0x16
    const val CMD_PATTERN_CLEAR = 0x17
    const val CMD_UI_NAV = 0x18
    const val CMD_PATTERN_CLONE = 0x19
    const val CMD_TRACK_STEPS_GET = 0x1A
    const val CMD_STEP_PAD = 0x1B
    const val CMD_BRAIN_KEY = 0x1C
    const val CMD_CLIP_PASTE = 0x1D
    const val CMD_PATTERN_LEN = 0x1E
    const val CMD_MENU_ROW = 0x1F

    // Firmware -> controller replies / state
    const val MSG_HELLO_REPLY = 0x40
    const val MSG_ACK = 0x41
    const val MSG_STATE_BOUNDARY = 0x42
    const val MSG_TRACK_SELECTED = 0x43
    const val MSG_TRACK_INFO = 0x44
    const val MSG_PARAM_DESC = 0x45
    const val MSG_PARAM_STATE = 0x46
    const val MSG_SCENE_MASK = 0x47
    const val MSG_SCENE_STATE = 0x48
    const val MSG_TRANSPORT_STATE = 0x49
    const val MSG_MUTE_STATE = 0x4A
    const val MSG_TRACK_METERS = 0x4B
    const val MSG_DRUM_HITS = 0x4C
    const val MSG_PATTERN_STATE = 0x4E
    const val MSG_DRUM_STEPS = 0x50
    const val MSG_PLAYHEAD = 0x51
    const val MSG_TRACK_STEPS = 0x52
    const val MSG_AUX_PATTERN_STATE = 0x53
    const val MSG_MENU = 0x54
    const val MSG_MENU_ROW = 0x55
    const val MSG_MENU_OPTS = 0x56

    // ACK status codes
    const val ERR_OK = 0
    const val ERR_RANGE = 1
    const val ERR_UNSUP = 2
    const val ERR_STATE = 3
    const val ERR_EMPTY = 4
    const val ERR_FORMAT = 5
    const val ERR_KIND = 6
    const val ERR_PART = 7

    fun errName(status: Int): String = when (status) {
        ERR_OK -> "OK"
        ERR_RANGE -> "RANGE"
        ERR_UNSUP -> "UNSUP"
        ERR_STATE -> "STATE"
        ERR_EMPTY -> "EMPTY"
        ERR_FORMAT -> "FORMAT"
        ERR_KIND -> "KIND"
        ERR_PART -> "PART"
        else -> "ERR_$status"
    }

    // Clip paste kinds
    const val CLIP_PATTERN = 0
    const val CLIP_BAR = 1
    const val CLIP_SCENE = 2

    // MENU flags
    const val MF_OPEN = 1 shl 0
    const val MF_ASK = 1 shl 1
    const val MF_FILES = 1 shl 2

    // MENU_ROW types
    const val MR_NOTE = 0
    const val MR_HEAD = 1
    const val MR_ACTION = 2
    const val MR_MENU = 3
    const val MR_VALUE = 4
    const val MR_CHOICE = 5
    const val MR_OFF = 1 shl 3
    const val MR_OPENS = 1 shl 4
    const val MR_LIST = 1 shl 5
    const val MR_AMOUNT = 1 shl 6
    const val MR_SWITCH = MR_LIST or MR_AMOUNT

    // Logical parameter ids
    const val P_MASTER = 0
    const val P_SELECT = 1
    const val P_PRESETS = 2
    const val P_ALGO = 3
    const val P_K1 = 4
    const val P_K2 = 5
    const val P_K3 = 6
    const val P_K4 = 7
    const val P_ENGINE = 8
    const val NPARAM = 8

    // Parameter descriptor flags
    const val PF_AVAIL = 1 shl 0
    const val PF_REL_ONLY = 1 shl 1
    const val PF_BIPOLAR = 1 shl 2
    const val PF_LIVE = 1 shl 3
    const val PF_PAGES = 1 shl 4
    const val PF_LIST = 1 shl 5
    const val PF_GLOBAL = 1 shl 6

    // Preset kinds
    const val PK_UNKNOWN = 0
    const val PK_FACTORY = 1
    const val PK_USER = 2
    const val PK_FKIT = 3
    const val PK_UKIT = 4
    const val PK_EDITED = 1 shl 3

    const val NONE_7 = 0x7F
    const val NONE_14 = 0x3FFF

    // UI_NAV ops
    const val NAV_SEL = 0
    const val NAV_NEXT = 1
    const val NAV_PREV = 2
    const val NAV_HOME = 3
    const val NAV_GLO = 4
    const val NAV_ARP = 5
    const val NAV_EDIT = 6
    const val NAV_SEQ = 7
    const val NAV_REC_ON = 8
    const val NAV_REC_OFF = 9
    const val NAV_MV_L = 10
    const val NAV_MV_R = 11
    const val NAV_ENG_PLUS = 12
    const val NAV_ENG_MINUS = 13
    const val NAV_GLO_MIX = 14
    const val NAV_FX_SENDS = 15
    const val NAV_ENV = 16
    const val NAV_LFO = 17
    const val NAV_UNDO = 18

    // Wire page ids (TRACK_SELECTED.r2_page)
    const val PAGE_ARRANGE = 0
    const val PAGE_SONG = 1

    const val MAX_U14 = 0x3FFF
    const val MAX_U16 = 0xFFFF

    fun p16(v: Int): IntArray = intArrayOf(v and 0x7F, (v shr 7) and 0x7F, (v shr 14) and 0x03)
    fun p14(v: Int): IntArray = intArrayOf(v and 0x7F, (v shr 7) and 0x7F)
    fun signed7(v: Int): Int = v and 0x7F
    fun signed7Decode(v: Int): Int = if (v in 0..63) v else if (v in 64..127) v - 128 else v
    fun clamp14(v: Int): Int = v.coerceIn(0, MAX_U14)

    fun u14(b: List<Int>, pos: Int): Int = (b[pos] and 0x7F) or ((b[pos + 1] and 0x7F) shl 7)
    fun u16(b: List<Int>, pos: Int): Int = u14(b, pos) or ((b[pos + 2] and 0x03) shl 14)

    /**
     * Encodes one controller -> firmware request frame: `F0 7D 4C 50 01 <cmd> <req> <args...> F7`.
     * Args must already be 7-bit bytes (use [p14] for 14-bit values).
     */
    fun encode(cmd: Int, req: Int, args: IntArray = IntArray(0)): ByteArray {
        val out = ByteArray(8 + args.size)
        out[0] = 0xF0.toByte()
        out[1] = 0x7D
        out[2] = 0x4C
        out[3] = 0x50
        out[4] = VER.toByte()
        out[5] = (cmd and 0x7F).toByte()
        out[6] = (req and 0x7F).toByte()
        for (i in args.indices) out[7 + i] = (args[i] and 0x7F).toByte()
        out[7 + args.size] = 0xF7.toByte()
        return out
    }

    /** True when [frame] is a well-formed LCP frame in either direction (`F0 7D 4C 50 01 <msg> ... F7`). */
    fun isLcpFrame(frame: ByteArray): Boolean {
        if (frame.size < 8) return false
        if ((frame[0].toInt() and 0xFF) != 0xF0 || (frame[frame.size - 1].toInt() and 0xFF) != 0xF7) return false
        for (i in 0 until 4) if ((frame[1 + i].toInt() and 0xFF) != HEADER[i + 1]) return false
        val msg = frame[5].toInt() and 0xFF
        return (frame[4].toInt() and 0xFF) == VER && msg in 0x01..0x7F
    }

    /** Parses an LCP reply frame; null when it is not an LCP reply frame at all. */
    fun parse(frame: ByteArray): LcpReply? {
        if (frame.size < 8) return null
        if ((frame[0].toInt() and 0xFF) != 0xF0 || (frame[frame.size - 1].toInt() and 0xFF) != 0xF7) return null
        if ((frame[1].toInt() and 0xFF) != 0x7D || (frame[2].toInt() and 0xFF) != 0x4C || (frame[3].toInt() and 0xFF) != 0x50) return null
        if ((frame[4].toInt() and 0xFF) != VER) return null
        val msg = frame[5].toInt() and 0xFF
        if (msg < 0x40) return null
        val body = ArrayList<Int>(frame.size - 7)
        for (i in 6 until frame.size - 1) body += frame[i].toInt() and 0xFF
        return parseBody(msg, body)
    }

    /** Parses a reply from its message id and payload bytes (excluding F0/header/F7). */
    fun parseBody(msg: Int, b: List<Int>): LcpReply {
        fun need(n: Int): Boolean = b.size >= n
        return when (msg) {
            MSG_HELLO_REPLY -> {
                if (!need(12)) return LcpReply.Unknown(msg, null, b)
                LcpReply.HelloReply(
                    req = b[0], ver = b[1], fwMajor = b[2], fwMinor = b[3],
                    caps = b[4] or (b[5] shl 7), ntrk = b[6], nscene = b[7], kit0 = b[8],
                    projGen = b[9], projSlot = b[10], rev = b[11],
                )
            }
            MSG_ACK -> {
                if (!need(4)) return LcpReply.Unknown(msg, null, b)
                LcpReply.Ack(req = b[0], cmd = b[1], status = b[2], rev = b[3])
            }
            MSG_STATE_BOUNDARY -> {
                if (!need(5)) return LcpReply.Unknown(msg, null, b)
                LcpReply.Boundary(kind = b[0], req = b[1], gen = b[2], slot = b[3], rev = b[4])
            }
            MSG_TRACK_SELECTED -> {
                if (!need(5)) return LcpReply.Unknown(msg, null, b)
                LcpReply.TrackSelected(b[0], b[1], b[2], b[3], b[4])
            }
            MSG_TRACK_INFO -> {
                if (!need(13)) return LcpReply.Unknown(msg, null, b)
                val (name, used) = decodeString(b, 12, 40)
                val kitPos = 12 + used
                val kit0 = if (kitPos < b.size) b[kitPos] else NONE_7
                LcpReply.TrackInfo(
                    rev = b[0], trk = b[1], ch = b[2], midiOut = b[3], eng = b[4], kslot = b[5],
                    r = b[6], g = b[7], bl = b[8], pkind = b[9], name = name, kit0 = kit0,
                )
            }
            MSG_PARAM_DESC -> {
                if (!need(11)) return LcpReply.Unknown(msg, null, b)
                val rev = b[0]; val trk = b[1]; val pid = b[2]; val flags = b[3]
                val lo = u14(b, 4); val hi = u14(b, 6); val valRaw = u14(b, 8)
                val (name, n1) = decodeString(b, 10, 40)
                val tpos = 10 + n1
                val (txt, _) = if (tpos < b.size) decodeString(b, tpos, 60) else "" to 0
                LcpReply.ParamDesc(rev, trk, pid, flags, lo, hi, valRaw, name, txt)
            }
            MSG_PARAM_STATE -> {
                if (!need(9)) return LcpReply.Unknown(msg, null, b)
                val rev = b[0]; val trk = b[1]; val pid = b[2]; val flags = b[3]
                val valRaw = u14(b, 4); val live = u14(b, 6)
                val (txt, _) = if (8 < b.size) decodeString(b, 8, 60) else "" to 0
                LcpReply.ParamState(rev, trk, pid, flags, valRaw, live, txt)
            }
            MSG_SCENE_MASK -> {
                if (!need(6)) return LcpReply.Unknown(msg, null, b)
                var m = 0L
                for (i in 0 until 5) m = m or ((b[1 + i].toLong() and 0x7F) shl (7 * i))
                LcpReply.SceneMask(rev = b[0], mask = m.toInt())
            }
            MSG_SCENE_STATE -> {
                if (!need(6)) return LcpReply.Unknown(msg, null, b)
                LcpReply.SceneState(b[0], b[1], b[2], b[3], b[4], b[5])
            }
            MSG_TRANSPORT_STATE -> {
                if (!need(9)) return LcpReply.Unknown(msg, null, b)
                LcpReply.TransportState(b[0], b[1], b[2], b[3], b[4], b[5], b[6], u14(b, 7))
            }
            MSG_MUTE_STATE -> {
                if (!need(12)) return LcpReply.Unknown(msg, null, b)
                val note = u14(b, 1) and 0x7FF
                val solo = u14(b, 3)
                val mix = IntArray(8) { i -> (b[5 + i / 3] shr ((i % 3) * 2)) and 3 }
                val km = u14(b, 8) and 0x7FF
                val kx = u14(b, 10) and 0x7FF
                LcpReply.MuteState(b[0], note, solo, mix.toList(), km, kx)
            }
            MSG_TRACK_METERS -> {
                if (!need(9)) return LcpReply.Unknown(msg, null, b)
                LcpReply.TrackMeters(b[0], b.subList(1, 9))
            }
            MSG_DRUM_HITS -> {
                if (!need(3)) return LcpReply.Unknown(msg, null, b)
                LcpReply.DrumHits(b[0], u14(b, 1) and 0x7FF)
            }
            MSG_PATTERN_STATE -> {
                if (!need(27)) return LcpReply.Unknown(msg, null, b)
                var used = 0L
                for (i in 0 until 10) {
                    val byte = b[17 + i]
                    for (bit in 0 until 7) {
                        val idx = i * 7 + bit
                        if (idx < 64 && (byte shr bit) and 1 == 1) used = used or (1L shl idx)
                    }
                }
                LcpReply.PatternState(b[0], b.subList(1, 9), b.subList(9, 17), used)
            }
            MSG_DRUM_STEPS -> {
                if (!need(6)) return LcpReply.Unknown(msg, null, b)
                val rev = b[0]; val trk = b[1]; val sound = b[2]; val page = b[3]; val len = u14(b, 4)
                val masksStart = 6
                val count = if (sound == NONE_7) 11 else 1
                if (b.size < masksStart + count * 3) return LcpReply.Unknown(msg, rev, b)
                val masks = LinkedHashMap<Int, Int>()
                for (i in 0 until count) {
                    val s = if (sound == NONE_7) i else sound
                    masks[s] = u16(b, masksStart + i * 3)
                }
                LcpReply.DrumSteps(rev, trk, sound, page, len, masks)
            }
            MSG_PLAYHEAD -> {
                if (!need(3)) return LcpReply.Unknown(msg, null, b)
                LcpReply.Playhead(b[0], u14(b, 1))
            }
            MSG_TRACK_STEPS -> {
                // controller.c ctl_send_track_steps: rev, trk, page, p14(len), p16(step), p16(tail), p16(held)
                // = 13 body bytes + rev; each mask is a single 16-bit value (p14 + 2 top bits).
                if (!need(14)) return LcpReply.Unknown(msg, null, b)
                val rev = b[0]; val trk = b[1]; val page = b[2]; val len = u14(b, 3)
                val step = u16(b, 5); val tail = u16(b, 8); val held = u16(b, 11)
                LcpReply.TrackSteps(rev, trk, page, len, step, tail, held)
            }
            MSG_AUX_PATTERN_STATE -> {
                if (!need(14)) return LcpReply.Unknown(msg, null, b)
                var used = 0L
                for (i in 0 until 5) {
                    val byte = b[9 + i]
                    for (bit in 0 until 7) {
                        val idx = i * 7 + bit
                        if (idx < 32 && (byte shr bit) and 1 == 1) used = used or (1L shl idx)
                    }
                }
                LcpReply.AuxPatternState(b[0], b.subList(1, 5), b.subList(5, 9), used)
            }
            MSG_MENU -> {
                if (!need(10)) return LcpReply.Unknown(msg, null, b)
                val (title, _) = decodeString(b, 9, 60)
                LcpReply.Menu(
                    flags = b[0], gen = b[1], depth = b[2], n = b[3], sel = b[4],
                    first = u14(b, 5), total = u14(b, 7), title = title,
                )
            }
            MSG_MENU_ROW -> {
                if (!need(4)) return LcpReply.Unknown(msg, null, b)
                val gen = b[0]; val row = b[1]; val type = b[2]
                val (name, n1) = decodeString(b, 3, 60)
                val vpos = 3 + n1
                if (vpos >= b.size) return LcpReply.Unknown(msg, null, b)
                val (value, _) = decodeString(b, vpos, 40)
                LcpReply.MenuRow(gen, row, type, name, value)
            }
            MSG_MENU_OPTS -> {
                if (!need(6)) return LcpReply.Unknown(msg, null, b)
                val gen = b[0]; val row = b[1]; val n = b[2]; val cur = b[3]; val from = b[4]; val count = b[5]
                var pos = 6
                val names = ArrayList<String>()
                for (i in 0 until count) {
                    if (pos >= b.size) break
                    val (s, used) = decodeString(b, pos, 60)
                    names += s
                    pos += used
                }
                var hi: Int? = null
                var valCur: Int? = null
                if (n == 0 && b.size - pos >= 4) {
                    hi = u14(b, pos)
                    valCur = u14(b, pos + 2)
                }
                @Suppress("UNCHECKED_CAST")
                LcpReply.MenuOpts(gen, row, n, cur, from, count, names, n == 0, hi, valCur)
            }
            else -> LcpReply.Unknown(msg, null, b)
        }
    }

    /** Decodes `<len><chars>` at [pos]; returns the text and bytes consumed. Stops at length/end. */
    fun decodeString(b: List<Int>, pos: Int, maxLen: Int = 60): Pair<String, Int> {
        if (pos >= b.size) return "" to 0
        val len = b[pos].coerceIn(0, maxLen)
        val end = minOf(b.size, pos + 1 + len)
        val sb = StringBuilder()
        for (i in pos + 1 until end) {
            val c = b[i] and 0x7F
            sb.append(if (c >= 0x20 && c < 0x7F) c.toChar() else ' ')
        }
        return sb.toString() to (1 + (end - pos - 1))
    }
}

/** Decoded LCP reply. [Lcp.parse] turns a wire frame into one of these. */
sealed class LcpReply {
    abstract val msg: Int

    data class HelloReply(
        val req: Int, val ver: Int, val fwMajor: Int, val fwMinor: Int, val caps: Int,
        val ntrk: Int, val nscene: Int, val kit0: Int, val projGen: Int, val projSlot: Int, val rev: Int,
    ) : LcpReply() { override val msg: Int get() = Lcp.MSG_HELLO_REPLY }

    data class Ack(val req: Int, val cmd: Int, val status: Int, val rev: Int) : LcpReply() {
        override val msg: Int get() = Lcp.MSG_ACK
    }

    data class Boundary(val kind: Int, val req: Int, val gen: Int, val slot: Int, val rev: Int) : LcpReply() {
        override val msg: Int get() = Lcp.MSG_STATE_BOUNDARY
    }

    data class TrackSelected(val rev: Int, val uiTrk: Int, val instTrk: Int, val dsound: Int, val r2Page: Int) : LcpReply() {
        override val msg: Int get() = Lcp.MSG_TRACK_SELECTED
    }

    data class TrackInfo(
        val rev: Int, val trk: Int, val ch: Int, val midiOut: Int, val eng: Int, val kslot: Int,
        val r: Int, val g: Int, val bl: Int, val pkind: Int, val name: String, val kit0: Int,
    ) : LcpReply() { override val msg: Int get() = Lcp.MSG_TRACK_INFO }

    data class ParamDesc(
        val rev: Int, val trk: Int, val pid: Int, val flags: Int, val lo: Int, val hi: Int,
        val valRaw: Int, val name: String, val txt: String,
    ) : LcpReply() { override val msg: Int get() = Lcp.MSG_PARAM_DESC }

    data class ParamState(
        val rev: Int, val trk: Int, val pid: Int, val flags: Int, val valRaw: Int, val live: Int, val txt: String,
    ) : LcpReply() { override val msg: Int get() = Lcp.MSG_PARAM_STATE }

    data class SceneMask(val rev: Int, val mask: Int) : LcpReply() {
        override val msg: Int get() = Lcp.MSG_SCENE_MASK
    }

    data class SceneState(val rev: Int, val active: Int, val cued: Int, val policy: Int, val page: Int, val theme: Int) : LcpReply() {
        override val msg: Int get() = Lcp.MSG_SCENE_STATE
    }

    data class TransportState(
        val rev: Int, val play: Int, val rec: Int, val rmode: Int, val cin: Int, val clk: Int,
        val songOn: Int, val bpmX10: Int,
    ) : LcpReply() { override val msg: Int get() = Lcp.MSG_TRANSPORT_STATE }

    data class MuteState(
        val rev: Int, val noteMask: Int, val solo: Int, val mix: List<Int>, val kitNoteMask: Int, val kitKeyMask: Int,
    ) : LcpReply() { override val msg: Int get() = Lcp.MSG_MUTE_STATE }

    data class TrackMeters(val seq: Int, val peaks: List<Int>) : LcpReply() {
        override val msg: Int get() = Lcp.MSG_TRACK_METERS
    }

    data class DrumHits(val trk: Int, val mask: Int) : LcpReply() {
        override val msg: Int get() = Lcp.MSG_DRUM_HITS
    }

    data class PatternState(val rev: Int, val pat: List<Int>, val cued: List<Int>, val usedMask: Long) : LcpReply() {
        override val msg: Int get() = Lcp.MSG_PATTERN_STATE
    }

    data class DrumSteps(
        val rev: Int, val trk: Int, val sound: Int, val page: Int, val len: Int, val masks: Map<Int, Int>,
    ) : LcpReply() { override val msg: Int get() = Lcp.MSG_DRUM_STEPS }

    data class Playhead(val trk: Int, val ph: Int) : LcpReply() {
        override val msg: Int get() = Lcp.MSG_PLAYHEAD
        val stopped: Boolean get() = trk == Lcp.NONE_7 && ph == Lcp.NONE_14
    }

    data class TrackSteps(
        val rev: Int, val trk: Int, val page: Int, val len: Int,
        val step: Int, val tail: Int, val held: Int,
    ) : LcpReply() { override val msg: Int get() = Lcp.MSG_TRACK_STEPS }

    data class AuxPatternState(val rev: Int, val pat: List<Int>, val cued: List<Int>, val usedMask: Long) : LcpReply() {
        override val msg: Int get() = Lcp.MSG_AUX_PATTERN_STATE
    }

    data class Menu(
        val flags: Int, val gen: Int, val depth: Int, val n: Int, val sel: Int,
        val first: Int, val total: Int, val title: String,
    ) : LcpReply() {
        override val msg: Int get() = Lcp.MSG_MENU
        val open: Boolean get() = flags and Lcp.MF_OPEN != 0
        val ask: Boolean get() = flags and Lcp.MF_ASK != 0
        val files: Boolean get() = flags and Lcp.MF_FILES != 0
    }

    data class MenuRow(val gen: Int, val row: Int, val type: Int, val name: String, val value: String) : LcpReply() {
        override val msg: Int get() = Lcp.MSG_MENU_ROW
        val kind: Int get() = type and 0x07
        val off: Boolean get() = type and Lcp.MR_OFF != 0
        val opens: Boolean get() = type and Lcp.MR_OPENS != 0
        val list: Boolean get() = type and Lcp.MR_LIST != 0
        val amount: Boolean get() = type and Lcp.MR_AMOUNT != 0
    }

    data class MenuOpts(
        val gen: Int, val row: Int, val n: Int, val cur: Int, val from: Int, val count: Int,
        val names: List<String>, val amount: Boolean, val hi: Int?, val valCur: Int?,
    ) : LcpReply() {
        override val msg: Int get() = Lcp.MSG_MENU_OPTS
        val complete: Boolean
            get() = if (amount) names.size >= 2 && hi != null else n > 0 && names.size >= n
    }

    data class Unknown(val type: Int, val rev: Int?, val payload: List<Int>) : LcpReply() {
        override val msg: Int get() = type
    }
}