package fm1.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Stage 1: wiki manuals (LOOM-8, FM-1, SHRUB) bundled in the APK, their parser/navigation, the
 * read cache, the citation check, the prompt outline and the eval question set.
 */
class ManualWikiTest {
    private fun assetsDir(): File = listOf("../app/src/main/assets/manuals", "app/src/main/assets/manuals")
        .map(::File).firstOrNull { it.isDirectory } ?: error("app/src/main/assets/manuals not found")

    private fun bundledTexts(): Map<String, String> =
        assetsDir().listFiles().orEmpty().filter { it.isFile && (it.name.endsWith(".md") || it.name == "index.json") }
            .associate { it.name to it.readText() }

    private fun bundledLibrary(): ManualLibrary =
        ManualLibrary(bundledTexts().filterKeys { it.endsWith(".md") }.values.map { ManualDoc.parse(it) })

    @Test fun bundledManualsParseWithStableIdsAndMetadata() {
        val texts = bundledTexts()
        val index = Json { ignoreUnknownKeys = true }.decodeFromString(ManualIndex.serializer(), texts["index.json"] ?: error("index.json"))
        assertEquals(1, index.schema)
        val docs = texts.filterKeys { it.endsWith(".md") }.values.map { ManualDoc.parse(it) }.associateBy { it.id }
        assertEquals(setOf("loom8", "shrub", "fm1"), docs.keys)
        for (m in index.manuals) {
            val d = docs[m.id] ?: error("index names ${m.id} but ${m.id}.md is missing")
            assertEquals(m.sections, d.sections.size, "${m.id}: index section count matches")
            assertEquals(m.version, d.version, "${m.id}: index version matches")
            assertTrue(d.title.isNotBlank() && d.short.isNotBlank() && d.tier.isNotBlank())
            for (s in d.sections) {
                assertTrue(Regex("[a-z0-9][a-z0-9-]*").matches(s.id), "${d.id}: section_id '${s.id}' is slug-stable")
                assertTrue(s.title.isNotBlank() && s.summary.isNotBlank() && s.body.isNotBlank(), "${d.id}/${s.id} complete")
            }
            for ((from, to) in d.aliases) assertTrue(d.sections.any { it.id == to }, "${d.id}: alias $from -> $to resolves")
        }
        val loom = docs.getValue("loom8")
        assertEquals("0.46", loom.version)
        assertTrue(loom.sections.map { it.id }.containsAll(listOf("midi", "encoders", "menu", "bank-kit", "slices", "lcp", "cheat-sheet", "scenes-song")))
        assertTrue(docs.getValue("shrub").section("appendix-c-cc-map") != null, "SHRUB CC map section present")
        assertTrue(docs.getValue("shrub").sections.map { it.id }.containsAll(listOf("midi-usb", "drums", "appendix-a-shortcuts")))
        assertEquals(6, docs.getValue("fm1").sections.size)
    }

    @Test fun parserRejectsBrokenManuals() {
        val good = "---\nid: x\ntitle: X guide\nversion: 1.0\ntier: test\n---\n# X guide\n\n## One {#one}\nSummary: s\nBody\n"
        assertEquals(1, ManualDoc.parse(good).sections.size)
        val cases = listOf(
            "no front matter" to "# X\n## A {#a}\nBody",
            "missing version" to "---\nid: x\ntitle: X\ntier: t\n---\n# X\n## A {#a}\nB",
            "duplicate section id" to "---\nid: x\ntitle: X\nversion: 1\ntier: t\n---\n# X\n## A {#a}\nB\n## B {#a}\nC",
            "dangling alias" to "---\nid: x\ntitle: X\nversion: 1\ntier: t\naliases:\n  old: missing\n---\n# X\n## A {#a}\nB",
            "empty body" to "---\nid: x\ntitle: X\nversion: 1\ntier: t\n---\n# X\n## A {#a}\n\n## B {#b}\nC",
        )
        for ((why, md) in cases) {
            assertTrue(runCatching { ManualDoc.parse(md) }.isFailure, "must reject: $why")
        }
    }

