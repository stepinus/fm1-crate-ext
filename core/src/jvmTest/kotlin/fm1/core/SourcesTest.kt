package fm1.core

import kotlinx.coroutines.runBlocking
import kotlin.test.*

class SourcesTest {
    private fun res(name: String): String = SourcesTest::class.java.getResource("/sources/$name")!!.readText()

    private val hubSource = FirmwareSource.preset(HUB_SOURCE_ID)!!
    private val awesomeSource = FirmwareSource.preset("awesome-fm1")!!
    private val mutantSource = FirmwareSource.preset("mutant-cloud")!!
    private val mvaveSource = FirmwareSource.preset("mvave-open")!!
    private val thirdSource = FirmwareSource.preset("awesome-third-party")!!

    private val oldSha = "da934cb8e154ea952bfee291c08069a0a99f6066e1cccc494a49e068e545973b"
    private val newSha = "b1ca6d6ccf45260632b406f759f68b78c73d22e41e1d6c3afd614662107e27e0"

    /** A small, real-shaped Firmware Hub document carrying the older AISLING 1.13 (same sha as Awesome's tfh-aisling). */
    private val hubJson = """{"updated":"2026-12-28 12:00 UTC","license":{"attribution":"Firmware list: The Firmware Hub – https://thefirmwarehub.com"},"firmwares":[
        {"id":"aisling","name":"AISLING","author":"stephencummins","kind":"synth","what":"A generative Irish ambient firmware.","version":"1.13","date":"2026-12-28","repo":"stephencummins/fm1-aisling","pkg":"fw/aisling-1.13.fwsc","product":"FM-1_353011300","size":611700,"sha256":"$oldSha","devices":["m-vave-fm-1"],"tag":"v1.13","release":"https://github.com/stephencummins/fm1-aisling/releases/tag/v1.13","asset":"700001 2026-12-28T12:00:00Z"}
    ]}"""

    private fun parsed(source: FirmwareSource, text: String) = SourceParsers.parse(source, text)

    private fun infos(sources: List<FirmwareSource>) = sources.map {
        CatalogSourceInfo(it.id, it.name, it.badge, it.kind, it.url, it.enabled, it.builtin, it.minAgeMs, null, null, null, 0, null)
    }

    @Test fun parsesAwesomeFm1() {
        val p = parsed(awesomeSource, res("awesome.json"))
        assertEquals(awesomeSource.kind, SourceKind.AWESOME)
        assertEquals(4, p.entries.size)
        assertTrue(p.entries.all { it.sourceId == "awesome-fm1" && it.id.startsWith("awesome-fm1/") })
        assertTrue(p.entries.all { "m-vave-fm-1" in it.devices })
        val newer = p.entries.first { it.id == "awesome-fm1/mutant-aisling" }
        assertEquals("1.13.1", newer.version)
        assertEquals(newSha, newer.sha256)
        assertEquals("2026-12-29", newer.date)
        assertTrue(newer.images.contains("https://mutant.cloud/shots/aisling.png?v=3a3cd6f2"))
        assertEquals(PackageSource.Direct("https://github.com/stephencummins/fm1-aisling/releases/download/v1.13.1/aisling-1.13.1.fwsc"), newer.packageSource)
        // pkg on the firmware hub's path is a direct download for this source too, and published/date fall back to each other
        val older = p.entries.first { it.id == "awesome-fm1/tfh-aisling" }
        assertEquals("https://thefirmwarehub.com/fw/aisling-1.13.fwsc", older.pkgPath)
        assertEquals(oldSha, older.sha256)
        // loom-8 carries a published timestamp but no date, and a kind array
        val loom = p.entries.first { it.id == "awesome-fm1/loom-8" }
        assertEquals(listOf("groove", "synth"), loom.kinds)
        assertEquals("2026-12-26", loom.date)
        assertEquals("2026-12-26T10:32:23Z", loom.published)
        assertNull(loom.pkgPath)
        assertNotNull(loom.site)
    }

