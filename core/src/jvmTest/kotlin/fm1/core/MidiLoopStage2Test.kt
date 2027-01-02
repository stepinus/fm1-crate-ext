package fm1.core

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Stage 2 (beta.9) core: MIDI loop codec/library, model catalog + manual selection, Drums Edge
 * adapter, MidiMus tokenizer/sampler/prompt/generator, preview synth, chat tools and safety.
 */
class MidiLoopStage2Test {
    private fun tempDir(prefix: String): File = Files.createTempDirectory(prefix).toFile()

    private fun sampleLoop(): MidiLoop = MidiLoop(
        id = "loop-test",
        name = "test",
        modelId = MidiLoopModels.MIDIMUS_V2,
        bars = 2, bpm = 124, key = "A", scale = "minor", seed = 7,
        parts = listOf(
            MidiLoopPart("melody", 0, 4, listOf(
                MidiLoopNote(69, 90, 0, 240, 0),
                MidiLoopNote(72, 80, 960, 480, 0),
                MidiLoopNote(76, 100, 1800, 480, 0), // crosses bar 2 end (1920... no: 1800+480=2280 < 3840) fine
            )),
            MidiLoopPart("bass", 1, 32, listOf(
                MidiLoopNote(33, 100, 0, 960, 1),
                MidiLoopNote(36, 100, 1920, 960, 1),
            )),
        ),
    )

    @Test fun midiCodecRoundTrip() {
        val loop = sampleLoop()
        val bytes = MidiLoopOps.toMidiBytes(loop)
        assertEquals("MThd", String(bytes, 0, 4, Charsets.US_ASCII))
        val parsed = MidiLoopOps.fromMidiBytes(bytes, id = "x", name = "parsed", modelId = "import")
        assertNotNull(parsed)
        assertEquals(124, parsed.bpm)
        assertEquals(2, parsed.bars)
        assertEquals(5, parsed.noteCount)
        val byRole = parsed.parts.associateBy { it.role }
        assertEquals(4, byRole["melody"]?.program)
        assertEquals(32, byRole["bass"]?.program)
        val melody = byRole["melody"]!!.notes.sortedBy { it.startTick }
        assertEquals(listOf(69, 72, 76), melody.map { it.pitch })
        assertEquals(listOf(0, 960, 1800), melody.map { it.startTick })
        assertEquals(listOf(240, 480, 480), melody.map { it.durTick })
        assertEquals(listOf(0, 0, 0), melody.map { it.channel })
        assertEquals(listOf(90, 80, 100), melody.map { it.velocity })
        val bass = byRole["bass"]!!.notes.sortedBy { it.startTick }
        assertEquals(listOf(33, 36), bass.map { it.pitch })
        assertEquals(listOf(1, 1), bass.map { it.channel })
    }

    @Test fun sliceBarsClampsNotesCrossingEnd() {
        val loop = MidiLoop(
            id = "l", bars = 4, bpm = 120,
            parts = listOf(MidiLoopPart("melody", 0, 0, listOf(
                MidiLoopNote(60, 90, 0, 480, 0),
                MidiLoopNote(62, 90, 1900, 200, 0), // crosses 2-bar limit 3840? no; use 3rd bar start
                MidiLoopNote(64, 90, 3800, 400, 0), // starts in bar 2, crosses the 2-bar limit 3840
                MidiLoopNote(65, 90, 3840, 480, 0), // starts exactly at bar 3 -> dropped
                MidiLoopNote(67, 90, 5000, 480, 0), // dropped
            ))),
        )
        val sliced = MidiLoopOps.sliceBars(loop, 2)
        assertEquals(2, sliced.bars)
        assertEquals(3840, sliced.totalTicks)
        assertEquals(listOf(60, 62, 64), sliced.parts[0].notes.map { it.pitch })
        assertEquals(40, sliced.parts[0].notes.last().durTick, "note crossing the limit is clamped to the limit")
    }

