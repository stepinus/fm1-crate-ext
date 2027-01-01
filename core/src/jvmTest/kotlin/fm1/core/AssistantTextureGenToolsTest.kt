package fm1.core

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Offline tests for fm1_texture_generate: one-shot trim, WAV post-processing, txt_<slug>_<seed>_<n>
 * naming without overwrite, engine auto/local/cloud routing, honest errors when neither the
 * TinyAudio-MF model nor a cloud provider is available, 1 budget op and not REPEAT_EXEMPT.
 */
class AssistantTextureGenToolsTest {
    private class NoopDevice : AssistantDevice {
        var touches = 0
        override suspend fun connect(): DeviceSnapshot { touches++; return DeviceSnapshot(connected = true, firmware = "loom8") }
        override suspend fun disconnect() { touches++ }
        override suspend fun snapshot(): DeviceSnapshot { touches++; return DeviceSnapshot(connected = true, firmware = "loom8") }
        override suspend fun drainEvents(): List<AssistantEvent> = emptyList()
        override suspend fun press(id: Int, down: Boolean): Boolean { touches++; return false }
        override suspend fun turn(encoder: Int, clicks: Int): Boolean { touches++; return false }
        override suspend fun master(value: Int): Boolean { touches++; return false }
        override suspend fun releaseAll() { touches++ }
        override suspend fun play(): Boolean { touches++; return false }
        override suspend fun stop(): Boolean { touches++; return false }
        override suspend fun setFirmware(fw: Fm1Firmware) { touches++ }
    }

    private class FakeTextureGen(var reply: (TextureGenerateRequest) -> TextureGenerateResult) : TextureGenerator {
        val requests = ArrayList<TextureGenerateRequest>()
        override suspend fun generate(request: TextureGenerateRequest): TextureGenerateResult {
            requests += request
            return reply(request)
        }
    }

    private class FakeSfx(var reply: (SfxRequest) -> SfxResult, override val name: String = "fake-cloud") : SfxBackend {
        val requests = ArrayList<SfxRequest>()
        override suspend fun generate(request: SfxRequest): SfxResult {
            requests += request
            return reply(request)
        }
    }

    private fun dir(name: String): File = File("build/tmp/texture-gen-test-$name-${System.nanoTime()}").apply { mkdirs() }

    /** 2 s 44.1 kHz decaying sine burst: first 400 ms loud, rest near-silent. */
    private fun burst(rate: Int = 44_100, totalMs: Int = 2000): DoubleArray {
        val n = rate * totalMs / 1000
        return DoubleArray(n) { i ->
            val ms = i * 1000.0 / rate
            val env = if (ms < 300.0) 0.8 else 0.8 * Math.exp(-(ms - 300.0) / 40.0)
            env * sin(2 * PI * 220.0 * i / rate)
        }
    }

    private fun set(
        inbox: File,
        gen: TextureGenerator? = null,
        ready: Boolean = gen != null,
        sfx: SfxBackend? = null,
        maxOps: Int = AssistantToolSet.DEFAULT_MAX_OPS,
    ) = AssistantToolSet(
        NoopDevice(),
        maxOps = maxOps,
        audio = AudioAnalysisConfig(inbox = inbox),
        textureGenerator = gen,
        textureLocalReady = ready,
        sfxBackend = sfx,
    )

    @Test fun oneShotTrimCutsTailAdds20msKeepsMin80msAndClampsDuration() {
        val s = burst()
        val trimmed = TinyAudioPost.trimOneShot(s, 44_100, 1000)
        // Last loud frame around 300 ms + decay threshold + 20 ms tail; must be < 1000 ms and >= 80 ms.
        val ms = trimmed.size * 1000.0 / 44_100
        assertTrue(ms in 80.0..700.0, "trimmed ms=$ms")
        assertEquals(88200.toDouble() / 4, 22050.0, 1e-9)
        // Silence -> empty
        assertTrue(TinyAudioPost.trimOneShot(DoubleArray(44_100), 44_100, 1000).isEmpty())
        // Short duration clamps to min 80 ms when allowed
        val short = TinyAudioPost.trimOneShot(burst(rate = 8000, totalMs = 500), 8000, 200)
        assertTrue(short.size >= 8 * 80, "min 80 ms kept: ${short.size}")
        // Requested duration clamps the trim
        val clamped = TinyAudioPost.trimOneShot(s, 44_100, 5000)
        assertTrue(clamped.size <= 44_100 * 2, "max 2 s clamp")
    }

