package fm1.core

import fm1.core.Bank.BankItem
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Samples-tab parity with the official LOOM-8 samples page:
 * RAW slots (factory set, breaks, wavetables), AIFF decoding, real resampling of KEPT quality,
 * discard, summary wavetable count, root->53 and even slices.
 */
class SamplesParityTest {
    private val tmpRoot: File by lazy {
        File("build/parity-test-inbox-" + UUID.randomUUID().toString().take(8)).also { it.mkdirs() }
    }

    private fun resource(name: String): ByteArray {
        val s = javaClass.classLoader.getResourceAsStream(name)
            ?: Thread.currentThread().contextClassLoader?.getResourceAsStream(name)
            ?: error("missing test resource $name")
        return s.use { it.readBytes() }
    }

    private fun factory(): List<BankItem> = Bank.factoryItems(resource("bank/factory_bank.bin"))
    private fun breaks(): List<BankItem> = Bank.keptOf(resource("bank/breaks.bin")).filter { !Bank.isFactory(it) }
    private val factoryImg by lazy { resource("bank/factory_bank.bin") }
    private val breaksImg by lazy { resource("bank/breaks.bin") }

    private fun session(dev: FakeBankDevice, store: BankPlanStore = BankPlanStore()): Pair<BankSession, BankDraftEditor> {
        val s = BankSession(dev, tmpRoot, store)
        return s to BankDraftEditor(s)
    }

    private fun wavBytes(rate: Int = 22050, frames: Int = 800, freq: Double = 330.0, amp: Int = 8000, channels: Int = 1): ByteArray {
        val data = ByteArray(frames * channels * 2)
        for (i in 0 until frames) {
            val v = (amp * sin(2 * PI * freq * i / rate)).roundToInt().coerceIn(-32768, 32767)
            for (c in 0 until channels) {
                data[2 * (i * channels + c)] = (v and 255).toByte()
                data[2 * (i * channels + c) + 1] = ((v shr 8) and 255).toByte()
            }
        }
        return wrapWav(rate, channels, data)
    }

    private fun wrapWav(rate: Int, channels: Int, data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        fun s(x: String) { out.write(x.toByteArray(Charsets.US_ASCII)) }
        fun u32(v: Int) { out.write(v and 255); out.write((v shr 8) and 255); out.write((v shr 16) and 255); out.write((v shr 24) and 255) }
        fun u16(v: Int) { out.write(v and 255); out.write((v shr 8) and 255) }
        s("RIFF"); u32(36 + data.size); s("WAVE"); s("fmt "); u32(16); u16(1); u16(channels); u32(rate); u32(rate * channels * 2)
        u16(channels * 2); u16(16); s("data"); u32(data.size); out.write(data)
        return out.toByteArray()
    }

    private fun wavFile(name: String, rate: Int = 22050, frames: Int = 800, freq: Double = 330.0, amp: Int = 8000): File {
        val f = File(tmpRoot, name); f.writeBytes(wavBytes(rate, frames, freq, amp)); return f
    }

    private fun sampleItem(name: String, frames: Int = 800, rate: Int = 22050, flags: Int = 0, root: Int = 60): BankItem =
        Bank.BankItem(
            name = name, samples = IntArray(frames) { (8000 * sin(2 * PI * 330 * it / rate)).roundToInt() },
            root = root, bars = 0, rate = rate, flags = flags,
        )

    // ---------- (2) factory set as RAW slots, byte-for-byte ----------

    @Test
    fun factorySetIsThirteenRawSlotsAndRoundTripsByteForByte() = runBlocking {
        val fac = factory()
        assertEquals(Bank.NFENT, fac.size, "official factory_bank.bin has 13 E_FACTORY entries")
        assertTrue(fac.all { Bank.isFactory(it) && !Bank.isWt(it) }, "all factory entries are E_FACTORY")
        assertEquals(fac.size, fac.map { it.name }.toSet().size, "factory names are unique")
        assertTrue(fac.any { it.name == "bowl" } && fac.any { it.name == "kick" }, fac.map { it.name }.toString())

        val baseItem = sampleItem("base")
        val baseImg = Bank.userBank(listOf(baseItem))
        val dev = FakeBankDevice(image = baseImg)
        val (s, ed) = session(dev)
        val d0 = s.withBankSession { ed.load() }
        val d1 = ed.addFactory(d0, fac)
        assertEquals(1 + 13, d1.slots.size)
        assertEquals(13, d1.factoryCount)
        assertEquals(1, d1.userCount, "factory slots are not own slots")
        assertTrue(d1.slots.drop(1).all { it.kind == BankDraftSlot.Kind.RAW && it.isFactory && it.raw != null })

        val built = ed.buildCandidate(d1)
        assertEquals(13, built.factoryCount)
        assertEquals(1, built.userCount)
        val kept = Bank.keptOf(built.image!!)
        assertEquals(14, kept.size)
        for (k in fac.indices) {
            val got = kept[1 + k]
            val want = fac[k]
            assertEquals(want.name, got.name)
            assertEquals(want.n, got.n)
            assertEquals(want.root, got.root)
            assertEquals(want.flags, got.flags)
            assertEquals(want.rate, got.rate)
            assertEquals(want.bars, got.bars)
            assertContentEquals(want.adpcm, got.adpcm, "ADPCM of factory '${want.name}' kept byte-for-byte")
            assertContentEquals(want.ckb, got.ckb, "checkpoints of factory '${want.name}' kept byte-for-byte")
        }
        // The whole built image equals a fresh userBank of base + the same raw items: no re-encoding happened.
        assertContentEquals(Bank.userBank(listOf(baseItem) + fac), built.image!!, "factory RAW build is byte-for-byte")

        // Toggle off: back to the base image byte-for-byte.
        val d2 = ed.removeFactory(d1)
        assertEquals(1, d2.slots.size)
        assertEquals(0, d2.factoryCount)
        assertContentEquals(baseImg, ed.buildCandidate(d2).image!!, "removing the factory set restores the base bank")
        assertFalse(ed.buildCandidate(d2).changed)
        assertTrue(ed.buildCandidate(ed.addFactory(d2, fac)).changed)
    }