    @Test fun parsesMutantCloud() {
        val p = parsed(mutantSource, res("mutant.json"))
        assertEquals(4, p.entries.size)
        val a = p.entries.first { it.id == "mutant-cloud/aisling" }
        assertEquals(listOf("m-vave-fm-1"), a.devices)      // "fm1" mapped to crate's device id
        assertEquals("https://mutant.cloud/shots/aisling.png?v=3a3cd6f2", a.images.first())
        assertEquals(PackageSource.Direct("https://github.com/stephencummins/fm1-aisling/releases/download/v1.13.1/aisling-1.13.1.fwsc"), a.packageSource)
        val fm202 = p.entries.first { it.id == "mutant-cloud/fm202" }
        assertEquals(listOf("synth", "groove"), fm202.kinds)
        val smk = p.entries.first { it.id == "mutant-cloud/fm1-animatek" }
        assertEquals(listOf("m-vave-smk-37-pro"), smk.devices)
        assertFalse("m-vave-fm-1" in smk.devices)
        val lab = p.entries.first { it.id == "mutant-cloud/fm1-lab-goodarziomeed-debug" }
        assertTrue(lab.pkgPath!!.startsWith("https://raw.githubusercontent.com/"))
        assertTrue(lab.chip.isNotEmpty())
        assertTrue(lab.beta.not())
    }

    @Test fun parsesMvaveOpen() {
        val p = parsed(mvaveSource, res("mvave.json"))
        assertEquals(5, p.entries.size)
        val fm1 = p.entries.first { it.id == "mvave-open/fm1" }
        assertEquals(listOf("m-vave-fm-1"), fm1.devices)
        assertEquals("FM-1_8000014", fm1.product)
        assertEquals(listOf("synth", "stock"), fm1.kinds)
        assertEquals("https://open.m-vave.com/assets/fm1/7e7b6d260163cdf9d716f7fab44f19be600edeffcd390de74370b83c917fd0c6.bin", (fm1.packageSource as PackageSource.Direct).url)
        val smk = p.entries.first { it.id == "mvave-open/pro" }
        assertEquals(listOf("m-vave-smk-37-pro"), smk.devices)
    }

    @Test fun parsesGithubReleases() {
        val source = FirmwareSource.github("https://github.com/Example/FM1-Demo.git")!!
        assertEquals("github:example/fm1-demo", source.id)
        assertEquals(SourceKind.GITHUB_RELEASES, source.kind)
        assertFalse(source.builtin)
        assertNull(FirmwareSource.github("not a repo"))
        assertNull(FirmwareSource.github("../.."))
        val p = SourceParsers.parseGitHubReleases(res("github-releases.json"), source)
        assertEquals(2, p.entries.size)                       // draft release skipped, non-.fwsc asset skipped
        val a = p.entries.first { it.version == "v1.2.0" }
        assertEquals("${source.id}/111", a.id)
        assertEquals("demo-1.2.0", a.name)
        assertEquals("a".repeat(64), a.sha256)
        assertEquals("https://api.github.com/repos/Example/FM1-Demo/releases/assets/111", a.pkgPath)
        assertEquals("Example/FM1-Demo", a.repo)
        assertEquals("2026-12-28", a.date)
        assertNull(a.product)
        val beta = p.entries.first { it.version == "v1.2.1" }
        assertTrue(beta.beta)
        assertEquals("d".repeat(64), beta.sha256)
        assertEquals("2026-12-29T11:00:00Z", p.updated)
    }

    @Test fun mergesHubAndOtherSourcesKeepingHubIds() {
        val hub = parsed(hubSource, hubJson)
        val awesome = parsed(awesomeSource, res("awesome.json"))
        val mutant = parsed(mutantSource, res("mutant.json"))
        val sources = listOf(hubSource, awesomeSource, mutantSource)
        val c = mergeCatalog(listOf(hubSource to hub, awesomeSource to awesome, mutantSource to mutant), infos(sources))

        // The hub's record stays canonical with its bare id, so old library entries keep pointing at it.
        val canon = c.fm1.first { it.name == "AISLING" }
        assertEquals("aisling", canon.id)
        assertEquals(HUB_SOURCE_ID, canon.sourceId)
        assertEquals(oldSha, canon.sha256)
        assertEquals(1, c.fm1.count { it.name == "AISLING" })         // one card, not three
        assertEquals(listOf("aisling"), c.fm1.filter { it.name == "AISLING" }.map { it.id })

        // Every different version is an offer; the same file from another source is not duplicated.
        val offers = c.offersOf("aisling")
        assertEquals(2, offers.size)
        val alt = offers.first { it.id != "aisling" }
        assertEquals("awesome-fm1/mutant-aisling", alt.id)
        assertEquals("awesome-fm1", alt.sourceId)
        assertEquals(newSha, alt.sha256)
        assertEquals("Awesome", c.badge(alt.sourceId))
        assertNull(c.badge(canon.sourceId))
        assertEquals(alt.sha256, c.newestOffer(canon)?.sha256)
        assertEquals(listOf(alt.id), c.otherOffers(canon).map { it.id })
        // "tfh-aisling" (same sha as the hub's old file) was folded into the hub record, not offered twice.
        assertTrue(c.offersOf("aisling").none { it.sha256 == oldSha && it.id != "aisling" })
        // A firmware only the other sources know is canonical under its qualified id.
        val fm202 = c.fm1.first { it.name == "FM-202" }
        assertEquals("mutant-cloud/fm202", fm202.id)
        assertNotNull(c.badge(fm202.sourceId))
        // Non-FM-1 devices never enter the FM-1 list.
        assertTrue(c.allEntries.none { "m-vave-smk-37-pro" in it.devices && "m-vave-fm-1" !in it.devices })
        assertEquals("Awesome", c.sources.first { it.id == "awesome-fm1" }.badge)
    }