    @Test fun trimOneShotThresholdIsMaxOfPeakRelativeAndAbsoluteFloor() {
        // 1000 Hz -> each 5 ms RMS frame is 5 samples.
        val rate = 1000
        // Peak 0.8: peak*0.02 = 0.016 > -45 dBFS (0.00562). The 0.01 tail is above the absolute
        // floor but below 2% of peak, so the max() gate cuts it: 10 loud frames (50 ms) + 20 ms
        // tail = 70 ms, raised to the 80 ms minimum.
        val loudThenQuiet = DoubleArray(1000) { i -> if (i / 5 < 10) 0.8 else 0.01 }
        assertEquals(80, TinyAudioPost.trimOneShot(loudThenQuiet, rate, 1000).size)

        // Peak 0.02: peak*0.02 = 0.0004 < -45 dBFS (0.00562). The 0.003 tail is above 2% of peak
        // but below the absolute floor, so the floor gate cuts it as well.
        val quietTail = DoubleArray(1000) { i -> if (i / 5 < 10) 0.02 else 0.003 }
        assertEquals(80, TinyAudioPost.trimOneShot(quietTail, rate, 1000).size)

        // A clip whose whole RMS is below the absolute floor is silence and returns empty.
        assertTrue(TinyAudioPost.trimOneShot(DoubleArray(500) { 0.003 }, rate, 500).isEmpty())
    }

    @Test fun localEngineWritesTxtWavInInboxWithPostProcessingAndNoOverwrite() = runBlocking {
        val inbox = dir("inbox")
        val gen = FakeTextureGen { TextureGenerateResult(true, burst(), 44_100) }
        val toolSet = set(inbox, gen)
        val out = toolSet.textureGenerate.execute(Fm1TextureGenerateArgs(prompt = "A Heavy Door Slams!", durationMs = 1000, seed = 7, engine = "auto"))
        val json = Json.parseToJsonElement(out).jsonObject
        assertTrue(json["ok"]!!.jsonPrimitive.boolean, out)
        assertEquals("txt_a_heavy_door_slams_7_1.wav", json["file"]!!.jsonPrimitive.content)
        assertEquals(7L, json["seed"]!!.jsonPrimitive.content.toLong())
        assertEquals(22_050, json["rate"]!!.jsonPrimitive.int)
        assertTrue(json["durationMs"]!!.jsonPrimitive.double <= 1000.0)
        assertTrue(json["bytes"]!!.jsonPrimitive.int > 44)
        assertEquals("local", json["engine"]!!.jsonPrimitive.content)
        assertTrue(json["hint"]!!.jsonPrimitive.content.contains("fm1_bank_plan_add_sample"))
        assertFalse(out.contains("http"), "no keys/URLs in JSON")
        // Default duration 1000, seed 0, engine auto (local ready)
        val f = File(inbox, "txt_a_heavy_door_slams_7_1.wav")
        assertTrue(f.isFile)
        val wav = Bank.readWav(f.readBytes())
        assertEquals(22_050, wav.rate)
        assertEquals(1, wav.channels)
        assertEquals(16, wav.bits)
        var peak = 0.0
        for (v in wav.x) peak = maxOf(peak, kotlin.math.abs(v))
        assertTrue(peak in 0.85..0.91, "normalized peak 0.89, got $peak")
        // Second call with same prompt/seed gets _2.wav (no overwrite).
        val out2 = toolSet.textureGenerate.execute(Fm1TextureGenerateArgs(prompt = "A Heavy Door Slams!", seed = 7, engine = "local"))
        assertEquals("txt_a_heavy_door_slams_7_2.wav", Json.parseToJsonElement(out2).jsonObject["file"]!!.jsonPrimitive.content)
        assertEquals(2, gen.requests.size, "two local generations happened")
        assertEquals("A Heavy Door Slams!", gen.requests.first().prompt)
        assertEquals(7L, gen.requests.first().seed)
    }

