package fm1.core

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.io.File
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Golden and structural tests for OptimAI Drums Edge (2026, on-device, Apache-2.0).
 * `drums_edge/golden.json` was produced by the numpy reference `example.py` (and verified identical to a
 * pure-Python double port of numpy's SeedSequence + PCG64 + the GRU math): RNG draws, masks 9x32,
 * and every stroke's drum, loudness and lateness for 10 style/bpm/heat/fill/seed/bar cases.
 */
class DrumsEdgeTest {
    private val golden by lazy {
        val raw = javaClass.classLoader.getResourceAsStream("drums_edge/golden.json")
            ?: Thread.currentThread().contextClassLoader?.getResourceAsStream("drums_edge/golden.json")
            ?: error("golden resource drums_edge/golden.json not found on test classpath")
        Json.parseToJsonElement(raw.use { it.readBytes().toString(Charsets.UTF_8) }).jsonObject
    }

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

    @Test fun modelFileIsBundledAndMatchesHuggingFaceBytesAndHeader() {
        val bytes = DrumsEdge.loadModelBytes()
        assertEquals(453_380, bytes.size, "drums.bin size")
        assertEquals(DrumsEdge.MODEL_BYTES, bytes.size)
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        assertEquals("4f1a18679d81de5937037cdf87c0526f29490fdd1a418a1bda40075880f11ac3", sha)
        assertEquals(DrumsEdge.MODEL_SHA256, sha)
        val m = DrumsEdge.model
        assertEquals(192, m.hidden)
        assertEquals(16, m.bins)
        assertEquals(32, m.steps)
        assertEquals(9, m.drums.size)
        assertEquals(22, m.styles.size)
        assertEquals(DrumsEdge.ALL_STYLES, m.styles, "header style one-hot order matches the Kotlin constant")
        assertEquals(22, m.styles.size)
        assertEquals(DrumsEdge.DRUMS, m.drums)
        assertEquals(
            mapOf(
                "chain" to listOf(9, 9), "rnn.weight_ih_l0" to listOf(576, 83),
                "rnn.weight_hh_l0" to listOf(576, 192), "rnn.bias_ih_l0" to listOf(576),
                "rnn.bias_hh_l0" to listOf(576), "rnn.weight_ih_l1" to listOf(576, 192),
                "rnn.weight_hh_l1" to listOf(576, 192), "rnn.bias_ih_l1" to listOf(576),
                "rnn.bias_hh_l1" to listOf(576), "hit.weight" to listOf(9, 192),
                "hit.bias" to listOf(9), "feel.weight" to listOf(288, 201),
                "feel.bias" to listOf(288),
            ),
            m.tensors.mapValues { it.value.shape },
            "tensor shapes in drums.bin",
        )
        // Model file exists in core jvmMain resources and therefore in the APK (not downloaded on demand).
        assertTrue(File("../core/src/jvmMain/resources/${DrumsEdge.RESOURCE_PATH}").isFile, "model resource file exists")
        assertTrue(DrumsEdge.STYLES.all { it in DrumsEdge.ALL_STYLES }, "recommended styles are a subset of header styles")
        assertEquals(8, DrumsEdge.STYLES.size)
    }

    @Test fun rngMatchesNumpyPcg64GoldenVectorsBitExactly() {
        for (entry in golden["rng"]!!.jsonArray) {
            val seed = entry.jsonObject["seed"]!!.jsonPrimitive.long
            val expected = entry.jsonObject["random"]!!.jsonArray.map { it.jsonPrimitive.content.toDouble() }
            val rng = DrumsEdgeRng(seed)
            val actual = List(expected.size) { rng.random() }
            assertEquals(expected, actual, "numpy default_rng($seed).random() sequence")
        }
    }

    @Test fun goldenGroovesMatchTheNumpyReferenceExactly() {
        val cases = golden["cases"]!!.jsonArray
        assertTrue(cases.size >= 8, "golden cases cover multiple styles/seeds")
        for (el in cases) {
            val c = el.jsonObject
            val style = c["style"]!!.jsonPrimitive.content
            val bpm = c["bpm"]!!.jsonPrimitive.content.toDouble()
            val heat = c["heat"]!!.jsonPrimitive.content.toDouble()
            val fill = c["fill"]!!.jsonPrimitive.content.toBoolean()
            val seed = c["seed"]!!.jsonPrimitive.long
            val bar = c["bar"]!!.jsonPrimitive.int
            val p = DrumsEdge.generate(style, bpm, heat, fill, seed, bar)

            // 9 x 32 masks exactly equal to the numpy reference
            val expMasks32 = c["masks32"]!!.jsonObject
            assertEquals(DrumsEdge.CLASSES.toSet(), expMasks32.keys)
            for (cls in DrumsEdge.CLASSES) {
                val exp = (expMasks32.getValue(cls).jsonPrimitive.long and 0xFFFFFFFFL).toInt()
                assertEquals(exp, p.masks32[cls], "masks32[$cls] for $style bpm=$bpm heat=$heat fill=$fill seed=$seed bar=$bar")
                // selected bar mask = the corresponding 16-bit slice of the 32-step mask
                val slice = (exp ushr ((bar - 1) * 16)) and 0xFFFF
                assertEquals(slice, p.masks[cls], "bar $bar mask[$cls] for $style seed=$seed")
            }

            // raw 32 steps: every stroke's drum, loudness and lateness
            val expSteps = c["steps"]!!.jsonArray
            assertEquals(32, expSteps.size)
            assertEquals(32, p.steps.size)
            for (step in 0 until 32) {
                val expStrokes = expSteps[step].jsonArray
                val act = p.steps[step]
                assertEquals(expStrokes.size, act.size, "stroke count at step $step ($style seed=$seed)")
                for (i in expStrokes.indices) {
                    val e = expStrokes[i].jsonArray
                    val drum = e[0].jsonPrimitive.content
                    val loud = e[1].jsonPrimitive.content.toDouble()
                    val late = e[2].jsonPrimitive.content.toDouble()
                    val a = act[i]
                    assertEquals(drum, a.drum, "drum at step $step/$i ($style seed=$seed)")
                    assertEquals(DrumsEdge.DRUM_TO_CLASS.getValue(drum), a.cls)
                    assertTrue(abs(loud - a.loudness) <= 1e-9, "loudness at $step/$i: expected $loud got ${a.loudness} ($style seed=$seed)")
                    assertTrue(abs(late - a.lateness) <= 1e-9, "lateness at $step/$i: expected $late got ${a.lateness} ($style seed=$seed)")
                }
            }

            // derived helpers: stepsOn, velocities, lateness, stepsOf
            val onFromSteps = p.steps.drop((bar - 1) * 16).take(16).sumOf { it.size }
            assertEquals(onFromSteps, p.stepsOn, "stepsOn equals the hits in the chosen bar")
            assertEquals(p.stepsOn, MagentaPattern.totalOn(p.masks))
            for (cls in DrumsEdge.CLASSES) {
                assertEquals(16, p.velocities[cls]!!.size)
                assertEquals(16, p.lateness[cls]!!.size)
                val mask = p.masks.getValue(cls)
                for (step in 0 until 16) {
                    val on = ((mask shr step) and 1) == 1
                    if (on) {
                        assertTrue(p.velocities[cls]!![step] in 1..127, "velocity range when on")
                        assertTrue(p.lateness[cls]!![step] in -0.5..0.5, "lateness range when on")
                    } else {
                        assertEquals(0, p.velocities[cls]!![step])
                        assertEquals(0.0, p.lateness[cls]!![step])
                    }
                    assertEquals(if (on) 1 else 0, p.stepsOf(cls)[step])
                }
            }
        }
    }

    @Test fun generationIsDeterministicPerSeedAndChangesWithSeed() {
        val a = DrumsEdge.generate("rock", 96.0, 0.9, false, 123, 1)
        val b = DrumsEdge.generate("rock", 96.0, 0.9, false, 123, 1)
        assertEquals(a.masks32, b.masks32)
        assertEquals(a.masks, b.masks)
        assertEquals(a.steps, b.steps)
        assertEquals(a.velocities, b.velocities)
        val other = DrumsEdge.generate("rock", 96.0, 0.9, false, 124, 1)
        assertTrue(a.masks32 != other.masks32 || a.steps != other.steps, "a different seed must change the groove")
        // bar 1 and bar 2 of the same generation are the two halves of masks32
        val p = DrumsEdge.generate("funk", 104.0, 0.9, false, 7, 1)
        val full = DrumsEdge.generate("funk", 104.0, 0.9, false, 7, 2)
        assertEquals(p.steps, full.steps, "the 2-bar generation is identical; bar only picks 16 steps")
        for (cls in DrumsEdge.CLASSES) {
            assertEquals((p.masks32.getValue(cls) ushr 0) and 0xFFFF, p.masks[cls])
            assertEquals((full.masks32.getValue(cls) ushr 16) and 0xFFFF, full.masks[cls])
            assertTrue(p.stepsOn >= 0 && full.stepsOn >= 0)
        }
        assertTrue(p.seedNote.contains("PCG64") && p.seedNote.contains("453") && p.seedNote.contains("Apache-2.0"))
    }

    @Test fun argumentLimitsAreEnforcedHonestly() {
        assertFailsWith<IllegalArgumentException> { DrumsEdge.generate("polka", 110.0, 0.9, false, 0, 1) }
        assertFailsWith<IllegalArgumentException> { DrumsEdge.generate("rock", 59.9, 0.9, false, 0, 1) }
        assertFailsWith<IllegalArgumentException> { DrumsEdge.generate("rock", 200.1, 0.9, false, 0, 1) }
        assertFailsWith<IllegalArgumentException> { DrumsEdge.generate("rock", 110.0, 0.05, false, 0, 1) }
        assertFailsWith<IllegalArgumentException> { DrumsEdge.generate("rock", 110.0, 2.1, false, 0, 1) }
        assertFailsWith<IllegalArgumentException> { DrumsEdge.generate("rock", 110.0, 0.9, false, -1, 1) }
        assertFailsWith<IllegalArgumentException> { DrumsEdge.generate("rock", 110.0, 0.9, false, 0, 0) }
        assertFailsWith<IllegalArgumentException> { DrumsEdge.generate("rock", 110.0, 0.9, false, 0, 3) }
        assertFailsWith<IllegalArgumentException> { DrumsEdge.generate("rock", Double.NaN, 0.9, false, 0, 1) }
        assertFailsWith<IllegalArgumentException> { DrumsEdge.generate("rock", 110.0, Double.POSITIVE_INFINITY, false, 0, 1) }
        // Boundaries are accepted.
        for (bpm in listOf(60.0, 200.0)) for (heat in listOf(0.1, 2.0)) {
            val p = DrumsEdge.generate("rock", bpm, heat, false, 0, 1)
            assertEquals(9, p.masks.size)
        }
        // Case/whitespace-normalised style, all 8 recommended styles run.
        assertNotNull(DrumsEdge.styleOf("  FuNk "))
        for (s in DrumsEdge.STYLES) {
            val p = DrumsEdge.generate(s, 110.0, 0.9, false, 1, 1)
            assertEquals(9, p.masks.size)
            assertEquals(DrumsEdge.CLASSES.toSet(), p.masks.keys)
        }
        // Non-recommended header styles are still valid for the model (honest API: any of the 22).
        assertEquals(9, DrumsEdge.generate("house", 120.0, 0.9, false, 1, 1).masks.size)
    }

    @Test fun classesAndKitMappingAreCompatibleWithMagentaPattern() {
        assertEquals(MagentaPattern.CLASSES, DrumsEdge.CLASSES, "same 9 class names in the same order")
        assertEquals(
            mapOf(
                "kick" to "kick", "snare" to "snare", "hat" to "hat_closed", "open" to "hat_open",
                "low tom" to "tom_low", "mid tom" to "tom_mid", "high tom" to "tom_high",
                "crash" to "crash", "ride" to "ride",
            ),
            DrumsEdge.DRUM_TO_CLASS,
        )
        for (c in DrumsEdge.CLASSES) assertTrue(MagentaPattern.KIT_MAP.containsKey(c))
        val p = DrumsEdge.generate("funk", 104.0, 0.9, false, 7, 1)
        val targets = MagentaPattern.kitTargets(p.masks)
        assertTrue(targets.values.any { it != 0 }, "some kit sounds are triggered")
        for ((sound, mask) in targets) {
            assertTrue(sound in 0..10, "kit sound $sound is an FM-1 kit sound")
            assertEquals(0, mask and 0xFFFF.inv(), "16-bit mask only")
        }
        // OR-merge: tom_mid and tom_high share kit sound 8
        assertEquals(0b0011, MagentaPattern.kitTargets(mapOf("tom_mid" to 0b0001, "tom_high" to 0b0010))[8])
    }

    @Test fun generatedPatternStoreAcceptsDrumsEdgeIdsAndRoundTripsVelocityAndTiming() {
        val dir = File("build/tmp/drums-edge-store-${System.nanoTime()}").apply { mkdirs() }
        val store = GeneratedPatternStore(dir)
        val id = store.newDrumsEdgeId()
        assertTrue(id.startsWith("drumsedge-"), id)
        assertTrue(id.matches(Regex("drumsedge-[0-9a-f-]{36}")), "drumsedge uuid id: $id")
        assertTrue(store.newId().startsWith("magenta-"), "default newId stays magenta (legacy)")
        assertTrue(store.newId("drumsedge").startsWith("drumsedge-"))

        val p = DrumsEdge.generate("latin", 112.0, 0.9, false, 12345, 1)
        val gp = GeneratedPattern(
            id = id, style = p.style, temperature = p.heat, bars = p.bar, seed = p.seed,
            classes = DrumsEdge.CLASSES, masks = p.masks, seedNote = p.seedNote, createdAt = 1L,
            engine = "drumsedge", bpm = p.bpm, heat = p.heat, fill = p.fill,
            velocities = p.velocities, lateness = p.lateness,
        )
        assertTrue(store.save(gp))
        assertTrue(File(dir, "$id.json").isFile)
        val fresh = GeneratedPatternStore(dir)
        val loaded = fresh.load(id)
        assertNotNull(loaded)
        assertEquals(id, loaded.id)
        assertEquals("drumsedge", loaded.engine)
        assertEquals(112.0, loaded.bpm)
        assertEquals(0.9, loaded.heat)
        assertEquals(false, loaded.fill)
        assertEquals(p.masks, loaded.masks)
        assertEquals(p.velocities, loaded.velocities)
        assertEquals(p.lateness, loaded.lateness)
        assertEquals(DrumsEdge.CLASSES, loaded.classes)

        // Legacy magenta ids and old files (no engine/velocities fields) still load fine.
        val legacyId = store.newId()
        val legacy = GeneratedPattern(id = legacyId, style = "groove", temperature = 0.5, bars = 1, seed = 0, masks = mapOf("kick" to 1))
        assertTrue(store.save(legacy))
        assertEquals(mapOf("kick" to 1), fresh.load(legacyId)?.masks)

        // Invalid ids are rejected, including dangerous / foreign prefixes.
        for (bad in listOf("drumsedge-", "drumsedge-bad/id", "drumsedge-a b", "../drumsedge-x", "other-123", "magenta-ok-but-невалид")) {
            assertFalse(store.save(gp.copy(id = bad)), "bad id '$bad' must be rejected")
        }
        assertEquals(null, fresh.load("other-1"))
    }

    @Test fun modelLabGeneratesDrumsEdgeJsonAndSavesPatternForTemplateApply() = runBlocking {
        val store = GeneratedPatternStore(null)
        val device = NoopDevice()
        val set = AssistantToolSet(device, patternStore = store)
        val json = AssistantModelLab.generateDrumsEdgePattern(
            set, style = "rock", bpm = 96.0, heat = 0.9, fill = false, seed = 1, bar = 1,
        )
        val obj = Json.parseToJsonElement(json).jsonObject
        assertTrue(json.contains("\"ok\":true"), json.take(200))
        val id = obj.getValue("id").jsonPrimitive.content
        assertTrue(id.startsWith("drumsedge-"), id)
        assertEquals("drumsedge", obj.getValue("engine").jsonPrimitive.content)
        assertEquals("rock", obj.getValue("style").jsonPrimitive.content)
        assertEquals(96.0, obj.getValue("bpm").jsonPrimitive.content.toDouble())
        assertEquals(DrumsEdge.CLASSES.toSet(), obj.getValue("masks").jsonObject.keys)
        assertEquals(17673, (obj.getValue("masks").jsonObject.getValue("kick").jsonArray.map { it.jsonPrimitive.int }).let { bits ->
            bits.withIndex().sumOf { (i, v) -> if (v == 1) 1 shl i else 0 }
        }, "rock 96 bpm seed 1 bar 1 kick mask matches the numpy golden (17673)")
        assertEquals(16, obj.getValue("steps").jsonPrimitive.int)
        assertTrue(obj.getValue("stepsOn").jsonPrimitive.int > 0)
        assertTrue(obj.getValue("seedNote").jsonPrimitive.content.contains("PCG64"))
        assertEquals(DrumsEdge.CLASSES.toSet(), obj.getValue("kit").jsonObject.keys)
        assertTrue(obj.containsKey("velocities") && obj.containsKey("lateness") && obj.containsKey("masks32"))
        assertEquals(0, device.touches, "generation never touches the device")

        val saved = store.load(id)
        assertNotNull(saved)
        assertEquals("drumsedge", saved.engine)
        assertEquals(obj.getValue("stepsOn").jsonPrimitive.int, MagentaPattern.totalOn(saved.masks))

        // Plan path through the real fm1_template_apply tool: confirm=false, no LCP/device access.
        val plan = AssistantModelLab.applyPattern(set, template = id, confirm = false, trk = 2)
        assertTrue(plan.contains(id), "plan references the pattern id: ${plan.take(200)}")
        assertTrue(plan.contains("\"sent\":false") || plan.contains("\"confirm\":false"), "plan is read-only")
        assertTrue(plan.contains("\"trk\":2"), "plan targets track 2 (T3)")
        assertEquals(0, device.touches, "confirm=false plan never touches the device")

        // Honest error JSON for invalid args/lab params.
        val bad = Json.parseToJsonElement(
            AssistantModelLab.generateDrumsEdgePattern(set, style = "polka", bpm = 110.0, heat = 0.9, fill = false, seed = 0, bar = 1)
        ).jsonObject
        assertEquals("false", bad.getValue("ok").toString())
        assertTrue(bad.getValue("error").jsonPrimitive.content.contains("style"))
    }

    @Test fun coreConstantsAreDocumentsAndNotAccidentallyChanged() {
        assertEquals(16, DrumsEdge.STEPS_PER_BAR)
        assertEquals(32, DrumsEdge.GENERATED_STEPS)
        assertEquals(2, DrumsEdge.GENERATED_BARS)
        assertEquals(192, DrumsEdge.HIDDEN)
        assertEquals(16, DrumsEdge.BINS)
        assertEquals(60.0, DrumsEdge.BPM_MIN)
        assertEquals(200.0, DrumsEdge.BPM_MAX)
        assertEquals(0.1, DrumsEdge.HEAT_MIN)
        assertEquals(2.0, DrumsEdge.HEAT_MAX)
        assertEquals("drums_edge/drums.bin", DrumsEdge.RESOURCE_PATH)
        // Golden JSON header mirrors the model.
        assertEquals(DrumsEdge.model.styles, golden["styles"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(DrumsEdge.model.drums, golden["drums"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(453_380, golden["modelBytes"]!!.jsonPrimitive.int)
        assertEquals(DrumsEdge.MODEL_SHA256, golden["modelSha256"]!!.jsonPrimitive.content)
    }

    @Test fun goldenResourceHasExpectedShape() {
        assertEquals(9, golden["rng"]!!.jsonArray.size)
        assertTrue(golden["cases"]!!.jsonArray.size == 10)
        val styles = golden["cases"]!!.jsonArray.map { it.jsonObject.getValue("style").jsonPrimitive.content }.toSet()
        assertTrue(styles.size >= 6, "golden cases span styles: $styles")
        // Every case's bar-1/bar-2 masks derived from its strokes match its masks32.
        for (el in golden["cases"]!!.jsonArray) {
            val c = el.jsonObject
            val masks32 = c.getValue("masks32").jsonObject
            val drums = golden["drums"]!!.jsonArray.map { it.jsonPrimitive.content }
            val classes = golden["drums"]!!.jsonArray.map { DrumsEdge.DRUM_TO_CLASS.getValue(it.jsonPrimitive.content) }
            val computed = LinkedHashMap<String, Int>()
            for (i in drums.indices) {
                var m = 0
                c.getValue("steps").jsonArray.forEachIndexed { step, strokes ->
                    if (strokes.jsonArray.any { it.jsonArray[0].jsonPrimitive.content == drums[i] }) m = m or (1 shl step)
                }
                computed[classes[i]] = m
                assertEquals(
                    (masks32.getValue(classes[i]).jsonPrimitive.long and 0xFFFFFFFFL).toInt(), m,
                    "golden masks32 consistent with golden strokes for ${classes[i]}",
                )
            }
        }
    }
}