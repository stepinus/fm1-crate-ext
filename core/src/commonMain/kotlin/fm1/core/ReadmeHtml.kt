package fm1.core

/**
 * Builds the self-contained HTML document the README viewer shows in a WebView.
 * Markdown is rendered fully offline by the bundled marked (GFM) + DOMPurify scripts;
 * [renderJs] resolves repository-relative links/images, embeds videos/YouTube/Vimeo iframes
 * and strips anything executable. No network or CDN is used to build or render the page.
 */
object ReadmeHtml {
    /** Base URL for the document: the repository page when known, else github.com. */
    fun baseUrl(repo: String?): String = Readme.pageUrl(repo) ?: "https://github.com"

    /** `owner/name` for the renderer, or an empty string when the record has no GitHub repository. */
    fun repoSlug(repo: String?): String = Readme.normalizeRepo(repo) ?: ""

    private fun escapeHtml(s: String): String = buildString(s.length) {
        for (c in s) when (c) {
            '&' -> append("&amp;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '"' -> append("&quot;")
            else -> append(c)
        }
    }

    /** A JS string literal safe to embed inside a <script> element (never closes the tag). */
    internal fun jsString(s: String): String = buildString(s.length + 8) {
        append('"')
        for (c in s) when (c) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            '<' -> append("\\u003c")
            '>' -> append("\\u003e")
            '&' -> append("\\u0026")
            '\u2028' -> append("\\u2028")
            '\u2029' -> append("\\u2029")
            else -> if (c.code < 0x20) append("\\u").append(c.code.toString(16).padStart(4, '0')) else append(c)
        }
        append('"')
    }

    /** Keeps an inlined script from terminating its own <script> tag. */
    private fun inlineScript(js: String): String = js.replace("</script", "<\\/script", ignoreCase = true)

    private val CSS = """
        :root {
          color-scheme: dark;
          --bg: #141218;
          --fg: #e6e0e9;
          --muted: #cac4d0;
          --accent: #d0bcff;
          --surface: #211f26;
          --surface-high: #2b2930;
          --border: #49454f;
        }
        * { box-sizing: border-box; }
        html, body { margin: 0; padding: 0; background: var(--bg); color: var(--fg); }
        body {
          font-family: Roboto, system-ui, -apple-system, "Segoe UI", sans-serif;
          font-size: 16px;
          line-height: 1.55;
          -webkit-text-size-adjust: 100%;
          overflow-wrap: break-word;
        }
        main { padding: 14px 20px 32px; }
        h1, h2, h3, h4, h5, h6 { line-height: 1.25; margin: 1.4em 0 0.6em; font-weight: 600; }
        h1 { font-size: 1.7em; border-bottom: 1px solid var(--border); padding-bottom: 0.3em; }
        h2 { font-size: 1.4em; border-bottom: 1px solid var(--border); padding-bottom: 0.25em; }
        h3 { font-size: 1.18em; }
        h4 { font-size: 1.05em; }
        h5, h6 { font-size: 0.95em; color: var(--muted); }
        p { margin: 0.7em 0; }
        a { color: var(--accent); text-decoration: none; }
        a:active { text-decoration: underline; }
        img {
          max-width: 100%;
          height: auto;
          border-radius: 12px;
          vertical-align: middle;
        }
        video {
          display: block;
          max-width: 100%;
          width: 100%;
          height: auto;
          margin: 10px 0;
          border-radius: 12px;
          background: #000;
        }
        iframe {
          display: block;
          width: 100%;
          aspect-ratio: 16 / 9;
          height: auto;
          margin: 10px 0;
          border: 0;
          border-radius: 12px;
          background: #000;
        }
        pre {
          background: var(--surface-high);
          border-radius: 12px;
          padding: 12px 14px;
          overflow-x: auto;
          font-size: 0.86em;
          line-height: 1.5;
          -webkit-overflow-scrolling: touch;
        }
        code {
          font-family: "Roboto Mono", ui-monospace, SFMono-Regular, Menlo, monospace;
          font-size: 0.9em;
          background: var(--surface-high);
          border-radius: 6px;
          padding: 1px 5px;
        }
        pre code { background: none; padding: 0; font-size: 1em; white-space: pre; }
        blockquote {
          margin: 0.8em 0;
          padding: 2px 14px;
          border-left: 4px solid var(--accent);
          color: var(--muted);
          background: rgba(208, 188, 255, 0.05);
          border-radius: 0 8px 8px 0;
        }
        table {
          display: block;
          width: max-content;
          max-width: 100%;
          overflow-x: auto;
          border-collapse: collapse;
          margin: 12px 0;
          font-size: 0.94em;
        }
        th, td { border: 1px solid var(--border); padding: 7px 11px; text-align: left; vertical-align: top; }
        th { background: var(--surface-high); font-weight: 600; }
        tr:nth-child(even) td { background: rgba(255, 255, 255, 0.025); }
        hr { border: 0; border-top: 1px solid var(--border); margin: 1.4em 0; }
        ul, ol { padding-left: 1.6em; margin: 0.6em 0; }
        li { margin: 0.25em 0; }
        li > ul, li > ol { margin: 0.2em 0; }
        li > p { margin: 0.3em 0; }
        ul:has(> li > input[type="checkbox"]) { list-style: none; padding-left: 0.4em; }
        li > input[type="checkbox"] { margin: 0 6px 0 0; accent-color: var(--accent); vertical-align: middle; }
        details {
          margin: 10px 0;
          padding: 8px 12px;
          background: var(--surface);
          border: 1px solid var(--border);
          border-radius: 12px;
        }
        summary { cursor: pointer; font-weight: 600; }
        details[open] summary { margin-bottom: 6px; }
        kbd {
          font-family: inherit;
          font-size: 0.85em;
          background: var(--surface-high);
          border: 1px solid var(--border);
          border-bottom-width: 2px;
          border-radius: 6px;
          padding: 1px 5px;
        }
        sub, sup { font-size: 0.75em; }
        .readme-error { color: var(--muted); white-space: pre-wrap; font-family: monospace; }
    """.trimIndent()

    /**
     * The whole viewer page: dark CSS, markdown passed to the scripts as JSON, then marked,
     * DOMPurify and the post-processor inlined. Pure: the caller supplies the script sources.
     */
    fun buildReadmeHtml(
        markdown: String,
        repo: String?,
        title: String,
        markedJs: String,
        purifyJs: String,
        renderJs: String,
    ): String = buildString {
        val slug = repoSlug(repo)
        append("<!DOCTYPE html><html lang=\"en\"><head><meta charset=\"utf-8\">")
        append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1, maximum-scale=5\">")
        append("<meta name=\"color-scheme\" content=\"dark\">")
        append("<title>").append(escapeHtml(title.ifBlank { "README" })).append("</title>")
        append("<style>").append(CSS).append("</style></head><body>")
        append("<main id=\"readme\"></main>")
        append("<script>")
        append("window.__README_REPO__=").append(jsString(slug)).append(';')
        append("window.__README_MD__=").append(jsString(markdown)).append(';')
        append("</script>")
        append("<script>").append(inlineScript(markedJs)).append("</script>")
        append("<script>").append(inlineScript(purifyJs)).append("</script>")
        append("<script>").append(inlineScript(renderJs)).append("</script>")
        append("</body></html>")
    }
}