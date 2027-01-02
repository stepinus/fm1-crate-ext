package fm1.core

import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Stage 3 (beta.10) tests: pack pipeline, queue persistence/pause/cancel, pack diff for the three
 * write policies, loop/slice edits + slice audition + «regenerate with the same seed», local
 * library survival, virtual FM-1 bridge (bank + KIT_PUT/KIT_GET/KIT_NAMES), the chat tools
 * (pack 16 → plan, kit build confirm=false/true) and the 16+16 pads memory check.
 */
class Stage3PipelineTest {
    private fun tmp(name: String): File = File("build/tmp/stage3-$name-${System.nanoTime()}").apply { mkdirs() }

    private fun layout(): KitLayout {
        val s = javaClass.classLoader.getResourceAsStream("samples/kitdata.json")
            ?: error("samples/kitdata.json missing from test resources")
        return s.use { KitLayout.parse(it.reader().readText()) }
    }

    /** Deterministic per-seed one-shot generator: a decaying sine, visibly different per seed. */
    private class ToneGen : SampleGenerator {
        val requests = ArrayList<SampleGenerateRequest>()
        override suspend fun generate(request: SampleGenerateRequest): SampleGenerateResult {
            requests += request
            val sr = 44_100
            val n = sr / 4
            val f = 110.0 + (request.seed % 40) * 8.0
            val seedShift = (request.seed * 7919 % 1000) / 100000.0
            val x = DoubleArray(n) { i -> 0.6 * Math.exp(-3.0 * i / n) * sin(2.0 * PI * (f + seedShift) * i / sr) }
            return SampleGenerateResult(ok = true, samples = x, sampleRate = sr)
        }
    }

    private class ToneTextureGen : TextureGenerator {
        override suspend fun generate(request: TextureGenerateRequest): TextureGenerateResult {
            val sr = 44_000
            val n = sr
            val x = DoubleArray(n) { i -> 0.5 * Math.exp(-4.0 * i / n) * sin(2.0 * PI * (220.0 + (request.seed % 10) * 5) * i / sr) }
            return TextureGenerateResult(ok = true, samples = x, sampleRate = sr)
        }
    }

    private fun pad(id: String, name: String, frames: Int = 22050) = GeneratedPad(
        id = id, name = name, category = "kick", model = Stage3.MODEL_TINYGROOVE,
        prompt = "909 techno kick", tags = listOf("genre:techno"), seed = 7, file = "$name.wav",
        rate = 22050, frames = frames, createdAt = 1,
    )

    private fun draft(names: List<String>) = BankDraft(
        base = BankBase(0, 0, 0, null),
        slots = names.mapIndexed { i, n -> BankDraftSlot(kind = BankDraftSlot.Kind.NEW, name = n, file = "$n.wav") },
    )

    // ---- (D) loop / slices editing on a generated pad ----

    @Test fun loopAndSlicesEditGeneratedPad() {
        val p = pad("p1", "kick_1", frames = 22050)
        val loopy = SampleEdits.setLoop(p, 1000, 5000)
        assertContentEquals(intArrayOf(1000, 5000), loopy.loop)
        // Loop edges clamp to the pad and keep start < end.
        val clamped = SampleEdits.setLoop(p, -10, 999999)
        assertContentEquals(intArrayOf(0, 22050), clamped.loop)
        assertTrue(SampleEdits.setLoop(p, 5000, 100).loop!![0] < SampleEdits.setLoop(p, 5000, 100).loop!![1])
        // Moving one edge, clearing.
        val moved = SampleEdits.moveLoopEdge(loopy, 0, 2000)
        assertEquals(2000, moved.loopStart)
        assertEquals(5000, moved.loopEnd)
        assertNull(SampleEdits.clearLoop(loopy).loop)

        // Slices 4/8/16: even grid starting at 0, strictly increasing, 65536 scale.
        for (count in listOf(4, 8, 16)) {
            val s = SampleEdits.setSliceCount(p, count)
            assertEquals(count, s.slices.size, "slice count $count")
            assertEquals(0, s.slices.first())
            assertEquals(65536 / count, s.slices[1])
            assertTrue(s.slices.zipWithNext().all { (a, b) -> a < b })
            assertEquals(count, SampleEdits.sliceRanges(s).size)
            assertTrue(SampleEdits.sliceRanges(s).all { it.first <= it.last })
            assertEquals(22050, SampleEdits.sliceRanges(s).last().last + 1, "last slice ends at the pad end")
        }
        // Custom slice point: add / move / remove, boundaries kept.
        val s4 = SampleEdits.setSliceCount(p, 4)
        val added = SampleEdits.addSlice(s4, 8000)
        assertEquals(5, added.slices.size)
        val movedPt = SampleEdits.moveSlice(added, 1, 12000)
        assertEquals(12000, movedPt.slices[1])
        assertEquals(3, SampleEdits.removeSlice(s4, 2).slices.size)
        assertTrue(SampleEdits.clearSlices(s4).slices.isEmpty())
        // Unsupported slice counts are rejected.
        assertTrue(runCatching { SampleEdits.evenSlices(5) }.isFailure)
    }