    @Test
    fun factorySlotsDoNotCountTowardsTheOwnLimit() = runBlocking {
        // 32 own slots + 13 factory = 45 slots = Bank.NENT
        val own = List(Bank.BANK_N) { sampleItem("own$it", frames = 600) }
        val baseImg = Bank.userBank(own)
        val dev = FakeBankDevice(image = baseImg)
        val (s, ed) = session(dev)
        val d0 = s.withBankSession { ed.load() }
        assertEquals(32, d0.userCount)
        val d1 = ed.addFactory(d0, factory())
        assertEquals(32, d1.userCount)
        assertEquals(13, d1.factoryCount)
        assertEquals(Bank.NENT, d1.slots.size)
        val built = ed.buildCandidate(d1)
        assertNull(built.tooLong)
        assertEquals(45, Bank.keptOf(built.image!!).size)
        // one more own sample is refused by the limit (32 own + 13 factory)
        val err = assertFailsWith<Bank.BankError> { ed.addFiles(d1, listOf(wavFile("extra.wav").name)) }
        assertTrue(err.message!!.contains("лимит"), err.message)
    }

    // ---------- (3) breaks pack: raw user slots with root 53, bars, rate 16000 ----------

    @Test
    fun breaksMetadataAndByteForByteRoundTrip() = runBlocking {
        val bs = breaks()
        assertEquals(listOf("classic", "heat", "choke", "ecstasy"), bs.map { it.name })
        assertEquals(listOf(1, 1, 2, 1), bs.map { it.bars }, "bars classic=1 heat=1 choke=2 ecstasy=1")
        assertTrue(bs.all { it.root == Bank.LOOP_ROOT }, "breaks root=53")
        assertTrue(bs.all { it.rate == 16000 && it.flags == 0 }, "breaks 16 kHz user slots (no E_FACTORY)")

        val baseItem = sampleItem("base")
        val baseImg = Bank.userBank(listOf(baseItem))
        val dev = FakeBankDevice(image = baseImg)
        val (s, ed) = session(dev)
        val d0 = s.withBankSession { ed.load() }
        val d1 = ed.addBreaks(d0, bs)
        assertEquals(5, d1.slots.size)
        assertEquals(5, d1.userCount, "breaks occupy user slots")
        assertEquals(0, d1.factoryCount)
        assertTrue(d1.slots.drop(1).all { it.kind == BankDraftSlot.Kind.RAW && !it.isFactory && !it.isWavetable })
        assertEquals(listOf(1, 1, 2, 1), d1.slots.drop(1).map { it.bars })
        assertEquals(53, d1.slots[1].root)

        val built = ed.buildCandidate(d1)
        assertNull(built.tooLong)
        val kept = Bank.keptOf(built.image!!)
        assertEquals(5, kept.size)
        for (k in bs.indices) {
            val got = kept[1 + k]
            val want = bs[k]
            assertEquals(want.name, got.name)
            assertEquals(want.root, got.root)
            assertEquals(want.bars, got.bars)
            assertEquals(16000, got.rate)
            assertEquals(0, got.flags)
            assertContentEquals(want.adpcm, got.adpcm, "break '${want.name}' ADPCM kept byte-for-byte")
            assertContentEquals(want.ckb, got.ckb, "break '${want.name}' checkpoints kept byte-for-byte")
        }
        assertContentEquals(Bank.userBank(listOf(baseItem) + bs), built.image!!, "breaks RAW build is byte-for-byte")

        // Toggle off: base restored byte-for-byte.
        val d2 = ed.removeBreaks(d1, bs)
        assertEquals(1, d2.slots.size)
        assertContentEquals(baseImg, ed.buildCandidate(d2).image!!)
        // Adding twice adds nothing the second time.
        val d3 = ed.addBreaks(ed.addBreaks(d0, bs), bs)
        assertEquals(5, d3.slots.size)
    }

