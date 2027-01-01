package fm1.core

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

data class GistFile(val name: String, val content: String?, val truncated: Boolean, val rawUrl: String?, val size: Long?)
data class GistInfo(val id: String, val description: String?, val files: Map<String, GistFile>, val htmlUrl: String?)

/** The result of pushing a backup: the gist used and what both sides hold now. */
data class GistPushResult(val id: String, val backup: LibraryBackup, val created: Boolean)

class GistException(message: String, val status: Int = 0) : Exception(message)

/**
 * The tiny part of GitHub's Gist REST v3 API this app needs: who the token belongs to, finding our
 * backup gist, reading it, and creating or updating it. One gist per account, found by description.
 */
class GitHubGist(private val ask: GistAsk = GistHttp().asGistAsk(), private val pageSize: Int = 100, private val maxPages: Int = 20) {
    private val json = Json { ignoreUnknownKeys = true }

    /** The login the token belongs to; throws [GistException] on a bad token. */
    suspend fun user(token: String): String {
        val a = ask.ask("GET", "/user", null, token)
        if (a.status != 200) fail(a.status, a.text, "Signing in to GitHub", token)
        val login = runCatching { json.parseToJsonElement(a.text).jsonObject["login"]?.jsonPrimitiveOrNull?.contentOrNull }.getOrNull()
        return login?.takeIf { it.isNotBlank() } ?: throw GistException("GitHub did not say who this token belongs to")
    }

    /** Pages through the account's gists for one whose description says Crate library backup. */
    suspend fun findBackup(token: String): GistInfo? {
        var page = 1
        while (page <= maxPages) {
            val a = ask.ask("GET", "/gists?per_page=$pageSize&page=$page", null, token)
            if (a.status != 200) fail(a.status, a.text, "Looking for your backup on GitHub", token)
            val list = runCatching { json.parseToJsonElement(a.text).jsonArray }.getOrElse { throw GistException("GitHub's gist list could not be read") }
            for (el in list) {
                val info = runCatching { parseGist(el.jsonObject) }.getOrNull() ?: continue
                if (info.description == DESCRIPTION && info.files.containsKey(FILE_NAME)) return info
            }
            if (list.size < pageSize) break
            page++
        }
        return null
    }

    /** Reads the backup file out of the gist. Throws when it is missing, unreadable, truncated or not a Crate backup. */
    suspend fun pullBackup(token: String, gistId: String): LibraryBackup {
        val gist = getGist(token, gistId)
        val file = gist.files[FILE_NAME] ?: throw GistException("The gist has no $FILE_NAME any more", 404)
        val content = fetchFile(token, file)
        return runCatching { LibraryBackup.fromJson(content) }
            .getOrElse { e -> throw GistException("The backup on GitHub could not be read: ${e.message ?: "not an fm1-assistant backup"}") }
    }

    /** Fetches the gist if known, or searches for it. Null when the account has no backup yet. */
    suspend fun latestBackup(token: String, gistId: String? = null): Pair<String?, LibraryBackup?> {
        val id = gistId?.takeIf { it.isNotBlank() } ?: findBackup(token)?.id
        if (id == null) return null to null
        return id to pullBackup(token, id)
    }

    /**
     * Merge-before-write: reads what is on GitHub, merges the local backup into it (newest cell wins),
     * and only then creates or patches the gist. Nothing on the server is replaced blindly.
     */
    suspend fun push(token: String, local: LibraryBackup, gistId: String? = null): GistPushResult {
        var id = gistId?.takeIf { it.isNotBlank() }
        var remote: LibraryBackup? = null
        if (id != null) {
            remote = runCatching { pullBackup(token, id!!) }.getOrElse { e ->
                if (e is GistException && e.status == 404) { id = null; null } else throw e
            }
        }
        if (id == null) {
            val found = findBackup(token)
            id = found?.id
            if (id != null) remote = pullBackup(token, id)
        }
        val merged = remote?.merge(local) ?: local
        val payload = payload(merged)
        val a = if (id == null) ask.ask("POST", "/gists", payload, token)
        else ask.ask("PATCH", "/gists/$id", payload, token)
        if (a.status != 200 && a.status != 201) fail(a.status, a.text, if (id == null) "Creating your backup on GitHub" else "Saving your backup on GitHub", token)
        val savedId = runCatching { json.parseToJsonElement(a.text).jsonObject["id"]?.jsonPrimitiveOrNull?.contentOrNull }.getOrNull()
            ?: id ?: throw GistException("GitHub did not return the new gist")
        return GistPushResult(savedId, merged, created = id == null)
    }

