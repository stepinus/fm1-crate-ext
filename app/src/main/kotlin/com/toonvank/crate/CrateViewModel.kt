package com.toonvank.crate

import android.app.Application
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import fm1.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.time.LocalDate

/** The four bottom tabs of the redesign; everything else lives inside them as sections. */
enum class Tab(val label: String) {
    ASSISTANT("Assistant"), MY_FM1("My FM1"), FW_HUB("FW Hub"), SETTINGS("Settings")
}

/** My FM1 sections (hub tiles): overview, samples + model lab, interaction modes, backups. */
enum class MyFm1Section { HOME, SAMPLES, MODES, BACKUPS }

/** FW Hub sections: catalog, saved collection, hub account. */
enum class FwHubSection { CATALOG, SAVED, ACCOUNT }

/** Settings sections: the grouped list and its sub-screens. */
enum class SettingsSection { LIST, DEVICE, ASSISTANT, APPEARANCE, STORAGE, SOURCES, SYNC, ABOUT }

/** Dark by default; light and system are options in Settings → Appearance. */
enum class ThemeMode { DARK, LIGHT, SYSTEM }

/** How the library shows its firmwares: even List rows or Covers in a horizontal row. */
enum class LibraryView { LIST, COVERS }

sealed interface Screen {
    data class Detail(val id: String) : Screen
    data class Preview(val title: String, val sha: String, val id: String?) : Screen
    data class Tutor(val id: String) : Screen
    data object Dig : Screen
    /** Stage 8 (beta.15, experimental): full-screen «Сцена» (Perform). */
    data object Perform : Screen
}

const val SOURCES_OFF = "sources_off"
const val SOURCES_REPOS = "sources_repos"

/** The sources for this phone: the built-in presets (minus any switched off) plus GitHub repositories the user added. */
fun configuredSources(prefs: android.content.SharedPreferences): List<FirmwareSource> {
    val off = prefs.getStringSet(SOURCES_OFF, emptySet())?.toSet() ?: emptySet()
    val repos = prefs.getStringSet(SOURCES_REPOS, emptySet())?.toSet() ?: emptySet()
    val extra = repos.sorted().mapNotNull { FirmwareSource.github(it) }
    return FirmwareSource.presets.map { it.copy(enabled = it.id !in off) } + extra.map { it.copy(enabled = it.id !in off) }
}

@Serializable
data class SavedFilter(val name: String, val sort: String, val kind: String?, val traits: List<String>)

/** What the screens know about the hub account. [scores] and [ratings] are only read while signed in. */
data class HubState(val email: String? = null, val codeSentTo: String? = null, val state: String? = null, val busy: Boolean = false,
    val ratings: Map<String, Int> = emptyMap(), val scores: Map<String, HubScore> = emptyMap())

class CrateViewModel(private val app: Application) : AndroidViewModel(app) {
    private val disk = Dispatchers.IO.limitedParallelism(1)
    private val prefs = app.prefs()
    private val libStore = LibraryStore(File(app.filesDir, "library.json"))
    val packages = PackageStore(File(app.filesDir, "packages"))
    private val repo = MultiCatalogRepository(app.filesDir)
    val sync = SyncFile(app)

    // ---- the list ----
    var catalog by mutableStateOf<Catalog?>(null); private set
    var catalogError by mutableStateOf<String?>(null); private set
    var refreshing by mutableStateOf(false); private set
    /** The source whose list is being read right now; null when all sources are read at once. */
    var refreshingSource by mutableStateOf<String?>(null); private set
    /** True while the catalog or new versions are being checked, for the small inline loaders. */
    var checkingUpdates by mutableStateOf(false); private set
    private var checks = 0
    private fun beginCheck() { checks += 1; checkingUpdates = true }
    private fun endCheck() { checks = (checks - 1).coerceAtLeast(0); checkingUpdates = checks > 0 }
    /** Every source with its on/off state, cache size, last read and error, also before a catalog is loaded. */
    var sourceInfos by mutableStateOf<List<CatalogSourceInfo>>(emptyList()); private set
    val byId by derivedStateOf { catalog?.allEntries?.associateBy { it.id } ?: emptyMap() }
    fun entry(id: String?) = id?.let { byId[it] }
    /** Every version/source of the firmware [id] belongs to, canonical first. */
    fun offers(id: String?): List<CatalogEntry> = id?.let { catalog?.offersOf(it) }.orEmpty()
    fun badge(e: CatalogEntry): String? = catalog?.badge(e.sourceId)
    fun sourceName(id: String): String = sourceInfos.firstOrNull { it.id == id }?.name ?: catalog?.sources?.firstOrNull { it.id == id }?.name ?: id
    fun newerOffer(e: CatalogEntry): CatalogEntry? = catalog?.newestOffer(e)
    private fun refreshState() {
        val s = configuredSources(prefs)
        viewModelScope.launch {
            val cached = withContext(Dispatchers.IO) { repo.cached(s) }
            sourceInfos = cached?.sources ?: withContext(Dispatchers.IO) { repo.statuses(s) }
            if (cached != null) { catalog = cached; checkQueueUpdates(cached) }
        }
    }
    fun loadCatalog() {
        catalogError = null
        beginCheck()
        viewModelScope.launch {
            try {
                val s = configuredSources(prefs)
                // What is on the phone first, then the lists that are due.
                val cached = withContext(Dispatchers.IO) { repo.cached(s) }
                if (cached != null) {
                    if (catalog == null) catalog = cached
                    sourceInfos = cached.sources
                    // Also with a fresh cache: check the queue for newer versions offline-ready.
                    checkQueueUpdates(cached)
                }
                else sourceInfos = withContext(Dispatchers.IO) { repo.statuses(s) }
                refresh(force = false)
            } finally { endCheck() }
        }
    }
    /** Reads every source that is due (and every non-hub one when the user asked), keeping the old cache when one fails. */
    fun refresh(force: Boolean, only: Set<String>? = null) {
        if (refreshing) return
        refreshing = true
        refreshingSource = only?.singleOrNull()
        beginCheck()
        viewModelScope.launch {
            try {
                val s = configuredSources(prefs)
                val r = withContext(Dispatchers.IO) { runCatching { repo.load(s, only, force) } }
                val c = r.getOrNull()
                if (c != null) {
                    catalog = c; sourceInfos = c.sources; catalogError = null
                    checkQueueUpdates(c)
                    val failed = c.sources.filter { it.enabled && it.error != null }
                    if (failed.isNotEmpty()) message = when (failed.size) {
                        1 -> "${failed[0].name} could not be loaded; the other sources still work"
                        else -> "${failed.size} sources could not be loaded; the rest still work"
                    }
                } else {
                    sourceInfos = withContext(Dispatchers.IO) { repo.statuses(s) }
                    if (catalog == null) catalogError = r.exceptionOrNull()?.message ?: "The firmware list could not be loaded. Check your connection."
                }
            } finally {
                refreshing = false; refreshingSource = null
                endCheck()
            }
        }
    }
    fun refreshAll() = refresh(force = true)
    fun refreshSource(id: String) = refresh(force = true, only = setOf(id))
    fun setSourceEnabled(id: String, on: Boolean) {
        val off = (prefs.getStringSet(SOURCES_OFF, emptySet()) ?: emptySet()).toMutableSet()
        if (on) off.remove(id) else off.add(id)
        prefs.edit().putStringSet(SOURCES_OFF, off).apply()
        refreshState()
        if (on) refresh(force = true, only = setOf(id))
    }
    fun addGithubSource(input: String): Boolean {
        val src = FirmwareSource.github(input) ?: return false
        val repo = src.url.removePrefix("https://github.com/")
        val set = (prefs.getStringSet(SOURCES_REPOS, emptySet()) ?: emptySet()) + repo
        prefs.edit().putStringSet(SOURCES_REPOS, set).apply()
        refreshState()
        refresh(force = true, only = setOf(src.id))
        return true
    }
    fun removeSource(id: String) {
        if (FirmwareSource.preset(id) != null) return
        val rep = id.removePrefix("github:")
        val keep = (prefs.getStringSet(SOURCES_REPOS, emptySet()) ?: emptySet()).filterNot { it.lowercase() == rep.lowercase() }.toSet()
        val off = (prefs.getStringSet(SOURCES_OFF, emptySet()) ?: emptySet()) - id
        prefs.edit().putStringSet(SOURCES_REPOS, keep).putStringSet(SOURCES_OFF, off).apply()
        refreshState()
    }

    var filter by mutableStateOf(Filter())
    var sort by mutableStateOf(Sort.parse(prefs.getString("sort", null))); private set
    fun sortBy(s: Sort) { sort = s; prefs.edit().putString("sort", s.name).apply() }
    var saved by mutableStateOf(runCatching { Json.decodeFromString<List<SavedFilter>>(prefs.getString("filters", "[]")!!) }.getOrDefault(emptyList())); private set
    private fun store(l: List<SavedFilter>) { saved = l; prefs.edit().putString("filters", Json.encodeToString(l)).apply() }
    fun saveFilter(name: String) = store(saved.filter { it.name != name } + SavedFilter(name, sort.name, filter.kind, filter.traits.map { it.name }))
    fun deleteFilter(f: SavedFilter) = store(saved - f)
    fun applyFilter(f: SavedFilter) { sortBy(Sort.parse(f.sort)); filter = Filter(filter.query, f.kind, f.traits.mapNotNull { n -> Trait.entries.firstOrNull { it.name == n } }.toSet()) }
    val shown by derivedStateOf { catalog?.discover?.let { sort.apply(filter.apply(it, lib, LocalDate.now(), stored)).nameFirst(filter.query) } ?: emptyList() }

