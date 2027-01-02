package com.toonvank.crate

import android.app.Application
import android.media.AudioTrack
import android.net.Uri
import android.content.SharedPreferences
import fm1.core.AssistantAgent
import fm1.core.AssistantSettings
import fm1.core.AssistantSession
import fm1.core.AssistantSessionStore
import fm1.core.AssistantSummarizer
import fm1.core.AssistantTurn
import fm1.core.Bank
import fm1.core.BankDraft
import fm1.core.BankDraftEditor
import fm1.core.BankDraftPlan
import fm1.core.BankDraftSlot
import fm1.core.BankDraftSummary
import fm1.core.BankDraftUi
import fm1.core.toSummary
import fm1.core.AssistantModelLab
import fm1.core.BankPackPolicy
import fm1.core.PackPolicy
import fm1.core.GeneratedPattern
import fm1.core.DrumsEdge
import fm1.core.MagentaPattern
import fm1.core.PatternGenerateRequest
import fm1.core.AssistantToolSet
import fm1.core.DestructiveCard
import fm1.core.ManualCitations
import fm1.core.ManualLibrary
import fm1.core.ManualReadCache
import fm1.core.ManualStore
import fm1.core.Fm1TextureGenerateArgs
import fm1.core.MidiLoop
import fm1.core.MidiLoopCatalog
import fm1.core.LoopContext
import fm1.core.LoopContinuation
import fm1.core.LoopDiff
import fm1.core.LoopMode
import fm1.core.LoopPair
import fm1.core.PerformanceScene
import fm1.core.PerformanceSceneStore
import fm1.core.PerformanceScenes
import fm1.core.SceneApplyModel
import fm1.core.SceneApplyPlan
import fm1.core.SceneLoopParams
import fm1.core.lastLoopOrNull
import fm1.core.pairLoops
import fm1.core.pairs
import fm1.core.savePair
import fm1.core.toLoop
import fm1.core.AiClient
import fm1.core.AiProtocol
import fm1.core.DefaultLiveAssistGenerator
import fm1.core.LiveAssistConfig
import fm1.core.LiveAssistService
import fm1.core.LiveAssistStatus
import fm1.core.PerformModel
import fm1.core.AiPhraseMapper
import fm1.core.MidiLoopGenerateRequest
import fm1.core.MidiLoopJson
import fm1.core.MidiLoopLibrary
import fm1.core.MidiLoopModels
import fm1.core.MidiLoopOps
import fm1.core.MidiLoopSequencer
import fm1.core.MidiLoopSynth
import fm1.core.MidiMusGenerator
import fm1.core.MidiMusModelStore
import fm1.core.MidiLoopModel
import fm1.core.DrumsEdgeLoopModel
import fm1.core.MidiNoteSpec
import fm1.core.TransportKind
import fm1.core.BankPackPlan
import fm1.core.BankSession
import fm1.core.KitClient
import fm1.core.KitError
import fm1.core.KitImage
import fm1.core.KitKeyChoice
import fm1.core.KitLayout
import fm1.core.KitMaker
import fm1.core.KitSaver
import fm1.core.kitRcText
import fm1.core.StagedSample
import fm1.core.ChatMessage
import fm1.core.ChatSession
import fm1.core.DeviceSnapshot
import fm1.core.Fm1Firmware
import fm1.core.GeneratedPatternStore
import fm1.core.MagentaManifest
import fm1.core.MagentaModelStore
import fm1.core.SessionMeta
import fm1.core.TemplateCatalog
import fm1.core.TinyGrooveCatalog
import fm1.core.GenerationQueue
import fm1.core.GeneratedKit
import fm1.core.GeneratedLibrary
import fm1.core.GeneratedPad
import fm1.core.PackPlanner
import fm1.core.QueueItem
import fm1.core.QueueStatus
import fm1.core.SampleEdits
import fm1.core.Stage3
import fm1.core.TextureGenerateRequest
import fm1.core.TinyGrooveManifest
import fm1.core.TinyGrooveModelStore
import fm1.core.TinyGroovePack
import fm1.core.TinyAudioManifest
import fm1.core.TinyAudioModelStore
import fm1.core.UsbOnlyGuard
import fm1.core.Sa3Defaults
import fm1.core.Waveform
import fm1.core.WaveformData
import fm1.core.Sa3CppBackend
import fm1.core.FalBackend
import fm1.core.SfxBackend
import kotlinx.coroutines.isActive
import fm1.core.Tutor
import fm1.core.mergeSummaryInto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

/** Everything the Assistant tab shows. */
data class AssistantUiState(
    val sessions: List<SessionMeta> = emptyList(),
    val current: ChatSession? = null,
    /** A turn is in flight: the model is thinking / driving the FM-1. */
    val busy: Boolean = false,
    val error: String? = null,
    val device: DeviceSnapshot = DeviceSnapshot(),
    /** Endpoint and API key are usable. */
    val configured: Boolean = false,
    val loaded: Boolean = false,
    /** Sample-bank upload progress/state from fm1_bank_commit (stage: begin/write/header/readback/done/failed). */
    val bankUpload: BankUploadState? = null,
    /** Latest uncommitted bank plan summary (JSON from fm1_bank_plan_*), shown in the Samples panel. */
    val bankPlan: String? = null,
    /** SAF import of a sample into the inbox is running. */
    val samplesBusy: Boolean = false,
    val samplesError: String? = null,
    val samplesMessage: String? = null,
    /** SAF import of a WAV for review_audio (self-review) is running. */
    val reviewBusy: Boolean = false,
    val reviewError: String? = null,
    val reviewMessage: String? = null,
    /** Staged WAV inbox metadata, loaded off the main thread and refreshed after import/delete. */
    val staged: List<StagedSample> = emptyList(),
    val stagedLoading: Boolean = false,
    /** On-demand tinygroove model download (Settings → Assistant → Генеративные модели). */
    val modelBusy: Boolean = false,
    val modelReady: Boolean = false,
    val modelMessage: String? = null,
    val modelError: String? = null,
    /** On-demand Magenta drums checkpoint download (18.5 MB, Settings → Assistant → Генеративные модели). */
    val magentaModelBusy: Boolean = false,
    val magentaModelReady: Boolean = false,
    val magentaModelMessage: String? = null,
    val magentaModelError: String? = null,
    /** On-demand TinyAudio-MF 2 s ONNX export download (128.1 MB, experimental, Settings → Assistant). */
    val tinyAudioModelBusy: Boolean = false,
    val tinyAudioModelReady: Boolean = false,
    val tinyAudioModelMessage: String? = null,
    val tinyAudioModelError: String? = null,
    /** Drum pack generator (TinyGroovePack): pads generated in the background into the Samples inbox (accumulating). */
    val packBusy: Boolean = false,
    val packDone: Int = 0,
    val packTotal: Int = 0,
    val packCurrent: String? = null,
    val packSeed: Long = 0,
    val packMessage: String? = null,
    val packError: String? = null,
    /** Accumulated pack list: several 16-pad generations stay here (16 + 16 = 32), each entry is one staged WAV. */
    val packPads: List<PackPadUi> = emptyList(),
    val packPlaying: String? = null,
    val packPlayingFile: String? = null,
    /** Pack policy chosen for applying the pack to the bank draft. */
    val packPolicy: PackPolicy = PackPolicy.APPEND,
    /** Stage 3: the background queue is paused between slots (state is persisted in queue.json). */
    val packPaused: Boolean = false,
    /** Stage 3: local library of generated pads and kits (JSON + WAVs under filesDir/generated). */
    val libraryPads: List<GeneratedPad> = emptyList(),
    val libraryKits: List<GeneratedKit> = emptyList(),
    /** Stage 3: pack pad whose loop/slices editor is open in Samples. */
    val packEditPadId: String? = null,
    /** Stage 3: result line of the last «Сгенерировать кит» pipeline. */
    val kitPipelineMessage: String? = null,
    /** Stage 3: selected slice for audition (padId:index). */
    val packSlicePlaying: String? = null,
    /** Bluetooth MIDI scan state (FM-1 over BLE). */
    val bleScanning: Boolean = false,
    val bleDevices: List<BleMidiDevice> = emptyList(),
    val bleError: String? = null,
    val bleMessage: String? = null,
    /** Last FM-1 connected over BLE (MAC+name from prefs); enables a "connect again" button. */
    val bleSaved: BleMidiDevice? = null,
    // ---- Samples tab: bank draft (32-slot LOOM-8 sample bank) ----
    /** Reading the bank from FM-1 / building a plan / committing in flight. */
    val bankLoading: Boolean = false,
    val bankError: String? = null,
    val bankMessage: String? = null,
    /** Current bank draft read from the FM-1 (null before «Прочитать банк»). */
    val draft: BankDraft? = null,
    /** Summary of the draft (limits, sizes, diff, warnings); recomputed after every edit. */
    val draftSummary: BankDraftSummary? = null,
    val draftError: String? = null,
    /** Short result note of the last draft action (added samples/factory/breaks/wavetables, discarded). */
    val draftNotice: String? = null,
    /** Slot index selected for the expandable field editor. */
    val draftSelected: Int? = null,
    /** Marked cells (draft slot indices) for the «Заменить выбранные ячейки» pack policy. */
    val draftMarked: Set<Int> = emptySet(),
    /** Draft slot index currently previewed through AudioTrack. */
    val draftPlaying: Int? = null,
    /** Decoded waveform peaks of the selected draft slot for the visual loop/slice editor (null until loaded). */
    val draftWave: WaveformData? = null,
    /** Cache key of [draftWave] (slot identity/kind/file/rate); changed -> reload peaks. */
    val draftWaveKey: String? = null,
    /** Prepared bank plan from the draft awaiting explicit confirmation (nothing is written yet). */
    val bankPlanPending: BankDraftPlan? = null,
    // ---- Samples tab: «Make a kit» (kitdata.json + KIT_NAMES/KIT_GET/KIT_PUT, user kits K1..K8) ----
    /** Kit layout + factory kits parsed from assets/samples/kitdata.json (null until [AssistantManager.kitRefresh]). */
    val kitLayout: KitLayout? = null,
    /** Names of the 8 user kits K1..K8 from KIT_NAMES ("" = empty slot). */
    val kitNames: List<String> = emptyList(),
    val kitBusy: Boolean = false,
    val kitError: String? = null,
    val kitMessage: String? = null,
    val kitReadback: String? = null,
    /** Start-from kit image (factory or user KIT_GET result) the keys are edited on. */
    val kitBase: KitImage? = null,
    /** "f0".."f10" (LOOM-8's kits) or "u0".."u7" (a user kit on the FM-1). */
    val kitBaseId: String = "f0",
    val kitName: String = "My kit",
    /** The 11 black keys' choices (model / factory sample / user sample / lost). */
    val kitKeys: List<KitKeyChoice> = emptyList(),
    /** Keys changed here (the others keep the start kit's knobs as they were). */
    val kitChanged: Set<Int> = emptySet(),
    /** Target user kit K1..K8 (slot 0..7). */
    val kitSlot: Int = 0,
    // ---- temporary Models lab tab: Magenta patterns + TinyAudio-MF / Stable Audio 3 textures ----
    val magentaPattern: GeneratedPattern? = null,
    val patternBusy: Boolean = false,
    val patternError: String? = null,
    val patternMessage: String? = null,
    val patternApplyBusy: Boolean = false,
    /** Plan JSON of confirm=false (what will change on the chosen drum track). */
    val patternApplyPlan: String? = null,
    val patternApplyResult: String? = null,
    val patternApplyError: String? = null,
    val patternTrack: Int = 0,
    // ---- Models lab: Drums Edge (2026, on-device, default) — separate state so Magenta legacy does not clash ----
    val drumsEdgePattern: GeneratedPattern? = null,
    val drumsEdgeBusy: Boolean = false,
    val drumsEdgeError: String? = null,
    val drumsEdgeMessage: String? = null,
    val drumsEdgeApplyBusy: Boolean = false,
    /** Plan JSON of confirm=false for the Drums Edge pattern. */
    val drumsEdgeApplyPlan: String? = null,
    val drumsEdgeApplyResult: String? = null,
    val drumsEdgeApplyError: String? = null,
    val drumsEdgeTrack: Int = 0,
    val textureBusy: Boolean = false,
    val textureError: String? = null,
    val textureMessage: String? = null,
    val textureFile: String? = null,
    val texturePath: String? = null,
    val modelsPlaying: String? = null,
    // ---- Stage 1 (beta.8): wiki manuals (remote-first) + destructive confirm card / rollback ----
    /** `LOOM-8 v0.46 (с сервера) · SHRUB v2.95 (встроен в APK) · FM-1 v1.0 (встроен в APK)` or a loading note. */
    val manualsLine: String = "",
    /** Manuals note: why remote manuals were not used (fell back to cache/bundled), null when clean. */
    val manualsNote: String? = null,
    /** Destructive tool call held by the safety gate, waiting for «Подтвердить» (nothing written yet). */
    val pendingCard: DestructiveCard? = null,
    /** A confirmed destructive call left an auto-snapshot that «Откатить» can restore. */
    val rollbackAvailable: Boolean = false,
    val safetyBusy: Boolean = false,
    val safetyMessage: String? = null,
    val safetyError: String? = null,
    // ---- Stage 2 (beta.9): on-device MIDI loops (Drums Edge + MidiMus-GPT v2), manual model choice ----
    val midiMusModelBusy: Boolean = false,
    val midiMusModelReady: Boolean = false,
    val midiMusModelMessage: String? = null,
    val midiMusModelError: String? = null,
    val midiLoopBusy: Boolean = false,
    val midiLoopProgress: Float = 0f,
    val midiLoopMessage: String? = null,
    val midiLoopError: String? = null,
    /** Loop currently shown in the preview/piano-roll and used by «Играть на FM-1» / export. */
    val midiLoopCurrent: MidiLoop? = null,
    val midiLoopLibrary: List<MidiLoop> = emptyList(),
    /** Local loop preview playback (AudioTrack, loop toggle off by default). */
    val midiLoopPreviewPlaying: Boolean = false,
    val midiLoopPreviewLooped: Boolean = false,
    /** Loop notes are being sent to the FM-1 over raw MIDI (loop until stopped). */
    val midiLoopSending: Boolean = false,
    val midiLoopSendMessage: String? = null,
    val midiLoopSendError: String? = null,
    // ---- Stage 6 (beta.13): continuation / variation of a phrase + A/B listening ----
    /** Explicit mode: continuation | variation | new (no auto choice). */
    val midiDevMode: String = LoopMode.CONTINUATION.id,
    /** Explicit model id: drumsedge | midimus-v2, or null until the user picks one. */
    val midiDevModel: String? = null,
    val midiDevBars: Int = 4,
    val midiDevBusy: Boolean = false,
    val midiDevMessage: String? = null,
    val midiDevError: String? = null,
    /** Source phrase (from GET PHRASE, a library loop or a .mid fallback). */
    val midiDevSource: LoopContext? = null,
    val midiDevResult: LoopContext? = null,
    val midiDevDiff: LoopDiff? = null,
    val midiDevPairId: String? = null,
    val midiDevPairs: List<LoopPair> = emptyList(),
    val midiDevLoopA: MidiLoop? = null,
    val midiDevLoopB: MidiLoop? = null,
    /** Which side A/B is currently selected for the preview. */
    val midiDevAb: String = "A",
    /** True when the source phrase came from the local library/.mid instead of GET PHRASE. */
    val midiDevFallback: Boolean = false,
    // ---- Stage 7 (beta.14): live AI-assist of a track (AI v2) ----
    /** Live state pushed by the assist loop: buffer/queue, applied slot, lag ("модель не успевает"). */
    val liveAssist: LiveAssistStatus = LiveAssistStatus(),
    val liveAssistTrk: Int = 0,
    val liveAssistModel: String = MidiLoopModels.DRUMS_EDGE,
    val liveAssistAhead: Int = 2,
    val liveAssistBars: Int = 2,
    val liveAssistPolicy: String = "replace",
    /** Stage 8 (beta.15): explicit live-assist parameters (manual, persisted; never auto-chosen). */
    val liveAssistStyle: String = "rock",
    val liveAssistBpm: Int = 120,
    val liveAssistHeat: Double = DrumsEdge.DEFAULT_HEAT,
    val liveAssistFill: Boolean = false,
    val liveAssistSeed: Long = 0L,
    /** continuation (default) or variation. */
    val liveAssistMode: String = LoopMode.CONTINUATION.id,
    /** Free-text prompt for MidiMus-GPT v2 (empty for Drums Edge). */
    val liveAssistPrompt: String = "",
    /** Timestamp of the last successful CLOCK pump while the assist is on (heartbeat «нет CLOCK»). */
    val liveAssistClockAt: Long = 0L,
    val liveAssistBusy: Boolean = false,
    val liveAssistMessage: String? = null,
    val liveAssistError: String? = null,
    /** Short result line of a Perform-screen transport/panic action. */
    val performMessage: String? = null,
    // ---- Stage 9 (beta.16, experimental): «Сцены» — 8 named performance presets (JSON in filesDir) ----
    val performanceScenes: List<PerformanceScene?> = PerformanceScenes.emptySlots(),
    /** Slot last saved/applied (persisted), or null. */
    val performanceSceneActive: Int? = null,
    /** Plan waiting for explicit confirmation (assist is on: soft STOP → params → restart). */
    val performanceScenePending: SceneApplyPlan? = null,
    val performanceSceneMessage: String? = null,
    val performanceSceneError: String? = null,
)

/** One pad of the generated pack as shown in the UI (file name inside the Samples inbox). */
data class PackPadUi(
    val category: String,
    val ok: Boolean,
    val file: String? = null,
    val sizeBytes: Long = 0,
    val error: String? = null,
    /** Stage 3: library pad id for editing (loop/slices/regenerate) and re-filling. */
    val padId: String? = null,
)

data class BankUploadState(
    val planId: String,
    val stage: String,
    val done: Int = 0,
    val total: Int = 0,
    val active: Boolean = stage !in setOf("done", "failed"),
)

/**
 * Owns assistant chats (JSON files under `filesDir/assistant/sessions`, current id in prefs
 * `assistant_session_id`), the Koog agent call per turn and the single [AssistantDeviceController].
 *
 * Sending a message: append the user message, save it, run [AssistantAgent.runTurn] off the main
 * thread, append the answer with its tool traces, save again, then optionally auto-summarize in
 * the background (threshold, see [AssistantSummarizer]) and save once more. A model/network error
 * is stored as an ordinary assistant message, so the chat is never lost. Nothing proactive: the
 * manager only reacts to messages; the device state and fresh events are visible to the tools.
 */
