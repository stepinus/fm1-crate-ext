package fm1.core

import fm1.core.Bank.BankItem
import kotlinx.coroutines.runBlocking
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

/** Shared plan store lifecycle (bug: «банк с таким айди не найден или уже использован») + draft editor API. */
class SamplesDraftTest {
    private val tmpRoot: File by lazy {
        File("build/draft-test-inbox-" + UUID.randomUUID().toString().take(8)).also { it.mkdirs() }
    }

    private fun wavFile(name: String, rate: Int = 22050, frames: Int = 800, freq: Double = 440.0): File {
        val data = ByteArray(frames * 2)
        for (i in 0 until frames) {
            val v = (8000 * sin(2 * PI * freq * i / rate)).roundToInt().coerceIn(-32768, 32767)
            data[2 * i] = (v and 255).toByte(); data[2 * i + 1] = ((v shr 8) and 255).toByte()
        }
        val out = java.io.ByteArrayOutputStream()
        fun s(x: String) { out.write(x.toByteArray(Charsets.US_ASCII)) }
        fun u32(v: Int) { out.write(v and 255); out.write((v shr 8) and 255); out.write((v shr 16) and 255); out.write((v shr 24) and 255) }
        fun u16(v: Int) { out.write(v and 255); out.write((v shr 8) and 255) }
        s("RIFF"); u32(36 + data.size); s("WAVE"); s("fmt "); u32(16); u16(1); u16(1); u32(rate); u32(rate * 2); u16(2); u16(16)
        s("data"); u32(data.size); out.write(data)
        val f = File(tmpRoot, name); f.writeBytes(out.toByteArray()); return f
    }

    private fun silentWav(name: String, frames: Int, rate: Int = 22050) {
        val data = ByteArray(frames * 2)
        val out = java.io.ByteArrayOutputStream()
        fun s(x: String) { out.write(x.toByteArray(Charsets.US_ASCII)) }
        fun u32(v: Int) { out.write(v and 255); out.write((v shr 8) and 255); out.write((v shr 16) and 255); out.write((v shr 24) and 255) }
        fun u16(v: Int) { out.write(v and 255); out.write((v shr 8) and 255) }
        s("RIFF"); u32(36 + data.size); s("WAVE"); s("fmt "); u32(16); u16(1); u16(1); u32(rate); u32(rate * 2); u16(2); u16(16)
        s("data"); u32(data.size); out.write(data)
        File(tmpRoot, name).writeBytes(out.toByteArray())
    }

    private fun sampleItem(name: String, frames: Int = 800, rate: Int = 22050, flags: Int = 0): BankItem =
        Bank.BankItem(
            name = name, samples = IntArray(frames) { (8000 * sin(2 * PI * 330 * it / rate)).roundToInt() },
            root = 60, bars = 0, rate = rate, flags = flags,
        )

    private fun wtItem(name: String, adpcmLen: Int = 64): BankItem =
        Bank.BankItem(name = name, n = adpcmLen, root = 60, bars = 0, rate = Bank.WT_RATE, flags = Bank.E_WT, adpcm = ByteArray(adpcmLen) { (it * 7).toByte() })

    // ---------- (A) shared plan store + base guard ----------

    @Test
    fun planFromSession1CommitsInSession2ThroughSameStore() = runBlocking {
        val store = BankPlanStore()
        val dev = FakeBankDevice(image = Bank.userBank(listOf(sampleItem("base"))))
        wavFile("pa.wav"); wavFile("pb.wav")
        val s1 = BankSession(dev, tmpRoot, store)
        val plan = s1.withBankSession { s1.planAddPack(listOf("pa.wav", "pb.wav")) }
        assertEquals(1, store.size())
        assertTrue(store.contains(plan.planId))
        val s2 = BankSession(dev, tmpRoot, store)
        val out = s2.withBankSession { s2.commit(plan.planId, true) }
        assertTrue(out.contains("\"committed\":true"), out)
        assertTrue(out.contains("\"ok\":true"), out)
        assertEquals(0, store.size(), "plan is single-use and removed after successful write")
        assertEquals(3, Bank.keptOf(dev.image!!).size)
    }

