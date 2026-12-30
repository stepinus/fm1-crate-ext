package fm1.core

/**
 * The markdown subset READMEs use, parsed into blocks and inline spans for the app's viewer.
 * Pure Kotlin (no platform APIs) so the same parser runs on Android, the JVM and the web.
 * Unknown syntax (tables, HTML, footnotes) is kept as plain text rather than dropped.
 */
object Markdown {
    sealed interface Inline {
        data class Text(val text: String) : Inline
        data class Bold(val text: String) : Inline
        data class Italic(val text: String) : Inline
        data class Code(val text: String) : Inline
        data class Link(val text: String, val url: String) : Inline
        data class Image(val alt: String, val url: String) : Inline
    }

    sealed interface Block {
        data class Heading(val level: Int, val spans: List<Inline>) : Block
        data class Paragraph(val spans: List<Inline>) : Block
        /** [marker] is "•" for bullets or "1." for numbered items; [depth] counts indentation levels from 0. */
        data class ListItem(val marker: String, val spans: List<Inline>, val depth: Int = 0) : Block
        data class Code(val language: String?, val text: String) : Block
        data class Quote(val spans: List<Inline>) : Block
        data object Rule : Block
    }

    private val headingRe = Regex("^(#{1,6})[ \\t]+(.*)$")
    private val listRe = Regex("^(\\s*)([-*+]|\\d+[.)])[ \\t]+(.*)$")
    private val setextRe = Regex("^(=+|-+)$")
    private val trailingHashes = Regex("[ \\t]+#+[ \\t]*$")

    fun parse(text: String): List<Block> {
        val lines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val blocks = ArrayList<Block>()
        val para = StringBuilder()
        fun flushPara() {
            if (para.isNotEmpty()) {
                val s = para.toString().trim()
                if (s.isNotEmpty()) blocks += Block.Paragraph(parseInline(s))
                para.clear()
            }
        }
        var i = 0
        while (i < lines.size) {
            val raw = lines[i]
            val t = raw.trim()

            // Fenced code block: ``` or ~~~, closed by a fence of the same character at least as long.
            if (t.length >= 3 && (t.startsWith("```") || t.startsWith("~~~"))) {
                flushPara()
                val fenceChar = t[0]
                val fenceLen = t.takeWhile { it == fenceChar }.length
                val fence = fenceChar.toString().repeat(fenceLen)
                val language = t.substring(fenceLen).trim().takeIf { it.isNotEmpty() }
                val code = StringBuilder()
                i++
                while (i < lines.size) {
                    val lt = lines[i].trim()
                    if (lt.startsWith(fence) && lt.drop(fenceLen).isBlank()) { i++; break }
                    if (code.isNotEmpty()) code.append('\n')
                    code.append(lines[i].trimEnd())
                    i++
                }
                blocks += Block.Code(language, code.toString())
                continue
            }

            if (t.isEmpty()) { flushPara(); i++; continue }

            // Setext heading: a paragraph line underlined with === (h1) or --- (h2).
            if (para.isNotEmpty() && setextRe.matches(t)) {
                val level = if (t[0] == '=') 1 else 2
                val s = para.toString().trim()
                para.clear()
                blocks += Block.Heading(level, parseInline(s))
                i++
                continue
            }

            val hm = headingRe.matchEntire(t)
            if (hm != null) {
                flushPara()
                val level = hm.groupValues[1].length
                val content = hm.groupValues[2].trim().replace(trailingHashes, "").trim()
                blocks += Block.Heading(level, parseInline(content))
                i++
                continue
            }

            // Horizontal rule: three or more of the same character (-, * or _), spaces allowed between.
            if (isRule(t)) { flushPara(); blocks += Block.Rule; i++; continue }

            // Blockquote: consecutive lines starting with >; a bare > splits the quote into paragraphs.
            if (t.startsWith(">")) {
                flushPara()
                val quote = StringBuilder()
                while (i < lines.size) {
                    val qt = lines[i].trim()
                    if (!qt.startsWith(">")) break
                    val rest = qt.removePrefix(">").let { if (it.startsWith(" ")) it.substring(1) else it }.trim()
                    i++
                    if (rest.isEmpty()) {
                        if (quote.isNotEmpty()) { blocks += Block.Quote(parseInline(quote.toString())); quote.clear() }
                    } else {
                        if (quote.isNotEmpty()) quote.append(' ')
                        quote.append(rest)
                    }
                }
                if (quote.isNotEmpty()) blocks += Block.Quote(parseInline(quote.toString()))
                continue
            }

            // List item, with indented continuation lines folded into its text.
            val lm = listRe.matchEntire(raw)
            if (lm != null) {
                flushPara()
                val indent = lm.groupValues[1].replace("\t", "    ").length
                val depth = indent / 2
                val markerRaw = lm.groupValues[2]
                val ordered = markerRaw[0].isDigit()
                val marker = if (ordered) markerRaw.replace(')', '.') else "•"
                val content = StringBuilder(lm.groupValues[3].trim())
                i++
                while (i < lines.size) {
                    val lt = lines[i]
                    if (lt.isBlank()) break
                    val ltTrim = lt.trim()
                    val ltIndent = lt.replace("\t", "    ").length - lt.trimStart().length
                    val startsBlock = listRe.matches(lt) || ltTrim.startsWith(">") || headingRe.matches(ltTrim) ||
                        (ltTrim.length >= 3 && (ltTrim.startsWith("```") || ltTrim.startsWith("~~~"))) || isRule(ltTrim)
                    if (ltIndent >= indent + 2 && !startsBlock) {
                        content.append(' ').append(ltTrim)
                        i++
                    } else break
                }
                blocks += Block.ListItem(marker, parseInline(content.toString()), depth)
                continue
            }

            // Paragraph text; consecutive lines are joined with a space (soft breaks).
            if (para.isNotEmpty()) para.append(' ')
            para.append(t)
            i++
        }
        flushPara()
        return blocks
    }

