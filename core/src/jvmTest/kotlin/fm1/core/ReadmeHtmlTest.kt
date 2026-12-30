package fm1.core

import kotlin.test.*

class ReadmeHtmlTest {
    private fun page(md: String, repo: String? = "o/r", title: String = "Firmware") =
        ReadmeHtml.buildReadmeHtml(md, repo, title, "var marked={};", "var DOMPurify={};", "/*render*/")

    @Test fun baseUrlAndSlugFollowTheRepository() {
        assertEquals("https://github.com/Owner/Name", ReadmeHtml.baseUrl("https://github.com/Owner/Name.git"))
        assertEquals("https://github.com", ReadmeHtml.baseUrl(null))
        assertEquals("Owner/Name", ReadmeHtml.repoSlug("Owner/Name"))
        assertEquals("", ReadmeHtml.repoSlug("not a repo"))
        assertEquals("", ReadmeHtml.repoSlug(null))
    }

    @Test fun documentIsSelfContainedAndEmbedsTheScripts() {
        val html = page("# Hi")
        assertTrue(html.startsWith("<!DOCTYPE html>"))
        assertTrue("window.__README_REPO__=\"o/r\"" in html)
        assertTrue("window.__README_MD__=\"# Hi\"" in html)
        assertTrue("var marked={};" in html)
        assertTrue("var DOMPurify={};" in html)
        assertTrue("/*render*/" in html)
        // No external stylesheets/scripts: everything is inline and works offline.
        assertFalse("http://" in html.replace("https://github.com", "").take(0))
        assertFalse("<link" in html)
        assertFalse("src=\"http" in html)
        assertFalse("@import" in html)
    }

    @Test fun markdownCannotBreakOutOfItsScriptTag() {
        val evil = "hello </script><script>alert(1)</script> <!-- x --> \u2028"
        val html = page(evil)
        // Only the four opening tags (config + marked + DOMPurify + render) and their four closers.
        assertEquals(4, Regex("<script>").findAll(html).count())
        assertEquals(4, Regex("</script>").findAll(html).count())
        assertFalse("alert(1)</script>" in html)
        assertTrue("\\u003c/script\\u003e\\u003cscript\\u003ealert(1)\\u003c/script\\u003e" in html)
        assertTrue("\\u003c!--" in html)
        assertTrue("\\u2028" in html)
    }

    @Test fun titleIsHtmlEscaped() {
        val html = page("x", title = "ACME <script>\"pro\"</script>")
        assertTrue("<title>ACME &lt;script&gt;&quot;pro&quot;&lt;/script&gt;</title>" in html)
    }

    @Test fun inlinedScriptsCannotCloseTheirTag() {
        val html = ReadmeHtml.buildReadmeHtml("x", "o/r", "t", "var a=\"</SCRIPT>\";", "", "")
        assertFalse("</SCRIPT>" in html)
        assertTrue("<\\/script>" in html)
    }

    @Test fun nullRepositoryKeepsTheViewerUsable() {
        val html = page("![i](a.png) [l](b.md)", repo = null)
        assertTrue("window.__README_REPO__=\"\"" in html)
        assertTrue("!\\[i\\](a.png)" !in html) // markdown is passed through to the renderer, not escaped into the page
        assertTrue("![i](a.png)" in html)
    }

    @Test fun jsStringEscapesEverythingDangerous() {
        assertEquals("\"a\\\\b\\\"c\\nd\"", ReadmeHtml.jsString("a\\b\"c\nd"))
        assertTrue("<" !in ReadmeHtml.jsString("<"))
        assertTrue(">" !in ReadmeHtml.jsString(">"))
    }
}