    @Test fun sliceAuditionReturnsTheSlicePcm() {
        val dir = tmp("audition")
        val gen = ToneGen()
        val res = runBlocking { gen.generate(SampleGenerateRequest("kick", seed = 3)) }
        val processed = SampleWav.postProcess(res.samples, res.sampleRate)!!
        val wav = SampleWav.writeNewWav(dir, "tg_kick_3", processed.wavBytes)
        val p = pad("p2", "kick_3", frames = processed.frames).copy(file = wav.name)
        val withSlices = SampleEdits.setSliceCount(p, 4)
        val ranges = SampleEdits.sliceRanges(withSlices)
        for (i in ranges.indices) {
            val pcm = SampleEdits.slicePcm(withSlices, i, dir)
            assertNotNull(pcm, "slice $i pcm")
            assertEquals(ranges[i].last - ranges[i].first + 1, pcm.size, "slice $i length")
            assertTrue(pcm.any { it != 0 }, "slice $i is audible")
        }
        assertNull(SampleEdits.slicePcm(withSlices, 9, dir))
        // No slices → no audition, but the whole WAV decodes.
        assertNull(SampleEdits.slicePcm(p, 0, dir))
        assertEquals(processed.frames, SampleEdits.pcmOf(p, dir)!!.size)
    }

    @Test fun regenerateWithTheSameSeedKeepsTheSoundAndEdits() = runBlocking {
        val dir = tmp("regen")
        val gen = ToneGen()
        val base = GeneratedPad(
            name = "kick_1", category = "kick", model = Stage3.MODEL_TINYGROOVE,
            prompt = "909 techno kick", tags = listOf("genre:techno"), seed = 11, file = "old.wav",
            rate = 22050, frames = 5512, createdAt = 1,
        )
        val first = SampleEdits.regenerate(base, gen, null, dir)
        val edited = SampleEdits.setLoop(SampleEdits.setSliceCount(first, 8), 100, 4000)
        val second = SampleEdits.regenerate(edited, gen, null, dir)
        assertTrue(File(dir, second.file).isFile)
        // Same seed + params → identical audio, so the loop/slices stay valid and are carried over.
        assertContentEquals(File(dir, first.file).readBytes(), File(dir, second.file).readBytes())
        assertEquals(edited.loopStart, second.loopStart)
        assertEquals(edited.loopEnd, second.loopEnd)
        assertEquals(edited.slices, second.slices)
        assertTrue(gen.requests.all { it.seed == 11L }, "same seed on every regeneration")
        // A different seed produces a different sound.
        val other = SampleEdits.regenerate(edited.copy(seed = 12), gen, null, dir)
        assertFalse(File(dir, first.file).readBytes().contentEquals(File(dir, other.file).readBytes()))
        // Texture model goes through TinyAudio-MF and trims to one-shot.
        val tex = GeneratedPad(name = "texture_1", category = "texture", model = Stage3.MODEL_TEXTURE, prompt = "low sub boom", seed = 3, file = "t.wav")
        val texPad = SampleEdits.regenerate(tex, null, ToneTextureGen(), dir)
        assertTrue(texPad.frames in 1..44100)
        assertTrue(File(dir, texPad.file).isFile)
        // No generator → honest error.
        assertTrue(runCatching { SampleEdits.regenerate(tex, null, null, dir) }.isFailure)
    }

    // ---- (B) pack diff before commit for all three policies ----

