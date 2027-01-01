package fm1.core

import fm1.core.Bank.BankItem
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Waveform peaks, coordinate mapping, loop dragging and slice editing (parity with loom_samples.js). */
class WaveformTest {
    private val tmpRoot: File by lazy {
        File("build/wave-test-inbox-" + UUID.randomUUID().toString().take(8)).also { it.mkdirs() }
    }

    private fun wavFile(name: String, rate: Int = 22050, frames: Int = 800, freq: Double = 440.0): File {
        val data = ByteArray(frames * 2)
        for (i in 0 until frames) {
            val v = (12000 * sin(2 * PI * freq * i / rate)).roundToInt().coerceIn(-32768, 32767)
            data[2 * i] = (v and 255).toByte(); data[2 * i + 1] = ((v shr 8) and 255).toByte()
        }
        val out = ByteArrayOutputStream()
        fun s(x: String) { out.write(x.toByteArray(Charsets.US_ASCII)) }
        fun u32(v: Int) { out.write(v and 255); out.write((v shr 8) and 255); out.write((v shr 16) and 255); out.write((v shr 24) and 255) }
        fun u16(v: Int) { out.write(v and 255); out.write((v shr 8) and 255) }
        s("RIFF"); u32(36 + data.size); s("WAVE"); s("fmt "); u32(16); u16(1); u16(1); u32(rate); u32(rate * 2); u16(2); u16(16)
        s("data"); u32(data.size); out.write(data)
        val f = File(tmpRoot, name)
        f.writeBytes(out.toByteArray())
        return f
    }

    @Test
    fun peaksUseUpstreamColumnFormula() {
        val samples = intArrayOf(0, 1000, -32768, 16384, 0, 0, 0, 0)
        val p = Waveform.peaks(samples, 4)
        assertEquals(4, p.size)
        assertEquals(1000f / 32768f, p[0], 1e-6f)
        assertEquals(1f, p[1], 1e-6f)
        assertEquals(0f, p[2])
        assertEquals(0f, p[3])
        // x = floor(col * n / W), to = floor((col + 1) * n / W), max |sample| / 32768
        val short = intArrayOf(100, -200, 300)
        val q = Waveform.peaks(short, 4)
        assertEquals(0f, q[0], "floor(1*3/4)=0 -> empty column")
        assertEquals(100f / 32768f, q[1], 1e-6f)
        assertEquals(200f / 32768f, q[2], 1e-6f)
        assertEquals(300f / 32768f, q[3], 1e-6f)
        val eight = IntArray(8) { if (it % 2 == 0) 100 * (it + 1) else -100 * (it + 1) }
        val r = Waveform.peaks(eight, 4)
        assertEquals(200f / 32768f, r[0], 1e-6f)
        assertEquals(400f / 32768f, r[1], 1e-6f)
        assertEquals(600f / 32768f, r[2], 1e-6f)
        assertEquals(800f / 32768f, r[3], 1e-6f)
        // empty/all-zero/invalid buckets are safe
        assertTrue(Waveform.peaks(IntArray(0), 8).all { it == 0f })
        assertEquals(0, Waveform.peaks(samples, 0).size)
    }

    @Test
    fun peaksOfDoubleNormalizeLikePicOf() {
        val x = doubleArrayOf(0.0, -0.5, 0.25, 0.0)
        val p = Waveform.peaksOfDouble(x, 2)
        // col0 max 0.5 -> 0.5/0.5 * 30000/32768; col1 max 0.25 -> same ratio
        assertEquals(30000f / 32768f, p[0], 1e-5f)
        assertEquals(15000f / 32768f, p[1], 1e-5f)
        assertTrue(Waveform.peaksOfDouble(DoubleArray(10), 4).all { it == 0f })
        assertEquals(0, Waveform.peaksOfDouble(x, 0).size)
    }

