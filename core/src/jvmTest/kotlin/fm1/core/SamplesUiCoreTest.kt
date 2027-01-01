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
}