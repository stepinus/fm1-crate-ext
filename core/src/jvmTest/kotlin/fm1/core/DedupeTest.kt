package fm1.core

import kotlin.test.*

class DedupeTest {
    private val hubSource = FirmwareSource.preset(HUB_SOURCE_ID)!!
    private val awesomeSource = FirmwareSource.preset("awesome-fm1")!!
    private val mutantSource = FirmwareSource.preset("mutant-cloud")!!

    private val shaA = "d31d8437c89b3f9b4b8954c12d85c8713ed2bf5e19086389927b149e451bb7a3"
    private val shaB = "b1ca6d6ccf45260632b406f759f68b78c73d22e41e1d6c3afd614662107e27e0"
    private val shaC = "c1ca6d6ccf45260632b406f759f68b78c73d22e41e1d6c3afd614662107e27e1"

    private fun entry(
        id: String, name: String, author: String = "HijolGit", version: String? = "2.4",
        sha: String = shaA, repo: String? = "HijolGit/Anemoia", date: String = "2026-12-14",
        sourceId: String = HUB_SOURCE_ID,
    ) = CatalogEntry(
        id = id, name = name, author = author, kind = "synth", what = "", version = version, date = date,
        license = "MIT", pkgPath = "https://example.test/$id.fwsc", product = "FM-1_2636642", size = 1_000L,
        sha256 = sha, chip = "any", beta = false, linkOnly = false, externalInstall = false,
        installPage = null, repo = repo, editor = null, play = null, site = null, release = null,
        devices = listOf("m-vave-fm-1"), published = date, sourceId = sourceId,
    )

    private fun infos(sources: List<FirmwareSource>) = sources.map {
        CatalogSourceInfo(it.id, it.name, it.badge, it.kind, it.url, it.enabled, it.builtin, it.minAgeMs, null, null, null, 0, null)
    }

    private fun merge(vararg pairs: Pair<FirmwareSource, List<CatalogEntry>>): Catalog =
        mergeCatalog(pairs.map { (s, e) -> s to ParsedCatalog(e) }, infos(pairs.map { it.first }))

    @Test fun foldsDiacriticsLookalikesAndPunctuation() {
        assertEquals("anemoia", normalizeFirmwareName("Anemoïa"))
        assertEquals("anemoia", normalizeFirmwareName("anemoi\u0430"))       // Cyrillic а
        assertEquals("anemoia", normalizeFirmwareName("Anemo\u0457a"))       // Cyrillic ї
        assertEquals("anemoia", normalizeFirmwareName("Anemoi\u0308a"))      // i + combining diaeresis
        assertEquals("anemoia", normalizeFirmwareName("  ANEMOIA!!  "))
        assertEquals("coqui", normalizeFirmwareName("COQUÍ"))
        assertEquals("compas", normalizeFirmwareName("Compás"))
        assertEquals("vallee", normalizeFirmwareName("Vallée"))
        assertEquals("dog 5", normalizeFirmwareName("DØG-5"))
        assertEquals("schema sound 1", normalizeFirmwareName("Schéma Sound-1"))
        assertEquals("sizhu", normalizeFirmwareName("Si\u200BZhu"))         // zero-width space
        assertEquals("anemoia", normalizeFirmwareName("Ａｎｅｍｏｉａ"))     // full width
        assertEquals("strasse", normalizeFirmwareName("Straße"))
        // Idempotent and empty-safe.
        val once = normalizeFirmwareName("Anemoïa — FM-1")
        assertEquals(once, normalizeFirmwareName(once))
        assertEquals("", normalizeFirmwareName("  ---  "))
        assertEquals("1.13.1", normalizeFirmwareVersion("v1.13.1"))
        assertEquals("1.13.1", normalizeFirmwareVersion(" V1.13.1 "))
        assertEquals("2.4", normalizeFirmwareVersion("2.4"))
    }