    @Test fun autoFallsBackToCloudAndCloudUsesSfxRequestAndWavDecode() = runBlocking {
        val inbox = dir("cloud")
        val wav = SampleWav.wav16(IntArray(22_050 * 2) { i ->
            val ms = i * 1000.0 / 22_050
            (if (ms < 250.0) 0.0 else 0.0).toInt() + (sin(2 * PI * 440.0 * i / 22_050) * 12000 * (if (ms < 200.0) 1.0 else Math.exp(-(ms - 200.0) / 30.0))).toInt()
        }, 22_050)
        val sfx = FakeSfx({ req -> SfxResult(ok = true, wav = wav, seed = 555L, provider = "sa3cpp") })
        val toolSet = set(inbox, gen = null, ready = false, sfx = sfx)
        val out = toolSet.textureGenerate.execute(Fm1TextureGenerateArgs(prompt = "metal chain rattle", durationMs = 700, seed = -1, engine = "auto"))
        val json = Json.parseToJsonElement(out).jsonObject
        assertTrue(json["ok"]!!.jsonPrimitive.boolean, out)
        assertEquals("cloud", json["engine"]!!.jsonPrimitive.content)
        assertEquals("sa3cpp", json["provider"]!!.jsonPrimitive.content)
        assertEquals(555L, json["seed"]!!.jsonPrimitive.content.toLong(), "server meta seed reported")
        val req = sfx.requests.single()
        assertEquals("metal chain rattle", req.prompt)
        assertEquals(0.7f, req.durationSec, 1e-6f)
        assertEquals(8, req.steps)
        assertEquals(-1L, req.seed)
        assertEquals("txt_metal_chain_rattle_m1_1.wav", json["file"]!!.jsonPrimitive.content)
        // Explicit local with no generator is honest.
        val noLocal = toolSet.textureGenerate.execute(Fm1TextureGenerateArgs(prompt = "x", engine = "local"))
        assertTrue(noLocal.contains("недоступен"), noLocal)
        // Cloud failure is honest.
        val badSfx = FakeSfx({ SfxResult(ok = false, provider = "fal", error = "fal: API-ключ не принят (HTTP 401)") })
        val bad = set(dir("bad"), gen = null, ready = false, sfx = badSfx).textureGenerate.execute(Fm1TextureGenerateArgs(prompt = "x", engine = "cloud"))
        assertTrue(bad.contains("API-ключ"), bad)
        // Cloud returns non-WAV -> honest.
        val garbage = FakeSfx({ SfxResult(ok = true, wav = "not wav".toByteArray(), seed = 1, provider = "fal") })
        val g = set(dir("garbage"), gen = null, ready = false, sfx = garbage).textureGenerate.execute(Fm1TextureGenerateArgs(prompt = "x", engine = "cloud"))
        assertTrue(g.contains("не WAV"), g)
    }

