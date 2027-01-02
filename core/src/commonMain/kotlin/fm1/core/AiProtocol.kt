package fm1.core

/**
 * LOOM-8 AI v1 wire protocol (stage 5): `F0 7D 4C 41 01 <msg/op> <req> [body...] F7`.
 *
 * Requests: 0x01 CAPS, 0x02 APPEND (chunked), 0x03 UNDO LAST, 0x04 TRACK INFO, 0x05 GET PHRASE (chunked).
 * Replies:  0x41 CAPS, 0x42 APPEND, 0x43 UNDO, 0x44 TRACK INFO, 0x45 PHRASE, 0x7F ERROR.
 * Spec: docs/ai-protocol-v1.md.
 */
object AiProtocol {
    const val HDR0 = 0x7D
    const val HDR1 = 0x4C
    const val HDR2 = 0x41
    const val VERSION = 1

    const val OP_CAPS = 0x01
    const val OP_APPEND = 0x02
    const val OP_UNDO = 0x03
    const val OP_INFO = 0x04
    const val OP_GET_PHRASE = 0x05

    const val MSG_CAPS = 0x41
    const val MSG_APPEND = 0x42
    const val MSG_UNDO = 0x43
    const val MSG_INFO = 0x44
    const val MSG_PHRASE = 0x45
    const val MSG_ERROR = 0x7F

    const val ERR_OK = 0
    const val ERR_BUSY = 1
    const val ERR_NO_SPACE = 2
    const val ERR_UNSUPPORTED = 3
    const val ERR_RANGE = 4
    const val ERR_FORMAT = 5
    const val ERR_STATE = 6
    const val ERR_NOTFOUND = 7

    const val OPBIT_CAPS = 1
    const val OPBIT_APPEND = 2
    const val OPBIT_UNDO = 4
    const val OPBIT_INFO = 8
    const val OPBIT_GET_PHRASE = 16

    const val MAX_CHUNK_DEFAULT = 16
    const val MAX_EVENTS_DEFAULT = 128
    const val MAX_BARS_DEFAULT = 16
    /** GET PHRASE: most events the firmware returns in one reply (16-byte header + 9*4 = 52 bytes). */
    const val MAX_READ_DEFAULT = 9

    fun errName(code: Int): String = when (code) {
        ERR_OK -> "ok"
        ERR_BUSY -> "BUSY"
        ERR_NO_SPACE -> "NO SPACE"
        ERR_UNSUPPORTED -> "UNSUPPORTED"
        ERR_RANGE -> "RANGE"
        ERR_FORMAT -> "FORMAT"
        ERR_STATE -> "STATE"
        ERR_NOTFOUND -> "NOTFOUND"
        else -> "ERR_$code"
    }

    /** One phrase event: step 0..barSteps-1, [note] is MIDI 1..127 for synth tracks or kit sound 1..11 for drums. */
    data class AiEvent(val step: Int, val note: Int, val velocity: Int = 100)

    data class AiCaps(
        val version: Int = 1,
        val ops: Int = 0,
        val fwMajor: Int = 0,
        val fwMinor: Int = 0,
        val build: Int = 0,
        val ntrk: Int = 0,
        val npat: Int = 0,
        val maxEvents: Int = MAX_EVENTS_DEFAULT,
        val maxChunk: Int = MAX_CHUNK_DEFAULT,
        val maxBars: Int = MAX_BARS_DEFAULT,
        val maxUndo: Int = 8,
    ) {
        val hasCaps: Boolean get() = (ops and OPBIT_CAPS) != 0
        val hasAppend: Boolean get() = (ops and OPBIT_APPEND) != 0
        val hasUndo: Boolean get() = (ops and OPBIT_UNDO) != 0
        val hasInfo: Boolean get() = (ops and OPBIT_INFO) != 0
        val hasGetPhrase: Boolean get() = (ops and OPBIT_GET_PHRASE) != 0
        val buildLabel: String get() = "AI v$version build $build (LOOM-8 $fwMajor.$fwMinor$build)"
        fun versionLabel(): String = "AI v$version / build $build (LOOM-8 $fwMajor.$fwMinor)"
    }

    data class AiTrackInfo(
        val trk: Int = 0,
        val pat: Int = 0,
        val phrases: Int = 0,
        val length: Int = 0,
        val activeTrk: Int = 0,
        val activeSlot: Int = 0,
        val aiVersion: Int = 1,
        val build: Int = 0,
        val fwMajor: Int = 0,
        val fwMinor: Int = 0,
    )

