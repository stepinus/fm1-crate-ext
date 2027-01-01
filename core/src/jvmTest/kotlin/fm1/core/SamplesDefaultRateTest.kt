package fm1.core

import fm1.core.Bank.BankItem
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Global quality default for NEW slots (official samples page select) + fresh re-read discard. */
class SamplesDefaultRateTest {
    private val tmpRoot: File by lazy {
        File("build/rate-test-inbox-" + UUID.randomUUID().toString().take(8)).also { it.mkdirs() }
    }

    private fun wav(name: String, rate: Int = 22050, frames: Int = 800, freq: Double = 440.0): String {
        val data = ByteArray(frames * 2)
        for (i in 0 until frames) {
            val v = (9000 * sin(2 * PI * freq * i / rate)).roundToInt().coerceIn(-32768, 32767)
            data[2 * i] = (v and 255).toByte(); data[2 * i + 1] = ((v shr 8) and 255).toByte()
        }
        val out = ByteArrayOutputStream()
        fun s(x: String) { out.write(x.toByteArray(Charsets.US_ASCII)) }
        fun u32(v: Int) { out.write(v and 255); out.write((v shr 8) and 255); out.write((v shr 16) and 255); out.write((v shr 24) and 255) }
        fun u16(v: Int) { out.write(v and 255); out.write((v shr 8) and 255) }
        s("RIFF"); u32(36 + data.size); s("WAVE"); s("fmt "); u32(16); u16(1); u16(1); u32(rate); u32(rate * 2); u16(2); u16(16)
        s("data"); u32(data.size); out.write(data)
        File(tmpRoot, name).writeBytes(out.toByteArray())
        return name
    }

    private fun item(name: String, frames: Int = 400, flags: Int = 0): BankItem =
        Bank.BankItem(
            name = name, samples = IntArray(frames) { (8000 * sin(2 * PI * 330 * it / 22050)).roundToInt() },
            root = 60, bars = 0, rate = 22050, flags = flags,
        )

    private fun editor(dev: FakeBankDevice): Pair<BankSession, BankDraftEditor> =
        BankSession(dev, tmpRoot).let { it to BankDraftEditor(it) }

    private fun newSlots(d: BankDraft) = d.slots.filter { it.kind == BankDraftSlot.Kind.NEW }

