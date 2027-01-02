package fm1.core

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Stage 9 (beta.16, experimental): «Сцены» — serialization, 8 slots, restart survival, corrupted /
 * empty / old files, export/import (SAF JSON), all fields, determinism, validation and no model
 * substitution.
 */
class PerformanceSceneStoreTest {

    private fun tmpDir(): File = Files.createTempDirectory("fm1-scenes").toFile()

    private fun fullScene() = PerformanceScene(
        name = "Сет A",
        trk = 3,
        modelId = MidiLoopModels.MIDIMUS_V2,
        bars = 4,
        ahead = 3,
        policy = "queue",
        style = "funk",
        bpm = 96,
        heat = 1.35,
        fill = true,
        seed = 424242L,
        mode = LoopMode.VARIATION.id,
        prompt = "melodic bass in D minor, 96 bpm",
        loopId = "loop-123",
        pairId = "pair-456",
        libraryRef = "generated:kit-7",
        loopParams = SceneLoopParams(
            bars = 8, bpm = 92, key = "D", scale = "minor", style = "funk",
            prompt = "original prompt", heat = 0.8, fill = true, seed = 77L,
        ),
    )

    private fun drumScene(name: String = "Rock T2", trk: Int = 1) = PerformanceScene(
        name = name, trk = trk, modelId = MidiLoopModels.DRUMS_EDGE, bars = 2, ahead = 2,
        policy = "replace", style = "rock", bpm = 120, heat = DrumsEdge.DEFAULT_HEAT,
        fill = false, seed = 7L, mode = LoopMode.CONTINUATION.id,
    )

    @Test fun serializationPreservesEveryField() {
        val dir = tmpDir()
        val file = File(dir, "scenes.json")
        val s = fullScene()
        val store = PerformanceSceneStore(file)
        store.put(3, s)
        val back = PerformanceSceneStore(file).load()[3]
        assertNotNull(back)
        assertEquals(s, back, "every field of the scene round-trips: $back")
        assertEquals("Сет A", back.name)
        assertEquals(3, back.trk)
        assertEquals(MidiLoopModels.MIDIMUS_V2, back.modelId)
        assertEquals(4, back.bars)
        assertEquals(3, back.ahead)
        assertEquals("queue", back.policy)
        assertEquals("funk", back.style)
        assertEquals(96, back.bpm)
        assertEquals(1.35, back.heat)
        assertTrue(back.fill)
        assertEquals(424242L, back.seed)
        assertEquals("variation", back.mode)
        assertEquals("melodic bass in D minor, 96 bpm", back.prompt)
        assertEquals("loop-123", back.loopId)
        assertEquals("pair-456", back.pairId)
        assertEquals("generated:kit-7", back.libraryRef)
        assertEquals(8, back.loopParams.bars)
        assertEquals("D", back.loopParams.key)
        assertEquals("original prompt", back.loopParams.prompt)
        assertEquals(77L, back.loopParams.seed)
    }

    @Test fun eightSlotsAreIndependentAndDeletable() {
        val file = File(tmpDir(), "scenes.json")
        val store = PerformanceSceneStore(file)
        for (i in 0 until PerformanceScenes.MAX_SLOTS) store.put(i, drumScene("Сцена $i", trk = i))
        val loaded = store.load()
        assertEquals(8, loaded.size)
        for (i in 0 until 8) assertEquals("Сцена $i", loaded[i]?.name)
        assertEquals(0, loaded[0]!!.trk)
        store.delete(4)
        val after = PerformanceSceneStore(file).load()
        assertNull(after[4], "slot 5 is empty after delete")
        assertEquals(8, after.size)
        for (i in 0 until 8) if (i != 4) assertNotNull(after[i], "slot $i survives delete of another slot")
        assertFailsWith<IllegalArgumentException> { store.put(8, drumScene()) }
        assertFailsWith<IllegalArgumentException> { store.put(-1, drumScene()) }
    }
    private fun i0(l: List<PerformanceScene?>) = l[0]!!.trk

    @Test fun scenesSurviveRestart() {
        val file = File(tmpDir(), "assistant/performance-scenes.json")
        PerformanceSceneStore(file).apply {
            put(0, drumScene("Сет A", trk = 1))
            put(7, fullScene())
        }
        assertTrue(file.isFile, "the JSON file exists under the store path")
        val reopened = PerformanceSceneStore(file).load()
        assertEquals("Сет A", reopened[0]?.name)
        assertEquals(1, reopened[0]?.trk)
        assertEquals(fullScene(), reopened[7])
        assertNull(reopened[1])
    }

    @Test fun missingAndEmptyFilesGiveEightEmptySlots() {
        val dir = tmpDir()
        val missing = PerformanceSceneStore(File(dir, "none.json"))
        assertEquals(8, missing.load().size)
        assertTrue(missing.load().all { it == null })
        assertNull(missing.lastError)
        val empty = File(dir, "empty.json").apply { writeText("") }
        val store = PerformanceSceneStore(empty)
        assertEquals(8, store.load().size)
        assertTrue(store.load().all { it == null })
    }