    /** Raw reply frame. [body] excludes the message byte; [body]`[0]` is the request id on normal replies. */
    data class AiReply(
        val msg: Int,
        val body: List<Int>,
        val frame: ByteArray = ByteArray(0),
        val timeout: Boolean = false,
        val error: String? = null,
    ) {
        val req: Int get() = body.getOrElse(0) { 0 }
        fun hex(): String = frame.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0').uppercase() }
    }

    data class AppendReply(
        val ok: Boolean,
        val status: Int,
        val chunkIndex: Int = 0,
        val done: Boolean = false,
        val length: Int = 0,
        val phrases: Int = 0,
        val error: String? = null,
    )

    data class UndoReply(
        val ok: Boolean,
        val status: Int,
        val trk: Int = 0,
        val pat: Int = 0,
        val oldLength: Int = 0,
        val phrases: Int = 0,
        val error: String? = null,
    )

    /** One GET PHRASE reply chunk: the header + up to 9 events read from [start]; repeat with [next] until [done]. */
    data class PhraseChunk(
        val ok: Boolean,
        val status: Int = ERR_OK,
        val trk: Int = 0,
        val pat: Int = 0,
        val drum: Boolean = false,
        val length: Int = 0,
        val phrases: Int = 0,
        val start: Int = 0,
        val next: Int = 0,
        val done: Boolean = false,
        val events: List<AiEvent> = emptyList(),
        val tempo: Int = 0,
        val keyScale: Int = 0,
        val error: String? = null,
    ) {
        /** Brain key 0..11 (C..B) from the packed key_scale byte. */
        val key: Int get() = (keyScale shr 4) and 0x0F
        /** Brain scale index 0..NBS-1 (0 major, 1 minor, 2 dorian, ...). */
        val scale: Int get() = keyScale and 0x0F
        val keyName: String get() = listOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B").getOrElse(key) { "C" }
        val scaleName: String get() = listOf("major", "minor", "dorian", "mixo", "lydian", "phrygian", "harm_minor", "penta", "penta_min", "chromatic").getOrElse(scale) { "major" }
    }

    fun encode(op: Int, req: Int, payload: List<Int> = emptyList()): ByteArray {
        val out = ArrayList<Int>(8 + payload.size)
        out += 0xF0; out += HDR0; out += HDR1; out += HDR2; out += VERSION
        out += op and 0x7F; out += req and 0x7F
        for (b in payload) out += b and 0x7F
        out += 0xF7
        return ByteArray(out.size) { out[it].toByte() }
    }

    fun capsRequest(req: Int): ByteArray = encode(OP_CAPS, req)

    fun undoRequest(req: Int): ByteArray = encode(OP_UNDO, req)

    fun infoRequest(req: Int, trk: Int): ByteArray = encode(OP_INFO, req, listOf(trk and 0x7F))

    /** GET PHRASE request: read the track's pattern from [start] step, at most [maxEvents] (1..9) per reply. */
    fun phraseRequest(req: Int, trk: Int, start: Int = 0, maxEvents: Int = MAX_READ_DEFAULT): ByteArray {
        val st = start.coerceIn(0, 0x3FFF)
        return encode(
            OP_GET_PHRASE, req,
            listOf(trk and 0x7F, st and 0x7F, (st ushr 7) and 0x7F, maxEvents.coerceIn(1, MAX_READ_DEFAULT) and 0x7F),
        )
    }

    /**
     * One APPEND chunk frame. [totalEvents] is the whole phrase's event count on every chunk;
     * [chunkEvents] carries at most `MAX_CHUNK` events and the caller sends full chunks except the last.
     */
    fun appendFrame(
        req: Int,
        trk: Int,
        flags: Int,
        bars: Int,
        totalEvents: Int,
        chunkIndex: Int,
        chunkEvents: List<AiEvent>,
    ): ByteArray {
        val steps = bars * 16
        val payload = ArrayList<Int>(9 + chunkEvents.size * 4)
        payload += trk and 0x7F
        payload += flags and 0x7F
        payload += bars and 0x7F
        payload += steps and 0x7F
        payload += (steps ushr 7) and 0x7F
        payload += totalEvents and 0x7F
        payload += (totalEvents ushr 7) and 0x7F
        payload += chunkIndex and 0x7F
        payload += chunkEvents.size and 0x7F
        for (e in chunkEvents) {
            val pos = e.step.coerceIn(0, 0x3FFF)
            payload += pos and 0x7F
            payload += (pos ushr 7) and 0x7F
            payload += e.note and 0x7F
            payload += e.velocity.coerceIn(0, 127) and 0x7F
        }
        return encode(OP_APPEND, req, payload)
    }

