package fm1.core

import ai.koog.agents.core.tools.SimpleTool
import ai.koog.agents.core.tools.ToolArgs
import ai.koog.agents.core.tools.ToolRegistry
import ai.koog.agents.core.tools.annotations.LLMDescription
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * The Koog tools the FM-1 assistant may call, and the per-turn gate every call passes through.
 *
 * v1 tools only touch the FM-1 through [AssistantDevice]: buttons, encoders, notes, MASTER,
 * PLAY/STOP, release-all, status and events. There are no tools for flashing, installing, changing
 * the library, shell, files or the network. Every call — including connect/status/wait — counts
 * against [maxOps] (250); once the budget is spent the tool returns the limit message instead of
 * acting, so the model has to ask the user before doing more.
 *
 * Extension point for phase 2 (LOOM-8 Control/LCP, bit patterns/scenes, sample bank): LCP tools live
 * in AssistantLcpTools.kt / AssistantLcpMenuTools.kt; phase 2B (sample bank) follows the same pattern
 * (suspend methods on AssistantDevice + tool classes here). The chat, sessions and UI stay unchanged.
 */
class AssistantToolSet(
    val device: AssistantDevice,
    val maxOps: Int = DEFAULT_MAX_OPS,
    bankInbox: java.io.File? = null,
    recordingsDir: java.io.File? = null,
    reviewDir: java.io.File? = null,
    audio: AudioAnalysisConfig? = null,
    audioPost: AudioPost? = null,
    templates: TemplateCatalog? = null,
    sampleGenerator: SampleGenerator? = null,
    patternGenerator: PatternGenerator? = null,
    patternStore: GeneratedPatternStore? = null,
    textureGenerator: TextureGenerator? = null,
    textureLocalReady: Boolean = textureGenerator != null,
    sfxBackend: SfxBackend? = null,
    /** Wiki manuals (LOOM-8, FM-1, SHRUB); null = not loaded -> manual tools answer honestly. */
    val manuals: ManualLibrary? = null,
    /** Per-session cache of sections already read by fm1_manual_read (LRU + character budget). */
    val manualCache: ManualReadCache = ManualReadCache(),
    /** Local MIDI loop library (filesDir/loops); null = loop tools cannot save/load (honest error). */
    val loopLibrary: MidiLoopLibrary? = null,
    /** On-device MidiMus-GPT v2 loop model (ONNX); null when not wired (honest tool error). */
    val midiLoopGenerator: MidiLoopModel? = null,
    /**
     * Production gate (AssistantAgent.runTurn sets true): a destructive call is held as a
     * «План → Подтвердить» card and nothing is written until [confirmPending]; direct construction
     * in unit tests leaves it off so the tools can be exercised without the dialog.
     */
    val gated: Boolean = false,
    /** Stage 3: directory of the generated library/queue (filesDir/generated); null = stage-3 tools answer honestly. */
    val stage3Dir: java.io.File? = null,
    /** Stage 3: kit layout parsed from assets/samples/kitdata.json; null = fm1_kit_build is unavailable. */
    val kitLayout: KitLayout? = null,
    /** Stage 4: directory for `shrub_arrangement action=export` (.mid for SHRUB IMPORT SEQ); null -> system temp. */
    val shrubDir: java.io.File? = null,
    /** Stage 4: SHRUB channel setup (IN CH, DRUM CH, BASS CH, OUT CH); default 1 / 10 / 2 / 1. */
    var shrubChannels: ShrubChannels = ShrubChannels(),
    /** Stage 7: the app's persistent live-assist service (one session per track); null = a local one is made. */
    val liveAssist: LiveAssistService? = null,
) {
    /** Stage 4: what we know about SHRUB right now (preset/seq/drum/transport/BPM) from calls and MIDI IN. */
    val shrubState = ShrubStateTracker()
    val bank = BankSession(device, bankInbox)
    /** On-device drum sample generator (app TinyGrooveEngine); null when not wired (honest tool error). */
    val sampleGenerator: SampleGenerator? = sampleGenerator
    /** On-device Magenta drum pattern generator (app MagentaPatternEngine); null when not wired. */
    val patternGenerator: PatternGenerator? = patternGenerator
    /** On-device TinyAudio-MF texture generator (app TinyAudioEngine); null when not wired. */
    val textureGenerator: TextureGenerator? = textureGenerator
    /** True only when the TinyAudio-MF model files are present and verified (engine auto mode). */
    val textureLocalReady: Boolean = textureLocalReady
    /** Cloud Stable Audio 3 backend (sa3cpp or fal), built from Settings; null when not configured. */
    val sfxBackend: SfxBackend? = sfxBackend
    /** Session store of generated patterns (magenta-<uuid>) readable by fm1_template_apply. */
    val patternStore: GeneratedPatternStore = patternStore ?: GeneratedPatternStore(null)
    /** Last generated MIDI loop id + a small in-memory cache so loop tools work without a library dir in tests. */
    @Volatile var lastLoopId: String? = null
    private val recentLoops = LinkedHashMap<String, MidiLoop>()

    fun rememberLoop(loop: MidiLoop) {
        lastLoopId = loop.id
        synchronized(recentLoops) {
            recentLoops[loop.id] = loop
            while (recentLoops.size > 8) {
                val oldest = recentLoops.keys.firstOrNull() ?: break
                recentLoops.remove(oldest)
            }
        }
    }
    private val loopSequencers = ArrayList<MidiLoopSource>()

    fun rememberedLoop(id: String): MidiLoop? = synchronized(recentLoops) { recentLoops[id] }

    /** Registers an active sequencer so `fm1_midi_loop_stop` can release its held notes. */
    fun registerSounding(seq: MidiLoopSource) {
        synchronized(loopSequencers) { if (loopSequencers.none { it === seq }) loopSequencers += seq }
    }

    fun unregisterSounding(seq: MidiLoopSource) {
        synchronized(loopSequencers) { loopSequencers.removeAll { it === seq } }
    }

    /** Sends note-off for every note the loop tools currently hold on [channel] (or all channels). */
    suspend fun releaseLoopSounding(channel: Int? = null): Int {
        val seqs = synchronized(loopSequencers) { loopSequencers.toList() }
        var released = 0
        for (s in seqs) released += s.releaseSounding(channel)
        return released
    }
    /** Bundled LOOM-8 template catalog (assets/templates); injectable for tests. */
    val templates: TemplateCatalog = templates ?: TemplateCatalog.fromResources()
    /** Model/credentials and WAV directories for the audio tools; defaults keep old call sites source-compatible. */
    val audioConfig: AudioAnalysisConfig = audio ?: AudioAnalysisConfig(inbox = bankInbox, recordings = recordingsDir, review = reviewDir)
    /** HTTP POST used by the audio tool; injectable so tests never touch the network. */
    val audioPost: AudioPost = audioPost ?: { url, body, headers, maxBytes, readTimeoutMs ->
        Http.postJson(url, body, headers, maxBytes, connectTimeoutMs = 30000, readTimeoutMs = readTimeoutMs)
    }
    private val lock = Any()
    private var ops = 0
    private var approvedKey: String? = null
    private var pendingCard: DestructiveCard? = null
    private var pendingRun: (suspend () -> String)? = null
    private var rollbackPoint: SafetySnapshot? = null
    private val _traces = ArrayList<ToolTrace>()
    private val callCounts = HashMap<String, Int>()
    private var lcpUnavailableLatch = false

    /** Every tool call made so far this turn, oldest first (for the chat's traces under the reply). */
    val traces: List<ToolTrace> get() = synchronized(lock) { _traces.toList() }

    val connect = Fm1ConnectTool(this)
    val disconnect = Fm1DisconnectTool(this)
    val status = Fm1StatusTool(this)
    val events = Fm1EventsTool(this)
    val button = Fm1ButtonTool(this)
    val turn = Fm1TurnTool(this)
    val note = Fm1NoteTool(this)
    val play = Fm1PlayTool(this)
    val stop = Fm1StopTool(this)
    val master = Fm1MasterTool(this)
    val releaseAll = Fm1ReleaseAllTool(this)
    val wait = Fm1WaitTool(this)

    // Phase 2A: LOOM-8 Control (LCP v1) tools.
    val lcpStatus = Fm1LcpStatusTool(this)
    val lcpGetState = Fm1LcpGetStateTool(this)
    val lcpMenu = Fm1LcpMenuTool(this)
    val lcpMenuAction = Fm1LcpMenuActionTool(this)
    val lcpConfirm = Fm1LcpConfirmTool(this)
    val lcpUiNav = Fm1LcpUiNavTool(this)
    val lcpParamSet = Fm1LcpParamSetTool(this)
    val lcpParamDelta = Fm1LcpParamDeltaTool(this)
    val lcpParamOptions = Fm1LcpParamOptionsTool(this)
    val lcpSelectTrack = Fm1LcpSelectTrackTool(this)
    val lcpTransport = Fm1LcpTransportTool(this)
    val lcpTempo = Fm1LcpTempoTool(this)
    val lcpSceneSelect = Fm1LcpSceneSelectTool(this)
    val lcpSceneCreate = Fm1LcpSceneCreateTool(this)
    val lcpSceneClear = Fm1LcpSceneClearTool(this)
    val lcpScenePage = Fm1LcpScenePageTool(this)
    val lcpPresetStep = Fm1LcpPresetStepTool(this)
    val lcpRecordSet = Fm1LcpRecordSetTool(this)
    val lcpMuteSet = Fm1LcpMuteSetTool(this)
    val lcpBrainKey = Fm1LcpBrainKeyTool(this)
    val lcpPatternSelect = Fm1LcpPatternSelectTool(this)
    val lcpPatternClear = Fm1LcpPatternClearTool(this)
    val lcpPatternClone = Fm1LcpPatternCloneTool(this)
    val lcpPatternLength = Fm1LcpPatternLenTool(this)
    val lcpClipPaste = Fm1LcpClipPasteTool(this)
    val lcpStepToggle = Fm1LcpStepToggleTool(this)
    val lcpTrackSteps = Fm1LcpTrackStepsTool(this)
    val lcpDrumSteps = Fm1LcpDrumStepsTool(this)
    val lcpDrumStepToggle = Fm1LcpDrumStepToggleTool(this)
    val lcpProjectList = Fm1LcpProjectListTool(this)
    val lcpProjectSave = Fm1LcpProjectSaveTool(this)
    val lcpProjectLoad = Fm1LcpProjectLoadTool(this)
    val lcpSongPlay = Fm1LcpSongPlayTool(this)
    val lcpSongEditSlot = Fm1LcpSongEditSlotTool(this)
    val lcpSongAction = Fm1LcpSongActionTool(this)
    val lcpSongStop = Fm1LcpSongStopTool(this)

    // Phase 2B: LOOM-8 sample bank tools.
    val bankInfo = Fm1BankInfoTool(this)
    val bankRead = Fm1BankReadTool(this)
    val bankListStaged = Fm1BankListStagedTool(this)
    val bankPlanAdd = Fm1BankPlanAddTool(this)
    val bankPlanRemove = Fm1BankPlanRemoveTool(this)
    val bankPlanReplace = Fm1BankPlanReplaceTool(this)
    val bankCommit = Fm1BankCommitTool(this)
    val bankAbort = Fm1BankAbortTool(this)

    // Phase 3: cloud audio analysis of a WAV from the Samples inbox / preview recordings, and self-review.
    val audioAnalyze = Fm1AudioAnalyzeTool(this)
    val reviewAudio = Fm1ReviewAudioTool(this)

    // Phase 3B: original LOOM-8 templates (single-project .loom8 restore into slot 1).
    val templateList = Fm1TemplateListTool(this)
    val templatePlan = Fm1TemplatePlanTool(this)
    val templateApply = Fm1TemplateApplyTool(this)

    // Phase 4: raw MIDI (notes/CC/listen; LOOM-8 Control step record).
    val midiNote = Fm1MidiNoteTool(this)
    val midiCc = Fm1MidiCcTool(this)
    val midiRecordSteps = Fm1MidiRecordStepsTool(this)
    val midiListen = Fm1MidiListenTool(this)

    // Phase 3a (on-device): tinygroove ONNX drum sample generation into the Samples inbox.
    val sampleGenerate = Fm1SampleGenerateTool(this)

    // Phase 3b (on-device): Magenta.js MusicVAE drums_2bar_lokl_small pattern generation.
    val patternGenerate = Fm1PatternGenerateTool(this)

    // Phase 3c: textures (TinyAudio-MF on-device / Stable Audio 3 cloud) into the Samples inbox.
    val textureGenerate = Fm1TextureGenerateTool(this)

    // Stage 2 (beta.9): on-device MIDI loops (Drums Edge / MidiMus-GPT v2) — manual model choice.
    val midiLoopGenerate = Fm1MidiLoopGenerateTool(this)
    val midiLoopPlay = Fm1MidiLoopPlayTool(this)
    val midiLoopStop = Fm1MidiLoopStopTool(this)

    // Stage 3 (beta.10): pack generation into the local library + kit from generated pads.
    val samplePackGenerate = Fm1SamplePackGenerateTool(this)
    val kitBuild = Fm1KitBuildTool(this)
    val generatedLibrary = Fm1GeneratedLibraryTool(this)

    // Stage 4 (beta.11): SHRUB MIDI profile (Appendix C CC map, NRPN, PC, transport, seq/drum, macros, clock, listen, arrangement).
    val shrubCc = ShrubCcTool(this)
    val shrubNrpn = ShrubNrpnTool(this)
    val shrubProgram = ShrubProgramTool(this)
    val shrubTransport = ShrubTransportTool(this)
    val shrubSeqSelect = ShrubSeqSelectTool(this)
    val shrubDrumPattern = ShrubDrumPatternTool(this)
    val shrubMacro = ShrubMacroTool(this)
    val shrubClock = ShrubClockTool(this)
    val shrubListen = ShrubListenTool(this)
    val shrubArrangement = ShrubArrangementTool(this)

    // Stage 4 (beta.11): SHRUB MIDI profile (Appendix C CC map, NRPN, PC, transport, seq/drum, macros, clock, listen, arrangement).
    /** Stage 6 (beta.13): last source phrase context read by GET PHRASE / library (for develop + A/B). */
    @Volatile var lastSourceContext: LoopContext? = null
    /** Stage 6: last «исходник + развитие» pair saved to the library (A/B switch + diff). */
    @Volatile var lastPair: LoopPair? = null
    /** Stage 6: last A/B diff «что изменилось». */
    @Volatile var lastDiff: LoopDiff? = null
    /** Stage 6: last developed loop (result side of the A/B pair). */
    @Volatile var lastDevelopedLoop: MidiLoop? = null

    // Stage 5 (beta.12): LOOM-8 AI v1 (CAPS/APPEND PHRASE/UNDO LAST/TRACK INFO, USB-MIDI, LOOM-8 AI fork).
    val aiAppend = Fm1AiAppendTool(this)
    val aiUndo = Fm1AiUndoTool(this)
    val aiTrackInfo = Fm1AiTrackInfoTool(this)

    // Stage 6 (beta.13): continuation/variation — GET PHRASE, develop (continuation/variation/new), A/B diff.
    val aiGetPhrase = Fm1AiGetPhraseTool(this)
    val aiDevelop = Fm1AiDevelopTool(this)
    val aiAbDiff = Fm1AiAbDiffTool(this)

    // Stage 7 (beta.14): live assist (AI v2 ASSIST ON/OFF, FEED PHRASE, CLOCK, STOP, UNDO batch).
    // The app hands in its own persistent [LiveAssistService] (so the assist survives a chat turn);
    // a toolset built directly (tests) gets a local one bound to the same device.
    val liveAssistService: LiveAssistService = liveAssist
        ?: LiveAssistService(device, DefaultLiveAssistGenerator { midiLoopGenerator })
    val aiAssist = Fm1AiAssistTool(this)

    // Stage 1: wiki manuals (outline/read/search + citation check, no embeddings).
    val manualOutline = Fm1ManualOutlineTool(this)
    val manualRead = Fm1ManualReadTool(this)
    val manualSearch = Fm1ManualSearchTool(this)

    val tools: List<SimpleTool<*>> = listOf(
        manualOutline, manualRead, manualSearch,
        connect, disconnect, status, events, button, turn, note, play, stop, master, releaseAll, wait,
        lcpStatus, lcpGetState, lcpMenu, lcpMenuAction, lcpConfirm, lcpUiNav,
        lcpParamSet, lcpParamDelta, lcpParamOptions, lcpSelectTrack, lcpTransport, lcpTempo,
        lcpSceneSelect, lcpSceneCreate, lcpSceneClear, lcpScenePage, lcpPresetStep, lcpRecordSet, lcpMuteSet, lcpBrainKey,
        lcpPatternSelect, lcpPatternClear, lcpPatternClone, lcpPatternLength, lcpClipPaste,
        lcpStepToggle, lcpTrackSteps, lcpDrumSteps, lcpDrumStepToggle,
        lcpProjectList, lcpProjectSave, lcpProjectLoad,
        lcpSongPlay, lcpSongEditSlot, lcpSongAction, lcpSongStop,
        bankInfo, bankRead, bankListStaged, bankPlanAdd, bankPlanRemove, bankPlanReplace, bankCommit, bankAbort,
        audioAnalyze, reviewAudio,
        templateList, templatePlan, templateApply,
        midiNote, midiCc, midiRecordSteps, midiListen,
        sampleGenerate,
        patternGenerate,
        textureGenerate,
        midiLoopGenerate, midiLoopPlay, midiLoopStop,
        samplePackGenerate, kitBuild, generatedLibrary,
        shrubCc, shrubNrpn, shrubProgram, shrubTransport, shrubSeqSelect, shrubDrumPattern, shrubMacro, shrubClock, shrubListen, shrubArrangement,
        aiAppend, aiUndo, aiTrackInfo,
        aiGetPhrase, aiDevelop, aiAbDiff,
        aiAssist,
    )

    fun registry(): ToolRegistry = ToolRegistry { for (t in tools) tool(t) }

    /** Counts one call, enforces the limit, catches tool failures and records the trace. */
    suspend fun track(tool: String, args: String, work: suspend () -> String): String {
        val n = synchronized(lock) { ops++ }
        val key = tool + "\u0000" + args
        val guard = synchronized(lock) {
            when {
                n >= maxOps -> null
                tool.startsWith("fm1_lcp_") && lcpUnavailableLatch ->
                    "$LCP_UNAVAILABLE. LCP уже подтверждён недоступным в этом ходе — не повторяй LCP-инструменты; " +
                        "сообщи пользователю, что для шагов/темпа/паттернов нужна LOOM-8 Control (0.47)."
                tool !in REPEAT_EXEMPT && (callCounts[key] ?: 0) >= 2 ->
                    "повторный вызов $tool с теми же аргументами без прогресса остановлен (3-й раз). " +
                        "Не повторяй его; измени план или ответь пользователю."
                else -> null
            }
        }
        // Safety gate (production only): a destructive call is not executed. It is returned to the
        // model as a «План → Подтвердить» card with an auto-snapshot for «Откатить»; only
        // [confirmPending] (the UI button) runs the held call.
        if (guard == null && n < maxOps && gated && ToolSafety.wouldMutate(tool, args)) {
            val preApproved = synchronized(lock) { val a = approvedKey == key; if (a) approvedKey = null; a }
            if (!preApproved) {
                val snap = runCatching { SafetySnapshot(device.snapshot(), device.lcpState(), System.currentTimeMillis(), aiUndo = tool == "fm1_ai_append" || tool == "fm1_ai_develop") }.getOrNull()
                val card = DestructiveCard(
                    id = "card-$n-$tool", tool = tool, argsJson = args,
                    targets = ToolSafety.targets(tool, args, snap?.snapshot),
                    summary = "Изменение на FM-1: $tool ${args.take(200)}",
                    snapshot = snap, createdAt = System.currentTimeMillis(),
                )
                val text = card.toJson()
                synchronized(lock) {
                    pendingCard = card
                    pendingRun = work
                    _traces += ToolTrace(tool, args, text.take(2000))
                }
                return text
            }
        }
        val result = when {
            n >= maxOps -> "Device operation limit reached ($maxOps). Ask the user before continuing."
            guard != null -> guard
            else -> try {
                work()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                "error: ${(e.message ?: e::class.simpleName ?: "unknown").take(200)}"
            }
        }
        synchronized(lock) {
            if (guard == null && n < maxOps && tool !in REPEAT_EXEMPT) callCounts[key] = (callCounts[key] ?: 0) + 1
            if (tool.startsWith("fm1_lcp_") && (result.contains(LCP_UNAVAILABLE) || result.contains("\"available\":false"))) {
                lcpUnavailableLatch = true
            }
            _traces += ToolTrace(tool, args, result.take(2000))
        }
        return result
    }

    /** The destructive card waiting for the user, if any (nothing has been written yet). */
    val pending: DestructiveCard? get() = synchronized(lock) { pendingCard }
    /** Snapshot that «Откатить» will restore, if a confirmed destructive call was made. */
    val rollbackAvailable: Boolean get() = synchronized(lock) { rollbackPoint != null }

    /**
     * Runs the call held by the «План → Подтвердить» card (the UI «Подтвердить» button). The
     * snapshot taken when the card was created becomes the rollback point.
     */
    suspend fun confirmPending(): String {
        val held = synchronized(lock) {
            val c = pendingCard ?: return "нет плана, ожидающего подтверждения"
            val r = pendingRun
            pendingCard = null
            pendingRun = null
            c to r
        }
        val (card, run) = held
        if (run == null) return "план ${card.id} не может быть выполнен (вызов потерян)"
        val result = try {
            run()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            "error: ${(e.message ?: e::class.simpleName ?: "unknown").take(200)}"
        }
        synchronized(lock) {
            if (card.snapshot != null) rollbackPoint = card.snapshot
            _traces += ToolTrace(card.tool + "#confirm", card.argsJson, result.take(2000))
        }
        return result
    }

    /** «Откатить»: re-applies the snapshot taken before the last confirmed destructive call. */
    suspend fun rollbackLast(): String {
        val snap = synchronized(lock) { rollbackPoint } ?: return "откат недоступен: не было подтверждённых destructive-действий"
        val res = snap.restore(device)
        synchronized(lock) {
            rollbackPoint = null
            _traces += ToolTrace("rollback", "{}", res.take(2000))
        }
        return res
    }

    /** Drops the held call without executing it (the user dismissed the card). */
    fun dismissPending(): Boolean = synchronized(lock) {
        val had = pendingCard != null
        pendingCard = null
        pendingRun = null
        had
    }

    companion object {
        /**
         * Per-turn tool-call budget: 250 operations, enough to build a multi-minute track with loops
         * in one user turn. Under Koog 0.5.4 SINGLE_RUN_SEQUENTIAL the agent needs
         * `3 + 2*250 = 503` iterations ([AssistantAgent.DEFAULT_MAX_ITERATIONS]) to actually reach
         * all 250 sequential calls.
         */
        const val DEFAULT_MAX_OPS = 250
        /**
         * Read-only / polling tools and mutation tools whose identical repetition is harmless:
         * they may legitimately be called several times in one turn while state converges.
         * Mutation tools stay under the repeat guard (3rd identical call is refused).
         */
        val REPEAT_EXEMPT = setOf(
            "fm1_status", "fm1_events", "fm1_wait", "fm1_connect",
            "fm1_lcp_status", "fm1_lcp_get_state", "fm1_lcp_menu",
            "fm1_lcp_drum_steps", "fm1_lcp_track_steps", "fm1_lcp_project_list",
            "fm1_lcp_param_options",
            "fm1_midi_listen",
            "fm1_ai_track_info", "fm1_ai_get_phrase", "fm1_ai_ab_diff",
        )
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = false; explicitNulls = false }
        fun snapshotJson(s: DeviceSnapshot): String = json.encodeToString(DeviceSnapshot.serializer(), s)
        fun eventsText(events: List<AssistantEvent>): String = events.joinToString("\n") { "[${it.kind}] ${it.text}" }
        fun unsupported(s: DeviceSnapshot, what: String): String =
            if (s.isX0x) "unsupported by x0x firmware (notes and start/stop only): $what"
            else "unsupported by this firmware: $what"
    }
}