class AssistantManager(
    private val app: Application,
    private val prefs: SharedPreferences,
    private val hub: MidiTransportHub,
    private val ble: BleMidiTransport,
    scope: CoroutineScope,
    onReleaseOtherLinks: suspend () -> Unit,
    onFirmwareChanged: (Fm1Firmware) -> Unit,
) {
    private val work = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val store = AssistantSessionStore(File(app.filesDir, "assistant/sessions"))
    /** Bundled LOOM-8 templates from APK assets (`assets/templates/templates.json` + `.loom8` files). */
    private val templates: TemplateCatalog = TemplateCatalog.fromLoader { name ->
        runCatching { app.assets.open("templates/$name").use { it.readBytes() } }.getOrNull()
    }
    /** Staged sample inbox for the bank tools (UI picks files here via SAF; tools never open pickers). */
    val samplesInbox: File = File(app.filesDir, "assistant/samples-inbox").also { it.mkdirs() }
    /** Stage 3: local generated library + persisted generation queue (filesDir/generated). */
    val stage3Dir: File = File(app.filesDir, "generated").also { it.mkdirs() }
    val generatedLibrary: GeneratedLibrary by lazy { GeneratedLibrary(File(stage3Dir, "library")).load() }
    /** Preview recordings (`filesDir/recordings`, WAV); read-only source for fm1_audio_analyze and review_audio. */
    val recordingsDir: File = File(app.filesDir, "recordings")
    /** User-imported takes for review_audio (self-review); created on import via SampleImport.importToInbox. */
    val reviewDir: File = File(app.filesDir, "assistant/review-audio")
    /** On-demand tinygroove model (ONNX Runtime): filesDir/models/tinygroove, never shipped in the APK. */
    val modelDir: File = File(app.filesDir, TinyGrooveManifest.DIR).also { it.mkdirs() }
    val modelStore = TinyGrooveModelStore(modelDir)
    val tinyGroove = TinyGrooveEngine(modelDir)
    /** On-demand Magenta drums checkpoint: filesDir/models/magenta, never shipped in the APK. */
    val magentaModelDir: File = File(app.filesDir, MagentaManifest.DIR).also { it.mkdirs() }
    val magentaModelStore = MagentaModelStore(magentaModelDir)
    val magentaEngine = MagentaPatternEngine(app, magentaModelDir)
    /** On-demand TinyAudio-MF (2 s int8, MIT community export): filesDir/models/tinyaudio-mf2s, never in APK. */
    val tinyAudioModelDir: File = File(app.filesDir, TinyAudioManifest.DIR).also { it.mkdirs() }
    val tinyAudioModelStore = TinyAudioModelStore(tinyAudioModelDir)
    val tinyAudioEngine = TinyAudioEngine(tinyAudioModelDir, tinyAudioModelStore)
    /** Generated pattern templates (magenta-<uuid>) shared between turns for fm1_template_apply. */
    val patternStore = GeneratedPatternStore(File(app.filesDir, "assistant/generated-patterns"))
    /** On-demand MidiMus-GPT v2 ONNX (48 MB, Apache-2.0): filesDir/models/midimus-v2, never in APK. */
    val midiMusModelDir: File = File(app.filesDir, "models/${"midimus-v2"}").also { it.mkdirs() }
    val midiMusModelStore = MidiMusModelStore(midiMusModelDir)
    val midiMusEngine = MidiMusOnnxEngine(midiMusModelDir, midiMusModelStore)
    val midiMusGenerator = MidiMusGenerator(midiMusEngine)
    /** Local MIDI loop library (filesDir/assistant/midi-loops, JSON + .mid). */
    val midiLoopLibrary = MidiLoopLibrary(File(app.filesDir, "assistant/midi-loops"))
    /** Stage 9 (beta.16): 8 performance scenes in filesDir (atomic JSON, survives restarts). */
    val performanceSceneStore = PerformanceSceneStore(File(app.filesDir, "assistant/${PerformanceScenes.FILE_NAME}"))
    /** Export/import folders for .mid files: app-private exports + adb-pushable external import folder. */
    val midiLoopExportsDir: File = File(app.filesDir, "exports").also { it.mkdirs() }
    val midiLoopImportDir: File = File(app.getExternalFilesDir(null) ?: app.filesDir, "import").also { it.mkdirs() }
    private var midiMusModelJob: kotlinx.coroutines.Job? = null
    private var midiLoopJob: kotlinx.coroutines.Job? = null
    private var midiLoopPreviewJob: kotlinx.coroutines.Job? = null
    private var midiLoopSendJob: kotlinx.coroutines.Job? = null
    private var midiLoopPreviewTrack: AudioTrack? = null
    private var midiLoopSendSeq: MidiLoopSequencer? = null
    /** Wiki manuals (LOOM-8, FM-1, SHRUB): remote first, disk cache here, bundled APK copies as fallback. */
    val manualCacheDir: File = File(app.filesDir, "assistant/manuals")
    private val manualStore = ManualStore(manualCacheDir, bundled = { bundledManuals() })
    /** Loaded manuals (null until the first load finishes); tools read this. */
    @Volatile var manuals: ManualLibrary? = null
        private set
    /** Per-chat cache of sections already read by fm1_manual_read (LRU + character budget). */
    val manualReadCache = ManualReadCache()
    /** Tool set of the last turn: «Подтвердить»/«Откатить» run the held call and the snapshot on it. */
    @Volatile private var lastTools: AssistantToolSet? = null
    private var modelJob: kotlinx.coroutines.Job? = null
    private var magentaModelJob: kotlinx.coroutines.Job? = null
    private var tinyAudioJob: kotlinx.coroutines.Job? = null
    private var packJob: kotlinx.coroutines.Job? = null
    private var packTrack: AudioTrack? = null
    private var packPlayJob: kotlinx.coroutines.Job? = null
    private val controller = AssistantDeviceController(
        transport = hub,
        scope = scope,
        savedFirmware = { Tutor.firmwareOfFirmware(prefs.getString("tutor_physical_firmware", "x0x")) },
        persistFirmware = { fw ->
            prefs.edit().putString("tutor_physical_firmware", fw.id).apply()
            onFirmwareChanged(fw)
        },
        releaseOtherLinks = onReleaseOtherLinks,
    )

    /** Tool-facing device facet: blocks USB-only restore/bank with an honest error on BLE. */
    private val deviceFacade: UsbOnlyGuard = UsbOnlyGuard(controller)
    /**
     * Stage 7 (beta.14): persistent live-assist service (one session at a time, survives chat
     * turns). It lives on the [work] scope and pushes its state into [AssistantState.liveAssist].
     */
    val liveAssist: LiveAssistService = LiveAssistService(
        device = deviceFacade,
        generator = DefaultLiveAssistGenerator { id -> if (id == MidiLoopModels.MIDIMUS_V2) midiMusGenerator else null },
        scope = work,
    ).also { svc ->
        svc.onUpdate = { st ->
            // Stage 8: every successful pump proves the CLOCK link is alive; a stalled pump does not
            // publish, so the Perform heartbeat turns into an honest «нет CLOCK» after 3 s.
            _state.update { it.copy(liveAssist = st, liveAssistClockAt = if (st.on) System.currentTimeMillis() else 0L) }
            // FGS notification exists only while the assist is really on (no false notifications).
            if (st.on) AssistService.show(app, PerformModel.notificationTitle(st), PerformModel.notificationText(st))
            else AssistService.stop(app)
        }
        AssistRuntime.onPanic = { panicAll() }
        AssistRuntime.onStop = { notificationStop() }
    }

    private val _state = MutableStateFlow(AssistantUiState(
        configured = configured(loadSettings()),
        bleSaved = ble.savedTarget(),
        performanceScenes = runCatching { performanceSceneStore.load() }.getOrDefault(PerformanceScenes.emptySlots()),
        performanceSceneActive = prefs.getInt("perform_scene_active", -1).takeIf { it in 0 until PerformanceScenes.MAX_SLOTS },
        liveAssistTrk = prefs.getInt("live_assist_trk", 0).coerceIn(0, 7),
        liveAssistModel = prefs.getString("live_assist_model", MidiLoopModels.DRUMS_EDGE)
            ?.takeIf { it == MidiLoopModels.DRUMS_EDGE || it == MidiLoopModels.MIDIMUS_V2 } ?: MidiLoopModels.DRUMS_EDGE,
        liveAssistAhead = prefs.getInt("live_assist_ahead", 2).coerceIn(1, AiProtocol.MAX_ASSIST_SLOTS - 1),
        liveAssistBars = prefs.getInt("live_assist_bars", 2).coerceIn(2, 4),
        liveAssistPolicy = if (prefs.getString("live_assist_policy", "replace") == "queue") "queue" else "replace",
        liveAssistStyle = prefs.getString("live_assist_style", "rock") ?: "rock",
        liveAssistBpm = prefs.getInt("live_assist_bpm", 120).coerceIn(60, 200),
        liveAssistHeat = (prefs.getFloat("live_assist_heat", DrumsEdge.DEFAULT_HEAT.toFloat())).toDouble().coerceIn(0.1, 2.0),
        liveAssistFill = prefs.getBoolean("live_assist_fill", false),
        liveAssistSeed = prefs.getLong("live_assist_seed", 0L),
        liveAssistMode = LoopMode.parse(prefs.getString("live_assist_mode", LoopMode.CONTINUATION.id) ?: "")
            ?.takeIf { it == LoopMode.CONTINUATION || it == LoopMode.VARIATION }?.id ?: LoopMode.CONTINUATION.id,
        liveAssistPrompt = prefs.getString("live_assist_prompt", "") ?: "",
    ))
    val state: StateFlow<AssistantUiState> = _state.asStateFlow()
    /** Live device snapshot for the UI chip (collected from the controller). */
    val device: StateFlow<DeviceSnapshot> = controller.state
    private var deviceJob: kotlinx.coroutines.Job? = null

    /**
     * Serializes every store read-modify-write (user/assistant appends, background summary merges,
     * new/select/delete) so a summary finishing later can never overwrite messages sent meanwhile:
     * it re-reads the latest session and only touches the summary fields.
     */
    private val storeLock = Mutex()

    init {
        controller.bankProgressListener = { planId, stage, done, total ->
            val st = BankUploadState(planId, stage, done, total)
            _state.update { it.copy(bankUpload = st) }
            // A finished upload/error is shown briefly as a final status, then cleared so the panel does not
            // keep a stuck progress/error forever; a newer action replaces it immediately.
            if (!st.active) {
                work.launch {
                    delay(FINISHED_UPLOAD_VISIBLE_MS)
                    _state.update { cur ->
                        val b = cur.bankUpload
                        if (b != null && b.planId == planId && b.stage == stage && !b.active) cur.copy(bankUpload = null) else cur
                    }
                }
            }
        }
        refreshStaged()
        work.launch { loadManuals(online = true) }
        work.launch { refreshModelState() }
        work.launch { refreshMagentaModelState() }
        work.launch { refreshTinyAudioModelState() }
        work.launch { refreshMidiMusModelState() }
        work.launch { refreshMidiLoopLibrary() }
        work.launch { resumePackIfNeeded() }
        refreshLibraryState()
        deviceJob = work.launch { controller.state.collect { d -> _state.update { it.copy(device = d) } } }
        work.launch {
            ble.scanState.collect { s ->
                _state.update { it.copy(bleScanning = s.scanning, bleDevices = s.results, bleError = s.error) }
            }
        }
        work.launch { loadInitial() }
    }

    /** Bundled manuals from APK assets (assets/manuals/<id>.md + index.json): the offline fallback. */
    private fun bundledManuals(): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        runCatching {
            val names = app.assets.list("manuals").orEmpty().filter { it.endsWith(".md") || it == ManualStore.INDEX_NAME }
            for (n in names.sorted()) {
                app.assets.open("manuals/$n").use { st -> out[n] = st.readBytes().toString(Charsets.UTF_8) }
            }
        }
        return out
    }

    /**
     * Loads the wiki manuals: remote index + files (validated, cached atomically on disk), then the
     * disk cache, then the bundled APK copies. Never throws; the state line says honestly what is loaded.
     */
    suspend fun loadManuals(online: Boolean = true) {
        val loaded = withContext(Dispatchers.IO) { runCatching { manualStore.load(online) }.getOrNull() }
        if (loaded == null) {
            _state.update { it.copy(manualsLine = "мануалы не загружены", manualsNote = "ошибка чтения встроенных мануалов") }
            return
        }
        manuals = loaded.library
        _state.update {
            it.copy(manualsLine = loaded.line().ifBlank { "мануалы не найдены" }, manualsNote = loaded.remoteError)
        }
    }

    /**
     * «Подтвердить» on the destructive plan card: runs the held call on the same tool set (the
     * snapshot taken before the card becomes the rollback point).
     */
    fun confirmDestructive() {
        val t = lastTools ?: return
        if (_state.value.safetyBusy) return
        _state.update { it.copy(safetyBusy = true, safetyError = null, safetyMessage = null) }
        work.launch {
            val res = t.confirmPending()
            val ok = !res.startsWith("error") && !res.startsWith("нет плана, ожидающего")
            _state.update {
                it.copy(
                    safetyBusy = false, pendingCard = t.pending, rollbackAvailable = t.rollbackAvailable,
                    safetyMessage = if (ok) res.take(400) else null,
                    safetyError = if (ok) null else res.take(400),
                )
            }
        }
    }

    /** Closes the destructive plan card without executing it. */
    fun dismissDestructive() {
        lastTools?.dismissPending()
        _state.update { it.copy(pendingCard = null) }
    }

    /** «Откатить»: restores the LCP-visible state snapshot taken before the last destructive call. */
    fun rollbackDestructive() {
        val t = lastTools ?: return
        if (_state.value.safetyBusy) return
        _state.update { it.copy(safetyBusy = true, safetyError = null, safetyMessage = null) }
        work.launch {
            val res = t.rollbackLast()
            val ok = !res.startsWith("Откат недоступен") && !res.startsWith("откат недоступен") && !res.startsWith("Откат не удался")
            _state.update {
                it.copy(
                    safetyBusy = false, rollbackAvailable = t.rollbackAvailable,
                    safetyMessage = if (ok) res.take(400) else null,
                    safetyError = if (ok) null else res.take(400),
                )
            }
        }
    }

    /** Endpoint/key/model/prompt from prefs; blanks fall back to the Tutor settings, then RouterAI defaults. */
    fun loadSettings(): AssistantSettings {
        fun first(vararg keys: String?): String = keys.firstOrNull { !it.isNullOrBlank() }?.trim().orEmpty()
        val url = first(prefs.getString(ASSISTANT_URL, null), prefs.getString("tutor_url", null), Tutor.DEFAULT_ENDPOINT).ifBlank { Tutor.DEFAULT_ENDPOINT }
        val key = first(prefs.getString(KEY, null), prefs.getString("tutor_key", null))
        val model = first(prefs.getString(MODEL, null), prefs.getString("tutor_model", null), Tutor.DEFAULT_MODEL).ifBlank { Tutor.DEFAULT_MODEL }
        val prompt = prefs.getString(ASSISTANT_SYSTEM_PROMPT, null).orEmpty().trim()
        // Dedicated audio analysis model: no Tutor/chat fallback — blank means "not configured".
        val audioModel = prefs.getString(ASSISTANT_AUDIO_MODEL, null).orEmpty().trim()
        // Cloud Stable Audio 3 provider for fm1_texture_generate (separate from RouterAI settings).
        val sfxProvider = Sa3Defaults.normalizeProvider(prefs.getString(ASSISTANT_SFX_PROVIDER, null).orEmpty())
        val sfxBase = prefs.getString(ASSISTANT_SFX_BASE_URL, null).orEmpty().trim()
        val sfxModel = prefs.getString(ASSISTANT_SFX_MODEL, null).orEmpty().trim()
        val sfxKey = prefs.getString(ASSISTANT_SFX_API_KEY, null).orEmpty().trim()
        val sfxTimeout = prefs.getInt(ASSISTANT_SFX_TIMEOUT_MS, Sa3Defaults.TIMEOUT_MS).coerceIn(5_000, 600_000)
        return AssistantSettings(
            endpoint = url, apiKey = key, model = model, systemPrompt = prompt, audioModel = audioModel,
            sfxProvider = sfxProvider, sfxBaseUrl = sfxBase, sfxModel = sfxModel, sfxApiKey = sfxKey, sfxTimeoutMs = sfxTimeout,
        )
    }

    /** Builds the cloud SFX backend from settings; null when no provider or fal key is missing. */
    private fun buildSfxBackend(s: AssistantSettings): SfxBackend? {
        val resolved = s.resolved()
        return when (resolved.sfxProvider) {
            Sa3Defaults.PROVIDER_SA3CPP -> Sa3CppBackend(
                baseUrl = resolved.sfxBaseUrl.ifBlank { Sa3Defaults.BASE_SA3CPP },
                timeoutMs = resolved.sfxTimeoutMs,
            )
            Sa3Defaults.PROVIDER_FAL -> if (resolved.sfxApiKey.isBlank()) null else FalBackend(
                baseUrl = resolved.sfxBaseUrl.ifBlank { Sa3Defaults.BASE_FAL },
                modelPath = resolved.sfxModel.ifBlank { Sa3Defaults.FAL_MODEL_PATH },
                apiKey = resolved.sfxApiKey,
                timeoutMs = resolved.sfxTimeoutMs,
            )
            else -> null
        }
    }

    private fun configured(s: AssistantSettings): Boolean =
        (s.endpoint.startsWith("https://") || s.endpoint.startsWith("http://")) && s.apiKey.isNotBlank()

    /** Called after the Settings panel saved `assistant_*` prefs. */
    fun reloadSettings() {
        _state.update { it.copy(configured = configured(loadSettings())) }
    }

    private suspend fun loadInitial() {
        val loaded = storeLock.withLock {
            val meta = store.list()
            val wanted = prefs.getString("assistant_session_id", null)
            wanted?.let { store.load(it) }
                ?: meta.firstOrNull()?.let { store.load(it.id) }
                ?: store.newSession(System.currentTimeMillis()).also { store.save(it); prefs.edit().putString("assistant_session_id", it.id).apply() }
        }
        _state.update {
            it.copy(
                sessions = storeLock.withLock { store.list() },
                current = loaded,
                loaded = true,
                configured = configured(loadSettings()),
            )
        }
    }

    /**
     * Appends the user message and starts a turn. Ignored while busy or for blank text.
     * Each save re-reads the latest session under [storeLock] and appends to its messages, so a
     * background summary merge and a new turn cannot drop each other's messages.
     */
    fun send(raw: String) {
        val text = raw.trim()
        if (text.isEmpty() || _state.value.busy) return
        val now = System.currentTimeMillis()
        val cur = _state.value.current ?: store.newSession(now)
        val optimistic = cur.copy(
            messages = cur.messages + ChatMessage("user", text, now),
            updatedAt = now,
            title = if (cur.title == "New chat" || cur.messages.isEmpty()) AssistantSession.titleOf(cur.messages + ChatMessage("user", text, now)) else cur.title,
        )
        _state.update { it.copy(current = optimistic, busy = true, error = null) }
        prefs.edit().putString("assistant_session_id", optimistic.id).apply()
        val settings = loadSettings()
        work.launch {
            try {
                val userMsg = ChatMessage("user", text, now)
                val started = storeLock.withLock {
                    val latest = store.load(optimistic.id)
                    val base = latest ?: optimistic.copy(messages = optimistic.messages.dropLast(1))
                    val messages = if (base.messages.lastOrNull() == userMsg) base.messages else base.messages + userMsg
                    val merged = base.copy(
                        messages = messages,
                        updatedAt = now,
                        title = if (base.title == "New chat" || base.messages.isEmpty()) AssistantSession.titleOf(messages) else base.title,
                    )
                    store.save(merged)
                    merged
                }
                publish(started)
                val localReady = withContext(Dispatchers.IO) { runCatching { tinyAudioModelStore.ready() }.getOrDefault(false) }
                val turn = try {
                    AssistantAgent.runTurn(
                        started, text, settings, deviceFacade, bankInbox = samplesInbox, recordingsDir = recordingsDir,
                        reviewDir = reviewDir, templates = templates, sampleGenerator = tinyGroove,
                        patternGenerator = magentaEngine, patternStore = patternStore,
                        textureGenerator = tinyAudioEngine, textureLocalReady = localReady,
                        sfxBackend = buildSfxBackend(settings),
                        manuals = manuals, manualCache = manualReadCache,
                        loopLibrary = midiLoopLibrary, midiLoopGenerator = midiMusGenerator,
                        liveAssist = liveAssist,
                        stage3Dir = stage3Dir, kitLayout = runCatching { loadKitLayoutBlocking() }.getOrNull(),
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    AssistantTurn("Ошибка ассистента: ${(e.message ?: e::class.simpleName ?: "unknown").take(200)}")
                }
                lastTools = turn.tools
                val at = System.currentTimeMillis()
                val answer = ChatMessage("assistant", turn.answer, at, turn.traces)
                val finished = storeLock.withLock {
                    val latest = store.load(started.id) ?: started
                    val messages = if (latest.messages.lastOrNull() == answer) latest.messages else latest.messages + answer
                    val merged = latest.copy(messages = messages, updatedAt = at)
                    store.save(merged)
                    merged
                }
                publish(finished)
                val plan = turn.traces.lastOrNull { it.tool.startsWith("fm1_bank_plan_") }
                    ?.result?.takeIf { it.contains("\"planned\":true") }
                val committed = turn.traces.any { it.tool == "fm1_bank_commit" && it.result.contains("\"committed\":true") }
                val aborted = turn.traces.any { it.tool == "fm1_bank_abort" }
                _state.update {
                    it.copy(
                        busy = false,
                        pendingCard = turn.pending,
                        rollbackAvailable = turn.tools?.rollbackAvailable == true,
                        safetyMessage = null, safetyError = null,
                        bankPlan = when {
                            committed || aborted -> null
                            plan != null -> plan
                            else -> it.bankPlan
                        },
                    )
                }
                // Chat tools may have generated a MIDI loop (fm1_midi_loop_generate) — surface it in
                // the «Лупы (MIDI)» section/library.
                work.launch {
                    refreshMidiLoopLibrary()
                    val lid = turn.tools?.lastLoopId
                    if (lid != null) {
                        val l = midiLoopLibrary.load(lid)
                        if (l != null) _state.update { cur -> cur.copy(midiLoopCurrent = l, midiLoopMessage = "Луп из чата: ${l.name} (${l.noteCount} нот)") }
                    }
                }
                // Auto-summary runs after busy=false, in the background; only when the threshold is
                // crossed, and never fails the turn. Its result is merged into the *current* stored
                // session under storeLock — messages sent while it was running are kept.
                val summarized = runCatching {
                    AssistantSummarizer.maybeSummarize(finished, System.currentTimeMillis()) { system, user ->
                        AssistantAgent.summarize(settings.endpoint, settings.apiKey, settings.model, system, user)
                    }
                }.getOrNull()
                if (summarized != null) {
                    val merged = storeLock.withLock {
                        val latest = store.load(summarized.id) ?: return@withLock null
                        val merged = mergeSummaryInto(latest, summarized) ?: return@withLock null
                        store.save(merged)
                        merged
                    }
                    if (merged != null) publish(merged)
                }
            } catch (e: CancellationException) {
                _state.update { it.copy(busy = false) }
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(busy = false, error = "Не удалось сохранить чат: ${e.message?.take(200) ?: e::class.simpleName}") }
            }
        }
    }

    /** Publishes the session list and replaces `current` with [session] when it is the same chat and not older. */
    private suspend fun publish(session: ChatSession) {
        val list = runCatching { storeLock.withLock { store.list() } }.getOrDefault(emptyList())
        _state.update { st ->
            val cur = st.current
            val replace = cur?.id == session.id && cur.messages.size <= session.messages.size
            st.copy(
                sessions = list,
                current = if (replace) session else cur,
            )
        }
    }

    private fun open(session: ChatSession) {
        prefs.edit().putString("assistant_session_id", session.id).apply()
        _state.update { it.copy(current = session, error = null) }
    }

    /** Starts a fresh chat and makes it current. */
    fun newSession() {
        if (_state.value.busy) return
        work.launch {
            val s = storeLock.withLock { store.newSession(System.currentTimeMillis()).also { store.save(it) } }
            open(s)
            publish(s)
        }
    }

    fun selectSession(id: String) {
        if (_state.value.busy || _state.value.current?.id == id) return
        work.launch {
            val s = storeLock.withLock { store.load(id) } ?: return@launch
            open(s)
        }
    }

    fun deleteSession(id: String) {
        if (_state.value.busy) return
        work.launch {
            val replacement = storeLock.withLock {
                store.delete(id)
                if (_state.value.current?.id != id) null
                else {
                    val list = store.list()
                    list.firstOrNull()?.let { store.load(it.id) } ?: store.newSession(System.currentTimeMillis()).also { store.save(it) }
                }
            }
            if (replacement != null) open(replacement)
            _state.update { it.copy(sessions = runCatching { storeLock.withLock { store.list() } }.getOrDefault(emptyList())) }
        }
    }

    /** Connect to the FM-1 over USB-MIDI (releases Screen/Tutor links first). Runs in the manager's IO scope. */
    fun connectDevice() {
        hub.selectUsb()
        _state.update { it.copy(error = null, bleMessage = null) }
        work.launch {
            val s = runCatching { controller.connect() }.getOrElse { DeviceSnapshot(connected = false) }
            if (!s.connected) _state.update { it.copy(error = "FM-1 не найден на USB-MIDI: подключи его по USB и включи") }
        }
    }

    /** Runtime permissions required for BLE scan/connect on this API level. */
    fun bleRequiredPermissions(): Array<String> = BleMidiPermissions.required()

    /**
     * Handles the runtime-permission launcher result: starts the scan only when every requested
     * permission is granted; on a partial grant (e.g. SCAN yes, CONNECT no) reports exactly which
     * permission is missing instead of silently doing nothing.
     */
    fun onBlePermissionsResult(grants: Map<String, Boolean>) {
        val missing = grants.filterValues { !it }.keys.toList().ifEmpty { BleMidiPermissions.missing(app) }
        if (missing.isEmpty()) {
            startBleScan()
        } else {
            _state.update { it.copy(bleError = BleMidiPermissions.describeMissing(missing), bleMessage = null) }
        }
    }

    /** Starts a 12 s BLE scan for the FM-1 (caller must have runtime permissions). */
    fun startBleScan() {
        val missing = BleMidiPermissions.missing(app)
        if (missing.isNotEmpty()) {
            _state.update { it.copy(bleError = BleMidiPermissions.describeMissing(missing), bleMessage = null) }
            return
        }
        _state.update { it.copy(bleError = null, bleMessage = null) }
        ble.startScan()
        val err = ble.scanState.value.error
        if (err != null) _state.update { it.copy(bleError = err) }
    }

    fun stopBleScan() { ble.stopScan() }

    /** Connects to the chosen FM-1 over Bluetooth LE MIDI (stock Android Bluetooth MIDI path). */
    fun connectBle(address: String, name: String) {
        val missing = BleMidiPermissions.missing(app)
        if (missing.isNotEmpty()) {
            _state.update { it.copy(bleError = BleMidiPermissions.describeMissing(missing)) }
            return
        }
        ble.stopScan()
        ble.setTarget(name, address)
        hub.selectBle()
        _state.update { it.copy(error = null, bleError = null, bleMessage = "Подключение по Bluetooth MIDI: ${name.ifBlank { address }}…") }
        work.launch {
            val s = runCatching { controller.connect() }.getOrElse { DeviceSnapshot(connected = false) }
            if (!s.connected) {
                _state.update { it.copy(bleMessage = null, bleError = "FM-1 не найден по Bluetooth MIDI: проверь, что Bluetooth включён, FM-1 рядом и не подключён к другому телефону") }
            } else {
                _state.update { it.copy(bleSaved = BleMidiDevice(s.name.ifBlank { name }, address), bleMessage = "Подключено по Bluetooth MIDI: ${s.name.ifBlank { name }}. По BLE работают LCP, ноты, паттерны; restore/.loom8, сэмплы и прошивка — только USB") }
            }
        }
    }

    /** Fire-and-forget disconnect for other link owners (Screen/Tutor/install): closes the link and stops the loop. */
    fun disconnectDevice() {
        work.launch { runCatching { controller.disconnect() } }
    }

    /** Suspend disconnect for callers that can wait (tools use the controller directly). */
    suspend fun disconnectNow() { runCatching { controller.disconnect() } }

    /** Reloads staged WAV metadata on Dispatchers.IO into state (never blocks the main thread). */
    fun refreshStaged() {
        _state.update { it.copy(stagedLoading = true) }
        work.launch {
            val list = withContext(Dispatchers.IO) {
                runCatching { BankSession(controller, samplesInbox).stagedFiles() }.getOrDefault(emptyList())
            }
            _state.update { it.copy(staged = list, stagedLoading = false) }
        }
    }

    /** Deletes one staged file (plain file name) on IO, then refreshes the state cache. */
    fun deleteStaged(name: String) {
        if (name.isBlank() || name.contains('/') || name.contains('\\') || name.contains("..")) return
        work.launch {
            withContext(Dispatchers.IO) {
                val f = File(samplesInbox, name)
                if (f.isFile) f.delete()
            }
            refreshStaged()
        }
    }

    /** Copies/transcodes a SAF-picked audio file into the Samples inbox (WAV validated; other audio -> 16-bit WAV). */
    fun importSample(uri: Uri) {
        _state.update { it.copy(samplesBusy = true, samplesError = null, samplesMessage = null) }
        work.launch {
            try {
                val f = SampleImport.importToInbox(app, uri, samplesInbox)
                _state.update { it.copy(samplesBusy = false, samplesMessage = "Добавлено: ${f.name}") }
                refreshStaged()
            } catch (e: Throwable) {
                _state.update { it.copy(samplesBusy = false, samplesError = "Не удалось импортировать файл: ${e.message ?: e::class.simpleName}") }
            }
        }
    }

    /** Copies/transcodes a SAF-picked audio file into `assistant/review-audio` for review_audio (WAV validated; other audio -> WAV). */
    fun importReviewAudio(uri: Uri) {
        _state.update { it.copy(reviewBusy = true, reviewError = null, reviewMessage = null) }
        work.launch {
            try {
                val f = SampleImport.importToInbox(app, uri, reviewDir)
                _state.update { it.copy(reviewBusy = false, reviewMessage = "Добавлено для review_audio: ${f.name} (source=review)") }
            } catch (e: Throwable) {
                _state.update { it.copy(reviewBusy = false, reviewError = "Не удалось импортировать файл для review_audio: ${e.message ?: e::class.simpleName}") }
            }
        }
    }

    /** Re-checks the downloaded tinygroove model (size + SHA-256) off the main thread. */
    private suspend fun refreshModelState() {
        val ready = withContext(Dispatchers.IO) { runCatching { modelStore.ready() }.getOrDefault(false) }
        _state.update { it.copy(modelReady = ready) }
    }

    /**
     * Downloads the tinygroove model on demand into filesDir/models/tinygroove (size + SHA-256
     * verified, `.part` staging, old valid files untouched on failure/cancel). Never runs at startup.
     */
    fun downloadModel() {
        if (_state.value.modelBusy) return
        _state.update { it.copy(modelBusy = true, modelError = null, modelMessage = "Загрузка tinygroove…") }
        modelJob = work.launch {
            try {
                withContext(Dispatchers.IO) {
                    modelStore.ensure(
                        progress = { done, total, name ->
                            val pct = if (total > 0) (done * 100 / total).toInt() else 0
                            _state.update { it.copy(modelMessage = "Загрузка tinygroove: $pct% ($name)") }
                        },
                        cancelled = { !isActive },
                    )
                }
                val ready = withContext(Dispatchers.IO) { modelStore.ready() }
                _state.update {
                    it.copy(
                        modelBusy = false,
                        modelReady = ready,
                        modelMessage = if (ready) "Готово: tinygroove скачана (${TinyGrooveManifest.SIZE_LABEL}) и готова к генерации" else null,
                        modelError = if (ready) null else "Файлы модели tinygroove не прошли проверку размера/SHA-256 — повтори загрузку.",
                    )
                }
            } catch (e: CancellationException) {
                _state.update {
                    it.copy(
                        modelBusy = false,
                        modelReady = runCatching { modelStore.present() }.getOrDefault(false),
                        modelMessage = "Загрузка tinygroove отменена",
                        modelError = null,
                    )
                }
                throw e
            } catch (e: Throwable) {
                val ready = withContext(Dispatchers.IO) { runCatching { modelStore.ready() }.getOrDefault(false) }
                _state.update {
                    it.copy(
                        modelBusy = false,
                        modelReady = ready,
                        modelMessage = null,
                        modelError = "Не удалось скачать tinygroove: ${(e.message ?: e::class.simpleName ?: "ошибка").take(240)}. Повтори загрузку; уже скачанные файлы не повреждены.",
                    )
                }
            }
        }
    }

    /** Cancels an in-flight tinygroove download; the `.part` file is deleted by the store. */
    fun cancelModelDownload() {
        modelJob?.cancel()
    }

    /** Re-verifies the on-device tinygroove model (size + SHA-256) and reports the result. */
    fun checkModel() {
        if (_state.value.modelBusy) return
        _state.update { it.copy(modelError = null, modelMessage = null) }
        work.launch {
            refreshModelState()
            val ready = _state.value.modelReady
            _state.update {
                it.copy(
                    modelMessage = if (ready) "Проверено: модель tinygroove на месте (размер и SHA-256 совпали)"
                    else "Модель tinygroove не найдена или повреждена — скачай её",
                    modelError = null,
                )
            }
        }
    }

    /** Re-checks the downloaded Magenta drums checkpoint (size + SHA-256) off the main thread. */
    private suspend fun refreshMagentaModelState() {
        val ready = withContext(Dispatchers.IO) { runCatching { magentaModelStore.ready() }.getOrDefault(false) }
        _state.update { it.copy(magentaModelReady = ready) }
    }

    /**
     * Downloads the Magenta drums_2bar_lokl_small checkpoint on demand into filesDir/models/magenta
     * (size + SHA-256 verified, `.part` staging, old valid files untouched on failure/cancel).
     */
    fun downloadMagentaModel() {
        if (_state.value.magentaModelBusy) return
        _state.update { it.copy(magentaModelBusy = true, magentaModelError = null, magentaModelMessage = "Загрузка Magenta drums…") }
        magentaModelJob = work.launch {
            try {
                withContext(Dispatchers.IO) {
                    magentaModelStore.ensure(
                        progress = { done, total, name ->
                            val pct = if (total > 0) (done * 100 / total).toInt() else 0
                            _state.update { it.copy(magentaModelMessage = "Загрузка Magenta drums: $pct% ($name)") }
                        },
                        cancelled = { !isActive },
                    )
                }
                val ready = withContext(Dispatchers.IO) { magentaModelStore.ready() }
                _state.update {
                    it.copy(
                        magentaModelBusy = false,
                        magentaModelReady = ready,
                        magentaModelMessage = if (ready) "Готово: Magenta drums скачана (${MagentaManifest.SIZE_LABEL}) и готова к генерации офлайн" else null,
                        magentaModelError = if (ready) null else "Файлы Magenta drums не прошли проверку размера/SHA-256 — повтори загрузку.",
                    )
                }
            } catch (e: CancellationException) {
                _state.update {
                    it.copy(
                        magentaModelBusy = false,
                        magentaModelReady = runCatching { magentaModelStore.ready() }.getOrDefault(false),
                        magentaModelMessage = "Загрузка Magenta drums отменена",
                        magentaModelError = null,
                    )
                }
                throw e
            } catch (e: Throwable) {
                val ready = withContext(Dispatchers.IO) { runCatching { magentaModelStore.ready() }.getOrDefault(false) }
                _state.update {
                    it.copy(
                        magentaModelBusy = false,
                        magentaModelReady = ready,
                        magentaModelMessage = null,
                        magentaModelError = "Не удалось скачать Magenta drums: ${(e.message ?: e::class.simpleName ?: "ошибка").take(240)}. Повтори загрузку; уже скачанные файлы не повреждены.",
                    )
                }
            }
        }
    }

    /** Cancels an in-flight Magenta checkpoint download; the `.part` file is deleted by the store. */
    fun cancelMagentaModelDownload() {
        magentaModelJob?.cancel()
    }

    /** Re-verifies the on-device Magenta checkpoint (size + SHA-256) and reports the result. */
    fun checkMagentaModel() {
        if (_state.value.magentaModelBusy) return
        _state.update { it.copy(magentaModelError = null, magentaModelMessage = null) }
        work.launch {
            refreshMagentaModelState()
            val ready = _state.value.magentaModelReady
            _state.update {
                it.copy(
                    magentaModelMessage = if (ready) "Проверено: модель Magenta drums на месте (размер и SHA-256 совпали)"
                    else "Модель Magenta drums не найдена или повреждена — скачай её",
                    magentaModelError = null,
                )
            }
        }
    }

    /** Re-checks the downloaded TinyAudio-MF files (size + SHA-256) off the main thread. */
    private suspend fun refreshTinyAudioModelState() {
        val ready = withContext(Dispatchers.IO) { runCatching { tinyAudioModelStore.ready() }.getOrDefault(false) }
        _state.update { it.copy(tinyAudioModelReady = ready) }
    }

    /**
     * Downloads the experimental TinyAudio-MF 2 s ONNX export (128.1 MB) on demand into
     * filesDir/models/tinyaudio-mf2s (size + SHA-256, `.part` staging, old valid files untouched on
     * failure/cancel). Requires free space >= 2x the total size; never runs at startup.
     */
    fun downloadTinyAudioModel() {
        if (_state.value.tinyAudioModelBusy) return
        _state.update { it.copy(tinyAudioModelBusy = true, tinyAudioModelError = null, tinyAudioModelMessage = "Загрузка TinyAudio-MF…") }
        tinyAudioJob = work.launch {
            try {
                val need = TinyAudioManifest.TOTAL_BYTES * 2
                withContext(Dispatchers.IO) {
                    val free = runCatching { tinyAudioModelDir.usableSpace }.getOrDefault(Long.MAX_VALUE)
                    if (free < need) {
                        throw IllegalStateException(
                            "недостаточно свободного места: нужно не меньше ${need / (1024 * 1024)} МБ (2× от ${TinyAudioManifest.SIZE_LABEL}), свободно ${free / (1024 * 1024)} МБ"
                        )
                    }
                    tinyAudioModelStore.ensure(
                        progress = { done, total, name ->
                            val pct = if (total > 0) (done * 100 / total).toInt() else 0
                            _state.update { it.copy(tinyAudioModelMessage = "Загрузка TinyAudio-MF: $pct% ($name)") }
                        },
                        cancelled = { !isActive },
                    )
                }
                val ready = withContext(Dispatchers.IO) { tinyAudioModelStore.ready() }
                _state.update {
                    it.copy(
                        tinyAudioModelBusy = false,
                        tinyAudioModelReady = ready,
                        tinyAudioModelMessage = if (ready) "Готово: TinyAudio-MF скачана (${TinyAudioManifest.SIZE_LABEL}) и готова к генерации офлайн" else null,
                        tinyAudioModelError = if (ready) null else "Файлы TinyAudio-MF не прошли проверку размера/SHA-256 — повтори загрузку.",
                    )
                }
            } catch (e: CancellationException) {
                _state.update {
                    it.copy(
                        tinyAudioModelBusy = false,
                        tinyAudioModelReady = runCatching { tinyAudioModelStore.ready() }.getOrDefault(false),
                        tinyAudioModelMessage = "Загрузка TinyAudio-MF отменена",
                        tinyAudioModelError = null,
                    )
                }
                throw e
            } catch (e: Throwable) {
                val ready = withContext(Dispatchers.IO) { runCatching { tinyAudioModelStore.ready() }.getOrDefault(false) }
                _state.update {
                    it.copy(
                        tinyAudioModelBusy = false,
                        tinyAudioModelReady = ready,
                        tinyAudioModelMessage = null,
                        tinyAudioModelError = "Не удалось скачать TinyAudio-MF: ${(e.message ?: e::class.simpleName ?: "ошибка").take(240)}. Повтори загрузку; уже скачанные файлы не повреждены.",
                    )
                }
            }
        }
    }

    /** Cancels an in-flight TinyAudio-MF download; the `.part` file is deleted by the store. */
    fun cancelTinyAudioModelDownload() {
        tinyAudioJob?.cancel()
    }

    /** Re-verifies the on-device TinyAudio-MF files (size + SHA-256) and reports the result. */
    fun checkTinyAudioModel() {
        if (_state.value.tinyAudioModelBusy) return
        _state.update { it.copy(tinyAudioModelError = null, tinyAudioModelMessage = null) }
        work.launch {
            refreshTinyAudioModelState()
            val ready = _state.value.tinyAudioModelReady
            _state.update {
                it.copy(
                    tinyAudioModelMessage = if (ready) "Проверено: модель TinyAudio-MF на месте (размер и SHA-256 совпали)"
                    else "Модель TinyAudio-MF не найдена или повреждена — скачай её",
                    tinyAudioModelError = null,
                )
            }
        }
    }

    /**
     * Stage 3: generates a pack (1..32 slots) through the persistent [GenerationQueue] (queue.json):
     * one slot at a time, pause/resume, cancel, survives app restarts (a RUNNING item is re-queued),
     * every pad goes into the Samples inbox and the local [GeneratedLibrary] (name/model/seed/loop/slices).
     * A full 16-pad generation is appended to the current list; a single-category regeneration replaces
     * its entry. Progress: [AssistantUiState.packDone]/[packTotal]/[packCurrent], the PackService
     * notification and the «Готово: N из M» report.
     */
    fun generatePack(
        seed: Long,
        categories: List<String> = TinyGrooveCatalog.CATEGORIES,
        tags: List<String> = emptyList(),
        decay: Float? = null,
        brightness: Float? = null,
        pitch: Float? = null,
    ) {
        if (_state.value.packBusy) return
        val cats = if (categories.isEmpty()) TinyGrooveCatalog.CATEGORIES else categories.filter { it in TinyGrooveCatalog.CATEGORIES }
        if (cats.isEmpty()) return
        val items = cats.mapIndexed { i, cat ->
            QueueItem(
                id = "q$i", name = "${cat}_${i + 1}", category = cat, model = Stage3.MODEL_TINYGROOVE,
                prompt = "", tags = tags, seed = seed + i, decay = decay, brightness = brightness, pitch = pitch,
            )
        }
        packAccumulate = cats.size == TinyGrooveCatalog.CATEGORIES.size
        startPackQueue(items, seed)
    }

    /** Stage 3: TinyAudio-MF textures pack (prompt-based) with per-slot seeds; appended to the pack list. */
    fun generateTexturePack(prompt: String, seed: Long, count: Int = 4) {
        if (_state.value.packBusy) return
        val text = prompt.trim()
        if (text.isEmpty()) {
            _state.update { it.copy(packError = "Пустое описание текстуры") }
            return
        }
        if (!_state.value.tinyAudioModelReady) {
            _state.update { it.copy(packError = "Модель TinyAudio-MF не скачана: Settings → Assistant → Генеративные модели.") }
            return
        }
        val n = count.coerceIn(1, 16)
        val slug = text.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').take(24).ifBlank { "texture" }
        val items = (0 until n).map { i ->
            QueueItem(
                id = "t$i", name = "texture_${i + 1}", category = slug, model = Stage3.MODEL_TEXTURE,
                prompt = text, seed = seed + i, durationMs = 1000,
            )
        }
        packAccumulate = true
        startPackQueue(items, seed)
    }

    private var packAccumulate = true

    private val packQueue: GenerationQueue by lazy { GenerationQueue(File(stage3Dir, "queue.json")) }

    private fun startPackQueue(items: List<QueueItem>, seed: Long) {
        if (!samplesInbox.exists()) samplesInbox.mkdirs()
        packQueue.reset(items)
        _state.update {
            it.copy(
                packBusy = true, packPaused = false, packDone = 0, packTotal = items.size,
                packCurrent = null, packSeed = seed, packError = null,
                packMessage = "Генерация пака: 0/${items.size}…", packSlicePlaying = null,
            )
        }
        PackService.start(app, items.size)
        packJob = work.launch { runPackQueue() }
    }

    /** Runs the persisted queue; pads are appended to the UI list and stored in the library. */
    private suspend fun runPackQueue() {
        try {
            val q = packQueue
            val restored = q.state.items.filter { it.status == QueueStatus.DONE && it.padId != null }.mapNotNull { item ->
                generatedLibrary.findPad(item.padId!!)?.let { padToUi(it) }
            }
            if (restored.isNotEmpty()) {
                _state.update { cur ->
                    val known = cur.packPads.mapNotNull { it.padId }.toSet()
                    cur.copy(packPads = cur.packPads + restored.filter { it.padId !in known })
                }
            }
            val end = q.run(
                sampleGenerator = tinyGroove,
                textureGenerator = if (_state.value.tinyAudioModelReady) tinyAudioEngine else null,
                outDir = samplesInbox,
                onProgress = { done, total, cur ->
                    _state.update {
                        it.copy(
                            packDone = done, packTotal = total, packCurrent = cur.name,
                            packMessage = "Генерация пака: $done/$total (${cur.name})…",
                        )
                    }
                    PackService.update(app, done, total, "Генерация пака: $done из $total (${cur.name})")
                },
                onPad = { pad ->
                    val stored = generatedLibrary.addPad(pad, File(samplesInbox, pad.file))
                    val ui = padToUi(stored)
                    if (packAccumulate) {
                        _state.update { it.copy(packPads = it.packPads + ui) }
                    } else {
                        _state.update { cur ->
                            val list = cur.packPads.toMutableList()
                            val idx = list.indexOfLast { it.category == ui.category }
                            if (idx >= 0) list[idx] = ui else list.add(ui)
                            cur.copy(packPads = list)
                        }
                    }
                    refreshLibraryState()
                },
            )
            val report = end.report()
            _state.update { cur ->
                cur.copy(
                    packBusy = false, packCurrent = null, packPaused = false,
                    packMessage = report + if (end.failed > 0) " · ${end.items.firstOrNull { it.error != null }?.error ?: ""}" else "",
                    packError = if (end.done == 0) end.items.firstOrNull { it.error != null }?.error ?: "Не удалось сгенерировать ни одного пэда" else null,
                )
            }
            refreshStaged()
            refreshLibraryState()
            PackService.finish(app, report)
        } catch (e: CancellationException) {
            PackService.stop(app)
            throw e
        } catch (e: Throwable) {
            PackService.stop(app)
            _state.update {
                it.copy(
                    packBusy = false, packCurrent = null, packPaused = false, packMessage = null,
                    packError = "Генерация пака не удалась: ${(e.message ?: e::class.simpleName ?: "ошибка").take(240)}",
                )
            }
        }
    }

    private fun padToUi(pad: GeneratedPad): PackPadUi = PackPadUi(
        category = pad.category, ok = true, file = pad.file,
        sizeBytes = File(samplesInbox, pad.file).length(), padId = pad.id,
    )

    /** Pause the background queue between slots; the state is persisted in queue.json. */
    fun pausePack() {
        if (!_state.value.packBusy) return
        packQueue.pause()
        _state.update { it.copy(packPaused = true, packMessage = "Пауза: ${it.packDone} из ${it.packTotal} (следующий слот — после «Продолжить»)") }
    }

    /** Resume the queue (after a pause or after an app restart). */
    fun resumePack() {
        val cur = _state.value
        if (cur.packBusy) {
            packQueue.resumeQueue()
            _state.update { it.copy(packPaused = false, packMessage = "Генерация пака: ${it.packDone}/${it.packTotal}…") }
            return
        }
        if (packJob?.isActive == true) return
        val st = packQueue.state
        if (st.pending == 0) return
        packQueue.resumeQueue()
        _state.update {
            it.copy(
                packBusy = true, packPaused = false, packTotal = st.total, packDone = st.done,
                packMessage = "Генерация пака: ${st.done}/${st.total}…",
            )
        }
        PackService.start(app, st.total)
        packJob = work.launch { runPackQueue() }
    }

    /** Cancels every queued slot: the current slot finishes, the rest are marked CANCELLED. */
    fun cancelPack() {
        val cur = _state.value
        if (!cur.packBusy && cur.packTotal == 0) return
        runCatching { packQueue.cancel() }
        packJob?.cancel()
        packJob = null
        PackService.stop(app)
        _state.update {
            it.copy(
                packBusy = false, packPaused = false, packCurrent = null,
                packMessage = "Генерация отменена: ${it.packDone} из ${it.packTotal} готово",
            )
        }
    }

    /** Resumes a queue interrupted by an app restart: re-queues the RUNNING slot and continues (unless paused). */
    private suspend fun resumePackIfNeeded() {
        val st = runCatching { packQueue.load() }.getOrNull() ?: return
        if (st.pending == 0) return
        _state.update {
            it.copy(
                packPads = st.items.filter { i -> i.status == QueueStatus.DONE && i.padId != null }
                    .mapNotNull { i -> generatedLibrary.findPad(i.padId!!)?.let { p -> padToUi(p) } },
                packTotal = st.total, packDone = st.done, packPaused = st.paused,
                packSeed = st.items.firstOrNull()?.seed ?: 0,
                packMessage = if (st.paused) "Пауза: ${st.done} из ${st.total} (очередь сохранена)"
                else "Продолжение генерации: ${st.done} из ${st.total}…",
            )
        }
        if (st.paused) return
        _state.update { it.copy(packBusy = true) }
        PackService.start(app, st.total)
        packJob = work.launch { runPackQueue() }
    }

    // ---- Stage 3: generated library, pad editing (loop / slices / same seed), kit pipeline ----

    fun refreshLibraryState() {
        _state.update { it.copy(libraryPads = generatedLibrary.pads, libraryKits = generatedLibrary.kits) }
    }

    /** Opens/closes the loop/slices editor of one generated pad ([padId] = null closes). */
    fun packEditToggle(padId: String?) {
        _state.update { it.copy(packEditPadId = if (it.packEditPadId == padId) null else padId) }
    }

    fun editPackPad(padId: String, transform: (GeneratedPad) -> GeneratedPad) {
        val pad = generatedLibrary.findPad(padId) ?: return
        generatedLibrary.updatePad(transform(pad))
        refreshLibraryState()
    }

    /** Loop of a generated pad in source frames (clamped; start < end). */
    fun setPackPadLoop(padId: String, start: Int, end: Int) =
        editPackPad(padId) { SampleEdits.setLoop(it, start, end) }

    fun clearPackPadLoop(padId: String) = editPackPad(padId) { SampleEdits.clearLoop(it) }

    /** Slices 4/8/16 on a generated pad; 0 removes them. */
    fun setPackPadSlices(padId: String, count: Int) =
        editPackPad(padId) { if (count <= 0) SampleEdits.clearSlices(it) else SampleEdits.setSliceCount(it, count) }

    /** Audition one slice of a generated pad (decodes the pad WAV and plays that slice). */
    fun playPackSlice(padId: String, slice: Int) {
        val pad = generatedLibrary.findPad(padId) ?: return
        val key = "slice:$padId:$slice"
        if (previewKey == key) {
            stopPreview()
            return
        }
        work.launch {
            val pcm = withContext(Dispatchers.IO) { SampleEdits.slicePcm(pad, slice, samplesInbox) }
            if (pcm == null) {
                _state.update { it.copy(packError = "Слайс ${slice + 1} недоступен: нет слайсов или WAV не читается") }
                return@launch
            }
            val shorts = ShortArray(pcm.size) { pcm[it].toShort() }
            playPcm(key, PackAudio.Pcm(pad.rate, shorts)) { msg -> _state.update { it.copy(packError = msg) } }
            _state.update { it.copy(packSlicePlaying = key) }
        }
    }

    /** «Перегенерировать слот с тем же seed»: the generator runs again with the pad's seed and params. */
    fun regeneratePackPad(padId: String) {
        val pad = generatedLibrary.findPad(padId) ?: return
        if (_state.value.packBusy) return
        work.launch {
            try {
                val out = withContext(Dispatchers.IO) {
                    SampleEdits.regenerate(
                        pad = pad, sampleGenerator = tinyGroove,
                        textureGenerator = if (_state.value.tinyAudioModelReady) tinyAudioEngine else null,
                        outDir = samplesInbox,
                    )
                }
                generatedLibrary.updatePad(out)
                _state.update { cur ->
                    cur.copy(
                        packPads = cur.packPads.map {
                            if (it.padId == padId) it.copy(file = out.file, sizeBytes = File(samplesInbox, out.file).length()) else it
                        },
                        libraryPads = generatedLibrary.pads,
                        packMessage = "«${pad.name}» перегенерирован с тем же seed ${out.seed}",
                        packError = null,
                    )
                }
                refreshStaged()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(packError = "Регенерация не удалась: ${(e.message ?: e::class.simpleName ?: "ошибка").take(240)}") }
            }
        }
    }

    /** Stage 3E: adds library pads into the current pack (re-fill without regenerating). */
    fun packFromLibrary(count: Int = 16) {
        val pads = generatedLibrary.pads.takeLast(count.coerceIn(1, Stage3.MAX_PACK_SLOTS))
        if (pads.isEmpty()) return
        val restored = generatedLibrary.restoreToInbox(pads, samplesInbox)
        val known = _state.value.packPads.mapNotNull { it.padId }.toSet()
        val ui = restored.map { padToUi(it) }
        val added = ui.filter { it.padId !in known }
        _state.update {
            it.copy(packPads = it.packPads + added, packMessage = "Из библиотеки в пак: ${added.size} пад(ов)")
        }
        refreshStaged()
    }

    /** Pack diff text shown before applying to the draft (per-slot effect of the chosen policy). */
    fun packDiffText(): String? {
        val st = _state.value
        val draft = st.draft ?: return null
        val ok = st.packPads.filter { it.ok && it.file != null }
        if (ok.isEmpty()) return null
        val pads = ok.map { GeneratedPad(name = it.file!!, category = it.category, file = it.file) }
        return PackPlanner.diff(draft, pads, st.packPolicy, st.draftMarked).text()
    }

    /**
     * «Сгенерировать кит» (stage 3A): generates 11 pads (kick..crash) through the queue, applies them to
     * the bank draft with the current pack policy, assigns the 11 keys to those user samples (factory
     * samples fill any missing keys) and saves the kit as K1..K8 (KIT_PUT + KIT_GET).
     */
    fun generateKit(seed: Long, name: String = "GenKit", slot: Int? = null) {
        val st = _state.value
        if (st.packBusy || st.kitBusy) return
        if (st.draft == null) {
            _state.update { it.copy(kitError = "Сначала «Прочитать банк»: кит ссылается на сэмплы банка.", kitMessage = null) }
            return
        }
        usbBankGuard()?.let { guard ->
            _state.update { it.copy(kitError = guard, kitMessage = null) }
            return
        }
        val layout = runCatching { loadKitLayoutBlocking() }.getOrNull()
        if (layout == null) {
            _state.update { it.copy(kitError = "kitdata.json не загружен") }
            return
        }
        val cats = listOf("kick", "snare", "hat_closed", "hat_open", "clap", "tom", "conga", "shaker", "rim", "cowbell", "crash")
        val items = (0 until layout.keyCount).map { i ->
            val cat = cats[i % cats.size]
            QueueItem(id = "k${i + 1}", name = "kit_${i + 1}_$cat", category = cat, model = Stage3.MODEL_TINYGROOVE, seed = seed + i)
        }
        packAccumulate = true
        _state.update { it.copy(kitPipelineMessage = "Генерация кита: ${items.size} падов…", kitError = null) }
        startPackQueue(items, seed)
        val job = packJob
        work.launch {
            job?.join()
            val after = _state.value
            if (after.packError != null) {
                _state.update { it.copy(kitPipelineMessage = "Кит не собран: ${after.packError}") }
                return@launch
            }
            _state.update { it.copy(kitPipelineMessage = "Пак готов: применяю к драфту и назначаю ${layout.keyCount} клавиш…") }
            applyPackToDraft()
            val applied = _state.value
            val draft = applied.draft
            if (draft == null || applied.draftError != null) {
                _state.update { it.copy(kitPipelineMessage = "Кит не собран: ${applied.draftError ?: "драфт не обновился"}") }
                return@launch
            }
            val slots = draft.slots
            val own = slots.indices.filter { !slots[it].isFactory && !slots[it].isWavetable }
            val keys = ArrayList<KitKeyChoice>()
            for (idx in own.takeLast(layout.keyCount)) keys += KitKeyChoice.user(slots[idx])
            var fill = 0
            while (keys.size < layout.keyCount) { keys += KitKeyChoice.factory(fill % layout.nfact); fill++ }
            _state.update {
                it.copy(
                    kitBase = KitImage.of(layout.kits[0].img, layout), kitBaseId = "f0",
                    kitName = KitMaker.cleanName(layout, name), kitKeys = keys,
                    kitChanged = keys.indices.toSet(), kitSlot = slot ?: it.kitSlot ?: 0,
                    kitError = null, kitReadback = null,
                )
            }
            kitSave()
            _state.update { it.copy(kitPipelineMessage = "Кит «${KitMaker.cleanName(layout, name)}»: банк + KIT_PUT отправлены (статус в Kit-секции)") }
        }
    }


    /** Moves a pack entry up ([delta] = -1) or down (+1); the order here is the order applied to the bank. */
    fun movePackPad(index: Int, delta: Int) {
        _state.update { cur ->
            val to = index + delta
            if (index !in cur.packPads.indices || to !in cur.packPads.indices) cur
            else {
                val l = cur.packPads.toMutableList()
                val p = l.removeAt(index)
                l.add(to, p)
                cur.copy(packPads = l, packMessage = "Порядок пака изменён: ${cur.packPads.size} сэмплов")
            }
        }
    }

    /** Removes one entry from the pack list (its generated `pack_*.wav` file is deleted from the inbox). */
    fun removePackPad(index: Int) {
        val cur = _state.value
        val pad = cur.packPads.getOrNull(index) ?: return
        val next = cur.packPads.filterIndexed { i, _ -> i != index }
        _state.update { it.copy(packPads = next, packError = null, packMessage = "Удалён из пака: ${pad.file ?: pad.category} (в паке ${next.size})") }
        val f = pad.file
        if (f != null && f.startsWith("pack_")) {
            work.launch {
                withContext(Dispatchers.IO) { runCatching { File(samplesInbox, f).delete() } }
                refreshStaged()
            }
        }
    }

    /** Empties the pack list and deletes its generated `pack_*.wav` files from the inbox. */
    fun clearPack() {
        val cur = _state.value
        val files = cur.packPads.mapNotNull { it.file }.filter { it.startsWith("pack_") }
        stopPreview()
        _state.update {
            it.copy(
                packPads = emptyList(), packError = null,
                packMessage = if (files.isEmpty()) "Пак пуст" else "Пак очищен: удалено ${files.size} файлов, в паке 0 сэмплов",
            )
        }
        if (files.isNotEmpty()) {
            work.launch {
                withContext(Dispatchers.IO) { for (f in files) runCatching { File(samplesInbox, f).delete() } }
                refreshStaged()
            }
        }
    }

    /** Plays/stops the newest generated pad of a category (4×4 grid preview). */
    fun playPackPad(category: String) {
        val pad = _state.value.packPads.lastOrNull { it.category == category && it.ok && it.file != null } ?: return
        playPackFile(pad.file!!, category)
    }

    /** Plays/stops one staged WAV of the pack (pack list rows); [category] is optional for the playing flag. */
    fun playPackFile(file: String, category: String? = null) {
        val st = _state.value
        val cat = category ?: st.packPads.firstOrNull { it.file == file }?.category ?: "sample"
        val key = "pad:$cat|$file"
        if (previewKey == key) {
            stopPreview()
            return
        }
        work.launch {
            val pcm = withContext(Dispatchers.IO) { PackAudio.readWav(File(samplesInbox, file)) }
            if (pcm == null) {
                _state.update { it.copy(packError = "Не удалось прочитать WAV $file (нужен 16-bit mono)") }
                return@launch
            }
            playPcm(key, pcm) { msg -> _state.update { it.copy(packError = msg) } }
        }
    }

    /** Stops any preview that is playing (pack pad, draft slot or generated texture). */
    fun stopPackPad() = stopPreview()

    // ---- single preview channel: one AudioTrack at a time for pack pads, draft slots and textures ----

    @Volatile private var previewKey: String? = null
    private var previewTrack: AudioTrack? = null
    private var previewJob: kotlinx.coroutines.Job? = null

    private fun stopPreview() {
        previewJob?.cancel()
        previewJob = null
        val t = previewTrack
        previewTrack = null
        previewKey = null
        if (t != null) {
            runCatching { t.stop() }
            runCatching { t.release() }
        }
        _state.update { cur ->
            if (cur.packPlaying != null || cur.packPlayingFile != null || cur.draftPlaying != null || cur.modelsPlaying != null)
                cur.copy(packPlaying = null, packPlayingFile = null, draftPlaying = null, modelsPlaying = null)
            else cur
        }
    }

    private fun playPcm(key: String, pcm: PackAudio.Pcm, fail: (String) -> Unit) {
        stopPreview()
        val track = runCatching { PackAudio.newTrack(pcm) }.getOrNull()
        if (track == null) {
            fail("AudioTrack недоступен на этом устройстве")
            return
        }
        previewTrack = track
        previewKey = key
        _state.update { cur ->
            when {
                key.startsWith("slot:") -> cur.copy(
                    draftPlaying = key.removePrefix("slot:").toIntOrNull(),
                    packPlaying = null, packPlayingFile = null, modelsPlaying = null,
                )
                key.startsWith("models:") -> cur.copy(
                    modelsPlaying = key.removePrefix("models:"),
                    packPlaying = null, packPlayingFile = null, draftPlaying = null,
                )
                key.startsWith("pad:") -> {
                    val body = key.removePrefix("pad:")
                    cur.copy(
                        packPlaying = body.substringBefore("|"),
                        packPlayingFile = body.substringAfter("|", ""),
                        draftPlaying = null, modelsPlaying = null,
                    )
                }
                else -> cur
            }
        }
        previewJob = work.launch {
            try {
                runCatching { track.play() }
                delay((pcm.samples.size * 1000L / pcm.rate.coerceAtLeast(1)).coerceAtLeast(40L) + 150L)
            } finally {
                if (previewTrack === track) {
                    previewTrack = null
                    runCatching { track.stop() }
                    runCatching { track.release() }
                    if (previewKey == key) {
                        previewKey = null
                        _state.update { cur -> cur.copy(packPlaying = null, packPlayingFile = null, draftPlaying = null, modelsPlaying = null) }
                    }
                }
            }
        }
    }

    /** Decodes one draft slot for preview: KEPT via IMA ADCPM (wavetable is not playable), NEW from its staged WAV. */
    private fun decodeSlotPcm(slot: BankDraftSlot): PackAudio.Pcm? {
        if (slot.kind == BankDraftSlot.Kind.KEPT || slot.kind == BankDraftSlot.Kind.RAW) {
            val o = if (slot.kind == BankDraftSlot.Kind.KEPT) slot.original else slot.raw
            o ?: return null
            if (Bank.isWt(o)) return null
            val rate = slot.rate ?: o.rate ?: 22050
            val ints = Bank.imaDecode(o.adpcm, o.n)
            return PackAudio.Pcm(rate, ShortArray(ints.size) { ints[it].coerceIn(-32768, 32767).toShort() })
        }
        val name = slot.file ?: return null
        val f = File(samplesInbox, name)
        if (!f.isFile) return null
        val w = Bank.readWav(f.readBytes())
        val target = slot.rate ?: w.rate.let { if (it in Bank.RATES.toList()) it else 22050 }
        val ar = Bank.atRate(w.x, w.rate, w.loop, target)
        return PackAudio.Pcm(target, ShortArray(ar.s.size) { ar.s[it].coerceIn(-32768, 32767).toShort() })
    }

    // ---- Samples tab: bank draft (read → edit → plan → confirm → commit through the shared BankPlanStore) ----

    private val draftGen = java.util.concurrent.atomic.AtomicLong(0)
    private var draftBuildJob: kotlinx.coroutines.Job? = null
    private val draftWaveGen = java.util.concurrent.atomic.AtomicLong(0)
    private var draftWaveJob: kotlinx.coroutines.Job? = null

    private fun draftSession() = BankSession(controller, samplesInbox)

    private fun draftErrText(e: Throwable): String = when (e) {
        is Bank.BankError -> e.message ?: "ошибка драфта"
        else -> (e.message ?: e::class.simpleName ?: "ошибка").take(300)
    }

    /** Honest bank error hint: not connected / USB-only / slot limit / too long / bank changed since load. */
    private fun bankHint(e: Throwable): String {
        val raw = e.message ?: e::class.simpleName ?: "ошибка"
        return when {
            raw.contains("Bluetooth MIDI") || raw.contains("BLE_BANK", true) ->
                "Банк сэмплов недоступен по Bluetooth MIDI — подключи FM-1 по USB и повтори. ($raw)"
            raw.contains("not connected", true) || raw.contains("не подключ") ->
                "FM-1 не подключён: подключи его по USB и повтори. ($raw)"
            raw.contains("too long", true) ->
                "Не помещается в банк FM-1: $raw. Удали ненужные слоты или уменьши качество (rate)."
            raw.contains("изменился с момента") || raw.contains("нечего записывать") || raw.contains("лимит") -> raw
            raw.contains("LOOM-8") -> raw
            else -> raw.take(300)
        }
    }

    private fun usbBankGuard(): String? {
        val st = _state.value
        return when {
            !st.device.connected -> "FM-1 не подключён: подключи его по USB (кнопка Connect в Assistant или на вкладке FM-1). Чтение и запись банка — только по USB-MIDI."
            controller.kind == TransportKind.BLE_MIDI -> "Банк сэмплов недоступен по Bluetooth MIDI — подключи FM-1 по USB и повтори."
            else -> null
        }
    }

    /** Replaces the draft and asynchronously recomputes its summary/diff (decoding WAVs happens off the main thread). */
    private fun setDraft(newDraft: BankDraft?, message: String? = null) {
        val gen = draftGen.incrementAndGet()
        draftBuildJob?.cancel()
        _state.update { cur ->
            val newSel = newDraft?.let { d ->
                cur.draftSelected?.takeIf { it in d.slots.indices }
                    ?: d.slots.indexOfFirst { it.isOwn }.takeIf { it >= 0 }
                    ?: d.slots.indices.firstOrNull()
            }
            val newKey = newDraft?.let { d -> newSel?.let { i -> d.slots.getOrNull(i)?.let { waveKeyOf(it) } } }
            val sameWave = newKey != null && newKey == cur.draftWaveKey
            cur.copy(
                draft = newDraft,
                draftSummary = null,
                draftError = null,
                draftSelected = newSel,
                draftMarked = cur.draftMarked.filter { i -> newDraft != null && i in newDraft.slots.indices }.toSet(),
                bankPlanPending = null,
                draftPlaying = null,
                draftWave = if (sameWave) cur.draftWave else null,
                draftWaveKey = if (sameWave) cur.draftWaveKey else null,
                bankMessage = message ?: cur.bankMessage,
            )
        }
        if (newDraft == null) return
        draftBuildJob = work.launch {
            val r = runCatching { withContext(Dispatchers.IO) { BankDraftEditor(BankSession(controller, samplesInbox)).buildCandidate(newDraft) } }
            if (draftGen.get() != gen) return@launch
            r.onSuccess { b ->
                _state.update { cur -> if (cur.draft === newDraft) cur.copy(draftSummary = b.toSummary(newDraft), draftError = null) else cur }
            }.onFailure { e ->
                _state.update { cur -> if (cur.draft === newDraft) cur.copy(draftSummary = null, draftError = draftErrText(e)) else cur }
            }
        }
    }

    /** «Прочитать банк»: reads the current FM-1 sample bank and loads it into a draft (USB only). */
    fun readBank() {
        if (_state.value.bankLoading) return
        val guard = usbBankGuard()
        if (guard != null) {
            _state.update { it.copy(bankError = guard, bankMessage = null, bankPlanPending = null) }
            return
        }
        _state.update { it.copy(bankLoading = true, bankError = null, bankMessage = "Чтение банка с FM-1…", bankPlanPending = null) }
        work.launch {
            try {
                val session = draftSession()
                val draft = session.withBankSession { BankDraftEditor(session).load() }
                _state.update { it.copy(bankLoading = false) }
                setDraft(draft, message = "Банк прочитан: ${draft.slots.size} слотов (своих ${draft.userCount}/${Bank.BANK_N}, factory ${draft.factoryCount})")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(bankLoading = false, bankMessage = null, bankError = bankHint(e)) }
            }
        }
    }

    /** Selects a slot cell for the expandable field editor. */
    fun draftSelect(index: Int?) {
        _state.update { it.copy(draftSelected = index, draftError = null, draftWave = null, draftWaveKey = null) }
    }

    /** Toggles the checkbox of a cell (target of the «Заменить выбранные ячейки» policy). */
    fun draftToggleMark(index: Int) {
        _state.update { cur -> cur.copy(draftMarked = if (index in cur.draftMarked) cur.draftMarked - index else cur.draftMarked + index) }
    }

    fun draftClearMarks() {
        _state.update { it.copy(draftMarked = emptySet()) }
    }

    private fun editDraft(notice: String? = null, block: (BankDraftEditor, BankDraft) -> BankDraft) {
        val draft = _state.value.draft
        if (draft == null) {
            _state.update { it.copy(draftError = "Сначала прочитай банк с FM-1 (кнопка «Прочитать банк»)") }
            return
        }
        try {
            val ed = BankDraftEditor(BankSession(controller, samplesInbox))
            setDraft(block(ed, draft))
            _state.update { it.copy(draftError = null, draftNotice = notice) }
        } catch (e: Throwable) {
            _state.update { it.copy(draftError = draftErrText(e)) }
        }
    }

    private fun loadFactoryItems(): List<Bank.BankItem> =
        Bank.factoryItems(app.assets.open("bank/factory_bank.bin").readBytes())

    private fun loadBreaksItems(): List<Bank.BankItem> =
        Bank.keptOf(app.assets.open("bank/breaks.bin").readBytes()).filter { !Bank.isFactory(it) }

    /** Whether the draft currently holds the whole LOOM-8 factory set (all 13 names present as E_FACTORY). */
    fun draftHasFactory(): Boolean {
        val d = _state.value.draft ?: return false
        val fac = d.slots.filter { it.isFactory }.map { it.name }.toSet()
        return runCatching { loadFactoryItems().all { it.name in fac } }.getOrDefault(false)
    }

    /** Whether the draft holds all four breaks (classic/heat/choke/ecstasy). */
    fun draftHasBreaks(): Boolean {
        val d = _state.value.draft ?: return false
        val names = d.slots.map { it.name }.toSet()
        return runCatching { loadBreaksItems().all { it.name in names } }.getOrDefault(false)
    }

    /** Toggles the «Drums and instruments» factory set: adds missing RAW factory slots or removes all factory slots. */
    fun draftToggleFactory() {
        val has = draftHasFactory()
        work.launch {
            try {
                val items = withContext(Dispatchers.IO) { loadFactoryItems() }
                editDraft(
                    notice = if (has) "Factory-набор убран из черновика" else "Добавлен набор Drums and instruments (${items.size} factory-слотов)"
                ) { ed, d -> if (has) ed.removeFactory(d) else ed.addFactory(d, items) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(draftError = draftErrText(e)) }
            }
        }
    }

    /** Toggles the LOOM-8 breaks set (classic/heat/choke/ecstasy, user slots, root 53). */
    fun draftToggleBreaks() {
        val has = draftHasBreaks()
        work.launch {
            try {
                val items = withContext(Dispatchers.IO) { loadBreaksItems() }
                editDraft(
                    notice = if (has) "Breaks убраны из черновика" else "Добавлены breaks: ${items.joinToString { it.name }}"
                ) { ed, d -> if (has) ed.removeBreaks(d, items) else ed.addBreaks(d, items) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(draftError = draftErrText(e)) }
            }
        }
    }

    /** Imports one or several SAF files (WAV + AIFF, any audio through the decoder) and appends them as NEW slots. */
    fun draftAddFromUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        _state.update { it.copy(draftError = null, draftNotice = null) }
        work.launch {
            try {
                val errors = ArrayList<String>()
                val names = withContext(Dispatchers.IO) {
                    uris.mapIndexedNotNull { idx, uri ->
                        val label = SampleImport.displayName(app, uri) ?: "файл ${idx + 1}"
                        runCatching { SampleImport.importToInbox(app, uri, samplesInbox).name }
                            .onFailure { e -> errors.add("$label: ${(e.message ?: e::class.simpleName ?: "ошибка импорта").take(140)}") }
                            .getOrNull()
                    }
                }
                refreshStaged()
                if (names.isEmpty()) {
                    val detail = if (errors.isEmpty()) "" else " — ${errors.joinToString("; ")}"
                    throw IllegalArgumentException("ни один файл не импортирован$detail")
                }
                val ed = BankDraftEditor(draftSession())
                val res = ed.addFilesFitting(_state.value.draft ?: throw IllegalArgumentException("Сначала прочитай банк с FM-1"), names)
                if (res.added.isNotEmpty()) setDraft(res.draft)
                val allErrors = errors + res.errors
                val addedText = if (res.added.isEmpty()) "Ни один сэмпл не добавлен"
                    else "Добавлено сэмплов: ${res.added.size} (${res.added.joinToString()})"
                val errText = if (allErrors.isEmpty()) null else "Не добавлены: ${allErrors.joinToString("; ")}".take(400)
                _state.update {
                    it.copy(
                        draftNotice = if (res.added.isEmpty()) null else addedText.take(400),
                        draftError = if (errText != null) errText else if (res.added.isEmpty()) "$addedText".take(400) else null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(draftError = "Не удалось импортировать сэмплы: ${(e.message ?: e::class.simpleName ?: "ошибка").take(350)}") }
            }
        }
    }

    /** Imports one or several WAV files and adds them as jacquard wavetable RAW slots (E_WT). */
    fun draftAddWavetablesFromUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        _state.update { it.copy(draftError = null, draftNotice = null) }
        work.launch {
            try {
                val errors = ArrayList<String>()
                val names = withContext(Dispatchers.IO) {
                    uris.mapIndexedNotNull { idx, uri ->
                        val label = SampleImport.displayName(app, uri) ?: "файл ${idx + 1}"
                        runCatching { SampleImport.importToInbox(app, uri, samplesInbox).name }
                            .onFailure { e -> errors.add("$label: ${(e.message ?: e::class.simpleName ?: "ошибка импорта").take(140)}") }
                            .getOrNull()
                    }
                }
                refreshStaged()
                if (names.isEmpty()) {
                    val detail = if (errors.isEmpty()) "" else " — ${errors.joinToString("; ")}"
                    throw IllegalArgumentException("ни один файл не импортирован$detail")
                }
                val ed = BankDraftEditor(draftSession())
                val res = ed.addWavetablesFitting(_state.value.draft ?: throw IllegalArgumentException("Сначала прочитай банк с FM-1"), names)
                if (res.added.isNotEmpty()) setDraft(res.draft)
                val allErrors = errors + res.errors
                val addedText = if (res.added.isEmpty()) "Ни одна wavetable не добавлена"
                    else "Добавлено wavetables: ${res.added.size}"
                val errText = if (allErrors.isEmpty()) null else "Не добавлены: ${allErrors.joinToString("; ")}".take(400)
                _state.update {
                    it.copy(
                        draftNotice = if (res.added.isEmpty()) null else addedText.take(400),
                        draftError = if (errText != null) errText else if (res.added.isEmpty()) addedText.take(400) else null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(draftError = "Не удалось добавить wavetable: ${(e.message ?: e::class.simpleName ?: "ошибка").take(350)}") }
            }
        }
    }

    /**
     * «Сбросить изменения»: re-reads the bank from the FM-1 (fresh `readBank` in a bank session) and rebuilds
     * the draft from it. When the device is unreachable (not connected / BLE / read error) the message is
     * honest and the draft falls back to the last read snapshot (no silent lie, no device write).
     */
    fun draftDiscard() {
        if (_state.value.bankLoading) return
        val old = _state.value.draft
        val guard = usbBankGuard()
        if (guard != null) {
            val msg = if (old != null) {
                runCatching {
                    val ed = BankDraftEditor(draftSession())
                    val reset = ed.reset(old).copy(defaultRate = old.defaultRate)
                    setDraft(reset)
                }
                _state.update { it.copy(draftMarked = emptySet()) }
                "$guard Перечитать банк нельзя — черновик возвращён к последнему прочитанному снимку (fallback, без чтения с FM-1)."
            } else guard
            _state.update { it.copy(draftError = msg, draftNotice = null) }
            return
        }
        _state.update {
            it.copy(
                bankLoading = true, bankError = null, bankMessage = "Перечитывание банка с FM-1…",
                draftError = null, draftNotice = null, bankPlanPending = null,
            )
        }
        work.launch {
            try {
                val session = draftSession()
                val fresh = session.withBankSession { BankDraftEditor(session).load() }
                val keepDefault = _state.value.draft?.defaultRate
                _state.update { it.copy(bankLoading = false, draftMarked = emptySet(), bankError = null) }
                setDraft(
                    if (keepDefault != null) fresh.copy(defaultRate = keepDefault) else fresh,
                    message = "Изменения сброшены: банк перечитан с FM-1 (${fresh.slots.size} слотов, своих ${fresh.userCount}/${Bank.BANK_N}, factory ${fresh.factoryCount})",
                )
                _state.update { it.copy(draftNotice = "Черновик пересобран из свежего банка FM-1") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val why = bankHint(e)
                val cur = _state.value.draft
                if (cur != null) {
                    runCatching {
                        val ed = BankDraftEditor(draftSession())
                        setDraft(ed.reset(cur).copy(defaultRate = cur.defaultRate))
                    }
                    _state.update {
                        it.copy(
                            bankLoading = false, bankMessage = null, draftMarked = emptySet(),
                            draftNotice = null,
                            draftError = "Не удалось перечитать банк с FM-1: $why Черновик возвращён к последнему прочитанному снимку (fallback, без записи на FM-1).",
                        )
                    }
                } else {
                    _state.update { it.copy(bankLoading = false, bankMessage = null, bankError = why) }
                }
            }
        }
    }

    /** Global quality default for all NEW slots (official page select: 0 = Auto / 32000 / 22050 / 16000 / 11025). */
    fun draftSetDefaultRate(rate: Int) = editDraft(
        notice = when (rate) {
            0 -> "Качество новых слотов: Auto (22050→16000→11025 Гц по размеру)"
            else -> "Качество новых слотов: $rate Гц (для всего пака; per-slot quality в редакторе переопределяет)"
        }
    ) { ed, d -> ed.setDefaultRate(d, rate) }

    private fun waveKeyOf(s: BankDraftSlot): String? {
        if (s.isWavetable) return null
        val o = s.original ?: s.raw
        return "${s.identity}|${s.kind}|${s.file}|${s.rate}|${s.srcRate}|${o?.n}|${o?.rate}"
    }

    /** Loads waveform peaks of the selected draft slot for the visual editor (off the main thread, stale-safe). */
    fun loadDraftWave(index: Int) {
        val d = _state.value.draft ?: return
        val s = d.slots.getOrNull(index) ?: return
        val key = waveKeyOf(s)
        if (key == null) {
            _state.update { it.copy(draftWave = null, draftWaveKey = null) }
            return
        }
        if (_state.value.draftWaveKey == key && _state.value.draftWave != null) return
        val gen = draftWaveGen.incrementAndGet()
        draftWaveJob?.cancel()
        _state.update { it.copy(draftWave = null, draftWaveKey = key) }
        draftWaveJob = work.launch {
            val res = runCatching { withContext(Dispatchers.IO) { Waveform.forSlot(s, samplesInbox) } }
            if (draftWaveGen.get() != gen) return@launch
            res.onSuccess { w -> _state.update { if (it.draftWaveKey == key) it.copy(draftWave = w) else it } }
        }
    }

    /** Drags loop start/end on the waveform: frame is clamped/validated by [Waveform.moveLoop] + patchSlot. */
    fun draftMoveLoopEdge(index: Int, edge: Int, frame: Int) = editDraft { ed, d ->
        val s = d.slots.getOrNull(index) ?: return@editDraft d
        val frames = Waveform.loopFrames(s, d.defaultRate)
        val lp = Waveform.moveLoop(s.loop, edge, frame, frames) ?: return@editDraft d
        ed.patchSlot(d, index, loop = lp)
    }

    /** Adds a slice point at fraction [frac] (0..65535) if it is valid for the slot; reports why not honestly. */
    fun draftAddCut(index: Int, frac: Int) {
        val d = _state.value.draft ?: return
        val s = d.slots.getOrNull(index) ?: return
        val n = Waveform.cutFrames(s, d.defaultRate, _state.value.draftSummary?.chosenRate ?: 0)
        val cuts = s.cuts ?: intArrayOf(0)
        val c = Waveform.addCut(cuts, frac.toDouble(), n)
        if (c == null) {
            val why = if (cuts.size >= Bank.CUT_MAX) "максимум ${Bank.CUT_MAX} срезов" else "здесь нет места для точки (срез короче ${Bank.CUT_MIN} сэмплов)"
            _state.update { it.copy(draftError = "Точку среза добавить нельзя: $why") }
            return
        }
        draftPatch(index, cuts = c)
    }

    /** Moves slice point [k] (not the first) to fraction [frac], stopped at its neighbours. */
    fun draftMoveCut(index: Int, k: Int, frac: Int) {
        val d = _state.value.draft ?: return
        val s = d.slots.getOrNull(index) ?: return
        val n = Waveform.cutFrames(s, d.defaultRate, _state.value.draftSummary?.chosenRate ?: 0)
        val cuts = s.cuts ?: return
        val c = Waveform.moveCut(cuts, k, frac.toDouble(), n) ?: return
        if (c.contentEquals(cuts)) return
        draftPatch(index, cuts = c)
    }

    /** Removes slice point [k] (not the first); the last movable one clears slices. */
    fun draftRemoveCut(index: Int, k: Int) {
        val d = _state.value.draft ?: return
        val s = d.slots.getOrNull(index) ?: return
        val cuts = s.cuts ?: return
        val c = Waveform.removeCut(cuts, k) ?: return
        draftPatch(index, cuts = if (c.isEmpty()) IntArray(0) else c)
    }

    /** Even slices (4/8/16) for a draft slot: generates cuts in [0..65535] within the sample's final length. */
    fun draftEvenCuts(index: Int, count: Int) {
        val d = _state.value.draft ?: return
        val s = d.slots.getOrNull(index) ?: return
        val defaultRate = d.defaultRate
        val chosen = _state.value.draftSummary?.chosenRate ?: 0
        val frames = when (s.kind) {
            BankDraftSlot.Kind.KEPT, BankDraftSlot.Kind.RAW -> Waveform.loopFrames(s, defaultRate)
            BankDraftSlot.Kind.NEW -> {
                // Prefer the concrete build rate when known; otherwise the shortest allowed length so
                // slices stay valid at every possible rate (official cutLen semantics).
                val target = s.rate ?: defaultRate ?: chosen
                if (target > 0) Waveform.cutFrames(s.copy(rate = target), defaultRate, chosen)
                else Waveform.cutFrames(s, defaultRate, chosen)
            }
        }
        val cuts = Bank.evenCuts(count, frames)
        if (cuts == null) {
            _state.update { it.copy(draftError = "Сэмпл «${s.name}» слишком короткий для $count равных срезов (нужно ≥ ${count * Bank.CUT_MIN} сэмплов)") }
            return
        }
        draftPatch(index, cuts = cuts)
    }

    /** Patches header metadata of the draft slot (name ≤ 11 chars, root 0..127, bars 0..16, rate 0=auto, loop, slices). */
    fun draftPatch(
        index: Int,
        name: String? = null,
        root: Int? = null,
        bars: Int? = null,
        rate: Int? = null,
        loop: IntArray? = null,
        cuts: IntArray? = null,
    ) = editDraft { ed, d -> ed.patchSlot(d, index, name = name?.take(Bank.NAME_MAX), root = root, bars = bars, loop = loop, rate = rate, cuts = cuts) }

    /** Removes the slot at [index]; following slots shift down (renumbered on build). */
    fun draftRemove(index: Int) = editDraft { ed, d -> ed.removeSlot(d, index) }

    /** Moves the draft slot at [index] by [delta] (+1 down / -1 up). */
    fun draftMove(index: Int, delta: Int) = editDraft { ed, d ->
        val to = (index + delta).coerceIn(0, d.slots.size - 1)
        if (to == index) d else ed.moveSlot(d, index, to)
    }

    /** Replaces the slot's audio with a staged WAV name from the Samples inbox. */
    fun draftReplaceFile(index: Int, file: String, allowFactory: Boolean = false) =
        editDraft { ed, d -> ed.replaceSlot(d, index, file, allowFactoryReplace = allowFactory) }

    /** Imports a WAV (SAF OpenDocument) into the Samples inbox and replaces the selected slot with it. */
    fun draftReplaceFromUri(index: Int, uri: Uri, allowFactory: Boolean = false) {
        work.launch {
            try {
                val f = withContext(Dispatchers.IO) { SampleImport.importToInbox(app, uri, samplesInbox) }
                refreshStaged()
                editDraft { ed, d -> ed.replaceSlot(d, index, f.name, allowFactoryReplace = allowFactory) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(draftError = "Не удалось импортировать WAV: ${(e.message ?: e::class.simpleName ?: "ошибка").take(200)}") }
            }
        }
    }

    /** Play/Stop a draft slot through AudioTrack (KEPT/RAW: ADPCM decode; NEW: staged WAV via decoder). */
    fun playDraftSlot(index: Int) {
        val st = _state.value
        val slot = st.draft?.slots?.getOrNull(index) ?: return
        val key = "slot:$index"
        if (previewKey == key) {
            stopPreview()
            return
        }
        work.launch {
            val pcm = withContext(Dispatchers.IO) { runCatching { decodeSlotPcm(slot) }.getOrNull() }
            if (pcm == null) {
                _state.update {
                    it.copy(draftError = if (slot.isWavetable) "Wavetable-слот «${slot.name}» не воспроизводится как обычный сэмпл" else "Не удалось прочитать сэмпл «${slot.name}» для превью")
                }
                return@launch
            }
            playPcm(key, pcm) { msg -> _state.update { it.copy(draftError = msg) } }
        }
    }

    fun setPackPolicy(p: PackPolicy) {
        _state.update { it.copy(packPolicy = p) }
    }

    /** Applies the accumulated pack to the draft with [AssistantUiState.packPolicy] (pure draft edit, no device I/O). */
    fun applyPackToDraft() {
        val st = _state.value
        val draft = st.draft
        if (draft == null) {
            _state.update { it.copy(bankError = "Сначала прочитай банк с FM-1 («Прочитать банк») — политика применяется к текущему банку.", bankMessage = null) }
            return
        }
        val files = st.packPads.filter { it.ok && it.file != null }.map { it.file!! }
        if (files.isEmpty()) {
            _state.update { it.copy(draftError = "Пак пуст: сгенерируй сэмплы tinygroove («Сгенерировать пак»)") }
            return
        }
        try {
            val ed = BankDraftEditor(BankSession(controller, samplesInbox))
            val next = BankPackPolicy.apply(ed, draft, files, st.packPolicy, st.draftMarked)
            val label = when (st.packPolicy) {
                PackPolicy.APPEND -> "Дописать в конец"
                PackPolicy.REPLACE_SELECTED -> "Заменить выбранные ячейки"
                PackPolicy.REPLACE_ALL -> "Заменить весь банк этим паком"
            }
            setDraft(next, message = "Пак (${files.size} сэмплов) применён к драфту: $label. Проверь diff и нажми «Записать на FM-1».")
        } catch (e: Throwable) {
            _state.update { it.copy(draftError = draftErrText(e)) }
        }
    }

    /** «Записать на FM-1»: builds a one-time plan from the draft for confirmation (nothing is written yet). */
    fun prepareDraftPlan() {
        val st = _state.value
        if (st.bankLoading) return
        val draft = st.draft
        if (draft == null) {
            _state.update { it.copy(bankError = "Сначала прочитай банк с FM-1 (кнопка «Прочитать банк»)") }
            return
        }
        val guard = usbBankGuard()
        if (guard != null) {
            _state.update { it.copy(bankError = guard, bankMessage = null) }
            return
        }
        val sum = st.draftSummary
        if (sum == null) {
            _state.update { it.copy(bankError = "Подожди, идёт пересчёт драфта…") }
            return
        }
        if (sum.tooLong != null) {
            _state.update { it.copy(bankError = "Драфт не помещается в банк FM-1: ${sum.tooLong}") }
            return
        }
        if (!sum.changed) {
            _state.update { it.copy(bankError = null, bankMessage = "Драфт не отличается от банка на FM-1 — записывать нечего") }
            return
        }
        _state.update { it.copy(bankLoading = true, bankError = null, bankPlanPending = null, bankMessage = "Построение плана банка…") }
        work.launch {
            try {
                val session = draftSession()
                val plan = session.withBankSession { BankDraftEditor(session).planFromDraft(draft) }
                _state.update {
                    it.copy(
                        bankLoading = false,
                        bankPlanPending = plan,
                        bankMessage = "План готов: ${plan.samples} слотов (своих ${plan.userSamples}/${Bank.BANK_N}, factory ${plan.factorySamples}), " +
                            "данные ${plan.dataBytes / 1024} КБ, свободно ${plan.freeBytes / 1024} КБ, rate ${plan.chosenRate} Гц. Ничего не записано — подтверди запись.",
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(bankLoading = false, bankMessage = null, bankError = bankHint(e)) }
            }
        }
    }

    /**
     * Confirms the pending draft plan: commits the whole bank image through the shared
     * [fm1.core.BankPlanStore] (a fresh BankSession can commit a plan built by another session),
     * reads the bank back and reloads the draft. Keeps the plan for retry on failure.
     */
    fun confirmDraftPlan() {
        val st = _state.value
        val plan = st.bankPlanPending ?: return
        if (st.bankLoading) return
        _state.update { it.copy(bankLoading = true, bankError = null, bankMessage = "Запись банка на FM-1…") }
        work.launch {
            try {
                val session = draftSession()
                val out = session.withBankSession { session.commit(plan.planId, confirm = true) }
                val ok = out.contains("\"ok\":true")
                val committed = out.contains("\"committed\":true")
                val msg = Regex("\"message\":\"([^\"]*)\"").find(out)?.groupValues?.get(1).orEmpty()
                if (ok) {
                    val fresh = runCatching { session.withBankSession { BankDraftEditor(session).load() } }.getOrNull()
                    _state.update { it.copy(bankLoading = false, bankPlanPending = null, bankError = null) }
                    val note = "Банк записан и перечитан: ${plan.samples} слотов. ${msg.take(200)}".trim()
                    if (fresh != null) setDraft(fresh, message = note) else _state.update { it.copy(bankMessage = note) }
                } else if (committed) {
                    // The bank image was written to the FM-1, but readback/verification failed.
                    // The one-shot plan was consumed (removed from BankPlanStore), so it cannot be
                    // retried; the user must re-read the bank and check the slots.
                    _state.update {
                        it.copy(
                            bankLoading = false, bankPlanPending = null, bankMessage = null,
                            bankError = "Банк записан, но readback не удался: ${msg.ifBlank { out.take(240) }}. " +
                                "План удалён (одноразовый) — перечитай банк кнопкой «Прочитать банк» и проверь слоты; не выключай питание FM-1.",
                        )
                    }
                } else {
                    _state.update {
                        it.copy(
                            bankLoading = false, bankMessage = null,
                            bankError = "Запись банка не удалась: ${msg.ifBlank { out.take(240) }}. План сохранён — можно повторить; " +
                                "банк на FM-1 мог остаться невалидным/пустым — не выключай питание.",
                        )
                    }
                }
                refreshStaged()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update {
                    it.copy(
                        bankLoading = false, bankMessage = null,
                        bankError = "Запись банка оборвалась: ${(e.message ?: e::class.simpleName ?: "ошибка").take(240)}. " +
                            "Банк на FM-1 мог остаться невалидным/пустым — не выключай питание и повтори загрузку целиком.",
                    )
                }
            }
        }
    }

    /** Drops the pending draft plan without writing anything to the device. */
    fun cancelDraftPlan() {
        val plan = _state.value.bankPlanPending ?: return
        _state.update { it.copy(bankPlanPending = null, bankError = null, bankMessage = "План отменён: на устройство ничего не записано") }
        work.launch {
            withContext(Dispatchers.IO) { runCatching { BankSession(controller, samplesInbox).abort(plan.planId) } }
        }
    }

    // ---- «Make a kit»: KIT_NAMES / KIT_GET / KIT_PUT, 11 black keys, user kits K1..K8 (kit.js) ----

    @Volatile
    private var kitLayoutCache: KitLayout? = null

    private fun loadKitLayoutBlocking(): KitLayout =
        kitLayoutCache ?: KitLayout.parse(app.assets.open("samples/kitdata.json").use { it.readBytes().toString(Charsets.UTF_8) })
            .also { kitLayoutCache = it }

    private fun kitErrText(e: Throwable): String = when (e) {
        is KitError -> e.message ?: "ошибка кита"
        is Bank.BankError -> e.message ?: "ошибка банка"
        else -> bankHint(e)
    }

    /** Reads kitdata.json + KIT_NAMES and starts the kit maker from LOOM-8's first kit (Loom) if none yet. */
    fun kitRefresh() {
        if (_state.value.kitBusy) return
        val guard = usbBankGuard()
        if (guard != null) {
            _state.update { it.copy(kitError = guard, kitMessage = null) }
            return
        }
        _state.update { it.copy(kitBusy = true, kitError = null, kitMessage = "Чтение китов с FM-1 (KIT_NAMES)…") }
        work.launch {
            try {
                val layout = withContext(Dispatchers.IO) { loadKitLayoutBlocking() }
                val names = KitClient(controller, layout).kitNames()
                val cur = _state.value
                val slots = cur.draft?.slots ?: emptyList()
                var next = cur.copy(kitLayout = layout, kitNames = names, kitBusy = false, kitError = null)
                if (next.kitBase == null && layout.kits.isNotEmpty()) {
                    val base = KitImage.of(layout.kits[0].img, layout)
                    val empty = names.indexOfFirst { it.isEmpty() }
                    next = next.copy(
                        kitBase = base, kitBaseId = "f0", kitName = "My kit",
                        kitKeys = KitMaker.keysFrom(layout, base, slots), kitChanged = emptySet(),
                        kitSlot = if (empty < 0) 0 else empty,
                    )
                } else if (next.kitBase != null && (next.kitKeys.isEmpty() || next.kitKeys.size != layout.keyCount)) {
                    next = next.copy(kitKeys = KitMaker.keysFrom(layout, next.kitBase!!, slots), kitChanged = emptySet())
                }
                val filled = names.count { it.isNotEmpty() }
                _state.update { next.copy(kitMessage = "Киты на FM-1: заполнено $filled из ${KitLayout.USER_KITS}") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(kitBusy = false, kitMessage = null, kitError = kitErrText(e)) }
            }
        }
    }

    private fun kitStart(id: String, base: KitImage, name: String) {
        _state.update { cur ->
            val layout = cur.kitLayout ?: return@update cur
            cur.copy(
                kitBase = base, kitBaseId = id, kitName = KitMaker.cleanName(layout, name),
                kitKeys = KitMaker.keysFrom(layout, base, cur.draft?.slots ?: emptyList()),
                kitChanged = emptySet(), kitError = null, kitReadback = null,
            )
        }
    }

    /** «Start from»: a factory kit (f0..f10) instantly, or a user kit on the FM-1 (u0..u7) via KIT_GET. */
    fun kitSetFrom(id: String) {
        val st = _state.value
        val layout = st.kitLayout ?: run {
            _state.update { it.copy(kitError = "Kit-данные ещё не загружены: нажми «Обновить киты»") }
            return
        }
        if (st.kitBusy) return
        if (id.startsWith("f")) {
            val kt = layout.kits.getOrNull(id.drop(1).toIntOrNull() ?: -1)
            if (kt == null) {
                _state.update { it.copy(kitError = "Нет factory-кита '$id'") }
                return
            }
            kitStart(id, KitImage.of(kt.img, layout), kt.name)
            _state.update { it.copy(kitMessage = "Стартовый кит: ${kt.name}") }
            return
        }
        val slot = id.drop(1).toIntOrNull() ?: -1
        if (slot !in 0 until KitLayout.USER_KITS) {
            _state.update { it.copy(kitError = "Слот кита '$id' вне K1..K8") }
            return
        }
        val guard = usbBankGuard()
        if (guard != null) {
            _state.update { it.copy(kitError = guard) }
            return
        }
        _state.update { it.copy(kitBusy = true, kitError = null, kitMessage = "Чтение K${slot + 1} (KIT_GET)…") }
        work.launch {
            try {
                val img = KitClient(controller, layout).kitGet(slot)
                if (img == null) {
                    _state.update {
                        it.copy(
                            kitBusy = false, kitMessage = null,
                            kitError = "K${slot + 1} пуст или сохранён в старом формате (до 18): загрузи его на FM-1 и сохрани заново.",
                        )
                    }
                    return@launch
                }
                kitStart(id, img, img.name)
                _state.update { it.copy(kitBusy = false, kitMessage = "Стартовый кит: K${slot + 1} ${img.name}".trim()) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(kitBusy = false, kitMessage = null, kitError = kitErrText(e)) }
            }
        }
    }

    /** Name field: printable ASCII, at most name_len - 1 (11) characters (kit.js setName). */
    fun kitSetName(name: String) {
        val layout = _state.value.kitLayout ?: return
        _state.update { it.copy(kitName = KitMaker.cleanName(layout, name), kitError = null) }
    }

    /** Target user kit K1..K8. */
    fun kitSetSlot(slot: Int) {
        if (slot !in 0 until KitLayout.USER_KITS) return
        _state.update { it.copy(kitSlot = slot, kitError = null) }
    }

    fun kitSetKey(k: Int, choice: KitKeyChoice) {
        _state.update { cur ->
            if (k !in cur.kitKeys.indices) return@update cur
            cur.copy(
                kitKeys = cur.kitKeys.toMutableList().also { it[k] = choice },
                kitChanged = cur.kitChanged + k, kitError = null, kitReadback = null,
            )
        }
    }

    fun kitSetKeyModel(k: Int, model: Int) = kitSetKey(k, KitKeyChoice.model(model))

    fun kitSetKeyFactory(k: Int, sample: Int) = kitSetKey(k, KitKeyChoice.factory(sample))

    /** Picks a sample from the CURRENT draft (index in draft.slots; must be a non-factory, non-wavetable slot). */
    fun kitSetKeyUser(k: Int, draftSlotIndex: Int) {
        val slot = _state.value.draft?.slots?.getOrNull(draftSlotIndex) ?: run {
            _state.update { it.copy(kitError = "Слот $draftSlotIndex не найден в драфте банка") }
            return
        }
        if (slot.isFactory || slot.isWavetable) {
            _state.update { it.copy(kitError = "«${slot.name}» не пользовательский сэмпл (factory/wavetable не входит в user-сэмплы кита)") }
            return
        }
        kitSetKey(k, KitKeyChoice.user(slot))
    }

    /** Note beside a key: what it plays or why it won't play (name/facts for the UI, no remember). */
    fun kitKeyHint(k: Int): Pair<String, Boolean> {
        val st = _state.value
        val layout = st.kitLayout ?: return "" to false
        val ch = st.kitKeys.getOrNull(k) ?: return "" to false
        return when (ch.kind) {
            KitKeyChoice.Kind.MODEL ->
                (layout.models.getOrNull(ch.model)?.knobs?.filter { it.isNotBlank() }?.joinToString(", ").orEmpty()) to false
            KitKeyChoice.Kind.FACTORY -> {
                val name = layout.samples.getOrNull(ch.factory).orEmpty()
                val present = (st.draft?.slots ?: emptyList()).any { it.name.equals(name, ignoreCase = true) }
                if (present) name to false else "$name: нет в банке — добавь набор Drums and instruments / breaks" to true
            }
            KitKeyChoice.Kind.USER -> {
                val slots = st.draft?.slots ?: emptyList()
                val slot = slots.firstOrNull { it.identity == ch.slotId }
                val pos = KitMaker.sampleNumber(layout, slots, ch.slotId)
                val userNo = if (pos >= 0) pos - layout.nfact + 1 else -1
                when {
                    pos < 0 || slot == null -> "сэмпла больше нет в списке — выбери другой звук" to true
                    slot.file != null -> "${slot.name}: user $userNo (новый — уйдёт с банком)" to false
                    else -> "${slot.name}: user $userNo" to false
                }
            }
            KitKeyChoice.Kind.LOST -> {
                val s = ch.lost
                (if (s >= layout.nfact) "user ${s + 1 - layout.nfact} нет в списке" else "сэмпла нет в списке") to true
            }
        }
    }

    /**
     * «Сохранить кит»: the kit image is built from the draft order and validated first; if the bank draft
     * changed it is then committed (plan + confirm through [BankSession]; user sample numbers follow the new
     * order), KIT_PUT writes the kit and KIT_GET reads it back; KIT_NAMES refreshes K1..K8. A validation
     * error never writes the bank. State lives here, the UI only calls this.
     */
    fun kitSave() {
        val st = _state.value
        if (st.kitBusy) return
        val layout = st.kitLayout ?: run {
            _state.update { it.copy(kitError = "Kit-данные ещё не загружены: нажми «Обновить киты»") }
            return
        }
        val base = st.kitBase ?: run {
            _state.update { it.copy(kitError = "Сначала выбери стартовый кит (Start from)") }
            return
        }
        val draft = st.draft ?: run {
            _state.update { it.copy(kitError = "Сначала прочитай банк с FM-1 («Прочитать банк»): кит ссылается на его сэмплы") }
            return
        }
        val guard = usbBankGuard()
        if (guard != null) {
            _state.update { it.copy(kitError = guard, kitMessage = null) }
            return
        }
        val changed = draft.changed
        if (changed) {
            val sum = st.draftSummary
            if (sum == null) {
                _state.update { it.copy(kitError = "Подожди, идёт пересчёт драфта…") }
                return
            }
            if (sum.tooLong != null) {
                _state.update { it.copy(kitError = "Сэмплы не помещаются в банк FM-1: ${sum.tooLong}. Кит не отправлен.") }
                return
            }
        }
        _state.update {
            it.copy(
                kitBusy = true, kitError = null, kitReadback = null,
                kitMessage = if (changed) "Запись банка, затем кита…" else "Сохранение кита (KIT_PUT)…",
            )
        }
        work.launch {
            try {
                val session = draftSession()
                val kitClient = KitClient(controller, layout)
                var freshDraft: BankDraft? = null
                var bankNote = ""
                val saver = KitSaver(
                    layout = layout,
                    commitBank = {
                        val plan = session.withBankSession { BankDraftEditor(session).planFromDraft(draft) }
                        val out = session.withBankSession { session.commit(plan.planId, confirm = true) }
                        val ok = out.contains("\"ok\":true")
                        val committed = out.contains("\"committed\":true")
                        val msg = Regex("\"message\":\"([^\"]*)\"").find(out)?.groupValues?.get(1).orEmpty()
                        if (!ok) {
                            throw Bank.BankError(
                                if (committed) "Банк записан, но readback не удался: ${msg.ifBlank { out.take(200) }} — кит не отправлен; перечитай банк."
                                else "Банк не записан: ${msg.ifBlank { out.take(200) }} — кит не отправлен."
                            )
                        }
                        freshDraft = runCatching { session.withBankSession { BankDraftEditor(session).load() } }.getOrNull()
                        bankNote = "Банк записан (${plan.samples} слотов)."
                    },
                    put = { slot, img -> kitClient.kitPut(slot, img) },
                    readback = { slot -> kitClient.kitGet(slot) },
                )
                val res = saver.save(base, st.kitName, st.kitKeys, st.kitChanged, draft.slots, st.kitSlot, hasBankChanges = changed)
                val names = runCatching { kitClient.kitNames() }.getOrDefault(st.kitNames)
                val fresh = freshDraft
                if (fresh != null) setDraft(fresh, message = "Банк записан и перечитан: ${fresh.slots.size} слотов")
                if (res.rc != 0) {
                    _state.update {
                        it.copy(
                            kitBusy = false, kitMessage = null, kitNames = names,
                            kitError = "FM-1 не сохранил кит: ${kitRcText(res.rc)} (rc ${res.rc}). $bankNote".trim(),
                        )
                    }
                    return@launch
                }
                val slotsNow = fresh?.slots ?: draft.slots
                val back = res.readback
                val same = back != null && back.toBytes().contentEquals(res.image.toBytes())
                val rb = when {
                    same -> "readback KIT_GET совпал: ${back!!.name} (${back.size} B)"
                    back == null -> "readback KIT_GET не вернул кит из K${st.kitSlot + 1}"
                    else -> "readback KIT_GET отличается от отправленного (${back.name}, ${back.size} B)"
                }
                _state.update { cur ->
                    cur.copy(
                        kitBusy = false, kitNames = names,
                        kitBase = res.image, kitBaseId = "u${st.kitSlot}",
                        kitKeys = KitMaker.keysFrom(layout, res.image, slotsNow),
                        kitChanged = emptySet(), kitError = null, kitReadback = rb,
                        kitMessage = "Кит «${res.image.name}» сохранён в K${st.kitSlot + 1}. $bankNote $rb. " +
                            "На китовой дорожке: EDIT → SEL → KIT.".replace("  ", " ").trim(),
                    )
                }
                // Stage 3E: remember the saved kit (name, slot, keys, pads, seed) in the local library.
                runCatching {
                    val lib = generatedLibrary
                    val keyTexts = st.kitKeys.map { k ->
                        when (k.kind) {
                            KitKeyChoice.Kind.USER -> "user:" + (slotsNow.firstOrNull { it.identity == k.slotId }?.file ?: k.slotId ?: "?")
                            KitKeyChoice.Kind.FACTORY -> "factory:${k.factory}"
                            KitKeyChoice.Kind.MODEL -> "model:${k.model}"
                            KitKeyChoice.Kind.LOST -> "lost"
                        }
                    }
                    val padIds = keyTexts.mapNotNull { t -> if (t.startsWith("user:")) lib.pads.firstOrNull { it.file == t.removePrefix("user:") }?.id else null }
                    val seeds = padIds.mapNotNull { id -> lib.findPad(id)?.seed }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: 0L
                    lib.addKit(
                        GeneratedKit(
                            name = res.image.name, slot = st.kitSlot, keys = keyTexts, pads = padIds,
                            seed = seeds, model = if (padIds.isNotEmpty()) Stage3.MODEL_TINYGROOVE else "factory",
                        )
                    )
                    refreshLibraryState()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(kitBusy = false, kitMessage = null, kitError = kitErrText(e)) }
            }
        }
    }

    // ---- temporary Models lab tab: Magenta patterns (WebView/TF.js) + TinyAudio-MF / Stable Audio 3 textures ----

    /** Generates a 16-step drum pattern with the on-device Magenta engine and stores it in [GeneratedPatternStore]. */
    fun generateMagentaPattern(style: String, bars: Int, seed: Long) {
        if (_state.value.patternBusy) return
        val styleKey = MagentaPattern.styleOf(style)
        if (styleKey == null) {
            _state.update { it.copy(patternError = "неизвестный style '$style'. Допустимые: ${MagentaPattern.STYLES.keys.joinToString(", ")}") }
            return
        }
        if (bars !in 1..MagentaPattern.GENERATED_BARS) {
            _state.update { it.copy(patternError = "bars должен быть 1 или 2, получено $bars") }
            return
        }
        _state.update {
            it.copy(
                patternBusy = true, patternError = null, patternMessage = "Генерация паттерна Magenta ($styleKey, bars $bars, seed $seed)…",
                patternApplyPlan = null, patternApplyResult = null, patternApplyError = null,
            )
        }
        work.launch {
            try {
                val ready = withContext(Dispatchers.IO) { runCatching { magentaModelStore.ready() }.getOrDefault(false) }
                if (!ready) {
                    _state.update {
                        it.copy(
                            patternBusy = false, patternMessage = null,
                            patternError = "Модель Magenta drums не скачана (${MagentaManifest.SIZE_LABEL}). Скачай её в Settings → Assistant → Генеративные модели → «Скачать Magenta drums» и повтори.",
                        )
                    }
                    return@launch
                }
                val temperature = MagentaPattern.STYLES.getValue(styleKey)
                val res = magentaEngine.generate(PatternGenerateRequest(style = styleKey, temperature = temperature, bars = bars, seed = seed))
                if (!res.ok) {
                    _state.update { it.copy(patternBusy = false, patternMessage = null, patternError = "Генерация паттерна не удалась: ${res.error?.take(400)?.ifBlank { null } ?: "генератор вернул ошибку"}") }
                    return@launch
                }
                val missing = MagentaPattern.CLASSES.filter { it !in res.masks }
                if (missing.isNotEmpty()) {
                    _state.update { it.copy(patternBusy = false, patternMessage = null, patternError = "Генерация паттерна не удалась: генератор не вернул классы ${missing.joinToString(", ")}") }
                    return@launch
                }
                val masks = MagentaPattern.CLASSES.associateWith { (res.masks[it] ?: 0) and 0xFFFF }
                val id = patternStore.newId()
                val pattern = GeneratedPattern(
                    id = id, style = styleKey, temperature = temperature, bars = bars, seed = seed,
                    masks = masks, seedNote = res.seedNote, createdAt = System.currentTimeMillis(),
                )
                if (!patternStore.save(pattern)) {
                    _state.update { it.copy(patternBusy = false, patternMessage = null, patternError = "Генерация паттерна не удалась: не удалось сохранить шаблон $id. Проверь свободное место и повтори.") }
                    return@launch
                }
                _state.update {
                    it.copy(
                        patternBusy = false, magentaPattern = pattern, patternError = null,
                        patternMessage = "Паттерн $id готов: ${MagentaPattern.totalOn(masks)} шагов ON из 16 · стиль $styleKey, bars $bars, seed $seed",
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(patternBusy = false, patternMessage = null, patternError = "Генерация паттерна не удалась: ${(e.message ?: e::class.simpleName ?: "ошибка").take(300)}") }
            }
        }
    }

    private fun jsonString(json: String, key: String): String? =
        Regex("\"" + Regex.escape(key) + "\":\"((?:[^\"\\\\]|\\\\.)*)\"").find(json)?.groupValues?.get(1)

    private fun jsonInt(json: String, key: String): Int? =
        Regex("\"" + Regex.escape(key) + "\":(\\d+)").find(json)?.groupValues?.get(1)?.toIntOrNull()

    /** Human summary of the confirm=false plan JSON (9 class masks as x/. rows + target track). */
    private fun summarizePatternPlan(json: String): String {
        val trk = jsonInt(json, "trk") ?: _state.value.patternTrack
        val on = jsonInt(json, "stepsOn") ?: 0
        val rows = MagentaPattern.CLASSES.joinToString("\n") { c ->
            val m = Regex("\"" + Regex.escape(c) + "\":\\[([01,]+)\\]").find(json)?.groupValues?.get(1) ?: return@joinToString ""
            c.padEnd(11) + m.split(',').joinToString("") { if (it.trim() == "1") "x" else "." }
        }.trim()
        return "План (confirm=false, ничего не отправлено): трек T${trk + 1}, шагов ON: $on/16\n$rows\n" +
            "При подтверждении переключатся только отличающиеся drum-шаги звуков кита на этом треке (страница 0, шаги 0..15)."
    }

    private fun summarizePatternResult(json: String): String {
        val status = jsonString(json, "status") ?: if (json.contains("\"ok\":true")) "applied" else "error"
        val trk = jsonInt(json, "trk") ?: _state.value.patternTrack
        val toggles = jsonInt(json, "togglesSent")
        val msg = jsonString(json, "message") ?: jsonString(json, "error") ?: ""
        return "Статус: $status · трек T${trk + 1}" + (toggles?.let { " · переключено шагов: $it" } ?: "") +
            if (msg.isNotBlank()) "\n$msg" else ""
    }

    /** Selects the target drum track 0..7 (T1..T8) for the generated Magenta pattern (state lives in the manager). */
    fun setPatternTrack(t: Int) {
        if (t !in 0..7) return
        _state.update { it.copy(patternTrack = t, patternApplyPlan = null, patternApplyResult = null, patternApplyError = null) }
    }

    /**
     * Applies the generated Magenta pattern to drum track [track] (0..7) through the existing
     * `fm1_template_apply` path: confirm=false returns only the plan; confirm=true toggles the
     * differing drum steps over LCP and reads them back.
     */
    fun applyMagentaPattern(track: Int, confirm: Boolean) {
        val st = _state.value
        val p = st.magentaPattern ?: run {
            _state.update { it.copy(patternApplyError = "Сначала сгенерируй паттерн Magenta") }
            return
        }
        if (st.patternApplyBusy) return
        if (track !in 0..7) {
            _state.update { it.copy(patternApplyError = "Трек должен быть 0..7 (T1..T8), получено $track") }
            return
        }
        if (confirm && !st.device.connected) {
            _state.update { it.copy(patternApplyError = "FM-1 не подключён: подключи его (USB или Bluetooth — LCP работает и по BLE) и повтори") }
            return
        }
        _state.update {
            it.copy(
                patternApplyBusy = true, patternApplyError = null, patternTrack = track,
                patternApplyResult = null, patternApplyPlan = if (!confirm) null else it.patternApplyPlan,
            )
        }
        work.launch {
            try {
                val set = AssistantToolSet(deviceFacade, templates = templates, patternStore = patternStore)
                val out = AssistantModelLab.applyPattern(set, template = p.id, confirm = confirm, trk = track)
                if (!confirm) {
                    _state.update {
                        it.copy(
                            patternApplyBusy = false, patternApplyPlan = summarizePatternPlan(out),
                            patternMessage = "План для T${track + 1} готов (confirm=false): на FM-1 ничего не отправлено. Нажми «Применить», чтобы записать шаги.",
                        )
                    }
                } else {
                    val ok = out.contains("\"ok\":true")
                    _state.update {
                        it.copy(
                            patternApplyBusy = false, patternApplyResult = summarizePatternResult(out),
                            patternApplyError = if (ok) null else "Применение к T${track + 1} не удалось: ${jsonString(out, "error") ?: jsonString(out, "message") ?: out.take(240)}",
                            patternMessage = if (ok) "Паттерн ${p.id} применён к T${track + 1} и перечитан." else it.patternMessage,
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(patternApplyBusy = false, patternApplyError = "Применение паттерна не удалось: ${(e.message ?: e::class.simpleName ?: "ошибка").take(260)}") }
            }
        }
    }

    // ---- Models lab: Drums Edge (2026, on-device, bundled model) — default pattern generator ----

    /**
     * Generates a 16-step drum pattern with OptimAI Drums Edge (bundled 453 KB model, pure Kotlin,
     * deterministic numpy PCG64 seed), saves it as `drumsedge-<uuid>` in [patternStore] and shows
     * the 9x16 masks. No download, no WebView, no network.
     */
    fun generateDrumsEdgePattern(style: String, bpm: Double, heat: Double, fill: Boolean, seed: Long, bar: Int) {
        if (_state.value.drumsEdgeBusy) return
        val styleKey = DrumsEdge.styleOf(style)
        if (styleKey == null) {
            _state.update { it.copy(drumsEdgeError = "неизвестный style '$style'. Допустимые: ${DrumsEdge.STYLES.joinToString(", ")}") }
            return
        }
        if (!bpm.isFinite() || bpm < DrumsEdge.BPM_MIN || bpm > DrumsEdge.BPM_MAX) {
            _state.update { it.copy(drumsEdgeError = "bpm должен быть ${DrumsEdge.BPM_MIN.toInt()}..${DrumsEdge.BPM_MAX.toInt()}, получено $bpm") }
            return
        }
        if (!heat.isFinite() || heat < DrumsEdge.HEAT_MIN || heat > DrumsEdge.HEAT_MAX) {
            _state.update { it.copy(drumsEdgeError = "heat должен быть ${DrumsEdge.HEAT_MIN}..${DrumsEdge.HEAT_MAX}, получено $heat") }
            return
        }
        if (seed < 0) {
            _state.update { it.copy(drumsEdgeError = "seed должен быть неотрицательным целым (0..${Long.MAX_VALUE}), получено $seed") }
            return
        }
        if (bar !in 1..DrumsEdge.GENERATED_BARS) {
            _state.update { it.copy(drumsEdgeError = "bar должен быть 1 или 2, получено $bar") }
            return
        }
        _state.update {
            it.copy(
                drumsEdgeBusy = true, drumsEdgeError = null,
                drumsEdgeMessage = "Генерация паттерна Drums Edge ($styleKey, bpm $bpm, heat $heat, fill $fill, bar $bar, seed $seed)…",
                drumsEdgeApplyPlan = null, drumsEdgeApplyResult = null, drumsEdgeApplyError = null,
            )
        }
        work.launch {
            try {
                val set = AssistantToolSet(deviceFacade, templates = templates, patternStore = patternStore)
                val out = withContext(Dispatchers.IO) {
                    AssistantModelLab.generateDrumsEdgePattern(
                        set, style = styleKey, bpm = bpm, heat = heat, fill = fill, seed = seed, bar = bar
                    )
                }
                val ok = out.contains("\"ok\":true")
                val id = jsonString(out, "id")
                if (!ok || id == null) {
                    val why = jsonString(out, "error") ?: "генератор вернул ошибку"
                    _state.update {
                        it.copy(drumsEdgeBusy = false, drumsEdgeMessage = null, drumsEdgeError = "Генерация паттерна не удалась: ${why.take(400)}")
                    }
                    return@launch
                }
                val pattern = patternStore.load(id)
                if (pattern == null) {
                    _state.update {
                        it.copy(drumsEdgeBusy = false, drumsEdgeMessage = null, drumsEdgeError = "Генерация паттерна не удалась: не удалось прочитать шаблон $id из хранилища.")
                    }
                    return@launch
                }
                _state.update {
                    it.copy(
                        drumsEdgeBusy = false, drumsEdgePattern = pattern, drumsEdgeError = null,
                        drumsEdgeMessage = "Паттерн $id (Drums Edge) готов: ${MagentaPattern.totalOn(pattern.masks)} шагов ON из 16 · $styleKey, bpm $bpm, heat $heat, fill $fill, bar $bar, seed $seed",
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(drumsEdgeBusy = false, drumsEdgeMessage = null, drumsEdgeError = "Генерация паттерна не удалась: ${(e.message ?: e::class.simpleName ?: "ошибка").take(300)}") }
            }
        }
    }

    /** Selects the target drum track 0..7 (T1..T8) for the Drums Edge pattern (state lives in the manager). */
    fun setDrumsEdgeTrack(t: Int) {
        if (t !in 0..7) return
        _state.update { it.copy(drumsEdgeTrack = t, drumsEdgeApplyPlan = null, drumsEdgeApplyResult = null, drumsEdgeApplyError = null) }
    }

    /**
     * Applies the generated Drums Edge pattern to drum track [track] (0..7) through the same
     * `fm1_template_apply` path: confirm=false returns only the plan; confirm=true toggles the
     * differing drum steps over LCP and reads them back.
     */
    fun applyDrumsEdgePattern(track: Int, confirm: Boolean) {
        val st = _state.value
        val p = st.drumsEdgePattern ?: run {
            _state.update { it.copy(drumsEdgeApplyError = "Сначала сгенерируй паттерн Drums Edge") }
            return
        }
        if (st.drumsEdgeApplyBusy) return
        if (track !in 0..7) {
            _state.update { it.copy(drumsEdgeApplyError = "Трек должен быть 0..7 (T1..T8), получено $track") }
            return
        }
        if (confirm && !st.device.connected) {
            _state.update { it.copy(drumsEdgeApplyError = "FM-1 не подключён: подключи его (USB или Bluetooth — LCP работает и по BLE) и повтори") }
            return
        }
        _state.update {
            it.copy(
                drumsEdgeApplyBusy = true, drumsEdgeApplyError = null, drumsEdgeTrack = track,
                drumsEdgeApplyResult = null, drumsEdgeApplyPlan = if (!confirm) null else it.drumsEdgeApplyPlan,
            )
        }
        work.launch {
            try {
                val set = AssistantToolSet(deviceFacade, templates = templates, patternStore = patternStore)
                val out = AssistantModelLab.applyPattern(set, template = p.id, confirm = confirm, trk = track)
                if (!confirm) {
                    _state.update {
                        it.copy(
                            drumsEdgeApplyBusy = false, drumsEdgeApplyPlan = summarizePatternPlan(out),
                            drumsEdgeMessage = "План для T${track + 1} готов (confirm=false): на FM-1 ничего не отправлено. Нажми «Применить», чтобы записать шаги.",
                        )
                    }
                } else {
                    val ok = out.contains("\"ok\":true")
                    _state.update {
                        it.copy(
                            drumsEdgeApplyBusy = false, drumsEdgeApplyResult = summarizePatternResult(out),
                            drumsEdgeApplyError = if (ok) null else "Применение к T${track + 1} не удалось: ${jsonString(out, "error") ?: jsonString(out, "message") ?: out.take(240)}",
                            drumsEdgeMessage = if (ok) "Паттерн ${p.id} применён к T${track + 1} и перечитан." else it.drumsEdgeMessage,
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(drumsEdgeApplyBusy = false, drumsEdgeApplyError = "Применение паттерна не удалось: ${(e.message ?: e::class.simpleName ?: "ошибка").take(260)}") }
            }
        }
    }

    /**
     * Generates a one-shot texture via the existing `fm1_texture_generate` tool (TinyAudio-MF local
     * engine or the Stable Audio 3 cloud provider configured in Settings) into the Samples inbox.
     */
    fun generateTexture(prompt: String, durationMs: Int, seed: Long, engine: String) {
        if (_state.value.textureBusy) return
        val p = prompt.trim().replace(Regex("\\s+"), " ")
        if (p.isEmpty()) {
            _state.update { it.copy(textureError = "Опиши звук (prompt), например «low sub boom»") }
            return
        }
        val eng = engine.trim().lowercase().ifBlank { "auto" }
        _state.update {
            it.copy(
                textureBusy = true, textureError = null, textureMessage = "Генерация текстуры ($eng)…",
                textureFile = null, texturePath = null,
            )
        }
        work.launch {
            try {
                val settings = loadSettings()
                val localReady = withContext(Dispatchers.IO) { runCatching { tinyAudioModelStore.ready() }.getOrDefault(false) }
                val set = AssistantToolSet(
                    deviceFacade, bankInbox = samplesInbox, templates = templates,
                    textureGenerator = tinyAudioEngine, textureLocalReady = localReady, sfxBackend = buildSfxBackend(settings),
                )
                val out = AssistantModelLab.generateTexture(
                    set, prompt = p, durationMs = durationMs.coerceIn(200, 2000), seed = seed, engine = eng
                )
                val ok = out.contains("\"ok\":true")
                val file = jsonString(out, "file")
                if (ok && file != null) {
                    _state.update {
                        it.copy(
                            textureBusy = false, textureFile = file, texturePath = jsonString(out, "path"), textureError = null,
                            textureMessage = "Готово: $file · ${jsonString(out, "durationMs") ?: "?"} мс, engine ${jsonString(out, "engine") ?: eng}, " +
                                "${jsonString(out, "bytes") ?: "?"} байт · в Samples inbox (файл можно применить в таб Samples)",
                        )
                    }
                    refreshStaged()
                } else {
                    _state.update { it.copy(textureBusy = false, textureMessage = null, textureError = out.take(600)) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(textureBusy = false, textureMessage = null, textureError = "Генерация текстуры не удалась: ${(e.message ?: e::class.simpleName ?: "ошибка").take(260)}") }
            }
        }
    }

    /** Plays/stops a staged WAV (e.g. the generated texture) through AudioTrack. */
    fun playModelsFile(file: String) {
        val key = "models:$file"
        if (previewKey == key) {
            stopPreview()
            return
        }
        work.launch {
            val pcm = withContext(Dispatchers.IO) { PackAudio.readWav(File(samplesInbox, file)) }
            if (pcm == null) {
                _state.update { it.copy(textureError = "Не удалось прочитать WAV $file (нужен 16-bit mono)") }
                return@launch
            }
            playPcm(key, pcm) { msg -> _state.update { it.copy(textureError = msg) } }
        }
    }

    // ---- Stage 2 (beta.9): on-device MIDI loops (Drums Edge + MidiMus-GPT v2) ----
    // Manual model choice only: every entry point takes an explicit modelId (no auto-selection,
    // no benchmark/latency ranking anywhere in the UI or manager).

    private suspend fun refreshMidiMusModelState() {
        val ready = withContext(Dispatchers.IO) { runCatching { midiMusModelStore.ready() }.getOrDefault(false) }
        _state.update { it.copy(midiMusModelReady = ready) }
    }

    private suspend fun refreshMidiLoopLibrary() {
        val list = withContext(Dispatchers.IO) { runCatching { midiLoopLibrary.list() }.getOrDefault(emptyList()) }
        val pairs = withContext(Dispatchers.IO) { runCatching { midiLoopLibrary.pairs() }.getOrDefault(emptyList()) }
        _state.update { it.copy(midiLoopLibrary = list, midiDevPairs = pairs) }
    }

    /** Re-verifies the downloaded MidiMus-GPT v2 ONNX file (size + SHA-256). */
    fun checkMidiMusModel() {
        if (_state.value.midiMusModelBusy) return
        _state.update { it.copy(midiMusModelError = null, midiMusModelMessage = null) }
        work.launch {
            refreshMidiMusModelState()
            val ready = _state.value.midiMusModelReady
            _state.update {
                it.copy(
                    midiMusModelMessage = if (ready) "Проверено: модель MidiMus-GPT v2 на месте (размер и SHA-256 совпали)"
                    else "Модель MidiMus-GPT v2 не скачана или повреждена — скачай её",
                    midiMusModelError = null,
                )
            }
        }
    }

    /** Downloads the MidiMus-GPT v2 ONNX (48 МБ, Apache-2.0) on demand; SHA-256 verified, cancelable. */
    fun downloadMidiMusModel() {
        if (_state.value.midiMusModelBusy) return
        _state.update { it.copy(midiMusModelBusy = true, midiMusModelError = null, midiMusModelMessage = "Загрузка MidiMus-GPT v2…") }
        midiMusModelJob = work.launch {
            try {
                val need = MidiLoopCatalog.MIDIMUS_ONNX_BYTES * 2
                withContext(Dispatchers.IO) {
                    val free = runCatching { midiMusModelDir.usableSpace }.getOrDefault(Long.MAX_VALUE)
                    if (free < need) {
                        throw IllegalStateException(
                            "недостаточно свободного места: нужно не меньше ${need / (1024 * 1024)} МБ (2× от 48 МБ), свободно ${free / (1024 * 1024)} МБ"
                        )
                    }
                    midiMusModelStore.ensure(
                        progress = { done, total, name ->
                            val pct = if (total > 0) (done * 100 / total).toInt() else 0
                            _state.update { it.copy(midiMusModelMessage = "Загрузка MidiMus-GPT v2: $pct% ($name)") }
                        },
                        cancelled = { !isActive },
                    )
                }
                val ready = withContext(Dispatchers.IO) { midiMusModelStore.ready() }
                _state.update {
                    it.copy(
                        midiMusModelBusy = false,
                        midiMusModelReady = ready,
                        midiMusModelMessage = if (ready) "Готово: MidiMus-GPT v2 скачана (48 МБ) и готова к генерации офлайн" else null,
                        midiMusModelError = if (ready) null else "Файл MidiMus-GPT v2 не прошёл проверку размера/SHA-256 — повтори загрузку.",
                    )
                }
            } catch (e: CancellationException) {
                _state.update {
                    it.copy(
                        midiMusModelBusy = false,
                        midiMusModelReady = runCatching { midiMusModelStore.ready() }.getOrDefault(false),
                        midiMusModelMessage = "Загрузка MidiMus-GPT v2 отменена",
                        midiMusModelError = null,
                    )
                }
                throw e
            } catch (e: Throwable) {
                val ready = withContext(Dispatchers.IO) { runCatching { midiMusModelStore.ready() }.getOrDefault(false) }
                _state.update {
                    it.copy(
                        midiMusModelBusy = false,
                        midiMusModelReady = ready,
                        midiMusModelMessage = null,
                        midiMusModelError = "Не удалось скачать MidiMus-GPT v2: ${(e.message ?: e::class.simpleName ?: "ошибка").take(240)}. Повтори загрузку; уже скачанные файлы не повреждены.",
                    )
                }
            }
        }
    }

    fun cancelMidiMusModelDownload() {
        midiMusModelJob?.cancel()
    }

    /**
     * Generates a loop with the model the user explicitly picked ([modelId]: `drumsedge` or
     * `midimus-v2`). Runs in the background with progress and cancel; one MIDI model in memory at
     * a time (MidiMus ONNX session is closed right after generation); the result is saved to the
     * local loop library (JSON + .mid).
     */
    fun generateMidiLoop(
        modelId: String,
        bars: Int,
        bpm: Int,
        key: String,
        scale: String,
        style: String,
        prompt: String,
        instrument: String,
        noteCount: Int,
        seed: Long,
        heat: Double = DrumsEdge.DEFAULT_HEAT,
        fill: Boolean = false,
    ) {
        if (_state.value.midiLoopBusy) return
        val caps = MidiLoopCatalog.capabilities(modelId) ?: run {
            _state.update { it.copy(midiLoopError = "Модель '$modelId' не поддерживается", midiLoopMessage = null) }
            return
        }
        val request = MidiLoopGenerateRequest(
            modelId = caps.modelId, bars = bars, bpm = bpm, key = key.trim(), scale = scale.trim(),
            style = style.trim(), prompt = prompt.trim(), instrument = instrument.trim(),
            noteCount = noteCount, seed = seed, heat = heat, fill = fill,
        )
        val pre = MidiLoopCatalog.validate(request, caps)
        if (pre != null) {
            _state.update { it.copy(midiLoopError = pre, midiLoopMessage = null) }
            return
        }
        stopMidiLoopPreview()
        _state.update {
            it.copy(
                midiLoopBusy = true, midiLoopProgress = 0f, midiLoopError = null,
                midiLoopMessage = if (caps.requiresDownload && !_state.value.midiMusModelReady) "Нужна модель MidiMus-GPT v2 — скачай её (48 МБ)" else "Генерация лупа (${caps.title})…",
            )
        }
        midiLoopJob = work.launch {
            try {
                val model: MidiLoopModel = when (caps.modelId) {
                    MidiLoopModels.DRUMS_EDGE -> DrumsEdgeLoopModel
                    MidiLoopModels.MIDIMUS_V2 -> midiMusGenerator
                    else -> throw IllegalArgumentException("модель не поддерживается")
                }
                val res = model.generate(
                    request,
                    progress = { p -> _state.update { it.copy(midiLoopProgress = p.coerceIn(0f, 1f)) } },
                    cancelled = { !isActive },
                )
                val generated = res.loop
                if (!res.ok || generated == null) {
                    _state.update {
                        it.copy(midiLoopBusy = false, midiLoopProgress = 0f, midiLoopMessage = null, midiLoopError = res.error ?: "генерация не удалась")
                    }
                    return@launch
                }
                val id = "loop-${java.util.UUID.randomUUID()}"
                val loop = generated.copy(
                    id = id,
                    name = generated.name.ifBlank { "${caps.title} ${generated.bars} такта, ${generated.bpm} BPM, seed ${generated.seed}" },
                    createdAt = System.currentTimeMillis(),
                )
                val saved = withContext(Dispatchers.IO) { runCatching { midiLoopLibrary.save(loop) }.getOrNull() }
                val list = withContext(Dispatchers.IO) { runCatching { midiLoopLibrary.list() }.getOrDefault(emptyList()) }
                _state.update {
                    it.copy(
                        midiLoopBusy = false, midiLoopProgress = 1f,
                        midiLoopCurrent = saved ?: loop,
                        midiLoopLibrary = list,
                        midiLoopMessage = "Луп готов: ${loop.noteCount} нот, ${loop.bars} такта, ${loop.bpm} BPM, seed ${loop.seed}" +
                            (if (saved != null) " — сохранён в библиотеку (${loop.id})" else " — не удалось сохранить в библиотеку"),
                        midiLoopError = if (saved != null) null else "Не удалось сохранить луп в библиотеку",
                    )
                }
            } catch (e: CancellationException) {
                _state.update {
                    it.copy(midiLoopBusy = false, midiLoopProgress = 0f, midiLoopMessage = "Генерация отменена", midiLoopError = null)
                }
                throw e
            } catch (e: Throwable) {
                _state.update {
                    it.copy(
                        midiLoopBusy = false, midiLoopProgress = 0f, midiLoopMessage = null,
                        midiLoopError = "Генерация не удалась: ${(e.message ?: e::class.simpleName ?: "ошибка").take(260)}",
                    )
                }
            }
        }
    }

    /** Cancels an in-flight loop generation; the ONNX session is closed in the generator's finally. */
    fun cancelMidiLoopGeneration() {
        midiLoopJob?.cancel()
    }

    /** Repeats the current loop's exact request (same model/params/seed) → same MIDI. */
    fun repeatMidiLoop() {
        val cur = _state.value.midiLoopCurrent ?: return
        generateMidiLoop(
            modelId = cur.modelId, bars = cur.bars, bpm = cur.bpm, key = cur.key, scale = cur.scale,
            style = cur.style, prompt = cur.prompt, instrument = cur.instrument,
            noteCount = cur.requestedNotes, seed = cur.seed, heat = cur.heat, fill = cur.fill,
        )
    }

    fun selectMidiLoop(id: String) {
        val loop = midiLoopLibrary.load(id) ?: _state.value.midiLoopLibrary.firstOrNull { it.id == id } ?: return
        stopMidiLoopPreview()
        _state.update { it.copy(midiLoopCurrent = loop, midiLoopMessage = null, midiLoopError = null) }
    }

    fun deleteMidiLoop(id: String) {
        work.launch {
            val ok = withContext(Dispatchers.IO) { runCatching { midiLoopLibrary.delete(id) }.getOrDefault(false) }
            val list = withContext(Dispatchers.IO) { runCatching { midiLoopLibrary.list() }.getOrDefault(emptyList()) }
            _state.update { cur ->
                cur.copy(
                    midiLoopLibrary = list,
                    midiLoopCurrent = if (cur.midiLoopCurrent?.id == id) null else cur.midiLoopCurrent,
                    midiLoopMessage = if (ok) "Луп удалён из библиотеки" else "Не удалось удалить луп",
                )
            }
        }
    }

    /** Updates the current loop's name/tags and persists them in the local library (JSON + .mid). */
    fun saveMidiLoopMeta(name: String, tags: List<String>) {
        val cur = _state.value.midiLoopCurrent ?: return
        val updated = cur.copy(name = name.trim().ifBlank { cur.name }, tags = tags.map { it.trim() }.filter { it.isNotBlank() }.distinct())
        work.launch {
            val saved = withContext(Dispatchers.IO) { runCatching { midiLoopLibrary.save(updated) }.getOrNull() }
            val list = withContext(Dispatchers.IO) { runCatching { midiLoopLibrary.list() }.getOrDefault(emptyList()) }
            _state.update {
                it.copy(
                    midiLoopCurrent = saved ?: updated,
                    midiLoopLibrary = list,
                    midiLoopMessage = if (saved != null) "Сохранено в библиотеку: «${updated.name}»" else null,
                    midiLoopError = if (saved != null) null else "Не удалось сохранить луп",
                )
            }
        }
    }

    private fun cleanupLoopPreview(track: AudioTrack?) {
        if (track != null) {
            runCatching { track.stop() }
            runCatching { track.release() }
        }
    }

    /** Starts/stops local preview of the current loop through AudioTrack (simple Kotlin synth). */
    fun toggleMidiLoopPreview(looped: Boolean = false) {
        if (_state.value.midiLoopPreviewPlaying) {
            stopMidiLoopPreview()
            return
        }
        val loop = _state.value.midiLoopCurrent ?: return
        midiLoopPreviewJob?.cancel()
        midiLoopPreviewJob = work.launch {
            val pcm = withContext(Dispatchers.IO) { MidiLoopSynth.render(loop) }
            val track = runCatching {
                AudioTrack.Builder()
                    .setAudioAttributes(
                        android.media.AudioAttributes.Builder()
                            .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build()
                    )
                    .setAudioFormat(
                        android.media.AudioFormat.Builder()
                            .setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(MidiLoopSynth.SAMPLE_RATE)
                            .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(pcm.size * 2)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()
            }.getOrNull()
            if (track == null) {
                _state.update { it.copy(midiLoopPreviewPlaying = false, midiLoopError = "AudioTrack недоступен на этом устройстве") }
                return@launch
            }
            midiLoopPreviewTrack = track
            try {
                runCatching { track.write(pcm, 0, pcm.size) }
                if (looped) runCatching { track.setLoopPoints(0, pcm.size, -1) }
                runCatching { track.play() }
                _state.update { it.copy(midiLoopPreviewPlaying = true, midiLoopPreviewLooped = looped, midiLoopError = null) }
                if (looped) {
                    kotlinx.coroutines.awaitCancellation()
                } else {
                    delay(loop.durationMs.coerceAtLeast(60L) + 200L)
                }
            } finally {
                if (midiLoopPreviewTrack === track) midiLoopPreviewTrack = null
                cleanupLoopPreview(track)
                _state.update { if (it.midiLoopCurrent?.id == loop.id) it.copy(midiLoopPreviewPlaying = false, midiLoopPreviewLooped = false) else it }
            }
        }
    }

    fun stopMidiLoopPreview() {
        val job = midiLoopPreviewJob
        val track = midiLoopPreviewTrack
        midiLoopPreviewTrack = null
        midiLoopPreviewJob = null
        job?.cancel()
        cleanupLoopPreview(track)
        if (_state.value.midiLoopPreviewPlaying) _state.update { it.copy(midiLoopPreviewPlaying = false, midiLoopPreviewLooped = false) }
    }

    /**
     * «Играть на FM-1»: sends the current loop's notes over raw MIDI in tempo on [channel]
     * (13 = selected track in LOOM-8 Control, 9 = GM drums), looping until «Стоп FM-1».
     * Honest error when the FM-1 isn't connected; note-off is always sent on stop/cancel.
     */
    fun playMidiLoopOnFm1(channel: Int = 13) {
        if (_state.value.midiLoopSending) return
        val loop = _state.value.midiLoopCurrent ?: run {
            _state.update { it.copy(midiLoopSendError = "Нет лупа для отправки — сгенерируй или выбери луп") }
            return
        }
        stopMidiLoopPreview()
        _state.update { it.copy(midiLoopSending = true, midiLoopSendError = null, midiLoopSendMessage = "Играю луп на FM-1 (канал $channel, loop)…") }
        midiLoopSendJob = work.launch {
            var seq: MidiLoopSequencer? = null
            try {
                val snap = deviceFacade.snapshot()
                if (!snap.connected) {
                    throw IllegalStateException("FM-1 не подключён: подключи FM-1 (USB-MIDI или BLE) и повтори. Ноты идут на канал $channel (для LOOM-8 Control — выбранный трек).")
                }
                val s = MidiLoopSequencer(loop, channel) { notes, ch, on -> deviceFacade.midiNote(notes, ch, on) }
                seq = s
                midiLoopSendSeq = s
                while (isActive) {
                    val stats = s.playOnce()
                    if (!stats.ok) throw IllegalStateException(stats.error ?: "ошибка отправки MIDI")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update {
                    it.copy(midiLoopSendMessage = null, midiLoopSendError = (e.message ?: "ошибка отправки MIDI").take(300))
                }
            } finally {
                withContext(kotlinx.coroutines.NonCancellable) {
                    runCatching { seq?.releaseSounding() }
                }
                if (midiLoopSendSeq === seq) midiLoopSendSeq = null
                _state.update {
                    it.copy(
                        midiLoopSending = false,
                        midiLoopSendMessage = if (it.midiLoopSendError == null) "Остановлено: ноты отпущены (note-off отправлен)" else it.midiLoopSendMessage,
                    )
                }
            }
        }
    }

    fun stopMidiLoopOnFm1() {
        midiLoopSendJob?.cancel()
        midiLoopSendJob = null
    }

    // ---- Stage 7 (beta.14): live AI-assist of a track (AI v2 ASSIST ON/OFF, FEED PHRASE, CLOCK, STOP, UNDO) ----

    fun setLiveAssistTrk(trk: Int) {
        val v = trk.coerceIn(0, 7)
        prefs.edit().putInt("live_assist_trk", v).apply()
        _state.update { it.copy(liveAssistTrk = v, liveAssistError = null) }
    }

    /** Manual model choice for the assist — never automatic. */
    fun setLiveAssistModel(modelId: String) {
        val id = modelId.trim().lowercase().replace("_", "-")
        if (id != MidiLoopModels.DRUMS_EDGE && id != MidiLoopModels.MIDIMUS_V2) return
        prefs.edit().putString("live_assist_model", id).apply()
        _state.update { it.copy(liveAssistModel = id, liveAssistError = null) }
    }

    /** How many phrases are kept staged ahead (1..3) = the buffer of 2..6 bars. */
    fun setLiveAssistAhead(n: Int) {
        val v = n.coerceIn(1, AiProtocol.MAX_ASSIST_SLOTS - 1)
        prefs.edit().putInt("live_assist_ahead", v).apply()
        _state.update { it.copy(liveAssistAhead = v) }
    }

    fun setLiveAssistBars(bars: Int) {
        val v = bars.coerceIn(2, 4)
        prefs.edit().putInt("live_assist_bars", v).apply()
        _state.update { it.copy(liveAssistBars = v) }
    }

    fun setLiveAssistPolicy(policy: String) {
        val v = if (policy.equals("queue", true)) "queue" else "replace"
        prefs.edit().putString("live_assist_policy", v).apply()
        _state.update { it.copy(liveAssistPolicy = v) }
    }

    // ---- Stage 8 (beta.15): explicit live-assist parameters in UI (persisted, manual only) ----

    fun setLiveAssistStyle(style: String) {
        val v = style.trim().ifBlank { "rock" }.take(24)
        prefs.edit().putString("live_assist_style", v).apply()
        _state.update { it.copy(liveAssistStyle = v, liveAssistError = null) }
    }

    fun setLiveAssistBpm(bpm: Int) {
        val v = bpm.coerceIn(60, 200)
        prefs.edit().putInt("live_assist_bpm", v).apply()
        _state.update { it.copy(liveAssistBpm = v, liveAssistError = null) }
    }

    fun setLiveAssistHeat(heat: Double) {
        val v = heat.coerceIn(0.1, 2.0)
        prefs.edit().putFloat("live_assist_heat", v.toFloat()).apply()
        _state.update { it.copy(liveAssistHeat = v, liveAssistError = null) }
    }

    fun setLiveAssistFill(fill: Boolean) {
        prefs.edit().putBoolean("live_assist_fill", fill).apply()
        _state.update { it.copy(liveAssistFill = fill, liveAssistError = null) }
    }

    fun setLiveAssistSeed(seed: Long) {
        val v = seed.coerceAtLeast(0L)
        prefs.edit().putLong("live_assist_seed", v).apply()
        _state.update { it.copy(liveAssistSeed = v, liveAssistError = null) }
    }

    /** Explicit mode: continuation or variation only (no auto choice). */
    fun setLiveAssistMode(mode: String) {
        val m = LoopMode.parse(mode)?.takeIf { it == LoopMode.CONTINUATION || it == LoopMode.VARIATION } ?: return
        prefs.edit().putString("live_assist_mode", m.id).apply()
        _state.update { it.copy(liveAssistMode = m.id, liveAssistError = null) }
    }

    fun setLiveAssistPrompt(prompt: String) {
        val v = prompt.take(300)
        prefs.edit().putString("live_assist_prompt", v).apply()
        _state.update { it.copy(liveAssistPrompt = v, liveAssistError = null) }
    }

    private fun liveAssistConfig(s: AssistantUiState = _state.value): LiveAssistConfig = LiveAssistConfig(
        trk = s.liveAssistTrk,
        modelId = s.liveAssistModel,
        mode = LoopMode.parse(s.liveAssistMode)?.takeIf { it == LoopMode.CONTINUATION || it == LoopMode.VARIATION }
            ?: LoopMode.CONTINUATION,
        bars = s.liveAssistBars,
        policy = if (s.liveAssistPolicy == "queue") AiProtocol.POLICY_QUEUE else AiProtocol.POLICY_REPLACE,
        ahead = s.liveAssistAhead,
        style = s.liveAssistStyle.ifBlank { "rock" },
        bpm = s.liveAssistBpm.coerceIn(60, 200),
        heat = s.liveAssistHeat.coerceIn(0.1, 2.0),
        fill = s.liveAssistFill,
        seed = s.liveAssistSeed.coerceAtLeast(0L),
        prompt = s.liveAssistPrompt,
    )

    /** Chat-equivalent of «включи live-assist на дорожке N»: AI v2 ASSIST ON + первые фразы вперёд. */
    fun startLiveAssist() {
        val s = _state.value
        if (s.liveAssistBusy || s.liveAssist.on) return
        if (s.liveAssistModel == MidiLoopModels.MIDIMUS_V2 && !s.midiMusModelReady) {
            _state.update { it.copy(liveAssistError = "MidiMus-GPT v2 не скачана — скачай модель в разделе «Модель» выше") }
            return
        }
        _state.update { it.copy(liveAssistBusy = true, liveAssistError = null, liveAssistMessage = "Включаю live-assist: T${s.liveAssistTrk + 1}…") }
        work.launch {
            val r = runCatching { liveAssist.start(liveAssistConfig()) }.getOrElse { e ->
                fm1.core.LiveAssistResult(false, error = (e.message ?: "ошибка").take(200))
            }
            _state.update {
                it.copy(
                    liveAssistBusy = false, liveAssist = r.status,
                    liveAssistMessage = if (r.ok) r.message else null,
                    liveAssistError = if (r.ok) null else r.error,
                )
            }
        }
    }

    /** Safe soft stop: staged phrases are dropped, the track keeps the last phrase. */
    fun stopLiveAssist() {
        val s = _state.value
        if (s.liveAssistBusy) return
        _state.update { it.copy(liveAssistBusy = true, liveAssistError = null) }
        work.launch {
            val r = runCatching { liveAssist.stop() }.getOrElse { e ->
                fm1.core.LiveAssistResult(false, error = (e.message ?: "ошибка").take(200))
            }
            _state.update {
                it.copy(
                    liveAssistBusy = false, liveAssist = r.status,
                    liveAssistMessage = if (r.ok) r.message else it.liveAssistMessage,
                    liveAssistError = if (r.ok) null else r.error,
                )
            }
        }
    }

    /** «Замени модель» on the fly: assist restarts on the same track with the manually chosen model. */
    fun changeLiveAssistModel(modelId: String) {
        val id = modelId.trim().lowercase().replace("_", "-")
        if (id != MidiLoopModels.DRUMS_EDGE && id != MidiLoopModels.MIDIMUS_V2) return
        if (id == MidiLoopModels.MIDIMUS_V2 && !_state.value.midiMusModelReady) {
            _state.update { it.copy(liveAssistError = "MidiMus-GPT v2 не скачана — скачай модель в разделе «Модель» выше") }
            return
        }
        if (_state.value.liveAssistBusy) return
        _state.update { it.copy(liveAssistModel = id, liveAssistBusy = true, liveAssistError = null) }
        val cfg = liveAssistConfig(_state.value.copy(liveAssistModel = id))
        work.launch {
            val r = runCatching { liveAssist.setModel(cfg) }.getOrElse { e ->
                fm1.core.LiveAssistResult(false, error = (e.message ?: "ошибка").take(200))
            }
            _state.update {
                it.copy(
                    liveAssistBusy = false, liveAssist = r.status,
                    liveAssistMessage = if (r.ok) r.message else it.liveAssistMessage,
                    liveAssistError = if (r.ok) null else r.error,
                )
            }
        }
    }

    /** UNDO пачкой: откатить последние сыгранные AI-фразы (count = 0 → все, до 8). */
    fun undoLiveAssistPhrases(count: Int = 0) {
        if (_state.value.liveAssistBusy) return
        _state.update { it.copy(liveAssistBusy = true, liveAssistError = null) }
        work.launch {
            val r = runCatching { liveAssist.undoBatch(count.coerceIn(0, 8)) }.getOrNull()
            _state.update {
                it.copy(
                    liveAssistBusy = false,
                    liveAssistMessage = if (r != null && r.ok) "Откачено AI-фраз: ${r.undone}, длина ${r.oldLength} шагов" else it.liveAssistMessage,
                    liveAssistError = if (r != null && r.ok) null else (r?.error ?: "UNDO не выполнен"),
                )
            }
        }
    }

    // ---- Stage 8 (beta.15, experimental): Perform-screen commands, panic, notification STOP ----

    /** Sends CC 120 (all sound off) and CC 123 (all notes off) on every channel. */
    private suspend fun allNotesOffNow(): Int {
        var sent = 0
        for (ch in PerformModel.panicChannels()) for (cc in PerformModel.panicCcs()) {
            val r = runCatching { deviceFacade.midiCc(ch, cc, 0) }.getOrNull()
            if (r?.ok == true) sent++
        }
        return sent
    }

    /**
     * Паника: soft STOP assist → release the loop's sounding notes → note-off all (CC 123/120).
     * The FM-1 keeps the last valid phrase; the phone says exactly what happened.
     */
    fun panicAll() {
        _state.update { it.copy(liveAssistBusy = true, liveAssistError = null, performMessage = "Паника…") }
        work.launch {
            val errors = ArrayList<String>()
            // 1. soft STOP of the assist (the device keeps the phrase it already has)
            if (_state.value.liveAssist.on) {
                val r = runCatching { liveAssist.stop() }.getOrElse { fm1.core.LiveAssistResult(false, error = it.message ?: "STOP") }
                if (!r.ok) errors += (r.error ?: "STOP не подтверждён")
            }
            // 2. release the loop's sounding notes on the phone side
            runCatching { midiLoopSendJob?.cancel() }
            midiLoopSendJob = null
            runCatching { midiLoopSendSeq?.releaseSounding() }
            stopMidiLoopPreview()
            // 3. all notes off / all sound off on every channel
            val sent = allNotesOffNow()
            _state.update {
                it.copy(
                    liveAssistBusy = false,
                    midiLoopSending = false,
                    performMessage = PerformModel.PANIC_SUMMARY + " (CC 123/120: $sent)",
                    liveAssistMessage = it.liveAssistMessage,
                    liveAssistError = if (errors.isEmpty()) null else errors.joinToString("; ").take(200),
                )
            }
        }
    }

    /** Notification / chat-safe STOP: soft STOP of the assist plus all-notes-off (no false state). */
    fun notificationStop() {
        _state.update { it.copy(liveAssistBusy = true, liveAssistError = null, performMessage = "STOP из уведомления…") }
        work.launch {
            val errors = ArrayList<String>()
            if (_state.value.liveAssist.on) {
                val r = runCatching { liveAssist.stop() }.getOrElse { fm1.core.LiveAssistResult(false, error = it.message ?: "STOP") }
                if (!r.ok) errors += (r.error ?: "STOP не подтверждён")
            }
            val sent = allNotesOffNow()
            AssistService.stop(app)
            _state.update {
                it.copy(
                    liveAssistBusy = false,
                    performMessage = "STOP: assist остановлен, note-off all отправлен (CC 123/120: $sent); дорожка на последней фразе",
                    liveAssistError = if (errors.isEmpty()) null else errors.joinToString("; ").take(200),
                )
            }
        }
    }

    fun performFmPlay() {
        _state.update { it.copy(performMessage = "FM-1 PLAY…") }
        work.launch {
            val ok = runCatching { deviceFacade.play() }.getOrDefault(false)
            _state.update { it.copy(performMessage = if (ok) "FM-1 PLAY отправлен" else "FM-1 не принял PLAY (нет связи?)") }
        }
    }

    fun performFmStop() {
        _state.update { it.copy(performMessage = "FM-1 STOP…") }
        work.launch {
            val ok = runCatching { deviceFacade.stop() }.getOrDefault(false)
            _state.update { it.copy(performMessage = if (ok) "FM-1 STOP отправлен" else "FM-1 не принял STOP (нет связи?)") }
        }
    }

    // ---- Stage 9 (beta.16, experimental): «Сцены» — 8 named performance presets (JSON in filesDir + SAF) ----

    /** Snapshot of the current performance setup (what «Сохранить в слот…» captures). */
    fun currentPerformanceScene(name: String = ""): PerformanceScene {
        val s = _state.value
        val loop = s.midiLoopCurrent
        val params = if (loop != null) SceneLoopParams(
            bars = loop.bars, bpm = loop.bpm, key = loop.key, scale = loop.scale, style = loop.style,
            prompt = loop.prompt, heat = loop.heat, fill = loop.fill, seed = loop.seed,
        ) else SceneLoopParams(
            bars = s.liveAssistBars, bpm = s.liveAssistBpm, key = "", scale = "", style = s.liveAssistStyle,
            prompt = s.liveAssistPrompt, heat = s.liveAssistHeat, fill = s.liveAssistFill, seed = s.liveAssistSeed,
        )
        return PerformanceScene(
            name = name.trim().take(60),
            trk = s.liveAssistTrk,
            modelId = s.liveAssistModel,
            bars = s.liveAssistBars,
            ahead = s.liveAssistAhead,
            policy = s.liveAssistPolicy,
            style = s.liveAssistStyle,
            bpm = s.liveAssistBpm,
            heat = s.liveAssistHeat,
            fill = s.liveAssistFill,
            seed = s.liveAssistSeed,
            mode = s.liveAssistMode,
            prompt = s.liveAssistPrompt,
            loopId = loop?.id,
            pairId = s.midiDevPairId,
            libraryRef = loop?.name?.takeIf { it.isNotBlank() },
            loopParams = params,
        )
    }

    /** Saves the current setup into one of the 8 slots (atomic JSON in filesDir, survives restarts). */
    fun savePerformanceScene(slot: Int, name: String? = null) {
        if (slot !in 0 until PerformanceScenes.MAX_SLOTS) return
        val existing = _state.value.performanceScenes.getOrNull(slot)?.name ?: ""
        val chosenName = (name?.trim()?.takeIf { it.isNotEmpty() } ?: existing).take(60)
        val scene = PerformanceScenes.normalize(currentPerformanceScene("").copy(name = chosenName))
        val err = scene.validate()
        if (err != null) {
            _state.update { it.copy(performanceSceneError = "Сцена не сохранена: $err", performanceSceneMessage = null) }
            return
        }
        try {
            withContextBlocking { performanceSceneStore.put(slot, scene) }
        } catch (e: Throwable) {
            _state.update { it.copy(performanceSceneError = "Сцена не сохранена: ${(e.message ?: "ошибка").take(200)}", performanceSceneMessage = null) }
            return
        }
        prefs.edit().putInt("perform_scene_active", slot).apply()
        val slots = runCatching { performanceSceneStore.load() }.getOrDefault(PerformanceScenes.emptySlots())
        _state.update {
            it.copy(
                performanceScenes = slots, performanceSceneActive = slot,
                performanceSceneMessage = "Сцена «${scene.displayName(slot)}» сохранена в слот ${slot + 1}: ${scene.summary()}",
                performanceSceneError = null,
            )
        }
    }

    /** Clears one scene slot (the JSON file keeps the other 7). */
    fun deletePerformanceScene(slot: Int) {
        if (slot !in 0 until PerformanceScenes.MAX_SLOTS) return
        val name = _state.value.performanceScenes.getOrNull(slot)?.displayName(slot) ?: "Слот ${slot + 1}"
        try {
            withContextBlocking { performanceSceneStore.delete(slot) }
        } catch (e: Throwable) {
            _state.update { it.copy(performanceSceneError = "Слот не очищен: ${(e.message ?: "ошибка").take(200)}") }
            return
        }
        val slots = runCatching { performanceSceneStore.load() }.getOrDefault(PerformanceScenes.emptySlots())
        val active = _state.value.performanceSceneActive
        val newActive = if (active == slot) null else active
        if (newActive == null) prefs.edit().remove("perform_scene_active").apply()
        _state.update {
            it.copy(
                performanceScenes = slots, performanceSceneActive = newActive,
                performanceScenePending = it.performanceScenePending?.takeIf { p -> p.slot != slot },
                performanceSceneMessage = "Слот ${slot + 1} («$name») очищен", performanceSceneError = null,
            )
        }
    }

    /**
     * Applies a scene. Assist off → parameters are applied at once. Assist on → nothing happens
     * until [confirmApplyPerformanceScene]: the plan is shown (soft STOP → new parameters →
     * restart). Never clicks silently and never substitutes the scene's model.
     */
    fun requestApplyPerformanceScene(slot: Int) {
        if (slot !in 0 until PerformanceScenes.MAX_SLOTS) return
        val s = _state.value
        if (s.performanceScenePending != null) {
            _state.update { it.copy(performanceSceneError = "Сначала подтверди или отмени применение другой сцены", performanceSceneMessage = null) }
            return
        }
        val scene = s.performanceScenes.getOrNull(slot)
        val plan = SceneApplyModel.plan(
            slot = slot, scene = scene,
            assistOn = s.liveAssist.on,
            modelReady = s.midiMusModelReady,
            connected = device.value.connected,
            busy = s.liveAssistBusy,
        )
        if (!plan.valid) {
            _state.update { it.copy(performanceScenePending = null, performanceSceneError = plan.error, performanceSceneMessage = null) }
            return
        }
        if (plan.requiresConfirm) {
            _state.update { it.copy(performanceScenePending = plan, performanceSceneMessage = plan.summary, performanceSceneError = null) }
            return
        }
        executeApplyPerformanceScene(plan, scene ?: return)
    }

    /** Explicit «Подтвердить» of the scene plan: soft STOP → apply parameters → restart assist. */
    fun confirmApplyPerformanceScene() {
        val pending = _state.value.performanceScenePending ?: return
        val scene = _state.value.performanceScenes.getOrNull(pending.slot)
        _state.update { it.copy(performanceScenePending = null) }
        if (scene == null) {
            _state.update { it.copy(performanceSceneError = "Слот ${pending.slot + 1} пуст — сцена не применена") }
            return
        }
        executeApplyPerformanceScene(pending, scene)
    }

    fun cancelApplyPerformanceScene() {
        _state.update { it.copy(performanceScenePending = null, performanceSceneMessage = "Применение сцены отменено", performanceSceneError = null) }
    }

    private fun executeApplyPerformanceScene(plan: SceneApplyPlan, scene: PerformanceScene) {
        val slot = plan.slot
        val alreadyOn = _state.value.liveAssist.on
        _state.update {
            it.copy(
                liveAssistBusy = true, performanceSceneError = null,
                performanceSceneMessage = "Применяю сцену «${scene.displayName(slot)}»" + (if (plan.steps.contains(SceneApplyModel.STEP_ASSIST_STOP)) ": мягкий STOP…" else "…"),
            )
        }
        work.launch {
            val problems = ArrayList<String>()
            var tail = ""
            try {
                // 1. Soft STOP of the active assist (the FM-1 keeps the last phrase), only if it was on.
                if (plan.steps.contains(SceneApplyModel.STEP_ASSIST_STOP) && alreadyOn) {
                    val r = runCatching { liveAssist.stop() }.getOrElse { fm1.core.LiveAssistResult(false, error = (it.message ?: "ошибка").take(200)) }
                    _state.update {
                        it.copy(
                            liveAssist = r.status,
                            liveAssistMessage = if (r.ok) r.message.ifBlank { it.liveAssistMessage } else it.liveAssistMessage,
                        )
                    }
                    if (!r.ok) problems += "мягкий STOP: ${r.error ?: "не подтверждён"}"
                }
                // 2. New parameters into state and prefs (the same fields the Live-assist panel edits).
                applyPerformanceSceneParams(scene)
                // 3. Restore the loop/pair/library reference if it still exists (best effort, honest note).
                restorePerformanceSceneRefs(scene, problems)
                // 4. Mark the slot active.
                prefs.edit().putInt("perform_scene_active", slot).apply()
                val slots = runCatching { performanceSceneStore.load() }.getOrDefault(PerformanceScenes.emptySlots())
                _state.update { it.copy(performanceSceneActive = slot, performanceScenes = slots) }
                // 5. Restart the assist with the scene's config when the plan says so.
                if (plan.steps.contains(SceneApplyModel.STEP_ASSIST_RESTART)) {
                    val cfg = scene.toConfig()
                    if (cfg == null) {
                        problems += "конфиг сцены невалиден — assist не перезапущен"
                    } else if (cfg.modelId == MidiLoopModels.MIDIMUS_V2 && !_state.value.midiMusModelReady) {
                        problems += "MidiMus-GPT v2 не скачана — assist не перезапущен"
                    } else {
                        val r = runCatching { liveAssist.start(cfg) }.getOrElse { fm1.core.LiveAssistResult(false, error = (it.message ?: "ошибка").take(200)) }
                        _state.update {
                            it.copy(
                                liveAssist = r.status,
                                liveAssistMessage = if (r.ok) r.message else it.liveAssistMessage,
                                liveAssistError = if (r.ok) null else r.error,
                            )
                        }
                        if (r.ok) tail = " · assist перезапущен с новыми параметрами" else problems += "перезапуск assist: ${r.error ?: "ошибка"}"
                    }
                } else if (plan.wasAssistOn && !plan.willRestartAssist) {
                    tail = " · assist остановлен, FM-1 не подключён — параметры применены"
                }
            } finally {
                val msg = "Сцена «${scene.displayName(slot)}» применена: ${scene.summary()}$tail"
                _state.update {
                    it.copy(
                        liveAssistBusy = false,
                        performanceSceneMessage = msg,
                        performanceSceneError = if (problems.isEmpty()) null else problems.joinToString("; ").take(240),
                    )
                }
            }
        }
    }

    /** Writes the scene's live-assist fields into state and prefs (identical keys to the panel). */
    private fun applyPerformanceSceneParams(scene: PerformanceScene) {
        val v = PerformanceScenes.normalize(scene)
        prefs.edit()
            .putInt("live_assist_trk", v.trk)
            .putString("live_assist_model", v.normalizedModel)
            .putInt("live_assist_ahead", v.ahead)
            .putInt("live_assist_bars", v.bars)
            .putString("live_assist_policy", v.normalizedPolicy)
            .putString("live_assist_style", v.normalizedStyle)
            .putInt("live_assist_bpm", v.bpm)
            .putFloat("live_assist_heat", v.heat.toFloat())
            .putBoolean("live_assist_fill", v.fill)
            .putLong("live_assist_seed", v.seed)
            .putString("live_assist_mode", v.normalizedMode)
            .putString("live_assist_prompt", v.prompt)
            .apply()
        _state.update {
            it.copy(
                liveAssistTrk = v.trk, liveAssistModel = v.normalizedModel, liveAssistAhead = v.ahead,
                liveAssistBars = v.bars, liveAssistPolicy = v.normalizedPolicy, liveAssistStyle = v.normalizedStyle,
                liveAssistBpm = v.bpm, liveAssistHeat = v.heat, liveAssistFill = v.fill,
                liveAssistSeed = v.seed, liveAssistMode = v.normalizedMode, liveAssistPrompt = v.prompt,
                liveAssistError = null,
            )
        }
    }

    /** Restores the source loop/pair reference saved in the scene; says so when it is gone. */
    private suspend fun restorePerformanceSceneRefs(scene: PerformanceScene, problems: MutableList<String>) {
        val library = withContext(Dispatchers.IO) { runCatching { midiLoopLibrary.list() }.getOrDefault(emptyList()) }
        val pairs = withContext(Dispatchers.IO) { runCatching { midiLoopLibrary.pairs() }.getOrDefault(emptyList()) }
        _state.update { it.copy(midiLoopLibrary = library.ifEmpty { it.midiLoopLibrary }, midiDevPairs = pairs.ifEmpty { it.midiDevPairs }) }
        val loopId = scene.loopId
        if (loopId != null) {
            val loop = library.firstOrNull { it.id == loopId }
                ?: withContext(Dispatchers.IO) { runCatching { midiLoopLibrary.load(loopId) }.getOrNull() }
            if (loop != null) _state.update { it.copy(midiLoopCurrent = loop) }
            else problems += "луп $loopId не найден в библиотеке — применены параметры сцены"
        } else if (scene.libraryRef != null) {
            val loop = library.firstOrNull { it.name == scene.libraryRef }
            if (loop != null) _state.update { it.copy(midiLoopCurrent = loop) }
            else problems += "запись «${scene.libraryRef}» не найдена — применены параметры сцены"
        }
        val pairId = scene.pairId
        if (pairId != null) {
            if (pairs.any { it.pairId == pairId }) selectMidiDevPair(pairId)
            else problems += "пара $pairId не найдена в библиотеке — применены параметры сцены"
        }
    }

    /** Writes all 8 slots as JSON to a user-picked SAF document (application/json). */
    fun exportPerformanceScenesToUri(uri: Uri) {
        work.launch {
            try {
                val text = withContext(Dispatchers.IO) { performanceSceneStore.exportJson() }
                withContext(Dispatchers.IO) {
                    app.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                        ?: throw IllegalStateException("не удалось открыть файл для записи")
                }
                val n = _state.value.performanceScenes.count { it != null }
                _state.update {
                    it.copy(
                        performanceSceneMessage = "Сцены экспортированы: JSON, занято $n из 8 (${text.toByteArray(Charsets.UTF_8).size} Б)",
                        performanceSceneError = null,
                    )
                }
            } catch (e: Throwable) {
                _state.update { it.copy(performanceSceneError = "Экспорт сцен не удался: ${(e.message ?: "ошибка").take(200)}") }
            }
        }
    }

    /** Imports 8-slot scenes JSON picked through SAF; validates and replaces the slots atomically. */
    fun importPerformanceScenesFromUri(uri: Uri) {
        work.launch {
            try {
                val text = withContext(Dispatchers.IO) {
                    app.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
                        ?: throw IllegalStateException("не удалось открыть файл")
                }
                val dec = withContext(Dispatchers.IO) { performanceSceneStore.importJson(text) }
                if (!dec.ok) {
                    _state.update { it.copy(performanceSceneError = "Импорт сцен не выполнен: ${dec.error ?: "ошибка"}") }
                    return@launch
                }
                val slots = runCatching { performanceSceneStore.load() }.getOrDefault(PerformanceScenes.emptySlots())
                prefs.edit().remove("perform_scene_active").apply()
                _state.update {
                    it.copy(
                        performanceScenes = slots, performanceSceneActive = null, performanceScenePending = null,
                        performanceSceneMessage = "Импортировано сцен: ${slots.count { s -> s != null }} из 8 (JSON заменяет слоты)",
                        performanceSceneError = null,
                    )
                }
            } catch (e: Throwable) {
                _state.update { it.copy(performanceSceneError = "Импорт сцен не удался: ${(e.message ?: "ошибка").take(200)}") }
            }
        }
    }

    /** Small synchronous store write off the main thread (the JSON file is a few KB). */
    private fun withContextBlocking(block: () -> Unit) {
        val t = Thread(null, block, "fm1-scene-store", 512 * 1024)
        t.start()
        t.join(3_000)
        if (t.isAlive) throw IllegalStateException("запись сцен не завершилась")
    }

    // ---- Stage 6 (beta.13): continuation / variation of a phrase, A/B listening, library pair ----

    fun setMidiDevMode(mode: String) {
        if (LoopMode.parse(mode) == null) return
        _state.update { it.copy(midiDevMode = mode, midiDevError = null) }
    }

    /** Explicit model choice only (null = nothing chosen yet). */
    fun setMidiDevModel(modelId: String?) {
        _state.update { it.copy(midiDevModel = modelId, midiDevError = null) }
    }

    fun setMidiDevBars(bars: Int) {
        _state.update { it.copy(midiDevBars = bars.coerceIn(1, 8)) }
    }

    /** Re-reads the saved «исходник + развитие» pairs from the library (they survive a restart). */
    fun refreshMidiDevPairs() {
        work.launch {
            val pairs = withContext(Dispatchers.IO) { runCatching { midiLoopLibrary.pairs() }.getOrDefault(emptyList()) }
            _state.update { it.copy(midiDevPairs = pairs) }
        }
    }

    /** A/B switch: shows/previews side A (original) or B (developed). */
    fun setMidiDevAb(which: String) {
        val side = if (which.equals("B", true)) "B" else "A"
        stopMidiLoopPreview()
        val s = _state.value
        val loop = if (side == "B") s.midiDevLoopB else s.midiDevLoopA
        _state.update {
            it.copy(midiDevAb = side, midiLoopCurrent = loop ?: it.midiLoopCurrent, midiLoopError = null)
        }
    }

    /** Plays side A or B locally (AudioTrack synth) or toggles it off when it is already playing. */
    fun playMidiDevAb(which: String, looped: Boolean = false) {
        val side = if (which.equals("B", true)) "B" else "A"
        val wasPlaying = _state.value.midiLoopPreviewPlaying
        if (wasPlaying) stopMidiLoopPreview()
        setMidiDevAb(side)
        if (wasPlaying && _state.value.midiDevAb == side) return
        toggleMidiLoopPreview(looped)
    }

    /** Selects a saved pair from the library, rebuilds its diff and sets A/B loops. */
    fun selectMidiDevPair(pairId: String) {
        stopMidiLoopPreview()
        val pair = _state.value.midiDevPairs.firstOrNull { it.pairId == pairId } ?: return
        work.launch {
            val loops = withContext(Dispatchers.IO) { runCatching { midiLoopLibrary.pairLoops(pair) }.getOrNull() }
            val a = loops?.first
            val b = loops?.second
            if (a == null || b == null) {
                _state.update { it.copy(midiDevError = "Пара $pairId не найдена в библиотеке лупов") }
                return@launch
            }
            val src = LoopContext.fromLoop(a, source = "library")
            val res = LoopContext.fromLoop(b, source = "library")
            val mode = LoopMode.parse(pair.mode) ?: LoopMode.CONTINUATION
            val diff = LoopContinuation.diff(src, res, mode, pair.modelId, pair.seed, LoopContinuation.effectiveSeed(src, mode, pair.seed))
            _state.update {
                it.copy(
                    midiDevPairId = pairId, midiDevLoopA = a, midiDevLoopB = b, midiDevSource = src, midiDevResult = res,
                    midiDevDiff = diff, midiDevMode = mode.id, midiDevModel = pair.modelId.ifBlank { null },
                    midiDevAb = "A", midiDevFallback = false, midiDevError = null, midiDevMessage = null,
                    midiLoopCurrent = a,
                )
            }
        }
    }

    /** Source phrase: GET PHRASE from an AI fork (USB), else the last library loop / imported .mid. */
    private suspend fun readMidiDevSource(trk: Int): Pair<LoopContext?, Boolean> {
        val caps = runCatching { AiClient.caps(deviceFacade) }.getOrNull()?.caps
        if (caps != null && caps.hasGetPhrase) {
            val p = runCatching { AiClient.phrase(deviceFacade, trk) }.getOrNull()
            if (p != null && p.ok) return LoopContext.fromPhrase(p, track = trk) to false
        }
        val loop = withContext(Dispatchers.IO) { runCatching { midiLoopLibrary.lastLoopOrNull() }.getOrNull() }
        return (loop?.let { LoopContext.fromLoop(it, source = "library") }) to true
    }

    /**
     * Develops the source phrase: explicit mode (continuation | variation | new) and explicit model
     * (drumsedge | midimus-v2, no auto-selection). Saves the pair «исходник + развитие» in the
     * library, computes the A/B diff and switches the preview to B. Nothing is written to the FM-1
     * here — the chat tool (fm1_ai_develop confirm=true) or «Записать в трек» does APPEND PHRASE.
     */
    fun developMidiLoop(
        trk: Int = 0,
        mode: String = _state.value.midiDevMode,
        modelId: String? = _state.value.midiDevModel,
        bars: Int = _state.value.midiDevBars,
        seed: Long? = null,
    ) {
        if (_state.value.midiDevBusy) return
        val m = LoopMode.parse(mode)
        if (m == null) {
            _state.update { it.copy(midiDevError = "Режим '$mode' не поддерживается: continuation, variation или new") }
            return
        }
        val id = modelId?.trim()?.lowercase()?.replace("_", "-").orEmpty()
        if (id.isEmpty()) {
            _state.update { it.copy(midiDevError = "Выбери модель вручную: Drums Edge или MidiMus-GPT v2", midiDevMessage = null) }
            return
        }
        if (id != MidiLoopModels.DRUMS_EDGE && id != MidiLoopModels.MIDIMUS_V2) {
            _state.update { it.copy(midiDevError = "Модель '$id' не поддерживается (есть drumsedge и midimus-v2)") }
            return
        }
        if (id == MidiLoopModels.MIDIMUS_V2 && !_state.value.midiMusModelReady) {
            _state.update { it.copy(midiDevError = "MidiMus-GPT v2 не скачана — скачай модель в разделе «Модель» выше") }
            return
        }
        _state.update {
            it.copy(midiDevBusy = true, midiDevError = null, midiDevMessage = "Развитие фразы (${m.title}, ${MidiLoopCatalog.capabilities(id)?.title ?: id})…", midiDevMode = m.id, midiDevModel = id, midiDevBars = bars)
        }
        work.launch {
            try {
                val (src, fallback) = readMidiDevSource(trk)
                if (src == null) {
                    _state.update { it.copy(midiDevBusy = false, midiDevError = "Нет исходной фразы: AI-форк не ответил на GET PHRASE, а библиотека лупов пуста") }
                    return@launch
                }
                val gen = LoopContinuation.generate(
                    source = src, mode = m, modelId = id, bars = bars, seed = seed ?: 0L,
                    model = if (id == MidiLoopModels.MIDIMUS_V2) midiMusGenerator else null,
                    style = src.style, bpm = src.bpm, key = src.key, scale = src.scale,
                    instrument = src.instrument, prompt = src.prompt, noteCount = 24,
                    progress = { p -> _state.update { it.copy(midiLoopProgress = p.coerceIn(0f, 1f)) } },
                    cancelled = { false },
                )
                val loop = gen.loop
                val diff = gen.diff
                if (!gen.ok || loop == null || diff == null || gen.result == null) {
                    _state.update { it.copy(midiDevBusy = false, midiLoopProgress = 0f, midiDevError = gen.error ?: "не удалось развить фразу") }
                    return@launch
                }
                val srcId = if (src.source == "library" && src.sourceId.isNotBlank()) src.sourceId else "loop-" + java.util.UUID.randomUUID()
                val srcName = if (src.source == "library") src.sourceName.ifBlank { "Исходник (библиотека)" } else "Исходник (T${trk + 1})"
                val srcLoop = src.toLoop(srcId, name = srcName)
                val pair = withContext(Dispatchers.IO) {
                    midiLoopLibrary.savePair(srcLoop, loop, mode = m.id, modelId = id, seed = diff.effectiveSeed, summary = diff.summary)
                }
                val list = withContext(Dispatchers.IO) { runCatching { midiLoopLibrary.list() }.getOrDefault(emptyList()) }
                val pairs = withContext(Dispatchers.IO) { runCatching { midiLoopLibrary.pairs() }.getOrDefault(emptyList()) }
                val savedLoops = withContext(Dispatchers.IO) { runCatching { midiLoopLibrary.pairLoops(pair) }.getOrNull() }
                val a = savedLoops?.first ?: srcLoop
                val b = savedLoops?.second ?: loop
                _state.update {
                    it.copy(
                        midiDevBusy = false, midiLoopProgress = 0f, midiDevSource = src, midiDevResult = gen.result,
                        midiDevDiff = diff, midiDevPairId = pair.pairId, midiDevPairs = pairs,
                        midiDevLoopA = a, midiDevLoopB = b, midiDevAb = "B", midiDevFallback = fallback,
                        midiDevError = null, midiLoopCurrent = b, midiLoopLibrary = list,
                        midiDevMessage = "Готово: ${diff.summary} · пара «исходник + развитие» в библиотеке" +
                            if (fallback) " · источник: библиотека (AI-форк GET PHRASE недоступен)" else " · источник: GET PHRASE (T${trk + 1})",
                    )
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(midiDevBusy = false, midiLoopProgress = 0f, midiDevError = "Ошибка развития: ${(e.message ?: e::class.simpleName ?: "ошибка").take(200)}") }
            }
        }
    }

    /** Writes the developed loop (side B) to the FM-1 as APPEND PHRASE (AI fork, USB only). */
    fun writeMidiDevToDevice(trk: Int = 0) {
        if (_state.value.midiDevBusy) return
        val loop = _state.value.midiDevLoopB
        if (loop == null) {
            _state.update { it.copy(midiDevError = "Нет развития для записи — сначала нажми «Развить»") }
            return
        }
        _state.update { it.copy(midiDevBusy = true, midiDevError = null, midiDevMessage = "Запись APPEND PHRASE в T${trk + 1}…") }
        work.launch {
            try {
                val caps = runCatching { AiClient.caps(deviceFacade) }.getOrNull()?.caps
                if (caps == null || !caps.hasAppend) {
                    _state.update {
                        it.copy(
                            midiDevBusy = false,
                            midiDevError = "AI-форк недоступен (нужен USB-MIDI и LOOM-8 AI fork build 2+): пара сохранена в библиотеке, .mid — в «Экспорт .mid»",
                        )
                    }
                    return@launch
                }
                val built = AiPhraseMapper.fromLoop(loop, caps.maxEvents)
                if (built == null || built.events.isEmpty()) {
                    _state.update { it.copy(midiDevBusy = false, midiDevError = "В развитии нет событий для APPEND (фраза пустая)") }
                    return@launch
                }
                val app = AiClient.append(deviceFacade, caps, trk, loop.bars, built.events, nextBar = false)
                if (!app.ok) {
                    _state.update {
                        it.copy(
                            midiDevBusy = false,
                            midiDevError = "APPEND PHRASE не удался: ${app.error ?: AiProtocol.errName(app.status)}" +
                                (if (app.timeout) " (таймаут)" else "") + " — пара сохранена в библиотеке",
                        )
                    }
                    return@launch
                }
                _state.update {
                    it.copy(
                        midiDevBusy = false, midiDevError = null,
                        midiDevMessage = "APPEND PHRASE: T${trk + 1}, длина ${app.length}, фраз ${app.phrases} (откат — UNDO LAST в чате: fm1_ai_undo)",
                    )
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(midiDevBusy = false, midiDevError = "Ошибка записи в трек: ${(e.message ?: e::class.simpleName ?: "ошибка").take(200)}") }
            }
        }
    }

    /** Writes the loop's Standard MIDI File bytes to a user-picked SAF document (export .mid). */
    fun exportMidiLoopToUri(id: String, uri: Uri) {
        work.launch {
            try {
                val bytes = withContext(Dispatchers.IO) { midiLoopLibrary.exportMidi(id) } ?: throw IllegalStateException("луп не найден")
                withContext(Dispatchers.IO) {
                    app.contentResolver.openOutputStream(uri)?.use { it.write(bytes) } ?: throw IllegalStateException("не удалось открыть файл для записи")
                }
                _state.update { it.copy(midiLoopMessage = "Экспортировано .mid (${bytes.size} Б)", midiLoopError = null) }
            } catch (e: Throwable) {
                _state.update { it.copy(midiLoopError = "Экспорт .mid не удался: ${(e.message ?: "ошибка").take(200)}") }
            }
        }
    }

    /** Writes the loop's `.mid` into the app exports folder (filesDir/exports) and reports the path. */
    fun exportMidiLoopToFolder(id: String) {
        work.launch {
            try {
                val loop = _state.value.midiLoopCurrent?.takeIf { it.id == id } ?: midiLoopLibrary.load(id) ?: throw IllegalStateException("луп не найден")
                val bytes = withContext(Dispatchers.IO) { midiLoopLibrary.exportMidi(id) } ?: MidiLoopOps.toMidiBytes(loop)
                val safe = loop.name.replace(Regex("[^A-Za-z0-9._-]+"), "_").trim('_').ifBlank { id }.take(48)
                val file = File(midiLoopExportsDir, "$safe.mid")
                withContext(Dispatchers.IO) { file.writeBytes(bytes) }
                _state.update { it.copy(midiLoopMessage = "Экспортировано .mid: ${file.absolutePath} (${bytes.size} Б)", midiLoopError = null) }
            } catch (e: Throwable) {
                _state.update { it.copy(midiLoopError = "Экспорт .mid не удался: ${(e.message ?: "ошибка").take(200)}") }
            }
        }
    }

    private suspend fun importLoopBytes(bytes: ByteArray, name: String) {
        val imported = withContext(Dispatchers.IO) {
            runCatching { midiLoopLibrary.importMidi(bytes, name.ifBlank { "imported" }, createdAt = System.currentTimeMillis()) }.getOrNull()
        }
        if (imported != null) {
            val list = withContext(Dispatchers.IO) { runCatching { midiLoopLibrary.list() }.getOrDefault(emptyList()) }
            _state.update {
                it.copy(
                    midiLoopLibrary = list, midiLoopCurrent = imported,
                    midiLoopMessage = "Импортировано .mid: ${imported.name} (${imported.noteCount} нот, ${imported.bars} такта, ${imported.bpm} BPM)", midiLoopError = null,
                )
            }
        } else {
            _state.update { it.copy(midiLoopError = "Не удалось импортировать .mid: файл не является валидным Standard MIDI File") }
        }
    }

    /** Imports a `.mid` picked through SAF into the local loop library. */
    fun importMidiLoopFromUri(uri: Uri) {
        work.launch {
            try {
                val bytes = withContext(Dispatchers.IO) {
                    app.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: throw IllegalStateException("не удалось прочитать файл")
                }
                val name = uri.lastPathSegment?.substringAfterLast('/')?.substringBeforeLast('.')?.take(60).orEmpty()
                importLoopBytes(bytes, name)
            } catch (e: Throwable) {
                _state.update { it.copy(midiLoopError = "Импорт .mid не удался: ${(e.message ?: "ошибка").take(200)}") }
            }
        }
    }

    /** Imports every `.mid` from the app's external import folder (`Android/data/<pkg>/files/import`). */
    fun importMidiLoopsFromFolder() {
        work.launch {
            val files = withContext(Dispatchers.IO) {
                midiLoopImportDir.listFiles { f -> f.isFile && f.name.lowercase().endsWith(".mid") }?.sortedBy { it.name }.orEmpty()
            }
            if (files.isEmpty()) {
                _state.update { it.copy(midiLoopMessage = "В папке импорта нет .mid (${midiLoopImportDir.absolutePath})", midiLoopError = null) }
                return@launch
            }
            var ok = 0
            for (f in files) {
                val bytes = withContext(Dispatchers.IO) { runCatching { f.readBytes() }.getOrNull() } ?: continue
                val imported = withContext(Dispatchers.IO) {
                    runCatching { midiLoopLibrary.importMidi(bytes, f.name.substringBeforeLast('.'), createdAt = System.currentTimeMillis()) }.getOrNull()
                }
                if (imported != null) {
                    ok++
                    _state.update { it.copy(midiLoopCurrent = imported) }
                }
            }
            val list = withContext(Dispatchers.IO) { runCatching { midiLoopLibrary.list() }.getOrDefault(emptyList()) }
            _state.update {
                it.copy(
                    midiLoopLibrary = list,
                    midiLoopMessage = if (ok > 0) "Импортировано $ok .mid из папки import" else "Не удалось импортировать .mid из папки import",
                    midiLoopError = if (ok > 0) null else it.midiLoopError,
                )
            }
        }
    }

    fun setFirmware(fw: Fm1Firmware) {
        work.launch { runCatching { controller.setFirmware(fw) } }
    }

    /** Cancels the manager work, closes the device link and stops its read loop. */
    fun close() {
        stopBleScan()
        stopPackPad()
        packJob?.cancel()
        deviceJob?.cancel()
        modelJob?.cancel()
        magentaModelJob?.cancel()
        tinyAudioJob?.cancel()
        runCatching { tinyGroove.close() }
        runCatching { magentaEngine.close() }
        runCatching { tinyAudioEngine.close() }
        // Stage 7: freeze the live assist with the app; the FM-1 keeps the last valid phrase.
        AssistRuntime.onStop = null
        AssistRuntime.onPanic = null
        if (runCatching { liveAssist.status.on }.getOrDefault(false)) {
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { runCatching { liveAssist.stop() } }
        }
        AssistService.stop(app)
        // Cleanup on a fresh scope so the disconnect is not cancelled with `work`.
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { runCatching { controller.disconnect() } }
        work.cancel()
    }

    private companion object {
        const val FINISHED_UPLOAD_VISIBLE_MS = 6_000L
        const val ASSISTANT_URL = "assistant_url"
        const val KEY = "assistant_key"
        const val MODEL = "assistant_model"
        const val ASSISTANT_AUDIO_MODEL = "assistant_audio_model"
        const val ASSISTANT_SYSTEM_PROMPT = "assistant_system_prompt"
        const val ASSISTANT_SFX_PROVIDER = "assistant_sfx_provider"
        const val ASSISTANT_SFX_BASE_URL = "assistant_sfx_base_url"
        const val ASSISTANT_SFX_MODEL = "assistant_sfx_model"
        const val ASSISTANT_SFX_API_KEY = "assistant_sfx_api_key"
        const val ASSISTANT_SFX_TIMEOUT_MS = "assistant_sfx_timeout_ms"
    }
}