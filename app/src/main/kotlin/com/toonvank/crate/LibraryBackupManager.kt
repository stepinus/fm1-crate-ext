package com.toonvank.crate

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import fm1.core.Cell
import fm1.core.GistException
import fm1.core.GitHubGist
import fm1.core.Library
import fm1.core.LibraryBackup
import fm1.core.buildLibraryBackup
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class BackupMode { MERGE, REPLACE }

sealed interface BackupState {
    data object Disconnected : BackupState
    data class Connected(val login: String, val gistId: String?, val lastBackupAt: Long? = null, val lastError: String? = null) : BackupState
}

/** What a connect found: who the token belongs to, the gist (if any) and the backup read from it. */
data class ConnectOutcome(val login: String, val gistId: String?, val remote: LibraryBackup?)

/**
 * The GitHub Gist side of the library: connect with a PAT, back up (merge-before-write), restore
 * (merge or replace), and export/import the same file locally through SAF. One job runs at a time.
 * Passwords and errors are soft: the token lives in [TokenVault] and is never put in a message.
 */
class LibraryBackupManager(private val c: Context, private val vault: TokenVault = TokenVault(c)) {
    private val prefs = c.prefs()
    private val gist = GitHubGist()
    private val lock = Mutex()

    var state by mutableStateOf<BackupState>(initial())
        private set
    var busy by mutableStateOf(false)
        private set
    var lastError by mutableStateOf<String?>(null)
        private set

    private fun initial(): BackupState {
        if (!vault.hasToken()) return BackupState.Disconnected
        val login = prefs.getString(KEY_LOGIN, null) ?: return BackupState.Disconnected
        return BackupState.Connected(login, prefs.getString(KEY_GIST, null), prefs.getLong(KEY_LAST, 0).takeIf { it > 0 })
    }

    private fun login(): String = (state as? BackupState.Connected)?.login ?: prefs.getString(KEY_LOGIN, null) ?: "GitHub"
    private fun gistId(): String? = (state as? BackupState.Connected)?.gistId ?: prefs.getString(KEY_GIST, null)

    private suspend fun <T> one(block: suspend () -> T): Result<T> {
        if (!lock.tryLock()) return Result.failure(IllegalStateException("A backup job is already running"))
        busy = true
        return try {
            Result.success(block())
        } catch (t: Throwable) {
            val msg = t.message ?: "GitHub backup failed"
            lastError = msg
            val s = state
            if (s is BackupState.Connected) state = s.copy(lastError = msg)
            Result.failure(t)
        } finally {
            busy = false
            lock.unlock()
        }
    }

    /** Checks the token (GET /user), finds the gist and reads its backup, then keeps the token encrypted. */
    suspend fun connect(pat: String): Result<ConnectOutcome> = one {
        val token = pat.trim()
        require(token.isNotEmpty()) { "Paste a GitHub token first" }
        val who = gist.user(token)
        val found = gist.findBackup(token)
        val remote = found?.let { gist.pullBackup(token, it.id) }
        vault.save(token)
        prefs.edit().putString(KEY_LOGIN, who).putString(KEY_GIST, found?.id ?: "").apply()
        if (found == null) prefs.edit().remove(KEY_GIST).apply()
        val last = prefs.getLong(KEY_LAST, 0).takeIf { it > 0 }
        state = BackupState.Connected(who, found?.id, last)
        lastError = null
        ConnectOutcome(who, found?.id, remote)
    }

    /** Builds nothing itself: the caller passes the local backup; the remote is read and merged first. */
    suspend fun backup(local: LibraryBackup): Result<LibraryBackup> = one {
        val token = token()
        val r = gist.push(token, local, gistId())
        val now = System.currentTimeMillis()
        prefs.edit().putString(KEY_GIST, r.id).putLong(KEY_LAST, now).putString(KEY_LOGIN, login()).apply()
        state = BackupState.Connected(login(), r.id, now)
        lastError = null
        r.backup
    }

    suspend fun restore(mode: BackupMode, local: LibraryBackup): Result<LibraryBackup> = one {
        val token = token()
        val id = gistId() ?: gist.findBackup(token)?.id ?: error("There is no backup on GitHub yet")
        val remote = gist.pullBackup(token, id)
        val merged = when (mode) {
            BackupMode.MERGE -> local.merge(remote)
            BackupMode.REPLACE -> remote
        }
        prefs.edit().putString(KEY_GIST, id).apply()
        state = BackupState.Connected(login(), id, prefs.getLong(KEY_LAST, 0).takeIf { it > 0 })
        lastError = null
        merged
    }

