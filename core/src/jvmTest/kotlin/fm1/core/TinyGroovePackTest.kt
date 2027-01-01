package fm1.core

import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Offline tests for TinyGroovePack: 16 pads from the existing SampleGenerator interface, WAV
 * naming/sizes/categories, non-overwrite of foreign inbox files, one failing pad never stopping
 * the rest, seed/knobs/tags propagation, and packing the generated pack into one LOOM-8 bank plan
 * that fits and commits through BankSession.
 */
class TinyGroovePackTest {
    private class FakeGen(var failCategory: String? = null, var throwOn: String? = null) : SampleGenerator {
        val requests = ArrayList<SampleGenerateRequest>()

        override suspend fun generate(request: SampleGenerateRequest): SampleGenerateResult {
            requests += request
            if (request.category == throwOn) error("boom ${request.category}")
            if (request.category == failCategory) {
                return SampleGenerateResult(ok = false, error = "не удалось сгенерировать ${request.category}")
            }
            val sr = 44_100
            val n = (sr * 0.25).toInt()
            val tone = DoubleArray(n) { i -> 0.6 * sin(2.0 * PI * 220.0 * i / sr) }
            return SampleGenerateResult(ok = true, samples = tone, sampleRate = sr)
        }
    }

    private fun dir(name: String): File = File("build/tmp/tinygroove-pack-$name-${System.nanoTime()}").apply { mkdirs() }

    private fun u16(b: ByteArray, o: Int): Int = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
    private fun u32(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) or
            ((b[o + 2].toInt() and 0xFF) shl 16) or ((b[o + 3].toInt() and 0xFF) shl 24)

    @Test
    fun generates16PadsWithNamesSizesCategoriesAndForwardsParams() = runBlocking {
        val out = dir("full")
        val gen = FakeGen()
        val tags = listOf("genre:techno", "source:TR-909", "tail:tight")
        val progress = ArrayList<Triple<Int, Int, String>>()
        val res = TinyGroovePack.generatePack(
            generator = gen, outDir = out, seed = 42, tags = tags,
            decay = 0.30f, brightness = 0.75f, pitch = 0.25f,
            progress = { d, t, c -> progress += Triple(d, t, c) },
        )
        assertEquals(16, res.pads.size)
        assertEquals(16, res.okCount)
        assertEquals(16, res.pads.count { it.ok })
        assertEquals(TinyGrooveCatalog.CATEGORIES, res.pads.map { it.category })
        assertTrue(res.totalBytes > 0)
        assertEquals(res.pads.sumOf { it.sizeBytes }, res.totalBytes)
        for ((i, pad) in res.pads.withIndex()) {
            assertTrue(pad.ok, pad.category + ": " + pad.error)
            val f = assertNotNull(pad.file)
            assertTrue(f.isFile, f.path)
            assertEquals("pack_42_${pad.category}.wav", f.name)
            assertEquals(f.length(), pad.sizeBytes)
            val bytes = f.readBytes()
            assertEquals("RIFF", String(bytes, 0, 4, Charsets.US_ASCII))
            assertEquals("WAVE", String(bytes, 8, 4, Charsets.US_ASCII))
            assertEquals(1, u16(bytes, 22), "mono")
            assertEquals(22_050, u32(bytes, 24), "22.05 kHz")
            assertEquals(16, u16(bytes, 34), "16 bit")
            assertEquals(bytes.size - 44, pad.frames * 2)
            assertTrue(pad.frames in 5000..6000, "0.25 s + fade tail: ${pad.frames}")
        }
        assertEquals(16, gen.requests.size)
        for ((i, r) in gen.requests.withIndex()) {
            assertEquals(TinyGrooveCatalog.CATEGORIES[i], r.category)
            assertEquals(42L, r.seed, "seed propagated")
            assertEquals(tags, r.tags, "tags propagated")
            assertEquals(0.30f, r.decay, "decay propagated")
            assertEquals(0.75f, r.brightness, "brightness propagated")
            assertEquals(0.25f, r.pitch, "pitch propagated")
        }
        assertEquals(16, progress.size)
        for ((i, p) in progress.withIndex()) {
            assertEquals(i + 1, p.first)
            assertEquals(16, p.second)
            assertEquals(TinyGrooveCatalog.CATEGORIES[i], p.third)
        }
        assertEquals(16, out.listFiles()!!.count { it.name.startsWith("pack_42_") && it.name.endsWith(".wav") })
    }