    fun parseReply(frame: ByteArray): AiReply? {
        if (frame.size < 8) return null
        fun u(i: Int) = frame[i].toInt() and 0xFF
        if (u(0) != 0xF0 || u(1) != HDR0 || u(2) != HDR1 || u(3) != HDR2) return null
        if (u(4) != VERSION || u(frame.lastIndex) != 0xF7) return null
        val msg = u(5)
        val body = (6 until frame.lastIndex).map { u(it) }
        return AiReply(msg = msg, body = body, frame = frame)
    }

    fun capsOf(reply: AiReply): AiCaps? {
        if (reply.msg != MSG_CAPS || reply.body.size < 14) return null
        val b = reply.body
        return AiCaps(
            version = b[1], ops = b[2] or (b[3] shl 7), fwMajor = b[4], fwMinor = b[5], build = b[6],
            ntrk = b[7], npat = b[8], maxEvents = b[9] or (b[10] shl 7),
            maxChunk = b[11], maxBars = b[12], maxUndo = b[13],
        )
    }

    fun appendOf(reply: AiReply): AppendReply? {
        if (reply.msg != MSG_APPEND || reply.body.size < 7) return null
        val b = reply.body
        val status = b[1]
        return AppendReply(
            ok = status == ERR_OK, status = status, chunkIndex = b[2], done = b[3] != 0,
            length = b[4] or (b[5] shl 7), phrases = b[6],
            error = if (status == ERR_OK) null else errName(status),
        )
    }

    fun undoOf(reply: AiReply): UndoReply? {
        if (reply.msg != MSG_UNDO || reply.body.size < 7) return null
        val b = reply.body
        val status = b[1]
        return UndoReply(
            ok = status == ERR_OK, status = status, trk = b[2], pat = b[3],
            oldLength = b[4] or (b[5] shl 7), phrases = b[6],
            error = if (status == ERR_OK) null else errName(status),
        )
    }

    fun infoOf(reply: AiReply): AiTrackInfo? {
        if (reply.msg != MSG_INFO || reply.body.size < 13) return null
        val b = reply.body
        if (b[1] != ERR_OK) return null
        return AiTrackInfo(
            trk = b[2], pat = b[3], phrases = b[4], length = b[5] or (b[6] shl 7),
            activeTrk = b[7], activeSlot = b[8], aiVersion = b[9], build = b[10],
            fwMajor = b[11], fwMinor = b[12],
        )
    }

    /** Parses a GET PHRASE reply (`0x45 PHRASE`); null when it is not a valid PHRASE frame. */
    fun phraseOf(reply: AiReply): PhraseChunk? {
        if (reply.msg != MSG_PHRASE || reply.body.size < 16) return null
        val b = reply.body
        val status = b[1]
        if (status != ERR_OK) return PhraseChunk(ok = false, status = status, error = errName(status))
        val n = b[13]
        if (b.size < 16 + n * 4) return null
        val events = ArrayList<AiEvent>(n)
        for (i in 0 until n) {
            val o = 16 + i * 4
            val pos = b[o] or (b[o + 1] shl 7)
            events += AiEvent(step = pos, note = b[o + 2], velocity = b[o + 3])
        }
        return PhraseChunk(
            ok = true, status = status, trk = b[2], pat = b[3], drum = b[4] != 0,
            length = b[5] or (b[6] shl 7), phrases = b[7],
            start = b[8] or (b[9] shl 7), next = b[10] or (b[11] shl 7), done = b[12] != 0,
            events = events, tempo = b[14], keyScale = b[15],
        )
    }

    /** Status code of an ERROR frame (`req, op, status` body), or null when the reply is not an error frame. */
    fun errorStatus(reply: AiReply): Int? = if (reply.msg == MSG_ERROR && reply.body.size >= 3) reply.body[2] else null
}
