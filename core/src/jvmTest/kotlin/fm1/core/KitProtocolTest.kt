package fm1.core

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Golden tests for «Make a kit»: official kitdata.json parsing, 343-byte KitImage parse/encode against
 * app/web/samples/kit.js, pack7/format framing vs presets.js, KIT_NAMES/KIT_GET/KIT_PUT over a fake
 * device, the nfact=17 + own-index sample mapping and the «commit bank first, then KIT_PUT» order.
 */
class KitProtocolTest {

    private val json: String by lazy {
        val s = javaClass.classLoader.getResourceAsStream("samples/kitdata.json")
            ?: error("samples/kitdata.json missing from jvmTest resources (app/src/main/assets)")
        s.use { it.readBytes().toString(Charsets.UTF_8) }
    }
    private val layout: KitLayout by lazy { KitLayout.parse(json) }

    private fun slot(name: String, flags: Int = 0, kind: BankDraftSlot.Kind = BankDraftSlot.Kind.RAW): BankDraftSlot =
        BankDraftSlot(kind = kind, name = name, flags = flags, raw = Bank.BankItem(name = name, samples = intArrayOf(1, 2, 3), rate = 22050, flags = flags))

    @Test fun kitdataJsonParsesOfficialLayout() {
        assertEquals(14123, json.toByteArray(Charsets.UTF_8).size, "official kitdata.json size")
        assertEquals(21, layout.format)
        assertEquals(343, layout.kitLen)
        assertEquals(12, layout.nameLen)
        assertEquals(51, layout.keysAt)
        assertEquals(20, layout.dpN)
        assertEquals(271, layout.xAt)
        assertEquals(4, layout.dpxN)
        assertEquals(KitDp(0, 1, 5, 6, 7, 8, 11), layout.dp)
        assertEquals(10, layout.sampleModel)
        assertEquals(17, layout.nfact)
        assertEquals(32, layout.nuser)
        assertEquals(listOf("kick", "snare", "hat", "open", "clap", "ltom", "htom", "conga", "shaker", "string", "fm"), layout.keys)
        assertEquals(11, layout.keyCount)
        assertEquals(30, layout.models.size)
        assertEquals("kick", layout.models[0].name)
        assertEquals(listOf(82, 42, 64, 64), layout.models[0].def)
        assertEquals("sample", layout.models[10].name)
        assertEquals("909 crash", layout.models.last().name)
        assertEquals(
            listOf("kick", "snare", "hat", "clap", "sweep", "piano", "upright", "strings", "brass", "flute", "orch hit", "vinyl", "classic", "heat", "choke", "ecstasy", "bowl"),
            layout.samples,
        )
        assertEquals(
            listOf("Loom", "Nylon", "Elastane", "Wire", "Burlap", "Sequin", "Frayed", "Denim", "Linen", "Velvet", "Twill"),
            layout.kits.map { it.name },
        )
        assertTrue(layout.kits.all { it.img.size == 343 })
        // layout consistency: keys block ends where the x block starts, and the whole image is covered.
        assertEquals(layout.xAt, layout.keysAt + layout.keyCount * layout.dpN)
        assertEquals(layout.kitLen, layout.xAt + layout.keyCount * layout.dpxN + 28)
    }