    @Test
    fun assistantToolSetsCreatedPerTurnShareDefaultStore() = runBlocking {
        val dev = FakeBankDevice(image = Bank.userBank(listOf(sampleItem("base"))))
        wavFile("turn.wav")
        // Two separate AssistantToolSets == two separate assistant turns (each builds a fresh BankSession).
        val t1 = AssistantToolSet(dev, maxOps = 100, bankInbox = tmpRoot)
        val planJson = t1.bankPlanAdd.execute(Fm1BankPlanAddArgs(file = "turn.wav", name = "turn"))
        assertTrue(planJson.contains("\"planned\":true"), planJson)
        val id = Regex("\"plan_id\":\"([^\"]+)\"").find(planJson)!!.groupValues[1]
        val t2 = AssistantToolSet(dev, maxOps = 100, bankInbox = tmpRoot)
        val out = t2.bankCommit.execute(Fm1BankCommitArgs(planId = id, confirm = true))
        assertTrue(out.contains("\"committed\":true"), out)
        assertTrue(out.contains("\"ok\":true"), out)
        assertEquals(2, Bank.keptOf(dev.image!!).size)
    }

    @Test
    fun staleBaseRefusesCommitWithoutBeginAndKeepsBank() = runBlocking {
        val store = BankPlanStore()
        val dev = FakeBankDevice(image = Bank.userBank(listOf(sampleItem("base"))))
        wavFile("stale.wav")
        val s1 = BankSession(dev, tmpRoot, store)
        val plan = s1.withBankSession { s1.planAddPack(listOf("stale.wav")) }
        // Bank changed on the device (another plan committed / samples edited on FM-1).
        val changedImg = Bank.userBank(listOf(sampleItem("other"), sampleItem("more")))
        dev.image = changedImg
        val logBefore = dev.log.size
        val s2 = BankSession(dev, tmpRoot, store)
        val out = s2.withBankSession { s2.commit(plan.planId, true) }
        assertTrue(out.contains("\"committed\":false"), out)
        assertTrue(out.contains("банк на FM-1 изменился с момента построения плана — постройте план заново"), out)
        assertTrue(out.contains("\"stage\":\"stale\""), out)
        val after = dev.log.drop(logBefore).map { it.first }
        assertTrue(after.none { it in setOf(Bank.CMD_ERASE, Bank.CMD_BEGIN, Bank.CMD_WRITE, Bank.CMD_HDR, Bank.CMD_END) }, after.toString())
        assertContentEquals(changedImg, dev.image, "device bank untouched by stale commit")
        assertTrue(store.contains(plan.planId), "stale plan only removed after a successful write")
    }

    @Test
    fun failedCommitKeepsPlanForRetry() = runBlocking {
        val store = BankPlanStore()
        val dev = FakeBankDevice(image = Bank.userBank(listOf(sampleItem("base"))))
        dev.endRc = Bank.RC_CRC
        wavFile("retry.wav")
        val s1 = BankSession(dev, tmpRoot, store)
        val plan = s1.withBankSession { s1.planAddPack(listOf("retry.wav")) }
        val s2 = BankSession(dev, tmpRoot, store)
        val fail = s2.withBankSession { s2.commit(plan.planId, true) }
        assertTrue(fail.contains("\"committed\":false"), fail)
        assertTrue(fail.contains("rc 6"), fail)
        assertTrue(store.contains(plan.planId), "failed commit leaves the plan for retry")
        dev.endRc = null
        val s3 = BankSession(dev, tmpRoot, store)
        val ok = s3.withBankSession { s3.commit(plan.planId, true) }
        assertTrue(ok.contains("\"committed\":true"), ok)
        assertTrue(ok.contains("\"ok\":true"), ok)
        assertEquals(0, store.size())
        assertEquals(2, Bank.keptOf(dev.image!!).size)
    }