    @Test fun packDiffCoversAllWritePolicies() {
        val d = draft(listOf("user_a", "user_b", "user_c"))
        val pack = (1..4).map { GeneratedPad(name = "pad_$it", category = "kick", seed = it.toLong(), file = "pad_$it.wav") }

        val append = PackPlanner.diff(d, pack, PackPolicy.APPEND)
        assertEquals(4, append.added); assertEquals(0, append.replaced); assertEquals(0, append.removed)
        assertEquals(listOf(3, 4, 5, 6), append.entries.map { it.slot })
        assertTrue(append.entries.all { it.action == "append" })
        assertTrue(append.text().contains("Политика: Дописать в конец"))
        assertTrue(append.text().contains("сэмплов в паке: 4"))

        val sel = PackPlanner.diff(d, pack, PackPolicy.REPLACE_SELECTED, listOf(0, 2))
        assertEquals(2, sel.replaced); assertEquals(2, sel.added); assertEquals(1, sel.kept)
        assertEquals("replace", sel.entries.first { it.slot == 0 }.action)
        assertEquals("user_a", sel.entries.first { it.slot == 0 }.oldName)
        assertEquals("pad_1", sel.entries.first { it.slot == 0 }.newName)
        assertEquals("replace", sel.entries.first { it.slot == 2 }.action)
        assertTrue(sel.entries.any { it.action == "append" && it.newName == "pad_3" })
        // Replacing more cells than the pack has: only the pack fills the first cells.
        val fewer = PackPlanner.diff(d, pack.take(1), PackPolicy.REPLACE_SELECTED, listOf(0, 1, 2))
        assertEquals(1, fewer.replaced); assertEquals(0, fewer.added); assertEquals(2, fewer.kept)

        val all = PackPlanner.diff(d, pack, PackPolicy.REPLACE_ALL)
        assertEquals(3, all.removed); assertEquals(4, all.replaced); assertEquals(0, all.added); assertEquals(0, all.kept)
        assertEquals(3, all.entries.count { it.action == "remove" })
        assertTrue(all.entries.any { it.action == "replace" && it.oldName == null && it.newName == "pad_4" })
        // The diff never mutates the draft.
        assertEquals(3, d.slots.size)
        assertEquals(listOf("Дописать в конец", "Заменить выбранные ячейки", "Заменить весь банк этим паком"), PackPolicy.values().map { PackPlanner.policyLabel(it) })
    }

    // ---- (C) background queue: 16+16 pads, pause/resume/cancel, restart recovery ----

    @Test fun queueGenerates16Plus16PadsAndReports() = runBlocking {
        // 16 drum pads + 16 texture pads: the full 32-slot pack, generated sequentially with no PCM kept.
        val dir = tmp("queue32")
        val inbox = File(dir, "inbox").apply { mkdirs() }
        val q = GenerationQueue(File(dir, "queue.json"))
        val drumItems = GenerationQueue.drumItems(16, baseSeed = 0)
        val textureItems = (0 until 16).map { i ->
            QueueItem(id = "t$i", name = "texture_${i + 1}", category = "texture", model = Stage3.MODEL_TEXTURE, prompt = "low sub boom", seed = 100L + i)
        }
        q.reset(drumItems + textureItems)
        assertEquals(32, q.state.total)
        assertEquals("Готово: 0 из 32, в очереди: 32", q.state.report())
        val progress = ArrayList<Pair<Int, Int>>()
        val pads = ArrayList<GeneratedPad>()
        val rc = Runtime.getRuntime()
        System.gc()
        val memBefore = rc.totalMemory() - rc.freeMemory()
        val end = q.run(
            sampleGenerator = ToneGen(), textureGenerator = ToneTextureGen(), outDir = inbox,
            onProgress = { done, total, _ -> progress += done to total },
            onPad = { pads += it },
        )
        assertTrue(end.finished)
        assertEquals(32, end.done)
        assertEquals("Готово: 32 из 32", end.report())
        assertEquals(32, pads.size)
        assertEquals(32, pads.map { it.file }.toSet().size, "every packed file has its own name")
        assertTrue(pads.none { it.frames <= 0 }, "every pad is non-empty")
        assertTrue(pads.all { File(inbox, it.file).isFile })
        assertTrue(progress.isNotEmpty() && progress.last().first == 32 && progress.all { it.second == 32 })
        // Memory stayed bounded: 32 pads' audio is never held in RAM at once (only their files/metadata).
        System.gc()
        val memAfter = rc.totalMemory() - rc.freeMemory()
        assertTrue(memAfter - memBefore < 96L * 1024 * 1024, "32 generated pads used ${(memAfter - memBefore) / (1024 * 1024)} MB")
    }