/** A tool with no arguments. */
abstract class AssistantNoArgTool(
    protected val set: AssistantToolSet,
    private val toolName: String,
    private val toolDescription: String,
) : SimpleTool<ToolArgs.Empty>() {
    override val argsSerializer: KSerializer<ToolArgs.Empty> = ToolArgs.Empty.serializer()
    override val name: String get() = toolName
    override val description: String get() = toolDescription
    final override suspend fun doExecute(args: ToolArgs.Empty): String = set.track(name, "{}") { run() }
    protected abstract suspend fun run(): String
}

/** A tool with a typed, serializable argument object. */
abstract class AssistantArgsTool<T : ToolArgs>(protected val set: AssistantToolSet) : SimpleTool<T>() {
    protected open fun summary(args: T): String = "{}"
    final override suspend fun doExecute(args: T): String = set.track(name, summary(args)) { run(args) }
    protected abstract suspend fun run(args: T): String
}

@LLMDescription("Connects to the FM-1 over USB-MIDI (other app links are released first) and returns the device snapshot: firmware, capabilities and what the device currently shows.")
class Fm1ConnectTool(set: AssistantToolSet) : AssistantNoArgTool(set, "fm1_connect", "Connect to the FM-1 over USB-MIDI and return its snapshot.") {
    override suspend fun run(): String {
        val s = set.device.connect()
        if (!s.connected) return "FM-1 not found on USB-MIDI; make sure it is plugged in and switched on, then try fm1_connect again."
        return AssistantToolSet.snapshotJson(s)
    }
}