    @Test fun aliasesAndTitlesResolveToSections() {
        val lib = bundledLibrary()
        val loom = lib.resolve("LOOM-8") ?: error("LOOM-8 resolves")
        assertEquals("loom8", loom.id)
        assertEquals("midi", lib.section(loom, "tempo")?.id, "alias redirects to the MIDI section")
        assertEquals("midi", lib.section(loom, "MIDI, tempo and pattern length")?.id)
        assertEquals("midi", lib.section(loom, "midi")?.id)
        assertEquals("slices", lib.section(loom, "slice-engine")?.id)
        assertEquals("shrub", lib.resolve("shrub")?.id)
        assertEquals("fm1", lib.resolve("FM-1 guide")?.id)
        assertNull(lib.resolve("nonexistent"))
        assertNull(lib.section(loom, "no-such-section"))
        // Outlines keep one-line summaries, never the body.
        val o = lib.outline("loom8") ?: error("outline")
        assertTrue(o.entries.size >= 30)
        assertFalse(o.compact().contains("\n\n"), "outline is one line per section")
        assertTrue(o.entries.all { it.summary.length <= 160 })
    }

    @Test fun readPaginatesWithHasMoreAndReportsUnknownSections() {
        val lib = bundledLibrary()
        val small = lib.read("loom8", "steps", part = 0, maxChars = 600)
        assertTrue(small.ok && small.hasMore && small.parts > 1, "long section is split")
        assertTrue(small.text.length <= 600)
        assertEquals(0, small.part)
        assertContains(small.citation, "LOOM-8 guide → ")
        val last = lib.read("loom8", "steps", part = small.parts - 1, maxChars = 600)
        assertTrue(last.ok && !last.hasMore && last.part == small.parts - 1)
        val all = (0 until small.parts).joinToString("\n") { lib.read("loom8", "steps", it, 600).text }
        assertEquals(
            lib.section(lib.resolve("loom8")!!, "steps")!!.body.filter { !it.isWhitespace() },
            all.filter { !it.isWhitespace() },
            "parts reassemble the section (whitespace at chunk edges aside)",
        )
        val oob = lib.read("loom8", "steps", part = 99, maxChars = 600)
        assertFalse(oob.ok); assertContains(oob.error ?: "", "вне диапазона")
        val unknownManual = lib.read("boss", "steps")
        assertFalse(unknownManual.ok); assertContains(unknownManual.error ?: "", "boss")
        val unknownSection = lib.read("loom8", "zzz")
        assertFalse(unknownSection.ok); assertContains(unknownSection.error ?: "", "zzz")
    }

    @Test fun searchIsKeywordAndSubstringWithSnippets() {
        val lib = bundledLibrary()
        val r = lib.search("loom8", "tempo")
        assertTrue(r.ok && r.hits.isNotEmpty())
        assertEquals("midi", r.hits.first().sectionId, "exact title hit is ranked first")
        assertTrue(r.hits.all { it.snippet.isNotBlank() })
        assertTrue(r.hits.all { it.manualId == "loom8" })
        val and = lib.search("shrub", "factory CC map")
        assertTrue(and.hits.isNotEmpty() && and.hits.first().sectionId == "appendix-c-cc-map")
        val none = lib.search("loom8", "zzzznotfound")
        assertTrue(none.ok && none.hits.isEmpty() && none.total == 0)
        val blank = lib.search("loom8", "  ")
        assertFalse(blank.ok)
        val across = lib.search("", "LM8B")
        assertTrue(across.hits.any { it.manualId == "fm1" && it.sectionId == "backup-recovery" })
        assertTrue(lib.search("loom8", "program change", limit = 1).hits.size <= 1)
    }