    @Test fun queuePausesResumesCancelsAndSurvivesRestart() = runBlocking {
        val dir = tmp("queue-ctl")
        val inbox = File(dir, "inbox").apply { mkdirs() }
        val file = File(dir, "queue.json")

        // Pause before the run: nothing is generated until resume.
        val q1 = GenerationQueue(file, pausePollMs = 10)
        q1.reset(GenerationQueue.drumItems(3))
        q1.pause()
        assertEquals("Готово: 0 из 3, в очереди: 3 (пауза)", q1.state.report())
        val pads = ArrayList<GeneratedPad>()
        val job = launch { q1.run(ToneGen(), null, inbox, onPad = { pads += it }) }
        delay(150)
        assertEquals(0, pads.size, "paused queue must not generate")
        assertEquals(0, q1.state.done)
        q1.resumeQueue()
        job.join()
        assertEquals(3, q1.state.done)
        assertEquals("Готово: 3 из 3", q1.state.report())

        // Restart: a RUNNING item left on disk goes back to QUEUED and the run resumes.
        val q2 = GenerationQueue(file)
        q2.reset(GenerationQueue.drumItems(2))
        val broken = QueueState(items = q2.state.items.mapIndexed { i, it -> if (i == 0) it.copy(status = QueueStatus.RUNNING) else it })
        File(dir, "queue2.json").writeText(Json.encodeToString(QueueState.serializer(), broken))
        val q3 = GenerationQueue(File(dir, "queue2.json"))
        val loaded = q3.load()
        assertEquals(2, loaded.total)
        assertEquals(QueueStatus.QUEUED, loaded.items[0].status, "interrupted RUNNING item is re-queued")
        val end2 = q3.run(ToneGen(), null, inbox)
        assertEquals(2, end2.done)

        // Cancel: queued items turn CANCELLED and are not generated.
        val q4 = GenerationQueue(File(dir, "queue3.json"))
        q4.reset(GenerationQueue.drumItems(4))
        q4.cancel()
        assertTrue(q4.state.items.all { it.status == QueueStatus.CANCELLED })
        assertEquals("Готово: 0 из 4, отменено: 4", q4.state.report())
        val end4 = q4.run(ToneGen(), null, inbox)
        assertEquals(0, end4.done)
        assertEquals(4, end4.cancelled)
        // clearFinished drops done/failed/cancelled rows, keeps queued ones.
        val q5 = GenerationQueue(File(dir, "queue4.json"))
        q5.reset(GenerationQueue.drumItems(2))
        q5.cancel()
        assertEquals(0, q5.clearFinished().total)
        // A failed generator marks the slot FAILED and continues with the rest.
        val q6 = GenerationQueue(File(dir, "queue5.json"))
        q6.reset(GenerationQueue.drumItems(2))
        val failing = object : SampleGenerator {
            override suspend fun generate(request: SampleGenerateRequest) =
                SampleGenerateResult(ok = false, error = "модель не скачана")
        }
        val end6 = q6.run(failing, null, inbox)
        assertEquals(2, end6.failed)
        assertEquals("Готово: 0 из 2, ошибок: 2", end6.report())
        assertTrue(end6.items.all { it.error!!.contains("модель не скачана") })
        // A run with no generator is an honest per-slot error, not a crash.
        val q7 = GenerationQueue(File(dir, "queue6.json"))
        q7.reset(GenerationQueue.drumItems(1))
        assertEquals(1, q7.run(null, null, inbox).failed)
    }

    // ---- (E) local library: survives restarts, re-fills the inbox ----

