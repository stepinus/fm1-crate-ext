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
import fm1.core.BankPackPlan
import fm1.core.BankSession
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
import fm1.core.TinyGrooveManifest
import fm1.core.TinyGrooveModelStore
import fm1.core.TinyGroovePack
import fm1.core.TinyAudioManifest
import fm1.core.TinyAudioModelStore
import fm1.core.UsbOnlyGuard
import fm1.core.Sa3Defaults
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
    /** Drum pack generator (TinyGroovePack): 16 pads generated in the background into the Samples inbox. */
    val packBusy: Boolean = false,
    val packDone: Int = 0,
    val packTotal: Int = 0,
    val packCurrent: String? = null,
    val packSeed: Long = 0,
    val packMessage: String? = null,
    val packError: String? = null,
    val packPads: List<PackPadUi> = emptyList(),
    val packPlaying: String? = null,
    /** Bluetooth MIDI scan state (FM-1 over BLE). */
    val bleScanning: Boolean = false,
    val bleDevices: List<BleMidiDevice> = emptyList(),
    val bleError: String? = null,
    val bleMessage: String? = null,
    /** Last FM-1 connected over BLE (MAC+name from prefs); enables a "connect again" button. */
    val bleSaved: BleMidiDevice? = null,
    /** Bank upload plan for the generated pack (nothing is written until confirmPackUpload). */
    val packPlan: BankPackPlan? = null,
    val packUploadBusy: Boolean = false,
    val packUploadMessage: String? = null,
    val packUploadError: String? = null,
)

