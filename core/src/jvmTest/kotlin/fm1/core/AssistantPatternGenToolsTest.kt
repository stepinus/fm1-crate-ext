package fm1.core

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Offline tests for Magenta pattern generation (stage 3b): fm1_pattern_generate validation
 * (style -> temperature, bars 1..2, seed), fake generator, masks 9x16, generated pattern store,
 * honest errors, MagentaModelStore manifest/fake fetch, and applying a generated pattern through
 * fm1_template_apply (confirm=false = plan without any LCP/device access; confirm=true = reads
 * current drum steps, toggles ONLY differing steps, reads back and verifies, 1 budget op).
 */
class AssistantPatternGenToolsTest {
    private class NoopDevice : AssistantDevice {
        var touches = 0
        override suspend fun connect(): DeviceSnapshot { touches++; return DeviceSnapshot() }
        override suspend fun disconnect() { touches++ }
        override suspend fun snapshot(): DeviceSnapshot { touches++; return DeviceSnapshot() }
        override suspend fun drainEvents(): List<AssistantEvent> = emptyList()
        override suspend fun press(id: Int, down: Boolean): Boolean { touches++; return false }
        override suspend fun turn(encoder: Int, clicks: Int): Boolean { touches++; return false }
        override suspend fun master(value: Int): Boolean { touches++; return false }
        override suspend fun releaseAll() { touches++ }
        override suspend fun play(): Boolean { touches++; return false }
        override suspend fun stop(): Boolean { touches++; return false }
        override suspend fun setFirmware(fw: Fm1Firmware) { touches++ }
    }

    /** Fake LCP device: drum steps of track 0, page 0 in [masks]; records every LCP command. */
    private class FakeDrumDevice(initial: Map<Int, Int>) : AssistantDevice {
        val masks = initial.toMutableMap()
        val commands = ArrayList<Triple<Int, IntArray, Long>>()
        var drumReads = 0
        var touches = 0
        var available = true
        var rejectToggle = false
        var kit0 = 0
        var lastUpdate = 0L
        var drumSeq = 0L
        var bumpOnRead = true
        /** When false, lcpAwait never produces a fresh state -> readPage must reject the stale cache. */
        var eventuallyFresh = true

        override suspend fun connect(): DeviceSnapshot = DeviceSnapshot(connected = true, firmware = "loom8")
        override suspend fun disconnect() {}
        override suspend fun snapshot(): DeviceSnapshot = DeviceSnapshot(connected = true, firmware = "loom8", lcp = available)
        override suspend fun drainEvents(): List<AssistantEvent> = emptyList()
        override suspend fun press(id: Int, down: Boolean): Boolean { touches++; return false }
        override suspend fun turn(encoder: Int, clicks: Int): Boolean { touches++; return false }
        override suspend fun master(value: Int): Boolean { touches++; return false }
        override suspend fun releaseAll() {}
        override suspend fun play(): Boolean = false
        override suspend fun stop(): Boolean = false
        override suspend fun setFirmware(fw: Fm1Firmware) {}

        private fun state() = LcpState(
            available = available,
            tracks = mapOf(0 to LcpReply.TrackInfo(1, 0, 13, 0, 0, 0, 0, 0, 0, 0, "Drums", kit0)),
            drumSteps = if (available) mapOf("0:0" to LcpDrumPage(0, 0, 16, masks.toMap())) else emptyMap(),
            lastUpdate = lastUpdate,
            drumSeq = drumSeq,
        )

        override suspend fun lcpState(): LcpState = state()

        override suspend fun lcpCommand(cmd: Int, args: IntArray, timeoutMs: Long): LcpCommandResult {
            commands += Triple(cmd, args, timeoutMs)
            if (!available) return LcpCommandResult(ok = false, error = LCP_UNAVAILABLE)
            return when (cmd) {
                Lcp.CMD_DRUM_STEPS_GET -> {
                    drumReads++
                    if (bumpOnRead) { lastUpdate++; drumSeq++ }
                    LcpCommandResult(ok = true, ack = LcpReply.Ack(1, cmd, Lcp.ERR_OK, 1))
                }
                Lcp.CMD_DRUM_STEP_TOGGLE -> {
                    if (rejectToggle) return LcpCommandResult(ok = true, ack = LcpReply.Ack(1, cmd, 2, 1))
                    val trk = args[0]
                    val sound = args[1]
                    val step = args[2] or (args[3] shl 7)
                    if (trk != 0 || sound !in 0..10 || step !in 0..15) return LcpCommandResult(ok = true, ack = LcpReply.Ack(1, cmd, 2, 1))
                    masks[sound] = (masks[sound] ?: 0) xor (1 shl step)
                    LcpCommandResult(ok = true, ack = LcpReply.Ack(1, cmd, Lcp.ERR_OK, 1))
                }
                else -> LcpCommandResult(ok = true, ack = LcpReply.Ack(1, cmd, Lcp.ERR_OK, 1))
            }
        }

        override suspend fun lcpAwait(timeoutMs: Long, predicate: (LcpState) -> Boolean): LcpState? {
            state().takeIf(predicate)?.let { return it }
            if (!eventuallyFresh) return null
            // Simulated async reply arriving while awaiting: lastUpdate/drumSeq bump, then the predicate holds.
            lastUpdate++; drumSeq++
            return state().takeIf(predicate)
        }
    }

    private class FakeGen(var reply: (PatternGenerateRequest) -> PatternGenerateResult) : PatternGenerator {
        val requests = ArrayList<PatternGenerateRequest>()
        override suspend fun generate(request: PatternGenerateRequest): PatternGenerateResult {
            requests += request
            return reply(request)
        }
    }

    private fun dir(name: String): File = File("build/tmp/pattern-gen-test-$name-${System.nanoTime()}").apply { mkdirs() }