    @Test fun libraryPersistsAcrossInstancesAndImportExport() {
        val dir = tempDir("fm1-loops")
        val lib = MidiLoopLibrary(dir)
        val saved = lib.save(sampleLoop().copy(createdAt = 1700000000000L, tags = listOf("test", "melody")))
        assertEquals("loop-test", saved.id)
        assertTrue(File(dir, "loop-test.json").isFile)
        assertTrue(File(dir, "loop-test.mid").isFile)

        // New instance = app restart; metadata + notes survive.
        val reopened = MidiLoopLibrary(dir)
        val list = reopened.list()
        assertEquals(1, list.size)
        val loaded = reopened.load("loop-test")!!
        assertEquals(5, loaded.noteCount)
        assertEquals(listOf("test", "melody"), loaded.tags)
        assertEquals(7L, loaded.seed)
        assertEquals("A", loaded.key)

        // Export .mid and import it back as a new loop.
        val midi = reopened.exportMidi("loop-test")!!
        assertEquals("MThd", String(midi, 0, 4, Charsets.US_ASCII))
        val imported = reopened.importMidi(midi, "imported loop", createdAt = 1700000001000L)
        assertNotNull(imported)
        assertEquals("import", imported.modelId)
        assertEquals(5, imported.noteCount)
        assertEquals(124, imported.bpm)
        assertEquals("imported loop", imported.name)
        assertEquals(2, reopened.list().size)
        assertNull(reopened.importMidi(ByteArray(0), "bad"), "invalid bytes are rejected")
        assertNull(reopened.load("../etc/passwd"), "path traversal id rejected")
        assertTrue(reopened.delete("loop-test"))
        assertEquals(1, reopened.list().size)
    }

    @Test fun drumsEdgeLoopModelIsDeterministicAndHonest() = runBlocking {
        val req = MidiLoopGenerateRequest(modelId = MidiLoopModels.DRUMS_EDGE, bars = 2, bpm = 124, style = "rock", seed = 42)
        val a = DrumsEdgeLoopModel.generate(req)
        val b = DrumsEdgeLoopModel.generate(req)
        assertTrue(a.ok && b.ok)
        val la = a.loop!!
        assertTrue(la.noteCount > 0)
        assertEquals(2, la.bars)
        assertEquals(124, la.bpm)
        assertEquals("drumsedge", la.modelId)
        assertEquals(listOf("drums"), la.parts.map { it.role })
        assertEquals(9, la.parts[0].channel)
        val pitches = la.parts[0].notes.map { it.pitch }.toSet()
        assertTrue(pitches.all { it in DrumsEdgeLoopModel.DRUM_PITCH.values }, pitches.toString())
        assertTrue(pitches.isNotEmpty())
        assertEquals(la.parts, b.loop!!.parts, "same seed/params -> same notes")

        val other = DrumsEdgeLoopModel.generate(req.copy(seed = 43)).loop!!
        assertTrue(other.parts != la.parts, "different seed changes the pattern")

        // 4 bars = native 2-bar pattern tiled twice.
        val four = DrumsEdgeLoopModel.generate(req.copy(bars = 4)).loop!!
        assertEquals(4, four.bars)
        assertEquals(la.noteCount * 2, four.noteCount)
        val firstBar2 = la.parts[0].notes.filter { it.startTick < 2 * 1920 }
        val second = four.parts[0].notes.filter { it.startTick in 2 * 1920 until 4 * 1920 }
        assertEquals(firstBar2.map { it.pitch to (it.startTick - 0) }, second.map { it.pitch to (it.startTick - 2 * 1920) })

        val bad = DrumsEdgeLoopModel.generate(req.copy(bars = 3))
        assertFalse(bad.ok)
        assertTrue(bad.error!!.contains("2/4/8"), bad.error)
        val badStyle = DrumsEdgeLoopModel.generate(req.copy(style = "polka"))
        assertFalse(badStyle.ok)
        assertTrue(badStyle.error!!.contains("неизвестный стиль"))
    }

    