    // ---- the collection ----
    var lib by mutableStateOf(libStore.load()); private set
    val queue by derivedStateOf { lib.queue.mapNotNull { byId[it] } }
    val updates by derivedStateOf { catalog?.let { lib.updates(it) } ?: emptyList() }
    /** New id -> "from → to": queued firmwares updated automatically this session, for a hint in the queue. */
    var queueUpdated by mutableStateOf<Map<String, String>>(emptyMap()); private set
    /** Old id -> the newer record being downloaded and moved in for it, while the queue updates itself. */
    var queueUpdating by mutableStateOf<Map<String, CatalogEntry>>(emptyMap()); private set
    var autoUpdated by mutableStateOf(0); private set
    var updateBannerHidden by mutableStateOf(false)
    /** Library layout chosen in the Library header, kept across starts. */
    var libraryView by mutableStateOf(if (prefs.getString("library_view", null) == "covers") LibraryView.COVERS else LibraryView.LIST); private set
    fun useLibraryView(v: LibraryView) { libraryView = v; prefs.edit().putString("library_view", if (v == LibraryView.COVERS) "covers" else "list").apply() }
    /** One soft line for the startup banner: "2 updates: Library updated, 1 new for wishlist". */
    val updateSummary by derivedStateOf {
        val us = updates
        val total = us.size + autoUpdated
        if (total == 0) return@derivedStateOf null
        val parts = ArrayList<String>()
        if (autoUpdated > 0) parts += "Library updated ($autoUpdated)"
        val wish = us.count { UpdateReason.WISH in it.reasons }
        val fav = us.count { UpdateReason.FAVOURITE in it.reasons && UpdateReason.WISH !in it.reasons }
        val queue = us.count { UpdateReason.QUEUE in it.reasons }
        val installed = us.count { UpdateReason.INSTALLED in it.reasons && UpdateReason.WISH !in it.reasons && UpdateReason.FAVOURITE !in it.reasons && UpdateReason.QUEUE !in it.reasons }
        if (wish > 0) parts += "$wish new for wishlist"
        if (fav > 0) parts += "$fav new for favourites"
        if (queue > 0) parts += "$queue for library"
        if (installed > 0) parts += "$installed for installed"
        "$total ${if (total == 1) "update" else "updates"}: " + parts.joinToString(", ")
    }
    private fun now() = System.currentTimeMillis()
    private fun edit(f: (Library) -> Library) { val n = f(lib); if (n == lib) return; val favs = n.ids { it.fav } != lib.ids { it.fav }; keep(n); syncSoon(); if (favs) hubSoon() }
    private fun keep(n: Library) { lib = n; viewModelScope.launch(disk) { libStore.save(n) } }
    fun toggleWish(id: String) = edit { it.flag(id, "wish", !it.mark(id).wish, now()) }
    /** Text shared to the app: put the firmwares it links to on the wishlist. Waits for the list when the app has just started. */
    fun receive(text: String) = viewModelScope.launch {
        val c = snapshotFlow { catalog }.filterNotNull().first()
        val ids = sharedIds(text, c.fm1)
        edit { l -> ids.fold(l) { a, id -> a.flag(id, "wish", true, now()) } }
        if (ids.size == 1) open(Screen.Detail(ids[0])) else if (ids.isNotEmpty()) { fwHubSection = FwHubSection.CATALOG; goTab(Tab.FW_HUB) }
        message = when (ids.size) { 0 -> "No firmware from the hub in that text"; 1 -> "On your wishlist"; else -> "${ids.size} firmwares on your wishlist" }
    }
    fun toggleFav(id: String) = edit { val on = !it.mark(id).fav; it.flag(id, "fav", on, now()).let { l -> if (on) l.flag(id, "skip", false, now()) else l } }
    fun toggleTried(id: String) = edit { it.flag(id, "tried", !it.mark(id).tried, now()) }
    fun skip(id: String) = edit { it.flag(id, "skip", true, now()) }
    fun unskipAll() = edit { l -> l.ids { it.skipped }.fold(l) { a, id -> a.flag(id, "skip", false, now()) } }
    fun rate(id: String, stars: Int) = edit { it.set(id, "rating", if (it.mark(id).rating == stars) "" else stars.toString(), now()).flag(id, "tried", true, now()) }
    fun note(id: String, text: String) = edit { it.set(id, "note", text.trim(), now()) }
    fun move(id: String, to: Int) = edit { it.move(id, to, now()) }
    fun dequeue(id: String) = edit { it.dequeue(id, now()) }
    /** The user's own tags for a firmware in the library; normalized in the core. */
    fun setTags(id: String, tags: List<String>) = edit { it.setTags(id, tags, now()) }
    /** Remove a firmware from the library: drop its place and tags, and delete the downloaded file when nothing else uses it. */
    fun removeFromLibrary(e: CatalogEntry) {
        edit { it.drop(e.id, now()) }
        val sha = e.sha256 ?: return
        viewModelScope.launch {
            val c = catalog ?: return@launch
            val keep = lib.referencedShas(c) + STOCK_SHA + setOfNotNull(installer.interrupted()?.sha256)
            if (sha !in keep) {
                withContext(Dispatchers.IO) { packages.delete(sha) }
                stored = stored - sha
            }
        }
    }
    fun toggleQueue(e: CatalogEntry) { if (lib.mark(e.id).queue != null) dequeue(e.id) else { edit { it.enqueue(e.id, now()) }; prefetchReadme(e); fetch(e) } }
    /** Update button in New versions: move a queued item to the newer record, then install the new file. */
    fun updateNow(u: FirmwareUpdate) {
        if (UpdateReason.QUEUE in u.reasons && u.currentId != u.entry.id) edit { it.applyQueueUpdates(listOf(u), now()) }
        install(u.entry)
    }
    fun queueWishes() { val add = lib.ids { it.wish && it.queue == null }.mapNotNull { byId[it] }.filter { it.installable }.sortedBy { it.name.lowercase() }; edit { l -> add.fold(l) { a, e -> a.enqueue(e.id, now()) } }; add.forEach(::fetch) }

