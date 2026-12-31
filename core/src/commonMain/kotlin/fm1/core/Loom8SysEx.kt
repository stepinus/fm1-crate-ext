package fm1.core

/**
 * LOOM-8 (fm1-base) USB-MIDI SysEx wire helpers.
 *
 * Two protocols, both 7-bit data:
 * - `LC` remote control (`F0 7D 4C 43 op ... F7`), decoded by `base/device/main_fm1.c:
 *   remote_frame()` and driven by `base/tools/fm1_remote.py`:
 *   - op 1 `b0 b1`     buttons held (B_FX=0, B_SEL=1, B_ENV=2, B_LFO=3, B_EDIT=4, B_GLO=5,
 *                      B_HOME=6, B_SAVE=7, B_ARP=8, B_SEQ=9, B_PLAY=10, B_REC=11,
 *                      B_OCTDN=12, B_OCTUP=13)
 *   - op 2 `k0..k3`    keys held (27 bits; bit k = key k, key 0 = F3)
 *   - op 3 `role delta` encoder turn (EN_SELECT=0, EN_ALGO=1, EN_PRESET=2, EN_K1..K4=3..6;
 *                      delta byte = detents + 64, so -63..+63)
 *   - op 4 `lo hi`     MASTER 0..4096, or >=4097 to hand it back to the pot
 *   The same frame is acknowledged as `F0 7D 4C 43 op F7`.
 * - `SR` screen reader (`F0 7D 53 52 cmd ... F7`, `base/device/announce.c`):
 *   - host -> device: 1 HELLO ver, 2 BYE, 3 WHERE
 *   - device -> host: 1 HELLO ver, name, 0, words link; 16 SAY flags, text
 */
object Loom8SysEx {
    val LC = intArrayOf(0x7D, 0x4C, 0x43)
    val SR = intArrayOf(0x7D, 0x53, 0x52)

    const val LC_BUTTONS = 1
    const val LC_KEYS = 2
    const val LC_TURN = 3
    const val LC_MASTER = 4

    const val SR_HELLO = 1
    const val SR_BYE = 2
    const val SR_WHERE = 3
    const val SR_SAY = 16

    /** SAY flags: 1 cuts off what is being said, 2 is a warning/error not cut off by what follows. */
    const val SR_FLAG_NOW = 1
    const val SR_FLAG_KEEP = 2

    private fun frame(header: IntArray, vararg body: Int): ByteArray {
        val out = ByteArray(header.size + 2 + body.size)
        out[0] = 0xF0.toByte()
        for (i in header.indices) out[1 + i] = header[i].toByte()
        for (i in body.indices) out[1 + header.size + i] = (body[i] and 0x7F).toByte()
        out[out.lastIndex] = 0xF7.toByte()
        return out
    }

    /** LC op 1: the complete buttons-held mask (send the new mask on both press and release; 0 releases all). */
    fun lcButtons(mask: Int): ByteArray = frame(LC, LC_BUTTONS, mask and 0x7F, (mask shr 7) and 0x7F)

    /** LC op 2: the complete 27-key held mask (low seven bits a byte, low byte first). */
    fun lcKeys(mask: Int): ByteArray = frame(
        LC, LC_KEYS,
        mask and 0x7F, (mask shr 7) and 0x7F, (mask shr 14) and 0x7F, (mask shr 21) and 0x7F,
    )

    /** LC op 3: one encoder turn of `delta` detents (-63..+63), encoded as `delta + 64`. */
    fun lcTurn(role: Int, delta: Int): ByteArray {
        require(role in 0..6) { "LOOM-8 encoder role $role" }
        require(delta in -63..63) { "LOOM-8 turn delta $delta" }
        return frame(LC, LC_TURN, role, delta + 64)
    }

    /** LC op 4: MASTER position 0..4096, or >=4097 to give it back to the physical pot. */
    fun lcMaster(value: Int): ByteArray {
        val v = value.coerceAtLeast(0)
        return frame(LC, LC_MASTER, v and 0x7F, (v shr 7) and 0x7F)
    }

    /** SR HELLO: start listening (the device answers HELLO and speaks the whole current screen). */
    fun srHello(version: Int = 1): ByteArray = frame(SR, SR_HELLO, version)