    /** Reads the remote backup without changing anything, for the Merge/Replace dialog. */
    suspend fun previewRemote(): Result<LibraryBackup?> = one {
        val token = token()
        val id = gistId() ?: gist.findBackup(token)?.id ?: return@one null
        gist.pullBackup(token, id)
    }

    suspend fun disconnect(): Result<Unit> = one {
        vault.clear()
        prefs.edit().remove(KEY_LOGIN).remove(KEY_GIST).remove(KEY_LAST).apply()
        state = BackupState.Disconnected
        lastError = null
    }

    private fun token(): String = vault.load() ?: error("Connect to GitHub first")

    // ---- local file export/import through the system picker ----
    suspend fun export(uri: Uri, backup: LibraryBackup): Result<Unit> = one {
        val text = backup.toJson()
        (c.contentResolver.openOutputStream(uri, "wt") ?: error("That file cannot be written")).use {
            it.write(text.toByteArray(Charsets.UTF_8))
        }
    }

    suspend fun import(uri: Uri): Result<LibraryBackup> = one {
        val text = (c.contentResolver.openInputStream(uri) ?: error("That file cannot be opened")).use {
            it.readBytes().toString(Charsets.UTF_8)
        }
        LibraryBackup.fromJson(text)
    }

    // ---- the settings worth carrying between phones ----
    fun buildBackup(lib: Library, now: Long = System.currentTimeMillis()): LibraryBackup {
        val stored = prefs.getLong(KEY_CREATED, 0)
        val created = if (stored > 0) stored else now.also { prefs.edit().putLong(KEY_CREATED, it).apply() }
        return buildLibraryBackup(lib, snapshotSettings(now), device(), now, created)
    }

    fun snapshotSettings(now: Long): Map<String, Cell> {
        val out = LinkedHashMap<String, Cell>()
        for (k in WHITELIST) {
            val v = readSetting(k) ?: continue
            val prevValue = prefs.getString("backup_val_$k", null)
            val prevAt = prefs.getLong("backup_at_$k", 0)
            val cell = if (v == prevValue && prevAt > 0) Cell(v, prevAt) else {
                prefs.edit().putString("backup_val_$k", v).putLong("backup_at_$k", now).apply()
                Cell(v, now)
            }
            out[k] = cell
        }
        return out
    }

    /** Writes the merged settings back into the crate preferences; the caller re-reads them for Compose. */
    fun applySettings(settings: Map<String, Cell>) {
        for ((k, cell) in settings) {
            if (k !in WHITELIST) continue
            writeSetting(k, cell.v)
            prefs.edit().putString("backup_val_$k", cell.v).putLong("backup_at_$k", cell.at).apply()
        }
    }

    private fun device(): String = listOf(Build.MANUFACTURER, Build.MODEL).filter { !it.isNullOrBlank() }.joinToString(" ").take(80)

    private fun readSetting(k: String): String? {
        if (!prefs.contains(k)) return null
        return when (k) {
            "alerts" -> prefs.getBoolean(k, true).toString()
            "sources_repos", "sources_off" -> (prefs.getStringSet(k, emptySet()) ?: emptySet()).sorted().joinToString("\n")
            else -> prefs.getString(k, null)
        }
    }

    private fun writeSetting(k: String, v: String) {
        val e = prefs.edit()
        when (k) {
            "alerts" -> e.putBoolean(k, v == "true")
            "sources_repos", "sources_off" -> e.putStringSet(k, v.split('\n').filter { it.isNotBlank() }.toSet())
            else -> e.putString(k, v)
        }
        e.apply()
    }

    companion object {
        const val WHITELIST_KEYS = "sort,library_view,filters,sources_repos,sources_off,alerts"
        val WHITELIST = listOf("sort", "library_view", "filters", "sources_repos", "sources_off", "alerts")
        private const val KEY_LOGIN = "backup_login"
        private const val KEY_GIST = "backup_gist"
        private const val KEY_LAST = "backup_last"
        private const val KEY_CREATED = "backup_created_at"
    }
}