    @Test fun factoryKitsRoundTripByteForByte() {
        for (kit in layout.kits) {
            val img = KitImage.parse(kit.img, layout)
            assertNotNull(img, "factory kit ${kit.name} parses")
            assertContentEquals(kit.img, img.toBytes(), "${kit.name}: encode(parse(bytes)) == bytes")
            assertEquals(kit.name, img.name)
            assertEquals(343, img.size)
            assertNull(img.putError(), "${kit.name} is a valid drum kit")
            // keyOf reads the same values as kit.js: model at keys_at+k*dp_n+dp.model, knobs at dp.k1..+3, x at x_at+k*dpx_n.
            for (k in 0 until layout.keyCount) {
                val key = img.keyOf(k)
                val at = layout.keysAt + k * layout.dpN
                assertEquals(kit.img[at + layout.dp.model].toInt() and 0xFF, key.model)
                assertEquals((0 until 4).map { kit.img[at + layout.dp.k1 + it].toInt() and 0xFF }, key.k)
                assertEquals((0 until layout.dpxN).map { kit.img[layout.xAt + k * layout.dpxN + it].toInt() and 0xFF }, key.x)
            }
            // header: name_len=12 bytes then the engine byte at name_len+0 is EG_DRUMLINE (8).
            assertEquals(8, kit.img[12].toInt() and 0xFF, "${kit.name}: engine EG_DRUMLINE")
            // parse returns null for a wrong length, of throws.
            assertNull(KitImage.parse(kit.img.copyOf(342), layout))
            assertFailsWith<IllegalArgumentException> { KitImage.of(kit.img.copyOf(344), layout) }
        }
    }

    @Test fun setModelSetSampleSetNameMatchKitJs() {
        val base = layout.kits[0].img // Loom
        val img = KitImage.of(base, layout)
        val model = 5 // tambourine in kitdata.json
        val md = layout.models[model]
        val m = img.withKeyModel(0, model)
        val at = layout.keysAt
        val x = layout.xAt
        assertEquals(model, m.keyOf(0).model)
        assertEquals(md.def, m.keyOf(0).k)
        assertEquals(md.def2, m.keyOf(0).x)
        assertEquals(127, m.toBytes()[at + layout.dp.decay].toInt() and 0xFF, "decay is reset to 127 by setModel")
        // all other keys untouched
        for (k in 1 until layout.keyCount) assertEquals(img.keyOf(k), m.keyOf(k))
        assertEquals(base.size, m.size)

        // setSample = setModel(sample_model) then the sample knob (K1) = s
        val s = img.withKeySample(3, 21)
        val at3 = layout.keysAt + 3 * layout.dpN
        assertEquals(layout.sampleModel, s.keyOf(3).model)
        assertEquals(21, s.keyOf(3).k[0])
        assertEquals(layout.models[layout.sampleModel].def.drop(1), s.keyOf(3).k.drop(1))
        assertEquals(127, s.toBytes()[at3 + layout.dp.decay].toInt() and 0xFF)
        // withKeySampleNumber only moves the sample knob (kitImage for unchanged user keys)
        val moved = s.withKeySampleNumber(3, 17)
        assertEquals(17, moved.keyOf(3).k[0])
        assertEquals(s.keyOf(3).k.drop(1), moved.keyOf(3).k.drop(1))
        assertEquals(s.keyOf(3).x, moved.keyOf(3).x)
        assertEquals(s.keyOf(3).model, moved.keyOf(3).model)

        // setName: printable ASCII only, at most name_len-1=11 chars, zero-padded to 12 bytes; kitNameOf trims.
        val named = img.withName("  AéB\u0001C1234567890")
        val n = named.toBytes()
        assertEquals("  ABC123456".map { it.code }, (0 until 11).map { n[it].toInt() and 0xFF })
        assertEquals(0, n[11].toInt() and 0xFF)
        assertEquals("ABC123456", named.name)
        assertEquals(img.keyOf(0), named.keyOf(0), "setName only touches the name header")
        // empty name is refused by putError; a wrong engine byte too.
        val unnamed = img.withName("Привет")
        assertEquals("", unnamed.name)
        assertNotNull(unnamed.putError())
        assertNotNull(img.withRaw(12, 7).putError())
        // json-level name fields for the first factory kit ("Loom": [76,111,111,109,0..])
        assertEquals(listOf(76, 111, 111, 109), (0 until 4).map { base[it].toInt() and 0xFF })
    }