    @Test fun readCacheEvictsByCountAndCharacters() {
        val cache = ManualReadCache(maxEntries = 3, maxChars = 1000)
        cache.put(ManualReadCache.Entry("a/1", "a", "1", "x".repeat(400)))
        cache.put(ManualReadCache.Entry("a/2", "a", "2", "x".repeat(400)))
        val got = cache.get("a/1")
        assertNotNull(got, "get touches entry")
        cache.put(ManualReadCache.Entry("a/3", "a", "3", "x".repeat(100)))
        assertEquals(listOf("a/2", "a/1", "a/3"), cache.keys, "LRU order after touch")
        cache.put(ManualReadCache.Entry("a/4", "a", "4", "x".repeat(700)))
        assertEquals(listOf("a/3", "a/4"), cache.keys, "eviction honours both count and character budget")
        assertTrue(cache.totalChars <= 1000)
        assertTrue(cache.evictions >= 2)
        assertNull(cache.get("a/2"))
    }

    @Test fun toolsServeOutlineReadAndSearchAndUseTheCache() = kotlinx.coroutines.runBlocking {
        val lib = bundledLibrary()
        val dev = Stage1FakeDevice()
        val set = AssistantToolSet(dev, manuals = lib, manualCache = ManualReadCache(maxEntries = 2, maxChars = 8_000))
        val outline = set.manualOutline.execute(Fm1ManualOutlineArgs("loom8"))
        val oj = Json.parseToJsonElement(outline).jsonObject
        assertTrue(oj["ok"]!!.jsonPrimitive.content.toBoolean())
        assertTrue(oj["sections"]!!.jsonArray.size >= 30)
        val all = set.manualOutline.execute(Fm1ManualOutlineArgs(""))
        assertTrue(Json.parseToJsonElement(all).jsonObject["manuals"]!!.jsonArray.size == 3)

        val first = set.manualRead.execute(Fm1ManualReadArgs("loom8", "tempo", part = 0, max_chars = 500))
        val fj = Json.parseToJsonElement(first).jsonObject
        assertTrue(fj["ok"]!!.jsonPrimitive.content.toBoolean())
        assertEquals("midi", fj["section_id"]!!.jsonPrimitive.content, "alias resolves on read")
        assertEquals("false", fj["cached"]!!.jsonPrimitive.content)
        assertTrue(fj["has_more"]!!.jsonPrimitive.content.toBoolean())
        assertTrue(fj["text"]!!.jsonPrimitive.content.length <= 500)
        assertContains(fj["citation"]!!.jsonPrimitive.content, "LOOM-8 guide → ")
        val second = Json.parseToJsonElement(set.manualRead.execute(Fm1ManualReadArgs("loom8", "midi", part = 1, max_chars = 500))).jsonObject
        assertEquals("true", second["cached"]!!.jsonPrimitive.content, "second part is served from the session cache")
        assertEquals(1, second["part"]!!.jsonPrimitive.content.toInt())

        val bad = Json.parseToJsonElement(set.manualRead.execute(Fm1ManualReadArgs("loom8", "zzz"))).jsonObject
        assertFalse(bad["ok"]!!.jsonPrimitive.content.toBoolean())
        assertContains(bad["error"]!!.jsonPrimitive.content, "zzz")

        val search = Json.parseToJsonElement(set.manualSearch.execute(Fm1ManualSearchArgs("shrub", "cutoff reverb", 4))).jsonObject
        assertTrue(search["ok"]!!.jsonPrimitive.content.toBoolean())
        assertTrue(search["hits"]!!.jsonArray.isNotEmpty())
        val hit = search["hits"]!!.jsonArray.first().jsonObject
        assertTrue(hit["section_id"]!!.jsonPrimitive.content.isNotBlank() && hit["snippet"]!!.jsonPrimitive.content.isNotBlank())

        val none = AssistantToolSet(dev, manuals = null)
        val no = Json.parseToJsonElement(none.manualOutline.execute(Fm1ManualOutlineArgs("loom8"))).jsonObject
        assertFalse(no["ok"]!!.jsonPrimitive.content.toBoolean())
        assertContains(no["error"]!!.jsonPrimitive.content, "мануалы не загружены")
        assertTrue(dev.mutations == 0, "manual tools never touch the FM-1")
    }