@LLMDescription("Releases held buttons/keys and closes the USB-MIDI link to the FM-1 without changing its state.")
class Fm1DisconnectTool(set: AssistantToolSet) : AssistantNoArgTool(set, "fm1_disconnect", "Release held controls and close the link to the FM-1.") {
    override suspend fun run(): String {
        runCatching { set.device.releaseAll() }
        set.device.disconnect()
        return "disconnected"
    }
}

@LLMDescription("Returns the connected FM-1 snapshot (firmware, capabilities, screen text, input/lights, playing/tempo) plus the most recent device events.")
class Fm1StatusTool(set: AssistantToolSet) : AssistantNoArgTool(set, "fm1_status", "Read the FM-1 snapshot and recent events.") {
    override suspend fun run(): String {
        val s = set.device.snapshot()
        if (!s.connected) return "not connected; call fm1_connect first"
        val events = set.device.drainEvents().takeLast(8)
        val head = AssistantToolSet.snapshotJson(s)
        return if (events.isEmpty()) head else head + "\nrecent events:\n" + AssistantToolSet.eventsText(events)
    }
}

@LLMDescription("Returns and clears the device events since the last call (up to 20), followed by the current snapshot.")
class Fm1EventsTool(set: AssistantToolSet) : AssistantNoArgTool(set, "fm1_events", "Read new events from the FM-1 and the current snapshot.") {
    override suspend fun run(): String {
        val events = set.device.drainEvents().takeLast(20)
        val s = set.device.snapshot()
        val body = if (events.isEmpty()) "no new events" else AssistantToolSet.eventsText(events)
        return body + "\nsnapshot: " + (if (s.connected) AssistantToolSet.snapshotJson(s) else "not connected; call fm1_connect first")
    }
}