    @Test
    fun cancelFromAnotherSessionRemovesPlan() = runBlocking {
        val store = BankPlanStore()
        val dev = FakeBankDevice(image = Bank.userBank(listOf(sampleItem("base"))))
        wavFile("cancel.wav")
        val s1 = BankSession(dev, tmpRoot, store)
        val plan = s1.withBankSession { s1.planAddPack(listOf("cancel.wav")) }
        val s2 = BankSession(dev, tmpRoot, store)
        val ab = s2.abort(plan.planId)
        assertTrue(ab.contains("\"cleared_plans\":1"), ab)
        assertTrue(!store.contains(plan.planId))
        val out = s2.withBankSession { s2.commit(plan.planId, true) }
        assertTrue(out.contains("не найден или уже использован"), out)
        assertEquals(1, Bank.keptOf(dev.image!!).size, "cancel did not touch the device bank")
    }

    // ---------- (B/C) draft editor ----------

    private fun editor(dev: FakeBankDevice, store: BankPlanStore = BankPlanStore()) =
        BankSession(dev, tmpRoot, store).let { it to BankDraftEditor(it) }

    @Test
    fun unchangedDraftHasNoDiffAndRebuildsByteForByte() = runBlocking {
        val items = listOf(sampleItem("kick"), sampleItem("fac", flags = Bank.E_FACTORY), wtItem("wtbl"))
        val img = Bank.userBank(items)
        val dev = FakeBankDevice(image = img)
        val (s, ed) = editor(dev)
        val draft = s.withBankSession { ed.load() }
        assertEquals(3, draft.slots.size)
        assertEquals(2, draft.userCount, "kick + wavetable are own slots")
        assertEquals(1, draft.factoryCount)
        assertTrue(draft.slots.all { it.kind == BankDraftSlot.Kind.KEPT })
        val b = ed.buildCandidate(draft)
        assertTrue(!b.changed, "untouched draft is not changed")
        assertTrue(b.diff.isEmpty, b.diff.toString())
        assertNull(b.tooLong)
        assertEquals(img.size - Bank.BANK_HDR, b.dataBytes)
        assertEquals(Bank.freeBytes(img.size - Bank.BANK_HDR), b.freeBytes)
        assertContentEquals(img, b.image!!, "kept slots rebuild the bank byte-for-byte")
        // planning an unchanged draft is refused
        val err = assertFailsWith<Bank.BankError> { ed.planFromDraft(draft) }
        assertTrue(err.message!!.contains("нечего записывать"), err.message)
    }

    @Test
    fun append16To16Fills32AndPlanCommitsInOtherSession() = runBlocking {
        val store = BankPlanStore()
        val base = (0 until 16).map { sampleItem("a$it") }
        val dev = FakeBankDevice(image = Bank.userBank(base))
        val files = (0 until 16).map { wavFile("n%02d.wav".format(it), frames = 500, freq = 200.0 + it * 10).name }
        val (s1, ed) = editor(dev, store)
        val draft = s1.withBankSession { ed.load() }
        val edited = ed.addFiles(draft, files)
        assertEquals(32, edited.slots.size)
        assertEquals(32, edited.userCount)
        val b = ed.buildCandidate(edited)
        assertNull(b.tooLong, b.tooLong)
        assertTrue(b.changed)
        assertEquals(16, b.diff.added.size)
        assertEquals(32, b.items.size)
        assertEquals(32, b.userCount)
        assertEquals(0, b.factoryCount)
        val plan = s1.withBankSession { s1.planFromDraft(edited) }
        assertTrue(plan.changed)
        assertEquals(32, plan.userSamples)
        assertTrue(plan.json.contains("\"diff\"") && plan.json.contains("\"added\""), plan.json)
        val s2 = BankSession(dev, tmpRoot, store)
        val out = s2.withBankSession { s2.commit(plan.planId, true) }
        assertTrue(out.contains("\"ok\":true"), out)
        val items = Bank.keptOf(dev.image!!)
        assertEquals(32, items.size)
        assertEquals("n15", items[31].name)
    }