    @Test fun catalogIsManualOnlyNoAutoSelection() = runBlocking {
        assertEquals(listOf(MidiLoopModels.DRUMS_EDGE, MidiLoopModels.MIDIMUS_V2), MidiLoopModels.ORDER)
        assertEquals(2, MidiLoopCatalog.CARDS.size)
        assertEquals(MidiLoopCatalog.CARDS.map { it.id }.toSet(), MidiLoopModels.ORDER.toSet())
        val de = MidiLoopCatalog.capabilities("drumsedge")!!
        assertTrue(de.inApk && !de.requiresDownload && de.allowedBars == listOf(2, 4, 8))
        assertFalse(de.supportsPrompt)
        assertTrue(de.supportsStyle && de.supportsSeed && de.supportsBpm)
        val mm = MidiLoopCatalog.capabilities("midimus-v2")!!
        assertFalse(mm.inApk)
        assertTrue(mm.requiresDownload)
        assertTrue(mm.supportsPrompt && mm.supportsKey && mm.supportsScale && mm.supportsBpm)
        assertEquals(48_093_959L, mm.sizeBytes)
        assertEquals(64, mm.sha256.length)
        assertTrue(mm.url.startsWith("https://raw.githubusercontent.com/stepinus/fm1-crate-ext/dev/models/"))
        assertEquals("https://raw.githubusercontent.com/stepinus/fm1-crate-ext/dev/models/midimus_v2_kv.onnx", mm.url)
        assertEquals("https://github.com/stepinus/fm1-crate-ext/releases/download/models-v1/midimus_v2_kv.onnx", MidiLoopCatalog.MIDIMUS_ONNX_FALLBACK_URL)
        assertNull(MidiLoopCatalog.capabilities("auto"))
        assertNull(MidiLoopCatalog.capabilities(""))
        // The card has no quality/benchmark/speed field: there is nothing for an auto-pick to rank.
        val cardFields = MidiLoopModelCard::class.java.declaredFields.map { it.name.lowercase() }
        assertTrue(cardFields.none { it.contains("score") || it.contains("rank") || it.contains("bench") || it.contains("fast") || it.contains("auto") }, cardFields.toString())
        val capsFields = MidiLoopCapabilities::class.java.declaredFields.map { it.name.lowercase() }
        assertTrue(capsFields.none { it.contains("score") || it.contains("rank") || it.contains("bench") || it.contains("latency") }, capsFields.toString())
        // Tool with model="auto" is rejected and does not pick anything for the user.
        val set = AssistantToolSet(Noop())
        val res = set.midiLoopGenerate.execute(Fm1MidiLoopGenerateArgs(model = "auto"))
        assertFalse(Json.parseToJsonElement(res).jsonObject["ok"]!!.jsonPrimitive.boolean)
        assertTrue(res.contains("Автовыбора нет"), res)
        assertNull(set.lastLoopId)
    }

    @Test fun midiMusModelStoreTriesRawPrimaryThenReleaseFallback() = runBlocking {
        val urls = ArrayList<String>()
        val failing: ModelFetcher = { url, _, _, _ ->
            urls += url
            throw IllegalStateException("Download failed: HTTP 404")
        }
        val store = MidiMusModelStore(tempDir("midimus-store"), failing)
        assertEquals(
            listOf(ModelFileSpec(MidiLoopCatalog.MIDIMUS_ONNX, MidiLoopCatalog.MIDIMUS_ONNX_URL, 48_093_959L, MidiLoopCatalog.MIDIMUS_ONNX_SHA256)),
            store.specs,
        )
        var failed = false
        try { store.ensure() } catch (e: IllegalStateException) { failed = true }
        assertTrue(failed)
        assertEquals(listOf(MidiLoopCatalog.MIDIMUS_ONNX_URL, MidiLoopCatalog.MIDIMUS_ONNX_FALLBACK_URL), urls)
        // Raw first, then the legacy release asset; never a third attempt, nothing half-stored.
        assertFalse(store.ready())
        assertFalse(File(store.dir, "${MidiLoopCatalog.MIDIMUS_ONNX}.part").exists())
    }