@Serializable
data class Fm1ButtonArgs(
    @property:LLMDescription("Face button name: OCT-, OCT+, FX, SCL, ENV, LFO, EDIT, GLO, HOME, SAVE, ARP, SEQ, PLAY, REC")
    val button: String,
    @property:LLMDescription("How long to hold the button, milliseconds 20..2000 (default 80)")
    val holdMs: Int = 80,
) : ToolArgs

@LLMDescription("Presses and releases one face button of the FM-1 (LOOM-8 LC remote; x0x does not accept buttons).")
class Fm1ButtonTool(set: AssistantToolSet) : AssistantArgsTool<Fm1ButtonArgs>(set) {
    override val argsSerializer: KSerializer<Fm1ButtonArgs> = Fm1ButtonArgs.serializer()
    override val name: String = "fm1_button"
    override val description: String = "Press and release a face button of the FM-1 for holdMs milliseconds. LOOM-8 only."
    override fun summary(args: Fm1ButtonArgs) = """{"button":"${args.button}","holdMs":${args.holdMs}}"""
    override suspend fun run(args: Fm1ButtonArgs): String {
        val id = TutorPipeline.buttonId(args.button)
            ?: return "unknown button '${args.button}'. Valid: ${TutorPipeline.BUTTON_IDS.keys.joinToString(", ")}"
        val hold = args.holdMs.coerceIn(20, 2000)
        if (!set.device.press(id, true)) return AssistantToolSet.unsupported(set.device.snapshot(), "button ${args.button}")
        delay(hold.toLong())
        set.device.press(id, false)
        return "pressed ${TutorPipeline.buttonLabel(id) ?: args.button} for $hold ms"
    }
}