    @Test
    fun appendOver32OwnLimitIsRefusedWithClearMessage() = runBlocking {
        val dev = FakeBankDevice(image = Bank.userBank((0 until 32).map { sampleItem("u$it", frames = 64) }))
        wavFile("extra.wav", frames = 64)
        val (s, ed) = editor(dev)
        val draft = s.withBankSession { ed.load() }
        assertEquals(32, draft.userCount)
        val err = assertFailsWith<Bank.BankError> { ed.addFiles(draft, List(16) { "extra.wav" }) }
        val msg = err.message!!
        assertTrue(msg.contains("лимит") && msg.contains("32") && msg.contains("своих"), msg)
    }

    @Test
    fun removeThenMoveRenumbersAndBuildsInOrder() = runBlocking {
        val base = listOf("a", "b", "c", "d").map { sampleItem(it, frames = 400) }
        val dev = FakeBankDevice(image = Bank.userBank(base))
        val (s, ed) = editor(dev)
        val draft = s.withBankSession { ed.load() }
        val afterRemove = ed.removeSlot(draft, 1)
        assertEquals(listOf("a", "c", "d"), afterRemove.slots.map { it.name })
        val moved = ed.moveSlot(afterRemove, 0, 2)
        assertEquals(listOf("c", "d", "a"), moved.slots.map { it.name })
        val b = ed.buildCandidate(moved)
        assertTrue(b.changed)
        assertEquals(listOf("c", "d", "a"), b.items.map { it.name })
        assertEquals(listOf("c", "d", "a"), Bank.keptOf(b.image!!).map { it.name })
        val diff = b.diff
        assertEquals(listOf(DraftRemoved(1, "b", false)), diff.removed)
        assertTrue(DraftMoved(2, 0, "c", false) in diff.moved, diff.moved.toString())
        assertTrue(DraftMoved(3, 1, "d", false) in diff.moved, diff.moved.toString())
        assertTrue(DraftMoved(0, 2, "a", false) in diff.moved, diff.moved.toString())
        assertTrue(diff.reordered)
        val plan = s.planFromDraft(moved)
        assertTrue(plan.warnings.any { it.contains("перенумеровываются") }, plan.warnings.toString())
        assertTrue(plan.warnings.any { it.contains("пересобирает банк целиком") }, plan.warnings.toString())
        assertTrue(plan.json.contains("\"moved\"") && plan.json.contains("\"removed\""), plan.json)
        val other = BankSession(dev, tmpRoot, s.store)
        val out = other.planFromDraftNoopCommit(plan.planId)
        assertTrue(out.contains("\"ok\":true"), out)
        assertEquals(listOf("c", "d", "a"), Bank.keptOf(dev.image!!).map { it.name })
    }

    /** Commits a plan via a fresh BankSession to prove the shared store works for draft plans too. */
    private suspend fun BankSession.planFromDraftNoopCommit(planId: String): String = withBankSession { commit(planId, true) }