    @Test fun updatesFindNewerVersionsFromAnySource() {
        val c = mergeCatalog(listOf(hubSource to parsed(hubSource, hubJson), awesomeSource to parsed(awesomeSource, res("awesome.json"))), infos(listOf(hubSource, awesomeSource)))
        val installed = InstallRecord("aisling", "AISLING", "1.13", "FM-1_353011300", oldSha, 1_000)

        // Favourite of the hub record, with the older version installed: the newer one from Awesome is an update.
        val fav = Library().flag("aisling", "fav", true, 999).installed(installed)
        val u = fav.updates(c).single()
        assertEquals("awesome-fm1/mutant-aisling", u.entry.id)
        assertEquals("1.13.1", u.entry.version)
        assertEquals("1.13", u.from)

        // What is on the unit gets updates even when it is not a favourite.
        assertEquals(listOf("awesome-fm1/mutant-aisling"), Library().installed(installed).updates(c).map { it.entry.id })

        // After installing the newer offer (even under its qualified id) there is nothing newer to offer.
        val newest = Library().installed(InstallRecord("awesome-fm1/mutant-aisling", "AISLING", "1.13.1", "FM-1_353011301", newSha, 2_000))
        assertTrue(newest.updates(c).isEmpty())

        // Neither marked nor on the unit: no update.
        val other = Library().installed(InstallRecord("aisling", "AISLING", "1.13", "FM-1_353011300", oldSha, 1_000))
            .installed(InstallRecord("x", "Other", "1", "FM-1_100", "e".repeat(64), 2_000))
        assertTrue(other.updates(c).none { it.entry.name == "AISLING" })
    }

    @Test fun aFirmwareOnlyInAnotherSourceKeepsItsQualifiedId() {
        val c = mergeCatalog(listOf(awesomeSource to parsed(awesomeSource, res("awesome.json"))), infos(listOf(awesomeSource)))
        val aisling = c.fm1.first { it.name == "AISLING" }
        assertEquals("awesome-fm1/mutant-aisling", aisling.id)
        assertEquals("awesome-fm1", aisling.sourceId)
        assertEquals("Awesome", c.badge(aisling.sourceId))
        assertEquals(1, c.fm1.count { it.name == "AISLING" })   // newest of the two Awesome records (1.13.1 over 1.13)
    }

    @Test fun codecRoundTripKeepsEveryOfferField() {
        val p = parsed(awesomeSource, res("awesome.json"))
        val back = ParsedCatalogCodec.decode(ParsedCatalogCodec.encode(p))
        assertEquals(p.entries, back.entries)
        assertEquals(p.updated, back.updated)
        assertEquals(p.attribution, back.attribution)
    }