    @Test
    fun neverOverwritesForeignFilesAndClaimsUniqueNames() = runBlocking {
        val out = dir("collision")
        val foreign = File(out, "pack_7_kick.wav")
        foreign.writeBytes(byteArrayOf(9, 8, 7))
        val gen = FakeGen()
        val first = TinyGroovePack.generatePack(gen, out, seed = 7, categories = listOf("kick"))
        assertEquals("pack_7_kick_2.wav", first.pads.single().file?.name)
        assertTrue(foreign.readBytes().contentEquals(byteArrayOf(9, 8, 7)), "foreign file untouched")
        val second = TinyGroovePack.generatePack(gen, out, seed = 7, categories = listOf("kick"))
        assertEquals("pack_7_kick_3.wav", second.pads.single().file?.name)
        // Negative seed is represented as m<abs> in the name.
        val neg = TinyGroovePack.generatePack(gen, out, seed = -7, categories = listOf("shaker"))
        assertEquals("pack_m7_shaker.wav", neg.pads.single().file?.name)
        assertEquals(4, out.listFiles()!!.size)
        assertTrue(out.listFiles()!!.none { it.name.endsWith(".part") })
    }

    @Test
    fun oneFailingPadDoesNotBreakTheRest() = runBlocking {
        val out = dir("fail")
        val gen = FakeGen(failCategory = "snare", throwOn = "clap")
        val cats = listOf("kick", "snare", "clap", "hat_closed")
        val res = TinyGroovePack.generatePack(gen, out, seed = 1, categories = cats)
        assertEquals(4, res.pads.size)
        assertEquals(2, res.okCount)
        assertTrue(res.pads[0].ok && res.pads[0].file!!.isFile)
        assertFalse(res.pads[1].ok)
        assertNotNull(res.pads[1].error)
        assertTrue(res.pads[1].error!!.contains("не удалось сгенерировать snare"), res.pads[1].error)
        assertFalse(res.pads[2].ok)
        assertTrue(res.pads[2].error!!.contains("boom clap"), res.pads[2].error)
        assertTrue(res.pads[3].ok && res.pads[3].file!!.isFile)
        assertEquals(2, out.listFiles()!!.size)
        assertEquals(res.pads[0].sizeBytes + res.pads[3].sizeBytes, res.totalBytes)
        // Silent generator result is an honest pad error, not a WAV.
        val silent = TinyGroovePack.generatePack(
            generator = { SampleGenerateResult(true, DoubleArray(1000), 44100) },
            outDir = out, seed = 2, categories = listOf("rim"),
        )
        assertFalse(silent.pads.single().ok)
        assertTrue(silent.pads.single().error!!.contains("нет сигнала") || silent.pads.single().error!!.contains("пустой"), silent.pads.single().error)
    }

    @Test
    fun generatedPackFitsAndUploadsThroughBankSession() = runBlocking {
        val inbox = dir("upload")
        val gen = FakeGen()
        val res = TinyGroovePack.generatePack(gen, inbox, seed = 3)
        assertEquals(16, res.okCount)
        val files = res.pads.mapNotNull { it.file?.name }
        assertEquals(16, files.size)

        val dev = FakeBankDevice(image = null)
        val session = BankSession(dev, inbox)
        val plan = session.withBankSession { session.planAddPack(files) }
        assertEquals(16, plan.samples)
        assertEquals(16, plan.userSamples)
        assertEquals(0, plan.factorySamples)
        assertEquals(16, plan.entries.size)
        assertTrue(plan.existingEntries.isEmpty(), "empty bank has nothing to keep")
        assertTrue(plan.freeBytes >= 0, "pack must fit the bank: free=${plan.freeBytes}")
        assertEquals(Bank.BANK_MAX_DATA, plan.dataBytes + plan.freeBytes)
        assertTrue(plan.warnings.any { it.contains("пересобирает банк целиком") }, plan.warnings.toString())
        // Planning only reads: nothing written to the device.
        assertTrue(dev.log.none { it.first in setOf(Bank.CMD_ERASE, Bank.CMD_BEGIN, Bank.CMD_WRITE, Bank.CMD_HDR, Bank.CMD_END) }, dev.log.map { it.first }.toString())

        val out = session.withBankSession { session.commit(plan.planId, confirm = true) }
        assertTrue(out.contains("\"ok\":true"), out)
        assertTrue(out.contains("\"written_samples\":16"), out)
        assertEquals(16, Bank.keptOf(dev.image!!).size)
    }
}