    fun srBye(): ByteArray = frame(SR, SR_BYE)

    fun srWhere(): ByteArray = frame(SR, SR_WHERE)

    /** Strips F0/F7 and returns the 7-bit payload, or null when the frame is not a complete SysEx. */
    fun payload(frame: ByteArray): ByteArray? {
        if (frame.size < 6 || (frame[0].toInt() and 0xFF) != 0xF0 || (frame.last().toInt() and 0xFF) != 0xF7) return null
        return frame.copyOfRange(1, frame.size - 1)
    }

    /** Parses a complete SR SysEx frame (with F0/F7) or its payload; null when it is not an SR frame. */
    fun parseSr(frame: ByteArray): Loom8SrMessage? {
        val p = if (((frame.firstOrNull()?.toInt() ?: 0) and 0xFF) == 0xF0) payload(frame) ?: return null else frame
        if (p.size < 4 || p[0].toInt() != 0x7D || p[1].toInt() != 0x53 || p[2].toInt() != 0x52) return null
        val cmd = p[3].toInt() and 0xFF
        return when (cmd) {
            SR_HELLO -> {
                if (p.size < 6) return Loom8SrMessage.Hello(0, "", "")
                val ver = p[4].toInt() and 0xFF
                val text = (5 until p.size).map { (p[it].toInt() and 0xFF).toChar() }.joinToString("")
                val nul = text.indexOf('\u0000')
                val name = if (nul >= 0) text.substring(0, nul) else text
                val words = if (nul >= 0) text.substring(nul + 1) else ""
                Loom8SrMessage.Hello(ver, name, words)
            }
            SR_SAY -> {
                if (p.size < 5) return Loom8SrMessage.Say("", 0)
                val flags = p[4].toInt() and 0xFF
                val text = (5 until p.size).joinToString("") { ((p[it].toInt() and 0xFF).toChar()).toString() }
                Loom8SrMessage.Say(text, flags)
            }
            else -> Loom8SrMessage.Other(cmd)
        }
    }
}

sealed interface Loom8SrMessage {
    data class Hello(val version: Int, val name: String, val wordsUrl: String) : Loom8SrMessage
    data class Say(val text: String, val flags: Int) : Loom8SrMessage {
        val cutsOff: Boolean get() = flags and Loom8SysEx.SR_FLAG_NOW != 0
        val warning: Boolean get() = flags and Loom8SysEx.SR_FLAG_KEEP != 0
    }
    data class Other(val cmd: Int) : Loom8SrMessage
}

/**
 * The textual state LOOM-8 speaks over SR (SAY): the current page/menu, track, knob values,
 * list row and play/tempo state. Parsed tolerantly from the human text, never for control logic.
 */
data class Loom8ScreenState(
    val raw: String,
    val page: String? = null,
    val menu: String? = null,
    val pageIndex: Int? = null,
    val pageCount: Int? = null,
    val track: String? = null,
    val knobs: List<String> = emptyList(),
    val listRow: String? = null,
    val playing: Boolean? = null,
    val tempo: Int? = null,
)

/** Maps the LOOM-8 manual page names to the canonical tutor menus. */
object Loom8Pages {
    /** Longest names first so "Master Filter" wins over "Master". */
    val PAGE_NAMES: List<String> = listOf(
        "Master Filter", "Master Out", "Master EQ", "Master FX",
        "Amp Env", "Filter Env", "Mod Env 1", "Mod Env 2", "Kit Filter",
        "Insert 1", "Insert 2", "Players 2", "Players 3", "Osc 2", "LFO 2",
        "Arrange", "Song", "Steps", "Feel", "Euclid", "Engine", "Notes", "Output",
        "Sends", "Throws", "Players", "LFO", "Weave", "Mix", "Setup", "Status", "Hold",
        "Envelope", "Filter", "Sub", "Mod", "Voices", "Debug", "Lanes", "Effects",
        "Sound", "Key", "Loop", "Levels", "Ops", "Grain", "Exciter", "Morph", "Slices",
    )

