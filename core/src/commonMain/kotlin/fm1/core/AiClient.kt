package fm1.core

/**
 * Choreography of the LOOM-8 AI v1 requests: CAPS -> (chunked) APPEND PHRASE -> TRACK INFO / UNDO LAST.
 * Every exchange is a single [AssistantDevice.aiRequest] bounded by a timeout, so a stock LOOM-8
 * that ignores `7D 4C 41` costs one short timeout and never blocks the UI.
 */
object AiClient {
    const val CAPS_TIMEOUT_MS = 350L
    const val REQUEST_TIMEOUT_MS = 450L

    data class CapsResult(val caps: AiProtocol.AiCaps?, val reply: AiProtocol.AiReply?, val error: String? = null) {
        val ok: Boolean get() = caps != null && caps.hasAppend && caps.hasInfo && caps.hasUndo
    }

    data class AppendOutcome(
        val ok: Boolean,
        val status: Int = AiProtocol.ERR_OK,
        val length: Int = 0,
        val phrases: Int = 0,
        val chunks: Int = 0,
        val events: Int = 0,
        val error: String? = null,
        val timeout: Boolean = false,
    )

    data class UndoOutcome(
        val ok: Boolean,
        val status: Int = AiProtocol.ERR_OK,
        val trk: Int = 0,
        val pat: Int = 0,
        val oldLength: Int = 0,
        val phrases: Int = 0,
        val error: String? = null,
        val timeout: Boolean = false,
    )

    data class InfoOutcome(
        val ok: Boolean,
        val info: AiProtocol.AiTrackInfo? = null,
        val status: Int = AiProtocol.ERR_OK,
        val error: String? = null,
        val timeout: Boolean = false,
    )

    /** Result of a full chunked GET PHRASE read: the phrase's events and device context. */
    data class PhraseOutcome(
        val ok: Boolean,
        val trk: Int = 0,
        val pat: Int = 0,
        val drum: Boolean = false,
        val length: Int = 0,
        val phrases: Int = 0,
        val events: List<AiProtocol.AiEvent> = emptyList(),
        val tempo: Int = 0,
        val key: Int = 0,
        val scale: Int = 0,
        val keyName: String = "C",
        val scaleName: String = "major",
        val status: Int = AiProtocol.ERR_OK,
        val chunks: Int = 0,
        val error: String? = null,
        val timeout: Boolean = false,
    )

    private fun errorText(r: AiProtocol.AiReply?): String? {
        if (r == null) return "нет ответа"
        AiProtocol.errorStatus(r)?.let { return AiProtocol.errName(it) }
        return r.error
    }

    suspend fun caps(device: AssistantDevice, req: Int = 1, timeoutMs: Long = CAPS_TIMEOUT_MS): CapsResult {
        val r = device.aiRequest(AiProtocol.capsRequest(req), timeoutMs)
        if (r.timeout) return CapsResult(null, r, r.error ?: "timeout (CAPS)")
        val caps = AiProtocol.capsOf(r)
        if (caps == null) return CapsResult(null, r, errorText(r) ?: "некорректный ответ CAPS")
        if (!caps.hasCaps) return CapsResult(null, r, "AI v${caps.version} не заявляет CAPS")
        return CapsResult(caps, r, null)
    }

    suspend fun info(device: AssistantDevice, trk: Int, req: Int = 2, timeoutMs: Long = REQUEST_TIMEOUT_MS): InfoOutcome {
        val r = device.aiRequest(AiProtocol.infoRequest(req, trk), timeoutMs)
        if (r.timeout) return InfoOutcome(false, error = r.error ?: "timeout (TRACK INFO)", timeout = true)
        val info = AiProtocol.infoOf(r)
        if (info != null) return InfoOutcome(true, info)
        val st = AiProtocol.errorStatus(r) ?: if (r.msg == AiProtocol.MSG_INFO && r.body.size >= 2) r.body[1] else AiProtocol.ERR_FORMAT
        return InfoOutcome(false, status = st, error = AiProtocol.errName(st))
    }

    /**
     * Reads the track's current pattern with chunked GET PHRASE (0x05): repeats
     * [AiProtocol.MAX_READ_DEFAULT]-event replies from `next` until `done`, bounded by [maxChunks].
     * A stock firmware or an old fork answers UNSUPPORTED; a malformed/looping cursor stops honestly.
     */
    suspend fun phrase(
        device: AssistantDevice,
        trk: Int,
        reqStart: Int = 20,
        maxEvents: Int = AiProtocol.MAX_READ_DEFAULT,
        maxChunks: Int = 64,
        timeoutMs: Long = REQUEST_TIMEOUT_MS,
    ): PhraseOutcome {
        val per = maxEvents.coerceIn(1, AiProtocol.MAX_READ_DEFAULT)
        var req = reqStart
        var start = 0
        var chunks = 0
        val all = ArrayList<AiProtocol.AiEvent>()
        var first: AiProtocol.PhraseChunk? = null
        while (chunks < maxChunks) {
            val r = device.aiRequest(AiProtocol.phraseRequest(req, trk, start, per), timeoutMs)
            req = if (req >= 126) 1 else req + 1
            if (r.timeout) {
                return PhraseOutcome(false, error = r.error ?: "timeout (GET PHRASE chunk $chunks)", timeout = true, chunks = chunks)
            }
            val ch = AiProtocol.phraseOf(r)
            if (ch == null) {
                val st = AiProtocol.errorStatus(r) ?: AiProtocol.ERR_FORMAT
                return PhraseOutcome(false, status = st, error = AiProtocol.errName(st), chunks = chunks)
            }
            chunks++
            if (!ch.ok) return PhraseOutcome(false, status = ch.status, error = ch.error ?: AiProtocol.errName(ch.status), chunks = chunks)
            if (first == null) first = ch
            all += ch.events
            if (ch.done) {
                return PhraseOutcome(
                    ok = true, trk = ch.trk, pat = ch.pat, drum = ch.drum, length = ch.length, phrases = ch.phrases,
                    events = all, tempo = ch.tempo, key = ch.key, scale = ch.scale,
                    keyName = ch.keyName, scaleName = ch.scaleName, chunks = chunks,
                )
            }
            if (ch.next <= start && ch.events.isEmpty()) {
                return PhraseOutcome(false, status = AiProtocol.ERR_FORMAT, error = "GET PHRASE: курсор не продвинулся (start=$start, next=${ch.next})", chunks = chunks)
            }
            start = ch.next
        }
        return PhraseOutcome(false, status = AiProtocol.ERR_NO_SPACE, error = "GET PHRASE: слишком много чанков (> $maxChunks)", chunks = chunks)
    }