    @Test fun citationCheckPassesOnlyWhenQuoteIsInTheCitedSection() {
        val lib = bundledLibrary()
        val good = "Смена темпа: «On the HOME → Arrange page KNOB 1 sets the project tempo» [LOOM-8 guide → MIDI]."
        val rg = ManualCitations.check(good, lib)
        assertTrue(rg.ok && rg.cited, "real quote in the cited section passes: ${rg.note}")
        assertEquals("midi", rg.citations.single().sectionId)
        assertEquals("[LOOM-8 guide → MIDI]", rg.sources)

        val fabricated = "Темп меняется волшебной кнопкой «hold MAGIC and spin the SELECT wheel» [LOOM-8 guide → MIDI]."
        val rf = ManualCitations.check(fabricated, lib)
        assertFalse(rf.ok, "fabricated quote must be flagged")
        assertEquals("no_basis", rf.label)
        assertContains(rf.note, ManualCitations.NO_BASIS)
        assertFalse(rf.citations.single().quoteFound)

        val wrongSection = "Про «On the HOME → Arrange page KNOB 1 sets the project tempo» [LOOM-8 guide → Slices]."
        assertFalse(ManualCitations.check(wrongSection, lib).ok, "quote exists but not in the cited section")

        val unknown = "См. [LOOM-8 guide → Not A Section]"
        val ru = ManualCitations.check(unknown, lib)
        assertFalse(ru.ok); assertFalse(ru.citations.single().resolved)

        val plain = "Просто ответ без ссылок."
        val rp = ManualCitations.check(plain, lib)
        assertTrue(rp.ok && !rp.cited && rp.sources.isEmpty())

        // Resolves through the manual title, not the id, and through an alias/short title.
        val byAlias = "«KNOB 1» [LOOM-8 → tempo]"
        assertTrue(ManualCitations.check(byAlias, lib).ok)
        assertEquals(2, ManualCitations.parse("a [FM-1 guide → MIDI and USB] b [SHRUB guide → Appendix C]").size)
    }

    @Test fun promptCarriesCompactOutlineAndInstructionsWithinBudget() {
        val lib = bundledLibrary()
        val p = ManualPrompt.build(lib)
        assertContains(p, "fm1_manual_read")
        assertContains(p, "LOOM-8 guide → MIDI")
        assertContains(p, "## LOOM-8 guide v0.46")
        assertContains(p, "midi: MIDI, tempo and pattern length")
        assertContains(p, "## SHRUB guide v2.95")
        assertTrue(p.length < 7000, "prompt outline stays compact (${p.length} chars), never full sections")
        assertFalse(p.contains("On the HOME → Arrange page KNOB 1"), "no full section text in the prompt")
        val tight = ManualPrompt.build(lib, budget = 400)
        assertTrue(tight.length < p.length && tight.contains("ещё разделы"), "budget truncates with a hint to use manual_outline")
        assertEquals("", ManualPrompt.build(null))
        assertEquals("", ManualPrompt.build(ManualLibrary(emptyList())))
    }

    /** Eval set: every question is grounded in exactly one manual section (checked offline). */
    @Test fun evalQuestionsAreGroundedInTheCitedManualSection() {
        val raw = javaClass.classLoader.getResourceAsStream("manuals/eval.json")?.readBytes()?.toString(Charsets.UTF_8)
            ?: error("manuals/eval.json missing from jvmTest resources")
        val root = Json.parseToJsonElement(raw).jsonObject
        val items = root["items"]!!.jsonArray
        assertTrue(items.size >= 30, "eval set must have at least 30 questions, has ${items.size}")
        val lib = bundledLibrary()
        val ids = HashSet<String>()
        for (el in items) {
            val o = el.jsonObject
            val id = o.str("id"); val manual = o.str("manual"); val section = o.str("section")
            val keywords = o["keywords"]!!.jsonArray.map { it.jsonPrimitive.content }
            assertTrue(ids.add(id), "duplicate eval id $id")
            val doc = lib.resolve(manual) ?: error("$id: unknown manual $manual")
            val sec = doc.section(section) ?: error("$id: unknown section $section in ${doc.id}")
            val hay = ManualCitations.normalize(sec.title + " " + sec.summary + " " + sec.body)
            for (k in keywords) {
                assertTrue(ManualCitations.normalize(k) in hay, "$id: keyword '$k' is not in ${doc.id}/$sec.id")
            }
            // A grounded answer quoting the section verbatim passes the offline citation check…
            val sentence = quoteSentence(sec.body, keywords.first())
            val answer = o.str("question") + " — «" + sentence + "» " + doc.cite(sec)
            val report = ManualCitations.check(answer, lib)
            assertTrue(report.ok, "$id: grounded answer must pass: ${report.note}")
            // …and the same citation with an invented quote does not («нет опоры в мануале»).
            val fake = o.str("question") + " — «this sentence is not in any manual at all» " + doc.cite(sec)
            assertFalse(ManualCitations.check(fake, lib).ok, "$id: fabricated quote must be flagged")
        }
    }