    @Test fun anemoiaSpellingsFromRealSourcesAreOneCardWithHubCanonical() {
        // The real records: hub "Anemoïa"/anemoa, Awesome and Mutant "Anemoia" (same sha), plus an alternate id.
        val hub = entry("anemoa", "Anemoïa", sourceId = HUB_SOURCE_ID)
        val hubAlias = entry("anemoia-alt", "Anemoia", sourceId = HUB_SOURCE_ID)
        val aw = entry("awesome-fm1/mutant-anemoia", "Anemoia", sourceId = "awesome-fm1")
        val mu = entry("mutant-cloud/anemoia", "Anemoia", sourceId = "mutant-cloud")
        val c = merge(hubSource to listOf(hub, hubAlias), awesomeSource to listOf(aw), mutantSource to listOf(mu))

        assertEquals(1, c.fm1.size)
        val canon = c.fm1.single()
        assertEquals("anemoa", canon.id)
        assertEquals(HUB_SOURCE_ID, canon.sourceId)
        assertEquals("Anemoïa", canon.name)
        // Same sha from other sources is folded into the hub record, not offered twice.
        assertEquals(listOf("anemoa"), c.offersOf("anemoa").map { it.id })
        // But ids of dropped duplicates still resolve to the same firmware (old library marks keep working).
        assertEquals(listOf("anemoa"), c.offersOf("awesome-fm1/mutant-anemoia").map { it.id })
        assertEquals(listOf("anemoa"), c.offersOf("mutant-cloud/anemoia").map { it.id })
        assertEquals(listOf("anemoa"), c.offersOf("anemoia-alt").map { it.id })
    }

    @Test fun differentVersionOfSameNameStaysAnOfferAndHubStaysCanonical() {
        val hubOld = entry("anemoa", "Anemoïa", version = "2.4", sha = shaA, date = "2026-12-14", sourceId = HUB_SOURCE_ID)
        val awNew = entry("awesome-fm1/anemoia-2.5", "Anemoia", version = "2.5", sha = shaB, date = "2026-12-20", sourceId = "awesome-fm1")
        val muCyr = entry("mutant-cloud/anemoi\u0430", "Anemoi\u0457a", version = "2.5", sha = shaB, date = "2026-12-20", sourceId = "mutant-cloud")
        val c = merge(hubSource to listOf(hubOld), awesomeSource to listOf(awNew), mutantSource to listOf(muCyr))

        assertEquals(1, c.fm1.size)
        val canon = c.fm1.single()
        assertEquals("anemoa", canon.id)
        assertEquals(HUB_SOURCE_ID, canon.sourceId)
        assertEquals(2, c.offersOf("anemoa").size)                    // 2.4 and 2.5, not collapsed
        assertEquals(canon.id, c.offersOf("anemoa").first().id)        // canonical leads
        assertEquals(listOf("awesome-fm1/anemoia-2.5"), c.otherOffers(canon).map { it.id })
        assertEquals(shaB, c.newestOffer(canon)?.sha256)
        // Old alternate id still resolves.
        assertEquals(canon.id, c.offersOf("mutant-cloud/anemoi\u0430").first().id)
    }

    @Test fun sameShaWithDifferentNamesIsOneGroup() {
        // Same file published under two names / repositories (e.g. Felucca 8 Patterns and Argo on the hub).
        val a = entry("felucca8", "Felucca 8 Patterns", repo = "echoe/Felucca_8_patterns", version = "1.9.3", sha = shaA, date = "2026-11-01")
        val b = entry("argo", "Argo", repo = "echoe/argo_fm1", version = "1.9.3", sha = shaA, date = "2026-11-01")
        val c = merge(hubSource to listOf(a, b))

        assertEquals(1, c.fm1.size)
        assertEquals("argo", c.fm1.single().id)                 // deterministic tie: id asc
        assertEquals(listOf("argo"), c.offersOf("argo").map { it.id })
        assertEquals(listOf("argo"), c.offersOf("felucca8").map { it.id })
    }