@Serializable
data class Fm1TurnArgs(
    @property:LLMDescription("Knob/encoder name: SELECT, PRESET, ALGO, K1, K2, K3, K4")
    val knob: String,
    @property:LLMDescription("Detents to turn: positive clockwise, negative counter-clockwise (-32..32). 0 is a no-op.")
    val clicks: Int,
) : ToolArgs

@LLMDescription("Turns a knob or encoder of the FM-1 by a number of detents (LOOM-8 LC remote; x0x does not accept encoders).")
class Fm1TurnTool(set: AssistantToolSet) : AssistantArgsTool<Fm1TurnArgs>(set) {
    override val argsSerializer: KSerializer<Fm1TurnArgs> = Fm1TurnArgs.serializer()
    override val name: String = "fm1_turn"
    override val description: String = "Turn a knob/encoder of the FM-1 by clicks detents (-32..32; 0 is a no-op). LOOM-8 only."
    override fun summary(args: Fm1TurnArgs) = """{"knob":"${args.knob}","clicks":${args.clicks}}"""
    override suspend fun run(args: Fm1TurnArgs): String {
        val id = TutorPipeline.knobId(args.knob)
            ?: return "unknown knob '${args.knob}'. Valid: ${TutorPipeline.KNOB_IDS.keys.joinToString(", ")}"
        val clicks = args.clicks.coerceIn(-32, 32)
        if (clicks == 0) return "no-op: 0 clicks on ${args.knob.trim().uppercase()}"
        if (!set.device.turn(id, clicks)) return AssistantToolSet.unsupported(set.device.snapshot(), "turn ${args.knob}")
        return "turned ${args.knob.trim().uppercase()} by $clicks"
    }
}

