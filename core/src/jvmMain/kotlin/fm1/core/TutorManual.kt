package fm1.core

import java.net.URI

/**
 * Collects documentation linked from a README (bounded, best effort).
 *
 * Firmwares often keep their manual on a separate site with several pages: the README links the
 * site's landing page (as a markdown link, an `<https://...>` autolink or a bare URL) and the
 * manual sits one or two links deeper. We start from the README links, prefer the ones that look
 * like documentation, turn the HTML into readable text, and follow doc-like same-site links
 * breadth first up to [maxPages], so a multi-page manual is read as one document.
 */
object TutorManual {
    private val mdLink = Regex("\\[[^\\]]*\\]\\((https?://[^)\\s]+)\\)")
    private val htmlLink = Regex("(?i)<a\\s+[^>]*href\\s*=\\s*[\"']([^\"']+)[\"']")
    private val autoLink = Regex("(?i)<(https?://[^>\\s]+)>")
    private val bareLink = Regex("(?i)https?://[^\\s<>\"'`()\\[\\]]+")
    private val skip = listOf(
        "youtube.com", "youtu.be", "twitter.com", "x.com", "instagram.com",
        "discord.gg", "discord.com", "patreon.com", "ko-fi.com", "buymeacoffee.com",
        "github.com/sponsors",
        // Local addresses in README code samples (`python3 -m http.server 8765`).
        "localhost", "0.0.0.0",
        // Tracker pages are not documentation, even in the firmware's own repository.
        "/issues", "/pull/", "/pulls", "/discussions", "/actions", "/stargazers", "/forks", "/compare"
    )
    private val skipExt = listOf(
        ".png", ".jpg", ".jpeg", ".gif", ".webp", ".svg", ".ico", ".css", ".js", ".pdf",
        ".zip", ".rar", ".7z", ".tar", ".gz", ".bin", ".fw", ".syx",
        ".mp3", ".wav", ".mp4", ".webm", ".mov", ".json", ".xml", ".csv"
    )

    /** Score of anything that does not look like documentation. */
    private const val DOC_LIKE = 5

    /** A page this long is a manual of its own, not a table of contents that needs its subpages. */
    private const val SUBSTANTIAL = 4000

    /** Enough HTML for the largest manuals seen (Elixir's manual page is about 410 KB before stripping). */
    private const val MAX_HTML = 600_000L

    private fun clean(url: String): String = url.trim().trimEnd('.', ',', ';', ')', ']', '"', '\'')

    /** Links in the firmware's own repository (docs, manuals, raw files) are worth reading, not filtered. */
    private fun allowed(url: String, repo: String?): Boolean {
        val low = url.lowercase()
        if (!low.startsWith("https://") && !low.startsWith("http://")) return false
        if (skip.any { it in low }) return false
        if (skipExt.any { low.substringBefore('?').substringBefore('#').endsWith(it) }) return false
        return true
    }

    /** Every absolute link in a text, in reading order: markdown, `<a href>`, `<url>` autolinks and bare URLs. */
    private fun rawLinks(text: String): List<String> {
        val hits = ArrayList<Pair<Int, String>>()
        mdLink.findAll(text).forEach { hits += it.range.first to it.groupValues[1] }
        htmlLink.findAll(text).forEach { hits += it.range.first to it.groupValues[1] }
        autoLink.findAll(text).forEach { hits += it.range.first to it.groupValues[1] }
        bareLink.findAll(text).forEach { hits += it.range.first to it.value }
        return hits.sortedBy { it.first }.map { clean(it.second) }.filter { it.isNotBlank() }.distinct()
    }

    private fun hostKey(url: String): String? = runCatching {
        URI(url).host?.lowercase()?.removePrefix("www.")
    }.getOrNull()

    private fun pathOf(url: String): String = runCatching { URI(url).path }.getOrNull()?.lowercase().orEmpty()

    /** Lower is more likely to be the manual: a docs/manual page beats a landing, demo or install page. */
    private fun docScore(url: String): Int {
        val low = url.lowercase().substringBefore('#')
        val path = pathOf(low)
        val host = hostKey(low).orEmpty()
        val all = host + path
        return when {
            "manual" in all || "handbook" in all -> 0
            "/docs" in path || "docs." in host || "/doc/" in path || "documentation" in all -> 1
            "guide" in all || "wiki" in all || "tutorial" in all || "reference" in all -> 2
            "quickstart" in all || "quick-start" in all || "getting-started" in all -> 3
            path.endsWith(".html") || path.endsWith(".htm") || path.endsWith(".md") -> 4
            else -> DOC_LIKE
        }
    }

    /** Absolute README links to external manuals/docs, best (most doc-like) first; social and own-repo links are skipped. */
    fun links(readme: String, repo: String?, limit: Int = 6): List<String> =
        rawLinks(readme).filter { allowed(it, repo) }.distinct().sortedBy(::docScore).take(limit).toList()

    /**
     * Same-site links found on a manual page, resolved against [pageUrl] when relative and kept in reading order.
     * Anchors to the page itself, graphic/archive files, translated variants of the same page
     * (`manual-ja` next to `manual`) and links off the site are dropped.
     */
    fun followLinks(pageUrl: String, page: String, limit: Int = 6, repo: String? = null): List<String> {
        val base = runCatching { URI(pageUrl) }.getOrNull() ?: return emptyList()
        val host = hostKey(pageUrl) ?: return emptyList()
        val here = pageUrl.substringBefore('#').trimEnd('/')
        val path = pathOf(pageUrl).trimEnd('/')
        return rawLinks(page)
            .filter { raw ->
                !raw.startsWith("#") && !raw.startsWith("mailto:", true) && !raw.startsWith("javascript:", true)
            }
            .mapNotNull { raw -> runCatching { base.resolve(raw).toString() }.getOrNull()?.let(::clean) }
            .map { it.substringBefore('#') }
            .filter { allowed(it, repo) }
            .filter { hostKey(it) == host }
            .filter { it.trimEnd('/') != here }
            .filter { sub ->
                val p = pathOf(sub).trimEnd('/')
                path.isEmpty() || path == "/" || !(p.startsWith("$path-") || p.startsWith("${path}_"))
            }
            .distinct()
            .take(limit)
            .toList()
    }