    @Test
    fun globalDefaultAppliesToAllNewSlotsAndSwitchesAtOnce() = runBlocking {
        val dev = FakeBankDevice(image = Bank.userBank(listOf(item("base", frames = 200))))
        val (s, ed) = editor(dev)
        val base = s.withBankSession { ed.load() }
        val files = listOf(wav("a.wav", freq = 440.0), wav("b.wav", freq = 550.0))
        // imported pack follows the global default (slot.rate stays null = inherit)
        val d = ed.addFiles(base, files)
        val d16 = ed.setDefaultRate(d, 16000)
        assertEquals(16000, d16.defaultRate)
        assertTrue(newSlots(d16).all { it.rate == null }, "NEW slots inherit the global default")
        val b16 = ed.buildCandidate(d16)
        assertNull(b16.tooLong)
        assertEquals(16000, b16.chosenRate)
        val items = b16.items.filter { it.name == "a" || it.name == "b" }
        assertEquals(2, items.size)
        assertTrue(items.all { it.rate == 16000 }, "every NEW slot was built at the global default")
        val autoFrames = Bank.lengthAt(800, 22050, 16000)
        assertEquals(autoFrames, items[0].samples!!.size, "NEW slot resampled to the default rate")
        assertEquals(Bank.lengthAt(800, 22050, 16000), items[0].samples!!.size)
        val sum = b16.toSummary(d16)
        assertEquals(16000, sum.defaultRate)
        assertTrue(BankDraftUi.summaryLine(sum).contains("новые: дефолт 16000 Гц"), BankDraftUi.summaryLine(sum))
        assertTrue(BankDraftUi.summaryLine(sum).contains("rate 16000 Гц"), BankDraftUi.summaryLine(sum))

        // per-slot override in the editor wins over the global default...
        val dOverride = ed.patchSlot(d16, 1, rate = 32000)
        val bO = ed.buildCandidate(dOverride)
        assertEquals(16000, bO.chosenRate, "the global default still picks the bank's rate")
        assertEquals(32000, bO.items.first { it.name == "a" }.rate, "per-slot quality overrides the default")
        assertEquals(16000, bO.items.first { it.name == "b" }.rate)
        assertEquals(Bank.lengthAt(800, 22050, 32000), bO.items.first { it.name == "a" }.samples!!.size)

        // changing the global default clears per-slot overrides and switches the whole pack at once
        val d11 = ed.setDefaultRate(dOverride, 11025)
        assertEquals(11025, d11.defaultRate)
        assertTrue(newSlots(d11).all { it.rate == null }, "per-slot override cleared by a new global default")
        val b11 = ed.buildCandidate(d11)
        assertEquals(11025, b11.chosenRate)
        assertTrue(b11.items.filter { it.name == "a" || it.name == "b" }.all { it.rate == 11025 })

        // Auto (0) returns to the official AUTO ladder and drops the global default
        val dAuto = ed.setDefaultRate(d11, 0)
        assertNull(dAuto.defaultRate)
        val bAuto = ed.buildCandidate(dAuto)
        assertEquals(22050, bAuto.chosenRate, "small pack fits at 22050")
        assertTrue(bAuto.items.filter { it.name == "a" || it.name == "b" }.all { it.rate == 22050 })

        // invalid rates are refused honestly
        for (bad in listOf(48000, 8000, -1)) {
            val e = assertFailsWith<Bank.BankError> { ed.setDefaultRate(dAuto, bad) }
            assertTrue(e.message!!.contains("rate must be 0"), e.message)
        }
        assertEquals(22050, ed.setDefaultRate(dAuto, 22050).defaultRate)
    }

    @Test
    fun globalDefaultReachesPackPoliciesAndResetKeepsIt() = runBlocking {
        val dev = FakeBankDevice(image = Bank.userBank(listOf(item("base", frames = 200))))
        val (s, ed) = editor(dev)
        val base = s.withBankSession { ed.load() }
        val f1 = wav("p1.wav")
        val f2 = wav("p2.wav")
        // pack append preserves the global default and new slots inherit it
        val d0 = ed.setDefaultRate(base, 11025)
        val app = BankPackPolicy.apply(ed, d0, listOf(f1, f2), PackPolicy.APPEND)
        assertEquals(11025, app.defaultRate)
        assertEquals(2, newSlots(app).size)
        assertTrue(newSlots(app).all { it.rate == null })
        assertEquals(11025, ed.buildCandidate(app).chosenRate)
        // replace-all builds on an empty slot list but keeps the default too
        val all = BankPackPolicy.apply(ed, d0, listOf(f1), PackPolicy.REPLACE_ALL)
        assertEquals(11025, all.defaultRate)
        assertTrue(newSlots(all).all { it.rate == null })
        assertEquals(11025, ed.buildCandidate(all).chosenRate)
        // discard/reset on the snapshot keeps the chosen global default
        assertEquals(11025, ed.reset(app).defaultRate)
        // summary preview carries defaultRate through warnings/toSummary
        val build = ed.buildCandidate(app)
        val sum = build.toSummary(app)
        assertEquals(11025, sum.defaultRate)
        assertEquals(build.diff.added.size, 2)
        assertEquals(BankDraftUi.warnings(app, build.diff), sum.warnings)
    }