    @Test
    fun officialBundledAssetsMatchExpectedSizes() {
        assertEquals(134022, factoryImg.size, "factory_bank.bin bundled as-is")
        assertEquals(90548, breaksImg.size, "breaks.bin bundled as-is")
        // The bundled factory image parses with Bank.parseHeader/keptOf and filters to 13 factory items.
        val h = Bank.parseHeader(factoryImg)!!
        assertEquals(15, h.count, "official bank has 15 entries, 13 of them E_FACTORY")
        assertEquals(13, h.entries.count { (it.flags and Bank.E_FACTORY) != 0 })
        assertEquals(4, Bank.parseHeader(breaksImg)!!.count)
    }

    // ---------- (4) wavetable generator: golden bytes against tools/sampleio.py ----------

    private val goldenWavetableHex =
        "001223323e484f53555554535354565a60666d74797d7f7e7b756e655c554e4a494a4e555c656e757b7e7f7d79746d66605a56545353545555534f483e32231200eeddcec2b8b1adababacadadacaaa6a09a938c87838182858b929ba4abb2b6b7b6b2aba49b928b85828183878c939aa0a6aaacadadacababadb1b8c2ceddee" +
        "001223323e484f53555554535354565a60666d74797d7f7e7b756e655c554e4a494a4e555c656e757b7e7f7d79746d66605a56545353545555534f483e32231200eeddcec2b8b1adababacadadacaaa6a09a938c87838182858b929ba4abb2b6b7b6b2aba49b928b85828183878c939aa0a6aaacadadacababadb1b8c2ceddee"

    private fun goldenWavetableExpected(): ByteArray {
        val h = goldenWavetableHex
        return ByteArray(h.length / 2) { ((h.substring(2 * it, 2 * it + 2).toInt(16) + 128) % 256 - 128).toByte() }
    }

    private fun cycleWav(): ByteArray {
        // 2048-frame single cycle: 12000*sin(x) + 3000*sin(3x) + 2000*sin(7x), same as the golden script.
        val data = ByteArray(2048 * 2)
        for (i in 0 until 2048) {
            val v = (12000 * sin(2 * PI * i / 2048) + 3000 * sin(2 * PI * 3 * i / 2048) + 2000 * sin(2 * PI * 7 * i / 2048))
                .roundToInt().coerceIn(-32768, 32767)
            data[2 * i] = (v and 255).toByte(); data[2 * i + 1] = ((v shr 8) and 255).toByte()
        }
        return wrapWav(22050, 1, data)
    }

    @Test
    fun wavetableGoldenMatchesPythonSampleio() {
        val got = Bank.wavetableOf(cycleWav(), 16)
        val want = goldenWavetableExpected()
        assertEquals(256, want.size)
        assertContentEquals(want, got, "wavetableOf bytes match sampleio.wavetable_of (single cycle duplicated into 2 frames x 128)")
        // A silent WAV is refused.
        val silent = wrapWav(22050, 1, ByteArray(2048 * 2))
        val e = assertFailsWith<Throwable> { Bank.wavetableOf(silent, 16) }
        assertTrue((e.message ?: "").contains("silent"), e.message)
    }

    @Test
    fun wavetableAddsAsRawWtUserSlotAndOnlyNameCanChange() = runBlocking {
        val wavName = "05_wt.wav"
        File(tmpRoot, wavName).writeBytes(cycleWav())
        val baseItem = sampleItem("base")
        val dev = FakeBankDevice(image = Bank.userBank(listOf(baseItem)))
        val (s, ed) = session(dev)
        val d0 = s.withBankSession { ed.load() }
        val d1 = ed.addWavetables(d0, listOf(wavName))
        assertEquals(2, d1.slots.size)
        val wt = d1.slots[1]
        assertEquals(BankDraftSlot.Kind.RAW, wt.kind)
        assertTrue(wt.isWavetable && !wt.isFactory && wt.isOwn, "wavetable is a RAW own slot with E_WT")
        assertEquals("wt", wt.name, "leading digits+underscore stripped, 11-char clean name")
        assertEquals(Bank.WT_RATE, wt.rate)
        assertEquals(60, wt.root)
        assertEquals(0, wt.bars)
        assertEquals(1, d1.userCount - d0.userCount, "wavetable occupies a user slot")

        val built = ed.buildCandidate(d1)
        val kept = Bank.keptOf(built.image!!)
        assertEquals(2, kept.size)
        assertTrue(Bank.isWt(kept[1]))
        assertEquals(Bank.E_WT, kept[1].flags)
        assertEquals(Bank.WT_RATE, kept[1].rate)
        assertEquals(256, kept[1].n)
        assertContentEquals(goldenWavetableExpected(), kept[1].adpcm)

        // Summary counts wavetables.
        val sum = built.toSummary(d1)
        assertEquals(1, sum.wavetableCount)
        assertTrue(BankDraftUi.summaryLine(sum).contains("wavetable 1"), BankDraftUi.summaryLine(sum))
        assertEquals("table U 1", BankDraftUi.slotLabel(d1.slots[1], 1))

        // Wavetable: rename allowed; root/bars/loop/rate/cuts refused; replacement refused.
        val renamed = ed.patchSlot(d1, 1, name = "wave")
        assertEquals("wave", renamed.slots[1].name)
        val patchErr = assertFailsWith<Bank.BankError> { ed.patchSlot(d1, 1, root = 60) }
        assertTrue(patchErr.message!!.contains("wavetable"), patchErr.message)
        val repErr = assertFailsWith<Bank.BankError> {
            ed.replaceSlot(d1, 1, wavFile("plain.wav").name, allowFactoryReplace = true)
        }
        assertTrue(repErr.message!!.contains("wavetable"), repErr.message)
        // remove works.
        assertEquals(1, ed.removeSlot(d1, 1).slots.size)
    }