    @Test fun repositoryCachesEachSourceSeparatelyAndSurvivesFailures() = runBlocking {
        val dir = kotlin.io.path.createTempDirectory("sources").toFile()
        var t = 1_000_000_000L
        // Sources are fetched in parallel (async), so the counter must be thread-safe: a plain HashMap
        // lost increments under load and made this test flaky in CI.
        val calls = java.util.concurrent.ConcurrentHashMap<String, Int>()
        var failAwesome = true
        var failMutant = false
        val repo = MultiCatalogRepository(dir, fetch = { s ->
            calls.merge(s.id, 1) { a, b -> a + b }
            when (s.id) {
                HUB_SOURCE_ID -> SourceParsers.parse(s, hubJson)
                "awesome-fm1" -> if (failAwesome) error("Awesome is down") else SourceParsers.parse(s, res("awesome.json"))
                "mutant-cloud" -> if (failMutant) error("Mutant is down") else SourceParsers.parse(s, res("mutant.json"))
                "mvave-open" -> SourceParsers.parse(s, res("mvave.json"))
                else -> ParsedCatalog(emptyList(), "", "")
            }
        }, now = { t })
        val sources = FirmwareSource.presets

        val first = repo.load(sources)!!
        // Awesome failed; the rest still work, and its error is reported without taking the catalog down.
        val awesomeInfo = first.sources.first { it.id == "awesome-fm1" }
        assertNotNull(awesomeInfo.error)
        assertEquals(0, awesomeInfo.count)
        assertEquals(1, first.sources.first { it.id == HUB_SOURCE_ID }.count)
        assertEquals(4, first.sources.first { it.id == "mutant-cloud" }.count)
        assertTrue(first.fm1.any { it.name == "AISLING" })
        assertTrue(first.fm1.any { it.name == "FM-202" })
        // One cache file per source, only for the ones that succeeded.
        assertTrue(java.io.File(dir, "sources/firmwarehub.json").exists())
        assertTrue(java.io.File(dir, "sources/mutant-cloud.json").exists())
        assertTrue(java.io.File(dir, "sources/mvave-open.json").exists())
        assertFalse(java.io.File(dir, "sources/awesome-fm1.json").exists())
        assertEquals(setOf(HUB_SOURCE_ID, "awesome-fm1", "mutant-cloud", "mvave-open", "awesome-third-party"), calls.keys)

        // Failed sources are retried on the next load even inside their interval; the successful
        // ones stay cached (this is what makes "Try again" work after a transient error).
        val before = calls.toMap()
        repo.load(sources)!!
        assertEquals((before["awesome-fm1"] ?: 0) + 1, calls["awesome-fm1"])
        assertEquals(before[HUB_SOURCE_ID], calls[HUB_SOURCE_ID])
        assertEquals(before["mutant-cloud"], calls["mutant-cloud"])

        // Nine hours later the 8-hour sources are due again, the hub (24 h) is not.
        t += 9 * FirmwareSource.HOUR
        failAwesome = false
        val again = repo.load(sources)!!
        assertEquals(1, calls[HUB_SOURCE_ID])
        assertEquals(3, calls["awesome-fm1"])
        assertEquals(2, calls["mutant-cloud"])
        assertNull(again.sources.first { it.id == "awesome-fm1" }.error)
        // Now both Awesome and Mutant know the newer AISLING; it is offered once.
        val aisling = again.fm1.first { it.name == "AISLING" }
        assertEquals(2, again.offersOf(aisling.id).size)

        // A forced refresh reads the non-hub sources but still respects the hub's once-a-day limit.
        t += 1_000L
        repo.load(sources, force = true)!!
        assertEquals(1, calls[HUB_SOURCE_ID])
        assertEquals(4, calls["awesome-fm1"])

        // Mutant breaks later: its last good cache is kept and its error is shown next to it.
        t += 9 * FirmwareSource.HOUR
        failMutant = true
        val broken = repo.load(sources, force = true)!!
        val mutantInfo = broken.sources.first { it.id == "mutant-cloud" }
        assertEquals("Mutant is down", mutantInfo.error)
        assertEquals(4, mutantInfo.count)
        assertTrue(broken.fm1.any { it.name == "FM-202" })   // still from cache

        // Switching a source off takes it out of the catalog and it is not fetched.
        val offCalls = calls.toMap()
        val mutantOff = sources.map { if (it.id == "mutant-cloud") it.copy(enabled = false) else it }
        val minus = repo.cached(mutantOff)!!
        assertTrue(minus.fm1.none { it.name == "FM-202" })
        assertEquals(false, minus.sources.first { it.id == "mutant-cloud" }.enabled)
        t += 30 * FirmwareSource.HOUR
        repo.load(mutantOff, force = true)
        assertEquals(offCalls["mutant-cloud"], calls["mutant-cloud"])
    }

    @Test fun failedHubIsRetriedOnNextLoadAndOnForce() = runBlocking {
        var t = 1_000L
        var calls = 0
        var fail = true
        val dir = kotlin.io.path.createTempDirectory("fm1-hub-retry").toFile()
        val repo = MultiCatalogRepository(dir, fetch = { s ->
            calls++
            if (fail) error("Firmware Hub is down") else SourceParsers.parse(s, hubJson)
        }, now = { t })
        val hubOnly = FirmwareSource.presets.map { if (it.isHub) it else it.copy(enabled = false) }

        assertNull(repo.load(hubOnly))
        assertEquals(1, calls)
        assertEquals("Firmware Hub is down", repo.state()[HUB_SOURCE_ID]?.error)

        // No time has passed and force is false: an explicit "Try again"/app restart retries the
        // failed hub instead of being locked out for the 24 h hub interval.
        fail = false
        val recovered = repo.load(hubOnly)!!
        assertEquals(2, calls)
        assertEquals(1, recovered.fm1.size)
        assertNull(repo.state()[HUB_SOURCE_ID]?.error)

        // Once the hub has succeeded, its daily read limit still holds even for force=true.
        repo.load(hubOnly, force = true)!!
        assertEquals(2, calls)
    }