    fun menuFor(page: String?): String? {
        val p = page?.trim()?.lowercase() ?: return null
        return when (p) {
            "arrange" -> "HOME"
            "song" -> "SONG"
            "steps", "feel", "euclid", "bar" -> "SEQ"
            "engine", "notes", "output", "sound", "key", "loop", "levels", "ops", "grain", "exciter", "morph", "slices", "sub", "osc 2" -> "EDIT"
            "amp env", "filter", "filter env", "mod env 1", "mod env 2", "envelope", "kit filter" -> "ENV"
            "lfo", "lfo 2" -> "LFO"
            "insert 1", "insert 2", "sends", "throws", "effects" -> "FX"
            "players", "players 2", "players 3", "hold", "weave" -> "ARP"
            "mix", "master eq", "master fx", "master filter", "master out", "setup", "status", "voices", "debug", "lanes", "mod" -> "GLO"
            else -> null
        }
    }
}

/** Reads LOOM-8's text state over an open USB-MIDI link using SR HELLO + WHERE. */
class Loom8ScreenReader(private val link: SysexLink) {
    /** Sends HELLO/WHERE and returns the parsed SAY text; null when the device said nothing in time. */
    suspend fun screen(timeoutMs: Long = 600): Loom8ScreenState? {
        link.send(Loom8SysEx.srHello())
        link.send(Loom8SysEx.srWhere())
        val said = ArrayList<String>()
        for (i in 0 until 16) {
            val frame = link.receive(if (said.isEmpty()) timeoutMs else 120) ?: break
            when (val msg = Loom8SysEx.parseSr(frame)) {
                is Loom8SrMessage.Say -> said += msg.text
                is Loom8SrMessage.Hello -> {}
                else -> {}
            }
        }
        if (said.isEmpty()) return null
        return Loom8ScreenParser.parse(said.joinToString(" "))
    }
}

/** Tolerant parser for LOOM-8's SAY text. */
object Loom8ScreenParser {
    private val pageRegex = Regex("(?i)\\b(" + Loom8Pages.PAGE_NAMES.joinToString("|") { Regex.escape(it) } + ")\\b")
    private val pageOfRegex = Regex("(?i)\\bpage\\s+(\\d+)\\s+of\\s+(\\d+)")
    private val trackRegex = Regex("\\b(T[1-8]|COND|THROW|WEAVE|FX\\s*[12]|MOD)\\b")
    private val tempoRegex = Regex("(?i)\\btempo\\s+(\\d+)")

    fun parse(text: String): Loom8ScreenState {
        val raw = text.trim()
        val pageMatch = pageRegex.find(raw)
        val page = pageMatch?.groupValues?.get(1)?.takeIf { it.isNotBlank() }
        val of = pageOfRegex.find(raw)
        val pageIndex = of?.groupValues?.get(1)?.toIntOrNull()
        val pageCount = of?.groupValues?.get(2)?.toIntOrNull()
        val track = trackRegex.find(raw)?.groupValues?.get(1)?.replace(Regex("\\s+"), " ")
        val knobs = parseKnobs(raw)
        val listRow = if (Regex("(?i)\\blist\\b").containsMatchIn(raw)) raw.take(160) else null
        val playing = when {
            Regex("(?i)\\bstopped\\b").containsMatchIn(raw) -> false
            Regex("(?i)\\bplaying\\b").containsMatchIn(raw) -> true
            else -> null
        }
        val tempo = tempoRegex.find(raw)?.groupValues?.get(1)?.toIntOrNull()
        return Loom8ScreenState(
            raw = raw, page = page, menu = Loom8Pages.menuFor(page),
            pageIndex = pageIndex, pageCount = pageCount, track = track,
            knobs = knobs, listRow = listRow, playing = playing, tempo = tempo,
        )
    }

    private fun parseKnobs(raw: String): List<String> {
        val colon = raw.indexOf(':')
        if (colon < 0 || colon == raw.lastIndex) return emptyList()
        var body = raw.substring(colon + 1).trim()
        val stop = body.indexOf(". ")
        if (stop >= 0) body = body.substring(0, stop)
        body = body.trimEnd('.')
        return body.split(Regex(",\\s*")).map { it.trim() }.filter { it.isNotEmpty() }
    }
}