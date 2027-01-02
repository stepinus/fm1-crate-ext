package fm1.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Stage 7 (beta.14): live AI-assist of a track.
 *
 * While the FM-1 plays, the phone keeps generating the NEXT phrase of one track and stages it on
 * the device's clocks: every phrase is sent with [AiClient.feed] (FEED PHRASE, AI v2) for a future
 * transport bar and the FM-1 swaps the track's pattern at its own bar boundary (see
 * docs/ai-protocol-v2.md). The phone only needs the transport clock (CLOCK/STATE) to know where
 * the song is; when the phone disappears the device keeps the last phrase it was given.
 *
 * The model context is live: every phrase is a continuation/variation of the previous one (the last
 * phrase's LoopContext: notes, key/scale, style, BPM) and the same phrase is not produced twice in
 * a row — the recent fingerprints window is checked and a fresh seed is tried.
 *
 * The model is always chosen by hand (Drums Edge / MidiMus-GPT v2); nothing here measures or
 * selects a model automatically.
 */
data class LiveAssistConfig(
    /** Track 0..7; -1 = the FM-1's selected track (resolved once at start). */
    val trk: Int = -1,
    /** Manual model choice: [MidiLoopModels.DRUMS_EDGE] or [MidiLoopModels.MIDIMUS_V2]. */
    val modelId: String = MidiLoopModels.DRUMS_EDGE,
    /** continuation (default) or variation; both keep the source phrase as context. */
    val mode: LoopMode = LoopMode.CONTINUATION,
    /** Bars per phrase (2..4). */
    val bars: Int = 2,
    /** [AiProtocol.POLICY_REPLACE] (the phrase is the pattern) or [AiProtocol.POLICY_QUEUE] (appended). */
    val policy: Int = AiProtocol.POLICY_REPLACE,
    /** How many phrases are kept staged ahead of the transport (1..3). */
    val ahead: Int = 2,
    /** Base seed; every phrase mixes it with its own counter (0 = fresh phrases). */
    val seed: Long = 0L,
    val style: String = "rock",
    val bpm: Int = 120,
    val heat: Double = DrumsEdge.DEFAULT_HEAT,
    val fill: Boolean = false,
    /** Optional free-text prompt for MidiMus-GPT v2 (ignored by Drums Edge). */
    val prompt: String = "",
    /** «Не повторяться»: how many recent phrase fingerprints are avoided (window N). */
    val avoidRepeat: Int = 4,
    val maxEventsPerPhrase: Int = AiProtocol.MAX_ASSIST_EVENTS,
) {
    val aheadClamped: Int get() = ahead.coerceIn(1, AiProtocol.MAX_ASSIST_SLOTS - 1)
    val barsClamped: Int get() = bars.coerceIn(2, 4)
    /** The look-ahead in bars the phone keeps filled: ahead phrases × phrase length (2–4 bars). */
    val bufferBars: Int get() = (aheadClamped * barsClamped).coerceIn(2, 8)
    val modelLabel: String get() = when (modelId.lowercase()) {
        MidiLoopModels.DRUMS_EDGE -> "Drums Edge"
        MidiLoopModels.MIDIMUS_V2 -> "MidiMus-GPT v2"
        else -> modelId
    }
}

/** One phrase a [LiveAssistGenerator] produced. */
data class LiveAssistPhrase(
    /** Context of the phrase itself — becomes the source of the NEXT phrase (live context chain). */
    val context: LoopContext,
    val events: List<AiProtocol.AiEvent>,
    val fingerprint: Long,
    val bars: Int,
    val seed: Long,
    val loop: MidiLoop? = null,
    val label: String = "",
)

/** What the session asks the generator for: the source context, the mode, the seed, the avoid window. */
data class LiveAssistRequest(
    val source: LoopContext,
    val config: LiveAssistConfig,
    /** 1-based phrase number within the session. */
    val seq: Int,
    val seed: Long,
    /** Fingerprints of the last [LiveAssistConfig.avoidRepeat] phrases (do not repeat them). */
    val avoid: List<Long>,
)

fun interface LiveAssistGenerator {
    suspend fun generate(request: LiveAssistRequest): LiveAssistPhrase?
}

/**
 * The real generator: continuation/variation of the previous phrase through [LoopContinuation].
 * Drums Edge is in-APK; MidiMus-GPT v2 needs the on-device ONNX model ([modelProvider] returns it
 * or null — the model is never substituted automatically).
 */
class DefaultLiveAssistGenerator(
    private val modelProvider: (String) -> MidiLoopModel? = { null },
) : LiveAssistGenerator {
    override suspend fun generate(request: LiveAssistRequest): LiveAssistPhrase? {
        val cfg = request.config
        val mode = if (cfg.mode == LoopMode.NEW) LoopMode.CONTINUATION else cfg.mode
        val out = LoopContinuation.generate(
            source = request.source,
            mode = mode,
            modelId = cfg.modelId,
            bars = cfg.barsClamped,
            seed = request.seed,
            model = if (cfg.modelId == MidiLoopModels.MIDIMUS_V2) modelProvider(cfg.modelId) else null,
            heat = cfg.heat,
            fill = cfg.fill,
            style = cfg.style,
            bpm = cfg.bpm,
            prompt = cfg.prompt,
        )
        if (!out.ok) return null
        val loop = out.loop ?: return null
        val ctx = out.result ?: return null
        val build = AiPhraseMapper.fromLoop(loop, cfg.maxEventsPerPhrase) ?: return null
        return LiveAssistPhrase(
            context = ctx,
            events = build.events,
            fingerprint = LoopContinuation.fingerprint(ctx),
            bars = loop.bars.coerceIn(1, AiProtocol.MAX_BARS_DEFAULT),
            seed = request.seed,
            loop = loop,
            label = "${cfg.modelLabel} ${loop.bars} такта · seed ${request.seed}",
        )
    }
}

/** A phrase that was staged on the device for a future bar. */
data class StagedPhrase(
    val slot: Int,
    val atBar: Int,
    val seq: Int,
    val fingerprint: Long,
    val events: Int,
    val label: String,
)

/** Snapshot of the live assist state (shown by the UI panel and returned by the tool). */
data class LiveAssistStatus(
    val on: Boolean = false,
    val trk: Int = -1,
    val modelId: String = "",
    val mode: String = "",
    val bars: Int = 0,
    val policy: Int = AiProtocol.POLICY_REPLACE,
    val ahead: Int = 0,
    val bufferBars: Int = 0,
    val bar: Int = 0,
    val playing: Boolean = false,
    /** phrases armed on the device right now (from CLOCK `staged`) */
    val staged: Int = 0,
    /** phrases the phone has queued (staged but not yet applied) */
    val queued: Int = 0,
    val generated: Int = 0,
    val applied: Int = 0,
    val dropped: Int = 0,
    /** honest «модель не успевает»: a bar boundary came with nothing staged */
    val lag: Boolean = false,
    val lagCount: Int = 0,
    val missed: Int = 0,
    val phrases: Int = 0,
    val appliedSlot: Int = -1,
    val appliedBar: Int = 0,
    val nextBar: Int = 0,
    val lastError: String? = null,
)

/** Result of a control operation (start/stop/model). */
data class LiveAssistResult(
    val ok: Boolean,
    val message: String = "",
    val status: LiveAssistStatus = LiveAssistStatus(),
    val error: String? = null,
)

/**
 * One live-assist session bound to one track: stages phrases ahead, follows the transport clock
 * through CLOCK/STATE and reports what the device did with them. Driven by [pump] (one round trip
 * to the device); [LiveAssistService] calls it in a loop.
 */
class LiveAssistSession(
    private val device: AssistantDevice,
    private val caps: AiProtocol.AiCaps,
    private val generator: LiveAssistGenerator,
    val config: LiveAssistConfig,
    private val timeoutMs: Long = 1200,
    private val uniq: Any = Any(),
) {
    private var reqSeq = 10
    private fun req(): Int = synchronized(uniq) { reqSeq = if (reqSeq >= 120) 10 else reqSeq + 1; reqSeq }

    var active: Boolean = false
        private set
    var trk: Int = -1
        private set
    var source: LoopContext? = null
        private set
    var nextBar: Int = 0
        private set
    val staged = ArrayList<StagedPhrase>()
    var generated: Int = 0
        private set
    var applied: Int = 0
        private set
    var dropped: Int = 0
        private set
    var lag: Boolean = false
        private set
    var lagCount: Int = 0
        private set
    var missed: Int = 0
        private set
    var starved: Boolean = false
        private set
    var lastClock: AiProtocol.ClockReply? = null
        private set
    var lastError: String? = null
        private set
    var failures: Int = 0
        private set
    private var lastAppliedBar = -1
    private var lastAppliedSlot = -1
    private var lastBar = -1
    private val avoid = ArrayList<Long>()
    private val history = ArrayList<LoopContext>()

    private fun statusUnsafe(): LiveAssistStatus {
        val c = lastClock
        return LiveAssistStatus(
            on = active, trk = trk, modelId = config.modelId, mode = config.mode.id,
            bars = config.barsClamped, policy = config.policy, ahead = config.aheadClamped,
            bufferBars = config.bufferBars, bar = c?.bar ?: 0, playing = c?.playing ?: false,
            staged = c?.staged ?: 0, queued = staged.size, generated = generated, applied = applied,
            dropped = dropped, lag = lag, lagCount = lagCount, missed = maxOf(missed, c?.missed ?: 0),
            phrases = c?.phrases ?: 0, appliedSlot = lastAppliedSlot, appliedBar = lastAppliedBar,
            nextBar = nextBar, lastError = lastError,
        )
    }

    fun status(): LiveAssistStatus = synchronized(uniq) { statusUnsafe() }

    /** Turns the assist on for the track and stages the first phrases. */
    suspend fun start(): LiveAssistResult {
        if (!caps.hasLiveAssist) {
            return LiveAssistResult(false, error = "прошивка не поддерживает AI v2 live-assist (${caps.versionLabel()})")
        }
        val info = AiClient.info(device, config.trk)
        if (!info.ok || info.info == null) {
            val e = "TRACK INFO: ${info.error ?: AiProtocol.errName(info.status)}"
            lastError = e
            return LiveAssistResult(false, error = e, status = status())
        }
        trk = info.info.trk
        val ph = AiClient.phrase(device, trk)
        val src = if (ph.ok && ph.events.isNotEmpty()) {
            LoopContext.fromPhrase(ph, trk).copy(
                source = "live", track = trk, style = config.style.ifBlank { "rock" },
                drums = ph.drum, bpm = if (ph.tempo in 40..240) ph.tempo else config.bpm,
                prompt = config.prompt.ifBlank { "" },
            )
        } else {
            LoopContext(
                bpm = config.bpm, bars = config.barsClamped, steps = config.barsClamped * 16,
                channel = trk, drums = true, style = config.style.ifBlank { "rock" },
                source = "live", track = trk, modelId = config.modelId,
                prompt = config.prompt,
            )
        }
        source = src
        val a = AiClient.assist(device, trk, on = true, policy = config.policy, bars = config.barsClamped, req = req(), timeoutMs = timeoutMs)
        if (!a.ok || a.reply == null) {
            val e = "ASSIST: ${a.error ?: AiProtocol.errName(a.status)}"
            lastError = e
            return LiveAssistResult(false, error = e, status = status())
        }
        active = true
        lastError = null
        failures = 0
        synchronized(uniq) {
            staged.clear()
            avoid.clear()
            history.clear()
        }
        generated = 0
        applied = 0
        dropped = 0
        lag = false
        lagCount = 0
        missed = 0
        lastAppliedBar = -1
        lastAppliedSlot = -1
        lastBar = a.reply.bar
        nextBar = a.reply.bar + 1
        // the first phrases go out right away
        pump()
        return LiveAssistResult(true, message = "live-assist включён: T${trk + 1}, ${config.modelLabel}, ${config.barsClamped} такта", status = status())
    }

    private fun freeSlot(): Int {
        for (s in 0 until AiProtocol.MAX_ASSIST_SLOTS) {
            if (staged.none { it.slot == s }) return s
        }
        return -1
    }

    private suspend fun generatePhrase(): LiveAssistPhrase? {
        val base = source ?: return null
        var best: LiveAssistPhrase? = null
        for (attempt in 0 until 3) {
            val seed = (config.seed + generated.toLong() * 7919L + attempt.toLong()) and 0x7FFFFFFFL
            val request = LiveAssistRequest(base, config, generated + 1, seed, avoid.toList())
            val p = runCatching { generator.generate(request) }.getOrNull() ?: continue
            best = p
            if (p.fingerprint !in avoid) break
        }
        val p = best ?: return null
        // live context: the next phrase continues THIS one
        source = p.context
        synchronized(uniq) {
            avoid.add(p.fingerprint)
            while (avoid.size > config.avoidRepeat.coerceIn(1, 16)) avoid.removeAt(0)
            history.add(p.context)
            while (history.size > config.avoidRepeat.coerceIn(1, 16)) history.removeAt(0)
        }
        return p
    }

    /**
     * One iteration: read the transport clock, reconcile what the device applied, refill the
     * look-ahead window with freshly generated phrases. Never throws on a device timeout: the
     * device keeps playing the last phrase, the session records the error and keeps the state.
     */
    suspend fun pump(): LiveAssistStatus {
        if (!active) return status()
        val ck = AiClient.clock(device, req(), timeoutMs)
        val c = ck.clock
        if (!ck.ok || c == null) {
            lastError = ck.error ?: "CLOCK: ${AiProtocol.errName(ck.status)}"
            failures++
            return status()
        }
        failures = 0
        lastError = null
        synchronized(uniq) { lastClock = c }
        missed = maxOf(missed, c.missed)
        val wasStarved = starved
        starved = c.starved
        if (c.starved && !wasStarved) lagCount++
        lag = c.starved
        if (!c.playing) {
            // transport paused: nothing to stage; keep the queue as is
            return status()
        }
        // what the device did with the staged phrases (applied_slot/applied_bar from CLOCK)
        if (c.appliedSlot >= 0 && (c.appliedBar != lastAppliedBar || c.appliedSlot != lastAppliedSlot)) {
            lastAppliedBar = c.appliedBar
            lastAppliedSlot = c.appliedSlot
            val due = synchronized(uniq) { staged.filter { it.atBar <= c.appliedBar }.toList() }
            if (due.isNotEmpty()) {
                synchronized(uniq) { staged.removeAll(due) }
                applied += due.size
            }
        }
        // refill the look-ahead window
        var guard = 0
        while (staged.size < config.aheadClamped && guard++ < AiProtocol.MAX_ASSIST_SLOTS) {
            val bar = c.bar
            if (nextBar < bar + 1) nextBar = bar + 1
            val atBar = nextBar
            val slot = freeSlot()
            if (slot < 0) break
            if (atBar > bar + AiProtocol.MAX_BARS_DEFAULT) break
            val phrase = generatePhrase()
            if (phrase == null) {
                dropped++
                lastError = "генератор не дал фразу"
                break
            }
            val fed = AiClient.feed(
                device, caps, trk, slot, atBar, config.policy, phrase.bars.coerceAtLeast(1),
                phrase.events, reqStart = req(), timeoutMs = timeoutMs,
            )
            if (!fed.ok) {
                dropped++
                lastError = "FEED: ${fed.error ?: AiProtocol.errName(fed.status)}"
                if (fed.timeout) failures++
                break
            }
            synchronized(uniq) {
                staged.add(StagedPhrase(slot, atBar, generated + 1, phrase.fingerprint, phrase.events.size, phrase.label))
            }
            generated++
            nextBar = atBar + phrase.bars.coerceAtLeast(1)
            if (fed.missed > missed) missed = fed.missed
            // a committed phrase re-arms the device: the starved/lag state is over
            starved = false
            lag = false
        }
        return status()
    }

    /** Soft stop: the device drops the staged phrases, the track keeps the phrase it has. */
    suspend fun stop(): LiveAssistResult {
        val r = AiClient.stop(device, trk, req(), timeoutMs)
        active = false
        synchronized(uniq) { staged.clear() }
        if (!r.ok) {
            lastError = r.error ?: "STOP: ${AiProtocol.errName(r.status)}"
            return LiveAssistResult(false, message = "STOP не подтверждён: ${lastError}; дорожка играет последнюю фразу", error = lastError, status = status())
        }
        val rep = r.reply
        return LiveAssistResult(
            true,
            message = "live-assist выключен: T${(rep?.trk?.takeIf { it >= 0 } ?: trk) + 1}, фраз сыграно ${rep?.phrases ?: 0}, длина ${rep?.length ?: 0} шагов (последняя фраза осталась)",
            status = status(),
        )
    }
}

/**
 * App-level owner of the live-assist session: start / soft stop / manual model change / undo
 * batch, plus the background pump loop the UI and the chat tool both talk to.
 */
class LiveAssistService(
    private val device: AssistantDevice,
    private val generator: LiveAssistGenerator = DefaultLiveAssistGenerator(),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val timeoutMs: Long = 1200,
    private val pumpDelayMs: Long = 60,
) {
    private val mutex = Mutex()
    @Volatile private var session: LiveAssistSession? = null
    @Volatile private var job: Job? = null
    @Volatile var status: LiveAssistStatus = LiveAssistStatus()
        private set
    @Volatile var lastError: String? = null
        private set
    /** Called after every pump (UI refresh); keep it cheap. */
    @Volatile var onUpdate: ((LiveAssistStatus) -> Unit)? = null

    val isOn: Boolean get() = status.on

    private fun publish(st: LiveAssistStatus) {
        status = st
        onUpdate?.let { runCatching { it(st) } }
    }

    private fun stopLoop() {
        job?.cancel()
        job = null
    }

    private fun startLoop() {
        stopLoop()
        job = scope.launch {
            try {
                while (isActive) {
                    delay(pumpDelayMs)
                    val s = session ?: break
                    if (!s.active) break
                    val st = runCatching { s.pump() }.getOrNull()
                    if (st != null) {
                        publish(st)
                    } else {
                        lastError = "pump: ошибка связи с FM-1"
                    }
                    if (s.failures >= 3) {
                        // the phone is gone: the FM-1 keeps the last phrase; we just stop pumping
                        lastError = "FM-1 не отвечает — live-assist остановлен, дорожка играет последнюю фразу"
                        break
                    }
                }
            } finally {
                val s = session
                if (s != null && s.active && s.failures >= 3) {
                    s.stop() // best effort STOP; may time out
                    publish(s.status().copy(lastError = lastError))
                }
            }
        }
    }

    suspend fun start(config: LiveAssistConfig): LiveAssistResult = mutex.withLock {
        stopLoop()
        val capsRes = AiClient.caps(device)
        val caps = capsRes.caps
        if (caps == null) {
            val e = capsRes.error ?: AI_UNAVAILABLE
            lastError = e
            publish(LiveAssistStatus(modelId = config.modelId, lastError = e))
            return@withLock LiveAssistResult(false, error = e, status = status)
        }
        val s = LiveAssistSession(device, caps, generator, config, timeoutMs)
        val r = s.start()
        if (r.ok) {
            session = s
            lastError = null
            publish(r.status)
            startLoop()
        } else {
            lastError = r.error
            publish(r.status.copy(lastError = r.error))
        }
        r.copy(status = status)
    }

    suspend fun stop(): LiveAssistResult = mutex.withLock {
        stopLoop()
        val s = session
        session = null
        if (s == null) {
            publish(LiveAssistStatus())
            return@withLock LiveAssistResult(true, message = "live-assist и так выключен", status = status)
        }
        val r = s.stop()
        if (!r.ok) lastError = r.error
        publish(s.status())
        r.copy(status = status)
    }

    /** Changes the model by hand: the assist restarts on the same track with the new model. */
    suspend fun setModel(config: LiveAssistConfig): LiveAssistResult {
        val cur = status
        val cfg = config.copy(trk = if (config.trk < 0 && cur.trk >= 0) cur.trk else config.trk)
        if (job != null) stop()
        val r = start(cfg)
        return if (r.ok) r.copy(message = "модель заменена: ${cfg.modelLabel}") else r
    }

    suspend fun pumpOnce(): LiveAssistStatus {
        val s = session ?: return status
        if (!s.active) return status
        val st = s.pump()
        publish(st)
        return st
    }

    suspend fun undoBatch(count: Int = 0, req: Int = 70): AiClient.UndoBatchOutcome {
        val capsRes = AiClient.caps(device)
        val caps = capsRes.caps
            ?: return AiClient.UndoBatchOutcome(false, error = capsRes.error ?: AI_UNAVAILABLE, timeout = capsRes.reply?.timeout == true)
        return AiClient.undoBatch(device, caps, count, req, timeoutMs)
    }
}