    // ---------- (5) KEPT quality: real resampling, not a header edit ----------

    @Test
    fun keptQualityResamplesAudioAndChangesSize() = runBlocking {
        val baseItem = sampleItem("long", frames = 8000, rate = 22050)
        val baseImg = Bank.userBank(listOf(baseItem))
        val dev = FakeBankDevice(image = baseImg)
        val (s, ed) = session(dev)
        val d0 = s.withBankSession { ed.load() }
        val orig = d0.slots[0].original!!
        assertEquals(8000, orig.n)
        val d1 = ed.patchSlot(d0, 0, rate = 11025)
        assertEquals(11025, d1.slots[0].rate)
        val built = ed.buildCandidate(d1)
        assertTrue(built.changed)
        assertNull(built.tooLong)
        val out = Bank.keptOf(built.image!!)[0]
        assertEquals(11025, out.rate)
        val expectLen = Bank.resampledLength(8000, 22050, 11025)
        assertEquals(expectLen, out.n, "half the samples at half the rate")
        assertTrue(expectLen < orig.n, "$expectLen < ${orig.n}")
        assertTrue(out.adpcm.size < orig.adpcm.size, "ADPCM shrank: ${out.adpcm.size} < ${orig.adpcm.size}")
        assertFalse(out.adpcm.contentEquals(orig.adpcm), "audio bytes were re-encoded")
        assertEquals(expectLen, Bank.imaDecode(out.adpcm, out.n).size, "decoded audio has the resampled length")
        val f = BankDraftUi.facts(built.items[0])
        assertEquals(11025, f.rateHz)
        assertEquals(expectLen, f.frames)
        // The built image really differs from the base image (data, not only header bytes).
        assertFalse(built.image!!.contentEquals(baseImg))
        val hdr = Bank.parseHeader(built.image!!)!!
        assertEquals(11025, hdr.entries[0].rate)
        assertEquals(expectLen, hdr.entries[0].n)
        // Diff reports the change.
        assertTrue(built.diff.changed.any { it.name == "long" }, built.diff.changed.toString())
        // Base snapshot untouched; discarding goes back to the original 22050 encoding byte-for-byte.
        assertContentEquals(baseImg, ed.buildCandidate(ed.reset(d1)).image!!)
    }

    // ---------- (1) AIFF/AIFC decoder ----------

    private fun aiff(bits: Int, channels: Int, rate: Int, frames: Int, comp: String? = null, little: Boolean = false, values: IntArray? = null): ByteArray {
        val bps = bits / 8
        val data = ByteArray(frames * channels * bps)
        for (i in 0 until frames) {
            val v = if (values != null) values.getOrElse(i) { 0 } else (8000 * sin(2 * PI * 330 * i / rate)).roundToInt()
            for (c in 0 until channels) {
                val p = (i * channels + c) * bps
                when (bits) {
                    8 -> data[p] = (v shr 8).toByte()
                    16 -> {
                        if (little) { data[p] = (v and 255).toByte(); data[p + 1] = ((v shr 8) and 255).toByte() }
                        else { data[p] = ((v shr 8) and 255).toByte(); data[p + 1] = (v and 255).toByte() }
                    }
                    24 -> {
                        val u = v * 256
                        if (little) { data[p] = (u and 255).toByte(); data[p + 1] = ((u shr 8) and 255).toByte(); data[p + 2] = ((u shr 16) and 255).toByte() }
                        else { data[p] = ((u shr 16) and 255).toByte(); data[p + 1] = ((u shr 8) and 255).toByte(); data[p + 2] = (u and 255).toByte() }
                    }
                    else -> {
                        val u = v * 65536
                        if (little) { for (k in 0 until 4) data[p + k] = ((u shr (8 * k)) and 255).toByte() }
                        else { for (k in 0 until 4) data[p + k] = ((u shr (8 * (3 - k))) and 255).toByte() }
                    }
                }
            }
        }
        val out = ByteArrayOutputStream()
        fun s(x: String) { out.write(x.toByteArray(Charsets.US_ASCII)) }
        fun u32(v: Int) { out.write((v shr 24) and 255); out.write((v shr 16) and 255); out.write((v shr 8) and 255); out.write(v and 255) }
        fun u16(v: Int) { out.write((v shr 8) and 255); out.write(v and 255) }
        fun chunk(id: String, body: ByteArray) { s(id); u32(body.size); out.write(body); if (body.size and 1 == 1) out.write(0) }
        s("FORM"); u32(4 + (8 + 18) + (8 + 8 + data.size)); s(if (comp != null) "AIFC" else "AIFF")
        val comm = ByteArrayOutputStream()
        fun cu16(v: Int) { comm.write((v shr 8) and 255); comm.write(v and 255) }
        fun cu32(v: Int) { comm.write((v shr 24) and 255); comm.write((v shr 16) and 255); comm.write((v shr 8) and 255); comm.write(v and 255) }
        cu16(channels); cu32(frames); cu16(bits)
        // 80-bit extended for 8000 Hz: exp 0x400B, mantissa 0xFA00000000000000
        comm.write(byteArrayOf(0x40, 0x0B, 0xFA.toByte(), 0, 0, 0, 0, 0, 0, 0))
        if (comp != null) { comm.write(comp.toByteArray(Charsets.US_ASCII)); comm.write(0) }
        chunk("COMM", comm.toByteArray())
        val ssnd = ByteArray(8 + data.size)
        data.copyInto(ssnd, 8)
        chunk("SSND", ssnd)
        return out.toByteArray()
    }

