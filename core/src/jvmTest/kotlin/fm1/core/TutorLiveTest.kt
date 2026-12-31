package fm1.core

import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The real thing: the X0X and Elixir READMEs from their releases, and the manuals those READMEs lead
 * to on the makers' own sites. Network-bound, so it only runs when `FM1_LIVE_TESTS=1` (for example
 * `FM1_LIVE_TESTS=1 ./gradlew :core:jvmTest --tests 'fm1.core.TutorLiveTest'`).
 */
class TutorLiveTest {
    private val cases = listOf(
        Triple(
            "x0x",
            "https://raw.githubusercontent.com/charlesvestal/fm1-x0x/v1.4/README.md",
            listOf("Getting started", "TB-3PO", "303"),
        ),
        Triple(
            "elixir",
            "https://raw.githubusercontent.com/dmajka/elixir/v1.7.1/README.md",
            listOf("Elixir manual", "Before you install", "LXR-02"),
        ),
    )

    @Test fun manualsAssembleFromTheMakersSites() {
        if (System.getenv("FM1_LIVE_TESTS") != "1") return
        for ((name, readmeUrl, marks) in cases) {
            val readme = fetchWithRetry(readmeUrl)
            val links = TutorManual.links(readme, repoOf(readmeUrl))
            val doc = TutorManual.fetch(readme, repoOf(readmeUrl), maxLinks = 4)
            println("[$name] links=$links")
            println("[$name] manual chars=${doc.length} pages=${Regex("### ").findAll(doc).count()}")
            println("[$name] pages=${Regex("### (\\S+)").findAll(doc).map { it.groupValues[1] }.toList()}")
            println("[$name] head=${doc.take(160).replace('\n', ' ')}")
            assertTrue(doc.length > 4000, "$name: the manual is too short (${doc.length} chars)")
            for (mark in marks) assertTrue(mark in doc, "$name: '$mark' is missing from the manual")
        }
    }

    /**
     * What the planner's `readPage` tool actually returns: [PageReader.read] over plain HTTP, with
     * GitHub blob links rewritten to raw files, so the READMEs and the manuals on the makers' own
     * sites all come back as text.
     */
    @Test fun readPageReturnsTheManualsAsText() {
        if (System.getenv("FM1_LIVE_TESTS") != "1") return
        val pages = listOf(
            Triple("x0x manual", "https://charlesvestal.github.io/fm1-x0x/manual/", listOf("X0X", "909", "PLAY")),
            Triple("x0x readme (github blob)", "https://github.com/charlesvestal/fm1-x0x/blob/v1.4/README.md", listOf("909", "Read the manual", "What's inside")),
            Triple("elixir manual", "https://dmajka.github.io/elixir/manual/", listOf("Elixir", "Before you install", "LXR-02")),
            Triple("elixir readme (github blob)", "https://github.com/dmajka/elixir/blob/v1.7.1/README.md", listOf("MANUAL.md", "LXR-02", "Felucca")),
        )
        for ((name, url, marks) in pages) {
            val text = PageReader.read(url, maxChars = 30_000)
            println("[$name] readPage $url chars=${text.length} head=${text.take(120).replace('\n', ' ')}")
            assertTrue(text.length > 3000, "$name: readPage returned too little (${text.length} chars)")
            for (mark in marks) assertTrue(mark in text, "$name: '$mark' is missing from readPage")
        }
    }

    /** GitHub Pages sometimes drops the first connection; try twice before giving up. */
    private fun fetchWithRetry(url: String): String {
        var last: Throwable? = null
        repeat(3) { i ->
            runCatching { return Http.getText(url, 200_000) }.onFailure { last = it; Thread.sleep(1000L * (i + 1)) }
        }
        throw last ?: IllegalStateException("could not fetch $url")
    }

    private fun repoOf(rawUrl: String): String? =
        Regex("raw\\.githubusercontent\\.com/([^/]+/[^/]+)/").find(rawUrl)?.groupValues?.get(1)
}