    @Test fun midiMusModelStoreDoesNotFallBackOnCancellation() = runBlocking {
        val urls = ArrayList<String>()
        val cancelling: ModelFetcher = { url, _, _, _ ->
            urls += url
            throw kotlinx.coroutines.CancellationException("Загрузка отменена")
        }
        val store = MidiMusModelStore(tempDir("midimus-store-cancel"), cancelling)
        var cancelled = false
        try { store.ensure() } catch (e: kotlinx.coroutines.CancellationException) { cancelled = true }
        assertTrue(cancelled)
        assertEquals(listOf(MidiLoopCatalog.MIDIMUS_ONNX_URL), urls)
        assertFalse(store.ready())
    }

    @Test fun tokenizerMatchesReferenceLayoutAndRoundTrips() {
        val tok = MidiMusTokenizer.load()
        assertEquals(1262, tok.vocabSize)
        assertEquals(1, tok.id("<bos>"))
        assertEquals(2, tok.id("<sep>"))
        assertEquals(3, tok.id("<eos>"))
        assertEquals(4, tok.id("<unk>"))
        assertEquals(5, tok.id("SHIFT_0"))
        assertEquals(5 + 49, tok.id("TRK_0"))
        assertEquals(5 + 49 + 1, tok.id("TRK_1"))
        assertEquals(5 + 49 + 2, tok.id("P_0"))
        assertEquals(5 + 49 + 2 + 128, tok.id("D_1"))
        assertEquals("w:a", tok.itos[tok.id("w:a")])
        assertEquals(296, tok.id("w:a"), "sorted text vocab: 'a' is at offset 16 from 280")
        assertTrue(tok.id("w:a") >= 280)
        assertEquals(listOf("a", "calm", "loop", "in", "a", "minor", "at", "1", "2", "4", "bpm", "."), MidiMusTokenizer.words("A calm loop in A minor at 124 BPM."))
        val ids = tok.encodeText("A calm loop in A minor at 124 BPM.")
        assertEquals(tok.bos, ids.first())
        assertEquals(tok.sep, ids.last())
        assertEquals(ids.size, 14)

        // Decode MidiMus tokens -> loop -> encode back -> same tokens (grid notes only).
        val loop = MidiLoop(
            id = "x", bars = 2, bpm = 120,
            parts = listOf(
                MidiLoopPart("melody", 0, 0, listOf(MidiLoopNote(60, 90, 0, 240, 0), MidiLoopNote(64, 90, 480, 1920, 0))),
                MidiLoopPart("bass", 1, 32, listOf(MidiLoopNote(36, 90, 0, 480, 1))),
            ),
        )
        val enc = tok.encodeMidi(loop)
        val dec = tok.decodeMidi(enc, tempoBpm = 120, melodyProgram = 0)
        assertEquals(120, dec.bpm)
        assertEquals(2, dec.bars)
        val roles = dec.parts.associateBy { it.role }
        assertEquals(setOf("melody", "bass"), roles.keys)
        // bass onset 0 is first (sorted by tick then track), melody 60 and 64
        assertEquals(listOf(36, 60, 64), dec.parts.flatMap { it.notes }.sortedWith(compareBy({ it.startTick }, { it.pitch })).map { it.pitch })
        assertEquals(listOf("bass" to 0, "melody" to 0, "melody" to 480), dec.parts.flatMap { it.notes }.sortedWith(compareBy({ it.startTick }, { it.pitch })).map { (if (it.channel == 1) "bass" else "melody") to it.startTick })
        assertEquals(enc.toList(), tok.encodeMidi(dec).toList())
    }