    @Test
    fun forcedDefaultRateTooLongIsHonestAndAutoFits() = runBlocking {
        val dev = FakeBankDevice(image = Bank.userBank(listOf(item("base", frames = 200))))
        val (s, ed) = editor(dev)
        val base = s.withBankSession { ed.load() }
        // ~13.6 s at 22050: fits at 11025, over 198 KB once forced to 32000
        val big = wav("big.wav", frames = 300_000)
        val d = ed.addFiles(base, listOf(big))
        val d32 = ed.setDefaultRate(d, 32000)
        val b32 = ed.buildCandidate(d32)
        assertNotNull(b32.tooLong, "too long at the forced 32000 Hz")
        assertTrue(b32.tooLong!!.contains("32000 Hz"), b32.tooLong)
        assertEquals(32000, b32.chosenRate)
        assertNull(b32.image)
        // switching the global default down makes the same pack fit without touching the slot
        val b11 = ed.buildCandidate(ed.setDefaultRate(d, 11025))
        assertNull(b11.tooLong)
        assertEquals(11025, b11.chosenRate)
        assertEquals(Bank.lengthAt(300_000, 22050, 11025), b11.items.first { it.name == "big" }.samples!!.size)
    }

    @Test
    fun slotFactsAndSummaryUseGlobalDefaultForAutoSlots() {
        val slot = BankDraftSlot(
            kind = BankDraftSlot.Kind.NEW, file = "x.wav", name = "x", bars = 0, root = 53,
            rate = null, srcRate = 22050, srcFrames = 800L, srcBytes = 3200L, rootSet = true,
        )
        val f = BankDraftUi.slotFacts(slot, chosenRate = 11025)
        assertEquals(11025, f.rateHz)
        assertEquals(Bank.lengthAt(800, 22050, 11025), f.frames)
        assertEquals(Bank.sampleBytes(f.frames, 0), f.bytes)
        // with a per-slot override the facts use the override, ignoring the default
        val ov = slot.copy(rate = 32000)
        val fo = BankDraftUi.slotFacts(ov, chosenRate = 11025)
        assertEquals(32000, fo.rateHz)
        assertEquals(Bank.lengthAt(800, 22050, 32000), fo.frames)
        val sum = BankDraftSummary(
            userCount = 1, factoryCount = 0, slotCount = 1, dataBytes = 4096, freeBytes = 198656,
            chosenRate = 11025, changed = true, tooLong = null, diff = BankDraftDiff(emptyList(), emptyList(), emptyList(), emptyList(), emptyList()), warnings = emptyList(),
            wavetableCount = 0, defaultRate = null,
        )
        val line = BankDraftUi.summaryLine(sum)
        assertTrue(line.endsWith(" · новые: дефолт auto"), line)
        assertTrue(line.contains("rate 11025 Гц"), line)
        assertTrue(BankDraftUi.summaryLine(sum.copy(defaultRate = 16000)).endsWith(" · новые: дефолт 16000 Гц"))
    }

    @Test
    fun freshLoadAfterBankChangeIsTheDiscardSource() = runBlocking {
        val dev = FakeBankDevice(image = Bank.userBank(listOf(item("one"), item("two"))))
        val (s, ed) = editor(dev)
        val d0 = s.withBankSession { ed.load() }
        val d = ed.setDefaultRate(ed.addFiles(d0, listOf(wav("z.wav"))), 16000)
        assertEquals(3, d.slots.size)
        // the device bank changes behind our back (another session wrote a different bank)
        val newImage = Bank.userBank(listOf(item("alpha"), item("beta"), item("gamma")))
        dev.image = newImage
        // discard re-reads the bank fresh; the draft is rebuilt from the new device state + kept global default
        val fresh = s.withBankSession { BankDraftEditor(s).load() }
        assertEquals(listOf("alpha", "beta", "gamma"), fresh.slots.map { it.name })
        assertTrue(fresh.slots.all { it.kind == BankDraftSlot.Kind.KEPT })
        assertNull(fresh.defaultRate)
        // undo changes against the old snapshot does NOT lie about the new device bank
        val stale = ed.reset(d)
        assertEquals(listOf("one", "two"), stale.slots.map { it.name })
        assertTrue(stale.base.image.contentEquals(Bank.userBank(listOf(item("one"), item("two")))))
        // the global default only forces NEW slots; a bank with no NEW slots keeps the AUTO ladder
        val kept = fresh.copy(defaultRate = 16000)
        assertEquals(22050, ed.buildCandidate(kept).chosenRate, "no NEW slots -> chosen stays AUTO/base rate")
    }
}
