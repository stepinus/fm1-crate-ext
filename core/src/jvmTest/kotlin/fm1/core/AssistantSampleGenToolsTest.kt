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
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Offline tests for fm1_sample_generate: prompt parsing over the 16 categories + fixed tag
 * vocabulary, kind override, honest errors (no model / unknown category / no inbox), WAV post
 * processing (trim trailing silence, 22.05 kHz mono 16-bit, 0.89 normalize, 2 ms/10 ms fades),
 * non-overwrite naming in the Samples inbox, the 1-op budget and repeat guard.
 */
class AssistantSampleGenToolsTest {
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

    private class FakeGen(var reply: (SampleGenerateRequest) -> SampleGenerateResult) : SampleGenerator {
        val requests = ArrayList<SampleGenerateRequest>()
        override suspend fun generate(request: SampleGenerateRequest): SampleGenerateResult {
            requests += request
            return reply(request)
        }
    }

    private fun dir(name: String): File = File("build/tmp/samplegen-test-$name-${System.nanoTime()}").apply { mkdirs() }

    /** 44.1 kHz sine tone with a trailing silence: active for [activeSeconds], then zeros up to 1 s. */
    private fun toneWithSilence(activeSeconds: Double, amp: Double = 0.5): DoubleArray {
        val sr = 44_100
        val n = sr
        val active = (activeSeconds * sr).toInt()
        return DoubleArray(n) { i ->
            if (i < active) amp * sin(2.0 * PI * 440.0 * i / sr) else 0.0
        }
    }

    private fun okTone(activeSeconds: Double) = { _: SampleGenerateRequest ->
        SampleGenerateResult(ok = true, samples = toneWithSilence(activeSeconds), sampleRate = 44_100)
    }

    private fun set(
        inbox: File?,
        gen: SampleGenerator?,
        device: NoopDevice = NoopDevice(),
        maxOps: Int = AssistantToolSet.DEFAULT_MAX_OPS,
    ) = AssistantToolSet(
        device,
        maxOps = maxOps,
        audio = AudioAnalysisConfig(inbox = inbox),
        sampleGenerator = gen,
    )

    private fun u16(b: ByteArray, o: Int): Int = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
    private fun u32(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) or
            ((b[o + 2].toInt() and 0xFF) shl 16) or ((b[o + 3].toInt() and 0xFF) shl 24)
    private fun ascii(b: ByteArray, o: Int): String = String(b, o, 4, Charsets.US_ASCII)
    private fun sample(b: ByteArray, i: Int): Int = (u16(b, 44 + i * 2).toShort()).toInt()

    @Test fun promptParserCoversExamplesAndAllCategories() {
        val kick = TinyGroovePromptParser.parse("909 techno kick, tight decay")
        assertNotNull(kick)
        assertEquals("kick", kick.category)
        assertTrue("source:TR-909" in kick.tags, "${kick.tags}")
        assertTrue("genre:techno" in kick.tags, "${kick.tags}")
        assertTrue("tail:tight" in kick.tags, "${kick.tags}")
        assertEquals(0.30f, kick.decay)
        assertTrue(kick.tags.size <= 4)

        val rim = TinyGroovePromptParser.parse("microhouse rimshot, dry")
        assertNotNull(rim)
        assertEquals("rim", rim.category)
        assertTrue("genre:microhouse" in rim.tags, "${rim.tags}")
        assertTrue("performance:rimshot" in rim.tags, "${rim.tags}")
        assertTrue("tail:tight" in rim.tags, "dry maps to a real tight tail tag: ${rim.tags}")
        assertEquals(0.30f, rim.decay)

        val shaker = TinyGroovePromptParser.parse("shaker loop")
        assertNotNull(shaker)
        assertEquals("shaker", shaker.category)
        assertTrue(shaker.tags.isEmpty(), "unknown word 'loop' is ignored: ${shaker.tags}")

        val clap = TinyGroovePromptParser.parse("warehouse clap")
        assertNotNull(clap)
        assertEquals("clap", clap.category)
        assertTrue("genre:warehouse rave" in clap.tags, "${clap.tags}")

        val bright = TinyGroovePromptParser.parse("808 bright snare high")
        assertNotNull(bright)
        assertEquals("snare", bright.category)
        assertTrue("source:TR-808" in bright.tags, "${bright.tags}")
        assertTrue("tone:bright" in bright.tags, "${bright.tags}")
        assertTrue("pitch:high-pitched" in bright.tags, "${bright.tags}")
        assertEquals(0.75f, bright.brightness)
        assertEquals(0.75f, bright.pitch)

        val dark = TinyGroovePromptParser.parse("dark long tom low")
        assertNotNull(dark)
        assertEquals("tom", dark.category)
        assertTrue("tone:dark" in dark.tags, "${dark.tags}")
        assertTrue("tail:long" in dark.tags, "${dark.tags}")
        assertEquals(0.75f, dark.decay)
        assertEquals(0.25f, dark.brightness)
        assertEquals(0.25f, dark.pitch)

        // All 16 categories are detectable from their own name.
        for (c in TinyGrooveCatalog.CATEGORIES) {
            assertEquals(c, TinyGroovePromptParser.parse("$c sample")?.category, "category $c")
        }
        // Closed/open hats and synonyms.
        assertEquals("hat_closed", TinyGroovePromptParser.parse("closed hat")?.category)
        assertEquals("hat_open", TinyGroovePromptParser.parse("open hat")?.category)
        assertEquals("snap", TinyGroovePromptParser.parse("finger snap")?.category)
        assertEquals("hat_closed", TinyGroovePromptParser.parse("tight hi-hat")?.category)
        assertNull(TinyGroovePromptParser.parse("completely unknown words"))
        // Only tags from the real meta vocabulary are ever produced.
        val all = listOf(
            "909 techno kick, tight decay", "microhouse rimshot, dry", "warehouse clap",
            "808 bright snare high", "dark long tom low", "909 acid house clap, short",
            "tr-707 electro cowbell", "linn drum snare, soft", "sp1200 crunchy hip-hop kick",
            "detroit minimal techno rimshot, tight", "simmons electronic toms, low",
        )
        for (p in all) {
            val r = TinyGroovePromptParser.parse(p) ?: error("should parse: $p")
            assertTrue(r.category in TinyGrooveCatalog.CATEGORIES)
            for (t in r.tags) assertTrue(t in TinyGrooveCatalog.TAGS, "$t from '$p' must be a real meta tag")
            assertTrue(r.tags.size <= 4, "model has 4 tag slots: ${r.tags}")
        }
    }