    @Test fun samplerIsDeterministicPerSeed() {
        val logits = FloatArray(64) { i -> 0.2f + (i % 9) * 0.15f }
        fun run(seed: Long) = MidiLoopRng(seed).let { rng -> List(40) { rng.sampleLogits(logits, 1.0) } }
        assertEquals(run(7), run(7))
        assertTrue(run(7) != run(8), "different seeds must differ")
        assertTrue(run(7).all { it in logits.indices })
        // NaN logits don't crash and the unique maximum wins nearly always at low temperature.
        assertEquals(2, MidiLoopRng(1).sampleLogits(floatArrayOf(0f, Float.NaN, 50f, 1f), 1.0))
    }

    @Test fun promptBuilderCarriesParams() {
        val p = MidiMusPrompt.build(MidiLoopGenerateRequest(
            modelId = "midimus-v2", bars = 4, bpm = 124, key = "A", scale = "minor",
            prompt = "syncopated melody", instrument = "Electric Piano", noteCount = 24, seed = 7,
        ))
        assertTrue(p.contains("A minor"), p)
        assertTrue(p.contains("124 BPM"), p)
        assertTrue(p.contains("Electric Piano"), p)
        assertTrue(p.contains("24 notes"), p)
        assertEquals(4, MidiMusPrompt.melodyProgram(p))
        assertFalse(MidiMusPrompt.build(MidiLoopGenerateRequest(modelId = "midimus-v2", bpm = 90)).contains("Electric Piano"))
        assertEquals(124, MidiMusPrompt.bpmInPrompt(p))
    }

    /** Fake inference runtime: emits a fixed token sequence via one-hot logits. */
    private class FakeMidiMusRuntime(private val seq: IntArray) : MidiMusRuntime {
        var closed = false
        var emitted = -1
        override suspend fun prefill(ids: IntArray): MidiMusPrefill {
            emitted = 0
            return MidiMusPrefill(FakeState(), oneHot(seq[0]))
        }
        override suspend fun next(state: MidiMusState, token: Int, pos: Int): FloatArray {
            emitted++
            return oneHot(seq[minOf(emitted, seq.size - 1)])
        }
        private fun oneHot(i: Int) = FloatArray(1262).also { it[i] = 100f }
        override fun close() { closed = true }
        class FakeState : MidiMusState
    }

    @Test fun midiMusGeneratorDecodesDeterministicallyAndClosesRuntime() = runBlocking {
        val tok = MidiMusTokenizer.load()
        val seq = intArrayOf(
            tok.id("SHIFT_0"), tok.id("TRK_0"), tok.id("P_60"), tok.id("D_12"),
            tok.id("SHIFT_12"), tok.id("TRK_0"), tok.id("P_64"), tok.id("D_6"),
            tok.id("SHIFT_12"), tok.id("TRK_1"), tok.id("P_36"), tok.id("D_12"),
            tok.id("SHIFT_24"), tok.id("TRK_0"), tok.id("P_67"), tok.id("D_12"),
            tok.id("SHIFT_0"), tok.id("TRK_0"), tok.id("P_69"), tok.id("D_12"), // still bar 1
            tok.id("<eos>"),
        )
        var created = 0
        var lastRuntime: FakeMidiMusRuntime? = null
        val gen = MidiMusGenerator(
            runtimeFactory = MidiMusRuntimeFactory {
                created++
                FakeMidiMusRuntime(seq).also { lastRuntime = it }
            },
            tokenizer = tok,
        )
        val req = MidiLoopGenerateRequest(
            modelId = "midimus-v2", bars = 2, bpm = 124, key = "A", scale = "minor",
            prompt = "syncopated melody", instrument = "Electric Piano", noteCount = 24, seed = 7,
        )
        val a = gen.generate(req)
        val b = gen.generate(req)
        assertTrue(a.ok, a.error)
        assertTrue(b.ok, b.error)
        val la = a.loop!!
        assertEquals("midimus-v2", la.modelId)
        assertEquals(2, la.bars)
        assertEquals(124, la.bpm)
        assertEquals("A", la.key)
        assertEquals("minor", la.scale)
        assertEquals(7L, la.seed)
        assertEquals(5, la.noteCount)
        assertEquals(setOf("melody", "bass"), la.parts.map { it.role }.toSet())
        assertEquals(4, la.parts.first { it.role == "melody" }.program)
        assertEquals(la.parts, b.loop!!.parts, "same seed -> identical MIDI")
        assertEquals(2, created)
        assertTrue(lastRuntime!!.closed, "runtime/model is closed after generation (one model in memory)")

        // Model not downloaded / runtime unavailable -> honest error.
        val missing = MidiMusGenerator(MidiMusRuntimeFactory { null }, tokenizer = tok).generate(req)
        assertFalse(missing.ok)
        assertTrue(missing.error!!.contains("не скачана"), missing.error)

        // Cancellation -> honest error, runtime still closed.
        val cancelled = gen.generate(req, cancelled = { true })
        assertFalse(cancelled.ok)
        assertTrue(cancelled.error!!.contains("отменена"), cancelled.error)
        assertTrue(lastRuntime!!.closed)

        // Invalid bars are rejected before touching the runtime.
        val badBars = gen.generate(req.copy(bars = 3))
        assertFalse(badBars.ok)
        assertTrue(badBars.error!!.contains("2/4/8"), badBars.error)
    }