    @Test fun pack7AndFormatFramingMatchPresetsJs() {
        // packBytes in presets.js: a byte of eighth bits, then up to seven low 7-bit bytes.
        val raw = byteArrayOf(0x80.toByte(), 0x01, 0xFF.toByte(), 0x00, 0x7F)
        assertContentEquals(intArrayOf(0b101, 0x00, 0x01, 0x7F, 0x00, 0x7F), Bank.pack7(raw))
        assertContentEquals(raw, Bank.unpack7(Bank.pack7(raw)))
        // kit image: 343 = 49 × 7 bytes, all values ≤ 127 (kit images are 7-bit fields) → 49 zero mask bytes + 343.
        val img = layout.kits[0].img
        val packed = Bank.pack7(img)
        assertEquals(392, packed.size)
        for (g in 0 until 49) {
            assertEquals(0, packed[g * 8], "group $g high-bits mask")
            for (j in 0 until 7) assertEquals(img[g * 7 + j].toInt() and 0x7F, packed[g * 8 + 1 + j])
        }
        assertContentEquals(img, Bank.unpack7(packed))
        // format 21 fits in two 7-bit bytes: [21, 0]
        assertEquals(21 and 0x7F, layout.format and 0x7F)
        assertEquals(0, (layout.format shr 7) and 0x7F)
    }

    @Test fun kitNamesGetPutRoundTripOverFakeDevice() = runBlocking {
        val dev = FakeBankDevice()
        val client = KitClient(dev, layout)
        // KIT_NAMES: 8 empty user kit slots (K1..K8)
        assertEquals(List(8) { "" }, client.kitNames())
        assertEquals(Bank.CMD_KIT_NAMES, dev.log.last().first)
        assertEquals(0, dev.log.last().second.size)
        // empty slot → KIT_GET rc=1 → null
        assertNull(client.kitGet(0))
        assertNull(client.kitGet(7))
        // KIT_PUT Loom into slot 2: args = [slot, 21, 0, packed 392] (395 bytes), rc 0
        val loom = KitImage.of(layout.kits[0].img, layout)
        assertEquals(0, client.kitPut(2, loom))
        val putReq = dev.log.last()
        assertEquals(Bank.CMD_KIT_PUT, putReq.first)
        assertEquals(395, putReq.second.size)
        assertEquals(2, putReq.second[0])
        assertEquals(21, putReq.second[1])
        assertEquals(0, putReq.second[2])
        assertContentEquals(Bank.pack7(loom.toBytes()), putReq.second.drop(3).toIntArray())
        assertEquals(listOf(2 to 21), dev.kitPutLog)
        val putTimeout = dev.requestTimeouts.last()
        assertEquals(2000L, dev.requestTimeouts.first(), "KIT_NAMES timeout 2000 ms")
        assertEquals(3000L, dev.requestTimeouts[1], "KIT_GET timeout 3000 ms")
        assertEquals(5000L, putTimeout, "KIT_PUT timeout 5000 ms")
        // read back through KIT_GET: same 343 bytes, name, keys; names now carry "Loom" in slot 2
        val back = client.kitGet(2)
        assertNotNull(back)
        assertContentEquals(loom.toBytes(), back.toBytes())
        assertEquals("Loom", back.name)
        assertEquals("Loom", client.kitNames()[2])
        assertEquals("", client.kitNames()[3])
        // every request ran inside a bank session, paired begin/end
        assertEquals(0, dev.requestWithoutSession)
        assertEquals(dev.sessionBegins, dev.sessionEnds)
        assertEquals(1, dev.maxSessionDepth)
    }

    @Test fun kitGetRejectsEmptyOldFormatAndBadImage() = runBlocking {
        val dev = FakeBankDevice()
        val client = KitClient(dev, layout)
        val loom = layout.kits[0].img
        // old format (< 18): the FM-1 converts it itself, the page does not edit it → null
        dev.kitImages[0] = loom
        dev.kitGetFormat = 17
        assertNull(client.kitGet(0))
        // future format (> layout.format) → null
        dev.kitGetFormat = 22
        assertNull(client.kitGet(0))
        // official format → image
        dev.kitGetFormat = 21
        assertNotNull(client.kitGet(0))
        // empty name in the image → null (getKit: img[0] must be non-zero)
        dev.kitImages[1] = loom.copyOf().also { it[0] = 0 }
        assertNull(client.kitGet(1))
        // malformed length (not 343 bytes) → null
        dev.kitImages[2] = loom.copyOf(300)
        assertNull(client.kitGet(2))
    }