    @Test fun modifiersDoNotOverrideWordsAbsorbedByExactTags() {
        val deep = TinyGroovePromptParser.parse("deep house kick")
        assertNotNull(deep)
        assertEquals("kick", deep.category)
        assertTrue("genre:deep house" in deep.tags, deep.tags.toString())
        assertNull(deep.pitch, "'deep' is part of genre:deep house, not pitch=low: ${deep.tags}")

        val hp = TinyGroovePromptParser.parse("high-pass filtered snare")
        assertNotNull(hp)
        assertTrue("processing:high-pass filtered" in hp.tags, hp.tags.toString())
        assertNull(hp.pitch, "'high' is part of processing:high-pass filtered")

        val lp = TinyGroovePromptParser.parse("low-pass filtered clap")
        assertNotNull(lp)
        assertTrue("processing:low-pass filtered" in lp.tags, lp.tags.toString())
        assertNull(lp.pitch, "'low' is part of processing:low-pass filtered")

        val body = TinyGroovePromptParser.parse("deep sub body kick")
        assertNotNull(body)
        assertTrue("body:deep sub body" in body.tags, body.tags.toString())
        assertNull(body.pitch, "'deep' is part of body:deep sub body")

        // Standalone modifiers (and single-word exact tags like "tight") still drive the knobs.
        assertEquals(0.30f, TinyGroovePromptParser.parse("tight kick")?.decay)
        assertEquals(0.25f, TinyGroovePromptParser.parse("low kick")?.pitch)
        assertEquals(0.25f, TinyGroovePromptParser.parse("deep kick")?.pitch)
        // Exact-only tag extraction for the pack UI prompt field (no category, no modifier knobs).
        assertEquals(setOf("genre:deep house", "source:TR-909"), TinyGroovePromptParser.tagsIn("909 deep house").toSet())
        assertEquals(2, TinyGroovePromptParser.tagsIn("909 deep house").size)
    }

    @Test fun kindOverridesPromptAndInvalidKindListsCategories() = runBlocking {
        val inbox = dir("kind")
        val gen = FakeGen(okTone(0.2))
        val toolSet = set(inbox, gen)
        val out = toolSet.sampleGenerate.execute(Fm1SampleGenerateArgs(prompt = "909 techno kick", kind = "snare", seed = 7))
        assertTrue(out.contains("\"ok\":true"), out)
        assertEquals("snare", gen.requests.single().category)
        assertTrue("source:TR-909" in gen.requests.single().tags, "prompt tags still apply with kind override")
        val json = Json.parseToJsonElement(out).jsonObject
        assertEquals("snare", json["category"]!!.jsonPrimitive.content)

        val bad = toolSet.sampleGenerate.execute(Fm1SampleGenerateArgs(prompt = "kick", kind = "kazoo"))
        assertTrue(bad.contains("неизвестный kind"), bad)
        for (c in TinyGrooveCatalog.CATEGORIES) assertTrue(bad.contains(c), "allowed category $c listed: $bad")
        assertEquals(1, gen.requests.size, "invalid kind never calls the generator")
    }