    // ---- sync ----
    var syncState by mutableStateOf<String?>(null); private set
    var syncing by mutableStateOf(false); private set
    var syncOn by mutableStateOf(sync.uri != null); private set
    private var syncJob: Job? = null
    private fun syncSoon() { if (syncOn) { syncJob?.cancel(); syncJob = viewModelScope.launch { delay(2500); syncNow() } } }
    fun connectSync(u: Uri) { sync.connect(u); syncOn = true; syncNow() }
    fun disconnectSync() { sync.disconnect(); syncOn = false; syncState = null }
    fun syncNow() {
        if (!syncOn) return
        viewModelScope.launch {
            syncing = true
            withContext(Dispatchers.IO) { runCatching { sync.sync(lib) } }
                .onSuccess { r -> val m = lib.merge(r); if (m != lib) { keep(m); catalog?.let(::checkQueueUpdates) }; syncState = "Synced " + java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date()); queue.forEach(::fetch) }
                .onFailure { syncState = it.message ?: "Sync failed" }
            syncing = false
        }
    }

    // ---- backup to GitHub / a local file ----
    val backup = LibraryBackupManager(app)
    val backupState get() = backup.state
    val backupBusy get() = backup.busy
    /** A backup read from GitHub, waiting for the user to choose Merge or Replace. */
    var backupChoice by mutableStateOf<LibraryBackup?>(null); private set

    fun connectBackup(pat: String) = viewModelScope.launch {
        backup.connect(pat).onSuccess { o ->
            val remote = o.remote
            when {
                remote == null -> message = "Connected to GitHub as ${o.login}. No backup there yet: tap Back up now."
                lib.cells.isEmpty() && lib.history.isEmpty() -> { applyBackup(remote); message = "Restored your library from GitHub" }
                else -> { backupChoice = remote; message = "Connected to GitHub as ${o.login}" }
            }
        }.onFailure { message = it.message ?: "Could not connect to GitHub" }
    }
    fun dismissBackupChoice() { backupChoice = null }
    fun chooseBackupMode(mode: BackupMode) {
        backupChoice = null
        viewModelScope.launch {
            backup.restore(mode, backup.buildBackup(lib)).onSuccess { b ->
                applyBackup(b)
                message = if (mode == BackupMode.MERGE) "Merged the backup from GitHub" else "Replaced this phone with the backup from GitHub"
            }.onFailure { message = it.message ?: "Restore failed" }
        }
    }
    fun backupNow() = viewModelScope.launch {
        backup.backup(backup.buildBackup(lib)).onSuccess { b ->
            applyBackup(b)
            message = "Backed up to GitHub"
        }.onFailure { message = it.message ?: "Backup failed" }
    }
    fun restoreFromGithub() = viewModelScope.launch {
        backup.previewRemote().onSuccess { remote ->
            if (remote == null) message = "There is no backup on GitHub yet" else backupChoice = remote
        }.onFailure { message = it.message ?: "Could not read the backup from GitHub" }
    }
    fun disconnectBackup() = viewModelScope.launch {
        backup.disconnect()
        backupChoice = null
        message = "Disconnected from GitHub; the token was removed from this phone"
    }
    fun exportBackup(u: Uri) = viewModelScope.launch {
        backup.export(u, backup.buildBackup(lib)).onSuccess { message = "Backup exported" }.onFailure { message = it.message ?: "Export failed" }
    }
    fun importBackup(u: Uri) = viewModelScope.launch {
        backup.import(u).onSuccess { b -> applyBackup(backup.buildBackup(lib).merge(b)); message = "Backup imported and merged" }
            .onFailure { message = it.message ?: "That file is not an fm1-assistant backup" }
    }
    /** Keep the restored library, apply its settings and fetch missing firmware files again. */
    private fun applyBackup(b: LibraryBackup) {
        keep(b.library)
        backup.applySettings(b.settings)
        reloadSettings()
        for (e in b.library.queue.mapNotNull { byId[it] }) {
            val sha = e.sha256 ?: continue
            if (sha !in stored) fetch(e)
        }
    }
    private fun reloadSettings() {
        themeMode = runCatching { ThemeMode.valueOf((prefs.getString("theme_mode", null) ?: "dark").uppercase()) }.getOrDefault(ThemeMode.DARK)
        materialYou = prefs.getBoolean("material_you", false)
        sort = Sort.parse(prefs.getString("sort", null))
        libraryView = if (prefs.getString("library_view", null) == "covers") LibraryView.COVERS else LibraryView.LIST
        saved = runCatching { Json.decodeFromString<List<SavedFilter>>(prefs.getString("filters", "[]")!!) }.getOrDefault(emptyList())
        alerts = prefs.getBoolean("alerts", true)
        refreshState()
    }

    // ---- the account on The Firmware Hub ----
    private val hubApi = HubApi(session = prefs.getString("hub_session", null)) { prefs.edit().putString("hub_session", it).apply() }
    var hub by mutableStateOf(HubState(email = prefs.getString("hub_email", null))); private set
    private val hubLock = Mutex()
    private var hubJob: Job? = null
    private fun known(k: String) = prefs.getStringSet(k, null)?.toSet() ?: emptySet()
    private fun hubDo(work: suspend () -> Unit) = viewModelScope.launch {
        hubLock.withLock {
            hub = hub.copy(busy = true, state = null)
            runCatching { work() }.onFailure { hub = hub.copy(state = if (it is java.io.IOException) "The hub could not be reached" else it.message ?: "That did not work") }
            hub = hub.copy(busy = false)
        }
    }
    fun hubRequest(mail: String, news: Boolean) = hubDo { withContext(Dispatchers.IO) { hubApi.requestCode(mail, news) }; hub = hub.copy(codeSentTo = mail) }
    fun hubRestart() { hub = hub.copy(codeSentTo = null, state = null) }
    fun hubSignIn(code: String) = hubDo {
        val mail = hub.codeSentTo ?: return@hubDo
        val r = withContext(Dispatchers.IO) { hubApi.signIn(mail, code) }
        val u = r.user ?: error("The hub did not sign you in")
        if (hubApi.session == null) error("The hub did not start a session")
        // What an earlier account held says nothing about this one.
        prefs.edit().putString("hub_email", u.email).remove("hub_favs").remove("hub_hidden").apply()
        hub = hub.copy(email = u.email, codeSentTo = null)
        hubExchange(withContext(Dispatchers.IO) { hubApi.me() })
    }
    fun hubSignOut() = hubDo { withContext(Dispatchers.IO) { runCatching { hubApi.signOut() } }; hubForget(null) }
    private fun hubForget(why: String?) {
        hubApi.session = null
        prefs.edit().remove("hub_session").remove("hub_email").remove("hub_favs").remove("hub_hidden").apply(); hub = HubState(state = why)
    }
    private fun hubSoon() { if (hub.email != null) { hubJob?.cancel(); hubJob = viewModelScope.launch { delay(3000); hubSync() } } }
    fun hubSync() { if (hub.email != null) hubDo { hubExchange(withContext(Dispatchers.IO) { hubApi.me() }) } }
    private suspend fun hubExchange(first: HubReply) {
        val u = first.user ?: return hubForget("The hub signed you out. Sign in again to keep syncing.")
        val hidden = u.hidden.fm1Ids()
        val plan = HubPlan.favs(known("hub_favs"), lib.ids { it.fav }.toSet(), u.favs.fm1Ids())
        val after = withContext(Dispatchers.IO) {
            var l = u
            if (plan.push.isNotEmpty()) l = hubApi.addFavs(plan.push).user ?: l
            for (id in plan.drop) l = hubApi.removeFav(id).user ?: l
            l
        }
        val n = lib.fromHub(plan, hidden - known("hub_hidden"), u.ratings, now())
        if (n != lib) { keep(n); syncSoon() }
        // What the hub took is the new common ground; what it refused is not, and must not count as removed there.
        prefs.edit().putStringSet("hub_favs", after.favs.fm1Ids()).putStringSet("hub_hidden", hidden).apply()
        hub = hub.copy(ratings = after.ratings, scores = first.scores, state = "Synced " + java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date()))
    }
    fun hubRate(e: CatalogEntry, stars: Int, line: String, public: Boolean) = hubDo {
        val r = withContext(Dispatchers.IO) { hubApi.rate(e.id, stars, line, public) }
        hub = hub.copy(ratings = r.user?.ratings ?: hub.ratings, scores = r.scores.ifEmpty { hub.scores }); message = "Your rating is on the hub"
        if (stars in 1..5) {
            val old = catalogRatings[e.id]
            val votes = (old?.votes ?: 0) + 1
            val avg = if (old == null || old.votes == 0) stars.toDouble() else ((old.average * old.votes) + stars) / votes
            catalogRatings = catalogRatings + (e.id to HubScore(avg, votes))
        }
        refreshPublicRatings()
    }.invokeOnCompletion { hub.state?.let { s -> if (!s.startsWith("Synced")) message = s } }

    // ---- recordings of previews ----
    private val recDir = File(app.filesDir, "recordings")
    var recorder by mutableStateOf<Recorder?>(null); private set
    var savingRecording by mutableStateOf(false); private set
    var recordings by mutableStateOf(emptyList<Recording>()); private set
    var showRecordings by mutableStateOf(false)
    private var recorded: EmuSession? = null
    init {
        viewModelScope.launch {
            recordings = withContext(Dispatchers.IO) { recDir.listFiles { f -> f.extension == "part" }?.forEach { it.delete() }; Recording.all(recDir) }
        }
    }
    fun record(x: EmuSession, title: String, maker: String) {
        if (recorder != null || savingRecording) return
        if (app.filesDir.usableSpace < 300_000_000) { message = "Too little free space to record"; return }
        val at = java.text.SimpleDateFormat("yyyy-MM-dd HH.mm.ss", java.util.Locale.US).format(java.util.Date())
        val r = Recorder(recDir, title.replace(Regex("[^\\p{L}\\p{N} ._-]"), "").trim(' ', '.').take(60).ifEmpty { "FM-1" } + " " + at, title, maker) { error ->
            val all = Recording.all(recDir)
            viewModelScope.launch { recorder = null; recorded?.recorder = null; recorded = null; savingRecording = false; recordings = all; if (error != null) message = error else if (stack.lastOrNull() is Screen.Preview) showRecordings = true else message = "Recording saved, see My FM-1" }
        }
        recorder = r; recorded = x; x.recorder = r
    }
    fun stopRecording() {
        val r = recorder ?: return
        recorded?.recorder = null; recorded = null; recorder = null; savingRecording = true; r.finish()
    }
    fun deleteRecording(r: Recording) = viewModelScope.launch { recordings = withContext(Dispatchers.IO) { r.wav.delete(); r.video?.delete(); Recording.all(recDir) } }
    fun saveRecording(f: File, to: Uri) = viewModelScope.launch {
        val ok = withContext(Dispatchers.IO) { runCatching { app.contentResolver.openOutputStream(to, "wt")!!.use { o -> f.inputStream().use { it.copyTo(o) } } }.isSuccess }
        message = if (ok) "Saved" else "That could not be saved there"
    }

    // ---- packages on the phone ----
    var stored by mutableStateOf(emptySet<String>()); private set
    val downloads = mutableStateMapOf<String, Float>()
    var message by mutableStateOf<String?>(null)
    private val oneAtATime = Mutex()
    private val autoQueueLock = Mutex()
    private fun rescan() { viewModelScope.launch { stored = withContext(Dispatchers.IO) { packages.all().map { it.name.removeSuffix(".fwsc") }.toSet() } } }

    // ---- firmware READMEs ----
    // ---- tutor: a generated, step-by-step lesson for one firmware ----
    private val tutorStore = TutorStore(File(app.filesDir, "tutor"))
    /** Remote-first loader for the bundled x0x courses, with disk cache in filesDir/tutor. */
    private val tutorCourses = TutorCourses(
        dir = File(app.filesDir, "tutor"),
        asset = { id -> runCatching { app.assets.open("tutor/$id.json").bufferedReader().use { it.readText() } }.getOrNull() },
        log = { android.util.Log.i("FM1Tutor", it) },
    )
    init {
        // Best-effort warm-up of the three bundled lessons; offline just keeps cache/assets.
        viewModelScope.launch(Dispatchers.IO) { runCatching { tutorCourses.prefetch() } }
    }
    var tutorUrl by mutableStateOf(prefs.getString("tutor_url", "").orEmpty().ifBlank { Tutor.DEFAULT_ENDPOINT }); private set
    var tutorKey by mutableStateOf(prefs.getString("tutor_key", "").orEmpty()); private set
    var tutorModel by mutableStateOf(prefs.getString("tutor_model", "").orEmpty().ifBlank { Tutor.DEFAULT_MODEL }); private set
    /** The owner's own system prompt for the tutor agents; empty means the built-in default. */
    var tutorSystemPrompt by mutableStateOf(prefs.getString("tutor_system_prompt", "").orEmpty()); private set
    /** What the owner wants from the lesson: LIVE, PRODUCTION or OTHER (saved as `tutor_goal`). */
    var tutorGoal by mutableStateOf(TutorGoal.parse(prefs.getString("tutor_goal", null))); private set
    var tutorEntry by mutableStateOf<CatalogEntry?>(null); private set
    var tutor by mutableStateOf<TutorCourse?>(null); private set
    var tutorLoading by mutableStateOf(false); private set
    var tutorProgress by mutableStateOf<String?>(null); private set
    var tutorError by mutableStateOf<String?>(null); private set
    var tutorIndex by mutableStateOf(0); private set

    fun saveTutorSettings(url: String, key: String, model: String, systemPrompt: String = tutorSystemPrompt, goal: TutorGoal = tutorGoal) {
        tutorUrl = url.trim().ifBlank { Tutor.DEFAULT_ENDPOINT }; tutorKey = key.trim(); tutorModel = model.trim().ifBlank { Tutor.DEFAULT_MODEL }
        tutorSystemPrompt = systemPrompt.trim()
        tutorGoal = goal
        prefs.edit().putString("tutor_url", tutorUrl).putString("tutor_key", tutorKey).putString("tutor_model", tutorModel)
            .putString("tutor_system_prompt", tutorSystemPrompt).putString("tutor_goal", tutorGoal.id).apply()
    }
    fun chooseTutorGoal(goal: TutorGoal) {
        if (tutorGoal == goal) return
        tutorGoal = goal
        prefs.edit().putString("tutor_goal", goal.id).apply()
        // Switching the goal while a tutor is open swaps in the matching lesson right away,
        // then refreshes it remote-first in the background.
        tutorEntry?.let { e -> if (Tutor.supports(e)) refreshTutorCourse(e, goal) }
    }

    // ---- Tutor on a physical FM-1 (USB-MIDI) ----
    /** true: the lesson runs against a real FM-1 over USB-MIDI; false: the emulator. Saved as `tutor_physical`. */
    var tutorPhysical by mutableStateOf(prefs.getBoolean("tutor_physical", false)); private set
    /** Human status of the physical link: the connected device name or what went wrong. */
    var tutorPhysicalStatus by mutableStateOf<String?>(null); private set
    /** The open physical transport, or null while no unit is connected. */
    var tutorPhysicalTransport by mutableStateOf<Fm1Transport?>(null); private set
    var tutorPhysicalDevice by mutableStateOf<String?>(null); private set
    /** Name of the FM-1 that currently enumerates on USB-MIDI, so the UI can offer the hardware tutor right away. */
    var usbFm1Name by mutableStateOf<String?>(null); private set
    /** What the last connection detected about the unit's firmware (SR HELLO or USB name). */
    var tutorPhysicalDetected by mutableStateOf<FirmwareDetection?>(null); private set
    /** Firmware selected for the physical FM-1: x0x (notes + clock) or official LOOM-8 v0.46 (LC remote + SR text). */
    var tutorPhysicalFirmware by mutableStateOf(Tutor.firmwareOfFirmware(prefs.getString("tutor_physical_firmware", "x0x"))); private set
    private var tutorPhysicalLink: SysexLink? = null
    private var tutorPhysicalConnecting = false

    /** Picks which firmware runs on the physical FM-1; reconnects if a unit is already open. */
    fun useTutorPhysicalFirmware(firmware: Fm1Firmware) {
        if (tutorPhysicalFirmware == firmware) return
        tutorPhysicalFirmware = firmware
        prefs.edit().putString("tutor_physical_firmware", firmware.id).apply()
        if (tutorPhysical) {
            disconnectPhysicalTutor()
            connectPhysicalTutor()
        }
    }

    /** Switches Tutor between the emulator and a real FM-1; opening the physical mode connects right away. */
    fun useTutorPhysical(on: Boolean) {
        tutorPhysical = on
        prefs.edit().putBoolean("tutor_physical", on).apply()
        if (on) connectPhysicalTutor() else disconnectPhysicalTutor()
    }

    /**
     * One-tap entry to the hardware tutor: loads the bundled lesson for [e] (when given) and
     * switches Tutor to the real FM-1. If a unit is already attached the connection opens and
     * the detected firmware is applied; if not, the physical stage shows the connect button.
     */
    fun startPhysicalTutor(e: CatalogEntry? = tutorEntry) {
        if (!TUTOR_ENABLED) return
        if (e != null && Tutor.supports(e) && (tutorEntry?.id != e.id || tutor == null)) loadBundledTutor(e)
        useTutorPhysical(true)
    }

    /** Opens the USB-MIDI link to the real FM-1 and auto-detects x0x vs official LOOM-8 v0.46. */
    fun connectPhysicalTutor() {
        if (tutorPhysicalLink != null || tutorPhysicalConnecting) return
        tutorPhysicalConnecting = true
        tutorPhysicalDetected = null
        tutorPhysicalStatus = "Ищу FM-1 на USB-MIDI…"
        val saved = tutorPhysicalFirmware
        AppScope.scope.launch {
            // Await the assistant link close before opening the same USB-MIDI port.
            runCatching { assistant.disconnectNow() }
            val match: (DeviceDesc) -> Boolean = { d -> d.looksLikeFm1() && !d.isLoader && !d.name.contains("Update", true) }
            val link = runCatching { midi.open(3_000, match) }.getOrNull()
            if (link == null) {
                tutorPhysicalConnecting = false
                tutorPhysicalStatus = "FM-1 не найден: подключи его по USB, включи и нажми «Подключить»"
                return@launch
            }
            tutorPhysicalLink = link
            val name = link.desc?.name ?: "FM-1"
            tutorPhysicalDevice = name
            // Probe the real firmware before building the transport: SR HELLO identifies LOOM-8
            // (official v0.46 answers it), USB name covers "LOOM-8"/"x0x" devices, and a plain
            // "FM-1" stays ambiguous (saved choice + explicit selector in the UI).
            val detection = runCatching { Fm1FirmwareDetector.detect(link, link.desc) }.getOrNull()
            tutorPhysicalConnecting = false
            if (tutorPhysicalLink !== link) { runCatching { link.close() }; return@launch }
            val firmware = detection?.firmware ?: saved
            if (firmware != tutorPhysicalFirmware) {
                tutorPhysicalFirmware = firmware
                prefs.edit().putString("tutor_physical_firmware", firmware.id).apply()
            }
            tutorPhysicalDetected = detection
            tutorPhysicalTransport = PhysicalMidiTransport(link, firmware = firmware)
            val version = detection?.version?.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
            tutorPhysicalStatus = "Подключён: $name (${firmware.title}$version)"
            // Any SR HELLO/SAY frames the probe consumed are gone; the link is clean for the lesson.
        }
    }

    fun disconnectPhysicalTutor() {
        tutorPhysicalTransport = null
        tutorPhysicalDevice = null
        tutorPhysicalDetected = null
        runCatching { tutorPhysicalLink?.close() }
        tutorPhysicalLink = null
        tutorPhysicalStatus = if (tutorPhysical) "Не подключён" else null
    }

    /** Bundled lesson files shipped in `assets/tutor/`: x0x and LOOM-8 LIVE, PRODUCTION and tour (OTHER). */
    private fun bundledAsset(goal: TutorGoal, firmware: Fm1Firmware = Fm1Firmware.X0X): String =
        if (firmware == Fm1Firmware.LOOM8) when (goal) {
            TutorGoal.LIVE -> "tutor/loom8_live.json"
            TutorGoal.PRODUCTION -> "tutor/loom8_production.json"
            TutorGoal.OTHER -> "tutor/loom8_tour.json"
        } else when (goal) {
            TutorGoal.LIVE -> "tutor/x0x_live.json"
            TutorGoal.PRODUCTION -> "tutor/x0x_production.json"
            TutorGoal.OTHER -> "tutor/x0x_tour.json"
        }
    private val tutorBundled = HashMap<String, TutorCourse>()
    private fun firmwareFor(e: CatalogEntry?): Fm1Firmware = Tutor.firmwareOfEntry(e)

    /** Loads and sanitizes a hand-written lesson JSON from app assets; null when that goal has no bundled file. */
    fun bundledTutor(goal: TutorGoal = tutorGoal, firmware: Fm1Firmware = firmwareFor(tutorEntry)): TutorCourse? {
        val asset = bundledAsset(goal, firmware)
        tutorBundled[asset]?.let { return it }
        val text = runCatching { app.assets.open(asset).bufferedReader().use { it.readText() } }.getOrNull() ?: return null
        val course = runCatching { Tutor.sanitize(Tutor.parse(text), System.currentTimeMillis(), goal = goal.id) }
            .getOrNull()?.takeIf { it.steps.isNotEmpty() } ?: return null
        tutorBundled[asset] = course
        return course
    }

    /** The main path: open the bundled lesson for the chosen goal (x0x or LOOM-8); remote-first, no modal errors. */
    fun loadBundledTutor(e: CatalogEntry? = tutorEntry, goal: TutorGoal = tutorGoal): Boolean {
        if (e == null) return false
        if (!Tutor.supports(e)) { tutorError = Tutor.X0X_ONLY; tutor = null; return false }
        tutorEntry = e
        val firmware = firmwareFor(e)
        val course = tutorCourses.cached(TutorCourses.assetFor(goal, firmware), goal) ?: bundledTutor(goal, firmware) ?: return false
        tutor = course
        tutorIndex = 0
        tutorError = null
        // Refresh from the repository in the background; a failure keeps what is already shown.
        refreshTutorCourse(e, goal, showImmediate = false)
        return true
    }

    /**
     * Shows the cached (or bundled) course for [goal] at once, then tries the repository on a
     * background thread and swaps in the remote lesson when it validates. Network problems are
     * only logged; the screen keeps the offline course.
     */
    private fun refreshTutorCourse(e: CatalogEntry, goal: TutorGoal, showImmediate: Boolean = true) {
        val firmware = firmwareFor(e)
        val id = TutorCourses.assetFor(goal, firmware)
        if (showImmediate) {
            (tutorCourses.cached(id, goal) ?: bundledTutor(goal, firmware))?.let { tutor = it }
            tutorIndex = 0
            tutorError = null
        }
        viewModelScope.launch {
            val course = withContext(Dispatchers.IO) { tutorCourses.load(id, goal) } ?: return@launch
            if (tutorEntry?.id == e.id && tutorGoal == goal && stack.lastOrNull() == Screen.Tutor(e.id)) {
                tutor = course
                tutorIndex = tutorIndex.coerceIn(0, (course.stepCount - 1).coerceAtLeast(0))
            }
        }
    }
    fun tutorConfigured(): Boolean = (tutorUrl.startsWith("http://") || tutorUrl.startsWith("https://")) && (tutorKey.isNotBlank() || localEndpoint(tutorUrl))
    private fun localEndpoint(url: String): Boolean = runCatching { java.net.URI(url.trim()).host?.let { it == "localhost" || it == "127.0.0.1" || it == "10.0.2.2" || it.startsWith("192.168.") || it.startsWith("10.") } == true }.getOrDefault(false)

    fun openTutor(e: CatalogEntry) {
        if (!TUTOR_ENABLED) return
        tutorEntry = e
        tutorError = null
        tutorLoading = false; tutorProgress = null
        tutorIndex = 0
        // Tutor teaches x0x only: other firmwares are refused with a clear message, nothing is generated.
        if (!Tutor.supports(e)) {
            tutor = null
            tutorError = Tutor.X0X_ONLY
            open(Screen.Tutor(e.id))
            return
        }
        // Main path: the hand-written JSON for the chosen goal. Show the disk cache (or bundled
        // asset) at once, then refresh it from the repository in the background.
        val firmware = firmwareFor(e)
        val bundled = bundledTutor(tutorGoal, firmware)
        val cached = tutorCourses.cached(TutorCourses.assetFor(tutorGoal, firmware), tutorGoal) ?: bundled
            ?: tutorStore.read(e.id)?.takeIf { it.goal.isBlank() || it.goal == tutorGoal.id }
        tutor = cached
        open(Screen.Tutor(e.id))
        refreshTutorCourse(e, tutorGoal, showImmediate = false)
        if (tutorPhysical) connectPhysicalTutor()
        // The tutor shows the lesson over the running FM-1: make sure the firmware package is on the phone.
        val need = e.sha256
        if (Emulator.available && need != null && e.packageSource != null && !packages.has(need)) fetch(e)
        // AI generation is only an optional fallback for firmwares without a bundled lesson.
        if (bundled == null) {
            prepareReadme(e)
            if (cached == null && tutorConfigured() && (tutorKey.isNotBlank() || localEndpoint(tutorUrl))) generateTutor(e)
        }
    }

    fun generateTutor(e: CatalogEntry? = tutorEntry, force: Boolean = false) {
        if (e == null || tutorLoading) return
        if (!Tutor.supports(e)) { tutorError = Tutor.X0X_ONLY; return }
        // Bundled lessons are the default: unless explicitly forced, never call the AI for x0x/LOOM-8.
        if (!force && bundledTutor(tutorGoal, firmwareFor(e)) != null) {
            if (tutor?.steps?.isNotEmpty() != true) { loadBundledTutor(e); return }
            return
        }
        if (!force && tutor?.steps?.isNotEmpty() == true) return
        tutorError = null
        if (!tutorConfigured()) { tutorError = "Add an OpenAI-compatible endpoint in Settings first."; return }
        if (tutorKey.isBlank() && !localEndpoint(tutorUrl)) { tutorError = "Add the API key in Settings first."; return }
        tutorLoading = true; tutorProgress = "Reading documentation…"
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val repo = Readme.normalizeRepo(e.repo)
                    val cached = runCatching { readmeStore.read(e.repo, e.id) }.getOrNull()
                    val readme = cached ?: repo?.let { runCatching { readmeStore.fetch(it).also { text -> readmeStore.write(it, text, e.id) } }.getOrNull() }
                    val doc = (readme ?: listOfNotNull(e.what, e.cheat, e.name).joinToString("\n")).trim()
                    if (doc.isBlank()) throw IllegalStateException("No README or description was found for this firmware.")
                    tutorProgress = "Reading the manual…"
                    val links = TutorManual.links(doc, repo, 6)
                    tutorProgress = "Asking the agent for a lesson…"
                    // Koog agents: a planner reads the manual with readPage (plain HTTP) and plans sections,
                    // then each section is written by its own agent, all with the owner's system prompt.
                    TutorAgent.generate(e.name, e.author, e.version, doc, links, tutorUrl, tutorKey, tutorModel, systemPrompt = tutorSystemPrompt, goal = tutorGoal)
                }
                tutor = result
                tutorIndex = 0
                tutorStore.write(e.id, result)
            } catch (t: Throwable) {
                tutorError = t.message ?: "Could not generate the lesson"
            } finally {
                tutorLoading = false; tutorProgress = null
            }
        }
    }

    fun tutorMove(delta: Int) {
        val total = tutor?.stepCount ?: 0
        if (total <= 0) return
        tutorIndex = (tutorIndex + delta).coerceIn(0, total - 1)
    }
    fun tutorRestart() { tutorIndex = 0 }

    val readmeStore = ReadmeStore(File(app.filesDir, "readmes"))
    /** README text already on hand, keyed by [Readme.cacheKey] (normalized repo) or [Readme.entryKey]. */
    private val readmes = mutableStateMapOf<String, String>()
    /** Repositories whose README is being prefetched right now (main thread only). */
    private val readmeFetching = HashSet<String>()
    private var readmeSeq = 0
    /** Entry whose README the modal shows; null when the modal is closed. */
    var readmeEntry by mutableStateOf<CatalogEntry?>(null); private set
    var readmeText by mutableStateOf<String?>(null); private set
    var readmeLoading by mutableStateOf(false); private set
    var readmeError by mutableStateOf<String?>(null); private set

    private fun readmeKey(e: CatalogEntry): String = Readme.cacheKey(e.repo) ?: Readme.entryKey(e.id)

    /** README on hand for [e] (loaded from disk by [prepareReadme] or fetched); null when none is cached yet. */
    fun readmeFor(e: CatalogEntry): String? {
        Readme.cacheKey(e.repo)?.let { k -> readmes[k]?.let { return it } }
        return readmes[Readme.entryKey(e.id)]
    }

    /** Puts a README cached on disk into memory so Detail can offer it offline. */
    fun prepareReadme(e: CatalogEntry) {
        val key = readmeKey(e)
        if (key in readmes) return
        viewModelScope.launch {
            val text = withContext(Dispatchers.IO) { runCatching { readmeStore.read(e.repo, e.id) }.getOrNull() }
            if (text != null && key !in readmes) readmes[key] = text
        }
    }

    /**
     * Fetches the README in the background while the firmware package is downloaded, so it opens offline later.
     * Best effort: failures are silent, nothing blocks, and the package download never depends on it.
     */
    fun prefetchReadme(e: CatalogEntry) {
        val repo = Readme.normalizeRepo(e.repo) ?: return
        val key = Readme.cacheKey(repo) ?: return
        if (key in readmes || !readmeFetching.add(key)) return
        viewModelScope.launch {
            try {
                val text = withContext(Dispatchers.IO) {
                    runCatching { readmeStore.read(repo, null) }.getOrNull() ?: runCatching {
                        readmeStore.fetch(repo).also { readmeStore.write(repo, it, null) }
                    }.getOrNull()
                }
                if (text != null) readmes[key] = text
            } catch (_: Throwable) {
                // Best effort only: a missing README must never affect the firmware download.
            } finally { readmeFetching.remove(key) }
        }
    }

    /** Opens the full-screen README for [e]: cached text at once (even offline), else fetched from GitHub. */
    fun openReadme(e: CatalogEntry) {
        readmeEntry = e
        readmeError = null
        val cached = readmeFor(e)
        if (cached != null) { readmeText = cached; readmeLoading = false; return }
        readmeText = null
        startReadmeLoad(e)
    }

    /** "Try again" in the README modal. */
    fun retryReadme() { val e = readmeEntry ?: return; readmeError = null; startReadmeLoad(e) }

    fun closeReadme() {
        readmeSeq++
        readmeEntry = null; readmeText = null; readmeLoading = false; readmeError = null
    }

    private fun startReadmeLoad(e: CatalogEntry) {
        val repo = Readme.normalizeRepo(e.repo)
        if (repo == null) { readmeLoading = false; readmeError = "No GitHub repository is listed for this firmware."; return }
        val key = Readme.cacheKey(repo) ?: return
        val seq = ++readmeSeq
        readmeLoading = true
        viewModelScope.launch {
            val cached = withContext(Dispatchers.IO) { runCatching { readmeStore.read(e.repo, e.id) }.getOrNull() }
            if (seq != readmeSeq || readmeEntry?.id != e.id) {
                if (cached != null && key !in readmes) readmes[key] = cached
                return@launch
            }
            if (cached != null) { readmes[key] = cached; readmeText = cached; readmeLoading = false; return@launch }
            val r = withContext(Dispatchers.IO) {
                runCatching { readmeStore.fetch(repo).also { readmeStore.write(repo, it, e.id) } }
            }
            r.onSuccess { text ->
                readmes[key] = text
                if (seq == readmeSeq && readmeEntry?.id == e.id) { readmeText = text; readmeLoading = false; readmeError = null }
            }.onFailure { err ->
                if (seq == readmeSeq && readmeEntry?.id == e.id) {
                    readmeError = err.message ?: "Could not load the README"; readmeLoading = false
                }
            }
        }
    }

    private suspend fun downloadNow(e: CatalogEntry, quiet: Boolean = false): Boolean {
        prefetchReadme(e)
        val sha = e.sha256 ?: return false
        val src = e.packageSource ?: return false
        if (sha in stored) return true
        if (e.id !in downloads) downloads[e.id] = 0f
        val r = oneAtATime.withLock {
            withContext(Dispatchers.IO) {
                runCatching { packages.download(src, sha, e.size) { n, all ->
                    val f = n.toFloat() / (all ?: e.size ?: 1L)
                    viewModelScope.launch { if (e.id in downloads) downloads[e.id] = f }
                } }
            }
        }
        downloads.remove(e.id)
        return r.fold({ stored = stored + sha; true }, { if (!quiet) message = "${e.name}: ${it.message}"; false })
    }

    fun fetch(e: CatalogEntry, then: (() -> Unit)? = null) {
        val sha = e.sha256 ?: return; val src = e.packageSource ?: return
        if (sha in stored) { prefetchReadme(e); then?.invoke(); return }
        if (e.id in downloads) return
        downloads[e.id] = 0f
        viewModelScope.launch { if (downloadNow(e)) then?.invoke() }
    }

    /**
     * Preloaded queue items are updated in place when a newer version appears: download the new file first,
     * then move the queue position to the new record, delete the old package if nothing else uses it,
     * and tell the user once.
     */
    private fun checkQueueUpdates(c: Catalog) {
        beginCheck()
        viewModelScope.launch {
            try {
                autoQueueLock.withLock {
                    val todo = lib.updates(c).filter {
                        UpdateReason.QUEUE in it.reasons && it.currentId != it.entry.id && it.entry.id !in downloads
                    }
                    if (todo.isEmpty()) return@withLock
                    for (u in todo) {
                        queueUpdating = queueUpdating + (u.currentId to u.entry)
                        try { applyQueueUpdate(u, c) } finally { queueUpdating = queueUpdating - u.currentId }
                    }
                }
            } finally { endCheck() }
        }
        // Re-sync stored after the downloads so the UI knows what is ready offline.
        rescan()
    }

    /** Downloads the newer file if it is not on the phone yet, then moves the queue position to it. */
    private suspend fun applyQueueUpdate(u: FirmwareUpdate, c: Catalog) {
        val oldSha = u.currentSha ?: return
        val newSha = u.entry.sha256 ?: return
        if (newSha == oldSha) return
        val oldKept = oldSha in stored || withContext(Dispatchers.IO) { packages.has(oldSha) }
        if (!oldKept) return                              // not preloaded: leave it as a normal update
        if (newSha !in stored && !withContext(Dispatchers.IO) { packages.has(newSha) }) {
            if (!downloadNow(u.entry, quiet = true)) return   // keep the old one working offline
        }
        prefetchReadme(u.entry)
        val moved = lib.applyQueueUpdates(listOf(u), now())
        if (moved == lib) return
        keep(moved); syncSoon()                           // saved atomically and synced when sync is set up
        val keepShas = moved.referencedShas(c) + STOCK_SHA + setOfNotNull(installer.interrupted()?.sha256)
        if (oldSha !in keepShas) {
            withContext(Dispatchers.IO) { packages.delete(oldSha) }
            stored = stored - oldSha
        }
        val label = "${u.from ?: "?"} → ${u.entry.version ?: "?"}"
        queueUpdated = queueUpdated + (u.entry.id to label)
        autoUpdated += 1
        val key = "$oldSha>$newSha"
        val told = prefs.getStringSet("queue_auto", emptySet())?.toSet() ?: emptySet()
        if (key !in told) {
            prefs.edit().putStringSet("queue_auto", told + key).apply()
            message = "Library: ${u.entry.name} $label downloaded"
        }
    }
    val storedBytes get() = packages.all().sumOf { it.length() }
    fun clearPackages() { val keep = queue.mapNotNull { it.sha256 }.toSet() + STOCK_SHA + listOfNotNull(installer.interrupted()?.sha256); packages.all().forEach { if (it.name.removeSuffix(".fwsc") !in keep) it.delete() }; rescan() }

    // ---- the FM-1 ----
    /** true: the newer flash chip (sold since autumn 2026), false: the first one, null: not known. */
    var newChip by mutableStateOf(when (prefs.getString("chip", null)) { "new" -> true; "old" -> false; else -> null }); private set
    fun chip(v: Boolean?) { newChip = v; prefs.edit().putString("chip", when (v) { true -> "new"; false -> "old"; null -> null }).apply() }
    private val midi = MidiTransport(app)
    private val ble = BleMidiTransport(app, prefs)
    private val midiHub = MidiTransportHub(midi, ble)
    private val sim = Simulated.transport(AppScope.scope)
    /** User's choice in Settings: write custom firmware directly instead of via official V15. */
    var skipViaStock by mutableStateOf(prefs.getBoolean("skip_via_stock", false)); private set
    fun skipViaStock(on: Boolean) { skipViaStock = on; prefs.edit().putBoolean("skip_via_stock", on).apply() }
    /** m-bootloader is known to be in the boot area: set when installed or read back, cleared when stock V15 replaces it. */
    var mbootPresent by mutableStateOf(prefs.getBoolean("mboot_installed", false)); private set
    private fun markMboot(on: Boolean) {
        if (on != mbootPresent) mbootPresent = on
        prefs.edit().putBoolean("mboot_installed", on).apply()
    }
    private val host = PhoneHost(app, packages, { catalog }, { Simulated.expect(it) },
        { r -> edit { it.installed(r) }; rescan(); if (r.sha256 == STOCK_SHA) markMboot(false) },
        { skipViaStock || mbootPresent }, { mbootPresent })
    val installer = Installer(AppScope.scope, sim ?: midi, phoneJournal(app), host, { catalog }, { newChip }, ::now)
    val flow get() = host.flow

    // ---- flash backups (USB ROM mode) ----
    val backupStore = BackupStore(File(app.filesDir, "backups"))
    var backups by mutableStateOf(emptyList<BackupMeta>()); private set
    var showBackups by mutableStateOf(false)
    var romBusy by mutableStateOf(false); private set
    var romStatus by mutableStateOf<String?>(null); private set
    var romProgress by mutableStateOf<Float?>(null); private set
    private val mainHandler = Handler(Looper.getMainLooper())
    private val romManager by lazy { RomBackupManager(app, midi, backupStore) { probe } }
    private fun setRomProgress(text: String, frac: Float?) {
        mainHandler.post { if (romBusy) { romStatus = text; romProgress = frac } }
    }
    private fun unitName(): String = onUnit?.name ?: (probe as? Probe.Running)?.identity?.text ?: "FM-1 firmware"
    private fun unitProduct(): String = onUnit?.product ?: (probe as? Probe.Running)?.identity?.text ?: ""
    private suspend fun awaitUnitReturn(timeoutMs: Long = 15_000): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val midiThere = midi.devices.value.any { it.second.looksLikeFm1() && !it.second.isLoader && !it.second.name.contains("Update", true) }
            val romThere = app.getSystemService(UsbManager::class.java).deviceList.values.any(ChipDetector::supports)
            if (midiThere && !romThere) { delay(600); return true }
            delay(250)
        }
        return false
    }
    private fun romWake() = app.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "crate:rom")
    fun makeBackup() {
        if (romBusy || installer.busy) return
        disconnectScreen()
        romBusy = true; romStatus = "Preparing backup"; romProgress = null
        val name = unitName(); val product = unitProduct()
        AppScope.scope.launch {
            runCatching { assistant.disconnectNow() }
            val wake = romWake(); runCatching { wake.acquire(16 * 60_000L) }
            val result = runCatching { romManager.backup(name, product, ::setRomProgress) }
            result.onSuccess {
                backups = withContext(Dispatchers.IO) { runCatching { backupStore.list() }.getOrDefault(emptyList()) }
                romStatus = "Restarting FM-1"; romProgress = null
                val returned = awaitUnitReturn()
                message = if (returned) "Backup saved" else "Backup saved. If the FM-1 stays dark, switch it off and on."
            }.onFailure { message = it.message ?: "Backup failed" }
            runCatching { if (wake.isHeld) wake.release() }
            romBusy = false; romStatus = null; romProgress = null
            if (result.isSuccess) check()
        }
    }
    fun restoreBackup(meta: BackupMeta) {
        if (romBusy || installer.busy) return
        disconnectScreen()
        romBusy = true; romStatus = "Preparing restore"; romProgress = null
        val name = unitName(); val product = unitProduct()
        AppScope.scope.launch {
            runCatching { assistant.disconnectNow() }
            val wake = romWake(); runCatching { wake.acquire(16 * 60_000L) }
            val result = runCatching { romManager.restore(meta, name, product, ::setRomProgress) }
            result.onSuccess {
                backups = withContext(Dispatchers.IO) { runCatching { backupStore.list() }.getOrDefault(emptyList()) }
                romStatus = "Restarting FM-1"; romProgress = null
                val returned = awaitUnitReturn()
                message = if (returned) "Firmware restored and verified"
                    else "Firmware restored and verified. Switch the FM-1 off and on to return to MIDI mode."
            }.onFailure { message = it.message ?: "Restore failed" }
            runCatching { if (wake.isHeld) wake.release() }
            romBusy = false; romStatus = null; romProgress = null
            if (result.isSuccess) check()
        }
    }

    // ---- assistant: chat + FM-1 tools; endpoint/key/model only through OpenAI-compatible RouterAI ----
    /** Manager is lazy: it touches `midi` and the screen/tutor hooks only when the Assistant is first used. */
    val assistant: AssistantManager by lazy {
        AssistantManager(
            app = app,
            prefs = prefs,
            hub = midiHub,
            ble = ble,
            scope = AppScope.scope,
            onReleaseOtherLinks = { disconnectScreen(); disconnectPhysicalTutor() },
            onFirmwareChanged = { fw ->
                AppScope.scope.launch {
                    if (tutorPhysicalFirmware != fw) tutorPhysicalFirmware = fw
                }
            },
        )
    }
    private fun assistantSetting(key: String, fallbackTutor: String, default: String): String =
        prefs.getString(key, null)?.trim().orEmpty().ifBlank { prefs.getString(fallbackTutor, null)?.trim().orEmpty() }.ifBlank { default }
    var assistantUrl by mutableStateOf(assistantSetting("assistant_url", "tutor_url", Tutor.DEFAULT_ENDPOINT)); private set
    var assistantKey by mutableStateOf(prefs.getString("assistant_key", null)?.trim().orEmpty().ifBlank { prefs.getString("tutor_key", null)?.trim().orEmpty() }); private set
    var assistantModel by mutableStateOf(assistantSetting("assistant_model", "tutor_model", Tutor.DEFAULT_MODEL)); private set
    var assistantSystemPrompt by mutableStateOf(prefs.getString("assistant_system_prompt", null)?.trim().orEmpty()); private set
    /** Audio-analysis model (e.g. google/gemini-2.5-flash); empty = not configured (no Tutor fallback). */
    var assistantAudioModel by mutableStateOf(prefs.getString("assistant_audio_model", null)?.trim().orEmpty()); private set
    /** Cloud Stable Audio 3 provider for fm1_texture_generate: none | sa3cpp | fal. */
    var assistantSfxProvider by mutableStateOf(fm1.core.Sa3Defaults.normalizeProvider(prefs.getString("assistant_sfx_provider", null).orEmpty())); private set
    var assistantSfxBaseUrl by mutableStateOf(prefs.getString("assistant_sfx_base_url", null)?.trim().orEmpty()); private set
    var assistantSfxModel by mutableStateOf(prefs.getString("assistant_sfx_model", null)?.trim().orEmpty()); private set
    /** fal API key (password field in UI; stored only in prefs, never logged or echoed). */
    var assistantSfxApiKey by mutableStateOf(prefs.getString("assistant_sfx_api_key", null)?.trim().orEmpty()); private set
    var assistantSfxTimeoutSec by mutableStateOf((prefs.getInt("assistant_sfx_timeout_ms", fm1.core.Sa3Defaults.TIMEOUT_MS) / 1000).coerceIn(5, 600)); private set
    /** Saves the cloud Stable Audio 3 panel; blank base/model use provider defaults, sa3cpp needs no key. */
    fun saveAssistantSfxSettings(provider: String, baseUrl: String, model: String, apiKey: String, timeoutSec: Int) {
        val p = fm1.core.Sa3Defaults.normalizeProvider(provider)
        val b = baseUrl.trim()
        val m = model.trim()
        val k = apiKey.trim()
        val t = timeoutSec.coerceIn(5, 600)
        assistantSfxProvider = p
        assistantSfxBaseUrl = b
        assistantSfxModel = m
        assistantSfxApiKey = k
        assistantSfxTimeoutSec = t
        prefs.edit()
            .putString("assistant_sfx_provider", p)
            .putString("assistant_sfx_base_url", b)
            .putString("assistant_sfx_model", m)
            .putString("assistant_sfx_api_key", k)
            .putInt("assistant_sfx_timeout_ms", t * 1000)
            .apply()
        assistant.reloadSettings()
    }
    /** Saves the Assistant endpoint/key/model/prompt/audio model (blank clears the override and falls back to Tutor). */
    fun saveAssistantSettings(url: String, key: String, model: String, systemPrompt: String, audioModel: String = assistantAudioModel) {
        val k = key.trim()
        // Empty override fields are stored empty so loadSettings() falls back to Tutor / RouterAI defaults.
        val u = url.trim().takeIf { it.isNotBlank() && it != Tutor.DEFAULT_ENDPOINT }?.takeIf { it != prefs.getString("tutor_url", null)?.trim() }.orEmpty()
        val m = model.trim().takeIf { it.isNotBlank() && it != Tutor.DEFAULT_MODEL }?.takeIf { it != prefs.getString("tutor_model", null)?.trim() }.orEmpty()
        val am = audioModel.trim()
        assistantUrl = url.trim().ifBlank { Tutor.DEFAULT_ENDPOINT }
        assistantKey = k
        assistantModel = model.trim().ifBlank { Tutor.DEFAULT_MODEL }
        assistantSystemPrompt = systemPrompt.trim()
        assistantAudioModel = am
        prefs.edit()
            .putString("assistant_url", u)
            .putString("assistant_key", k)
            .putString("assistant_model", m)
            .putString("assistant_system_prompt", assistantSystemPrompt)
            .putString("assistant_audio_model", am)
            .apply()
        assistant.reloadSettings()
    }

    // ---- the FM-1's screen ----
    private var screenMirror: ScreenMirrorSession? = null
    private var screenCollect: Job? = null
    private var screenPending = false
    var screen by mutableStateOf(ScreenUiState()); private set

    /** Starts streaming the FM-1's display over USB-MIDI (one port user at a time). */
    fun connectScreen() {
        val cur = screenMirror
        if (cur != null) {
            val st = screen.status
            if (st == ScreenStatus.CONNECTING || st == ScreenStatus.STREAMING || st == ScreenStatus.TEXT_ONLY || screenPending) return
            disconnectScreen()
        }
        if (screenPending) return
        screenPending = true
        viewModelScope.launch {
            try {
                // Await the assistant link close before ScreenMirrorSession opens the same USB-MIDI port.
                runCatching { assistant.disconnectNow() }
                if (screenMirror != null) return@launch
                val s = ScreenMirrorSession(sim ?: midi, AppScope.scope)
                screenMirror = s
                screenCollect = viewModelScope.launch { s.state.collect { screen = it } }
                s.start()
            } finally {
                screenPending = false
            }
        }
    }

    /** Stops streaming: sends mirror-off and closes the link. Safe to call when not connected. */
    fun disconnectScreen() {
        screenCollect?.cancel(); screenCollect = null
        val s = screenMirror; screenMirror = null
        s?.stop()
        screen = screen.copy(
            status = ScreenStatus.DISCONNECTED,
            message = if (s != null) "Disconnected" else screen.message,
        )
    }

    fun resetScreen() {
        disconnectScreen()
        screen = ScreenUiState()
    }

    fun refreshScreen() { screenMirror?.refresh() }

    fun screenFrame(): IntArray? = screenMirror?.frame()

    // ---- m-flasher (m-bootloader) install / update ----
    private val bootFeed by lazy { BootloaderFeed(File(app.filesDir, "mboot-release-cache.json")) }
    var mbootTarget by mutableStateOf<BootTarget?>(null); private set
    var mbootInstalled by mutableStateOf<BootFlash.BootIdentity?>(null); private set
    var mbootChecked by mutableStateOf(false); private set
    var showMboot by mutableStateOf(false)
    var mbootPending by mutableStateOf<MbootPending?>(null); private set
    private fun refreshMbootTarget() = viewModelScope.launch {
        val t = withContext(Dispatchers.IO) { runCatching { bootFeed.load() }.getOrNull() }
        if (t != null) mbootTarget = t
    }
    fun openMboot() {
        showMboot = true; mbootPending = null
        if (mbootTarget == null) refreshMbootTarget()
    }
    fun closeMboot() { showMboot = false; mbootPending = null }
    fun cancelMbootConfirm() { mbootPending = null }

    /** Enters ROM mode, reads the installed bootloader identity, then asks to install/update or reports up to date. */
    fun checkMboot() {
        if (romBusy || installer.busy) return
        disconnectScreen()
        romBusy = true; romStatus = "Checking m-flasher version"; romProgress = null
        AppScope.scope.launch {
            runCatching { assistant.disconnectNow() }
            val wake = romWake(); runCatching { wake.acquire(16 * 60_000L) }
            val target = mbootTarget ?: withContext(Dispatchers.IO) { runCatching { bootFeed.load() }.getOrNull() }.also { if (it != null) mbootTarget = it }
            val result = runCatching { romManager.inspectBootloader(::setRomProgress) }
            val returned = if (result.isSuccess) { romStatus = "Restarting FM-1"; romProgress = null; awaitUnitReturn() } else false
            result.onSuccess { info ->
                mbootInstalled = info.installed; mbootChecked = true
                markMboot(info.installed != null)
                if (target == null) {
                    message = "Could not determine the latest m-flasher version. Check the connection and try again."
                } else {
                    val cmp = info.installed?.let { Bootloader.compareVersions(it.version, target.version) }
                    when {
                        cmp == null -> mbootPending = MbootPending(null, target)
                        cmp > 0 -> message = "m-flasher v${info.installed.shortVersion} is installed; the offered version is v${target.version} (not downgraded)."
                        cmp == 0 -> message = "m-flasher v${target.version} is already up to date."
                        else -> mbootPending = MbootPending(info.installed, target)
                    }
                }
                if (!returned && mbootPending == null) {
                    message = ((message ?: "") + " If the FM-1 stays dark, switch it off and on.").trim()
                }
            }.onFailure { message = it.message ?: "Could not check the bootloader" }
            runCatching { if (wake.isHeld) wake.release() }
            romBusy = false; romStatus = null; romProgress = null
            if (result.isSuccess) check()
        }
    }

    /** Writes the confirmed m-flasher build, saving a full backup first. */
    fun confirmMboot() {
        val pending = mbootPending ?: return
        if (romBusy || installer.busy) return
        disconnectScreen()
        mbootPending = null
        romBusy = true; romStatus = "Preparing m-flasher"; romProgress = null
        val target = pending.target
        val name = unitName(); val product = unitProduct()
        AppScope.scope.launch {
            runCatching { assistant.disconnectNow() }
            val wake = romWake(); runCatching { wake.acquire(16 * 60_000L) }
            val result = runCatching {
                val bytes = withContext(Dispatchers.IO) {
                    resolveBootBytes(target, app.assets, File(app.filesDir, "mboot-artifacts"))
                }
                setRomProgress("Writing m-flasher v${target.version}", 0f)
                romManager.writeBootloader(bytes, target.version, pending.installed, name, product, ::setRomProgress)
            }
            result.onSuccess { r ->
                backups = withContext(Dispatchers.IO) { runCatching { backupStore.list() }.getOrDefault(emptyList()) }
                mbootInstalled = r.installedAfter; mbootChecked = true
                if (r.installedAfter != null) markMboot(true)
                romStatus = "Restarting FM-1"; romProgress = null
                val returned = awaitUnitReturn()
                val v = r.installedAfter.shortVersion
                val saved = if (r.backup != null) " A backup of the previous flash was saved." else ""
                message = when {
                    r.alreadyCurrent -> "m-flasher v$v is already up to date."
                    returned -> "m-flasher v$v written and verified.$saved"
                    else -> "m-flasher v$v written and verified.$saved Switch the FM-1 off and on to return to MIDI mode."
                }
                showMboot = false
            }.onFailure { message = it.message ?: "Writing m-flasher failed" }
            runCatching { if (wake.isHeld) wake.release() }
            romBusy = false; romStatus = null; romProgress = null
            if (result.isSuccess) check()
        }
    }

    var probe by mutableStateOf<Probe?>(null); private set
    var probing by mutableStateOf(false); private set
    fun check() {
        if (probing || installer.busy) return
        probing = true
        viewModelScope.launch {
            try {
                val p = probeDevice(installer.transport); probe = p
                if (p is Probe.Running) { edit { it.reconcile(p.identity.text, catalog, now()) }; if (!installer.busy) installer.forgetInterrupted() }
                if (p is Probe.InUpdateMode) p.mboot?.let { mboot ->
                    // Quick MIDI hint; the ROM read remains authoritative when writing.
                    val known = BootFlash.BootIdentity("fm1", mboot.version)
                    mbootInstalled = known; mbootChecked = true
                    markMboot(true)
                }
            } finally { probing = false }
        }
    }
    /** What is on the unit: only if the history agrees with what the unit says (many firmwares share an identity). */
    val onUnit: InstallRecord? get() = (probe as? Probe.Running)?.let { p -> lib.current?.takeIf { Identities.matches(p.identity.text, it.product) } } ?: lib.current

    fun install(e: CatalogEntry) {
        val src = e.packageSource ?: return
        disconnectScreen()
        prefetchReadme(e)
        AppScope.scope.launch {
            // Await the assistant link close before the installer probes/opens the same USB-MIDI port.
            runCatching { assistant.disconnectNow() }
            installer.prepare(Target(e.name, e.id, e.version, e.chip, true)) { p -> withContext(Dispatchers.IO) { packages.download(src, e.sha256!!, e.size, p).readBytes() } }
        }
    }
    fun openFile(u: Uri, preview: Boolean) = viewModelScope.launch {
        withContext(Dispatchers.IO) { runCatching { packages.import(app.contentResolver.openInputStream(u)!!.use { s -> s.readBytes().also { require(it.size <= MAX_FIRMWARE_BYTES) { "too large" } } }) } }
            .onSuccess { (f, p) ->
                rescan()
                val e = catalog?.fm1?.firstOrNull { it.sha256 == p.sha256 }; val name = e?.name ?: p.product
                if (preview) open(Screen.Preview(name, p.sha256, e?.id)) else {
                    disconnectScreen()
                    runCatching { assistant.disconnectNow() }
                    installer.prepare(Target(name, e?.id, e?.version, e?.chip ?: "any", e != null)) { withContext(Dispatchers.IO) { f.readBytes() } }
                }
            }.onFailure { message = "That is not an FM-1 firmware (.fwsc)" }
    }
    fun preview(e: CatalogEntry) = fetch(e) { open(Screen.Preview(e.name, e.sha256!!, e.id)) }
    var fullSpeed by mutableStateOf(prefs.getBoolean("fullspeed", false)); private set
    fun speed(full: Boolean) { fullSpeed = full; prefs.edit().putBoolean("fullspeed", full).apply() }
    var alerts by mutableStateOf(prefs.getBoolean("alerts", true)); private set
    fun alerts(on: Boolean) { alerts = on; prefs.edit().putBoolean("alerts", on).apply() }

    // ---- where we are: tab, section and overlays; the choice is kept across starts ----
    private var tabState by mutableStateOf(
        runCatching { Tab.valueOf(prefs.getString("tab", null) ?: "") }.getOrDefault(Tab.MY_FM1)
    )
    var tab: Tab
        get() = tabState
        set(v) {
            if (tabState != v) { tabState = v }
            prefs.edit().putString("tab", v.name).apply()
        }
    private var myFm1State by mutableStateOf(
        runCatching { MyFm1Section.valueOf(prefs.getString("myfm1_section", null) ?: "") }.getOrDefault(MyFm1Section.HOME)
    )
    var myFm1Section: MyFm1Section
        get() = myFm1State
        set(v) { if (myFm1State != v) myFm1State = v; prefs.edit().putString("myfm1_section", v.name).apply() }
    private var fwHubState by mutableStateOf(
        runCatching { FwHubSection.valueOf(prefs.getString("fwhub_section", null) ?: "") }.getOrDefault(FwHubSection.CATALOG)
    )
    var fwHubSection: FwHubSection
        get() = fwHubState
        set(v) { if (fwHubState != v) fwHubState = v; prefs.edit().putString("fwhub_section", v.name).apply() }
    private var settingsState by mutableStateOf(
        runCatching { SettingsSection.valueOf(prefs.getString("settings_section", null) ?: "") }.getOrDefault(SettingsSection.LIST)
    )
    var settingsSection: SettingsSection
        get() = settingsState
        set(v) { if (settingsState != v) settingsState = v; prefs.edit().putString("settings_section", v.name).apply() }
    /** Inside My FM1 → Samples: the bank editor or the model lab (generation tools). */
    private var samplesLabState by mutableStateOf(prefs.getBoolean("samples_lab", false))
    var samplesLab: Boolean
        get() = samplesLabState
        set(v) { if (samplesLabState != v) samplesLabState = v; prefs.edit().putBoolean("samples_lab", v).apply() }
    val stack = mutableStateListOf<Screen>()
    fun open(s: Screen) { if (stack.lastOrNull() != s) stack.add(s) }
    fun back() { stack.removeLastOrNull() }
    /** Opens the Perform screen from My FM1 (or from the Assistant); Back always returns to My FM1. */
    fun openPerform() {
        stack.clear()
        tab = Tab.MY_FM1
        myFm1Section = MyFm1Section.HOME
        open(Screen.Perform)
    }
    /** Stage 8: keep the screen on in Perform (pref, default on) — persisted. */
    var performKeepScreenOn by mutableStateOf(prefs.getBoolean(fm1.core.PerformModel.KEEP_SCREEN_PREF, true)); private set
    fun updatePerformKeepScreenOn(on: Boolean) {
        performKeepScreenOn = on
        prefs.edit().putBoolean(fm1.core.PerformModel.KEEP_SCREEN_PREF, on).apply()
    }
    /** Stage 8: opt-in auto-reconnect on USB attach (default off, manual connect stays the default). */
    var autoReconnectUsb by mutableStateOf(prefs.getBoolean(fm1.core.PerformModel.AUTO_RECONNECT_USB_PREF, false)); private set
    fun updateAutoReconnectUsb(on: Boolean) {
        autoReconnectUsb = on
        prefs.edit().putBoolean(fm1.core.PerformModel.AUTO_RECONNECT_USB_PREF, on).apply()
    }
    /** Called from MainActivity on USB_DEVICE_ATTACHED; reconnects only when the user opted in. */
    fun onUsbAttached() {
        if (autoReconnectUsb) runCatching { assistant.connectDevice() }
    }
    /** Switches to a tab from anywhere (a card, a hint) and closes whatever was open over it. */
    fun goTab(t: Tab) { stack.clear(); tab = t }
    /** Opens the Assistant tab with a given section reset to its top. */
    fun openSettings(s: SettingsSection = SettingsSection.LIST) { stack.clear(); settingsSection = s; tab = Tab.SETTINGS }

    // ---- what the connected FM-1 is (firmware × transport) and what that gates ----
    var deviceCaps by mutableStateOf(DeviceMatcher.capabilities(FirmwareObservation())); private set
    private fun capsOf(d: DeviceSnapshot): DeviceCapabilities {
        val tr = when (d.transport) {
            TransportKind.BLE_MIDI.id -> DeviceTransport.BLE
            TransportKind.USB_MIDI.id -> DeviceTransport.USB
            else -> DeviceTransport.NONE
        }
        return DeviceMatcher.capabilities(
            FirmwareObservation(
                connected = d.connected,
                transport = if (d.connected) tr else DeviceTransport.NONE,
                usbName = d.name.takeIf { it.isNotBlank() },
                version = d.version.takeIf { it.isNotBlank() },
                // Only an SR answer (or USB-name LOOM clue) is treated as LOOM-8, never the saved guess.
                srAnswered = d.connected && d.isLoom8 && d.source == FirmwareDetectSource.SR.id,
                lcpAvailable = d.connected && d.isLoom8 && d.lcp,
            )
        )
    }

    // ---- appearance: dark by default, Material You optional ----
    var themeMode by mutableStateOf(
        runCatching { ThemeMode.valueOf((prefs.getString("theme_mode", null) ?: "dark").uppercase()) }.getOrDefault(ThemeMode.DARK)
    )
        private set
    fun chooseTheme(m: ThemeMode) { themeMode = m; prefs.edit().putString("theme_mode", m.name.lowercase()).apply() }
    var materialYou by mutableStateOf(prefs.getBoolean("material_you", false))
        private set
    fun toggleMaterialYou(on: Boolean) { materialYou = on; prefs.edit().putBoolean("material_you", on).apply() }

    // ---- public hub ratings and reviews (no sign-in), cached on disk and failing softly ----
    private val publicHub by lazy { HubApi(session = null) { } }
    private val ratingsCacheFile = File(app.filesDir, "hub-ratings.json")
    private val reviewsCacheDir = File(app.filesDir, "hub-reviews")
    var catalogRatings by mutableStateOf<Map<String, HubScore>>(emptyMap()); private set
    var hubReviews by mutableStateOf<Map<String, HubReviews>>(emptyMap()); private set
    private var ratingsLoading = false
    private val reviewsLoading = HashSet<String>()
    private val reviewsRequested = HashSet<String>()

    @Serializable private data class RatingsCache(val at: Long, val ratings: Map<String, List<Double>>)
    @Serializable private data class ReviewLineCache(val stars: Int, val note: String, val day: String)
    @Serializable private data class ReviewsCache(val at: Long, val dist: Map<String, Int>, val lines: List<ReviewLineCache>)

    private fun readRatingsCache(): RatingsCache? = runCatching {
        Json.decodeFromString<RatingsCache>(ratingsCacheFile.readText())
    }.getOrNull()

    private fun ratingsFrom(c: RatingsCache): Map<String, HubScore> = c.ratings.mapNotNull { (k, v) ->
        val avg = v.getOrNull(0) ?: return@mapNotNull null; val n = v.getOrNull(1)?.toInt() ?: return@mapNotNull null
        k to HubScore(avg, n)
    }.toMap()

    /** Reads /api/ratings once a day (or when [force]); on failure keeps whatever was cached. Never throws, never shows an error. */
    fun loadPublicRatings(force: Boolean = false) {
        val cached = readRatingsCache()
        if (cached != null && catalogRatings.isEmpty()) catalogRatings = ratingsFrom(cached)
        if (ratingsLoading) return
        if (!force && cached != null && now() - cached.at < 24L * 3600_000L) return
        ratingsLoading = true
        viewModelScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { publicHub.allRatings() }.getOrNull() }
            if (r != null && r.isNotEmpty()) {
                catalogRatings = r
                val c = RatingsCache(now(), r.mapValues { listOf(it.value.average, it.value.votes.toDouble()) })
                withContext(Dispatchers.IO) { runCatching { ratingsCacheFile.writeText(Json.encodeToString(c)) } }
            }
            ratingsLoading = false
        }
    }

    private fun reviewCacheFile(id: String) = File(reviewsCacheDir, id.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80) + ".json")

    /** Public reviews of [id]: memory, then disk cache; refreshes in the background when missing or older than a week. */
    fun loadHubReviews(id: String) {
        if (hubReviews[id] != null || id in reviewsLoading) return
        reviewsLoading += id
        viewModelScope.launch {
            val out = withContext(Dispatchers.IO) {
                val cached = runCatching { Json.decodeFromString<ReviewsCache>(reviewCacheFile(id).readText()) }.getOrNull()
                if (cached != null && (hubReviews[id] == null) && now() - cached.at < 7L * 24 * 3600_000L) {
                    HubReviews(
                        cached.dist.mapNotNull { (k, v) -> k.toIntOrNull()?.let { it to v } }.toMap(),
                        cached.lines.map { HubReview(it.stars, it.note, it.day) },
                    )
                } else {
                    val fresh = runCatching { publicHub.reviews(id) }.getOrNull()
                    if (fresh != null) {
                        val c = ReviewsCache(now(), fresh.distribution.mapKeys { it.key.toString() }, fresh.lines.map { ReviewLineCache(it.stars, it.note, it.day) })
                        runCatching { reviewsCacheDir.mkdirs(); reviewCacheFile(id).writeText(Json.encodeToString(c)) }
                        fresh
                    } else cached?.let { c ->
                        HubReviews(c.dist.mapNotNull { (k, v) -> k.toIntOrNull()?.let { it to v } }.toMap(), c.lines.map { HubReview(it.stars, it.note, it.day) })
                    }
                }
            }
            if (out != null) hubReviews = hubReviews + (id to out)
            reviewsLoading -= id
        }
    }
    /** After the user sends their own rating: ask the hub again for the new average. */
    fun refreshPublicRatings() = loadPublicRatings(force = true)

    // ---- locally picked .fwsc attached to records the hub cannot download (linkOnly / externalInstall / no pkg) ----
    private val localFwStore = LocalFirmwareStore(File(app.filesDir, "local-fw"))
    var localFirmware by mutableStateOf(emptyMap<String, LocalFirmwareFile>()); private set
    fun localFile(id: String?): LocalFirmwareFile? = id?.let { localFirmware[it] }
    fun attachLocalFile(id: String, uri: Uri, fileName: String? = null, ) {
        viewModelScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching {
                val name = fileName ?: runCatching {
                    app.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                        if (c.moveToFirst()) c.getString(0) else null
                    }
                }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "firmware.fwsc"
                val bytes = app.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error("Не удалось открыть файл")
                localFwStore.attach(id, name, bytes, now())
            } }
            r.onSuccess { f -> localFirmware = localFwStore.all(); message = "Файл «${f.fileName}» прикреплён к прошивке" }
                .onFailure { message = it.message ?: "Не удалось прикрепить файл" }
        }
    }
    fun detachLocalFile(id: String) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { localFwStore.detach(id) } }
            localFirmware = localFwStore.all()
            message = "Файл убран"
        }
    }
    /** Installs the attached local file through the usual install flow (journal, preflight, progress). */
    fun installLocal(e: CatalogEntry): Boolean {
        val f = localFwStore.file(e.id) ?: return false
        disconnectScreen()
        AppScope.scope.launch {
            runCatching { assistant.disconnectNow() }
            installer.prepare(Target(e.name, e.id, e.version, e.chip, true)) { withContext(Dispatchers.IO) { f.readBytes() } }
        }
        return true
    }
    fun previewLocal(e: CatalogEntry) {
        val f = localFwStore.file(e.id) ?: return
        AppScope.scope.launch {
            val sha = withContext(Dispatchers.IO) { sha256Hex(f.readBytes()) }
            open(Screen.Preview(e.name, sha, e.id))
        }
    }

    init {
        loadCatalog(); rescan(); syncNow(); hubSync(); refreshMbootTarget()
        localFirmware = runCatching { localFwStore.all() }.getOrDefault(emptyMap())
        loadPublicRatings()
        viewModelScope.launch { assistant.device.collect { d -> deviceCaps = capsOf(d) } }
        viewModelScope.launch { backups = withContext(Dispatchers.IO) { runCatching { backupStore.list() }.getOrDefault(emptyList()) } }
        viewModelScope.launch { midi.devices.collect { l ->
            usbFm1Name = l.map { it.second }.firstOrNull { it.looksLikeFm1() && !it.isLoader && !it.name.contains("Update", true) }?.name
        } }
        viewModelScope.launch { midi.devices.map { l -> l.map { it.second }.filter { it.looksLikeFm1() }.map { it.id } }.distinctUntilChanged().collect { ids ->
            if (flow is Flow.Running || sim != null) return@collect
            if (ids.isEmpty()) probe = null else { delay(700); check() }
        } }
        if (sim != null) viewModelScope.launch { delay(1500); check() }
    }

    override fun onCleared() {
        runCatching { assistant.close() }
        super.onCleared()
    }
}