    @Test fun kitPutRcAndRetriesMatchPresetsJs() = runBlocking {
        val dev = FakeBankDevice()
        val client = KitClient(dev, layout)
        val loom = KitImage.of(layout.kits[0].img, layout)
        // LOOM-8's rc passes through: 5 not a sound or kit, 1 size/slot, 3 write, 9 newer format.
        for (rc in listOf(1, 3, 5, 9)) {
            dev.kitPutRc = rc
            assertEquals(rc, client.kitPut(0, loom), "rc $rc arrives unchanged")
            assertEquals("", client.kitNames()[0], "rc $rc does not save")
        }
        dev.kitPutRc = null
        assertTrue(kitRcText(5).contains("not a sound or kit"))
        assertEquals("saved", kitRcText(0))
        // KIT_GET retries twice on timeout and succeeds on the third try (link.retry tries=3)
        dev.kitImages[0] = loom.toBytes()
        dev.kitTimeoutsLeft = 2
        assertNotNull(client.kitGet(0))
        // KIT_NAMES too
        dev.kitTimeoutsLeft = 2
        assertEquals(8, client.kitNames().size)
        // three timeouts in a row surface as an error
        dev.kitTimeoutsLeft = 3
        assertFailsWith<BankProtocolError> { client.kitGet(0) }
        // KIT_PUT is a single 5000 ms request (no retry): one timeout fails at once
        dev.kitPutRc = 0
        dev.kitTimeoutsLeft = 1
        val before = dev.log.size
        assertFailsWith<BankProtocolError> { client.kitPut(0, loom) }
        assertEquals(1, dev.log.size - before, "KIT_PUT is not retried")
    }

    @Test fun sampleMappingIsNfactPlusOwnIndexWithoutWavetables() {
        val dev = FakeBankDevice()
        val slots = listOf(
            slot("fac", flags = Bank.E_FACTORY),
            slot("a"),
            slot("wt", flags = Bank.E_WT),
            slot("b"),
            slot("c"),
        )
        // user samples count from nfact=17 in the list's order; factory and wavetables are left out.
        assertEquals(-1, KitMaker.sampleNumber(layout, slots, 0))
        assertEquals(17, KitMaker.sampleNumber(layout, slots, 1))
        assertEquals(-1, KitMaker.sampleNumber(layout, slots, 2))
        assertEquals(18, KitMaker.sampleNumber(layout, slots, 3))
        assertEquals(19, KitMaker.sampleNumber(layout, slots, 4))
        assertEquals(listOf(1 to 17, 3 to 18, 4 to 19), KitMaker.ownSampleChoices(layout, slots))
        // factory rows 0..11 (12 factory set), 12..15 (4 breaks), 16 (bowl) are the fixed names from kitdata.samples
        assertEquals(12, layout.samples.indexOf("classic"))
        assertEquals(15, layout.samples.indexOf("ecstasy"))
        assertEquals(16, layout.samples.indexOf("bowl"))
        assertEquals(11, layout.samples.indexOf("vinyl"))
        assertEquals(17, layout.samples.size)

        // keysFrom: model key → MODEL, s<nfact → FACTORY, s>=nfact → USER slot identity or LOST.
        val base = KitImage.of(layout.kits[0].img, layout)
            .withKeyModel(0, 4)
            .withKeySample(1, 12)   // classic (breaks row 12)
            .withKeySample(2, 17)   // a
            .withKeySample(4, 18)   // b
            .withKeySample(5, 23)   // beyond the list → lost
        val keys = KitMaker.keysFrom(layout, base, slots)
        assertEquals(KitKeyChoice.model(4), keys[0])
        assertEquals(KitKeyChoice.factory(12), keys[1])
        assertEquals(KitKeyChoice.Kind.USER, keys[2].kind)
        assertEquals(slots[1].identity, keys[2].slotId)
        assertEquals(KitKeyChoice.Kind.USER, keys[4].kind)
        assertEquals(slots[3].identity, keys[4].slotId)
        assertEquals(KitKeyChoice.lost(23), keys[5])
        // factory slots / wavetables are never picked as user samples (they have no USER key)
        assertTrue(keys.none { it.kind == KitKeyChoice.Kind.USER && (it.slotId == slots[0].identity || it.slotId == slots[2].identity) })
        // the dev is only here to keep FakeBankDevice compiled in this test source set? (not used for mapping)
        assertEquals("LOOM-8 0.20.1", dev.bankName)
    }