    @Test
    fun patchNameRootBarsChangesOnlyHeader() = runBlocking {
        val base = listOf(sampleItem("one", frames = 600), sampleItem("two", frames = 600))
        val img = Bank.userBank(base)
        val dev = FakeBankDevice(image = img)
        val (s, ed) = editor(dev)
        val draft = s.withBankSession { ed.load() }
        val patched = ed.patchSlot(draft, 0, name = "Lead", root = 48, bars = 2)
        val b = ed.buildCandidate(patched)
        assertTrue(b.changed)
        assertEquals(1, b.diff.changed.size)
        assertEquals(listOf("name", "root", "bars"), b.diff.changed[0].fields)
        assertEquals("lead", b.items[0].name)
        assertEquals(48, b.items[0].root)
        assertEquals(2, b.items[0].bars)
        assertContentEquals(base[0].adpcmBytesEncoded(), b.items[0].adpcm, "audio of kept slot preserved")
        assertEquals(img.size, b.image!!.size)
        assertContentEquals(
            img.copyOfRange(Bank.BANK_HDR, img.size),
            b.image!!.copyOfRange(Bank.BANK_HDR, b.image!!.size),
            "only header changed, data region identical",
        )
        // loop patch: header-only too
        val looped = ed.patchSlot(patched, 1, loop = intArrayOf(100, 500))
        val b2 = ed.buildCandidate(looped)
        assertEquals(listOf("loop"), b2.diff.changed.single { it.index == 1 }.fields)
        assertContentEquals(intArrayOf(100, 500), b2.items[1].loop)
        assertContentEquals(
            img.copyOfRange(Bank.BANK_HDR, img.size),
            b2.image!!.copyOfRange(Bank.BANK_HDR, b2.image!!.size),
        )
        // plan + commit via other BankSession
        val plan = s.withBankSession { s.planFromDraft(patched) }
        val other = BankSession(dev, tmpRoot, s.store)
        val out = other.withBankSession { other.commit(plan.planId, true) }
        assertTrue(out.contains("\"ok\":true"), out)
        val items = Bank.keptOf(dev.image!!)
        assertEquals("lead", items[0].name)
        assertEquals(48, items[0].root)
        assertEquals(2, items[0].bars)
    }

    private fun BankItem.adpcmBytesEncoded(): ByteArray = Bank.imaEncode(samples!!).adpcm

    @Test
    fun replaceSlotChangesAudioAndCommits() = runBlocking {
        val base = listOf(sampleItem("old", frames = 800))
        val img = Bank.userBank(base)
        val dev = FakeBankDevice(image = img)
        wavFile("new.wav", frames = 600, freq = 880.0)
        val (s, ed) = editor(dev)
        val draft = s.withBankSession { ed.load() }
        val replaced = ed.replaceSlot(draft, 0, "new.wav", name = "new", root = 60)
        assertEquals(BankDraftSlot.Kind.NEW, replaced.slots[0].kind)
        val b = ed.buildCandidate(replaced)
        assertTrue(b.changed)
        assertEquals(1, b.diff.replaced.size)
        assertEquals("old", b.diff.replaced[0].oldName)
        assertEquals("new", b.diff.replaced[0].newName)
        assertEquals(600, b.items[0].n)
        val plan = s.withBankSession { s.planFromDraft(replaced) }
        val other2 = BankSession(dev, tmpRoot, s.store)
        val out = other2.withBankSession { other2.commit(plan.planId, true) }
        assertTrue(out.contains("\"ok\":true"), out)
        val items = Bank.keptOf(dev.image!!)
        assertEquals("new", items[0].name)
        assertEquals(600, items[0].n)
        assertEquals(false, dev.image!!.contentEquals(img), "audio data changed")
    }