    private fun checkDecoded(wav: ByteArray, channels: Int, frames: Int, label: String) {
        assertTrue(SampleFormats.isWav(wav), "$label: decoded to WAV")
        val w = Bank.readWav(wav)
        assertEquals(8000, w.rate, "$label: rate kept")
        assertEquals(frames, w.x.size, "$label: frame count kept ($channels ch)")
        var peak = 0.0
        for (v in w.x) if (kotlin.math.abs(v) > peak) peak = kotlin.math.abs(v)
        assertTrue(peak in 0.15..0.35, "$label: amplitude kept, peak=$peak")
    }

    @Test
    fun aiffDecodesPcm8_16_24_32MonoStereoAndAifcSowt() {
        for (bits in listOf(8, 16, 24, 32)) {
            for (ch in listOf(1, 2)) {
                val raw = aiff(bits, ch, 8000, 400)
                assertTrue(SampleFormats.isAiff(raw))
                checkDecoded(SampleFormats.aiffToWav(raw), ch, 400, "AIFF ${bits}-bit ${ch}ch")
            }
        }
        val sowt = aiff(16, 1, 8000, 400, comp = "sowt", little = true)
        assertTrue(SampleFormats.isAiff(sowt))
        checkDecoded(SampleFormats.aiffToWav(sowt), 1, 400, "AIFC sowt 16-bit")
        // sowt 24/32-bit: the high bytes must survive the shift (8000 → 8000, not a garbled value).
        for (bits in listOf(24, 32)) {
            val sowtWide = aiff(bits, 1, 8000, 400, comp = "sowt", little = true)
            checkDecoded(SampleFormats.aiffToWav(sowtWide), 1, 400, "AIFC sowt $bits-bit")
            val exact = aiff(bits, 1, 8000, 2, comp = "sowt", little = true, values = intArrayOf(8000, -8000))
            val w = Bank.readWav(SampleFormats.aiffToWav(exact))
            assertEquals(8000.0 / 32768.0, w.x[0], 1e-4, "sowt $bits-bit 8000 → 8000")
            assertEquals(-8000.0 / 32768.0, w.x[1], 1e-4, "sowt $bits-bit -8000 → -8000")
            // big-endian PCM (NONE) wide samples also decode exactly
            val exactBe = aiff(bits, 1, 8000, 2, values = intArrayOf(8000, -8000))
            val wb = Bank.readWav(SampleFormats.aiffToWav(exactBe))
            assertEquals(8000.0 / 32768.0, wb.x[0], 1e-4, "PCM $bits-bit 8000 → 8000")
            assertEquals(-8000.0 / 32768.0, wb.x[1], 1e-4, "PCM $bits-bit -8000 → -8000")
        }
        val none = aiff(16, 2, 8000, 400, comp = "NONE")
        checkDecoded(SampleFormats.aiffToWav(none), 2, 400, "AIFC NONE 16-bit")
        val e = assertFailsWith<IllegalArgumentException> { SampleFormats.aiffToWav(wavBytes(frames = 10)) }
        assertTrue(e.message!!.contains("not an AIFF"), e.message)
    }

    // ---------- (1) add multiple samples at once + (6) discard, root->53, even slices ----------