    @Test fun kitImageBuildsChangedKeysAndRenumbersUnchangedUserKeys() {
        val slots1 = listOf(slot("fac", flags = Bank.E_FACTORY), slot("a"), slot("b"))
        val base = KitImage.of(layout.kits[0].img, layout)
        // Base: key0 model kick (unchanged), key1 user a, key2 user b.
        val start = base.withKeySample(1, 17).withKeySample(2, 18)
        val keys = KitMaker.keysFrom(layout, start, slots1)
        assertEquals(slots1[1].identity, keys[1].slotId)
        // Reorder the draft: b moves before a (like the page's move ▲), factory slot removed.
        val moved = listOf(slots1[2], slots1[1])
        // key0 changed → model 6 (string); key1 (a) is now at user position 1 (17+1=18); key2 (b) unchanged, 17.
        val editedKeys = keys.toMutableList().also { it[0] = KitKeyChoice.model(6) }
        val built = KitMaker.kitImage(
            layout, start, "  Myé Kit 1234567 ",
            editedKeys,
            changed = setOf(0),
            slots = moved,
        )
        assertEquals("My Kit 12", built.name) // cleaned to 11 printable ASCII, trimmed in kitNameOf
        assertEquals(6, built.keyOf(0).model)
        assertEquals(layout.models[6].def, built.keyOf(0).k)
        assertEquals(layout.sampleModel, built.keyOf(1).model)
        assertEquals(18, built.keyOf(1).k[0], "a moved to own index 1 → nfact 17 + 1")
        assertEquals(17, built.keyOf(2).k[0], "b moved to own index 0 → nfact 17")
        assertNull(built.putError())

        // A changed KEY on a user sample becomes setSample(k, s) at its current position.
        val changedUser = KitMaker.kitImage(layout, start, "Kit", keys, changed = setOf(2), slots = moved)
        assertEquals(layout.sampleModel, changedUser.keyOf(2).model)
        assertEquals(17, changedUser.keyOf(2).k[0])
        assertEquals(127, changedUser.toBytes()[layout.keysAt + 2 * layout.dpN + layout.dp.decay].toInt() and 0xFF)
        // unchanged factory key stays as it was; changed factory key writes its number
        val slots3 = listOf(slot("a"))
        val fKeys = keys.toMutableList().also { it[1] = KitKeyChoice.factory(12) }
        val fChanged = KitMaker.kitImage(layout, start, "Kit", fKeys, changed = setOf(1), slots = moved)
        assertEquals(layout.sampleModel, fChanged.keyOf(1).model)
        assertEquals(12, fChanged.keyOf(1).k[0])
        // LOST key is refused before sending; user sample removed from the bank too.
        assertFailsWith<KitError> {
            KitMaker.kitImage(layout, start, "Kit", keys, emptySet(), listOf(slots3[0]))
        }
        assertFailsWith<KitError> {
            KitMaker.kitImage(layout, start, "Kit", keys.toMutableList().also { it[0] = KitKeyChoice.lost(21) }, emptySet(), moved)
        }
        // wrong key count is refused
        assertFailsWith<KitError> { KitMaker.kitImage(layout, start, "Kit", keys.take(10), emptySet(), moved) }
        // the values for keys 3..10 are untouched by the build
        for (k in 3 until layout.keyCount) assertEquals(start.keyOf(k), built.keyOf(k))
    }

