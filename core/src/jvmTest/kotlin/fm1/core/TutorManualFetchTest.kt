package fm1.core

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * [TutorManual.fetch] against a local stand-in for a firmware's docs site. The layout mirrors the
 * real ones: the README links a landing page (Elixir as a bare URL, X0X as an autolink), the
 * landing page carries nav links (install, firmware download, mirror, a PDF cheat sheet, CSS) and
 * the manual sits one link deeper, next to a translated copy.
 */
class TutorManualFetchTest {
    private val landing = """
        <html><head><style>.hero{color:#f0f}</style></head><body>
        <nav><a href="./">Elixir</a> <a href="install/">Install</a> <a href="firmware/">Firmware</a>
        <a href="mirror/">Mirror beta</a> <a href="manual/">Manual</a> <a href="manual/#1-before-you-install">Manual 1</a>
        <a href="quickstart/">Quick start</a> <a href="cheatsheet.pdf">Cheat sheet</a> <a href="site.css">css</a></nav>
        <main><h1>Elixir</h1><p>LANDING-BODY: drum synth and sequencer for the FM-1.</p></main>
        </body></html>
    """.trimIndent()

    private val manual = """
        <html><head><style>body{font:14px sans-serif}</style><script>var nav = 1;</script></head><body>
        <nav><a href="../">Elixir</a> <a href="../manual-ja/">日本語</a> <a href="#1-before-you-install">1</a></nav>
        <main><h1>Elixir manual</h1><p>MANUAL-BODY: ${"Elixir is the LXR-02 firmware on the FM-1. ".repeat(160)}</p>
        <p><a href="../quickstart/">Quick start</a> <a href="../install/">Install</a> <a href="elixir-manual.pdf">PDF</a></p></main>
        <script>var footer = 1;</script></body></html>
    """.trimIndent()

    private val quickstart = "<html><body><main><p>QUICKSTART-BODY: a beat in two minutes.</p></main></body></html>"

    private val pages = mapOf(
        "/" to landing,
        "/manual/" to manual,
        "/quickstart/" to quickstart,
        "/manual-ja/" to "<html><body><p>JA-BODY</p></body></html>",
        "/install/" to "<html><body><p>INSTALL-BODY</p></body></html>",
    )

    private fun serve(block: (String, MutableList<String>) -> Unit) {
        val seen = ArrayList<String>()
        val s = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        s.createContext("/") { ex ->
            val path = ex.requestURI.path
            seen += path
            val body = (pages[path] ?: "not here").toByteArray()
            ex.responseHeaders.add("Content-Type", "text/html; charset=utf-8")
            ex.sendResponseHeaders(if (path in pages) 200 else 404, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        s.start()
        try { block("http://127.0.0.1:${s.address.port}", seen) } finally { s.stop(0) }
    }

    @Test fun landingPageLeadsToItsManualAndQuickStart() = serve { base, seen ->
        // As in Elixir's README: the docs site is a bare URL.
        val readme = "**Website, install, manual and emulator:** $base/\n\nSome [other](https://github.com/other/felucca) project.\n"
        val doc = TutorManual.fetch(readme, "me/elixir", maxLinks = 4)

        // The manual comes first, then the quick start, then the landing page.
        assertTrue(doc.startsWith("### $base/manual/\n"), doc.take(120))
        assertEquals(3, Regex("### ").findAll(doc).count())
        assertTrue("MANUAL-BODY" in doc)
        assertTrue("QUICKSTART-BODY" in doc)
        assertTrue("LANDING-BODY" in doc)
        // HTML markup, styles and scripts never reach the prompt.
        assertTrue("color:#f0f" !in doc && "var nav" !in doc && "<h1>" !in doc)
        // Demo, install, firmware and mirror pages were never requested, nor was the translation.
        assertEquals(listOf("/", "/manual/", "/quickstart/"), seen)
    }

    @Test fun selfContainedManualIsNotFollowedIntoItsSite() = serve { base, seen ->
        // As in X0X's README: an autolink to the manual, after links to the emulator and installer.
        val readme = """
            - **Try it in your browser**: <${base}/emu/>
            - **Read the manual**: <$base/manual/>
            - **Download**: [releases](https://github.com/me/x0x/releases)
        """.trimIndent()
        val doc = TutorManual.fetch(readme, "me/x0x", maxLinks = 4)

        assertTrue(doc.startsWith("### $base/manual/\n"))
        assertTrue("MANUAL-BODY" in doc)
        // The manual is a full document: its sibling pages and the README's tool links are not fetched.
        assertEquals(listOf("/manual/"), seen)
        assertEquals(1, Regex("### ").findAll(doc).count())
        assertTrue("JA-BODY" !in doc && "INSTALL-BODY" !in doc)
    }
}