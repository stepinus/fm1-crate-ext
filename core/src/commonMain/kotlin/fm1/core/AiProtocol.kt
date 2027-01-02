package fm1.core

/**
 * LOOM-8 AI wire protocol (stage 5/6/7): `F0 7D 4C 41 01 <msg/op> <req> [body...] F7`.
 *
 * v1 requests: 0x01 CAPS, 0x02 APPEND (chunked), 0x03 UNDO LAST, 0x04 TRACK INFO, 0x05 GET PHRASE (chunked).
 * v2 (build 3, stage 7 live-assist) adds: 0x06 ASSIST ON/OFF, 0x07 FEED PHRASE (chunked, staged for a
 * future bar), 0x08 CLOCK/STATE, 0x09 STOP (soft), 0x0A UNDO batch.
 * Replies:  0x41 CAPS, 0x42 APPEND, 0x43 UNDO, 0x44 TRACK INFO, 0x45 PHRASE, 0x46 ASSIST, 0x47 FEED,
 *           0x48 CLOCK, 0x49 STOP, 0x4A UNDO_BATCH, 0x7F ERROR.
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
    const val OP_ASSIST = 0x06
    const val OP_FEED = 0x07
    const val OP_CLOCK = 0x08
    const val OP_STOP = 0x09
    const val OP_UNDO_BATCH = 0x0A

    const val MSG_CAPS = 0x41
    const val MSG_APPEND = 0x42
    const val MSG_UNDO = 0x43
    const val MSG_INFO = 0x44
    const val MSG_PHRASE = 0x45
    const val MSG_ASSIST = 0x46
    const val MSG_FEED = 0x47
    const val MSG_CLOCK = 0x48
    const val MSG_STOP = 0x49
    const val MSG_UNDO_BATCH = 0x4A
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
    const val OPBIT_ASSIST = 32
    const val OPBIT_FEED = 64
    const val OPBIT_CLOCK = 128
    const val OPBIT_STOP = 256
    const val OPBIT_UNDO_BATCH = 512

    const val MAX_CHUNK_DEFAULT = 16
    const val MAX_EVENTS_DEFAULT = 128
    const val MAX_BARS_DEFAULT = 16
    /** GET PHRASE: most events the firmware returns in one reply (16-byte header + 9*4 = 52 bytes). */
    const val MAX_READ_DEFAULT = 9
    /** AI v2: phrases the firmware can hold staged ahead (ring of slots 0..3). */
    const val MAX_ASSIST_SLOTS = 4
    /** AI v2: most events one staged (FEED PHRASE) phrase may carry. */
    const val MAX_ASSIST_EVENTS = 96
    /** UNDO stack depth (shared with APPEND PHRASE; the cap of one UNDO BATCH). */
    const val MAX_UNDO_DEFAULT = 8

    /** LIVE ASSIST policy: the phrase becomes the track's pattern (the track plays only what the model sends). */
    const val POLICY_REPLACE = 0
    /** LIVE ASSIST policy: the phrase is appended after the pattern's own content (accumulates). */
    const val POLICY_QUEUE = 1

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
        val hasAssist: Boolean get() = (ops and OPBIT_ASSIST) != 0
        val hasFeed: Boolean get() = (ops and OPBIT_FEED) != 0
        val hasClock: Boolean get() = (ops and OPBIT_CLOCK) != 0
        val hasStop: Boolean get() = (ops and OPBIT_STOP) != 0
        val hasUndoBatch: Boolean get() = (ops and OPBIT_UNDO_BATCH) != 0
        /** True when the firmware has the whole AI v2 live-assist set (ASSIST/FEED/CLOCK/STOP). */
        val hasLiveAssist: Boolean get() = hasAssist && hasFeed && hasClock && hasStop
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

    /** One ASSIST reply (0x46): the live-assist state of the track. */
    data class AssistReply(
        val ok: Boolean,
        val status: Int = ERR_OK,
        val trk: Int = -1,
        val on: Boolean = false,
        val policy: Int = 0,
        val bars: Int = 0,
        val staged: Int = 0,
        val flags: Int = 0,
        val bar: Int = 0,
        val length: Int = 0,
        val error: String? = null,
    ) {
        val playing: Boolean get() = (flags and 1) != 0
        val assistOn: Boolean get() = (flags and 2) != 0
        /** a pattern boundary arrived with nothing staged; the phrase already playing stays */
        val starved: Boolean get() = (flags and 4) != 0
        val missed: Boolean get() = (flags and 8) != 0
        val feeding: Boolean get() = (flags and 16) != 0
    }

    /** One FEED PHRASE reply (0x47). [done] marks the last chunk (the phrase is staged). */
    data class FeedReply(
        val ok: Boolean,
        val status: Int = ERR_OK,
        val slot: Int = 0,
        val done: Boolean = false,
        val atBar: Int = 0,
        val staged: Int = 0,
        val missed: Int = 0,
        val chunkIndex: Int = 0,
        val error: String? = null,
    )

    /** CLOCK/STATE reply (0x48): transport position and the live-assist state in one round trip. */
    data class ClockReply(
        val ok: Boolean,
        val status: Int = ERR_OK,
        val flags: Int = 0,
        val playing: Boolean = false,
        val bar: Int = 0,
        val six: Int = 0,
        val barSix: Int = 16,
        val bpm: Int = 0,
        val pos: Int = 0,
        val len: Int = 0,
        val assistTrk: Int = -1,
        val staged: Int = 0,
        val missed: Int = 0,
        val appliedSlot: Int = -1,
        val appliedBar: Int = 0,
        val keyScale: Int = 0,
        val phrases: Int = 0,
        val error: String? = null,
    ) {
        val assistOn: Boolean get() = (flags and 2) != 0
        val starved: Boolean get() = (flags and 4) != 0
        val feeding: Boolean get() = (flags and 16) != 0
        val key: Int get() = (keyScale shr 4) and 0x0F
        val scale: Int get() = keyScale and 0x0F
    }

    /** STOP reply (0x49): the assist is off, the track keeps the last phrase it was given. */
    data class StopReply(
        val ok: Boolean,
        val status: Int = ERR_OK,
        val trk: Int = -1,
        val wasOn: Boolean = false,
        val staged: Int = 0,
        val phrases: Int = 0,
        val length: Int = 0,
        val error: String? = null,
    )

    /** UNDO batch reply (0x4A): [undone] entries popped from the firmware's undo stack. */
    data class UndoBatchReply(
        val ok: Boolean,
        val status: Int = ERR_OK,
        val undone: Int = 0,
        val trk: Int = 0,
        val pat: Int = 0,
        val oldLength: Int = 0,
        val phrases: Int = 0,
        val error: String? = null,
    )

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

    /** AI v2 ASSIST ON/OFF: [trk] 0..7 or 0x7F (active track), [on] 0/1, [policy] 0 replace / 1 queue, [bars] 1..8. */
    fun assistRequest(req: Int, trk: Int, on: Boolean, policy: Int = POLICY_REPLACE, bars: Int = 2): ByteArray =
        encode(
            OP_ASSIST, req,
            listOf(trk and 0x7F, if (on) 1 else 0, policy.coerceIn(0, 1) and 0x7F, bars.coerceIn(0, 8) and 0x7F),
        )

    /**
     * AI v2 FEED PHRASE chunk frame: one phrase staged for the future bar [atBar] (the transport's
     * bar index from CLOCK). The payload is relative to the phrase start (0..bars*16-1); [totalEvents]
     * is the phrase's full event count on every chunk; [chunkEvents] carries 16 events except the last.
     */
    fun feedFrame(
        req: Int,
        trk: Int,
        slot: Int,
        atBar: Int,
        policy: Int,
        bars: Int,
        totalEvents: Int,
        chunkIndex: Int,
        chunkEvents: List<AiEvent>,
    ): ByteArray {
        val bar = atBar.coerceIn(0, 0x3FFF)
        val payload = ArrayList<Int>(10 + chunkEvents.size * 4)
        payload += trk and 0x7F
        payload += slot.coerceIn(0, MAX_ASSIST_SLOTS - 1) and 0x7F
        payload += bar and 0x7F
        payload += (bar ushr 7) and 0x7F
        payload += policy.coerceIn(0, 1) and 0x7F
        payload += bars.coerceIn(1, MAX_BARS_DEFAULT) and 0x7F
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
        return encode(OP_FEED, req, payload)
    }

    fun clockRequest(req: Int): ByteArray = encode(OP_CLOCK, req)

    /** AI v2 STOP: soft end of the live assist (the track keeps the last phrase). */
    fun stopRequest(req: Int, trk: Int = 0x7F): ByteArray = encode(OP_STOP, req, listOf(trk and 0x7F))

    /** AI v2 UNDO batch: pop up to [count] undo entries (0 = all). */
    fun undoBatchRequest(req: Int, count: Int = 0): ByteArray = encode(OP_UNDO_BATCH, req, listOf(count.coerceIn(0, 8) and 0x7F))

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

    fun assistOf(reply: AiReply): AssistReply? {
        if (reply.msg != MSG_ASSIST || reply.body.size < 10) return null
        val b = reply.body
        val status = b[1]
        return AssistReply(
            ok = status == ERR_OK, status = status,
            trk = if (b[2] == 0x7F) -1 else b[2], on = b[3] != 0,
            policy = b[4], bars = b[5], staged = b[6], flags = b[7],
            bar = b[8] or (b[9] shl 7), length = if (b.size >= 12) b[10] or (b[11] shl 7) else 0,
            error = if (status == ERR_OK) null else errName(status),
        )
    }

    fun feedOf(reply: AiReply): FeedReply? {
        if (reply.msg != MSG_FEED || reply.body.size < 9) return null
        val b = reply.body
        val status = b[1]
        return FeedReply(
            ok = status == ERR_OK, status = status, slot = b[2], done = b[3] != 0,
            atBar = b[4] or (b[5] shl 7), staged = b[6], missed = b[7], chunkIndex = b[8],
            error = if (status == ERR_OK) null else errName(status),
        )
    }

    fun clockOf(reply: AiReply): ClockReply? {
        if (reply.msg != MSG_CLOCK || reply.body.size < 22) return null
        val b = reply.body
        val status = b[1]
        return ClockReply(
            ok = status == ERR_OK, status = status, flags = b[2], playing = b[3] != 0,
            bar = b[4] or (b[5] shl 7), six = b[6], barSix = if (b[7] > 0) b[7] else 16,
            bpm = b[8] or (b[9] shl 7), pos = b[10] or (b[11] shl 7), len = b[12] or (b[13] shl 7),
            assistTrk = if (b[14] == 0x7F) -1 else b[14], staged = b[15], missed = b[16],
            appliedSlot = if (b[17] == 0x7F) -1 else b[17], appliedBar = b[18] or (b[19] shl 7),
            keyScale = b[20], phrases = b[21],
            error = if (status == ERR_OK) null else errName(status),
        )
    }

    fun stopOf(reply: AiReply): StopReply? {
        if (reply.msg != MSG_STOP || reply.body.size < 8) return null
        val b = reply.body
        val status = b[1]
        return StopReply(
            ok = status == ERR_OK, status = status,
            trk = if (b[2] == 0x7F) -1 else b[2], wasOn = b[3] != 0, staged = b[4],
            phrases = b[5], length = b[6] or (b[7] shl 7),
            error = if (status == ERR_OK) null else errName(status),
        )
    }

    fun undoBatchOf(reply: AiReply): UndoBatchReply? {
        if (reply.msg != MSG_UNDO_BATCH || reply.body.size < 8) return null
        val b = reply.body
        val status = b[1]
        return UndoBatchReply(
            ok = status == ERR_OK, status = status, undone = b[2], trk = b[3], pat = b[4],
            oldLength = b[5] or (b[6] shl 7), phrases = b[7],
            error = if (status == ERR_OK) null else errName(status),
        )
    }
}