@Serializable
data class Fm1NoteArgs(
    @property:LLMDescription("Note name on the FM-1 keyboard, F3..G5 (e.g. C4, F#3)")
    val note: String,
    @property:LLMDescription("Hold length in milliseconds, 20..2000 (default 120)")
    val durationMs: Int = 120,
    @property:LLMDescription("MIDI velocity 0..127 (default 100). Note: the physical MIDI transport currently always sends velocity 100; other values are validated but not applied.")
    val velocity: Int = 100,
) : ToolArgs

@LLMDescription("Plays one note on the FM-1 keyboard (F3..G5), held for durationMs milliseconds. The physical MIDI transport currently always sends velocity 100; the velocity argument is validated (0..127) but not varied.")
class Fm1NoteTool(set: AssistantToolSet) : AssistantArgsTool<Fm1NoteArgs>(set) {
    override val argsSerializer: KSerializer<Fm1NoteArgs> = Fm1NoteArgs.serializer()
    override val name: String = "fm1_note"
    override val description: String = "Play one note F3..G5 for durationMs (20..2000 ms). Velocity is validated 0..127 but the physical transport currently sends only the fixed velocity 100."
    override fun summary(args: Fm1NoteArgs) = """{"note":"${args.note}","durationMs":${args.durationMs},"velocity":${args.velocity}}"""
    override suspend fun run(args: Fm1NoteArgs): String {
        val id = TutorNote.keyId(args.note)
            ?: return "unknown note '${args.note}'. Use F3..G5 (e.g. C4, F#3)."
        if (args.velocity !in 0..127) return "velocity must be 0..127, got ${args.velocity}"
        val duration = args.durationMs.coerceIn(20, 2000)
        if (!set.device.press(id, true)) return AssistantToolSet.unsupported(set.device.snapshot(), "note ${args.note}")
        delay(duration.toLong())
        set.device.press(id, false)
        val name = TutorNote.normalize(args.note) ?: args.note
        return if (args.velocity == 100) "played $name for $duration ms at velocity 100"
        else "played $name for $duration ms at velocity 100 (fixed by the MIDI transport; requested velocity ${args.velocity} is not applied)"
    }
}

