package fm1.core

import fm1.core.Bank.BankItem

/**
 * Virtual FM-1 bridge (stage 3 enabler): an in-process LOOM-8 that speaks the sample-bank protocol
 * (F0 7D 46 4C: INFO/SINFO/READ/ERASE/BEGIN/WRITE/HDR/END) and the kit protocol
 * (KIT_NAMES/KIT_GET/KIT_PUT). It lets the whole «generate → edit → build kit → fill FM-1» pipeline
 * run and be tested without a physical FM-1 (JVM tests, host e2e, demo mode) and records every kit
 * frame it receives. No real MIDI traffic is produced.
 */
class VirtualFm1Bridge(
    val layout: KitLayout? = null,
    initialBank: ByteArray? = null,
    override val kind: TransportKind = TransportKind.USB_MIDI,
) : AssistantDevice {

    var bankName: String = "LOOM-8 v0.47 (virtual)"
    var image: ByteArray? = initialBank
    val kitNames: Array<String> = Array(KitLayout.USER_KITS) { "" }
    val kitImages: Array<ByteArray?> = arrayOfNulls(KitLayout.USER_KITS)
    val kitPutLog: MutableList<Pair<Int, Int>> = ArrayList()
    val requestLog: MutableList<Int> = ArrayList()
    val notes: MutableList<Triple<Int, Boolean, Int>> = ArrayList()
    var kitPutRc: Int? = null
    var sessionBegins: Int = 0
    var sessionEnds: Int = 0
    @Volatile var bankBusy = false
    private var upload: ByteArray? = null
    private var began = false
    private var connected = true

    private fun reply(data: List<Int>) = BankReply(ok = true, data = data, rc = data.lastOrNull())

    override suspend fun connect(): DeviceSnapshot { connected = true; return snapshot() }
    override suspend fun disconnect() { connected = false }
    override suspend fun snapshot(): DeviceSnapshot = DeviceSnapshot(
        connected = connected,
        name = "FM-1 (virtual)",
        firmware = Fm1Firmware.LOOM8.id,
        version = "0.47",
        capabilities = Fm1Capabilities(
            buttons = true, encoders = true, keys = true, notes = true, transport = true, menuGuard = true,
            firmware = Fm1Firmware.LOOM8, stateText = true, master = true,
        ),
        page = "samples",
        lcp = true,
        lcpReason = "ok",
        transport = "usb",
    )
    override suspend fun drainEvents(): List<AssistantEvent> = emptyList()
    override suspend fun press(id: Int, down: Boolean): Boolean = true
    override suspend fun turn(encoder: Int, clicks: Int): Boolean = true
    override suspend fun master(value: Int): Boolean = true
    override suspend fun releaseAll() {}
    override suspend fun play(): Boolean = true
    override suspend fun stop(): Boolean = true
    override suspend fun setFirmware(fw: Fm1Firmware) {}
    override suspend fun beginBankSession() { sessionBegins++ }
    override suspend fun endBankSession() { sessionEnds++ }
    override suspend fun setBankBusy(busy: Boolean) { bankBusy = busy }

    override suspend fun midiNote(notes: List<MidiNoteSpec>, channel: Int, on: Boolean): DeviceResult {
        for (n in notes) this.notes += Triple(n.note, on, channel)
        return DeviceResult(ok = true)
    }

    override suspend fun midiRaw(bytes: ByteArray): DeviceResult {
        midiLog += bytes.map { it.toInt() and 0xFF }
        return DeviceResult(ok = true)
    }

    val midiLog = ArrayList<List<Int>>()

    override suspend fun bankRequest(cmd: Int, args: IntArray, timeoutMs: Long): BankReply {
        requestLog += cmd
        return when (cmd) {
            Bank.CMD_INFO -> reply(bankName.map { it.code } + 0)
            Bank.CMD_SINFO -> sinfo(args)
            Bank.CMD_READ -> read(args)
            Bank.CMD_ERASE -> { image = null; began = false; upload = null; reply(listOf(0, 0)) }
            Bank.CMD_BEGIN -> { began = true; upload = ByteArray(Bank.BANK_SIZE); reply(listOf(0, 0)) }
            Bank.CMD_WRITE -> write(args)
            Bank.CMD_HDR -> hdr(args)
            Bank.CMD_END -> end()
            Bank.CMD_KIT_NAMES -> kitNamesReply()
            Bank.CMD_KIT_GET -> kitGetReply(args)
            Bank.CMD_KIT_PUT -> kitPutReply(args)
            else -> BankReply(false, error = "virtual: неизвестная команда $cmd")
        }
    }

    private fun sinfo(args: IntArray): BankReply {
        val img = image
        val h = img?.let { Bank.parseHeader(it.copyOfRange(0, Bank.HDR_USED)) }
        val count = h?.count ?: 0
        val from = args.getOrElse(0) { 0 }.coerceAtLeast(0)
        val k = maxOf(0, minOf(12, count - from))
        val usedKb = ((h?.dataLen ?: 0) + 1023) / 1024
        val out = ArrayList<Int>()
        out.add(2)
        out.add(200 and 0x7F); out.add((200 shr 7) and 0x7F)
        out.add(usedKb and 0x7F); out.add((usedKb shr 7) and 0x7F)
        out.add(count); out.add(from); out.add(k)
        for (i in from until from + k) {
            val e = h!!.entries[i]
            for (c in e.name) out.add(c.code and 0x7F)
            out.add(0)
            for (v in intArrayOf(e.rate, e.n)) {
                out.add(v and 0x7F); out.add((v shr 7) and 0x7F); out.add((v shr 14) and 0x7F)
            }
        }
        return reply(out)
    }

    private fun read(args: IntArray): BankReply {
        val off = args[1] + (args[2] shl 7) + (args[3] shl 14)
        val len = args[4] + (args[5] shl 7)
        val img = image ?: return reply(listOf(0, off and 0x7F, (off shr 7) and 0x7F, (off shr 14) and 0x7F, 1))
        if (off < 0 || len < 0 || off + len > img.size) return reply(listOf(0, off and 0x7F, (off shr 7) and 0x7F, (off shr 14) and 0x7F, 1))
        val packed = Bank.pack7(img.copyOfRange(off, off + len))
        val out = ArrayList<Int>()
        out.add(0); out.add(off and 0x7F); out.add((off shr 7) and 0x7F); out.add((off shr 14) and 0x7F); out.add(0)
        for (v in packed) out.add(v)
        return reply(out)
    }

    private fun write(args: IntArray): BankReply {
        if (!began || upload == null) return reply(listOf(0, 3))
        val off = args[1] + (args[2] shl 7) + (args[3] shl 14)
        val chunk = Bank.unpack7(args.drop(4))
        if (off < 0 || off + chunk.size > upload!!.size) return reply(listOf(0, 3))
        chunk.copyInto(upload!!, off)
        return reply(listOf(0, off and 0x7F, (off shr 7) and 0x7F, (off shr 14) and 0x7F, 0))
    }

    private fun hdr(args: IntArray): BankReply {
        if (!began || upload == null) return reply(listOf(0, args.getOrElse(1) { 0 }, 4))
        val chunk = Bank.unpack7(args.drop(2))
        val at = args.getOrElse(1) { 0 } * Bank.PART
        if (at < 0 || at + chunk.size > upload!!.size) return reply(listOf(0, args.getOrElse(1) { 0 }, 4))
        chunk.copyInto(upload!!, at)
        return reply(listOf(0, args.getOrElse(1) { 0 }, 0))
    }

    private fun end(): BankReply {
        val up = upload ?: return reply(listOf(0, 4))
        val h = Bank.parseHeader(up.copyOfRange(0, Bank.BANK_HDR))
        if (h == null || h.dataLen < 0 || Bank.BANK_HDR + h.dataLen > up.size) return reply(listOf(0, 5))
        val raw = up.copyOfRange(0, Bank.BANK_HDR + h.dataLen)
        val crc = Bank.crc32(raw.copyOfRange(Bank.BANK_HDR, raw.size))
        if (crc != h.crc) return reply(listOf(0, Bank.RC_CRC))
        image = raw
        began = false
        upload = null
        return reply(listOf(0, 0))
    }

    private fun kitNamesReply(): BankReply {
        val out = ArrayList<Int>()
        out.add(KitLayout.USER_KITS)
        for (i in 0 until KitLayout.USER_KITS) {
            val n = kitNames.getOrElse(i) { "" }
            for (c in n) out.add(c.code and 0x7F)
            out.add(0)
        }
        return reply(out)
    }

    private fun kitGetReply(args: IntArray): BankReply {
        val slot = args.getOrElse(0) { -1 }
        val lay = layout ?: return reply(listOf(slot and 0x7F, 1))
        if (slot !in 0 until KitLayout.USER_KITS) return reply(listOf(slot and 0x7F, 1))
        val img = kitImages[slot] ?: return reply(listOf(slot, 1))
        if (img.size != lay.kitLen) return reply(listOf(slot, 1))
        val fmt = lay.format
        val out = ArrayList<Int>()
        out.add(slot); out.add(0)
        out.add(fmt and 0x7F); out.add((fmt shr 7) and 0x7F)
        for (v in Bank.pack7(img)) out.add(v)
        return reply(out)
    }

    private fun kitPutReply(args: IntArray): BankReply {
        val slot = args.getOrElse(0) { -1 }
        val lay = layout ?: return reply(listOf(slot and 0x7F, 9))
        if (slot !in 0 until KitLayout.USER_KITS) return reply(listOf(slot and 0x7F, 1))
        val img = Bank.unpack7(args.drop(3))
        kitPutLog += slot to args.getOrElse(1) { 0 }
        val rc = kitPutRc ?: when {
            img.size != lay.kitLen -> 1
            (img[0].toInt() and 0xFF) == 0 -> 5
            else -> 0
        }
        if (rc == 0) {
            kitImages[slot] = img
            val nm = StringBuilder()
            for (i in 0 until lay.nameLen) {
                val c = img[i].toInt() and 0x7F
                if (c == 0) break
                if (c in 32..126) nm.append(c.toChar())
            }
            kitNames[slot] = nm.toString().trim()
        }
        return reply(listOf(slot, rc))
    }

    /** User sample bank items currently stored (for assertions in tests/host e2e). */
    fun bankItems(): List<BankItem> = image?.let { Bank.keptOf(it) } ?: emptyList()
}