    @Test
    fun addSeveralFilesAtOnceAppendsNewSlots() = runBlocking {
        val a = wavFile("a.wav").name
        val b = wavFile("b.wav", freq = 440.0).name
        val dev = FakeBankDevice(image = Bank.userBank(listOf(sampleItem("base"))))
        val (s, ed) = session(dev)
        val d0 = s.withBankSession { ed.load() }
        val d1 = ed.addFiles(d0, listOf(a, b))
        assertEquals(3, d1.slots.size)
        assertEquals(3, d1.userCount)
        assertTrue(d1.slots.drop(1).all { it.kind == BankDraftSlot.Kind.NEW })
        assertEquals(listOf(a, b), d1.slots.drop(1).map { it.file })
        val built = ed.buildCandidate(d1)
        assertNull(built.tooLong)
        assertEquals(3, Bank.keptOf(built.image!!).size)
        val sum = built.toSummary(d1)
        assertEquals(2, sum.diff.added.size)

        // Batch fitting: files that fit are added, the rest come back as per-file errors (not silently lost).
        val bad = ed.addFilesFitting(d0, listOf("missing.wav", b))
        assertEquals(listOf(b), bad.added)
        assertEquals(1, bad.errors.size)
        assertTrue(bad.errors[0].contains("missing.wav"), bad.errors[0])
        val many = List(Bank.BANK_N - 1) { sampleItem("s$it", frames = 400) }
        val devM = FakeBankDevice(image = Bank.userBank(many))
        val (sM, edM) = session(devM)
        val dM = sM.withBankSession { edM.load() }
        val fit = edM.addFilesFitting(dM, listOf(a, b))
        assertEquals(listOf(a), fit.added, "one free slot → first file fits")
        assertEquals(1, fit.errors.size)
        assertTrue(fit.errors[0].contains(b) && fit.errors[0].contains("лимит слотов"), fit.errors[0])
        assertEquals(Bank.BANK_N, fit.draft.userCount)
    }

    @Test
    fun discardRestoresBaseSnapshotWithoutDeviceIo() = runBlocking {
        val baseImg = Bank.userBank(listOf(sampleItem("base"), sampleItem("two", frames = 1200)))
        val dev = FakeBankDevice(image = baseImg)
        val (s, ed) = session(dev)
        val d0 = s.withBankSession { ed.load() }
        val d1 = ed.patchSlot(ed.addFiles(d0, listOf(wavFile("x.wav").name)), 0, root = 40, bars = 2)
        val built1 = ed.buildCandidate(d1)
        assertTrue(built1.changed)
        val logBefore = dev.log.size
        val d2 = ed.reset(d1)
        assertEquals(d0.slots.size, d2.slots.size)
        assertEquals(d0.slots.map { it.name }, d2.slots.map { it.name })
        val built2 = ed.buildCandidate(d2)
        assertFalse(built2.changed, "discard leaves no changes")
        assertTrue(built2.diff.added.isEmpty() && built2.diff.changed.isEmpty() && built2.diff.removed.isEmpty())
        assertContentEquals(baseImg, built2.image!!, "discarded draft builds the base image byte-for-byte")
        assertEquals(logBefore, dev.log.size, "discard needs no device I/O")
    }

    @Test
    fun barsAboveZeroAutoSetsRootToLoopRoot53() = runBlocking {
        val dev = FakeBankDevice(image = Bank.userBank(listOf(sampleItem("kick", root = 60, frames = 2000))))
        val (s, ed) = session(dev)
        val d0 = s.withBankSession { ed.load() }
        // KEPT: auto root->53 is NEW-only; patching bars keeps the slot's own root.
        val d1 = ed.patchSlot(d0, 0, bars = 2)
        assertEquals(60, d1.slots[0].root, "KEPT bars>0 does not overwrite the existing root")
        val d2 = ed.patchSlot(d1, 0, root = 48, bars = 2)
        assertEquals(48, d2.slots[0].root, "explicit root wins")
        val d3 = ed.patchSlot(d2, 0, bars = 0)
        assertEquals(48, d3.slots[0].root, "clearing bars keeps the root")
        // Another root without bars keeps it.
        val d4 = ed.patchSlot(d0, 0, root = 36)
        assertEquals(36, d4.slots[0].root)
        assertEquals(0, d4.slots[0].bars)
    }

    @Test
    fun evenCutsGenerateValidSlicesAndEditorKeepsTextCuts() = runBlocking {
        assertContentEquals(intArrayOf(0, 16384, 32768, 49152), Bank.evenCuts(4, 1000))
        assertContentEquals(intArrayOf(0, 32768), Bank.evenCuts(2, 1000))
        assertNull(Bank.evenCuts(4, 10), "too short for 4 slices of 64 samples")
        assertTrue(Bank.evenCuts(16, 16 * 64) != null)
        val c16 = Bank.evenCuts(16, 4096)!!
        assertEquals(16, c16.size)
        assertEquals(0, c16[0])
        assertTrue(c16.all { it in 0..65535 })
        assertTrue(c16.toList().zipWithNext().all { (a, b) -> b > a })

        val dev = FakeBankDevice(image = Bank.userBank(listOf(sampleItem("kick", frames = 4000))))
        val (s, ed) = session(dev)
        val d0 = s.withBankSession { ed.load() }
        val d1 = ed.patchSlot(d0, 0, cuts = Bank.evenCuts(8, 4000))
        assertEquals(8, d1.slots[0].cuts!!.size)
        val built = ed.buildCandidate(d1)
        assertContentEquals(intArrayOf(0, 8192, 16384, 24576, 32768, 40960, 49152, 57344), Bank.keptOf(built.image!!)[0].cuts)
        // Text cuts still work (the field is not broken by even-slice buttons).
        val d2 = ed.patchSlot(d1, 0, cuts = intArrayOf(0, 12000, 25000))
        assertContentEquals(intArrayOf(0, 12000, 25000), d2.slots[0].cuts)
        // Invalid cuts are still refused.
        val e = assertFailsWith<Bank.BankError> { ed.patchSlot(d2, 0, cuts = intArrayOf(5, 20)) }
        assertTrue(e.message!!.contains("slices"), e.message)
        // Clearing cuts works.
        assertEquals(null, ed.patchSlot(d2, 0, cuts = IntArray(0)).slots[0].cuts)
    }