    @Test
    fun coordinatesMapBothWaysAndClamp() {
        assertEquals(500, Waveform.xToFrame(100f, 200f, 1000))
        assertEquals(100f, Waveform.frameToX(500, 1000, 200f), 1e-4f)
        assertEquals(0, Waveform.xToFrame(-10f, 200f, 1000))
        assertEquals(1000, Waveform.xToFrame(999f, 200f, 1000))
        assertEquals(32768, Waveform.xToCut(100f, 200f))
        assertEquals(100f, Waveform.cutToX(32768, 200f), 1e-3f)
        assertEquals(65535, Waveform.xToCut(999f, 200f))
        assertEquals(0, Waveform.xToCut(-5f, 200f))
        assertEquals(0, Waveform.xToCut(50f, 0f))
        assertEquals(0, Waveform.xToFrame(50f, 0f, 1000))
        assertEquals(0f, Waveform.frameToX(5, 0, 200f))
        assertEquals(500, Waveform.cutAt(32768, 1000), "cutAt uses fraction * n / 65536")
        assertEquals(250, Waveform.cutAt(16384, 1001), "floor(0.25 * 1001)")
    }

    @Test
    fun loopDragClampsAndValidates() {
        val loop = intArrayOf(100, 500)
        assertTrue(Waveform.loopValid(loop, 1000))
        assertTrue(Waveform.loopValid(null, 1000))
        assertTrue(Waveform.loopValid(IntArray(0), 1000))
        assertTrue(!Waveform.loopValid(intArrayOf(500, 100), 1000), "start must be < end")
        assertTrue(!Waveform.loopValid(intArrayOf(0, 1001), 1000))
        // start dragged past end is clamped to end - 1
        assertContentEquals(intArrayOf(499, 500), Waveform.moveLoop(loop, 0, 700, 1000))
        // end dragged before start is clamped to start + 1
        assertContentEquals(intArrayOf(100, 101), Waveform.moveLoop(loop, 1, 10, 1000))
        // end dragged past the sample is clamped to frames
        assertContentEquals(intArrayOf(100, 1000), Waveform.moveLoop(loop, 1, 5000, 1000))
        // start below zero clamps to 0
        assertContentEquals(intArrayOf(0, 500), Waveform.moveLoop(loop, 0, -10, 1000))
        // normal drags
        assertContentEquals(intArrayOf(200, 500), Waveform.moveLoop(loop, 0, 200, 1000))
        assertContentEquals(intArrayOf(100, 800), Waveform.moveLoop(loop, 1, 800, 1000))
        // no loop -> dragging an edge starts from the whole sample
        assertContentEquals(intArrayOf(0, 300), Waveform.moveLoop(null, 1, 300, 1000))
        assertContentEquals(intArrayOf(400, 1000), Waveform.moveLoop(null, 0, 400, 1000))
        // invalid stored loop also falls back to the whole sample
        assertContentEquals(intArrayOf(0, 900), Waveform.moveLoop(intArrayOf(9, 3), 1, 900, 1000))
        assertNull(Waveform.moveLoop(loop, 0, 10, 0))
    }

    @Test
    fun slicesMatchLoomSamplesRules() {
        val n = 10000
        // addCut: rounds, sorts, dedups, validates >= CUT_MIN samples per slice
        assertContentEquals(intArrayOf(0, 32768), Waveform.addCut(null, 32768.4, n))
        assertNull(Waveform.addCut(intArrayOf(0, 32768), 32768.0, n), "duplicate point")
        assertNull(Waveform.addCut(null, 0.0, n), "point 0 already exists")
        // short sample: 100 samples, CUT_MIN 64 -> a point at half gives 50/50 samples, invalid
        assertNull(Waveform.addCut(null, 32768.0, 100))
        // cutRange uses gap = ceil((CUT_MIN + 1) * 65536 / n)
        val cuts = intArrayOf(0, 32768, 49152)
        val r1 = Waveform.cutRange(cuts, 1, 100000)
        assertContentEquals(intArrayOf(43, 49109), r1)
        val r2 = Waveform.cutRange(intArrayOf(0, 32768), 1, n)
        assertEquals(426, r2[0], "ceil(65*65536/10000)=426")
        assertEquals(65110, r2[1], "65536-426")
        // moveCut clamps into cutRange, returns the same array if invalid
        assertContentEquals(intArrayOf(0, 426), Waveform.moveCut(intArrayOf(0, 32768), 1, 100.0, n))
        assertContentEquals(intArrayOf(0, 65110), Waveform.moveCut(intArrayOf(0, 32768), 1, 99999.0, n))
        assertContentEquals(intArrayOf(0, 426, 60000), Waveform.moveCut(intArrayOf(0, 1000, 60000), 1, 10.0, n))
        // an invalid existing cuts array is returned unchanged (moveCut never commits invalid slices)
        assertContentEquals(intArrayOf(0, 1000, 65510), Waveform.moveCut(intArrayOf(0, 1000, 65510), 1, 10.0, n))
        assertNull(Waveform.moveCut(null, 1, 100.0, n))
        assertContentEquals(intArrayOf(0, 32768), Waveform.moveCut(intArrayOf(0, 32768), 0, 100.0, n), "point 0 is not movable")
        assertContentEquals(intArrayOf(0, 32768), Waveform.moveCut(intArrayOf(0, 32768), 5, 100.0, n))
        // removeCut: removing the last movable point leaves no slices (null)
        assertContentEquals(intArrayOf(0, 40000), Waveform.removeCut(intArrayOf(0, 20000, 40000), 1))
        assertNull(Waveform.removeCut(intArrayOf(0, 32768), 1))
        assertContentEquals(intArrayOf(0, 32768), Waveform.removeCut(intArrayOf(0, 32768), 0))
        assertNull(Waveform.removeCut(null, 1))
        // result of addCut after moveCut stays valid
        val added = Waveform.addCut(intArrayOf(0, 32768), 8192.0, n)
        assertNotNull(added)
        assertContentEquals(intArrayOf(0, 8192, 32768), added)
        assertTrue(Bank.cutsValid(added, n))
    }