    private val dropped = Regex("(?is)<(script|style|noscript|template|svg)\\b[^>]*>.*?</\\1\\s*>")
    private val comment = Regex("(?s)<!--.*?-->")
    private val blockEnd = Regex(
        "(?i)</(p|div|section|article|header|footer|nav|main|aside|h[1-6]|li|tr|td|th|dt|dd|blockquote|pre|figure|figcaption|ul|ol|table|dl)>"
    )
    private val lineBreak = Regex("(?i)<br\\s*/?>")
    private val anyTag = Regex("<[^>]*>")
    private val entity = Regex("&(#x[0-9a-fA-F]+|#[0-9]+|[a-zA-Z]+);")
    private val spaces = Regex("[ \\t\\r\\f\\u00a0]+")
    private val aroundNewline = Regex(" *\\n *")
    private val blankLines = Regex("\\n{2,}")

    /** HTML to readable plain text: scripts, styles, drawings and tags out; block tags and `<br>` become line breaks. */
    fun htmlToText(html: String): String {
        var s = comment.replace(html, " ")
        s = dropped.replace(s, " ")
        s = blockEnd.replace(s, "\n")
        s = lineBreak.replace(s, "\n")
        s = anyTag.replace(s, " ")
        s = entity.replace(s) { m ->
            val v = m.groupValues[1]
            val cp = when {
                v.startsWith("#x", true) -> v.drop(2).toIntOrNull(16)
                v.startsWith("#") -> v.drop(1).toIntOrNull()
                else -> null
            }
            if (cp != null) {
                runCatching { if (Character.isValidCodePoint(cp)) String(Character.toChars(cp)) else " " }.getOrDefault(" ")
            } else when (v.lowercase()) {
                "amp" -> "&"; "lt" -> "<"; "gt" -> ">"; "quot" -> "\""; "apos" -> "'"; "nbsp" -> " "
                "mdash" -> "—"; "ndash" -> "–"; "hellip" -> "…"; "rarr" -> "→"; "larr" -> "←"
                "copy" -> "©"; "reg" -> "®"; "times" -> "×"; "deg" -> "°"
                else -> " "
            }
        }
        s = spaces.replace(s, " ")
        s = aroundNewline.replace(s, "\n")
        s = blankLines.replace(s, "\n")
        return s.trim()
    }

    /** One short retry: GitHub Pages occasionally times out the first connection. */
    private fun getWithRetry(url: String): String? {
        repeat(2) { i ->
            runCatching { return Http.getText(url, MAX_HTML) }.onFailure { if (i == 0) runCatching { Thread.sleep(500) } }
        }
        return null
    }

    /**
     * Fetches linked pages as readable text; failures are skipped. Blocking: call off the UI thread.
     * Starts with README links (documentation first) and follows doc-like same-site links from each
     * fetched page, collecting at most [maxPages] pages so a landing page leads to its manual and a
     * multi-page manual is covered. An already-substantial manual page is not followed further, and
     * once one is in hand demo/install/tool pages from the README are not fetched at all.
     */
    fun fetch(
        readme: String,
        repo: String?,
        maxLinks: Int = 4,
        perPage: Int = 16_000,
        maxPages: Int = 6,
    ): String {
        val queue = ArrayDeque<String>()
        links(readme, repo, maxLinks).forEach { queue.add(it) }
        val seen = HashSet<String>()
        val parts = ArrayList<Pair<String, String>>()
        var haveManual = false
        while (queue.isNotEmpty() && seen.size < maxPages) {
            val u = queue.removeFirst()
            if (!seen.add(u)) continue
            if (haveManual && docScore(u) >= DOC_LIKE) continue
            val html = getWithRetry(u)?.takeIf { it.isNotBlank() } ?: continue
            val text = htmlToText(html)
            if (text.isBlank()) continue
            val score = docScore(u)
            val substantial = text.length >= SUBSTANTIAL
            parts += u to text.take(perPage)
            if (score < DOC_LIKE && substantial) haveManual = true
            if (seen.size < maxPages) {
                val subs = followLinks(u, html, limit = 20, repo = repo)
                val docLike = subs.filter { docScore(it) < DOC_LIKE }
                // A substantial documentation page is a manual of its own: its other links are noise.
                // Any other page is followed: a landing page leads to its manual and quick start, a
                // short table of contents to its parts.
                val next = when {
                    score < DOC_LIKE && substantial -> emptyList()
                    docLike.isNotEmpty() -> docLike.take(2)
                    // No doc links to go on: only a short page (an index) gives its other links a chance.
                    substantial || haveManual -> emptyList()
                    else -> subs.take(3)
                }
                next.forEach { sub -> if (sub !in seen && queue.size < maxPages) queue.add(sub) }
            }
            if (parts.sumOf { it.second.length } >= perPage * maxPages) break
        }
        return parts.sortedBy { docScore(it.first) }.joinToString("\n\n") { (u, text) -> "### $u\n$text" }
    }
}