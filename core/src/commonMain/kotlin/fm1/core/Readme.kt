package fm1.core

/**
 * Where a firmware's README lives on GitHub, and how it is named in the cache.
 * A README is read from the repository's default branch (`HEAD`), so it never goes stale on a release tag.
 */
object Readme {
    /** Candidate file names in a repository, most common first (GitHub serves paths case-sensitively). */
    val FILE_NAMES: List<String> = listOf("README.md", "readme.md", "README.markdown", "README.MD", "README.txt")

    private val repoName = Regex("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$")

    /** `owner/name` from whatever the catalog carries (a bare repo, a URL, a `.git` suffix); null when it is not a repository. */
    fun normalizeRepo(repo: String?): String? {
        val r = (repo ?: "").trim()
            .removePrefix("https://github.com/").removePrefix("http://github.com/")
            .removePrefix("github.com/").trimEnd('/').removeSuffix(".git").trim()
        if (!repoName.matches(r) || r.split('/').any { it == "." || it == ".." }) return null
        return r
    }

    /** Raw README links to try, in order. Empty when [repo] is not a GitHub repository. */
    fun urlCandidates(repo: String?): List<String> {
        val r = normalizeRepo(repo) ?: return emptyList()
        return FILE_NAMES.map { "https://raw.githubusercontent.com/$r/HEAD/$it" }
    }

    /** The repository's page on GitHub, for "Open on GitHub". Null without a repository. */
    fun pageUrl(repo: String?): String? = normalizeRepo(repo)?.let { "https://github.com/$it" }

    /** Cache key of a repository: normalized, lower case (GitHub names are case-insensitive). */
    fun cacheKey(repo: String?): String? = normalizeRepo(repo)?.lowercase()

    /** Cache key used when a record has no repository: its entry id, made safe for a file name. */
    fun entryKey(id: String): String {
        val safe = id.lowercase().map { c -> if (c.isLetterOrDigit() || c == '-' || c == '_') c else '_' }.joinToString("")
        return "entry-$safe"
    }

    /** An absolute link for a markdown link: http(s)/mailto as written, a relative path to the repo's page, `#anchor` to the repo. */
    fun resolveLink(repo: String?, url: String): String? {
        val u = url.trim()
        if (u.isEmpty()) return null
        if (u.startsWith("http://", true) || u.startsWith("https://", true) || u.startsWith("mailto:", true)) return u
        val page = pageUrl(repo) ?: return null
        if (u.startsWith("#")) return page
        return page + "/blob/HEAD/" + u.removePrefix("./").removePrefix("/")
    }

    /** An absolute image link: http(s) as written, a relative path from the repository's raw files. */
    fun resolveImage(repo: String?, url: String): String? {
        val u = url.trim()
        if (u.isEmpty()) return null
        if (u.startsWith("http://", true) || u.startsWith("https://", true)) return u
        val r = normalizeRepo(repo) ?: return null
        return "https://raw.githubusercontent.com/$r/HEAD/" + u.removePrefix("./").removePrefix("/")
    }
}