    // ---------- extra parity checks: RAW patch/policy, NEW root->53, kept cuts after resample ----------

    @Test
    fun rawBreakPatchKeepsEncodedBytes() = runBlocking {
        val bs = breaks()
        val dev = FakeBankDevice(image = Bank.userBank(listOf(sampleItem("base"))))
        val (s, ed) = session(dev)
        val d0 = s.withBankSession { ed.load() }
        val d1 = ed.addBreaks(d0, bs)
        val d2 = ed.patchSlot(d1, 1, name = "brk", root = 48, bars = 3)
        assertEquals("brk", d2.slots[1].name)
        assertEquals(48, d2.slots[1].root)
        assertEquals(3, d2.slots[1].bars)
        val kept = Bank.keptOf(ed.buildCandidate(d2).image!!)[1]
        assertEquals("brk", kept.name)
        assertEquals(48, kept.root)
        assertEquals(3, kept.bars)
        assertEquals(16000, kept.rate)
        assertEquals(0, kept.flags)
        assertContentEquals(bs[0].adpcm, kept.adpcm, "metadata patch does not re-encode RAW audio")
        assertContentEquals(bs[0].ckb, kept.ckb)
    }

    @Test
    fun packPolicyReplaceSelectedWorksOnRawFactorySlotsAndWarns() = runBlocking {
        val dev = FakeBankDevice(image = Bank.userBank(listOf(sampleItem("base"))))
        val (s, ed) = session(dev)
        val d0 = s.withBankSession { ed.load() }
        val d1 = ed.addFactory(d0, factory())
        val wav = wavFile("rep.wav").name
        // Replace user slot 0: ordinary replacement, no factory warning.
        val p1 = BankPackPolicy.apply(ed, d1, listOf(wav), PackPolicy.REPLACE_SELECTED, selected = listOf(0))
        assertTrue(BankDraftUi.warnings(p1).none { it.contains("factory-слот") }, BankDraftUi.warnings(p1).toString())
        assertEquals(14, p1.slots.size)
        assertTrue(p1.slots[0].kind == BankDraftSlot.Kind.NEW)
        // Replace factory RAW slot 1: policy allows it and warns honestly.
        val p2 = BankPackPolicy.apply(ed, d1, listOf(wav), PackPolicy.REPLACE_SELECTED, selected = listOf(1))
        assertTrue(BankDraftUi.warnings(p2).any { it.contains("factory-слот") && it.contains("заменён") }, BankDraftUi.warnings(p2).toString())
        assertEquals(BankDraftSlot.Kind.NEW, p2.slots[1].kind)
        assertEquals(12, p2.factoryCount, "replaced factory slot stops being factory (12 of 13 left)")
        assertEquals(2, p2.userCount, "base + NEW slot replacing the factory slot")
        // REPLACE_ALL drops RAW factory slots and builds from the pack only.
        val p3 = BankPackPolicy.apply(ed, d1, listOf(wav), PackPolicy.REPLACE_ALL, selected = emptyList())
        assertEquals(1, p3.slots.size)
        assertEquals(0, p3.factoryCount)
        assertTrue(Bank.keptOf(ed.buildCandidate(p3).image!!).size == 1)
    }

    @Test
    fun newSlotBarsAboveZeroAutoSetsRoot53() = runBlocking {
        val dev = FakeBankDevice(image = Bank.userBank(listOf(sampleItem("base"))))
        val (s, ed) = session(dev)
        val d0 = s.withBankSession { ed.load() }
        val d1 = ed.addFiles(d0, listOf(wavFile("loop.wav", frames = 4000).name))
        assertEquals(Bank.noteFromName(d1.slots[1].name), d1.slots[1].root)
        val d2 = ed.patchSlot(d1, 1, bars = 1)
        assertEquals(53, d2.slots[1].root, "bars>0 on a NEW slot -> root 53")
        val d3 = ed.patchSlot(d2, 1, root = 57, bars = 1)
        assertEquals(57, d3.slots[1].root)
        // bars back to 0 restores the name-derived root when the user did not set it explicitly.
        val d4 = ed.patchSlot(d2, 1, bars = 0)
        assertEquals(Bank.noteFromName(d4.slots[1].name), d4.slots[1].root, "bars->0 restores noteFromName")
        // an explicit root is kept when bars go back to 0
        val d5 = ed.patchSlot(d3, 1, bars = 0)
        assertEquals(57, d5.slots[1].root, "explicit root survives bars->0")
    }