    @Test
    fun pcmDecodeFromBankAdpcmAndResample() {
        val frames = 1000
        val src = IntArray(frames) { (9000 * sin(2 * PI * 330 * it / 22050)).roundToInt() }
        val item = BankItem(name = "tone", samples = src, root = 60, rate = 22050)
        val kept = Bank.keptOf(Bank.userBank(listOf(item)))[0]
        assertTrue(kept.adpcm.isNotEmpty(), "bank items are stored as ADPCM")
        val decoded = Waveform.pcmOf(kept)
        assertEquals(frames, decoded.size)
        assertContentEquals(Bank.imaDecode(kept.adpcm, kept.n), decoded)
        assertTrue(Waveform.peaks(decoded, 64).max() > 0.1f)
        // KEPT slot patched to 11025: frames are the resampled length, PCM comes from atRateKept
        val slot = BankDraftSlot(
            kind = BankDraftSlot.Kind.KEPT, origIndex = 0, original = kept, name = "tone",
            root = 60, bars = 0, loop = null, rate = 11025, cuts = null, flags = 0,
        )
        assertEquals(22050, Waveform.itemRate(slot.copy(rate = null)))
        val expFrames = Bank.resampledLength(kept.n, 22050, 11025)
        assertEquals(expFrames, Waveform.loopFrames(slot))
        assertEquals(expFrames, Waveform.cutFrames(slot))
        val pcm = Waveform.pcmOf(kept, 11025)
        assertEquals(expFrames, pcm.size)
        val wd = Waveform.forSlot(slot, null, 32)
        assertNotNull(wd)
        assertEquals(expFrames, wd.frames)
        assertEquals(11025, wd.rate)
        assertEquals(32, wd.peaks.size)
        assertTrue(wd.peaks.max() > 0.1f)
        // RAW slot waveform decodes the same way
        val rawSlot = BankDraftSlot(kind = BankDraftSlot.Kind.RAW, raw = kept, name = "raw", rate = 22050)
        val rd = Waveform.forSlot(rawSlot, null, 16)
        assertNotNull(rd)
        assertEquals(frames, rd.frames)
        // wavetable has no waveform
        val wt = BankItem(name = "wtbl", n = 128, root = 60, rate = 22050, flags = Bank.E_WT, adpcm = ByteArray(64) { 1 })
        assertNull(Waveform.forSlot(BankDraftSlot(kind = BankDraftSlot.Kind.RAW, raw = wt, name = "wtbl", flags = Bank.E_WT), null))
    }