    @Test
    fun factoryAndWavetableSlotsAreProtected() = runBlocking {
        val base = listOf(
            sampleItem("fac pad", flags = Bank.E_FACTORY),
            sampleItem("user"),
            wtItem("wt"),
        )
        val dev = FakeBankDevice(image = Bank.userBank(base))
        wavFile("r.wav", frames = 400)
        val (s, ed) = editor(dev)
        val draft = s.withBankSession { ed.load() }
        assertEquals(1, draft.factoryCount)
        assertEquals(2, draft.userCount, "user + wavetable are own slots")
        // factory replacement refused unless explicitly allowed
        val refused = assertFailsWith<Bank.BankError> { ed.replaceSlot(draft, 0, "r.wav") }
        assertTrue(refused.message!!.contains("factory-слот") && refused.message!!.contains("allowFactoryReplace"), refused.message)
        // wavetable replacement always refused
        val wtErr = assertFailsWith<Bank.BankError> { ed.replaceSlot(draft, 2, "r.wav") }
        assertTrue(wtErr.message!!.contains("wavetable"), wtErr.message)
        // wavetable patch only allows rename
        val wtPatchErr = assertFailsWith<Bank.BankError> { ed.patchSlot(draft, 2, root = 40) }
        assertTrue(wtPatchErr.message!!.contains("wavetable"), wtPatchErr.message)
        val renamed = ed.patchSlot(draft, 2, name = "wavet")
        assertEquals("wavet", renamed.slots[2].name)
        // explicit factory replacement works, becomes an own slot, with warning in plan
        val ok = ed.replaceSlot(draft, 0, "r.wav", name = "mine", allowFactoryReplace = true)
        assertEquals(0, ok.slots[0].flags)
        assertEquals(3, ok.userCount)
        assertEquals(0, ok.factoryCount)
        val b = ed.buildCandidate(ok)
        assertTrue(b.diff.replaced.any { it.wasFactory && it.oldName == "fac pad" })
        val plan = s.planFromDraft(ok)
        assertTrue(plan.warnings.any { it.contains("factory-слот 'fac pad' заменён") }, plan.warnings.toString())
        // untouched factory/wt remain KEPT and byte-preserved when only a user slot is edited
        val patched = ed.patchSlot(draft, 1, name = "mine2")
        val b2 = ed.buildCandidate(patched)
        assertTrue(b2.items[0].flags and Bank.E_FACTORY != 0)
        assertTrue(b2.items[2].flags and Bank.E_WT != 0)
        assertContentEquals(base[0].adpcmBytesEncoded(), b2.items[0].adpcm)
        assertContentEquals(wtItem("wt").adpcm, b2.items[2].adpcm)
    }

    @Test
    fun patchNewSlotMetadata() = runBlocking {
        val dev = FakeBankDevice(image = Bank.userBank(listOf(sampleItem("base"))))
        wavFile("pad.wav", frames = 400)
        val (s, ed) = editor(dev)
        val draft = s.withBankSession { ed.load() }
        val added = ed.addFiles(draft, listOf("pad.wav"))
        val patched = ed.patchSlot(added, 1, name = "Pad C2", root = 36, bars = 4)
        val b = ed.buildCandidate(patched)
        assertTrue(b.changed)
        assertEquals("pad c2", b.items[1].name)
        assertEquals(36, b.items[1].root)
        assertEquals(4, b.items[1].bars)
        assertEquals(400, b.items[1].n)
        assertEquals(1, b.diff.added.size)
        assertEquals(1, b.diff.added[0].index)
    }

    @Test
    fun buildCandidateReportsTooLongHonestly() = runBlocking {
        val dev = FakeBankDevice(image = Bank.userBank(listOf(sampleItem("base", frames = 64))))
        silentWav("huge2.wav", frames = 800_000)
        val (s, ed) = editor(dev)
        val draft = s.withBankSession { ed.load() }
        val added = ed.addFiles(draft, listOf("huge2.wav"))
        val b = ed.buildCandidate(added)
        assertTrue(b.changed)
        assertNotNull(b.tooLong, "too long is reported, not thrown")
        assertTrue(b.tooLong!!.contains("too long") || b.tooLong!!.contains("KB"), b.tooLong)
        assertTrue(b.dataBytes > Bank.BANK_MAX_DATA, "${b.dataBytes}")
        assertEquals(0, b.freeBytes)
        assertNull(b.image)
        val err = assertFailsWith<Bank.BankError> { ed.planFromDraft(added) }
        assertTrue(err.message!!.contains("too long") || err.message!!.contains("KB"), err.message)
    }