    private val basicMasks = mapOf(
        "kick" to MagentaPattern.maskBits(List(16) { if (it % 4 == 0) 1 else 0 }),          // 0,4,8,12
        "snare" to MagentaPattern.maskBits(List(16) { if (it == 4 || it == 12) 1 else 0 }),  // 4,12
        "hat_closed" to MagentaPattern.maskBits(List(16) { if (it % 4 == 2) 1 else 0 }),     // 2,6,10,14
        "hat_open" to 0, "tom_low" to 0, "tom_mid" to 0, "tom_high" to 0, "crash" to 0, "ride" to 0,
    )

    private fun okGen(masks: Map<String, Int> = basicMasks, note: String? = "seed note") =
        FakeGen { PatternGenerateResult(ok = true, masks = masks, seedNote = note) }

    private fun set(
        gen: PatternGenerator?,
        store: GeneratedPatternStore = GeneratedPatternStore(null),
        device: AssistantDevice = NoopDevice(),
        maxOps: Int = AssistantToolSet.DEFAULT_MAX_OPS,
    ) = AssistantToolSet(device, maxOps = maxOps, patternGenerator = gen, patternStore = store)

    // ---------- fm1_pattern_generate ----------

    @Test fun styleMapsToTemperatureAndUnknownStyleIsHonest() = runBlocking {
        val gen = okGen()
        val toolSet = set(gen)
        val expected = mapOf("minimal" to 0.4, "groove" to 0.5, "hypnotic" to 0.6, "busy" to 0.75, "techno" to 0.75)
        for ((style, temp) in expected) {
            val out = toolSet.patternGenerate.execute(Fm1PatternGenerateArgs(style = style))
            assertTrue(out.contains("\"ok\":true"), out)
            assertEquals(temp, gen.requests.last().temperature, 1e-9)
            assertEquals(style, gen.requests.last().style)
            assertEquals(1, gen.requests.last().bars, "default bars = 1")
            assertEquals(0L, gen.requests.last().seed, "default seed = 0")
        }
        assertTrue(toolSet.patternGenerate.execute(Fm1PatternGenerateArgs(style = " MINIMAL ")).contains("\"ok\":true"), "style is trimmed/lowercased")
        assertEquals(0.4, gen.requests.last().temperature, 1e-9)

        val before = gen.requests.size
        val bad = toolSet.patternGenerate.execute(Fm1PatternGenerateArgs(style = "polka"))
        assertTrue(bad.contains("неизвестный style"), bad)
        for (s in expected.keys) assertTrue(bad.contains(s), "allowed style $s listed: $bad")
        assertEquals(before, gen.requests.size, "invalid style never calls the generator")
    }

    @Test fun barsAndSeedValidateAndForwardToGenerator() = runBlocking {
        val gen = okGen()
        val toolSet = set(gen)
        val out = toolSet.patternGenerate.execute(Fm1PatternGenerateArgs(style = "hypnotic", bars = 2, seed = 1234567890123L))
        val json = Json.parseToJsonElement(out).jsonObject
        assertTrue(json["ok"]!!.jsonPrimitive.boolean)
        assertEquals(2, json["bars"]!!.jsonPrimitive.int)
        assertEquals(1234567890123L, json["seed"]!!.jsonPrimitive.content.toLong())
        assertEquals(2, gen.requests.single().bars)
        assertEquals(1234567890123L, gen.requests.single().seed)
        assertEquals(0.6, json["temperature"]!!.jsonPrimitive.double, 1e-9)

        val before = gen.requests.size
        for (bars in listOf(0, 3, -1)) {
            val bad = toolSet.patternGenerate.execute(Fm1PatternGenerateArgs(style = "groove", bars = bars))
            assertTrue(bad.contains("bars"), "bars=$bars rejected: $bad")
            assertTrue(bad.contains("1 или 2"), bad)
        }
        assertEquals(before, gen.requests.size, "invalid bars never call the generator")
    }