@LLMDescription("Starts playback on the FM-1: LC PLAY on LOOM-8, MIDI Start (0xFA) on x0x.")
class Fm1PlayTool(set: AssistantToolSet) : AssistantNoArgTool(set, "fm1_play", "Start playback on the FM-1.") {
    override suspend fun run(): String {
        if (!set.device.play()) return AssistantToolSet.unsupported(set.device.snapshot(), "play")
        return "started playback"
    }
}

@LLMDescription("Stops playback on the FM-1: LC PLAY on LOOM-8, MIDI Stop (0xFC) on x0x.")
class Fm1StopTool(set: AssistantToolSet) : AssistantNoArgTool(set, "fm1_stop", "Stop playback on the FM-1.") {
    override suspend fun run(): String {
        if (!set.device.stop()) return AssistantToolSet.unsupported(set.device.snapshot(), "stop")
        return "stopped playback"
    }
}

@Serializable
data class Fm1MasterArgs(
    @property:LLMDescription("MASTER value 0..4096, or 4097 to give the knob back to the physical pot")
    val value: Int,
) : ToolArgs

@LLMDescription("Sets the MASTER knob value on LOOM-8 (LC remote): 0..4096, or 4097 to hand it back to the physical pot. x0x has no MASTER control.")
class Fm1MasterTool(set: AssistantToolSet) : AssistantArgsTool<Fm1MasterArgs>(set) {
    override val argsSerializer: KSerializer<Fm1MasterArgs> = Fm1MasterArgs.serializer()
    override val name: String = "fm1_master"
    override val description: String = "Set MASTER to 0..4096, or 4097 to return it to the pot. LOOM-8 only."
    override fun summary(args: Fm1MasterArgs) = """{"value":${args.value}}"""
    override suspend fun run(args: Fm1MasterArgs): String {
        if (args.value !in 0..4097) return "master value must be 0..4096, or 4097 to return it to the pot"
        if (!set.device.master(args.value)) return AssistantToolSet.unsupported(set.device.snapshot(), "MASTER")
        return if (args.value >= 4097) "MASTER returned to the physical pot" else "MASTER set to ${args.value}"
    }
}