    @Test
    fun newSlotAutoRoot53OnlyWhenRootNotExplicitAndBarsZeroRestores() = runBlocking {
        wavFile("loopx.wav")
        val dev = FakeBankDevice(image = Bank.userBank(listOf(sampleItem("base"))))
        val (s, ed) = editor(dev)
        val d0 = s.withBankSession { ed.load() }
        val d1 = ed.addFiles(d0, listOf("loopx.wav"))
        val nameRoot = Bank.noteFromName(d1.slots[1].name)
        assertEquals(nameRoot, d1.slots[1].root)
        val d2 = ed.patchSlot(d1, 1, bars = 2)
        assertEquals(53, d2.slots[1].root, "NEW slot with bars>0 and no explicit root → 53")
        val d3 = ed.patchSlot(d2, 1, bars = 0)
        assertEquals(nameRoot, d3.slots[1].root, "bars back to 0 restores name-derived root")
        val d4 = ed.patchSlot(d2, 1, root = 36, bars = 2)
        assertEquals(36, d4.slots[1].root)
        val d5 = ed.patchSlot(d4, 1, bars = 0)
        assertEquals(36, d5.slots[1].root, "explicit root survives bars→0")
        // KEPT root is never auto-changed by bars.
        val dk = ed.patchSlot(d0, 0, bars = 2)
        assertEquals(60, dk.slots[0].root)
    }

    @Test
    fun batchAddFittingAddsWhatFitsAndReportsPerFileErrors() = runBlocking {
        wavFile("fitA.wav", frames = 400)
        wavFile("fitB.wav", frames = 400)
        val many = List(Bank.BANK_N - 1) { sampleItem("s$it", frames = 300) }
        val dev = FakeBankDevice(image = Bank.userBank(many))
        val (s, ed) = editor(dev)
        val d0 = s.withBankSession { ed.load() }
        val res = ed.addFilesFitting(d0, listOf("missing.wav", "fitA.wav", "fitB.wav"))
        assertEquals(listOf("fitA.wav"), res.added, "one free slot → first valid file fits")
        assertEquals(2, res.errors.size, "missing + overflow are reported per file")
        assertTrue(res.errors.any { it.contains("missing.wav") }, res.errors.toString())
        assertTrue(res.errors.any { it.contains("fitB.wav") && it.contains("лимит слотов") }, res.errors.toString())
        assertEquals(Bank.BANK_N, res.draft.userCount)
    }

    @Test
    fun planFromDraftRefusesWhenBankChangedSinceLoad() = runBlocking {
        val base = listOf(sampleItem("one", frames = 400))
        val dev = FakeBankDevice(image = Bank.userBank(base))
        val (s, ed) = editor(dev)
        val draft = s.withBankSession { ed.load() }
        val patched = ed.patchSlot(draft, 0, name = "two")
        // bank changed on device after draft was loaded
        dev.image = Bank.userBank(listOf(sampleItem("one", frames = 400), sampleItem("intruder", frames = 400)))
        val err = assertFailsWith<Bank.BankError> { s.withBankSession { s.planFromDraft(patched) } }
        assertTrue(err.message!!.contains("изменился с момента загрузки драфта"), err.message)
        // and a plan built before the change is refused at commit time without starting BEGIN
        val dev2 = FakeBankDevice(image = Bank.userBank(base))
        val (s2, ed2) = editor(dev2)
        val d2 = s2.withBankSession { ed2.load() }
        val p = s2.withBankSession { s2.planFromDraft(ed2.patchSlot(d2, 0, name = "two")) }
        dev2.image = Bank.userBank(listOf(sampleItem("one", frames = 400), sampleItem("intruder", frames = 400)))
        val logBefore = dev2.log.size
        val other3 = BankSession(dev2, tmpRoot, s2.store)
        val out = other3.withBankSession { other3.commit(p.planId, true) }
        assertTrue(out.contains("изменился с момента построения плана"), out)
        assertTrue(dev2.log.drop(logBefore).none { it.first in setOf(Bank.CMD_BEGIN, Bank.CMD_WRITE, Bank.CMD_ERASE) })
    }
}