    suspend fun undo(device: AssistantDevice, req: Int = 3, timeoutMs: Long = REQUEST_TIMEOUT_MS): UndoOutcome {
        val r = device.aiRequest(AiProtocol.undoRequest(req), timeoutMs)
        if (r.timeout) return UndoOutcome(false, error = r.error ?: "timeout (UNDO LAST)", timeout = true)
        val u = AiProtocol.undoOf(r)
        if (u != null) return UndoOutcome(u.ok, u.status, u.trk, u.pat, u.oldLength, u.phrases, u.error)
        val st = AiProtocol.errorStatus(r) ?: AiProtocol.ERR_FORMAT
        return UndoOutcome(false, status = st, error = AiProtocol.errName(st))
    }

    /**
     * Sends one APPEND PHRASE as chunks of `caps.maxChunk` events (full chunks except the last),
     * waiting for each chunk's ACK and stopping on the first error with a clear name.
     */
    suspend fun append(
        device: AssistantDevice,
        caps: AiProtocol.AiCaps,
        trk: Int,
        bars: Int,
        events: List<AiProtocol.AiEvent>,
        nextBar: Boolean = false,
        reqStart: Int = 10,
        timeoutMs: Long = REQUEST_TIMEOUT_MS,
    ): AppendOutcome {
        if (bars < 1 || bars > caps.maxBars) return AppendOutcome(false, AiProtocol.ERR_RANGE, error = "bars $bars вне 1..${caps.maxBars}")
        if (events.isEmpty()) return AppendOutcome(false, AiProtocol.ERR_RANGE, error = "в фразе нет событий")
        if (events.size > caps.maxEvents) return AppendOutcome(false, AiProtocol.ERR_NO_SPACE, error = "событий ${events.size} > лимита ${caps.maxEvents}")
        val steps = bars * 16
        for (e in events) {
            if (e.step !in 0 until steps) return AppendOutcome(false, AiProtocol.ERR_RANGE, error = "шаг ${e.step} вне 0..${steps - 1}")
            if (e.note !in 1..127) return AppendOutcome(false, AiProtocol.ERR_RANGE, error = "нота ${e.note} вне 1..127")
        }
        val chunkSize = caps.maxChunk.coerceIn(1, AiProtocol.MAX_CHUNK_DEFAULT)
        val chunks = (events.size + chunkSize - 1) / chunkSize
        var req = reqStart
        var lastLen = 0
        var lastPhrases = 0
        for (c in 0 until chunks) {
            val from = c * chunkSize
            val to = minOf(from + chunkSize, events.size)
            val frame = AiProtocol.appendFrame(
                req = req, trk = trk, flags = if (nextBar) 1 else 0, bars = bars,
                totalEvents = events.size, chunkIndex = c, chunkEvents = events.subList(from, to),
            )
            val r = device.aiRequest(frame, timeoutMs)
            req = if (req >= 126) 1 else req + 1
            if (r.timeout) {
                return AppendOutcome(false, error = r.error ?: "timeout (APPEND chunk $c/$chunks)", chunks = c, events = from, timeout = true)
            }
            val ar = AiProtocol.appendOf(r)
            if (ar == null) {
                val st = AiProtocol.errorStatus(r) ?: AiProtocol.ERR_FORMAT
                return AppendOutcome(false, status = st, error = "APPEND chunk $c/$chunks: ${AiProtocol.errName(st)}", chunks = c, events = from)
            }
            lastLen = ar.length
            lastPhrases = ar.phrases
            if (!ar.ok) {
                return AppendOutcome(false, status = ar.status, error = "APPEND: ${ar.error ?: AiProtocol.errName(ar.status)}", chunks = c + 1, events = from)
            }
            if (ar.chunkIndex != c) {
                return AppendOutcome(false, status = AiProtocol.ERR_FORMAT, error = "APPEND: ответ на chunk ${ar.chunkIndex}, ожидался $c", chunks = c + 1, events = to)
            }
            val expectedLast = c == chunks - 1
            if (expectedLast != ar.done) {
                return AppendOutcome(false, status = AiProtocol.ERR_FORMAT, error = "APPEND: done=${ar.done} на chunk $c/$chunks", chunks = c + 1, events = to)
            }
        }
        return AppendOutcome(true, AiProtocol.ERR_OK, length = lastLen, phrases = lastPhrases, chunks = chunks, events = events.size)
    }
}