    @Test fun saveCommitBankFirstThenKitPutReadbackAndRenumbers() = runBlocking {
        val dev = FakeBankDevice()
        val client = KitClient(dev, layout)
        val events = ArrayList<String>()
        // Draft with the factory set apart and a user sample "a"; base kit has key1 on user "a" (17).
        val fac = slot("kick", flags = Bank.E_FACTORY)
        val a = slot("a")
        val startSlots = listOf(fac, a)
        val baseKit = KitImage.of(layout.kits[0].img, layout)
            .withKeyModel(0, 2)
            .withKeySample(1, 17)
        val keys = KitMaker.keysFrom(layout, baseKit, startSlots)
        assertEquals(a.identity, keys[1].slotId)
        var slotsAtPut: List<BankDraftSlot> = emptyList()
        val saver = KitSaver(
            layout = layout,
            commitBank = { events.add("bank"); dev.kitNames[0] = "Loom" },
            put = { slot, img -> events.add("put"); slotsAtPut = startSlots; client.kitPut(slot, img) },
            readback = { slot -> events.add("get"); client.kitGet(slot) },
        )
        // Bank changed AND key0 changed to model 2: the bank must be committed before KIT_PUT.
        val res = saver.save(baseKit, "My kit", listOf(KitKeyChoice.model(2), keys[1], keys[2], keys[3], keys[4], keys[5], keys[6], keys[7], keys[8], keys[9], keys[10]), setOf(0), startSlots, slot = 0, hasBankChanges = true)
        assertEquals(listOf("bank", "put", "get"), events, "bank commit happens BEFORE KIT_PUT, then KIT_GET readback")
        assertEquals(0, res.rc)
        assertTrue(res.bankCommitted)
        assertNotNull(res.readback)
        assertEquals("My kit", res.readback!!.name)
        assertEquals(2, res.readback!!.keyOf(0).model)
        assertEquals(layout.sampleModel, res.readback!!.keyOf(1).model)
        assertEquals(17, res.readback!!.keyOf(1).k[0], "user sample a is own index 0 → 17")
        assertEquals(slotsAtPut.size, 2)
        // With no bank changes the bank is not committed, but KIT_PUT still runs (and readback).
        events.clear()
        val res2 = saver.save(baseKit, "No bank", keys, emptySet(), startSlots, slot = 1, hasBankChanges = false)
        assertEquals(listOf("put", "get"), events)
        assertEquals("No bank", res2.readback!!.name)
        assertTrue(!res2.bankCommitted)
        // A key whose user sample left the bank aborts BEFORE commitBank or any request: validation first.
        events.clear()
        val lostSaver = KitSaver(layout, commitBank = { events.add("bank") }, put = { _, _ -> events.add("put"); 0 })
        assertFailsWith<KitError> { lostSaver.save(baseKit, "Lost", keys, emptySet(), listOf(fac), slot = 0, hasBankChanges = true) }
        assertTrue(events.isEmpty(), "kit validation error must NOT commit the bank or PUT")
        // slot outside K1..K8 is refused before anything is written.
        assertFailsWith<KitError> { lostSaver.save(baseKit, "Slot", keys, emptySet(), startSlots, slot = 8, hasBankChanges = false) }
        // rc != 0 from KIT_PUT is returned and no readback is requested.
        events.clear()
        val rcSaver = KitSaver(layout, commitBank = {}, put = { _, _ -> 5 }, readback = { events.add("get"); null })
        val resRc = rcSaver.save(baseKit, "Bad", keys, emptySet(), startSlots, slot = 0, hasBankChanges = false)
        assertEquals(5, resRc.rc)
        assertNull(resRc.readback)
        assertTrue(events.isEmpty())
    }