    @Test fun sameVersionAndNameWithDifferentShaJoinsByAuthorOrRepo() {
        // Repacked/rebuilt file, same version and name, author and repo spelled differently or missing.
        val hub = entry("anemoa", "Anemoïa", version = "2.4", sha = shaA, date = "2026-12-14", repo = "HijolGit/Anemoia")
        val repacked = entry("awesome-fm1/anemoia-repack", "Anemoia", version = "v2.4", sha = shaB, date = "2026-12-14", repo = null, sourceId = "awesome-fm1")
        val c = merge(hubSource to listOf(hub), awesomeSource to listOf(repacked))

        assertEquals(1, c.fm1.size)
        assertEquals("anemoa", c.fm1.single().id)
        assertEquals(2, c.offersOf("anemoa").size)
        assertEquals(setOf(shaA, shaB), c.offersOf("anemoa").mapNotNull { it.sha256 }.toSet())
    }

    @Test fun sameAuthorAndNameWithMissingRepoAndDifferentVersionIsOneCard() {
        // Real shape: hub S1Vave 3.0.1 with repo, Awesome S1Vave 3.0 with no repo, same author.
        val hub = entry("s1vave", "S1Vave", author = "Andrew GG", version = "3.0.1", sha = shaA, repo = "AndrewGG88/S1Vave", date = "2026-12-29")
        val aw = entry(
            "awesome-fm1/s1vave", "S1Vave", author = "Andrew GG", version = "3.0", sha = shaB, repo = null,
            date = "2026-12-27", sourceId = "awesome-fm1",
        )
        val c = merge(hubSource to listOf(hub), awesomeSource to listOf(aw))

        assertEquals(1, c.fm1.size)
        assertEquals("s1vave", c.fm1.single().id)
        assertEquals(2, c.offersOf("s1vave").size)
        assertEquals(listOf("s1vave", "awesome-fm1/s1vave"), c.offersOf("s1vave").map { it.id })
    }

    @Test fun genuinelyDifferentFirmwaresAreNotMerged() {
        // Two products by the same author in the same repository, same version: different names, different files.
        val a = entry("prod-a", "Anemoia", version = "1.0", sha = shaA, repo = "author/repo")
        val b = entry("prod-b", "Breeze", version = "1.0", sha = shaB, repo = "author/repo")
        // Different versions, different files, different names.
        val old = entry("old", "Old Synth", version = "1.0", sha = shaC, repo = "author/old")
        val new = entry("new", "New Synth", version = "2.0", sha = "d".repeat(64), repo = "author/new")
        val c = merge(hubSource to listOf(a, b, old, new))

        assertEquals(4, c.fm1.size)
        assertEquals(listOf("prod-a"), c.offersOf("prod-a").map { it.id })
        assertEquals(listOf("prod-b"), c.offersOf("prod-b").map { it.id })
        assertEquals(listOf("old"), c.offersOf("old").map { it.id })
        assertEquals(listOf("new"), c.offersOf("new").map { it.id })
    }

    @Test fun mergeIsDeterministicAndIdempotent() {
        val hub = entry("anemoa", "Anemoïa", sha = shaA, date = "2026-12-14")
        val aw = entry("awesome-fm1/mutant-anemoia", "Anemoia", sha = shaA, date = "2026-12-14", sourceId = "awesome-fm1")
        val awNew = entry("awesome-fm1/anemoia-2.5", "Anemoia", version = "2.5", sha = shaB, date = "2026-12-20", sourceId = "awesome-fm1")
        val mu = entry("mutant-cloud/anemoia", "Anemoia", sha = shaA, date = "2026-12-14", sourceId = "mutant-cloud")

        val c1 = merge(hubSource to listOf(hub), awesomeSource to listOf(aw, awNew), mutantSource to listOf(mu))
        val c2 = merge(hubSource to listOf(hub), awesomeSource to listOf(aw, awNew), mutantSource to listOf(mu))
        val c3 = merge(hubSource to listOf(hub), mutantSource to listOf(mu), awesomeSource to listOf(aw, awNew))

        assertEquals(c1.entries, c2.entries)
        assertEquals(c1.allEntries, c2.allEntries)
        assertEquals(c1.entries.map { it.id }, c3.entries.map { it.id })
        assertEquals(c1.offersOf("anemoa").map { it.id }, c3.offersOf("anemoa").map { it.id })
        // Canonical is hub and its id is unqualified; merge output fed back changes nothing.
        assertEquals("anemoa", c1.entries.single().id)
    }
}