/** One pad of the generated pack as shown in the UI (file name inside the Samples inbox). */
data class PackPadUi(
    val category: String,
    val ok: Boolean,
    val file: String? = null,
    val sizeBytes: Long = 0,
    val error: String? = null,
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

    private val _state = MutableStateFlow(AssistantUiState(configured = configured(loadSettings()), bleSaved = ble.savedTarget()))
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
        work.launch { refreshModelState() }
        work.launch { refreshMagentaModelState() }
        work.launch { refreshTinyAudioModelState() }
        deviceJob = work.launch { controller.state.collect { d -> _state.update { it.copy(device = d) } } }
        work.launch {
            ble.scanState.collect { s ->
                _state.update { it.copy(bleScanning = s.scanning, bleDevices = s.results, bleError = s.error) }
            }
        }
        work.launch { loadInitial() }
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
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    AssistantTurn("Ошибка ассистента: ${(e.message ?: e::class.simpleName ?: "unknown").take(200)}")
                }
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
                        bankPlan = when {
                            committed || aborted -> null
                            plan != null -> plan
                            else -> it.bankPlan
                        },
                    )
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
     * Generates a tinygroove drum pack in the background into the Samples inbox (all 16 categories
     * by default, or one category to regenerate a single pad). Never blocks the UI: progress goes
     * through [AssistantUiState.packDone]/[packTotal]/[packCurrent]. Previous files of the same
     * categories that this generator produced are removed first; other inbox files are untouched.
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
        val full = cats.size == TinyGrooveCatalog.CATEGORIES.size
        val prevFiles = _state.value.packPads
            .filter { it.category in cats }
            .mapNotNull { it.file }
            .filter { it.startsWith("pack_") }
            .toSet()
        _state.update {
            it.copy(
                packBusy = true,
                packDone = 0,
                packTotal = cats.size,
                packCurrent = null,
                packSeed = seed,
                packError = null,
                packMessage = "Генерация пака: 0/${cats.size}…",
                packPads = if (full) emptyList() else it.packPads,
                packPlan = null,
                packUploadError = null,
                packUploadMessage = null,
                packPlaying = if (full) null else it.packPlaying,
            )
        }
        packJob = work.launch {
            try {
                val missing = withContext(Dispatchers.IO) { !runCatching { modelStore.present() }.getOrDefault(false) }
                if (missing) {
                    _state.update {
                        it.copy(
                            packBusy = false, packCurrent = null,
                            packError = "Модель tinygroove не скачана. Скачай её (${TinyGrooveManifest.SIZE_LABEL}) — кнопка ниже или Settings → Assistant → Генеративные модели.",
                            packMessage = null,
                        )
                    }
                    return@launch
                }
                val result = withContext(Dispatchers.IO) {
                    if (prevFiles.isNotEmpty()) for (n in prevFiles) runCatching { File(samplesInbox, n).delete() }
                    TinyGroovePack.generatePack(
                        generator = tinyGroove,
                        outDir = samplesInbox,
                        seed = seed,
                        categories = cats,
                        tags = tags,
                        decay = decay,
                        brightness = brightness,
                        pitch = pitch,
                        progress = { done, total, cat ->
                            _state.update {
                                it.copy(packDone = done, packTotal = total, packCurrent = cat, packMessage = "Генерация пака: $done/$total ($cat)…")
                            }
                        },
                    )
                }
                val mapped = result.pads.map { PackPadUi(it.category, it.ok, it.file?.name, it.sizeBytes, it.error) }
                val failed = result.pads.count { !it.ok }
                _state.update { cur ->
                    val merged = if (full) mapped else {
                        val byCat = (cur.packPads.filterNot { it.category in cats } + mapped).associateBy { it.category }
                        TinyGrooveCatalog.CATEGORIES.mapNotNull { byCat[it] }
                    }
                    cur.copy(
                        packBusy = false,
                        packCurrent = null,
                        packPads = merged,
                        packMessage = "Готово: ${result.okCount}/${result.pads.size} пэдов, ${result.totalBytes / 1024} КБ" +
                            if (failed > 0) ", ошибок: $failed" else "",
                        packError = if (result.okCount == 0) result.pads.firstOrNull()?.error ?: "Не удалось сгенерировать ни одного пэда" else null,
                    )
                }
                refreshStaged()
            } catch (e: CancellationException) {
                _state.update { it.copy(packBusy = false, packCurrent = null, packMessage = "Генерация пака отменена") }
                throw e
            } catch (e: Throwable) {
                _state.update {
                    it.copy(
                        packBusy = false, packCurrent = null, packMessage = null,
                        packError = "Генерация пака не удалась: ${(e.message ?: e::class.simpleName ?: "ошибка").take(240)}",
                    )
                }
            }
        }
    }

    /** Plays or stops one generated pad (1 s, 22.05 kHz mono) through AudioTrack. */
    fun playPackPad(category: String) {
        val file = _state.value.packPads.firstOrNull { it.category == category && it.ok && it.file != null }?.file ?: return
        if (_state.value.packPlaying == category) {
            stopPackPad()
            return
        }
        stopPackPad()
        val pcm = PackAudio.readWav(File(samplesInbox, file))
        if (pcm == null) {
            _state.update { it.copy(packError = "Не удалось прочитать WAV $file") }
            return
        }
        val track = runCatching { PackAudio.newTrack(pcm) }.getOrNull()
        if (track == null) {
            _state.update { it.copy(packError = "AudioTrack недоступен на этом устройстве") }
            return
        }
        packTrack = track
        _state.update { it.copy(packPlaying = category) }
        packPlayJob = work.launch {
            try {
                runCatching { track.play() }
                delay((pcm.samples.size * 1000L / pcm.rate) + 150)
            } finally {
                if (packTrack === track) packTrack = null
                runCatching { track.stop() }
                runCatching { track.release() }
                _state.update { cur -> if (cur.packPlaying == category) cur.copy(packPlaying = null) else cur }
            }
        }
    }

    /** Stops any pad preview that is playing. */
    fun stopPackPad() {
        packPlayJob?.cancel()
        packPlayJob = null
        val t = packTrack
        packTrack = null
        if (t != null) {
            runCatching { t.stop() }
            runCatching { t.release() }
        }
        _state.update { if (it.packPlaying != null) it.copy(packPlaying = null) else it }
    }

    /**
     * Builds a bank plan that adds the generated pack on top of the current FM-1 bank using the
     * existing staged-inbox → plan → commit pipeline. Nothing is written here; the plan summary is
     * shown for confirmation. Not connected / does not fit → honest error.
     */
    fun preparePackUpload() {
        if (_state.value.packUploadBusy) return
        val files = _state.value.packPads.filter { it.ok && it.file != null }.map { it.file!! }
        if (files.isEmpty()) {
            _state.update { it.copy(packUploadError = "Сначала сгенерируй пак: в Samples inbox нет готовых WAV", packPlan = null) }
            return
        }
        if (!_state.value.device.connected) {
            _state.update {
                it.copy(
                    packPlan = null, packUploadMessage = null,
                    packUploadError = "FM-1 не подключён: подключи его по USB (кнопка Connect в Assistant / колонке FM-1) и повтори",
                )
            }
            return
        }
        _state.update { it.copy(packUploadBusy = true, packUploadError = null, packUploadMessage = null, packPlan = null) }
        work.launch {
            try {
                val session = BankSession(controller, samplesInbox)
                val plan = session.withBankSession { session.planAddPack(files) }
                _state.update {
                    it.copy(
                        packUploadBusy = false,
                        packPlan = plan,
                        packUploadMessage = "План готов: ${plan.samples} слотов (своих ${plan.userSamples}/${Bank.BANK_N}, factory ${plan.factorySamples}), " +
                            "данные ${plan.dataBytes / 1024} КБ, свободно ${plan.freeBytes / 1024} КБ, rate ${plan.chosenRate} Гц. Ничего не записано — подтверди загрузку.",
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val raw = e.message ?: e::class.simpleName ?: "ошибка"
                val hint = when {
                    raw.contains("too long", true) || raw.contains("не помещ") ->
                        "Пак не помещается в банк FM-1: $raw. Освободи слоты в банке (fm1_bank_read / fm1_bank_plan_remove_sample) или сгенерируй меньше пэдов."
                    raw.contains("samples in the bank") ->
                        "В банке FM-1 занято 32 своих слота (максимум 32 + 13 factory): пак не помещается. Удали ненужные слоты и повтори. ($raw)"
                    raw.contains("not connected", true) || raw.contains("fm1_connect") || raw.contains("not connected") ->
                        "FM-1 не подключён: $raw. Подключи FM-1 по USB и повтори."
                    else -> "Не удалось построить план загрузки пака: $raw"
                }
                _state.update { it.copy(packUploadBusy = false, packUploadError = hint) }
            }
        }
    }

    /** Commits the prepared pack plan: rewrites the whole FM-1 bank and reads it back to verify. */
    fun confirmPackUpload() {
        val plan = _state.value.packPlan ?: return
        if (_state.value.packUploadBusy) return
        _state.update { it.copy(packUploadBusy = true, packUploadError = null, packUploadMessage = "Запись банка на FM-1…") }
        work.launch {
            try {
                val session = BankSession(controller, samplesInbox)
                val out = session.withBankSession { session.commit(plan.planId, confirm = true) }
                val ok = out.contains("\"ok\":true")
                val msg = Regex("\"message\":\"([^\"]*)\"").find(out)?.groupValues?.get(1).orEmpty()
                _state.update {
                    it.copy(
                        packUploadBusy = false,
                        packPlan = if (ok) null else it.packPlan,
                        packUploadMessage = if (ok) "Банк записан и перечитан: ${plan.samples} слотов. ${msg.take(200)}" else null,
                        packUploadError = if (ok) null else "Запись банка не удалась: ${msg.ifBlank { out.take(240) }}",
                    )
                }
                refreshStaged()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update {
                    it.copy(
                        packUploadBusy = false,
                        packUploadError = "Запись банка оборвалась: ${(e.message ?: e::class.simpleName ?: "ошибка").take(240)}. " +
                            "Банк на FM-1 мог остаться невалидным/пустым — не выключай питание и повтори загрузку целиком.",
                    )
                }
            }
        }
    }

    /** Drops the prepared pack plan without writing anything to the device. */
    fun cancelPackPlan() {
        val plan = _state.value.packPlan ?: return
        _state.update {
            it.copy(packPlan = null, packUploadError = null, packUploadMessage = "План отменён: на устройство ничего не записано")
        }
        work.launch { runCatching { BankSession(controller, samplesInbox).abort(plan.planId) } }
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