    private class RecordingDevice(var fail: Boolean = false, var onNote: (suspend (Boolean) -> Unit)? = null) : AssistantDevice {
        val calls = ArrayList<Triple<List<MidiNoteSpec>, Int, Boolean>>()
        override suspend fun connect(): DeviceSnapshot = snapshot()
        override suspend fun disconnect() {}
        override suspend fun snapshot(): DeviceSnapshot = DeviceSnapshot(connected = true, name = "FM-1", firmware = Fm1Firmware.LOOM8.id, version = "0.47", source = "usb")
        override suspend fun drainEvents(): List<AssistantEvent> = emptyList()
        override suspend fun press(id: Int, down: Boolean): Boolean = true
        override suspend fun turn(encoder: Int, clicks: Int): Boolean = true
        override suspend fun master(value: Int): Boolean = true
        override suspend fun releaseAll() {}
        override suspend fun play(): Boolean = true
        override suspend fun stop(): Boolean = true
        override suspend fun setFirmware(fw: Fm1Firmware) {}
        override suspend fun midiNote(notes: List<MidiNoteSpec>, channel: Int, on: Boolean): DeviceResult {
            calls += Triple(notes, channel, on)
            onNote?.invoke(on)
            return if (fail) DeviceResult(false, "нет связи") else DeviceResult(true)
        }
    }

    private class Noop : AssistantDevice {
        override suspend fun connect(): DeviceSnapshot = snapshot()
        override suspend fun disconnect() {}
        override suspend fun snapshot(): DeviceSnapshot = DeviceSnapshot(connected = false, name = "", firmware = "", version = "", source = "")
        override suspend fun drainEvents(): List<AssistantEvent> = emptyList()
        override suspend fun press(id: Int, down: Boolean): Boolean = false
        override suspend fun turn(encoder: Int, clicks: Int): Boolean = false
        override suspend fun master(value: Int): Boolean = false
        override suspend fun releaseAll() {}
        override suspend fun play(): Boolean = false
        override suspend fun stop(): Boolean = false
        override suspend fun setFirmware(fw: Fm1Firmware) {}
    }

