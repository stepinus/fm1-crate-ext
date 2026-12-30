package com.toonvank.crate

import fm1.core.Http
import fm1.core.Readme
import java.io.File

/**
 * Firmware READMEs from makers' GitHub repositories, cached on the phone under
 * `filesDir/readmes/<key>.md` so they open offline once fetched or prefetched.
 * Keys come from the repository (normalized, lower case), falling back to the catalog entry id.
 */
class ReadmeStore(private val dir: File) {
    init { dir.mkdirs() }

    private fun fileFor(key: String): File =
        File(dir, key.replace(Regex("[^A-Za-z0-9._-]"), "_") + ".md")

    private fun keys(repo: String?, entryId: String?): List<String> = buildList {
        Readme.cacheKey(repo)?.let { add(it) }
        entryId?.let { add(Readme.entryKey(it)) }
    }

    /** The cached README for [repo], else one kept under [entryId]. Null when nothing is cached. */
    fun read(repo: String?, entryId: String? = null): String? {
        for (k in keys(repo, entryId)) {
            val f = fileFor(k)
            if (!f.exists()) continue
            val text = runCatching { f.readText() }.getOrNull()
            if (!text.isNullOrBlank()) return text
        }
        return null
    }

    /** Saves [text] under the repository's key, or under [entryId] when there is no repository. */
    fun write(repo: String?, text: String, entryId: String? = null): Boolean {
        val key = Readme.cacheKey(repo) ?: entryId?.let(Readme::entryKey) ?: return false
        return runCatching {
            dir.mkdirs()
            val f = fileFor(key)
            val tmp = File(dir, f.name + ".tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(f)) { f.writeText(text); tmp.delete() }
            true
        }.getOrDefault(false)
    }

    /**
     * Fetches the README from GitHub, trying the usual file names in order and returning the first
     * that answers. Blocking: call off the UI thread. Capped at [MAX_BYTES] and decoded as UTF-8.
     * Throws with a readable message when the repository has no README or GitHub cannot be reached.
     */
    fun fetch(repo: String): String {
        val r = Readme.normalizeRepo(repo) ?: error("Not a GitHub repository: $repo")
        val errors = ArrayList<String>()
        for (url in Readme.urlCandidates(r)) {
            try {
                // Long READMEs are read up to the cap; a cut at a multi-byte character leaves a replacement char to drop.
                val text = Http.getText(url, MAX_BYTES)
                if (text.isNotBlank()) return text.trimEnd('\uFFFD').trimEnd()
            } catch (e: Exception) {
                errors += e.message ?: e::class.simpleName ?: "failed"
            }
        }
        val missing = errors.isNotEmpty() && errors.all { it.contains("404") }
        val limited = errors.any { it.contains("HTTP 403") || it.contains("HTTP 429") }
        throw IllegalStateException(
            when {
                missing -> "No README on GitHub for $r"
                limited -> "GitHub is limiting requests. Try again a little later."
                errors.isEmpty() -> "No README on GitHub for $r"
                else -> "Could not load the README from GitHub (${errors.last()})"
            }
        )
    }

    companion object {
        /** Largest README read from GitHub. */
        const val MAX_BYTES = 300_000L
    }
}