    @Test
    fun keptResampleRefusesCutsThatBecomeTooShortAndAcceptsEvenCuts() = runBlocking {
        val baseImg = Bank.userBank(listOf(sampleItem("cut", frames = 800, rate = 22050)))
        val dev = FakeBankDevice(image = baseImg)
        val (s, ed) = session(dev)
        val d0 = s.withBankSession { ed.load() }
        // Valid at 800 frames (last slice 68 samples), too short after resampling to 11025:
        // the editor now rejects the cuts already at patchSlot (and buildCandidate would refuse too).
        val e = runCatching {
            ed.buildCandidate(ed.patchSlot(d0, 0, rate = 11025, cuts = intArrayOf(0, 60000)))
        }.exceptionOrNull() as Bank.BankError
        assertTrue(e.message!!.contains("slices") && e.message!!.contains("not valid"), e.message)
        // Even slices computed for the resampled length are accepted.
        val len = Bank.resampledLength(800, 22050, 11025)
        val good = Bank.evenCuts(4, len)!!
        val d2 = ed.patchSlot(d0, 0, rate = 11025, cuts = good)
        val built = ed.buildCandidate(d2)
        assertNull(built.tooLong)
        assertContentEquals(good, Bank.keptOf(built.image!!)[0].cuts)

        // «Без loop» (IntArray(0)) must really clear the loop for KEPT/RAW after resampling instead of
        // falling back to the original loop; a null loop argument leaves the (rescaled) loop untouched.
        val looped = sampleItem("looped", frames = 800, rate = 22050).copy(loop = intArrayOf(100, 700))
        val devL = FakeBankDevice(image = Bank.userBank(listOf(looped)))
        val (sL, edL) = session(devL)
        val dL = sL.withBankSession { edL.load() }
        assertEquals(100, dL.slots[0].loop!![0], "base item carries its loop")
        val keep = edL.patchSlot(dL, 0, rate = 11025)
        val outKeep = Bank.keptOf(edL.buildCandidate(keep).image!!)[0]
        assertEquals(11025, outKeep.rate)
        assertNotNull(outKeep.loop, "null loop argument keeps the original loop (rescaled with the audio)")
        val clear = edL.patchSlot(dL, 0, rate = 11025, loop = IntArray(0))
        assertTrue(clear.slots[0].loop!!.isEmpty(), "IntArray(0) stays as the explicit clear marker in the slot")
        val outClear = Bank.keptOf(edL.buildCandidate(clear).image!!)[0]
        assertNull(outClear.loop, "KEPT: IntArray(0) clears the loop after resampling")

        val pcm = IntArray(800) { (8000 * sin(2 * PI * 330 * it / 16000)).roundToInt() }
        val rawLooped = Bank.BankItem(
            name = "rawloop", samples = pcm, root = 60, loop = intArrayOf(100, 700),
            bars = 0, rate = 16000, flags = 0,
        )
        val dRaw = ed.addRawItems(d0, listOf(rawLooped))
        val rawKeep = ed.patchSlot(dRaw, 1, rate = 11025)
        assertNotNull(Bank.keptOf(ed.buildCandidate(rawKeep).image!!)[1].loop, "RAW null loop keeps the rescaled loop")
        val rawClear = ed.patchSlot(dRaw, 1, rate = 11025, loop = IntArray(0))
        assertNull(Bank.keptOf(ed.buildCandidate(rawClear).image!!)[1].loop, "RAW: IntArray(0) clears the loop after resampling")
    }

    @Test
    fun rawBreakQualityResamplesAndKeepsRootAndFlags() = runBlocking {
        val bs = breaks()
        val dev = FakeBankDevice(image = Bank.userBank(listOf(sampleItem("base"))))
        val (s, ed) = session(dev)
        val d0 = s.withBankSession { ed.load() }
        val d1 = ed.patchSlot(ed.addBreaks(d0, bs), 2, rate = 11025) // heat at 11025
        val built = ed.buildCandidate(d1)
        assertNull(built.tooLong)
        val out = Bank.keptOf(built.image!!)[2]
        assertEquals("heat", out.name)
        assertEquals(11025, out.rate)
        assertEquals(53, out.root, "break root kept")
        assertEquals(1, out.bars)
        assertEquals(0, out.flags)
        assertEquals(Bank.resampledLength(bs[1].n, 16000, 11025), out.n)
        assertFalse(out.adpcm.contentEquals(bs[1].adpcm), "RAW break quality really resamples")
        // The other breaks stay byte-for-byte.
        assertContentEquals(bs[2].adpcm, Bank.keptOf(built.image!!)[3].adpcm)
    }
}