    @Test fun hubAloneStaysTheDefaultSource() {
        val hub = FirmwareSource.preset(HUB_SOURCE_ID)!!
        assertTrue(hub.enabled)
        assertEquals(FirmwareSource.DAY, hub.minAgeMs)
        assertEquals("https://thefirmwarehub.com/catalog.json", hub.url)
        assertEquals(SourceKind.HUB, hub.kind)
        assertTrue(hub.isHub)
        // The other presets are real, enabled and point at fixed HTTPS hosts.
        assertTrue(FirmwareSource.presets.filter { it.id != HUB_SOURCE_ID }.all { it.enabled && it.url.startsWith("https://") })
        assertTrue(FirmwareSource.presets.map { it.id }.toSet() == setOf("firmwarehub", "awesome-fm1", "mutant-cloud", "mvave-open", "awesome-third-party"))
    }

    /**
     * Regression for the beta.10 CI flake: sources are fetched in parallel (async on Dispatchers.IO),
     * so counting fetches in a plain HashMap lost increments under load. The repository itself must
     * call every due source exactly once per load and merge the results deterministically.
     */
    @Test fun parallelLoadCallsEveryDueSourceExactlyOnce() = runBlocking {
        val dir = kotlin.io.path.createTempDirectory("sources-par").toFile()
        val sources = (1..12).map { i ->
            FirmwareSource("src-$i", "Src $i", "https://example.test/$i/catalog.json", SourceKind.GITHUB_RELEASES, "GitHub", builtin = false, minAgeMs = 0)
        }
        val calls = java.util.concurrent.ConcurrentHashMap<String, Int>()
        val repo = MultiCatalogRepository(dir, fetch = { s ->
            calls.merge(s.id, 1) { a, b -> a + b }
            Thread.sleep(5) // widen the race window: without thread-safe counting the old HashMap lost increments here
            ParsedCatalog(emptyList(), "Src ${s.id}", "")
        }, now = { 5_000_000L })
        val cat = repo.load(sources)!!
        assertEquals(12, cat.sources.size)
        for (s in sources) assertEquals(1, calls[s.id], "source ${s.id} must be fetched exactly once per load")
        // A second load inside the cache interval must not fetch any enabled source again.
        repo.load(sources)!!
        for (s in sources) assertEquals(1, calls[s.id], "cached source ${s.id} must not be refetched")
        dir.deleteRecursively()
    }

    /** While the load is in flight the repository exposes a consistent copy-on-write snapshot. */
    @Test fun concurrentLoadsDoNotBreakTheSharedCatalog() = runBlocking {
        val dir = kotlin.io.path.createTempDirectory("sources-co").toFile()
        val sources = (1..6).map { i ->
            FirmwareSource("par-$i", "Par $i", "https://example.test/$i/catalog.json", SourceKind.GITHUB_RELEASES, "GitHub", builtin = false, minAgeMs = 0)
        }
        val calls = java.util.concurrent.ConcurrentHashMap<String, Int>()
        val repo = MultiCatalogRepository(dir, fetch = { s ->
            calls.merge(s.id, 1) { a, b -> a + b }
            Thread.sleep(2)
            ParsedCatalog(emptyList(), "Src ${s.id}", "")
        }, now = { 7_000_000L })
        // Two concurrent loads: neither may throw (ConcurrentModificationException) and both finish.
        val results = arrayOfNulls<Catalog?>(2)
        val errors = arrayOfNulls<Throwable>(2)
        val threads = (0..1).map { i ->
            Thread {
                try {
                    results[i] = kotlinx.coroutines.runBlocking { repo.load(sources) }
                } catch (t: Throwable) {
                    errors[i] = t
                }
            }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        for (i in 0..1) errors[i]?.let { throw it }
        val first = results[0]
        val second = results[1]
        assertEquals(6, first!!.sources.size)
        assertEquals(6, second!!.sources.size)
        for (s in sources) {
            val n = calls[s.id] ?: 0
            assertTrue(n in 1..2, "source ${s.id} fetched $n times (must be 1..2, never lost)")
        }
        assertTrue(java.io.File(dir, "sources").listFiles()!!.size == 6, "one cache file per source")
        dir.deleteRecursively()
    }
}