package fm1.core

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Remote-first manual loader: remote (validated, version-checked) → disk cache → bundled APK copy.
 * The network is a fake map of URL → text; the bundled copy is the real APK manual set.
 */
class ManualStoreTest {
    private fun assetsDir(): File = listOf("../app/src/main/assets/manuals", "app/src/main/assets/manuals")
        .map(::File).firstOrNull { it.isDirectory } ?: error("app/src/main/assets/manuals not found")

    private fun bundled(): Map<String, String> =
        assetsDir().listFiles().orEmpty().filter { it.isFile && (it.name.endsWith(".md") || it.name == ManualStore.INDEX_NAME) }
            .associate { it.name to it.readText() }

    private fun tmpDir(): File = Files.createTempDirectory("fm1-manual-store").toFile().also { it.deleteOnExit() }

    private fun indexJson(vararg entries: Triple<String, String, String>): String = buildString {
        append("{\"schema\":1,\"updated\":\"2027-01-02\",\"manuals\":[")
        entries.forEachIndexed { i, (id, file, version) ->
            if (i > 0) append(',')
            append("{\"id\":\"$id\",\"title\":\"$id guide\",\"short\":\"$id\",\"version\":\"$version\",\"tier\":\"upstream\",\"file\":\"$file\",\"sections\":1,\"bytes\":100}")
        }
        append("]}")
    }

    private fun manualMd(id: String, title: String, version: String, body: String = "Remote body text of $id.") =
        "---\nid: $id\ntitle: $title\nshort: $id\nversion: $version\ntier: upstream\nupdated: 2027-01-02\naliases:\n  tempo: midi\n---\n# $title\n\n## MIDI rules {#midi}\nSummary: remote section.\n$body\n"

    private fun urls(index: String, files: Map<String, String>): Map<String, String> {
        val base = ManualStore.DEFAULT_INDEX_URL.substringBeforeLast('/') + "/"
        val m = LinkedHashMap<String, String>()
        m[ManualStore.DEFAULT_INDEX_URL] = index
        for ((name, text) in files) m[base + name] = text
        return m
    }

    @Test fun remoteManualWinsIsCachedAndServedOffline() {
        val cacheDir = tmpDir()
        val net = urls(
            indexJson(Triple("loom8", "loom8.md", "0.47")),
            mapOf("loom8.md" to manualMd("loom8", "LOOM-8 guide", "0.47", "Remote 0.47 text.")),
        )
        val store = ManualStore(cacheDir, bundled = { bundled() }, fetch = { net[it] })
        val loaded = store.load(online = true)
        assertNull(loaded.remoteError)
        assertEquals("loom8", loaded.statuses.first { it.source == ManualStore.Source.REMOTE }.manualId)
        assertEquals("0.47", loaded.library.resolve("loom8")!!.version)
        assertContains(loaded.line(), "LOOM-8 v0.47 (с сервера)")
        assertTrue(File(cacheDir, "loom8.md").isFile && File(cacheDir, ManualStore.INDEX_NAME).isFile)
        assertTrue(cacheDir.listFiles().orEmpty().none { it.name.startsWith(".tmp-") }, "atomic replace leaves no temp files")
        assertEquals("Remote 0.47 text.", loaded.library.resolve("loom8")!!.section("midi")!!.body)
        assertEquals("midi", loaded.library.resolve("loom8")!!.section("tempo")?.id, "aliases/redirects survive the update")

        // Offline: the cached 0.47 is used without network; other manuals stay bundled.
        val offline = ManualStore(cacheDir, bundled = { bundled() }, fetch = { error("must not fetch offline") }).load(online = false)
        assertEquals("0.47", offline.library.resolve("loom8")!!.version)
        assertEquals(ManualStore.Source.CACHE, offline.statuses.first { it.manualId == "loom8" }.source)
        assertEquals(ManualStore.Source.BUNDLED, offline.statuses.first { it.manualId == "shrub" }.source)
        assertTrue(offline.cached)
    }