    @Test fun unknownCategoryIsHonestAndWritesNothing() = runBlocking {
        val inbox = dir("unknown")
        val gen = FakeGen(okTone(0.2))
        val toolSet = set(inbox, gen)
        val out = toolSet.sampleGenerate.execute(Fm1SampleGenerateArgs(prompt = "blah blah"))
        assertTrue(out.contains("не удалось определить категорию"), out)
        for (c in TinyGrooveCatalog.CATEGORIES) assertTrue(out.contains(c), "allowed category $c listed")
        assertTrue(gen.requests.isEmpty(), "no generation without a category")
        assertTrue(inbox.listFiles().isNullOrEmpty(), "no WAV written")
        assertTrue(toolSet.traces.size == 1 && toolSet.traces.single().tool == "fm1_sample_generate")
    }

    @Test fun modelNotDownloadedAndNoGeneratorAreHonestErrors() = runBlocking {
        val inbox = dir("missing")
        val d = NoopDevice()
        val missing = set(inbox, FakeGen { SampleGenerateResult(ok = false, error = "Модель tinygroove не скачана. Скачай модель в настройках: Settings → Assistant → Генеративные модели → «Скачать tinygroove (13.6 МБ)».") }, d)
        val out = missing.sampleGenerate.execute(Fm1SampleGenerateArgs(prompt = "909 techno kick, tight decay"))
        assertTrue(out.contains("Модель tinygroove не скачана"), out)
        assertTrue(out.contains("Скачай модель в настройках"), out)
        assertFalse(out.contains("\"ok\":true"), out)
        assertTrue(inbox.listFiles().isNullOrEmpty(), "no file without a model")
        assertEquals(0, d.touches, "sample generation never touches the FM-1")

        val none = set(inbox, null).sampleGenerate.execute(Fm1SampleGenerateArgs(prompt = "kick"))
        assertTrue(none.contains("недоступен"), none)
        assertTrue(none.contains("Скачай модель в настройках"), none)
    }

