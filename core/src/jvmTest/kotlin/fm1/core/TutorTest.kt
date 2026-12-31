package fm1.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class TutorTest {
    @Test fun normalizesControlSpellings() {
        assertEquals("PLAY", Tutor.normalizeControl("button:PLAY"))
        assertEquals("PLAY", Tutor.normalizeControl(" play "))
        assertEquals("K3", Tutor.normalizeControl("knob 3"))
        assertEquals("K3", Tutor.normalizeControl("K3"))
        assertEquals("OCT-", Tutor.normalizeControl("OCT−"))
        assertEquals("KEY", Tutor.normalizeControl("keys"))
        assertEquals(null, Tutor.normalizeControl("NOPE"))
        assertEquals(null, Tutor.normalizeControl(null))
    }

    @Test fun parsesFencedJsonAndDropsUnknownControls() {
        val raw = """
            ```json
            {"title":"First steps","firmware":"Demo","modules":[{"title":"Start","steps":[
              {"text":"Press play","highlight":"button:PLAY","demo":[{"key":"PLAY","down":true},{"key":"ALIEN"}],"expect":"A note"},
              {"text":"  ","highlight":"PLAY"},
              {"text":"Turn the knob","highlight":"knob 3","demo":[{"turn":3,"clicks":99},{"turn":9}]}
            ]}]}
            ```
        """.trimIndent()
        val c = Tutor.sanitize(Tutor.parse(raw), now = 42)
        assertEquals("First steps", c.title)
        assertEquals(42, c.generatedAt)
        assertEquals(2, c.stepCount)
        assertEquals("PLAY", c.modules[0].steps[0].highlight)
        assertEquals(1, c.modules[0].steps[0].demo.size)
        assertEquals("K3", c.modules[0].steps[1].highlight)
        // click count is clamped and an out-of-range knob is dropped
        assertEquals(8, c.modules[0].steps[1].demo.single().clicks)
    }

    @Test fun rejectsProseWithoutJson() {
        assertFailsWith<IllegalArgumentException> { Tutor.parse("I cannot make a lesson") }
    }

    @Test fun promptKeepsDocumentationAndLinks() {
        val p = TutorPrompt.user("Demo", "Maker", "1.0", "README body", "Manual body", listOf("https://example.com/a"))
        assertTrue("README body" in p)
        assertTrue("Manual body" in p)
        assertTrue("https://example.com/a" in p)
        assertTrue("Demo" in p)
    }

    @Test fun manualLinksSkipSocialAndTrackerPagesButKeepOwnRepoDocs() {
        val readme = "see [docs](https://example.com/docs), [yt](https://youtube.com/watch?v=1), [own](https://github.com/me/repo/blob/main/x.md), [issue](https://github.com/me/repo/issues/3)"
        val links = TutorManual.links(readme, "me/repo")
        assertEquals(listOf("https://example.com/docs", "https://github.com/me/repo/blob/main/x.md"), links)
    }

    @Test fun manualFollowsSameSiteSubpages() {
        val page = """
            <a href="/manual/part2">Part 2</a>
            <a href="part3.html">Part 3</a>
            <a href="https://other.example/x">Other</a>
            <a href="https://example.com/logo.png">logo</a>
        """.trimIndent()
        assertEquals(
            listOf("https://example.com/manual/part2", "https://example.com/manual/part3.html"),
            TutorManual.followLinks("https://example.com/manual/index.html", page)
        )
    }

    @Test fun manualLinksReadAutolinksAndBareUrls() {
        // X0X links its manual as <https://...>, Elixir as a bare URL after "Website, install, manual".
        val readme = """
            - Try it: <https://example.com/emu/>
            - Manual: <https://example.com/manual/>
            **Website, install, manual and emulator:** https://example.com/site/
            ```
            python3 -m http.server 8765    # open http://localhost:8765
            ```
            [own](https://github.com/me/repo/releases) and [fork](https://github.com/other/felucca)
        """.trimIndent()
        val links = TutorManual.links(readme, "me/repo", limit = 5)
        assertEquals("https://example.com/manual/", links.first())
        assertTrue("https://example.com/emu/" in links)
        assertTrue("https://example.com/site/" in links)
        assertTrue(links.none { "localhost" in it })
        // Links into the firmware's own repository and other firmware repos are kept for the planner.
        assertTrue("https://github.com/me/repo/releases" in links)
        assertTrue("https://github.com/other/felucca" in links)
    }

    @Test fun manualFollowsSubpagesButNotItsOwnVariantsOrAnchors() {
        val page = """
            <a href="#s1">1</a>
            <a href="../">Home</a>
            <a href="../manual-ja/">日本語</a>
            <a href="../manual/">Manual</a>
            <a href="../install/">Install</a>
            <a href="site.css">css</a>
            <a href="cheatsheet.pdf">PDF</a>
        """.trimIndent()
        assertEquals(
            listOf("https://example.com/", "https://example.com/install/"),
            TutorManual.followLinks("https://example.com/manual/", page)
        )
    }

    @Test fun manualHtmlBecomesReadableText() {
        val html = """
            <html><head><style>body{color:#fff}</style><script>var x = "<p>no</p>";</script></head>
            <body><nav><a href="/">Elixir Try it Install</a></nav>
            <main><h1>Elixir manual</h1><p>LXR&#8209;02 &amp; friends&nbsp;here.</p>
            <h2>1. Before you install <a href="#top"><svg viewBox="0 0 16 16"><path d="M0 0"/></svg></a></h2>
            <p>Install the official V15 first.<br>Then Elixir.</p></main>
            <script>var y = 1;</script></body></html>
        """.trimIndent()
        val text = TutorManual.htmlToText(html)
        assertTrue("Elixir manual" in text)
        assertTrue("LXR\u201102 & friends here." in text)
        assertTrue("Install the official V15 first.\nThen Elixir." in text)
        assertTrue("var x" !in text && "color:#fff" !in text && "<" !in text)
    }

    @Test fun documentGivesTheManualItsShareOfThePrompt() {
        val readme = "README start\n" + "x".repeat(34_000)
        val manual = "MANUAL MARKER\n" + "y".repeat(50_000)
        val doc = TutorPrompt.document(readme, manual)
        assertEquals(TutorPrompt.MAX_DOC, doc.length)
        assertTrue(doc.startsWith("README start"))
        assertTrue("MANUAL MARKER" in doc)
        // A short README keeps nearly all of the budget for the manual.
        val short = TutorPrompt.document("README body", manual)
        assertEquals(TutorPrompt.MAX_DOC, short.length)
        assertTrue(short.startsWith("README body\nMANUAL MARKER"))
    }

    @Test fun chatUrlAppendsOnlyOnce() {
        assertEquals("https://api.openai.com/v1/chat/completions", TutorApi.chatUrl("https://api.openai.com/v1/"))
        assertEquals("https://api.openai.com/v1/chat/completions", TutorApi.chatUrl("https://api.openai.com/v1/chat/completions"))
    }

    @Test fun tutorSupportsX0xAndLoom8Firmware() {
        assertTrue(Tutor.supportsFirmware("X0X"))
        assertTrue(Tutor.supportsFirmware("x0x"))
        assertTrue(Tutor.supportsFirmware("X0X-RMX"))
        assertTrue(Tutor.supportsFirmware("LOOM-8"))
        assertTrue(Tutor.supportsFirmware("loom8"))
        assertTrue(Tutor.supportsFirmware("LOOM-8 v0.46"))
        assertTrue(Tutor.isLoom8("loom"))
        assertTrue(Tutor.isLoom8("LOOM-8"))
        assertTrue(Tutor.isLoom8("charlesvestal/fm1-loom"))
        assertFalse(Tutor.isLoom8("Loom FM-1"))
        assertEquals(Fm1Firmware.LOOM8, Tutor.firmwareOfFirmware("LOOM-8"))
        assertEquals(Fm1Firmware.X0X, Tutor.firmwareOfFirmware("X0X-RMX"))
        assertFalse(Tutor.supportsFirmware("Elixir"))
        assertFalse(Tutor.supportsFirmware("TRIBE"))
        assertFalse(Tutor.supportsFirmware("SLOOP 3"))
        assertFalse(Tutor.supportsFirmware(null))
        assertFalse(Tutor.supports(null))
        assertEquals("Tutor пока только для x0x и LOOM-8", Tutor.X0X_ONLY)
    }

    @Test fun sanitizeKeepsTheGoalId() {
        val raw = """{"modules":[{"title":"S","steps":[{"text":"Press PLAY","highlight":"PLAY"}]}]}"""
        val withGoal = Tutor.sanitize(Tutor.parse(raw), goal = "production")
        assertEquals("production", withGoal.goal)
        val explicit = Tutor.sanitize(Tutor.sanitize(Tutor.parse(raw), goal = "live"), goal = "production")
        assertEquals("live", explicit.goal)
    }
}
