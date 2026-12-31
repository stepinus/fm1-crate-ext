package fm1.core

import kotlinx.serialization.Serializable

/** What a screen protocol the FM-1 spoke can be. */
enum class MirrorProtocol { FM1_BASE, BIG_SCREEN, SR_TEXT }

/**
 * Screen streaming over USB-MIDI: the two pixel protocols of the FM-1 and the pieces they share.
 *
 * - **fm1-base mirror** (`mirror = true`, `FM1B_MIRROR=1`; `base/device/mirror.c`): frames in the update
 *   SysEx framing `F0 pack7(00 59 cmd len24 body ~sum8) F7` (see [Frame]). Host asks with cmd `0x50`
 *   (0 off, 1 on / keep-alive, 2 refresh); the device answers `0x50` hello (version, on, w-1, h-1),
 *   `0x51` rect (x, y, w, h, seq + RGB565 RLE), `0x52` fill (x, y, w, h, seq, colour hi lo),
 *   `0x53` input report (buttons, keys, encoder detents, MASTER, lit and dim lights) and `0x54` remote ack.
 * - **Big Screen FS v1**: `F0 7D 46 53 <op> ... F7`, 7-bit payload: `01` row (y, x as 7-bit words, then
 *   4-byte runs: count, colour in three 7-bit groups), `00` keep-alive / hello-off, `02` sound name,
 *   `05` lights. Host hello: `F0 7D 46 53 01 F7` (full) / `00` (keep-alive).
 * - **SR text** (`F0 7D 53 52`, [Loom8SysEx]): the only screen channel of the official LOOM-8 v0.46
 *   release (its mirror is off); x0x and stock firmware have neither.
 */
object ScreenMirror {
    const val W = 240
    const val H = 240

    const val FM1_REQ = 0x50
    const val FM1_RECT = 0x51
    const val FM1_FILL = 0x52
    const val FM1_INPUT = 0x53
    const val FM1_REMOTE = 0x54

    const val FM1_OP_OFF = 0
    const val FM1_OP_ON = 1
    const val FM1_OP_REFRESH = 2

    const val FS_OP_ROW = 0x01
    const val FS_OP_SOUND = 0x02
    const val FS_OP_LIGHTS = 0x05

    /** The 8-to-7 bit packing both SysEx framings use (LSB first). */
    fun pack7(data: ByteArray): ByteArray = SevenBit.pack(data)

    fun unpack7(data: ByteArray): ByteArray = SevenBit.unpack(data)

    /** One fm1-base frame: `F0 pack7(00 59 cmd len24 body ~sum8) F7`. */
    fun fm1Frame(cmd: Int, body: ByteArray): ByteArray = Frame(cmd, body).encode()

    /** fm1-base mirror request: 0 off, 1 on/keep-alive, 2 refresh (whole screen again). */
    fun fm1Request(op: Int): ByteArray = fm1Frame(FM1_REQ, byteArrayOf(op.toByte()))

    fun fm1Off(): ByteArray = fm1Request(FM1_OP_OFF)
    fun fm1KeepAlive(): ByteArray = fm1Request(FM1_OP_ON)
    fun fm1Refresh(): ByteArray = fm1Request(FM1_OP_REFRESH)

    /** Big Screen FS v1 host hello: `full` asks for the whole screen, else it is a keep-alive. */
    fun fsHello(full: Boolean): ByteArray =
        byteArrayOf(0xF0.toByte(), 0x7D, 0x46, 0x53, if (full) 1 else 0, 0xF7.toByte())

    fun fsKeepAlive(): ByteArray = fsHello(false)

    /** True when the frame is a complete Big Screen FS message (F0 7D 46 53 ... F7, all 7-bit). */
    fun isFsFrame(frame: ByteArray): Boolean {
        if (frame.size < 6 || frame[0] != 0xF0.toByte() || frame[frame.lastIndex] != 0xF7.toByte()) return false
        if (frame[1].toInt() != 0x7D || frame[2].toInt() != 0x46 || frame[3].toInt() != 0x53) return false
        for (i in 4 until frame.lastIndex) if (frame[i].toInt() and 0x80 != 0) return false
        return true
    }

    /** Packs an RGB565 colour into ARGB with bit replication (as the LCD shows it). */
    fun argb565(c: Int): Int {
        val r = (c shr 11) and 31
        val g = (c shr 5) and 63
        val b = c and 31
        return (0xFF shl 24) or (((r shl 3) or (r shr 2)) shl 16) or (((g shl 2) or (g shr 4)) shl 8) or ((b shl 3) or (b shr 2))
    }