    @Test fun librarySurvivesRestartAndRefillsTheInbox() {
        val dir = tmp("lib")
        val inbox1 = File(dir, "inbox1").apply { mkdirs() }
        val wav = File(inbox1, "tg_kick_7.wav").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val lib1 = GeneratedLibrary(File(dir, "library"))
        val p = pad("lib1", "kick_7").copy(file = wav.name)
        val saved = lib1.addPad(p, wav)
        lib1.addKit(GeneratedKit(name = "GenKit", slot = 1, keys = listOf("user:${p.id}"), pads = listOf(p.id), seed = 7))
        lib1.updatePad(saved.copy(loopStart = 10, loopEnd = 500, slices = SampleEdits.evenSlices(8)))
        assertTrue(File(dir, "library/library.json").isFile)
        assertTrue(File(dir, "library/pads/lib1.wav").isFile, "WAV is copied into the library")

        // New instance = app restart.
        val lib2 = GeneratedLibrary(File(dir, "library")).load()
        assertEquals(1, lib2.pads.size)
        val back = lib2.pads.single()
        assertEquals("kick_7", back.name)
        assertEquals(7L, back.seed)
        assertEquals(Stage3.MODEL_TINYGROOVE, back.model)
        assertEquals(listOf("genre:techno"), back.tags)
        assertEquals(10, back.loopStart)
        assertEquals(8, back.slices.size)
        assertEquals(1, lib2.kits.size)
        assertEquals("GenKit", lib2.kits.single().name)
        assertEquals("user:${p.id}", lib2.kits.single().keys.single())
        assertNotNull(lib2.findPad("kick_7"))

        // The inbox deleted its WAVs: restoreToInbox copies them back for re-filling the bank/kit.
        val inbox2 = File(dir, "inbox2").apply { mkdirs() }
        val restored = lib2.restoreToInbox(lib2.pads, inbox2)
        assertEquals(1, restored.size)
        assertTrue(File(inbox2, restored.single().file).isFile)
        assertContentEquals(byteArrayOf(1, 2, 3, 4), File(inbox2, restored.single().file).readBytes())
        // wavOf prefers the library copy even if the inbox is gone.
        assertTrue(lib2.wavOf(back).isFile)
        // Removal cleans the metadata and the library WAV.
        assertTrue(lib2.removeKit(lib2.kits.single().id))
        assertFalse(lib2.removeKit("nope"))
        assertTrue(lib2.removePad("lib1"))
        assertFalse(lib2.removePad("lib1"))
        assertFalse(File(dir, "library/pads/lib1.wav").exists())
        assertEquals(0, GeneratedLibrary(File(dir, "library")).load().pads.size)
    }

    // ---- (G) virtual FM-1 bridge (bank protocol + KIT_PUT / KIT_GET / KIT_NAMES) ----

    @Test fun virtualFm1BridgeSpeaksBankAndKitProtocols() = runBlocking {
        val lay = layout()
        val bridge = VirtualFm1Bridge(layout = lay)
        val kitClient = KitClient(bridge, lay)
        // KIT_NAMES on a fresh bridge: 8 empty user kits.
        val names = kitClient.kitNames()
        assertEquals(KitLayout.USER_KITS, names.size)
        assertTrue(names.all { it.isEmpty() })

        // Build a valid kit image from the first factory kit and put it.
        val base = KitImage.parse(lay.kits.first().img, lay)!!
        val img = KitMaker.kitImage(
            lay, base, "VKit", List(lay.keyCount) { KitKeyChoice.factory(it % lay.nfact) },
            (0 until lay.keyCount).toSet(), emptyList(),
        )
        assertEquals(0, kitClient.kitPut(2, img), "KIT_PUT accepted")
        val readBack = kitClient.kitGet(2)
        assertNotNull(readBack)
        assertEquals("VKit", readBack.name)
        assertEquals("VKit", kitClient.kitNames()[2])
        assertEquals("VKit", bridge.kitNames[2])
        assertEquals(setOf(2), bridge.kitPutLog.map { it.first }.toSet())
        // Slot out of range is refused by the client; empty slot reads back null.
        assertNull(kitClient.kitGet(5))
        assertTrue(runCatching { kitClient.kitGet(9) }.isFailure)
        // KIT_PUT rc override is surfaced honestly.
        bridge.kitPutRc = 5
        assertEquals(5, kitClient.kitPut(3, img))
        bridge.kitPutRc = null

        // Bank protocol: empty -> append files via the same BankSession/editor path the app uses -> CRC ok.
        val inbox = tmp("bridge-inbox")
        val gen = ToneGen()
        val files = (0 until 3).map { i ->
            val r = gen.generate(SampleGenerateRequest("kick", seed = i.toLong()))
            val p = SampleWav.postProcess(r.samples, r.sampleRate)!!
            SampleWav.writeNewWav(inbox, "tg_kick_$i", p.wavBytes).name
        }
        val session = BankSession(bridge, inbox)
        val ed = BankDraftEditor(session)
        val draft = session.withBankSession { ed.load() }
        val added = ed.addFiles(draft, files)
        val plan = session.planFromDraft(added)
        assertTrue(session.commit(plan.planId, confirm = true).contains("\"committed\":true"))
        val items = bridge.bankItems()
        assertEquals(3, items.size, "3 samples are in the virtual bank")
        assertTrue(bridge.requestLog.contains(Bank.CMD_KIT_GET))
        assertTrue(bridge.requestLog.contains(Bank.CMD_KIT_PUT))
        assertTrue(bridge.requestLog.contains(Bank.CMD_KIT_NAMES))
        assertEquals(bridge.sessionBegins, bridge.sessionEnds, "bank sessions are balanced")
    }