    @Test fun generatesNineBySixteenMasksSavesStoreAndHintsApply() = runBlocking {
        val d = NoopDevice()
        val store = GeneratedPatternStore(dir("store"))
        val gen = okGen()
        val toolSet = set(gen, store, d)
        val out = toolSet.patternGenerate.execute(Fm1PatternGenerateArgs(style = "groove", seed = 7))
        assertEquals(0, d.touches, "pattern generation never touches the FM-1")
        val json = Json.parseToJsonElement(out).jsonObject
        assertTrue(json["ok"]!!.jsonPrimitive.boolean)
        val id = json["id"]!!.jsonPrimitive.content
        assertTrue(id.matches(Regex("magenta-[0-9a-f-]{36}")), "generated id: $id")
        assertEquals("groove", json["style"]!!.jsonPrimitive.content)
        assertEquals(0.5, json["temperature"]!!.jsonPrimitive.double, 1e-9)
        assertEquals(1, json["bars"]!!.jsonPrimitive.int)
        assertEquals(7L, json["seed"]!!.jsonPrimitive.content.toLong())
        val classes = json["classes"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(MagentaPattern.CLASSES, classes)
        assertEquals(9, classes.size)
        val masks = json["masks"]!!.jsonObject
        assertEquals(MagentaPattern.CLASSES.toSet(), masks.keys)
        for (c in MagentaPattern.CLASSES) {
            val steps = masks[c]!!.jsonArray.map { it.jsonPrimitive.int }
            assertEquals(16, steps.size, "class $c has 16 steps")
            assertTrue(steps.all { it == 0 || it == 1 }, "class $c is binary: $steps")
        }
        assertEquals(MagentaPattern.stepsOf(basicMasks.getValue("kick")), masks["kick"]!!.jsonArray.map { it.jsonPrimitive.int })
        assertEquals(10, json["stepsOn"]!!.jsonPrimitive.int, "4 kick + 2 snare + 4 hat_closed = 10")
        assertEquals(0, json["kit"]!!.jsonObject["kick"]!!.jsonObject["sound"]!!.jsonPrimitive.int)
        assertEquals(8, json["kit"]!!.jsonObject["tom_high"]!!.jsonObject["sound"]!!.jsonPrimitive.int)
        assertEquals(5, json["kit"]!!.jsonObject["hat_open"]!!.jsonObject["sound"]!!.jsonPrimitive.int)
        assertEquals(10, json["kit"]!!.jsonObject["crash"]!!.jsonObject["sound"]!!.jsonPrimitive.int)
        val hint = json["hint"]!!.jsonPrimitive.content
        assertTrue(hint.contains("fm1_template_apply") && hint.contains(id), hint)
        assertTrue(hint.contains("confirm"), hint)
        assertEquals("seed note", json["seedNote"]!!.jsonPrimitive.content)

        val saved = store.load(id)
        assertNotNull(saved, "pattern saved in the store")
        assertEquals(classes, saved.classes)
        assertEquals(basicMasks, saved.masks)
        assertEquals("groove", saved.style)
        assertEquals(7L, saved.seed)
        assertTrue(toolSet.traces.size == 1 && toolSet.traces.single().tool == "fm1_pattern_generate")
        assertTrue(toolSet.traces.single().result.length <= 4000)
    }

    @Test fun generatorErrorsMissingModelAndNoGeneratorAreHonest() = runBlocking {
        val store = GeneratedPatternStore(null)
        val missing = set(FakeGen {
            PatternGenerateResult(ok = false, error = "Модель Magenta drums не скачана. Скачай модель в настройках: Settings → Assistant → Генеративные модели → «Скачать Magenta drums (18.5 МБ)».")
        }, store)
        val out = missing.patternGenerate.execute(Fm1PatternGenerateArgs(style = "minimal"))
        assertTrue(out.contains("Модель Magenta drums не скачана"), out)
        assertTrue(out.contains("Скачать Magenta drums"), out)
        assertFalse(out.contains("\"ok\":true"), out)

        val thrown = set(FakeGen { throw IllegalStateException("WebView недоступен на устройстве") }, store)
        val t = thrown.patternGenerate.execute(Fm1PatternGenerateArgs(style = "minimal"))
        assertTrue(t.contains("WebView недоступен"), t)
        assertFalse(t.contains("\"ok\":true"), t)

        val timeout = set(FakeGen { PatternGenerateResult(ok = false, error = "таймаут движка Magenta (120 с)") }, store)
        assertTrue(timeout.patternGenerate.execute(Fm1PatternGenerateArgs(style = "minimal")).contains("таймаут движка Magenta"))

        val partial = set(FakeGen { PatternGenerateResult(ok = true, masks = mapOf("kick" to 1)) }, store)
        val p = partial.patternGenerate.execute(Fm1PatternGenerateArgs(style = "minimal"))
        assertTrue(p.contains("не вернул классы") && p.contains("snare"), p)

        val none = set(null, store).patternGenerate.execute(Fm1PatternGenerateArgs(style = "minimal"))
        assertTrue(none.contains("недоступен"), none)
        assertTrue(none.contains("Генеративные модели"), none)
        assertTrue(store.load("magenta-00000000-0000-0000-0000-000000000000") == null, "no pattern saved on failures")
    }

    @Test fun patternValuesAndKitMappingMergesToms() {
        assertEquals(listOf(1, 0, 0, 0), MagentaPattern.stepsOf(1).take(4))
        assertEquals(0b1001, MagentaPattern.maskBits(listOf(1, 0, 0, 1)))
        assertEquals(0, MagentaPattern.maskBits(List(20) { 0 }), "extra steps beyond 16 ignored")
        assertEquals(0, MagentaPattern.maskBits(List(16) { 0 }))
        assertEquals(listOf("kick", "snare", "hat_closed", "hat_open", "tom_low", "tom_mid", "tom_high", "crash", "ride"), MagentaPattern.CLASSES)
        assertEquals(9, MagentaPattern.CLASSES.size)
        assertEquals(11, MagentaPattern.KIT_SOUNDS.size, "11 FM-1 kit sounds")
        for (c in MagentaPattern.CLASSES) {
            val s = MagentaPattern.KIT_MAP.getValue(c)
            assertTrue(s in 0..10, "class $c maps to a real kit sound: $s")
            assertTrue(MagentaPattern.MAPPING_NOTES[c]!!.isNotBlank())
        }
        val merged = MagentaPattern.kitTargets(mapOf("tom_mid" to 0b0010, "tom_high" to 0b0100, "kick" to 0b0001))
        assertEquals(mapOf(0 to 0b0001, 1 to 0, 2 to 0, 4 to 0, 5 to 0, 7 to 0, 8 to 0b0110, 10 to 0).toSortedMap(), merged, "tom_mid and tom_high merge by OR into tom 8; all mapped kit sounds listed")
        assertEquals(3, MagentaPattern.totalOn(mapOf("kick" to 0b0101, "snare" to 0b0010)))
        assertNull(MagentaPattern.temperature("polka"))
        assertEquals(0.75, MagentaPattern.temperature("techno"))
    }

    @Test fun patternStoreRoundTripsOnDiskRejectsBadIdsAndCorruptFiles() {
        val d = dir("disk")
        val store = GeneratedPatternStore(d)
        val p = GeneratedPattern(id = store.newId(), style = "techno", temperature = 0.75, bars = 2, seed = 42, masks = basicMasks, createdAt = 1)
        store.save(p)
        assertTrue(File(d, "${p.id}.json").isFile, "saved as <id>.json")
        val other = GeneratedPatternStore(d)
        assertEquals(p, other.load(p.id), "reads back from disk in a fresh store")
        assertNull(other.load("../../etc/passwd"), "path traversal rejected")
        assertNull(other.load("not-magenta"))
        assertNull(other.load("magenta-"))
        saveWithoutCheck(File(d, "magenta-corrupt.json"), "{not json")
        assertNull(other.load("magenta-corrupt"), "damaged file reads as null")
        val mem = GeneratedPatternStore(null)
        val pp = p.copy(id = mem.newId())
        mem.save(pp)
        assertEquals(pp, mem.load(pp.id))
    }

    private fun saveWithoutCheck(f: File, text: String) {
        f.writeText(text)
    }

    @Test fun drumsEdgeEngineInToolGeneratesStoresPlansAndAppliesThroughTemplateApply() = runBlocking {
        val store = GeneratedPatternStore(null)
        val toolSet = set(null, store, NoopDevice())
        val out = toolSet.patternGenerate.execute(
            Fm1PatternGenerateArgs(style = "rock", engine = "drumsedge", bpm = 96.0, heat = 0.9, fill = false, bar = 1, seed = 1)
        )
        val json = Json.parseToJsonElement(out).jsonObject
        assertTrue(json["ok"]!!.jsonPrimitive.boolean, out.take(300))
        val id = json["id"]!!.jsonPrimitive.content
        assertTrue(id.matches(Regex("drumsedge-[0-9a-f-]{36}")), "drums edge id: $id")
        assertEquals("drumsedge", json["engine"]!!.jsonPrimitive.content)
        assertEquals("rock", json["style"]!!.jsonPrimitive.content)
        assertEquals(96.0, json["bpm"]!!.jsonPrimitive.double, 1e-9)
        assertEquals(0.9, json["heat"]!!.jsonPrimitive.double, 1e-9)
        assertEquals(1, json["bar"]!!.jsonPrimitive.int)
        assertEquals(16, json["steps"]!!.jsonPrimitive.int)
        val masks = json["masks"]!!.jsonObject
        assertEquals(DrumsEdge.CLASSES.toSet(), masks.keys)
        for (c in DrumsEdge.CLASSES) assertEquals(16, masks[c]!!.jsonArray.size)
        assertEquals(DrumsEdge.CLASSES.toSet(), json["masks32"]!!.jsonObject.keys)
        for (c in DrumsEdge.CLASSES) assertEquals(32, json["masks32"]!!.jsonObject[c]!!.jsonArray.size)
        assertTrue(json["velocities"]!!.jsonObject.keys.containsAll(DrumsEdge.CLASSES), "velocities present")
        assertTrue(json["lateness"]!!.jsonObject.keys.containsAll(DrumsEdge.CLASSES), "lateness present")
        val kickMask = masks["kick"]!!.jsonArray.withIndex().sumOf { (i, v) -> if (v.jsonPrimitive.int == 1) 1 shl i else 0 }
        assertEquals(17673, kickMask, "rock 96 bpm heat 0.9 seed 1 bar 1 kick mask matches the Drums Edge golden")
        assertTrue(json["velocityNote"]!!.jsonPrimitive.content.contains("только шаги"), "honest note: FM-1 gets only step masks")
        assertTrue(json["velocityNote"]!!.jsonPrimitive.content.contains("velocity"), "velocity note names velocity/lateness")
        assertTrue(json["hint"]!!.jsonPrimitive.content.contains(id))
        assertTrue(json["hint"]!!.jsonPrimitive.content.contains("fm1_template_apply"))

        val saved = store.load(id)
        assertNotNull(saved)
        assertEquals("drumsedge", saved.engine)
        assertEquals(96.0, saved.bpm)
        assertEquals(0.9, saved.heat)
        assertEquals(false, saved.fill)
        assertEquals(1, saved.bars)
        assertEquals(DrumsEdge.CLASSES, saved.classes)
        assertTrue(saved.velocities.values.any { it.any { v -> v > 0 } }, "velocities stored in the pattern")
        assertTrue(saved.lateness.isNotEmpty(), "lateness stored in the pattern")

        // fm1_template_apply parses the drumsedge-<uuid> id: confirm=false is a plan with no device access.
        val d = FakeDrumDevice(emptyMap())
        val applySet = set(null, store, d)
        val planOut = applySet.templateApply.execute(Fm1TemplateApplyArgs(template = id, confirm = false, trk = 0))
        val plan = Json.parseToJsonElement(planOut).jsonObject
        assertEquals(id, plan["template"]!!.jsonPrimitive.content)
        assertEquals("generated-pattern", plan["kind"]!!.jsonPrimitive.content)
        assertEquals("drumsedge", plan["engine"]!!.jsonPrimitive.content)
        assertEquals("not_sent", plan["status"]!!.jsonPrimitive.content)
        assertTrue(plan["velocityNote"]!!.jsonPrimitive.content.contains("только шаги"), "plan also states velocity is not applied")
        assertTrue(d.commands.isEmpty() && d.touches == 0, "plan never touches the device")

        // confirm=true applies the Drums Edge masks to the drum track and verifies the readback.
        val applied = Json.parseToJsonElement(applySet.templateApply.execute(Fm1TemplateApplyArgs(template = id, confirm = true, trk = 0))).jsonObject
        assertTrue(applied["ok"]!!.jsonPrimitive.boolean, applied.toString())
        assertEquals("applied", applied["status"]!!.jsonPrimitive.content)
        assertTrue(applied["verified"]!!.jsonPrimitive.boolean)
        assertEquals("drumsedge", applied["engine"]!!.jsonPrimitive.content)
        assertTrue(applied["velocityNote"]!!.jsonPrimitive.content.contains("только шаги"))
    }

    @Test fun drumsEdgeEngineDefaultsAndValidationAreHonest() = runBlocking {
        // Auto engine routes Drums Edge styles to Drums Edge and legacy Magenta styles to Magenta.
        val store = GeneratedPatternStore(null)
        val gen = okGen()
        val toolSet = set(gen, store)
        val autoEdge = Json.parseToJsonElement(toolSet.patternGenerate.execute(Fm1PatternGenerateArgs(style = "funk", seed = 2))).jsonObject
        assertTrue(autoEdge["id"]!!.jsonPrimitive.content.startsWith("drumsedge-"), autoEdge.toString())
        assertEquals("drumsedge", autoEdge["engine"]!!.jsonPrimitive.content)
        assertEquals(DrumsEdge.DEFAULT_BPM, autoEdge["bpm"]!!.jsonPrimitive.double, 1e-9, "default bpm 110")
        assertEquals(DrumsEdge.DEFAULT_HEAT, autoEdge["heat"]!!.jsonPrimitive.double, 1e-9, "default heat 0.9")
        assertTrue(gen.requests.isEmpty(), "auto drumsedge style does not call the Magenta generator")
        // Explicit engine=magenta with a Magenta style still works.
        val legacy = Json.parseToJsonElement(toolSet.patternGenerate.execute(Fm1PatternGenerateArgs(style = "minimal", engine = "magenta"))).jsonObject
        assertEquals("magenta", legacy["id"]!!.jsonPrimitive.content.substringBefore("-"))
        assertEquals(1, gen.requests.size)
        // bars falls back for Drums Edge bar when bar is omitted; bar=2 selects the second bar.
        val bar2 = Json.parseToJsonElement(toolSet.patternGenerate.execute(Fm1PatternGenerateArgs(style = "rock", engine = "drumsedge", bar = 2, seed = 1))).jsonObject
        assertEquals(2, bar2["bar"]!!.jsonPrimitive.int)
        val barViaBars = Json.parseToJsonElement(toolSet.patternGenerate.execute(Fm1PatternGenerateArgs(style = "rock", engine = "drumsedge", bars = 2, seed = 1))).jsonObject
        assertEquals(2, barViaBars["bar"]!!.jsonPrimitive.int)

        // Validation: readable errors, no pattern saved, generator not called.
        val badDir = dir("edge-invalid")
        val badStore = GeneratedPatternStore(badDir)
        val badSet = set(gen, badStore)
        val badEngine = badSet.patternGenerate.execute(Fm1PatternGenerateArgs(style = "rock", engine = "polka"))
        assertTrue(badEngine.contains("engine должен"), badEngine)
        val badBpmLo = badSet.patternGenerate.execute(Fm1PatternGenerateArgs(style = "rock", engine = "drumsedge", bpm = 59.0))
        assertTrue(badBpmLo.contains("bpm"), badBpmLo)
        val badBpmHi = badSet.patternGenerate.execute(Fm1PatternGenerateArgs(style = "rock", engine = "drumsedge", bpm = 200.5))
        assertTrue(badBpmHi.contains("bpm"), badBpmHi)
        val badHeatLo = badSet.patternGenerate.execute(Fm1PatternGenerateArgs(style = "rock", engine = "drumsedge", heat = 0.05))
        assertTrue(badHeatLo.contains("heat"), badHeatLo)
        val badHeatHi = badSet.patternGenerate.execute(Fm1PatternGenerateArgs(style = "rock", engine = "drumsedge", heat = 2.1))
        assertTrue(badHeatHi.contains("heat"), badHeatHi)
        val badSeed = badSet.patternGenerate.execute(Fm1PatternGenerateArgs(style = "rock", engine = "drumsedge", seed = -1))
        assertTrue(badSeed.contains("seed"), badSeed)
        val badBar = badSet.patternGenerate.execute(Fm1PatternGenerateArgs(style = "rock", engine = "drumsedge", bar = 3))
        assertTrue(badBar.contains("bar"), badBar)
        val badStyleEdge = badSet.patternGenerate.execute(Fm1PatternGenerateArgs(style = "minimal", engine = "drumsedge"))
        assertTrue(badStyleEdge.contains("style") && badStyleEdge.contains("minimal"), badStyleEdge)
        val badStyleMagenta = badSet.patternGenerate.execute(Fm1PatternGenerateArgs(style = "rock", engine = "magenta"))
        assertTrue(badStyleMagenta.contains("Magenta legacy") && badStyleMagenta.contains("rock"), badStyleMagenta)
        assertTrue(badDir.listFiles().orEmpty().isEmpty(), "no pattern saved for invalid arguments")
        // Boundaries accepted.
        for ((bpm, heat) in listOf(60.0 to 0.1, 200.0 to 2.0)) {
            val ok = Json.parseToJsonElement(
                toolSet.patternGenerate.execute(Fm1PatternGenerateArgs(style = "rock", engine = "drumsedge", bpm = bpm, heat = heat, seed = 4))
            ).jsonObject
            assertTrue(ok["ok"]!!.jsonPrimitive.boolean, ok.toString())
        }
    }

    @Test fun costsOneOperationAndIsNotRepeatExempt() = runBlocking {
        val gen = okGen()
        assertFalse("fm1_pattern_generate" in AssistantToolSet.REPEAT_EXEMPT)
        val once = set(gen, maxOps = 1)
        assertTrue(once.patternGenerate.execute(Fm1PatternGenerateArgs(style = "groove")).contains("\"ok\":true"))
        assertEquals(1, once.traces.size)
        assertTrue(once.patternGenerate.execute(Fm1PatternGenerateArgs(style = "groove")).contains("Device operation limit reached (1)"))

        val guarded = set(gen)
        assertTrue(guarded.patternGenerate.execute(Fm1PatternGenerateArgs(style = "groove", seed = 5)).contains("\"ok\":true"))
        assertTrue(guarded.patternGenerate.execute(Fm1PatternGenerateArgs(style = "groove", seed = 5)).contains("\"ok\":true"))
        val third = guarded.patternGenerate.execute(Fm1PatternGenerateArgs(style = "groove", seed = 5))
        assertTrue(third.contains("повторный вызов fm1_pattern_generate"), third)
        assertEquals(3, gen.requests.size, "third identical call does not generate again")
    }

    // ---------- fm1_template_apply with a generated pattern ----------

    @Test fun generatedApplyConfirmFalseIsPlanOnlyWithoutLcp() = runBlocking {
        val d = FakeDrumDevice(emptyMap())
        val store = GeneratedPatternStore(null)
        val toolSet = set(okGen(), store, d)
        val id = Json.parseToJsonElement(toolSet.patternGenerate.execute(Fm1PatternGenerateArgs(style = "minimal"))).jsonObject["id"]!!.jsonPrimitive.content

        val tracesBefore = toolSet.traces.size
        val out = toolSet.templateApply.execute(Fm1TemplateApplyArgs(template = id, confirm = false))
        assertTrue(d.commands.isEmpty(), "plan sends no LCP command")
        assertTrue(d.touches == 0, "plan never touches the device")
        val json = Json.parseToJsonElement(out).jsonObject
        assertEquals(id, json["template"]!!.jsonPrimitive.content)
        assertEquals("generated-pattern", json["kind"]!!.jsonPrimitive.content)
        assertEquals("not_sent", json["status"]!!.jsonPrimitive.content)
        assertFalse(json["sent"]!!.jsonPrimitive.boolean)
        assertEquals(0, json["targetTrack"]!!.jsonObject["trk"]!!.jsonPrimitive.int)
        assertEquals("T1", json["targetTrack"]!!.jsonObject["name"]!!.jsonPrimitive.content)
        assertEquals(9, json["masks"]!!.jsonObject.keys.size)
        // kick 4 + snare 2 + hat_closed 4 = 10 target on-steps over 3 mapped sounds.
        assertEquals(10, json["stepsOn"]!!.jsonPrimitive.int)
        assertEquals(8 * 16 - 10, json["stepsOff"]!!.jsonPrimitive.int, "all 8 mapped kit sounds are covered; empty targets clear stale steps")
        val sounds = json["targetSounds"]!!.jsonObject
        // 9 classes map onto 8 kit sounds: 0 kick, 1 snare, 2 hat, 4 shakr, 5 tamb, 7 cong, 8 tom, 10 smpl.
        assertEquals(setOf("0", "1", "2", "4", "5", "7", "8", "10"), sounds.keys)
        assertEquals(4, sounds["0"]!!.jsonObject["stepsOn"]!!.jsonPrimitive.int)
        assertEquals(12, sounds["0"]!!.jsonObject["stepsOff"]!!.jsonPrimitive.int)
        assertTrue(json["note"]!!.jsonPrimitive.content.contains("confirm=true"), out)
        assertEquals(tracesBefore + 1, toolSet.traces.size, "one tool call = one operation")
        // trk 1..7 is accepted for planning; out-of-range is an honest error.
        val trk5 = Json.parseToJsonElement(toolSet.templateApply.execute(Fm1TemplateApplyArgs(template = id, confirm = false, trk = 5))).jsonObject
        assertEquals("T6", trk5["targetTrack"]!!.jsonObject["name"]!!.jsonPrimitive.content)
        val badTrk = Json.parseToJsonElement(toolSet.templateApply.execute(Fm1TemplateApplyArgs(template = id, confirm = false, trk = 9))).jsonObject
        assertEquals("error", badTrk["status"]!!.jsonPrimitive.content)
        assertTrue(badTrk["error"]!!.jsonPrimitive.content.contains("0..7"))
    }

    @Test fun generatedApplyConfirmTrueTogglesOnlyDifferingStepsReadsBackAndVerifies() = runBlocking {
        // Initial track 0 page 0: kick has step 0 on and an extra wrong step 1, step 4/8/12 missing;
        // snare has step 12 already on; hat_closed only step 2; untouched sound 3 (clap) has step 5.
        val initial = mapOf(
            0 to ((1 shl 0) or (1 shl 1)),
            1 to (1 shl 12),
            2 to (1 shl 2),
            3 to (1 shl 5),
        )
        val d = FakeDrumDevice(initial)
        val store = GeneratedPatternStore(null)
        val id = Json.parseToJsonElement(set(okGen(), store, NoopDevice()).patternGenerate.execute(Fm1PatternGenerateArgs(style = "groove"))).jsonObject["id"]!!.jsonPrimitive.content
        val toolSet = set(null, store, d)

        val out = toolSet.templateApply.execute(Fm1TemplateApplyArgs(template = id, confirm = true))
        val json = Json.parseToJsonElement(out).jsonObject
        assertTrue(json["ok"]!!.jsonPrimitive.boolean, out)
        assertEquals("applied", json["status"]!!.jsonPrimitive.content)
        assertTrue(json["verified"]!!.jsonPrimitive.boolean)
        assertTrue(json["othersPreserved"]!!.jsonPrimitive.boolean)
        assertEquals(8, json["togglesSent"]!!.jsonPrimitive.int)
        assertEquals(7, json["stepsEnabled"]!!.jsonPrimitive.int, "kick 4,8,12 + snare 4 + hat 6,10,14")
        assertEquals(1, json["stepsDisabled"]!!.jsonPrimitive.int, "kick wrong step 1")
        assertEquals(2, d.drumReads, "read current masks, then readback")
        val reads = d.commands.filter { it.first == Lcp.CMD_DRUM_STEPS_GET }
        val toggles = d.commands.filter { it.first == Lcp.CMD_DRUM_STEP_TOGGLE }
        assertEquals(2, reads.size)
        assertEquals(listOf(0, Lcp.NONE_7, 0), reads.first().second.toList(), "DrumStepsGet(trk=0, sound=all, page=0)")
        assertEquals(8, toggles.size)
        val expectedToggles = setOf(
            Triple(0, 1, false), Triple(0, 4, true), Triple(0, 8, true), Triple(0, 12, true),
            Triple(1, 4, true), Triple(2, 6, true), Triple(2, 10, true), Triple(2, 14, true),
        )
        for ((_, args, _) in toggles) {
            val trk = args[0]; val sound = args[1]; val step = args[2] or (args[3] shl 7)
            assertEquals(0, trk)
            val wasOn = (((initial[sound] ?: 0) shr step) and 1) == 1
            assertTrue(Triple(sound, step, !wasOn) in expectedToggles, "toggle sound=$sound step=$step wasOn=$wasOn")
        }
        // Only mapped sounds 0,1,2 were toggled; the clap (3) and other sounds were never touched.
        assertTrue(toggles.none { it.second[1] !in setOf(0, 1, 2) }, "no toggle outside mapped sounds")
        // Device masks now equal target; untouched sound preserved; other tracks untouched.
        assertEquals(basicMasks.getValue("kick"), d.masks[0])
        assertEquals(basicMasks.getValue("snare"), d.masks[1])
        assertEquals(basicMasks.getValue("hat_closed"), d.masks[2])
        assertEquals(1 shl 5, d.masks[3])
        assertEquals(initial.keys + setOf(0, 1, 2), d.masks.keys)
        assertEquals(finalMask(basicMasks, "kick"), json["masks"]!!.jsonObject["0"]!!.jsonArray.map { it.jsonPrimitive.int })
        assertEquals(1, toolSet.traces.size, "apply is one budget operation, not one per toggle")
    }

    private fun finalMask(masks: Map<String, Int>, cls: String): List<Int> = MagentaPattern.stepsOf(masks.getValue(cls))

    @Test fun generatedApplyDoubleToggleAvoidsFlippingCorrectSteps() = runBlocking {
        // Device already exactly matches the target: no toggles at all, still read + readback.
        val d = FakeDrumDevice(mapOf(0 to basicMasks.getValue("kick"), 1 to basicMasks.getValue("snare"), 2 to basicMasks.getValue("hat_closed")))
        val toolSet = set(null, GeneratedPatternStore(null), d)
        val id = toolSet.patternStore.newId()
        toolSet.patternStore.save(GeneratedPattern(id = id, style = "minimal", temperature = 0.4, masks = basicMasks))
        val out = toolSet.templateApply.execute(Fm1TemplateApplyArgs(template = id, confirm = true))
        val json = Json.parseToJsonElement(out).jsonObject
        assertTrue(json["ok"]!!.jsonPrimitive.boolean, out)
        assertEquals(0, json["togglesSent"]!!.jsonPrimitive.int, "no toggles when masks already match")
        assertEquals(2, d.drumReads)
        assertTrue(d.commands.all { it.first == Lcp.CMD_DRUM_STEPS_GET })
    }

    @Test fun generatedApplyUnavailableLcpUnknownIdAndAckRejectionAreHonest() = runBlocking {
        val store = GeneratedPatternStore(null)
        val id = store.newId()
        store.save(GeneratedPattern(id = id, style = "minimal", temperature = 0.4, masks = basicMasks))

        val noLcp = set(null, store, NoopDevice())
        val un = Json.parseToJsonElement(noLcp.templateApply.execute(Fm1TemplateApplyArgs(template = id, confirm = true))).jsonObject
        assertFalse(un["ok"]!!.jsonPrimitive.boolean)
        assertEquals("unavailable", un["status"]!!.jsonPrimitive.content)
        assertTrue(un["error"]!!.jsonPrimitive.content.contains("LCP недоступен"), un.toString())

        val unknown = noLcp.templateApply.execute(Fm1TemplateApplyArgs(template = "magenta-unknown", confirm = true))
        assertTrue(unknown.contains("неизвестный шаблон"), unknown)
        val unknownPlan = noLcp.templateApply.execute(Fm1TemplateApplyArgs(template = "magenta-unknown", confirm = false))
        assertTrue(unknownPlan.contains("неизвестный шаблон"), unknownPlan)

        val d = FakeDrumDevice(emptyMap())
        d.rejectToggle = true
        val rejecting = set(null, store, d)
        val rej = Json.parseToJsonElement(rejecting.templateApply.execute(Fm1TemplateApplyArgs(template = id, confirm = true))).jsonObject
        assertFalse(rej["ok"]!!.jsonPrimitive.boolean)
        assertEquals("error", rej["status"]!!.jsonPrimitive.content)
        assertTrue(rej["error"]!!.jsonPrimitive.content.contains("DRUM_STEP_TOGGLE"), rej.toString())
        assertTrue(rej["error"]!!.jsonPrimitive.content.contains("частично"), "partial-change warning is honest")

        val nonDrum = FakeDrumDevice(emptyMap()).apply { kit0 = Lcp.NONE_7 }
        val nd = set(null, store, nonDrum).templateApply.execute(Fm1TemplateApplyArgs(template = id, confirm = true, trk = 0))
        assertTrue(nd.contains("не drum-трек"), nd)
        assertTrue(nonDrum.commands.isEmpty(), "non-drum track rejected before any LCP command")
    }

    // ---------- Magenta manifest / store ----------

    @Test fun magentaManifestHasRealFilesUrlsAndSizes() {
        assertEquals(
            listOf("config.json", "converter.json", "weights_manifest.json", "group1-shard1of5", "group1-shard2of5", "group1-shard3of5", "group1-shard4of5", "group1-shard5of5"),
            MagentaManifest.FILES.map { it.name },
        )
        assertEquals(8, MagentaManifest.FILES.size)
        assertEquals(150L, MagentaManifest.FILES.first { it.name == "config.json" }.sizeBytes)
        assertEquals(93L, MagentaManifest.FILES.first { it.name == "converter.json" }.sizeBytes)
        assertEquals(1_647L, MagentaManifest.FILES.first { it.name == "weights_manifest.json" }.sizeBytes)
        for (i in 1..4) assertEquals(4_194_304L, MagentaManifest.FILES.first { it.name == "group1-shard${i}of5" }.sizeBytes)
        assertEquals(1_769_472L, MagentaManifest.FILES.first { it.name == "group1-shard5of5" }.sizeBytes)
        assertEquals(18_548_578L, MagentaManifest.TOTAL_BYTES)
        assertEquals("18.5 МБ", MagentaManifest.SIZE_LABEL)
        assertEquals("models/magenta", MagentaManifest.DIR)
        val base = "https://storage.googleapis.com/magentadata/js/checkpoints/music_vae/drums_2bar_lokl_small/"
        for (f in MagentaManifest.FILES) {
            assertEquals(base + f.name, f.url)
            assertEquals(64, f.sha256.length, f.name)
            assertTrue(f.sha256.matches(Regex("[0-9a-f]{64}")), f.name)
            assertTrue(f.sizeBytes > 0)
        }
        assertEquals("6ddee1a01ada0cd6d3208c3f288dd132730feb03208e2fbd00cdba696001a08c", MagentaManifest.FILES.first().sha256)
    }

    private class FakeFetcher(
        private val data: Map<String, ByteArray>,
        var failOn: String? = null,
        var corruptShaOn: String? = null,
        var calls: Int = 0,
    ) : ModelFetcher {
        val urls = ArrayList<String>()
        override fun invoke(url: String, dest: File, maxBytes: Long, progress: (Long, Long?) -> Unit): Pair<Long, String> {
            calls++
            urls += url
            val name = url.substringAfterLast('/')
            val bytes = data[name] ?: error("no data for $url")
            dest.writeBytes(bytes)
            progress(bytes.size.toLong(), bytes.size.toLong())
            if (name == failOn) throw IllegalStateException("сеть отвалилась на $name")
            val sha = if (name == corruptShaOn) "0".repeat(64) else sha256Hex(bytes)
            return bytes.size.toLong() to sha
        }
    }

    @Test fun magentaStoreDownloadsWithPartShaAndCancelLeavesValidModelIntact() = runBlocking {
        val d = dir("model")
        val files = mapOf("config.json" to "{\"ok\":true}".toByteArray(), "group1-shard1of5" to ByteArray(64) { it.toByte() })
        val specs = files.map { (n, b) -> ModelFileSpec(n, "https://storage.googleapis.com/magentadata/js/checkpoints/music_vae/drums_2bar_lokl_small/$n", b.size.toLong(), sha256Hex(b)) }
        val fetch = FakeFetcher(files)
        val store = MagentaModelStore(d, specs, fetch)
        assertFalse(store.ready())
        assertFalse(store.present())
        // Cancellation mid-download leaves no .part and no half model.
        var n = 0
        assertTrue(runCatching {
            store.ensure(cancelled = { ++n >= 1 })
        }.isFailure)
        assertFalse(store.ready())
        assertTrue(d.listFiles()!!.none { it.name.endsWith(".part") }, "cancelled download leaves no .part")
        // Successful download.
        val fetch2 = FakeFetcher(files)
        val store2 = MagentaModelStore(d, specs, fetch2)
        val total = store2.ensure()
        assertEquals(specs.sumOf { it.sizeBytes }, total)
        assertTrue(store2.ready())
        assertTrue(store2.present())
        assertTrue(fetch2.urls.all { it.contains("/drums_2bar_lokl_small/") })
        assertTrue(d.listFiles()!!.none { it.name.endsWith(".part") })
        // Corrupt SHA on another fetch does not damage an already valid model.
        val bad = MagentaModelStore(d, specs, FakeFetcher(files, corruptShaOn = "config.json"))
        // Make one file invalid first so the store retries it; corrupt fetch is rejected.
        File(d, "config.json").writeText("BROKEN")
        assertFalse(bad.ready())
        assertTrue(runCatching { bad.ensure() }.isFailure)
        assertEquals("BROKEN", File(d, "config.json").readText(), "invalid old file left as is on failed download")
        assertTrue(File(d, "config.json.part").let { !it.exists() }, "rejected .part cleaned")
    }

    @Test fun readPageRequiresASFreshLastUpdateNotACachedDrumPage() = runBlocking {
        // Cached page exists in LcpState before the request; the device never produces a newer
        // lastUpdate -> readPage must NOT trust the cache and must report a fresh-reply error.
        val cachedMasks = mapOf(0 to 0, 1 to 0, 2 to 0)
        val stale = FakeDrumDevice(cachedMasks).apply { bumpOnRead = false; eventuallyFresh = false }
        val store = GeneratedPatternStore(null)
        val id = Json.parseToJsonElement(set(okGen(), store, NoopDevice()).patternGenerate.execute(Fm1PatternGenerateArgs(style = "groove"))).jsonObject["id"]!!.jsonPrimitive.content
        val staleSet = set(null, store, stale)
        val out = Json.parseToJsonElement(staleSet.templateApply.execute(Fm1TemplateApplyArgs(template = id, confirm = true))).jsonObject
        assertEquals("error", out["status"]!!.jsonPrimitive.content, out.toString())
        assertTrue(out["error"]!!.jsonPrimitive.content.contains("свежего ответа DRUM_STEPS"), out.toString())
        assertTrue(stale.commands.none { it.first == Lcp.CMD_DRUM_STEP_TOGGLE }, "no toggles sent on stale readback")
        assertTrue(stale.masks.values.all { it == 0 }, "device untouched")

        // Async reply: lastUpdate/drum arrive only while lcpAwait is waiting -> apply succeeds.
        val asyncDev = FakeDrumDevice(cachedMasks).apply { bumpOnRead = false; eventuallyFresh = true }
        val asyncSet = set(null, store, asyncDev)
        val ok = Json.parseToJsonElement(asyncSet.templateApply.execute(Fm1TemplateApplyArgs(template = id, confirm = true))).jsonObject
        assertTrue(ok["ok"]!!.jsonPrimitive.boolean, ok.toString())
        assertEquals("applied", ok["status"]!!.jsonPrimitive.content)
        assertTrue(ok["verified"]!!.jsonPrimitive.boolean)
        assertTrue(asyncDev.commands.any { it.first == Lcp.CMD_DRUM_STEP_TOGGLE })
        assertTrue(asyncDev.lastUpdate >= 2, "fresh lastUpdate was observed for both reads")
    }
}