    @Test fun chatToolsGenerateSavePlayStop() = runBlocking {
        val dir = tempDir("fm1-loop-tools")
        val lib = MidiLoopLibrary(dir)
        val dev = RecordingDevice()
        val set = AssistantToolSet(dev, loopLibrary = lib, midiLoopGenerator = MidiMusGenerator(MidiMusRuntimeFactory { null }))

        // Drums Edge: explicit model, 4 bars, 124 BPM, seed 42 -> saved in library, JSON returned.
        val genJson = Json.parseToJsonElement(
            set.midiLoopGenerate.execute(Fm1MidiLoopGenerateArgs(model = "drumsedge", bars = 4, bpm = 124, style = "hiphop", seed = 42))
        ).jsonObject
        assertTrue(genJson["ok"]!!.jsonPrimitive.boolean)
        val id = genJson["id"]!!.jsonPrimitive.content
        assertTrue(id.startsWith("loop-"), id)
        assertTrue(genJson["saved"]!!.jsonPrimitive.boolean)
        assertEquals(4, genJson["bars"]!!.jsonPrimitive.int)
        assertEquals(124, genJson["bpm"]!!.jsonPrimitive.int)
        assertTrue(genJson["notes"]!!.jsonPrimitive.int > 0)
        assertNotNull(lib.load(id))
        assertEquals(id, set.lastLoopId)
        // Repeat with same seed gives the same notes.
        val again = lib.load(id)!!
        val gen2 = Json.parseToJsonElement(
            set.midiLoopGenerate.execute(Fm1MidiLoopGenerateArgs(model = "drumsedge", bars = 4, bpm = 124, style = "hiphop", seed = 42))
        ).jsonObject
        assertEquals(again.parts, lib.load(gen2["id"]!!.jsonPrimitive.content)!!.parts)
        val secondId = gen2["id"]!!.jsonPrimitive.content

        // MidiMus not downloaded -> honest tool error (no invented loop).
        val mm = Json.parseToJsonElement(
            set.midiLoopGenerate.execute(Fm1MidiLoopGenerateArgs(model = "midimus-v2", bars = 4, bpm = 124, key = "A", scale = "minor", seed = 7))
        ).jsonObject
        assertFalse(mm["ok"]!!.jsonPrimitive.boolean)
        assertTrue(mm["error"]!!.jsonPrimitive.content.contains("не скачана"), mm.toString())

        // Play a short saved loop (1 bar at 240 BPM = 1 s) and check raw MIDI notes + note-offs.
        val shortLoop = MidiLoop(
            id = "loop-short", bars = 1, bpm = 240, modelId = "drumsedge",
            parts = listOf(MidiLoopPart("drums", 9, 0, listOf(
                MidiLoopNote(36, 100, 0, 120, 9), MidiLoopNote(38, 90, 480, 120, 9),
            ))),
        )
        lib.save(shortLoop)
        val played = Json.parseToJsonElement(
            set.midiLoopPlay.execute(Fm1MidiLoopPlayArgs(loopId = "loop-short", channel = 13, passes = 1))
        ).jsonObject
        assertTrue(played["ok"]!!.jsonPrimitive.boolean, played.toString())
        assertEquals(4, played["eventsSent"]!!.jsonPrimitive.int)
        assertEquals(2, played["noteOns"]!!.jsonPrimitive.int)
        assertEquals(4, dev.calls.size)
        assertTrue(dev.calls.all { it.second == 13 })
        assertEquals(listOf(true, false, true, false), dev.calls.map { it.third })
        assertEquals(listOf(36, 36, 38, 38), dev.calls.map { it.first.first().note })

        // Play last generated loop without loopId, on channel 9 (GM drums).
        val playLast = Json.parseToJsonElement(set.midiLoopPlay.execute(Fm1MidiLoopPlayArgs(channel = 9))).jsonObject
        assertTrue(playLast["ok"]!!.jsonPrimitive.boolean)
        assertEquals(secondId, playLast["loopId"]!!.jsonPrimitive.content)

        // Unknown loop id -> honest error.
        val missing = Json.parseToJsonElement(set.midiLoopPlay.execute(Fm1MidiLoopPlayArgs(loopId = "loop-nope"))).jsonObject
        assertFalse(missing["ok"]!!.jsonPrimitive.boolean)

        // Instrument failure -> honest error, note-offs still attempted.
        val failing = RecordingDevice(fail = true)
        val failSet = AssistantToolSet(failing, loopLibrary = lib)
        val failOut = Json.parseToJsonElement(failSet.midiLoopPlay.execute(Fm1MidiLoopPlayArgs(loopId = "loop-short"))).jsonObject
        assertFalse(failOut["ok"]!!.jsonPrimitive.boolean)
        assertTrue(failOut["error"]!!.jsonPrimitive.content.contains("MIDI"), failOut.toString())

        // Stop releases held notes; empty stop is ok.
        val stop = Json.parseToJsonElement(set.midiLoopStop.execute(Fm1MidiLoopStopArgs(channel = 13))).jsonObject
        assertTrue(stop["ok"]!!.jsonPrimitive.boolean)
        assertTrue(stop["stopped"]!!.jsonPrimitive.boolean)
    }