    /** Restores GitHub's backup, either merged with [local] or replacing it. */
    suspend fun restore(token: String, gistId: String, local: LibraryBackup, overwrite: Boolean): LibraryBackup {
        val remote = pullBackup(token, gistId)
        return if (overwrite) remote else local.merge(remote)
    }

    private suspend fun getGist(token: String, gistId: String): GistInfo {
        val a = ask.ask("GET", "/gists/$gistId", null, token)
        if (a.status != 200) fail(a.status, a.text, "Reading your backup on GitHub", token)
        val obj = runCatching { json.parseToJsonElement(a.text).jsonObject }.getOrElse { throw GistException("GitHub's answer could not be read") }
        return parseGist(obj)
    }

    private suspend fun fetchFile(token: String, file: GistFile): String {
        if (!file.truncated && file.content != null) return file.content
        val raw = file.rawUrl ?: throw GistException("The backup file is truncated and cannot be read safely; back up again from the device that wrote it")
        val a = ask.ask("GET", raw, null, token)
        if (a.status != 200) fail(a.status, a.text, "Reading the full backup file", token)
        if (a.text.isBlank()) throw GistException("The backup file on GitHub is truncated or empty")
        return a.text
    }

    private fun parseGist(obj: JsonObject): GistInfo {
        val id = obj["id"]?.jsonPrimitiveOrNull?.contentOrNull ?: ""
        val desc = obj["description"]?.jsonPrimitiveOrNull?.contentOrNull
        val html = obj["html_url"]?.jsonPrimitiveOrNull?.contentOrNull
        val filesObj = obj["files"] as? JsonObject ?: JsonObject(emptyMap())
        val files = LinkedHashMap<String, GistFile>()
        for ((k, v) in filesObj) {
            val f = v as? JsonObject ?: continue
            val name = f["filename"]?.jsonPrimitiveOrNull?.contentOrNull ?: k
            val content = f["content"]?.jsonPrimitiveOrNull?.contentOrNull
            val truncated = f["truncated"]?.jsonPrimitiveOrNull?.booleanOrNull ?: false
            val raw = f["raw_url"]?.jsonPrimitiveOrNull?.contentOrNull
            val size = f["size"]?.jsonPrimitiveOrNull?.contentOrNull?.toLongOrNull()
            files[name] = GistFile(name, content, truncated, raw, size)
        }
        return GistInfo(id, desc, files, html)
    }

    private fun payload(backup: LibraryBackup): String = buildJsonObject {
        put("description", DESCRIPTION)
        put("public", false)
        putJsonObject("files") {
            putJsonObject(FILE_NAME) { put("content", backup.toJson()) }
        }
    }.toString()

    private fun fail(status: Int, text: String, what: String, token: String): Nothing {
        val serverLine = runCatching {
            json.parseToJsonElement(text).jsonObject["message"]?.jsonPrimitiveOrNull?.contentOrNull
        }.getOrNull()?.take(200)
        val safe = listOf(serverLine, text.take(200)).firstOrNull { !it.isNullOrBlank() && !it.contains(token) }
        val advice = when (status) {
            401 -> "GitHub did not accept the token (401). Check that it is still valid and has the gist scope."
            403 -> "GitHub refused the request (403). Check the token's gist scope or the rate limit."
            404 -> "$what: not found on GitHub (404)."
            else -> "$what failed (HTTP $status)."
        }
        val detail = safe?.takeIf { it.isNotBlank() }?.let { " $it" } ?: ""
        throw GistException((advice + detail).replace(token, "***"), status)
    }

    private val kotlinx.serialization.json.JsonElement.jsonPrimitiveOrNull: JsonPrimitive? get() = this as? JsonPrimitive

    companion object {
        const val DESCRIPTION = "fm1-assistant library backup"
        const val FILE_NAME = "fm1-crate-backup.json"
    }
}