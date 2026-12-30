package fm1.core

import kotlin.test.*

class ReadmeTest {
    @Test fun candidatesPreferMarkdownVariantsInOrder() {
        val urls = Readme.urlCandidates("toonvank/fm1-crate")
        assertEquals(
            listOf(
                "https://raw.githubusercontent.com/toonvank/fm1-crate/HEAD/README.md",
                "https://raw.githubusercontent.com/toonvank/fm1-crate/HEAD/readme.md",
                "https://raw.githubusercontent.com/toonvank/fm1-crate/HEAD/README.markdown",
                "https://raw.githubusercontent.com/toonvank/fm1-crate/HEAD/README.MD",
                "https://raw.githubusercontent.com/toonvank/fm1-crate/HEAD/README.txt",
            ),
            urls,
        )
    }

    @Test fun repoIsNormalizedAndValidated() {
        assertEquals("Owner/Name", Readme.normalizeRepo(" https://github.com/Owner/Name.git "))
        assertEquals("Owner/Name", Readme.normalizeRepo("github.com/Owner/Name/"))
        assertEquals("owner/name", Readme.cacheKey("Owner/Name"))
        assertEquals("https://github.com/Owner/Name", Readme.pageUrl("Owner/Name"))
        assertNull(Readme.normalizeRepo(null))
        assertNull(Readme.normalizeRepo(""))
        assertNull(Readme.normalizeRepo("just-a-name"))
        assertNull(Readme.normalizeRepo("a/b/c"))
        assertNull(Readme.normalizeRepo("../evil/repo"))
        assertNull(Readme.normalizeRepo("owner/.."))
        assertEquals(emptyList(), Readme.urlCandidates("not a repo"))
        assertNull(Readme.pageUrl(null))
    }

    @Test fun entryKeyIsFileSafe() {
        assertEquals("entry-github_owner_name", Readme.entryKey("github:Owner/Name"))
        assertEquals("entry-mut_json", Readme.entryKey("mut.json"))
        assertTrue(Readme.entryKey("../evil path").all { it.isLetterOrDigit() || it == '-' || it == '_' })
    }

    @Test fun relativeLinksAndImagesResolveAgainstTheRepo() {
        assertEquals("https://example.com/a", Readme.resolveLink("o/r", "https://example.com/a"))
        assertEquals("https://github.com/o/r/blob/HEAD/docs/x.md", Readme.resolveLink("o/r", "docs/x.md"))
        assertEquals("https://github.com/o/r/blob/HEAD/x.md", Readme.resolveLink("o/r", "./x.md"))
        assertEquals("https://github.com/o/r", Readme.resolveLink("o/r", "#section"))
        assertNull(Readme.resolveLink(null, "docs/x.md"))
        assertNull(Readme.resolveLink("o/r", ""))

        assertEquals("https://example.com/i.png", Readme.resolveImage("o/r", "https://example.com/i.png"))
        assertEquals("https://raw.githubusercontent.com/o/r/HEAD/img/i.png", Readme.resolveImage("o/r", "./img/i.png"))
        assertNull(Readme.resolveImage(null, "img/i.png"))
    }
}