    /** The RLE colour cache index, as `MR_HASH(c)` in `device/mirror.c`: (c * 40503) >> 10 & 63 (32-bit). */
    fun hash565(c: Int): Int = ((c * 40503) ushr 10) and 63

    val BUTTON_NAMES = listOf("FX", "SEL", "ENV", "LFO", "EDIT", "GLO", "HOME", "SAVE", "ARP", "SEQ", "PLAY", "REC", "OCT-", "OCT+")
    val ENCODER_NAMES = listOf("SELECT", "ALGO", "PRESET", "K1", "K2", "K3", "K4")

    fun buttonNames(mask: Int): List<String> = BUTTON_NAMES.filterIndexed { i, _ -> mask and (1 shl i) != 0 }
}

/** One 240 x 240 RGB565 framebuffer decoded from either pixel protocol. */
class MirrorFramebuffer {
    /** Pixels as RGB565 (0xRRRRRGGGGGGBBBBB), row-major. */
    val pixels = ShortArray(ScreenMirror.W * ScreenMirror.H)
    private val scratch = ShortArray(ScreenMirror.W * ScreenMirror.H)
    private var initial = true
    private var changed = false

    /** Bumped whenever the picture changed (a new frame of any size). 0 means nothing decoded yet. */
    var revision: Long = 0L
        private set

    /** Current picture as ARGB ints, for drawing. */
    fun argb(): IntArray = IntArray(pixels.size) { ScreenMirror.argb565(pixels[it].toInt() and 0xFFFF) }

    fun rgb565(x: Int, y: Int): Int = pixels[y * ScreenMirror.W + x].toInt() and 0xFFFF

    private fun commit(x: Int, y: Int, w: Int, h: Int) {
        var src = 0
        for (row in 0 until h) {
            var dst = (y + row) * ScreenMirror.W + x
            for (i in 0 until w) {
                if (pixels[dst] != scratch[src]) { pixels[dst] = scratch[src]; changed = true }
                dst++
                src++
            }
        }
        if (changed || initial) { revision++; initial = false; changed = false }
    }

    /** Decodes a `0x51` rect body (x, y, w, h, seq, then the RGB565 RLE). Validates the whole rect first. */
    fun rect(body: ByteArray): Boolean {
        if (body.size < 6) return false
        val x = body[0].toInt() and 0xFF
        val y = body[1].toInt() and 0xFF
        val w = body[2].toInt() and 0xFF
        val h = body[3].toInt() and 0xFF
        if (w == 0 || h == 0 || x + w > ScreenMirror.W || y + h > ScreenMirror.H) return false
        val total = w * h
        val cache = IntArray(64)
        var color = 0
        var i = 5
        var n = 0
        while (i < body.size) {
            val op = body[i++].toInt() and 0xFF
            val count: Int
            when {
                op < 0x80 -> count = op + 1
                op < 0xC0 -> {
                    color = cache[op and 63]
                    count = 1
                }
                else -> {
                    if (i + 1 >= body.size) return false
                    color = ((body[i++].toInt() and 0xFF) shl 8) or (body[i++].toInt() and 0xFF)
                    cache[ScreenMirror.hash565(color)] = color
                    count = (op and 63) + 1
                }
            }
            if (n + count > total) return false
            scratch.fill(color.toShort(), n, n + count)
            n += count
        }
        if (n != total) return false
        commit(x, y, w, h)
        return true
    }

    /** Decodes a `0x52` fill body (x, y, w, h, seq, colour high byte first). */
    fun fill(body: ByteArray): Boolean {
        if (body.size < 7) return false
        val x = body[0].toInt() and 0xFF
        val y = body[1].toInt() and 0xFF
        val w = body[2].toInt() and 0xFF
        val h = body[3].toInt() and 0xFF
        if (w == 0 || h == 0 || x + w > ScreenMirror.W || y + h > ScreenMirror.H) return false
        val color = ((body[5].toInt() and 0xFF) shl 8) or (body[6].toInt() and 0xFF)
        val c = color.toShort()
        for (row in 0 until h) pixels.fill(c, (y + row) * ScreenMirror.W + x, (y + row) * ScreenMirror.W + x + w)
        revision++
        return true
    }

    /** Decodes one Big Screen FS v1 row message (F0 7D 46 53 01 ... F7). Validates before writing. */
    fun fsRow(message: ByteArray): Boolean {
        if (message.size < 14 || (message.size - 10) % 4 != 0) return false
        val y = word7(message, 5)
        val x = word7(message, 7)
        if (y >= ScreenMirror.H || x >= ScreenMirror.W) return false
        var n = 0
        var i = 9
        while (i < message.lastIndex) {
            if (i + 3 > message.lastIndex) return false
            val count = message[i].toInt() and 0xFF
            val hi = message[i + 3].toInt() and 0xFF
            if (count == 0 || x + n + count > ScreenMirror.W || hi > 3) return false
            val color = (word7(message, i + 1) or (hi shl 14)) and 0xFFFF
            scratch.fill(color.toShort(), n, n + count)
            n += count
            i += 4
        }
        if (n == 0) return false
        commit(x, y, n, 1)
        return true
    }

