package fm1.core

/**
 * Stage 8 (beta.15, experimental): the «Сцена» / Perform screen as pure, testable state.
 *
 * Nothing here touches Android: the phone's Perform screen, its notification and the chat-free
 * stage controls derive everything from [LiveAssistStatus] and a few plain flags through this
 * object. The model is never chosen here — the user picks Drums Edge or MidiMus-GPT v2 by hand.
 */
enum class PerformSegment(val label: String) {
    EMPTY("пусто"),
    STAGED("в слоте"),
    QUEUED("в очереди"),
    PLAYING("играет"),
}

enum class PerformAction(val id: String) {
    ASSIST("assist"),
    STOP("stop"),
    UNDO("undo"),
    PANIC("panic"),
    FM_PLAY("fm-play"),
    FM_STOP("fm-stop"),
    LOOP_TOGGLE("loop"),
}

/** One big tile on the Perform screen: label, enabled state and whether it is currently active. */
data class PerformTile(
    val action: PerformAction,
    val label: String,
    val enabled: Boolean,
    val active: Boolean = false,
    /** Panic / destructive action (rendered in the warning colour). */
    val danger: Boolean = false,
)

/** Everything the Perform screen shows, computed from the assist status and link flags. */
data class PerformView(
    val trackLabel: String,
    val modelLabel: String,
    val segments: List<PerformSegment>,
    val tiles: List<PerformTile>,
    val statusLine: String,
    val transportLine: String,
    val bufferLine: String,
    val keepScreenOn: Boolean,
    val lag: Boolean,
    val missed: Int,
    val heartbeatLost: Boolean,
    val notificationTitle: String,
    val notificationText: String,
    /** Honest notice after a link loss; null while the link is up. */
    val linkNotice: String? = null,
)

object PerformModel {
    const val TITLE = "Сцена"
    const val BUFFER_SLOTS = 4
    const val KEEP_SCREEN_PREF = "perform_keep_screen_on"
    const val AUTO_RECONNECT_USB_PREF = "auto_reconnect_usb"
    const val HEARTBEAT_TIMEOUT_MS = 3_000L
    const val PANIC_SUMMARY = "Паника: assist остановлен, ноты отпущены, дорожка играет последнюю валидную фразу"
    const val NO_CLOCK_TEXT = "нет CLOCK"

    /** The two models the user can pick by hand; no other model is ever substituted. */
    fun manualModels(): List<Pair<String, String>> = listOf(
        MidiLoopModels.DRUMS_EDGE to "Drums Edge",
        MidiLoopModels.MIDIMUS_V2 to "MidiMus-GPT v2",
    )

    fun modelLabel(modelId: String): String = when (modelId.trim().lowercase().replace("_", "-")) {
        MidiLoopModels.DRUMS_EDGE -> "Drums Edge"
        MidiLoopModels.MIDIMUS_V2 -> "MidiMus-GPT v2"
        else -> modelId.ifBlank { "модель не выбрана" }
    }

    fun trackLabel(trk: Int): String = if (trk < 0) "T?" else "T${trk.coerceIn(0, 7) + 1}"

    /**
     * The 4 buffer segments. A whole slot is what the device does: if a phrase was applied at the
     * bar boundary that slot is [PerformSegment.PLAYING]; armed phrases fill the following slots
     * as [PerformSegment.STAGED]; phrases only queued on the phone are [PerformSegment.QUEUED].
     * Nothing is shown when the assist is off (no false «live» indicator).
     */
    fun segments(status: LiveAssistStatus): List<PerformSegment> =
        segmentsOf(status.staged, status.queued, status.appliedSlot, status.on)

    fun segmentsOf(staged: Int, queued: Int, appliedSlot: Int, on: Boolean): List<PerformSegment> {
        val out = MutableList(BUFFER_SLOTS) { PerformSegment.EMPTY }
        if (!on) return out
        var next = 0
        if (appliedSlot in 0 until BUFFER_SLOTS) {
            out[appliedSlot] = PerformSegment.PLAYING
            next = (appliedSlot + 1) % BUFFER_SLOTS
        }
        var s = staged.coerceIn(0, BUFFER_SLOTS)
        var idx = next
        var guard = 0
        while (s > 0 && guard++ < BUFFER_SLOTS) {
            if (out[idx] == PerformSegment.EMPTY) { out[idx] = PerformSegment.STAGED; s-- }
            idx = (idx + 1) % BUFFER_SLOTS
        }
        var q = (queued - staged.coerceAtLeast(0)).coerceAtLeast(0)
        guard = 0
        idx = (if (appliedSlot in 0 until BUFFER_SLOTS) (appliedSlot + 1) % BUFFER_SLOTS else 0)
        while (s > 0 || q > 0) {
            // If staged phrases did not fit (more than free slots), the rest count as queued.
            if (s > 0) { q += s; s = 0 }
            if (out[idx] == PerformSegment.EMPTY) { out[idx] = PerformSegment.QUEUED; q-- }
            idx = (idx + 1) % BUFFER_SLOTS
            if (guard++ > BUFFER_SLOTS * 2 || q <= 0) break
        }
        return out
    }

    /** How many phrases the buffer holds right now (0..4), used in the notification. */
    fun bufferCount(status: LiveAssistStatus): Int =
        if (!status.on) 0 else maxOf(status.staged, status.queued).coerceIn(0, BUFFER_SLOTS)

    fun bufferCount(segments: List<PerformSegment>): Int = segments.count { it != PerformSegment.EMPTY }