    private fun isRule(t: String): Boolean {
        val compact = t.replace(" ", "").replace("\t", "")
        if (compact.length < 3) return false
        val c = compact[0]
        return (c == '-' || c == '*' || c == '_') && compact.all { it == c }
    }

    /** Inline spans: `**bold**`, `*italic*`, `` `code` ``, `[text](url)`, `![alt](url)`. */
    fun parseInline(text: String): List<Inline> {
        val out = ArrayList<Inline>()
        val plain = StringBuilder()
        fun flush() {
            if (plain.isNotEmpty()) { out += Inline.Text(plain.toString()); plain.clear() }
        }
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c == '\\' && i + 1 < text.length && text[i + 1] in "\\`*_{}[]()#+-.!~|>" -> {
                    plain.append(text[i + 1]); i += 2
                }
                c == '`' -> {
                    var end = text.indexOf('`', i + 1)
                    if (end == i + 1) end = text.indexOf('`', i + 2)   // empty or double backtick: take the next one
                    if (end > i + 1) {
                        flush(); out += Inline.Code(text.substring(i + 1, end).trim()); i = end + 1
                    } else { plain.append(c); i++ }
                }
                c == '!' && i + 1 < text.length && text[i + 1] == '[' -> {
                    val link = linkAt(text, i + 1)
                    if (link != null) {
                        flush(); out += Inline.Image(link.label.ifEmpty { "image" }, link.url); i = link.end
                    } else { plain.append(c); i++ }
                }
                c == '[' -> {
                    val link = linkAt(text, i)
                    if (link != null) {
                        flush(); out += Inline.Link(link.label.ifEmpty { link.url }, link.url); i = link.end
                    } else { plain.append(c); i++ }
                }
                c == '<' -> {
                    val end = text.indexOf('>', i + 1)
                    val inner = if (end > i + 1) text.substring(i + 1, end) else ""
                    if (end > i + 1 && (inner.startsWith("http://", true) || inner.startsWith("https://", true))) {
                        flush(); out += Inline.Link(inner, inner); i = end + 1
                    } else { plain.append(c); i++ }
                }
                c == '*' || c == '_' -> {
                    val run = runLength(text, i, c)
                    if (run >= 2) {
                        val marker = c.toString().repeat(2)
                        // ***text***: bold is enough for the viewer; consume the third star too.
                        val start = if (run >= 3 && text.startsWith(marker, i + 1)) i + 1 else i
                        val close = text.indexOf(marker, start + 2)
                        if (close > start + 2 && text[start + 2] != c && !text[start + 2].isWhitespace() && !text[close - 1].isWhitespace() &&
                            (c != '_' || boundaryBefore(text, start) && boundaryAfter(text, close + 2))) {
                            val end = if (run >= 3 && close + 2 < text.length && text[close + 2] == c) close + 3 else close + 2
                            flush(); out += Inline.Bold(text.substring(start + 2, close)); i = end
                        } else { plain.append(c); i++ }
                    } else if (run == 1) {
                        val close = text.indexOf(c, i + 1)
                        if (close > i + 1 && !text[i + 1].isWhitespace() && !text[close - 1].isWhitespace() &&
                            text[i + 1] != c && (close + 1 >= text.length || text[close + 1] != c) &&
                            (c != '_' || boundaryBefore(text, i) && boundaryAfter(text, close + 1))) {
                            flush(); out += Inline.Italic(text.substring(i + 1, close)); i = close + 1
                        } else { plain.append(c); i++ }
                    } else { plain.append(c); i++ }
                }
                else -> { plain.append(c); i++ }
            }
        }
        flush()
        return out
    }

    private class LinkParts(val label: String, val url: String, val end: Int)

    private fun runLength(text: String, at: Int, c: Char): Int {
        var n = 0
        while (at + n < text.length && text[at + n] == c) n++
        return n
    }

    /** True when the character before [at] is not part of a word (`_` emphasis boundary). */
    private fun boundaryBefore(text: String, at: Int): Boolean =
        at <= 0 || !text[at - 1].isLetterOrDigit()

    private fun boundaryAfter(text: String, at: Int): Boolean =
        at >= text.length || !text[at].isLetterOrDigit()

    /** Parses `[label](url "title")` starting at the `[`; null when it is not a link. */
    private fun linkAt(text: String, start: Int): LinkParts? {
        if (start >= text.length || text[start] != '[') return null
        var depth = 0
        var j = start
        while (j < text.length) {
            val ch = text[j]
            if (ch == '[') depth++
            else if (ch == ']') { depth--; if (depth == 0) break }
            j++
        }
        if (j >= text.length || j + 1 >= text.length || text[j + 1] != '(') return null
        val label = text.substring(start + 1, j)
        var k = j + 2
        var parens = 0
        while (k < text.length) {
            val ch = text[k]
            if (ch == '(') parens++
            else if (ch == ')') { if (parens == 0) break; parens-- }
            k++
        }
        if (k >= text.length) return null
        var url = text.substring(j + 2, k).trim()
        // Drop an optional title after the URL: [text](url "title").
        val sp = url.indexOfFirst { it == ' ' || it == '\t' || it == '\n' }
        if (sp >= 0) url = url.substring(0, sp)
        if (url.startsWith("<") && url.endsWith(">")) url = url.substring(1, url.length - 1)
        if (url.isEmpty()) return null
        return LinkParts(label, url, k + 1)
    }
}