    @Test fun corruptedJsonIsBackedUpAndNeverSilentlyOverwritten() {
        val file = File(tmpDir(), "scenes.json")
        val broken = "{ this is not json !!!"
        file.writeText(broken)
        val store = PerformanceSceneStore(file)
        val slots = store.load()
        assertEquals(8, slots.size)
        assertTrue(slots.all { it == null }, "corrupted file yields empty slots")
        assertNotNull(store.lastError, "the honest load error is kept")
        val backup = File(file.parentFile, file.name + PerformanceScenes.CORRUPT_SUFFIX)
        assertTrue(backup.isFile, "the broken file is copied aside")
        assertEquals(broken, backup.readText())
        // The store still works after the corruption: save a fresh scene.
        store.put(0, drumScene("После сбоя"))
        assertEquals("После сбоя", PerformanceSceneStore(file).load()[0]?.name)
    }

    @Test fun oldFilesAreMigratedWithDefaultsAndLegacyKeys() {
        val file = File(tmpDir(), "legacy.json")
        file.writeText(
            """{"scenes":[{"name":"Old","track":2,"model":"drumsedge","buffer":3,"policy":"queue","bpm":128,"style":"funk","unknownField":1}]}"""
        )
        val store = PerformanceSceneStore(file)
        val loaded = store.load()
        val s = loaded[0]
        assertNotNull(s, "legacy scene migrated into slot 1")
        assertEquals("Old", s.name)
        assertEquals(2, s.trk)
        assertEquals(MidiLoopModels.DRUMS_EDGE, s.modelId)
        assertEquals(3, s.ahead)
        assertEquals("queue", s.policy)
        assertEquals(128, s.bpm)
        assertEquals("funk", s.style)
        assertEquals(2, s.bars, "missing bars take the safe default")
        assertEquals(LoopMode.CONTINUATION.id, s.mode, "missing mode defaults to continuation")
        assertNull(store.lastError)
        val rewritten = file.readText()
        assertTrue(rewritten.contains("\"version\": 1"), "file is rewritten in the current shape: $rewritten")
        assertTrue(rewritten.contains("\"modelId\": \"drumsedge\""))
        // A second load is stable (migration is idempotent).
        assertEquals(loaded, PerformanceSceneStore(file).load())
    }

    @Test fun legacyArrayAndSlotMapMigrate() {
        val arr = File(tmpDir(), "arr.json")
        arr.writeText("""[{"name":"A","trk":1},{"name":"B","trk":2,"bars":4,"ahead":1}]""")
        val fromArray = PerformanceSceneStore(arr).load()
        assertEquals("A", fromArray[0]?.name)
        assertEquals(1, fromArray[0]?.trk)
        assertEquals("B", fromArray[1]?.name)
        assertEquals(4, fromArray[1]?.bars)
        assertEquals(1, fromArray[1]?.ahead)
        val map = File(tmpDir(), "map.json")
        map.writeText("""{"version":0,"slots":{"5":{"name":"Map","model":"drumsedge","trk":5}}}""")
        val fromMap = PerformanceSceneStore(map).load()
        assertEquals("Map", fromMap[5]?.name)
        assertEquals(5, fromMap[5]?.trk)
    }

    @Test fun exportImportRoundTripThroughJson() {
        val dir = tmpDir()
        val a = PerformanceSceneStore(File(dir, "a.json"))
        for (i in 0 until 8) a.put(i, if (i == 5) fullScene() else drumScene("S$i", trk = i))
        val text = a.exportJson()
        assertEquals(text, a.exportJson(), "export is deterministic")
        val b = PerformanceSceneStore(File(dir, "b.json"))
        val dec = b.importJson(text)
        assertTrue(dec.ok, "import ok: ${dec.error}")
        assertEquals(8, dec.slots.size)
        assertEquals(a.load(), PerformanceSceneStore(File(dir, "b.json")).load(), "imported slots match the exported ones")
        assertEquals(fullScene(), b.load()[5])
    }

    @Test fun importRefusesCorruptedEmptyAndUnknownModelWithoutTouchingStore() {
        val dir = tmpDir()
        val store = PerformanceSceneStore(File(dir, "scenes.json"))
        store.put(0, drumScene("Keep me"))
        val before = store.load()
        val bad = store.importJson("{ broken")
        assertFalse(bad.ok)
        assertNotNull(bad.error)
        val empty = store.importJson("   ")
        assertFalse(empty.ok)
        val unknown = store.importJson("""{"version":1,"slots":[{"name":"X","modelId":"midi-gpt-9000","trk":0}]}""")
        assertFalse(unknown.ok, "an unknown model is refused, not substituted")
        assertTrue(unknown.error!!.contains("неизвестная модель"), unknown.error)
        val noScenes = store.importJson("""{"version":1,"slots":[null,null]}""")
        assertFalse(noScenes.ok)
        assertEquals(before, store.load(), "failed imports leave the store untouched")
    }