    @Test
    fun newWavSlotWaveformAndCutFramesFollowRate() {
        val f = wavFile("sine.wav", rate = 22050, frames = 800)
        val slot = BankDraftSlot(
            kind = BankDraftSlot.Kind.NEW, file = f.name, name = "sine", root = 53, bars = 0,
            loop = intArrayOf(0, 800), cuts = null, rate = null, srcRate = 22050, srcFrames = 800L,
        )
        val wd = Waveform.forSlot(slot, tmpRoot, 16)
        assertNotNull(wd)
        assertEquals(800, wd.frames)
        assertEquals(22050, wd.rate)
        assertEquals(16, wd.peaks.size)
        assertTrue(wd.peaks.max() > 0.6f, "normalized peak of the sine")
        assertEquals(800, Waveform.loopFrames(slot))
        // Auto: shortest allowed resampled length across RATES (11025 is the shortest)
        assertEquals(Bank.resampledLength(800, 22050, 11025), Waveform.cutFrames(slot))
        // concrete per-slot rate: only that rate
        assertEquals(Bank.resampledLength(800, 22050, 32000), Waveform.cutFrames(slot.copy(rate = 32000)))
        // global default rate is used when the slot has no override
        assertEquals(Bank.resampledLength(800, 22050, 16000), Waveform.cutFrames(slot, defaultRate = 16000))
        // per-slot override beats the global default
        assertEquals(Bank.resampledLength(800, 22050, 32000), Waveform.cutFrames(slot.copy(rate = 32000), defaultRate = 16000))
        // missing inbox/file and wavetables yield null safely
        assertNull(Waveform.forSlot(slot, null))
        assertNull(Waveform.forSlot(slot.copy(file = "../etc/passwd"), tmpRoot))
        assertNull(Waveform.forSlot(slot.copy(file = "missing.wav"), tmpRoot))
        assertNull(Waveform.forSlot(slot.copy(kind = BankDraftSlot.Kind.RAW, raw = null), tmpRoot))
    }

    @Test
    fun loopAndCutPatchValidateAgainstResampledLength() {
        val frames = 1000
        val src = IntArray(frames) { (9000 * sin(2 * PI * 330 * it / 22050)).roundToInt() }
        val kept = Bank.keptOf(Bank.userBank(listOf(BankItem(name = "t", samples = src, root = 60, rate = 22050))))[0]
        val base = BankBase(1, 0, kept.n, ByteArray(0), listOf(kept))
        val slot = BankDraftSlot(
            kind = BankDraftSlot.Kind.KEPT, origIndex = 0, original = kept, name = "t",
            root = 60, bars = 0, loop = null, rate = null, cuts = null, flags = 0, rootSet = true,
        )
        val ed = BankDraftEditor(BankSession(FakeBankDevice(image = Bank.userBank(listOf(BankItem(name = "t", samples = src, root = 60, rate = 22050)))), tmpRoot))
        val d = BankDraft(base, listOf(slot))
        // loop valid at the original frames; out of range rejected
        val moved = ed.patchSlot(d, 0, loop = intArrayOf(100, 900))
        assertEquals(100, moved.slots[0].loop!![0])
        assertFailsWith<Bank.BankError> { ed.patchSlot(d, 0, loop = intArrayOf(0, frames + 1)) }
        assertFailsWith<Bank.BankError> { ed.patchSlot(d, 0, loop = intArrayOf(500, 100)) }
        // actually move a real loop edge through the draft
        val d2 = ed.patchSlot(d, 0, loop = intArrayOf(0, frames))
        val dp = ed.patchSlot(d2, 0, rate = 11025)
        val resampled = Bank.resampledLength(frames, 22050, 11025)
        // cuts are validated against the resampled frames when the slot is resampled
        val cuts = Bank.evenCuts(4, resampled)!!
        assertEquals(4, ed.patchSlot(dp, 0, cuts = cuts).slots[0].cuts!!.size)
        // 8 even slices are valid at the original 1000 frames but too short (~62 samples) at the 11025 Hz resample
        val eight = IntArray(8) { (it * 65536L / 8).toInt() }
        assertTrue(Bank.cutsValid(eight, frames))
        assertTrue(!Bank.cutsValid(eight, resampled))
        assertFailsWith<Bank.BankError> { ed.patchSlot(dp, 0, cuts = eight) }
        assertEquals(8, ed.patchSlot(d2, 0, cuts = eight).slots[0].cuts!!.size)
    }
}