    private fun word7(b: ByteArray, at: Int): Int = (b[at].toInt() and 0x7F) or ((b[at + 1].toInt() and 0x7F) shl 7)
}

/** An fm1-base `0x53` input report: what the panel holds, turns and lights. */
@Serializable
data class MirrorInput(
    val buttons: Int,
    val keys: Int,
    val encoders: List<Int>,
    val master: Int,
    val litButtons: Int,
    val litKeys: Int,
    val dimButtons: Int = 0,
    val dimKeys: Int = 0,
) {
    val litButtonNames: List<String> get() = ScreenMirror.buttonNames(litButtons)

    companion object {
        /** Body of `0x53`: 21 bytes (version 2-3) or 27 bytes (version 4+, with dim lights). */
        fun parse(body: ByteArray): MirrorInput? {
            if (body.size != 21 && body.size != 27) return null
            val buttons = u16(body, 0)
            val keys = u32(body, 2)
            val encoders = (0 until 7).map { body[6 + it].toByte().toInt() }
            val master = u16(body, 13)
            val litButtons = u16(body, 15)
            val litKeys = u32(body, 17)
            val dimButtons = if (body.size == 27) u16(body, 21) else 0
            val dimKeys = if (body.size == 27) u32(body, 23) else 0
            return MirrorInput(buttons, keys, encoders, master, litButtons, litKeys, dimButtons, dimKeys)
        }

        private fun u16(b: ByteArray, at: Int) = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)
        private fun u32(b: ByteArray, at: Int) = u16(b, at) or (u16(b, at + 2) shl 16)
    }
}

/** Big Screen FS v1 `05` lights report. */
@Serializable
data class MirrorFsLights(
    val litKeys: Set<Int>,
    val litButtons: Set<Int>,
    val dimKeys: Set<Int> = emptySet(),
    val dimButtons: Set<Int> = emptySet(),
)

/** What one received SysEx message meant, if anything. */
sealed interface ScreenMirrorEvent {
    data class BaseHello(val version: Int, val on: Boolean, val width: Int, val height: Int) : ScreenMirrorEvent
    data class Pixels(val revision: Long) : ScreenMirrorEvent
    data class Input(val input: MirrorInput) : ScreenMirrorEvent
    data object Gap : ScreenMirrorEvent
    data class RemoteAck(val seq: Int, val op: Int, val ok: Boolean) : ScreenMirrorEvent
    data object FsHello : ScreenMirrorEvent
    data class FsSound(val name: String) : ScreenMirrorEvent
    data class FsLights(val lights: MirrorFsLights) : ScreenMirrorEvent
    data class Text(val state: Loom8ScreenState) : ScreenMirrorEvent
}

/** Feeds complete F0..F7 messages from one FM-1 into a framebuffer and the latest panel state. */
class ScreenMirrorDecoder {
    val framebuffer = MirrorFramebuffer()
    var protocol: MirrorProtocol? = null
        private set
    var hello: ScreenMirrorEvent.BaseHello? = null
        private set
    var input: MirrorInput? = null
        private set
    var fsSound: String? = null
        private set
    var fsLights: MirrorFsLights? = null
        private set
    var text: Loom8ScreenState? = null
        private set

    var rects = 0; private set
    var fills = 0; private set
    var inputs = 0; private set
    var gaps = 0; private set
    var badFrames = 0; private set
    var textMessages = 0; private set
    /** A frame was lost or damaged: the viewer should ask for a full refresh. */
    var needsRefresh = false
        private set

    private var expectedSeq: Int? = null

    /** Clears [needsRefresh] after the caller asked for a refresh. */
    fun consumeRefresh() { needsRefresh = false }

    /** Decodes one complete SysEx message; null when it is not a screen message. */
    fun feed(frame: ByteArray): ScreenMirrorEvent? {
        if (ScreenMirror.isFsFrame(frame)) return feedFs(frame)
        Loom8SysEx.parseSr(frame)?.let { return feedSr(it) }
        val f = runCatching { Frame.decode(frame) }.getOrNull() ?: return null
        if (f.cmd !in ScreenMirror.FM1_REQ..ScreenMirror.FM1_REMOTE) return null
        return feedBase(f)
    }

    private var turn = StringBuilder()