    // ---- (F) chat tools: pack 16 → plan; kit build without/with confirm ----

    @Test fun packGenerateAndKitBuildTools() = runBlocking {
        val lay = layout()
        val dir = tmp("tools")
        val inbox = File(dir, "inbox").apply { mkdirs() }
        val stage3 = File(dir, "generated").apply { mkdirs() }
        val device = FakeBankDevice()
        val gen = ToneGen()
        val set = AssistantToolSet(
            device = device, bankInbox = inbox, sampleGenerator = gen,
            stage3Dir = stage3, kitLayout = lay,
        )

        // «сгенерируй 16 драм-сэмплов и залей в слоты 1–16»: one call → 16 pads + bank plan.
        val out = set.samplePackGenerate.execute(Fm1SamplePackGenerateArgs(count = 16, model = "tinygroove", applyToBank = true))
        val o = Json.parseToJsonElement(out).jsonObject
        assertTrue(o["ok"]!!.jsonPrimitive.boolean, out.take(300))
        assertEquals(16, o["generated"]!!.jsonPrimitive.int)
        assertEquals(16, gen.requests.size)
        assertEquals(16, gen.requests.map { it.seed }.toSet().size, "every slot has its own seed")
        assertEquals(16, o["pads"]!!.jsonArray.size)
        val plan = o["plan"]!!.jsonObject
        assertEquals(16, plan["samples"]!!.jsonPrimitive.int)
        val planId = plan["plan_id"]!!.jsonPrimitive.content
        assertTrue(planId.isNotBlank())
        // The plan is only a plan: nothing was written to the FM-1 bank.
        assertNull(device.image, "pack tool must not commit the bank")
        assertEquals(0, device.kitPutLog.size)
        // Pads landed in the local library with provenance (name, model, seed, tags).
        val lib = GeneratedLibrary(File(stage3, "library")).load()
        assertEquals(16, lib.pads.size)
        assertTrue(lib.pads.all { it.model == Stage3.MODEL_TINYGROOVE && it.file.endsWith(".wav") })
        assertEquals(16, lib.pads.map { it.seed }.toSet().size)
        assertEquals(1, lib.pads.count { it.name == "bongo_1" }); assertEquals(16, lib.pads.map { it.category }.toSet().size)
        // The saved queue state shows the report «N из N».
        assertTrue(out.contains("Готово: 16 из 16"), out.take(400))

        // fm1_generated_library (read-only) lists what was generated.
        val libOut = Json.parseToJsonElement(set.generatedLibrary.execute(Fm1GeneratedLibraryArgs())).jsonObject
        assertEquals(16, libOut["pads"]!!.jsonArray.size)
        assertEquals(0, libOut["kits"]!!.jsonArray.size)

        // «собери кит из последних 11 и сохрани как KIT»: confirm=false writes nothing.
        val planKit = Json.parseToJsonElement(set.kitBuild.execute(Fm1KitBuildArgs(name = "GenKit", slot = 0, count = 11, confirm = false))).jsonObject
        assertTrue(planKit["confirm_required"]!!.jsonPrimitive.boolean)
        assertEquals(false, planKit["writes"]!!.jsonPrimitive.boolean)
        assertEquals(11, planKit["keys"]!!.jsonArray.size)
        assertEquals(0, device.kitPutLog.size)
        assertNull(device.image)
        assertNull(device.kitImages[0])

        // confirm=true: bank commit + KIT_PUT + KIT_GET readback; the kit is saved in the library.
        val built = Json.parseToJsonElement(set.kitBuild.execute(Fm1KitBuildArgs(name = "GenKit", slot = 1, count = 11, confirm = true))).jsonObject
        assertTrue(built["ok"]!!.jsonPrimitive.boolean, built.toString().take(400))
        assertEquals(0, built["rc"]!!.jsonPrimitive.int)
        assertEquals("GenKit", built["readback_name"]!!.jsonPrimitive.content)
        assertTrue(built["bank_committed"]!!.jsonPrimitive.boolean)
        assertEquals(1, device.kitPutLog.size)
        assertEquals(1, device.kitPutLog.single().first)
        assertNotNull(device.kitImages[1])
        assertEquals("GenKit", device.kitNames[1])
        // The bank now holds all 16 generated samples (the 11 kit pads are among them).
        val items = Bank.keptOf(device.image!!)
        assertEquals(11, items.size)
        assertEquals(11, built["keys"]!!.jsonArray.size)
        val lib2 = GeneratedLibrary(File(stage3, "library")).load()
        assertEquals(1, lib2.kits.size)
        assertEquals("GenKit", lib2.kits.single().name)
        assertEquals(1, lib2.kits.single().slot)
        assertEquals(11, lib2.kits.single().pads.size)

        // Honest errors: slots out of range, unknown pad, missing layout.
        val bad = set.kitBuild.execute(Fm1KitBuildArgs(name = "GenKit", slot = 9, count = 11, confirm = true))
        assertTrue(bad.contains("K1..K8"), bad)
        val noPad = set.kitBuild.execute(Fm1KitBuildArgs(name = "GenKit", pads = "nope", confirm = false))
        assertTrue(noPad.contains("не найдены"), noPad)
        val noLayout = AssistantToolSet(device = device, bankInbox = inbox, sampleGenerator = gen, stage3Dir = stage3)
        assertTrue(noLayout.kitBuild.execute(Fm1KitBuildArgs(confirm = false)).contains("kitdata.json"))
        // No generator → an honest error, not a fabricated sound.
        val noGen = AssistantToolSet(device = device, bankInbox = inbox, stage3Dir = stage3, kitLayout = lay)
        assertTrue(noGen.samplePackGenerate.execute(Fm1SamplePackGenerateArgs(count = 4)).contains("недоступен"))
    }