@LLMDescription("Releases every button and key the app is holding, and returns MASTER to the pot on LOOM-8, without closing the link.")
class Fm1ReleaseAllTool(set: AssistantToolSet) : AssistantNoArgTool(set, "fm1_release_all", "Release all held buttons/keys (and MASTER on LOOM-8) without closing the link.") {
    override suspend fun run(): String {
        set.device.releaseAll()
        return "released all held buttons and keys"
    }
}

@Serializable
data class Fm1WaitArgs(
    @property:LLMDescription("Pause in milliseconds, 0..2000")
    val ms: Int,
) : ToolArgs

@LLMDescription("Waits a short time (0..2000 ms) so the FM-1 can settle between steps.")
class Fm1WaitTool(set: AssistantToolSet) : AssistantArgsTool<Fm1WaitArgs>(set) {
    override val argsSerializer: KSerializer<Fm1WaitArgs> = Fm1WaitArgs.serializer()
    override val name: String = "fm1_wait"
    override val description: String = "Pause for ms milliseconds (0..2000) between FM-1 steps."
    override fun summary(args: Fm1WaitArgs) = """{"ms":${args.ms}}"""
    override suspend fun run(args: Fm1WaitArgs): String {
        val ms = args.ms.coerceIn(0, 2000)
        delay(ms.toLong())
        return "waited $ms ms"
    }
}