    @Test fun kitSaverValidatesImageBeforeCommittingBank() = runBlocking {
        val slots = listOf(slot("a"))
        val base = KitImage.of(layout.kits[0].img, layout).withKeySample(1, 17)
        val keys = KitMaker.keysFrom(layout, base, slots)
        val events = ArrayList<String>()
        val saver = KitSaver(layout, commitBank = { events.add("bank") }, put = { _, _ -> events.add("put"); 0 })
        // User sample disappeared → kitImage throws; the changed bank must not be committed.
        assertFailsWith<KitError> {
            saver.save(base, "Kit", keys, emptySet(), emptyList(), slot = 0, hasBankChanges = true)
        }
        assertTrue(events.isEmpty(), "validation error must happen before commitBank and KIT_PUT")
    }

    @Test fun kitSaveFlowThroughRealBankCommitChangesNumbers() = runBlocking {
        // End-to-end with the real BankDraftEditor + BankSession: remove the first user sample so the
        // second moves to user position 0 (17), commit the draft, then KIT_PUT writes 17 for it.
        val itemA = Bank.BankItem(name = "a", samples = IntArray(800) { (it % 100) - 50 }, root = 60, rate = 22050)
        val itemB = Bank.BankItem(name = "b", samples = IntArray(800) { (it % 80) - 40 }, root = 60, rate = 22050)
        val dev = FakeBankDevice(image = Bank.userBank(listOf(itemA, itemB)))
        val session = BankSession(dev, inbox = null)
        val ed = BankDraftEditor(session)
        val draft = session.withBankSession { ed.load() }
        assertEquals(listOf("a", "b"), draft.slots.map { it.name })
        val draft2 = ed.removeSlot(draft, 0) // only "b" stays → own index 0
        assertEquals(listOf("b"), draft2.slots.map { it.name })
        val baseKit = KitImage.of(layout.kits[0].img, layout).withKeySample(1, 18) // was user b (18)
        val keys = KitMaker.keysFrom(layout, baseKit, draft.slots) // USER slotId = identity of draft.slots[1] ("b")
        assertEquals(draft.slots[1].identity, keys[1].slotId)
        // The kept slot identity survives the removal (removeSlot moves the same object; origIndex 1).
        assertEquals(draft.slots[1].identity, draft2.slots[0].identity)
        // Stale identity scenario: the picked USER choice is kept while its slot is patched (name/root) —
        // patchSlot returns a copy, so the reference would go stale; identity matching still resolves it.
        val patched = ed.patchSlot(draft2, 0, name = "bee", root = 52)
        assertNotSame(draft2.slots[0], patched.slots[0])
        assertEquals(draft2.slots[0].identity, patched.slots[0].identity)
        assertEquals(17, KitMaker.sampleNumber(layout, patched.slots, keys[1].slotId), "patched copy still maps to sample 17")
        val events = ArrayList<String>()
        val kitClient = KitClient(dev, layout)
        val saver = KitSaver(
            layout = layout,
            commitBank = {
                events.add("bank")
                val plan = session.withBankSession { ed.planFromDraft(patched) }
                val out = session.withBankSession { session.commit(plan.planId, confirm = true) }
                assertTrue(out.contains("\"ok\":true"), "bank commit ok: $out")
            },
            put = { slot, img -> events.add("kit"); kitClient.kitPut(slot, img) },
            readback = { slot -> kitClient.kitGet(slot) },
        )
        val res = saver.save(baseKit, "After", listOf(KitKeyChoice.model(0), keys[1], keys[2], keys[3], keys[4], keys[5], keys[6], keys[7], keys[8], keys[9], keys[10]), emptySet(), patched.slots, slot = 3, hasBankChanges = true)
        assertEquals(listOf("bank", "kit"), events)
        assertEquals(0, res.rc)
        assertEquals(17, res.image.keyOf(1).k[0], "b moved to own index 0 after the bank commit → sample 17")
        assertEquals(17, res.readback!!.keyOf(1).k[0])
        assertEquals("After", res.readback!!.name)
        // the fake FM-1's bank now has the patched one slot "bee" (name/root applied) with sample 17
        val after = session.withBankSession { ed.load() }
        assertEquals(listOf("bee"), after.slots.map { it.name })
        assertEquals(52, after.slots[0].root)
        assertEquals("After", kitClient.kitNames()[3])
    }
}