    fun tiles(
        status: LiveAssistStatus,
        connected: Boolean,
        loopSending: Boolean,
        hasLoop: Boolean,
        busy: Boolean,
    ): List<PerformTile> {
        val on = status.on
        return listOf(
            PerformTile(
                PerformAction.ASSIST,
                if (on) "ASSIST ■" else "ASSIST ▶",
                enabled = !busy && !on,
                active = on,
            ),
            PerformTile(
                PerformAction.STOP,
                "STOP",
                enabled = on && !busy,
            ),
            PerformTile(
                PerformAction.UNDO,
                "UNDO",
                enabled = !busy,
            ),
            PerformTile(
                PerformAction.PANIC,
                "ПАНИКА",
                enabled = true,
                danger = true,
            ),
            PerformTile(
                PerformAction.FM_PLAY,
                "FM-1 PLAY",
                enabled = connected && !busy,
            ),
            PerformTile(
                PerformAction.FM_STOP,
                "FM-1 STOP",
                enabled = connected && !busy,
            ),
            PerformTile(
                PerformAction.LOOP_TOGGLE,
                if (loopSending) "ЛУП ■" else "Играть луп",
                enabled = loopSending || hasLoop,
                active = loopSending,
            ),
        )
    }

    fun keepScreenOn(performVisible: Boolean, assistOn: Boolean, loopSending: Boolean, prefKeepOn: Boolean = true): Boolean =
        assistOn || loopSending || (performVisible && prefKeepOn)

    /** No CLOCK from the FM-1 while the assist is on: honest «нет CLOCK», no latency numbers. */
    fun heartbeatLost(on: Boolean, lastClockAt: Long, nowMs: Long, timeoutMs: Long = HEARTBEAT_TIMEOUT_MS): Boolean =
        on && (lastClockAt <= 0L || nowMs - lastClockAt > timeoutMs)

    fun statusLine(connected: Boolean, transportLabel: String, firmwareLabel: String): String =
        if (connected) "FM-1: ${transportLabel.ifBlank { "USB" }} · ${firmwareLabel.ifBlank { "LOOM-8" }}"
        else "FM-1: не подключён"

    fun transportLine(status: LiveAssistStatus, heartbeatLost: Boolean = false): String = buildString {
        append("такт ${status.bar} · ")
        append(if (status.playing) "играет" else "стоп")
        if (heartbeatLost) append(" · ").append(NO_CLOCK_TEXT)
        if (status.lag) append(" · модель не успевает")
        if (status.missed > 0) append(" · пропущено ${status.missed}")
    }

    fun bufferLine(status: LiveAssistStatus): String {
        val on = status.on
        return if (on) "буфер ${bufferCount(status)} из $BUFFER_SLOTS · впереди ${status.ahead} фраз · слот ${status.appliedSlot.coerceAtLeast(0) + 1} на такте ${status.appliedBar}"
        else "буфер пуст · assist выключен"
    }

    /** «Live-assist: T2 · такт 17 · буфер 2» — the ongoing FGS notification title. */
    fun notificationTitle(status: LiveAssistStatus): String =
        if (status.on) "Live-assist: ${trackLabel(status.trk)} · такт ${status.bar} · буфер ${bufferCount(status)}"
        else "Live-assist выключен"

    fun notificationText(status: LiveAssistStatus): String = buildString {
        append(modelLabel(status.modelId))
        append(" · ").append(status.bars).append(" такта")
        append(" · ").append(if (status.playing) "играет" else "транспорт стоит")
        if (status.lag) append(" · модель не успевает")
    }

    /** Honest notice on a link loss: the app never pretends the assist is still running. */
    fun linkNotice(connected: Boolean, assistOn: Boolean, heartbeatLost: Boolean = false): String? = when {
        !connected && assistOn -> "FM-1 отключён: assist остановится, дорожка доигрывает последнюю валидную фразу"
        !connected -> "FM-1 не подключён — подключи по USB и включи assist"
        heartbeatLost && assistOn -> "FM-1 не отвечает: $NO_CLOCK_TEXT — assist может быть остановлен"
        else -> null
    }

    /** Panic order: soft STOP assist → release the loop's sounding notes → CC 123/120 all channels. */
    fun panicSteps(): List<String> = listOf("assist-stop", "loop-release", "all-notes-off")
    fun panicChannels(): List<Int> = (0..15).toList()
    fun panicCcs(): List<Int> = listOf(123, 120)

    fun view(
        status: LiveAssistStatus,
        trk: Int,
        connected: Boolean,
        transportLabel: String,
        firmwareLabel: String,
        loopSending: Boolean,
        hasLoop: Boolean,
        busy: Boolean,
        lastClockAt: Long,
        nowMs: Long,
        performVisible: Boolean = true,
        prefKeepOn: Boolean = true,
    ): PerformView {
        val segs = segments(status)
        val hbLost = heartbeatLost(status.on, lastClockAt, nowMs)
        return PerformView(
            trackLabel = trackLabel(if (status.on && status.trk >= 0) status.trk else trk),
            modelLabel = modelLabel(status.modelId.ifBlank { MidiLoopModels.DRUMS_EDGE }),
            segments = segs,
            tiles = tiles(status, connected, loopSending, hasLoop, busy),
            statusLine = statusLine(connected, transportLabel, firmwareLabel),
            transportLine = transportLine(status, hbLost),
            bufferLine = bufferLine(status),
            keepScreenOn = keepScreenOn(performVisible, status.on, loopSending, prefKeepOn),
            lag = status.lag,
            missed = status.missed,
            heartbeatLost = hbLost,
            notificationTitle = notificationTitle(status),
            notificationText = notificationText(status),
            linkNotice = linkNotice(connected, status.on, hbLost),
        )
    }
}