    @Test fun honestErrorsWhenNoModelAndNoProviderAndEngineValidation() = runBlocking {
        val inbox = dir("none")
        val gen = FakeTextureGen { TextureGenerateResult(true, burst(), 44_100) }
        // Model not downloaded + no cloud, auto -> error listing both actions.
        val none = set(inbox, gen, ready = false)
        val out = none.textureGenerate.execute(Fm1TextureGenerateArgs(prompt = "low sub boom"))
        assertTrue(out.contains("TinyAudio-MF не скачана"), out)
        assertTrue(out.contains("Скачать TinyAudio-MF"), out)
        assertTrue(out.contains("Stable Audio 3"), out)
        assertTrue(out.contains("sa3cpp") && out.contains("fal"), out)
        assertTrue(gen.requests.isEmpty(), "no generation when nothing is ready")
        // No generator at all (not wired) + no cloud, auto -> honest.
        val unwired = set(inbox, null, ready = false).textureGenerate.execute(Fm1TextureGenerateArgs(prompt = "low sub boom"))
        assertTrue(unwired.contains("недоступна") || unwired.contains("не скачана"), unwired)
        // local not ready -> honest missing-model message, generator not called.
        val localNotReady = none.textureGenerate.execute(Fm1TextureGenerateArgs(prompt = "low sub boom", engine = "local"))
        assertTrue(localNotReady.contains("TinyAudio-MF не скачана"), localNotReady)
        assertTrue(gen.requests.isEmpty())
        // cloud without provider -> honest.
        val cloudNone = none.textureGenerate.execute(Fm1TextureGenerateArgs(prompt = "low sub boom", engine = "cloud"))
        assertTrue(cloudNone.contains("Stable Audio 3 не настроен"), cloudNone)
        // unknown engine and empty prompt -> honest, no generator call.
        val badEngine = none.textureGenerate.execute(Fm1TextureGenerateArgs(prompt = "x", engine = "gpu"))
        assertTrue(badEngine.contains("engine"), badEngine)
        val empty = none.textureGenerate.execute(Fm1TextureGenerateArgs(prompt = "   "))
        assertTrue(empty.contains("prompt"), empty)
        assertTrue(gen.requests.isEmpty())
        // generator/missing model errors pass through honestly.
        val silent = FakeTextureGen { TextureGenerateResult(true, DoubleArray(44_100), 44_100) }
        val silence = set(dir("silence"), silent).textureGenerate.execute(Fm1TextureGenerateArgs(prompt = "x", engine = "local"))
        assertTrue(silence.contains("тишин"), silence)
        val err = FakeTextureGen { TextureGenerateResult(false, error = "OOM") }
        val oom = set(dir("oom"), err).textureGenerate.execute(Fm1TextureGenerateArgs(prompt = "x", engine = "local"))
        assertTrue(oom.contains("OOM"), oom)
    }

    @Test fun costsOneBudgetOpAndIsNotRepeatExempt() = runBlocking {
        assertFalse("fm1_texture_generate" in AssistantToolSet.REPEAT_EXEMPT)
        val inbox = dir("budget")
        val gen = FakeTextureGen { TextureGenerateResult(true, burst(), 44_100) }
        val once = set(inbox, gen, ready = true, maxOps = 1)
        val first = once.textureGenerate.execute(Fm1TextureGenerateArgs(prompt = "soft rain", engine = "local"))
        assertTrue(Json.parseToJsonElement(first).jsonObject["ok"]!!.jsonPrimitive.boolean, first)
        assertEquals(1, once.traces.size, "one budget operation")
        val second = once.textureGenerate.execute(Fm1TextureGenerateArgs(prompt = "soft rain", engine = "local"))
        assertTrue(second.contains("Device operation limit reached (1)"), second)
        assertEquals(1, gen.requests.size, "budget-refused call never generates")
        // Same call repeated 3x with budget left is blocked by the repeat guard.
        val rep = set(dir("repeat"), FakeTextureGen { TextureGenerateResult(true, burst(), 44_100) }, ready = true)
        val r1 = rep.textureGenerate.execute(Fm1TextureGenerateArgs(prompt = "soft rain", engine = "local"))
        assertTrue(Json.parseToJsonElement(r1).jsonObject["ok"]!!.jsonPrimitive.boolean)
        // Different file names make results differ, but the guard keys on args; 3rd identical call blocked.
        val r2 = rep.textureGenerate.execute(Fm1TextureGenerateArgs(prompt = "soft rain", engine = "local"))
        val r3 = rep.textureGenerate.execute(Fm1TextureGenerateArgs(prompt = "soft rain", engine = "local"))
        assertTrue(Json.parseToJsonElement(r2).jsonObject["ok"]!!.jsonPrimitive.boolean, r2)
        assertTrue(r3.contains("Повтор") || r3.contains("повтор") || r3.contains("repeat") || !r3.contains("\"ok\":true"), r3)
    }
}