    /** Starts a fresh SAY turn (before asking WHERE): the next SAY texts are parsed together. */
    fun beginTextTurn() { turn = StringBuilder() }

    private fun feedSr(msg: Loom8SrMessage): ScreenMirrorEvent? {
        return when (msg) {
            is Loom8SrMessage.Say -> {
                if (protocol == null) protocol = MirrorProtocol.SR_TEXT
                textMessages++
                turn.append(msg.text)
                val s = Loom8ScreenParser.parse(turn.toString())
                if (turn.length > 2000) turn = StringBuilder(turn.toString().takeLast(1200))
                text = s
                ScreenMirrorEvent.Text(s)
            }
            else -> null
        }
    }

    private fun feedBase(f: Frame): ScreenMirrorEvent? {
        if (protocol == null) protocol = MirrorProtocol.FM1_BASE
        val body = f.body
        return when (f.cmd) {
            ScreenMirror.FM1_REQ -> {
                if (body.size != 4) return null
                val h = ScreenMirrorEvent.BaseHello(
                    version = body[0].toInt() and 0xFF,
                    on = body[1].toInt() != 0,
                    width = (body[2].toInt() and 0xFF) + 1,
                    height = (body[3].toInt() and 0xFF) + 1,
                )
                hello = h
                h
            }
            ScreenMirror.FM1_RECT -> {
                if (!framebuffer.rect(body)) { badFrames++; markGap(); return null }
                rects++
                sequence(body[4].toInt() and 0xFF)
                ScreenMirrorEvent.Pixels(framebuffer.revision)
            }
            ScreenMirror.FM1_FILL -> {
                if (!framebuffer.fill(body)) { badFrames++; markGap(); return null }
                fills++
                sequence(body[4].toInt() and 0xFF)
                ScreenMirrorEvent.Pixels(framebuffer.revision)
            }
            ScreenMirror.FM1_INPUT -> {
                val i = MirrorInput.parse(body) ?: run { badFrames++; return null }
                input = i
                inputs++
                return ScreenMirrorEvent.Input(i)
            }
            ScreenMirror.FM1_REMOTE -> {
                if (body.size != 3) return null
                ScreenMirrorEvent.RemoteAck(body[0].toInt() and 0xFF, body[1].toInt() and 0xFF, body[2].toInt() == 1)
            }
            else -> null
        }
    }

    private fun sequence(seq: Int) {
        val e = expectedSeq
        if (e != null && e != seq) markGap()
        expectedSeq = (seq + 1) and 0xFF
    }

    private fun markGap() {
        gaps++
        needsRefresh = true
    }

    private fun feedFs(m: ByteArray): ScreenMirrorEvent? {
        if (protocol == null) protocol = MirrorProtocol.BIG_SCREEN
        val op = m[4].toInt() and 0xFF
        return when (op) {
            0x00 -> null                                   // keep-alive / hello-off
            ScreenMirror.FS_OP_ROW -> {
                if (m.size == 6) return ScreenMirrorEvent.FsHello   // host hello echoed
                if (!framebuffer.fsRow(m)) { badFrames++; needsRefresh = true; return null }
                rects++
                ScreenMirrorEvent.Pixels(framebuffer.revision)
            }
            ScreenMirror.FS_OP_SOUND -> {
                val name = (5 until m.lastIndex).map { (m[it].toInt() and 0x7F).toChar() }.joinToString("").trim()
                fsSound = name
                ScreenMirrorEvent.FsSound(name)
            }
            ScreenMirror.FS_OP_LIGHTS -> {
                val lights = parseFsLights(m) ?: run { badFrames++; return null }
                fsLights = lights
                ScreenMirrorEvent.FsLights(lights)
            }
            else -> null
        }
    }

    /** Big Screen FS v1 `05` lights: lit keys (bytes 5-8) + lit buttons (9-12); size 18 adds dim at 11 / 15. */
    private fun parseFsLights(m: ByteArray): MirrorFsLights? {
        if (m.size != 12 && m.size != 18) return null
        fun mask(offset: Int): Set<Int> = buildSet {
            for (i in 0..26) if (m[offset + i / 7].toInt() and (1 shl (i % 7)) != 0) add(i)   // keys
            for (i in 0..13) if (m[offset + 4 + i / 7].toInt() and (1 shl (i % 7)) != 0) add(-1 - i) // buttons
        }
        fun keys(s: Set<Int>) = s.filter { it >= 0 }.toSet()
        fun buttons(s: Set<Int>) = s.filter { it < 0 }.map { -1 - it }.toSet()
        val lit = mask(5)
        val dim = if (m.size == 18) mask(11) else emptySet()
        return MirrorFsLights(keys(lit), buttons(lit), keys(dim), buttons(dim))
    }
}