    private fun JsonObject.str(name: String): String = (this[name] ?: error("missing $name")).jsonPrimitive.content

    /** A short quote from [body]: the sentence of the flattened section text that contains [keyword]. */
    private fun quoteSentence(body: String, keyword: String): String {
        val nk = ManualCitations.normalize(keyword)
        val flat = body.replace("\n", " ").replace(Regex("\\s+"), " ")
            .replace("**", "").replace("`", " ").trim()
        val parts = flat.split(Regex("(?<=[.!?])\\s+"))
        val whole = parts.firstOrNull { ManualCitations.normalize(it).contains(nk) }
            ?: flat.split(' ').joinToString(" ") { it }.let { f ->
                // Keyword may straddle a sentence split: take the window around it.
                val i = f.indexOf(keyword, ignoreCase = true).coerceAtLeast(0)
                f.substring((i - 60).coerceAtLeast(0), (i + 120).coerceAtMost(f.length))
            }
        return whole.take(180).trim()
    }
}

/** Minimal AssistantDevice for stage-1 tests: records mutations and answers LCP commands with OK. */
internal class Stage1FakeDevice(
    var snap: DeviceSnapshot = DeviceSnapshot(connected = true, firmware = "loom8", version = "0.47", transport = "usb", lcp = true),
    var lcp: LcpState = LcpState(),
) : AssistantDevice {
    var mutations = 0
    val commands = ArrayList<Pair<Int, List<Int>>>()
    override suspend fun connect(): DeviceSnapshot = snap
    override suspend fun disconnect() {}
    override suspend fun snapshot(): DeviceSnapshot = snap
    override suspend fun drainEvents(): List<AssistantEvent> = emptyList()
    override suspend fun press(id: Int, down: Boolean): Boolean { if (down) mutations++; return true }
    override suspend fun turn(encoder: Int, clicks: Int): Boolean { mutations++; return true }
    override suspend fun master(value: Int): Boolean { mutations++; return true }
    override suspend fun releaseAll() {}
    override suspend fun play(): Boolean { mutations++; return true }
    override suspend fun stop(): Boolean { mutations++; return true }
    override suspend fun setFirmware(fw: Fm1Firmware) {}
    override suspend fun lcpState(): LcpState = lcp
    override suspend fun lcpCommand(cmd: Int, args: IntArray, timeoutMs: Long): LcpCommandResult {
        commands += cmd to args.toList()
        if (!lcp.available) return LcpCommandResult(false, error = LCP_UNAVAILABLE)
        if (cmd != Lcp.CMD_TRANSPORT_SET && cmd != Lcp.CMD_SCENE_SELECT && cmd != Lcp.CMD_TEMPO_SET &&
            cmd != Lcp.CMD_PATTERN_SELECT && cmd != Lcp.CMD_SELECT_TRACK && cmd != Lcp.CMD_PARAM_SET) mutations++
        return LcpCommandResult(ok = true, ack = LcpReply.Ack(1, cmd, Lcp.ERR_OK, lcp.rev))
    }
}
