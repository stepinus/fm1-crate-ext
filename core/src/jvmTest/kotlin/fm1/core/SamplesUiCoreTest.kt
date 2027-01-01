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
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Pure UI-layer helpers for the Samples tab: pack policies, draft summary line, slot labels, facts. */
class SamplesUiCoreTest {
    private val tmpRoot: File by lazy {
        File("build/ui-test-inbox-" + UUID.randomUUID().toString().take(8)).also { it.mkdirs() }
    }

    private fun wav(name: String, rate: Int = 22050, frames: Int = 400, freq: Double = 440.0): String {
        val data = ByteArray(frames * 2)
        for (i in 0 until frames) {
            val v = (8000 * sin(2 * PI * freq * i / rate)).roundToInt().coerceIn(-32768, 32767)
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

    private fun editor(dev: FakeBankDevice, store: BankPlanStore = BankPlanStore()): Pair<BankSession, BankDraftEditor> =
        BankSession(dev, tmpRoot, store).let { it to BankDraftEditor(it) }

    @Test
    fun summaryLineAndSlotLabelsMatchTheDesign() = runBlocking {
        val base = listOf(item("kick"), item("fac pad", flags = Bank.E_FACTORY), item("one", frames = 22050, flags = 0))
        val dev = FakeBankDevice(image = Bank.userBank(base))
        val (s, ed) = editor(dev)
        val draft = s.withBankSession { ed.load() }
        val build = ed.buildCandidate(draft)
        val sum = build.toSummary(draft)
        val line = BankDraftUi.summaryLine(sum)
        assertTrue(line.startsWith("Своих 2/32 · factory 1 · данные "), line)
        assertTrue(line.contains(" КБ · свободно ") && line.contains(" КБ · rate 22050 Гц"), line)
        assertFalse(sum.changed)
        assertTrue(sum.warnings.isEmpty())
        val wtLike = BankDraftSlot(kind = BankDraftSlot.Kind.KEPT, name = "wtbl", flags = Bank.E_WT)
        assertEquals("user 0", BankDraftUi.slotLabel(draft.slots[0], 0))
        assertEquals("factory", BankDraftUi.slotLabel(draft.slots[1], 1))
        assertEquals("table U 1", BankDraftUi.slotLabel(wtLike, 1))
        val f = BankDraftUi.facts(build.items[2])
        assertEquals(22050, f.rateHz)
        assertEquals(1.0, f.seconds, 0.001)
        assertEquals(0, f.bytes % 4, "sample bytes are 4-byte aligned")
        assertTrue(f.bytes > 0)
        assertNull(f.bpm, "no bars -> no BPM")
        val barItem = build.items[2].copy(bars = 2)
        val bpm = BankDraftUi.facts(barItem).bpm
        assertNotNull(bpm)
        assertEquals(480, bpm, "2 bars of 4 beats in 1 s = 480 BPM")
    }

    @Test
    fun packPolicyAppendAccumulatesAndRespects32OwnLimit() = runBlocking {
        val dev = FakeBankDevice(image = Bank.userBank(listOf(item("base", frames = 200))))
        val (s, ed) = editor(dev)
        val draft = s.withBankSession { ed.load() }
        val gen1 = (0 until 16).map { wav("pack_1_%02d.wav".format(it), frames = 200) }
        val gen2 = (0 until 16).map { wav("pack_2_%02d.wav".format(it), frames = 200) }
        val d1 = BankPackPolicy.apply(ed, draft, gen1, PackPolicy.APPEND)
        assertEquals(17, d1.userCount, "1 base + 16 from the first generation")
        assertEquals("pack 1 15", d1.slots.last().name, "file names are cleaned like the bank does and keep the pack order")
        // d1 already holds 17 own slots, so 16 more exceed 32 -> honest limit error from the editor
        val over = assertFailsWith<Bank.BankError> { BankPackPolicy.apply(ed, d1, gen2, PackPolicy.APPEND) }
        assertTrue(over.message!!.contains("лимит") && over.message!!.contains("32"), over.message)
        val overOne = assertFailsWith<Bank.BankError> { BankPackPolicy.apply(ed, d1, gen2 + wav("extra.wav", frames = 200), PackPolicy.APPEND) }
        assertTrue(overOne.message!!.contains("лимит") && overOne.message!!.contains("32"), overOne.message)
        // with a 1-slot base: 1 + 16 + 15 = 32 fits exactly
        val d3 = BankPackPolicy.apply(ed, draft, gen1.take(15).plus(gen2.take(16)), PackPolicy.APPEND)
        assertEquals(32, d3.userCount)
        val b3 = ed.buildCandidate(d3)
        assertNull(b3.tooLong, b3.tooLong)
        assertEquals(31, b3.diff.added.size)
        assertEquals(32, b3.items.size)
        assertEquals(32, BankDraftUi.summaryLine(b3.toSummary(d3)).let { if (it.startsWith("Своих 32/32")) 32 else -1 })
        assertTrue(BankDraftUi.summaryLine(b3.toSummary(d3)).startsWith("Своих 32/32 · factory 0 · "))
    }

    @Test
    fun packPolicyReplaceSelectedAndReplaceAll() = runBlocking {
        val store = BankPlanStore()
        val base = listOf(item("a"), item("b"), item("c"), item("d"))
        val dev = FakeBankDevice(image = Bank.userBank(base))
        val (s, ed) = editor(dev, store)
        val draft = s.withBankSession { ed.load() }
        val f1 = wav("new1.wav", freq = 550.0)
        val f2 = wav("new2.wav", freq = 660.0)
        val f3 = wav("new3.wav", freq = 770.0)
        // No marked cells -> honest error
        val none = assertFailsWith<Bank.BankError> { BankPackPolicy.apply(ed, draft, listOf(f1), PackPolicy.REPLACE_SELECTED) }
        assertTrue(none.message!!.contains("чекбокс"), none.message)
        // Replace slots 1 and 3; the third file is appended
        val rep = BankPackPolicy.apply(ed, draft, listOf(f1, f2, f3), PackPolicy.REPLACE_SELECTED, selected = listOf(1, 3))
        assertEquals(5, rep.slots.size)
        assertEquals(listOf("a", "b", "c", "d", "new3"), rep.slots.map { it.name })
        val b = ed.buildCandidate(rep)
        assertEquals(listOf("b", "d"), b.diff.replaced.map { it.oldName })
        assertEquals(2, b.diff.replaced.size)
        assertEquals(1, b.diff.added.size)
        assertEquals(5, b.items.size)
        // Whole-bank replacement: old slots removed, only the pack left
        val all = BankPackPolicy.apply(ed, draft, listOf(f1, f2), PackPolicy.REPLACE_ALL)
        assertEquals(listOf("new1", "new2"), all.slots.map { it.name })
        assertTrue(all.slots.all { it.kind == BankDraftSlot.Kind.NEW && it.origIndex == null })
        val ba = ed.buildCandidate(all)
        assertEquals(4, ba.diff.removed.size)
        assertEquals(2, ba.diff.added.size)
        assertNull(ba.tooLong, ba.tooLong)
        val sum = ba.toSummary(all)
        assertTrue(BankDraftUi.warnings(all, ba.diff).any { it.contains("перенумеровываются") || it.contains("удаляется") } || sum.warnings.isNotEmpty())
        // Plan + commit through another BankSession proves the shared store works for policy drafts too
        val plan = s.withBankSession { s.planFromDraft(all) }
        assertEquals(2, plan.userSamples)
        val other = BankSession(dev, tmpRoot, store)
        val out = other.withBankSession { other.commit(plan.planId, true) }
        assertTrue(out.contains("\"ok\":true"), out)
        assertEquals(listOf("new1", "new2"), Bank.keptOf(dev.image!!).map { it.name })
    }

    @Test
    fun replaceSelectedOnFactoryAndWavetableIsHonest() = runBlocking {
        val wt = Bank.BankItem(name = "wtbl", n = 64, root = 60, rate = Bank.WT_RATE, flags = Bank.E_WT, adpcm = ByteArray(64) { 1 })
        val dev = FakeBankDevice(image = Bank.userBank(listOf(item("fac", flags = Bank.E_FACTORY), wt)))
        val (s, ed) = editor(dev)
        val draft = s.withBankSession { ed.load() }
        val w = wav("r.wav")
        // factory replacement through the explicit policy: allowed, warned, slot becomes own
        val rep = BankPackPolicy.apply(ed, draft, listOf(w), PackPolicy.REPLACE_SELECTED, selected = listOf(0))
        val b = ed.buildCandidate(rep)
        assertTrue(b.diff.replaced.any { it.wasFactory && it.oldName == "fac" })
        assertTrue(BankDraftUi.warnings(rep, b.diff).any { it.contains("factory-слот 'fac' заменён") })
        // wavetable replacement is always refused
        val err = assertFailsWith<Bank.BankError> { BankPackPolicy.apply(ed, draft, listOf(w), PackPolicy.REPLACE_SELECTED, selected = listOf(1)) }
        assertTrue(err.message!!.contains("wavetable"), err.message)
        // empty pack is refused
        val empty = assertFailsWith<Bank.BankError> { BankPackPolicy.apply(ed, draft, emptyList(), PackPolicy.APPEND) }
        assertTrue(empty.message!!.contains("пак пуст"), empty.message)
    }

    @Test
    fun managerLikeReadPlanCommitAcrossFreshSessionsUsesTheDefaultSharedStore() = runBlocking {
        // Mirrors AssistantManager: every UI action creates a fresh BankSession(controller, samplesInbox)
        // that falls back to BankPlanStore.shared, so a plan built in one session commits in another.
        val dev = FakeBankDevice(image = Bank.userBank(listOf(item("base", frames = 400))))
        val draft = BankSession(dev, tmpRoot).withBankSession { BankDraftEditor(BankSession(dev, tmpRoot)).load() }
        val w = wav("pack_1_kick.wav")
        val next = BankPackPolicy.apply(BankDraftEditor(BankSession(dev, tmpRoot)), draft, listOf(w), PackPolicy.APPEND)
        val plan = BankSession(dev, tmpRoot).withBankSession { BankDraftEditor(BankSession(dev, tmpRoot)).planFromDraft(next) }
        assertTrue(BankPlanStore.shared.contains(plan.planId), "plan lives in the process-wide store")
        val s = BankSession(dev, tmpRoot)
        val out = s.withBankSession { s.commit(plan.planId, confirm = true) }
        assertTrue(out.contains("\"committed\":true"), out)
        assertFalse(BankPlanStore.shared.contains(plan.planId), "plan is single-use")
        assertEquals(listOf("base", "pack 1 kick"), Bank.keptOf(dev.image!!).map { it.name })
    }

    @Test
    fun replaceSelectedWithMoreCellsThanPackFilesIsAnHonestError() = runBlocking {
        val base = listOf(item("a"), item("b"), item("c"), item("d"))
        val dev = FakeBankDevice(image = Bank.userBank(base))
        val (s, ed) = editor(dev)
        val draft = s.withBankSession { ed.load() }
        val f1 = wav("one.wav")
        val f2 = wav("two.wav")
        // 3 selected cells, only 2 pack files -> refuse instead of silently leaving a selected cell untouched
        val err = assertFailsWith<Bank.BankError> {
            BankPackPolicy.apply(ed, draft, listOf(f1, f2), PackPolicy.REPLACE_SELECTED, selected = listOf(0, 2, 3))
        }
        assertTrue(err.message!!.contains("выбрано ячеек больше"), err.message)
        assertTrue(err.message!!.contains("файлов"), err.message)
        // fewer selected cells than files still replaces selected and appends the rest (existing behaviour)
        val ok = BankPackPolicy.apply(ed, draft, listOf(f1, f2), PackPolicy.REPLACE_SELECTED, selected = listOf(1))
        assertEquals(5, ok.slots.size)
        assertEquals(listOf("a", "b", "c", "d", "two"), ok.slots.map { it.name })
    }

    @Test
    fun slotFactsForNewUseSourceDurationAndFinalResampledSize() {
        val srcRate = 48000
        val srcFrames = 48000L // 1.0 s at source rate
        val newSlot = BankDraftSlot(
            kind = BankDraftSlot.Kind.NEW, file = "kick48.wav", name = "kick", bars = 2,
            rate = 22050, srcRate = srcRate, srcFrames = srcFrames, srcBytes = 200_000L,
        )
        val f = BankDraftUi.slotFacts(newSlot)
        assertEquals(1.0, f.seconds, 1e-9, "duration is the source duration srcFrames/srcRate, not frames/finalRate")
        assertEquals(22050, f.rateHz)
        assertEquals(Bank.lengthAt(srcFrames.toInt(), srcRate, 22050), f.frames)
        assertEquals(Bank.sampleBytes(f.frames, 0), f.bytes, "KB is the final size after resampling, not srcBytes")
        assertTrue(f.bytes < 200_000, "resampled to a lower rate is smaller than the source file")
        assertEquals(480, f.bpm, "2 bars in 1.0 s = 480 BPM")

        // Auto rate: use the build summary's chosen rate for the final size when the slot has no explicit rate.
        val autoSlot = newSlot.copy(rate = null)
        val autoFacts = BankDraftUi.slotFacts(autoSlot, chosenRate = 16000)
        assertEquals(16000, autoFacts.rateHz)
        assertEquals(1.0, autoFacts.seconds, 1e-9)
        assertEquals(16000, autoFacts.frames)
        assertEquals(Bank.sampleBytes(16000, 0), autoFacts.bytes)
        // Without a chosen rate the facts fall back to the source rate honestly.
        assertEquals(48000, BankDraftUi.slotFacts(autoSlot).rateHz)
    }

    private fun sowtAiff(bits: Int, value: Int): ByteArray {
        val bps = bits / 8
        val u = if (bits == 24) value * 256 else value * 65536
        val data = ByteArray(bps)
        for (k in 0 until bps) data[k] = ((u shr (8 * k)) and 255).toByte()
        val out = ByteArrayOutputStream()
        fun s(x: String) { out.write(x.toByteArray(Charsets.US_ASCII)) }
        fun u32(v: Int) { out.write((v shr 24) and 255); out.write((v shr 16) and 255); out.write((v shr 8) and 255); out.write(v and 255) }
        fun u16(v: Int) { out.write((v shr 8) and 255); out.write(v and 255) }
        fun chunk(id: String, body: ByteArray) { s(id); u32(body.size); out.write(body); if (body.size and 1 == 1) out.write(0) }
        s("FORM"); u32(4 + 31 + (8 + 8 + data.size)); s("AIFC")
        val comm = ByteArrayOutputStream()
        comm.write(0); comm.write(1); comm.write(0); comm.write(0); comm.write(0); comm.write(1) // 1 channel, 1 frame
        comm.write(0); comm.write(bits) // bits
        comm.write(byteArrayOf(0x40, 0x0B, 0xFA.toByte(), 0, 0, 0, 0, 0, 0, 0)) // 8000 Hz
        comm.write("sowt".toByteArray(Charsets.US_ASCII)); comm.write(0)
        chunk("COMM", comm.toByteArray())
        val ssnd = ByteArray(8 + data.size); data.copyInto(ssnd, 8)
        chunk("SSND", ssnd)
        return out.toByteArray()
    }

    @Test
    fun aifcSowt24And32BitDecodeExactValues() {
        for (bits in listOf(24, 32)) {
            val w = Bank.readWav(SampleFormats.aiffToWav(sowtAiff(bits, 8000)))
            assertEquals(1, w.x.size, "sowt $bits-bit frame count")
            assertEquals(8000.0 / 32768.0, w.x[0], 1e-4, "sowt $bits-bit 8000 → 8000")
            val neg = Bank.readWav(SampleFormats.aiffToWav(sowtAiff(bits, -8000)))
            assertEquals(-8000.0 / 32768.0, neg.x[0], 1e-4, "sowt $bits-bit -8000 → -8000")
        }
    }

    @Test
    fun slotFactsRawAfterResamplingFollowsResult() {
        val rawItem = Bank.BankItem(
            name = "lead", samples = IntArray(1000) { (8000 * sin(2 * PI * 330 * it / 22050)).roundToInt() },
            root = 60, bars = 2, rate = 22050,
        )
        val slot = BankDraftSlot(kind = BankDraftSlot.Kind.RAW, name = "lead", root = 60, bars = 2, raw = rawItem)
        val f0 = BankDraftUi.slotFacts(slot)
        assertEquals(22050, f0.rateHz)
        assertEquals(1000, f0.frames)
        val patched = slot.copy(rate = 11025)
        val f1 = BankDraftUi.slotFacts(patched)
        val len = Bank.resampledLength(1000, 22050, 11025)
        assertEquals(11025, f1.rateHz)
        assertEquals(len, f1.frames, "RAW facts use the resampled frame count at the patched rate")
        assertEquals(len / 11025.0, f1.seconds, 1e-9)
        assertEquals(Bank.sampleBytes(len, 0), f1.bytes)
        assertEquals(((2 * 4 * 60.0) / (len / 11025.0)).toInt(), f1.bpm)
    }

    @Test
    fun slotFactsForKeptReflectCurrentDraftPatchNotOriginal() = runBlocking {
        val baseItem = item("orig", frames = 22050) // 1.0 s at 22050 Hz, bars = 0
        val dev = FakeBankDevice(image = Bank.userBank(listOf(baseItem)))
        val (s, ed) = editor(dev)
        val loaded = s.withBankSession { ed.load() }
        val patched = s.withBankSession {
            ed.patchSlot(loaded, 0, name = "renamed", root = 65, bars = 2, rate = 16000, loop = intArrayOf(0, 1000))
        }
        val slot = patched.slots[0]
        assertEquals("renamed", slot.name)
        val f = BankDraftUi.slotFacts(slot)
        val resampledFrames = Bank.resampledLength(22050, 22050, 16000)
        assertEquals(16000, f.rateHz, "rate comes from the current draft slot")
        assertEquals(resampledFrames, f.frames, "KEPT quality change really resamples the audio (atRateKept), so frames follow the new rate")
        assertEquals(1.0, f.seconds, 1e-9, "seconds use the resampled frames at the patched rate, not the original 22050 frames")
        assertEquals(Bank.sampleBytes(resampledFrames, 0), f.bytes, "bytes follow the resampled frame count")
        assertEquals(((2 * 4 * 60.0) / f.seconds).toInt(), f.bpm, "BPM reflects the patched bars=2 and resampled duration")
        // Original (unpatched) facts differ, proving the draft values are used.
        val origFacts = BankDraftUi.slotFacts(loaded.slots[0])
        assertEquals(22050, origFacts.rateHz)
        assertEquals(1.0, origFacts.seconds, 1e-9)
        assertNull(origFacts.bpm, "bars=0 in the original -> no BPM")
    }

    @Test
    fun bankPlanStoreCapsPlansAndExpiresOldOnes() {
        var clock = 1_000_000L
        val store = BankPlanStore(maxPlans = 3, ttlMs = 1_000L, now = { clock })
        fun plan(id: String, created: Long) = BankSession.Plan(
            id = id, op = "draft", target = "x", image = ByteArray(1), chosenRate = 22050,
            count = 0, own = 0, factory = 0, dataLen = 0, freeBytes = 0, crc = 0L,
            entries = emptyList(), warnings = emptyList(), created = created,
        )
        // Max 3 plans: putting a 4th evicts the oldest by created.
        store.put(plan("p1", clock))
        store.put(plan("p2", clock + 1))
        store.put(plan("p3", clock + 2))
        store.put(plan("p4", clock + 3))
        assertEquals(3, store.size())
        assertNull(store.get("p1"), "oldest plan evicted")
        assertNotNull(store.get("p4"))
        // TTL: after 30 min (here 1 s) old plans are dropped on get.
        clock = 1_000_000L + 3 + 1_001L
        assertNull(store.get("p4"), "expired plan dropped on get")
        assertEquals(0, store.size())
        // Fresh plan after expiry is kept.
        store.put(plan("p5", clock))
        assertNotNull(store.get("p5"))
        // Defaults are documented constants.
        assertEquals(16, BankPlanStore.MAX_PLANS)
        assertEquals(30 * 60 * 1000L, BankPlanStore.TTL_MS)
    }
}