    @Test fun olderOrBrokenRemoteIsRejectedAndCacheSurvives() {
        // Remote offers an older LOOM-8 (0.45) than bundled (0.46): must not downgrade.
        val cacheDir = tmpDir()
        val old = urls(indexJson(Triple("loom8", "loom8.md", "0.45")), mapOf("loom8.md" to manualMd("loom8", "LOOM-8 guide", "0.45")))
        val r1 = ManualStore(cacheDir, bundled = { bundled() }, fetch = { old[it] }).load(online = true)
        assertEquals("0.46", r1.library.resolve("loom8")!!.version, "outdated remote manual is ignored")
        assertEquals(ManualStore.Source.BUNDLED, r1.statuses.first { it.manualId == "loom8" }.source)
        assertContains(r1.remoteError ?: "", "старые версии")

        // Remote answers with a broken markdown: keep the previous cache/bundled, report the error.
        val broken = urls(indexJson(Triple("loom8", "loom8.md", "0.48")), mapOf("loom8.md" to "not a manual at all"))
        val r2 = ManualStore(cacheDir, bundled = { bundled() }, fetch = { broken[it] }).load(online = true)
        assertTrue(r2.remoteError != null)
        assertEquals("0.46", r2.library.resolve("loom8")!!.version)
        assertFalse(File(cacheDir, "loom8.md").exists(), "nothing half-written after a rejected update")

        // Good update 0.47 lands in the cache; the next broken update (0.49) keeps 0.47 from cache.
        val good = urls(indexJson(Triple("loom8", "loom8.md", "0.47")), mapOf("loom8.md" to manualMd("loom8", "LOOM-8 guide", "0.47", "Good 0.47.")))
        ManualStore(cacheDir, bundled = { bundled() }, fetch = { good[it] }).load(online = true)
        val worse = urls(indexJson(Triple("loom8", "loom8.md", "0.49")), mapOf("loom8.md" to "---\nbroken"))
        val r3 = ManualStore(cacheDir, bundled = { bundled() }, fetch = { worse[it] }).load(online = true)
        assertEquals("0.47", r3.library.resolve("loom8")!!.version, "validated cache of the last good update is kept")
        assertEquals(ManualStore.Source.CACHE, r3.statuses.first { it.manualId == "loom8" }.source)
        assertTrue(r3.remoteError != null)
    }

    @Test fun networkFailureFallsBackToBundledAndVersionCompareWorks() {
        val cacheDir = tmpDir()
        val loaded = ManualStore(cacheDir, bundled = { bundled() }, fetch = { throw IllegalStateException("offline") }).load(online = true)
        assertEquals("0.46", loaded.library.resolve("loom8")!!.version)
        assertTrue(loaded.statuses.all { it.source == ManualStore.Source.BUNDLED })
        assertEquals("offline", loaded.remoteError)
        assertTrue(loaded.library.docs.size == 3)
        assertTrue(loaded.line().contains("FM-1 v1.0 (встроен в APK)"))

        assertTrue(ManualStore.compareVersions("0.47", "0.46") > 0)
        assertTrue(ManualStore.compareVersions("2.94", "2.95") < 0)
        assertEquals(0, ManualStore.compareVersions("1.0", "1.0.0"))
        assertTrue(ManualStore.compareVersions("v2.95", "2.94") > 0)

        // Missing index.json / unconfigured URL: disabled remote, still bundled.
        val noUrl = ManualStore(cacheDir, bundled = { bundled() }, fetch = { null }, indexUrl = "").load(online = true)
        assertTrue(noUrl.remoteError != null && noUrl.library.docs.size == 3)
    }

    /** Opt-in (FM1_MANUALS_LIVE=1): the real remote URL (fork `dev` raw) answers and validates. */
    @Test fun liveRemoteIndexLoadsOverHttps() {
        if (System.getenv("FM1_MANUALS_LIVE") != "1") return
        val cacheDir = tmpDir()
        val loaded = ManualStore(cacheDir, bundled = { bundled() }).load(online = true)
        assertNull(loaded.remoteError, "remote manuals reachable: ${loaded.remoteError}")
        for (id in listOf("loom8", "shrub", "fm1")) {
            assertEquals(ManualStore.Source.REMOTE, loaded.statuses.first { it.manualId == id }.source, "$id comes from the server")
        }
        assertEquals("0.46", loaded.library.resolve("loom8")!!.version)
        assertEquals("midi", loaded.library.resolve("loom8")!!.section("tempo")?.id, "aliases survive the remote copy")
        assertTrue(File(cacheDir, "loom8.md").isFile && File(cacheDir, ManualStore.INDEX_NAME).isFile)
        // Second run offline serves the cached remote copy.
        val offline = ManualStore(cacheDir, bundled = { bundled() }, fetch = { error("no network") }).load(online = false)
        assertEquals(ManualStore.Source.CACHE, offline.statuses.first { it.manualId == "loom8" }.source)
    }

    @Test fun cachedManualCanBeNewerEvenWithoutNetwork() {
        val cacheDir = tmpDir()
        val good = urls(indexJson(Triple("loom8", "loom8.md", "0.48")), mapOf("loom8.md" to manualMd("loom8", "LOOM-8 guide", "0.48", "Cached 0.48.")))
        ManualStore(cacheDir, bundled = { bundled() }, fetch = { good[it] }).load(online = true)
        val offline = ManualStore(cacheDir, bundled = { bundled() }, fetch = { null }).load(online = false)
        assertEquals("0.48", offline.library.resolve("loom8")!!.version)
        assertContains(offline.line(), "LOOM-8 v0.48 (кэш на диске)")
        assertContains(offline.line(), "SHRUB v2.95 (встроен в APK)")
    }
}