    @Test fun sequencerReleasesSoundingNotesOnCancel() = runBlocking {
        val dev = RecordingDevice()
        val loop = MidiLoop(
            id = "l", bars = 1, bpm = 120,
            parts = listOf(MidiLoopPart("melody", 0, 0, listOf(
                MidiLoopNote(60, 100, 0, 1920, 0), // whole bar, note-off only at the end
            ))),
        )
        val seq = MidiLoopSequencer(loop, 13) { notes, ch, on -> dev.midiNote(notes, ch, on) }
        val job = async { seq.playOnce() }
        delay(120)
        job.cancel()
        runCatching { job.await() }
        delay(30)
        assertTrue(dev.calls.any { it.third }, "note-on was sent: ${dev.calls}")
        assertTrue(dev.calls.last().third == false, "cancellation sends note-off: ${dev.calls}")
        assertEquals(60, dev.calls.last().first.first().note)
    }

    @Test fun loopToolsSafetyClasses() = runBlocking {
        val set = AssistantToolSet(Noop())
        val names = listOf("fm1_midi_loop_generate", "fm1_midi_loop_play", "fm1_midi_loop_stop")
        for (n in names) {
            assertTrue(set.tools.any { it.name == n }, "$n registered")
            assertEquals(ToolClass.REVERSIBLE, ToolSafety.classOf(n), "$n is not destructive")
            assertFalse(n in ToolSafety.DESTRUCTIVE)
            assertFalse(ToolSafety.wouldMutate(n, "{}"))
        }
        assertTrue("fm1_midi_loop_generate" in set.registry().tools.map { it.name })
        assertTrue("fm1_midi_loop_play" in set.registry().tools.map { it.name })
        assertTrue("fm1_midi_loop_stop" in set.registry().tools.map { it.name })
        // MidiMus is not offered with an "auto" engine: require explicit model.
        val missingModel = set.midiLoopGenerate.execute(Fm1MidiLoopGenerateArgs(model = ""))
        assertTrue(missingModel.contains("не поддерживается"), missingModel)
    }

    @Test fun synthRendersAudibleLoopDeterministically() {
        val loop = runBlocking { DrumsEdgeLoopModel.generate(MidiLoopGenerateRequest(modelId = "drumsedge", bars = 2, bpm = 120, style = "rock", seed = 1)).loop!! }
        val a = MidiLoopSynth.render(loop, sampleRate = 8000)
        val b = MidiLoopSynth.render(loop, sampleRate = 8000)
        assertTrue(a.isNotEmpty())
        assertTrue(a.contentEquals(b), "synth is deterministic")
        assertTrue(a.any { kotlin.math.abs(it.toInt()) > 1000 }, "loop produces an audible signal")
        val loopMs = 2 * 4 * 60_000 / 120
        assertEquals(loopMs * 8, a.size, "2 bars at 120 BPM = 4 s at 8 kHz")
    }
}