    @Test fun invalidSceneIsRefusedOnSaveAndNeverSubstitutesTheModel() {
        val file = File(tmpDir(), "scenes.json")
        val store = PerformanceSceneStore(file)
        val bad = drumScene().copy(modelId = "midi-gpt-9000")
        assertFailsWith<IllegalArgumentException> { store.put(0, bad) }
        val err = bad.validate()
        assertNotNull(err)
        assertTrue(err!!.contains("неизвестная модель"), err)
        assertNull(bad.toConfig(), "no config is produced for an unknown model")
        // Out-of-range values are refused, not clamped into something else.
        for (badScene in listOf(
            drumScene().copy(trk = 8),
            drumScene().copy(bars = 1),
            drumScene().copy(ahead = 4),
            drumScene().copy(policy = "merge"),
            drumScene().copy(bpm = 20),
            drumScene().copy(heat = 3.0),
            drumScene().copy(seed = -1),
            drumScene().copy(mode = "new"),
            drumScene().copy(style = "polka-9000"),
            drumScene().copy(prompt = "x".repeat(501)),
        )) {
            assertNotNull(badScene.validate(), "invalid scene must fail: $badScene")
            assertNull(badScene.toConfig())
        }
        assertFalse(file.exists() && PerformanceSceneStore(file).load()[0] != null, "nothing invalid was written")
    }

    @Test fun toConfigMapsSceneFieldsTodoExactLiveAssistConfig() {
        val s = fullScene().copy(modelId = MidiLoopModels.DRUMS_EDGE, style = "funk", mode = LoopMode.CONTINUATION.id)
        val cfg = s.toConfig()
        assertNotNull(cfg)
        assertEquals(3, cfg.trk)
        assertEquals(MidiLoopModels.DRUMS_EDGE, cfg.modelId)
        assertEquals(LoopMode.CONTINUATION, cfg.mode)
        assertEquals(4, cfg.bars)
        assertEquals(AiProtocol.POLICY_QUEUE, cfg.policy)
        assertEquals(3, cfg.ahead)
        assertEquals(424242L, cfg.seed)
        assertEquals("funk", cfg.style)
        assertEquals(96, cfg.bpm)
        assertEquals(1.35, cfg.heat)
        assertTrue(cfg.fill)
        assertEquals("melodic bass in D minor, 96 bpm", cfg.prompt)
        assertEquals(8, cfg.bufferBars)
        // Variation + MidiMus
        val v = fullScene().toConfig()
        assertNotNull(v)
        assertEquals(LoopMode.VARIATION, v.mode)
        assertEquals(MidiLoopModels.MIDIMUS_V2, v.modelId)
        assertEquals("melodic bass in D minor, 96 bpm", v.prompt)
    }

    @Test fun encodingIsDeterministicAndLeavesNoTempFile() {
        val dir = tmpDir()
        val file = File(dir, "scenes.json")
        val slots = (0 until 8).map { if (it % 2 == 0) drumScene("S$it", trk = it) else null }
        val e1 = PerformanceScenes.encode(slots)
        val e2 = PerformanceScenes.encode(slots)
        assertEquals(e1, e2)
        val store = PerformanceSceneStore(file)
        store.save(slots)
        assertEquals(e1, file.readText())
        assertEquals(listOf("scenes.json"), dir.list()!!.toList(), "no .tmp left behind")
        // load -> save keeps the same bytes
        val loaded = store.load()
        store.save(loaded)
        assertEquals(e1, file.readText())
    }

    @Test fun matchesIgnoresNameAndDetectsChangedParameters() {
        val a = drumScene("A", trk = 1)
        val b = a.copy(name = "B")
        assertTrue(PerformanceScenes.matches(a, b), "same stage fields match despite different names")
        assertFalse(PerformanceScenes.matches(a, a.copy(bpm = 121)))
        assertFalse(PerformanceScenes.matches(a, a.copy(ahead = 3)))
        assertFalse(PerformanceScenes.matches(a, a.copy(loopId = "loop-9")))
        assertFalse(PerformanceScenes.matches(a, a.copy(modelId = MidiLoopModels.MIDIMUS_V2)))
    }

    @Test fun summaryAndDisplayNameAreReadable() {
        val s = drumScene("", trk = 1)
        assertEquals("Сцена 2", s.displayName(1))
        assertEquals("Сет A", drumScene("Сет A").displayName(0))
        val sum = s.summary()
        assertTrue(sum.contains("T2"), sum)
        assertTrue(sum.contains("Drums Edge"), sum)
        assertTrue(sum.contains("2 т."), sum)
        assertTrue(sum.contains("REPLACE"), sum)
        assertTrue(sum.contains("120 BPM"), sum)
        assertTrue(sum.contains("continuation"), sum)
        assertTrue(sum.contains("rock"), sum)
    }
}