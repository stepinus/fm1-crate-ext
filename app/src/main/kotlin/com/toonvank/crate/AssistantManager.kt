package com.toonvank.crate

import android.app.Application
import android.net.Uri
import android.content.SharedPreferences
import fm1.core.AssistantAgent
import fm1.core.AssistantSettings
import fm1.core.AssistantSession
import fm1.core.AssistantSessionStore
import fm1.core.AssistantSummarizer
import fm1.core.AssistantTurn
import fm1.core.BankSession
import fm1.core.StagedSample
import fm1.core.ChatMessage
import fm1.core.ChatSession
import fm1.core.DeviceSnapshot
import fm1.core.Fm1Firmware
import fm1.core.SessionMeta
import fm1.core.TemplateCatalog
import fm1.core.TinyGrooveManifest
import fm1.core.TinyGrooveModelStore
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
    transport: fm1.core.Transport,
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
    private var modelJob: kotlinx.coroutines.Job? = null
    private val controller = AssistantDeviceController(
        transport = transport,
        scope = scope,
        savedFirmware = { Tutor.firmwareOfFirmware(prefs.getString("tutor_physical_firmware", "x0x")) },
        persistFirmware = { fw ->
            prefs.edit().putString("tutor_physical_firmware", fw.id).apply()
            onFirmwareChanged(fw)
        },
        releaseOtherLinks = onReleaseOtherLinks,
    )

    private val _state = MutableStateFlow(AssistantUiState(configured = configured(loadSettings())))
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
        deviceJob = work.launch { controller.state.collect { d -> _state.update { it.copy(device = d) } } }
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
        return AssistantSettings(endpoint = url, apiKey = key, model = model, systemPrompt = prompt, audioModel = audioModel)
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
                val turn = try {
                    AssistantAgent.runTurn(started, text, settings, controller, bankInbox = samplesInbox, recordingsDir = recordingsDir, reviewDir = reviewDir, templates = templates, sampleGenerator = tinyGroove)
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

    /** Connect to the FM-1 (releases Screen/Tutor links first). Runs in the manager's IO scope. */
    fun connectDevice() {
        _state.update { it.copy(error = null) }
        work.launch {
            val s = runCatching { controller.connect() }.getOrElse { DeviceSnapshot(connected = false) }
            if (!s.connected) _state.update { it.copy(error = "FM-1 не найден на USB-MIDI: подключи его по USB и включи") }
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

    fun setFirmware(fw: Fm1Firmware) {
        work.launch { runCatching { controller.setFirmware(fw) } }
    }

    /** Cancels the manager work, closes the device link and stops its read loop. */
    fun close() {
        deviceJob?.cancel()
        modelJob?.cancel()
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
    }
}