    @Test fun texturePackAndFactoryFill() = runBlocking {
        val lay = layout()
        val dir = tmp("texture-pack")
        val inbox = File(dir, "inbox").apply { mkdirs() }
        val stage3 = File(dir, "generated").apply { mkdirs() }
        val device = FakeBankDevice()
        val set = AssistantToolSet(
            device = device, bankInbox = inbox, sampleGenerator = ToneGen(),
            textureGenerator = ToneTextureGen(), stage3Dir = stage3, kitLayout = lay,
        )
        // TinyAudio-MF texture pack: 4 textures with distinct seeds (no bank plan).
        val out = Json.parseToJsonElement(set.samplePackGenerate.execute(
            Fm1SamplePackGenerateArgs(count = 4, model = "tinyaudio-mf", prompt = "low sub boom", seed = 5)
        )).jsonObject
        assertTrue(out["ok"]!!.jsonPrimitive.boolean, out.toString().take(300))
        assertEquals(4, out["generated"]!!.jsonPrimitive.int)
        assertEquals(Stage3.MODEL_TEXTURE, out["model"]!!.jsonPrimitive.content)
        val lib = GeneratedLibrary(File(stage3, "library")).load()
        assertEquals(4, lib.pads.size)
        assertTrue(lib.pads.all { it.model == Stage3.MODEL_TEXTURE && it.prompt == "low sub boom" })
        assertEquals(listOf(5L, 6L, 7L, 8L), lib.pads.map { it.seed }.sorted())
        // Fewer than 11 pads for a kit: the rest of the keys are filled with factory samples.
        val planKit = Json.parseToJsonElement(set.kitBuild.execute(Fm1KitBuildArgs(name = "TexKit", slot = 2, confirm = false))).jsonObject
        val keys = planKit["keys"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(11, keys.size)
        assertTrue(keys.any { it.contains("=factory:") }, keys.toString())
        assertTrue(keys.any { it.contains("=user:") }, keys.toString())
        // Too many requested pads: capped at 11 keys, never more than the kit has.
        val built = Json.parseToJsonElement(set.kitBuild.execute(Fm1KitBuildArgs(name = "TexKit", slot = 2, pads = lib.pads.joinToString(",") { it.name }, confirm = true))).jsonObject
        assertTrue(built["ok"]!!.jsonPrimitive.boolean, built.toString().take(400))
        assertEquals(11, built["keys"]!!.jsonArray.size)
    }
}