    @Test fun writesTrimmedFadedNormalized22kMonoWavIntoInbox() = runBlocking {
        val inbox = dir("wav")
        val gen = FakeGen(okTone(0.30))
        val d = NoopDevice()
        val toolSet = set(inbox, gen, d)
        val out = toolSet.sampleGenerate.execute(Fm1SampleGenerateArgs(prompt = "909 techno kick, tight decay", seed = 0))
        assertEquals(0, d.touches, "never touches the FM-1")
        val json = Json.parseToJsonElement(out).jsonObject
        assertTrue(json["ok"]!!.jsonPrimitive.boolean)
        val name = json["file"]!!.jsonPrimitive.content
        assertEquals("tg_kick_0_1.wav", name)
        assertEquals(name, json["relative"]!!.jsonPrimitive.content)
        assertEquals("909 techno kick, tight decay", json["prompt"]!!.jsonPrimitive.content)
        assertEquals("kick", json["category"]!!.jsonPrimitive.content)
        assertEquals(0, json["seed"]!!.jsonPrimitive.int)
        assertEquals(22050, json["rate"]!!.jsonPrimitive.int)
        val tags = json["tags"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertTrue("source:TR-909" in tags && "genre:techno" in tags && "tail:tight" in tags, "$tags")
        val knobs = json["knobs"]!!.jsonObject
        assertEquals(0.30, knobs["decay"]!!.jsonPrimitive.double, 1e-6)
        assertTrue(json["bytes"]!!.jsonPrimitive.int > 44)
        assertTrue(json["durationMs"]!!.jsonPrimitive.double in 250.0..420.0, "trailing silence trimmed: ${json["durationMs"]}")
        val hint = json["hint"]!!.jsonPrimitive.content
        assertTrue(hint.contains("fm1_bank_list_staged") && hint.contains("fm1_bank_plan_add_sample") && hint.contains("fm1_bank_commit"), hint)

        val f = File(inbox, name)
        assertTrue(f.isFile, "WAV written to Samples inbox")
        assertEquals(f.absolutePath, json["path"]!!.jsonPrimitive.content)
        val bytes = f.readBytes()
        assertEquals(bytes.size, json["bytes"]!!.jsonPrimitive.int)
        assertEquals("RIFF", ascii(bytes, 0)); assertEquals("WAVE", ascii(bytes, 8))
        assertEquals(bytes.size - 8, u32(bytes, 4))
        assertEquals("fmt ", ascii(bytes, 12)); assertEquals(16, u32(bytes, 16))
        assertEquals(1, u16(bytes, 20), "PCM"); assertEquals(1, u16(bytes, 22), "mono")
        assertEquals(22050, u32(bytes, 24), "22.05 kHz")
        assertEquals(44100, u32(bytes, 28), "byte rate")
        assertEquals(2, u16(bytes, 32), "block align")
        assertEquals(16, u16(bytes, 34), "16 bit")
        assertEquals("data", ascii(bytes, 36))
        val dataLen = u32(bytes, 40)
        assertEquals(bytes.size - 44, dataLen)
        val frames = dataLen / 2
        assertEquals(frames, json["samples"]!!.jsonPrimitive.int)
        // Trailing silence was trimmed (source is 1 s, tone only 0.30 s + kept 10 ms tail).
        assertTrue(frames in 6000..8000, "frames=$frames should be ~0.31 s at 22.05 kHz")
        // Fades: first sample 0 (2 ms fade-in), last sample ~0 (10 ms fade-out).
        assertEquals(0, sample(bytes, 0), "fade-in starts at zero")
        assertTrue(abs(sample(bytes, frames - 1)) <= 1, "fade-out ends at zero")
        // Normalize to 0.89 peak.
        var peak = 0
        for (i in 0 until frames) peak = maxOf(peak, abs(sample(bytes, i)))
        assertTrue(peak in 29_000..29_300, "peak=$peak should be 0.89*32767≈29162")
        assertEquals(1, gen.requests.size)
        assertEquals(0.30f, gen.requests.single().decay)
        assertEquals("kick", gen.requests.single().category)
        assertTrue("source:TR-909" in gen.requests.single().tags)
        assertTrue(toolSet.traces.single().result.length <= 2000)
    }

    @Test fun neverOverwritesExistingFilesAndHandlesMissingInbox() = runBlocking {
        val inbox = dir("names")
        File(inbox, "tg_shaker_0_1.wav").writeBytes(byteArrayOf(1, 2, 3))
        val gen = FakeGen(okTone(0.2))
        val toolSet = set(inbox, gen)
        val out = toolSet.sampleGenerate.execute(Fm1SampleGenerateArgs(prompt = "shaker loop"))
        val name = Json.parseToJsonElement(out).jsonObject["file"]!!.jsonPrimitive.content
        assertEquals("tg_shaker_0_2.wav", name)
        assertTrue(File(inbox, "tg_shaker_0_1.wav").readBytes().contentEquals(byteArrayOf(1, 2, 3)), "existing file untouched")

        val noInbox = set(null, gen).sampleGenerate.execute(Fm1SampleGenerateArgs(prompt = "shaker loop"))
        assertTrue(noInbox.contains("inbox") && (noInbox.contains("недоступен") || noInbox.contains("не настроен")), noInbox)
    }

    @Test fun costsOneOperationAndIsNotRepeatExempt() = runBlocking {
        val inbox = dir("budget")
        val gen = FakeGen(okTone(0.2))
        assertFalse("fm1_sample_generate" in AssistantToolSet.REPEAT_EXEMPT)
        val once = set(inbox, gen, maxOps = 1)
        val first = once.sampleGenerate.execute(Fm1SampleGenerateArgs(prompt = "warehouse clap"))
        assertTrue(first.contains("\"ok\":true"), first)
        assertEquals(1, once.traces.size)
        val second = once.sampleGenerate.execute(Fm1SampleGenerateArgs(prompt = "warehouse clap"))
        assertTrue(second.contains("Device operation limit reached (1)"), second)

        // Identical args are blocked on the third call by the repeat guard.
        val guarded = set(inbox, gen)
        assertTrue(guarded.sampleGenerate.execute(Fm1SampleGenerateArgs(prompt = "warehouse clap", seed = 5)).contains("\"ok\":true"))
        assertTrue(guarded.sampleGenerate.execute(Fm1SampleGenerateArgs(prompt = "warehouse clap", seed = 5)).contains("\"ok\":true"))
        val third = guarded.sampleGenerate.execute(Fm1SampleGenerateArgs(prompt = "warehouse clap", seed = 5))
        assertTrue(third.contains("повторный вызов fm1_sample_generate"), third)
        assertEquals(3, gen.requests.size, "third identical call does not generate again")
    }
}