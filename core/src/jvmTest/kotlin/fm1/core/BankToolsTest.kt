package fm1.core

import ai.koog.agents.core.tools.ToolArgs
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
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** In-memory LOOM-8 bank endpoint for JVM tests: implements the F0 7D 46 4C protocol. */
class FakeBankDevice(
    var bankName: String = "LOOM-8 0.20.1",
    var isX0x: Boolean = false,
    var image: ByteArray? = null,
) : AssistantDevice {
    val log = ArrayList<Pair<Int, IntArray>>()
    var busy = false
    var sawBusy = false
    val progress = ArrayList<Triple<String, Int, Int>>()
    var eraseCount = 0
    var rcOverride: Int? = null          // rc returned in the last byte of any reply
    var endRc: Int? = null               // override rc of END only
    var writeTimeoutOnce = false
    private var timedOutWrite = false
    var readRc: Int? = null
    var sinfoWindow: Int = 2
    var sinfoTruncate: Boolean = false
    var tamperUploaded: ((ByteArray) -> ByteArray)? = null
    // ---- kits (KIT_NAMES=34, KIT_GET=33, KIT_PUT=31) ----
    val kitNames = Array(8) { "" }
    val kitImages = arrayOfNulls<ByteArray>(8)
    var kitPutRc: Int? = null
    /** Number of kit requests to answer with a timeout first (to check the 3-try retry). */
    var kitTimeoutsLeft = 0
    /** Format byte KIT_GET reports (21 normally; set < 18 to check the old-format refusal). */
    var kitGetFormat: Int = 21
    val requestTimeouts = ArrayList<Long>()
    val kitPutLog = ArrayList<Pair<Int, Int>>()   // slot, format
    var sessionDepth = 0
    var sessionBegins = 0
    var sessionEnds = 0
    var maxSessionDepth = 0
    var requestWithoutSession = 0
    var sawSessionActive = false
    private var upload: ByteArray? = null
    private var began = false

    private fun reply(cmd: Int, data: List<Int>): BankReply = BankReply(ok = true, data = data, rc = data.lastOrNull())

    override suspend fun beginBankSession() {
        sessionDepth++
        sessionBegins++
        if (sessionDepth > maxSessionDepth) maxSessionDepth = sessionDepth
    }

    override suspend fun endBankSession() {
        sessionEnds++
        if (sessionDepth > 0) sessionDepth--
    }

    override suspend fun bankRequest(cmd: Int, args: IntArray, timeoutMs: Long): BankReply {
        if (isX0x) return BankReply(false, error = "сэмпл-банк недоступен: нужна прошивка LOOM-8 (x0x)")
        if (sessionDepth > 0) sawSessionActive = true else requestWithoutSession++
        log.add(cmd to args)
        requestTimeouts.add(timeoutMs)
        if (cmd == Bank.CMD_INFO) return reply(cmd, bankName.map { it.code } + 0)
        if (cmd == Bank.CMD_SINFO) {
            val img = image
            val h = img?.let { Bank.parseHeader(it.copyOfRange(0, Bank.HDR_USED)) }
            val count = h?.count ?: 0
            val from = args.getOrElse(0) { 0 }
            val k = if (sinfoTruncate) 0 else maxOf(0, minOf(sinfoWindow, count - from))
            val usedKb = ((h?.dataLen ?: 0) + 1023) / 1024
            val out = ArrayList<Int>()
            out.add(2)
            out.add(200 and 0x7F); out.add((200 shr 7) and 0x7F)
            out.add(usedKb and 0x7F); out.add((usedKb shr 7) and 0x7F)
            out.add(count); out.add(from); out.add(k)
            for (i in from until from + k) {
                val e = h!!.entries[i]
                for (c in e.name) out.add(c.code)
                out.add(0)
                for (v in intArrayOf(e.rate, e.n)) {
                    out.add(v and 0x7F); out.add((v shr 7) and 0x7F); out.add((v shr 14) and 0x7F)
                }
            }
            return reply(cmd, out)
        }
        if (cmd == Bank.CMD_READ) {
            val off = args[1] + (args[2] shl 7) + (args[3] shl 14)
            val len = args[4] + (args[5] shl 7)
            val rc = readRc
            if (rc != null) {
                return reply(cmd, listOf(0, off and 0x7F, (off shr 7) and 0x7F, (off shr 14) and 0x7F, rc))
            }
            val img = image ?: return reply(cmd, listOf(0, off and 0x7F, (off shr 7) and 0x7F, (off shr 14) and 0x7F, 1))
            if (off + len > img.size) return reply(cmd, listOf(0, off and 0x7F, (off shr 7) and 0x7F, (off shr 14) and 0x7F, 1))
            val packed = Bank.pack7(img.copyOfRange(off, off + len))
            val out = ArrayList<Int>()
            out.add(0); out.add(off and 0x7F); out.add((off shr 7) and 0x7F); out.add((off shr 14) and 0x7F); out.add(0)
            for (v in packed) out.add(v)
            return reply(cmd, out)
        }
        if (cmd == Bank.CMD_ERASE) {
            eraseCount++
            image = null
            began = false
            upload = null
            rcOverride?.let { return reply(cmd, listOf(0, it)) }
            return reply(cmd, listOf(0, 0))
        }
        if (cmd == Bank.CMD_BEGIN) {
            began = true
            upload = ByteArray(Bank.BANK_SIZE)
            return reply(cmd, listOf(0, rcOverride ?: 0))
        }
        if (cmd == Bank.CMD_WRITE) {
            if (!began || upload == null) return reply(cmd, listOf(0, 3))
            if (writeTimeoutOnce && !timedOutWrite) {
                timedOutWrite = true
                return BankReply(false, timeout = true, error = "timeout")
            }
            rcOverride?.let { return reply(cmd, listOf(0, it)) }
            val off = args[1] + (args[2] shl 7) + (args[3] shl 14)
            val chunk = Bank.unpack7(args.drop(4))
            chunk.copyInto(upload!!, off)
            return reply(cmd, listOf(0, off and 0x7F, (off shr 7) and 0x7F, (off shr 14) and 0x7F, 0))
        }
        if (cmd == Bank.CMD_HDR) {
            if (!began || upload == null) return reply(cmd, listOf(0, args[1], 4))
            val chunk = Bank.unpack7(args.drop(2))
            chunk.copyInto(upload!!, args[1] * Bank.PART)
            return reply(cmd, listOf(0, args[1], 0))
        }
        if (cmd == Bank.CMD_END) {
            endRc?.let { return reply(cmd, listOf(0, it)) }
            val up = upload ?: return reply(cmd, listOf(0, 4))
            val h = Bank.parseHeader(up.copyOfRange(0, Bank.BANK_HDR))
            if (h == null || h.dataLen < 0 || Bank.BANK_HDR + h.dataLen > up.size) return reply(cmd, listOf(0, 5))
            val raw = up.copyOfRange(0, Bank.BANK_HDR + h.dataLen)
            val crc = Bank.crc32(raw.copyOfRange(Bank.BANK_HDR, raw.size))
            if (crc != h.crc) return reply(cmd, listOf(0, Bank.RC_CRC))
            image = tamperUploaded?.invoke(raw) ?: raw
            began = false
            return reply(cmd, listOf(0, 0))
        }
        if (cmd == Bank.CMD_KIT_NAMES) {
            if (kitTimeoutsLeft > 0) { kitTimeoutsLeft--; return BankReply(false, timeout = true, error = "timeout") }
            val out = ArrayList<Int>()
            out.add(8)
            for (n in kitNames) { out.addAll(n.take(11).map { it.code }); out.add(0) }
            return reply(cmd, out)
        }
        if (cmd == Bank.CMD_KIT_GET) {
            if (kitTimeoutsLeft > 0) { kitTimeoutsLeft--; return BankReply(false, timeout = true, error = "timeout") }
            val slot = args.getOrElse(0) { 0 }
            val img = kitImages.getOrNull(slot)
            if (img == null) return reply(cmd, listOf(slot, 1))
            val fmt = kitGetFormat
            val out = ArrayList<Int>()
            out.add(slot); out.add(0); out.add(fmt and 0x7F); out.add((fmt shr 7) and 0x7F)
            for (v in Bank.pack7(img)) out.add(v)
            return reply(cmd, out)
        }
        if (cmd == Bank.CMD_KIT_PUT) {
            if (kitTimeoutsLeft > 0) { kitTimeoutsLeft--; return BankReply(false, timeout = true, error = "timeout") }
            val slot = args.getOrElse(0) { 127 }
            val fmt = if (args.size > 2) args[1] or (args[2] shl 7) else 0
            kitPutLog.add(slot to fmt)
            val img = if (args.size > 3) Bank.unpack7(args.drop(3)) else ByteArray(0)
            val rc = kitPutRc ?: when {
                slot !in 0..7 || img.size != 343 -> 1
                fmt < 8 -> 9
                (img[12].toInt() and 0xFF) != 8 -> 5
                img[0].toInt() == 0 -> 5
                else -> 0
            }
            if (rc == 0) {
                kitImages[slot] = img
                val nm = StringBuilder()
                for (i in 0 until 12) { val c = img[i].toInt() and 0xFF; if (c == 0) break; if (c in 32..126) nm.append(c.toChar()) }
                kitNames[slot] = nm.toString().trim()
            }
            return reply(cmd, listOf(slot, rc))
        }
        return BankReply(false, error = "unknown bank cmd $cmd")
    }

    override suspend fun setBankBusy(busy: Boolean) { this.busy = busy; if (busy) sawBusy = true }
    override suspend fun bankProgress(planId: String, stage: String, done: Int, total: Int) {
        progress.add(Triple(stage, done, total))
    }

    override suspend fun connect(): DeviceSnapshot = snapshot()
    override suspend fun disconnect() {}
    override suspend fun snapshot(): DeviceSnapshot =
        DeviceSnapshot(connected = true, name = bankName, firmware = if (isX0x) "x0x" else "loom8", version = "0.20.1", source = "sr")
    override suspend fun drainEvents(): List<AssistantEvent> = emptyList()
    override suspend fun press(id: Int, down: Boolean): Boolean = true
    override suspend fun turn(encoder: Int, clicks: Int): Boolean = true
    override suspend fun master(value: Int): Boolean = true
    override suspend fun releaseAll() {}
    override suspend fun play(): Boolean = true
    override suspend fun stop(): Boolean = true
    override suspend fun setFirmware(fw: Fm1Firmware) {}
}

class BankToolsTest {
    private val tmpRoot: File by lazy {
        File("build/bank-test-inbox-" + UUID.randomUUID().toString().take(8)).also { it.mkdirs() }
    }
    private fun wavFile(name: String, rate: Int = 22050, frames: Int = 800): File {
        val data = ByteArray(frames * 2)
        for (i in 0 until frames) {
            val v = (8000 * sin(2 * PI * 440 * i / rate)).roundToInt().coerceIn(-32768, 32767)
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

    private fun sampleItem(name: String, frames: Int = 800, rate: Int = 22050, flags: Int = 0): BankItem =
        Bank.BankItem(name = name, samples = IntArray(frames) { (8000 * sin(2 * PI * 330 * it / rate)).roundToInt() }, root = 60, bars = 0, rate = rate, flags = flags)

    private fun hex(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    private fun set(dev: FakeBankDevice, max: Int = 100) = AssistantToolSet(dev, maxOps = max, bankInbox = tmpRoot)

    @Test
    fun infoReadAndX0x() = runBlocking {
        wavFile("sine.wav")
        val dev = FakeBankDevice(image = Bank.userBank(listOf(sampleItem("warm pad"), sampleItem("zap"))))
        val s = set(dev)
        val info = s.bankInfo.execute(ToolArgs.Empty())
        assertTrue(info.contains("\"device\":\"LOOM-8 0.20.1\""), info)
        assertTrue(info.contains("\"samples\":2"), info)
        assertTrue(info.contains("warm pad"), info)
        val read = s.bankRead.execute(ToolArgs.Empty())
        assertTrue(read.contains("\"samples\":2"), read)
        assertTrue(read.contains("\"name\":\"warm pad\""), read)
        assertTrue(read.contains("\"free_bytes\":"), read)
        assertTrue(read.contains("\"slot\":1"), read)
        // empty bank
        val empty = FakeBankDevice(image = null)
        assertTrue(set(empty).bankRead.execute(ToolArgs.Empty()).contains("\"empty\":true"))
        // x0x honestly unsupported
        val x = FakeBankDevice(isX0x = true)
        val xo = set(x).bankInfo.execute(ToolArgs.Empty())
        assertTrue(xo.contains("сэмпл-банк недоступен"), xo)
        // READ rc4 -> honest message
        val badRead = FakeBankDevice(image = Bank.userBank(listOf(sampleItem("A")))).also { it.readRc = 4 }
        val rr = set(badRead).bankRead.execute(ToolArgs.Empty())
        assertTrue(rr.contains("rc 4") && rr.contains("занят записью"), rr)
    }

    @Test
    fun stagedListShowsMetadataAndUnsupportedFiles() = runBlocking {
        wavFile("kick C2.wav", rate = 44100, frames = 4410)
        File(tmpRoot, "notes.txt").writeText("x")
        val s = set(FakeBankDevice())
        val r = s.bankListStaged.execute(ToolArgs.Empty())
        assertTrue(r.contains("\"count\":2"), r)
        assertTrue(r.contains("\"file\":\"kick C2.wav\""), r)
        assertTrue(r.contains("\"rate\":44100"), r)
        assertTrue(r.contains("\"channels\":1"), r)
        assertTrue(r.contains("\"bits\":16"), r)
        assertTrue(r.contains("\"duration_s\":0.1"), r)
        assertTrue(r.contains("not WAV"), r)
    }

    @Test
    fun planAddDoesNotTouchDeviceAndCommitRequiresConfirm() = runBlocking {
        wavFile("sine.wav")
        val dev = FakeBankDevice(image = Bank.userBank(listOf(sampleItem("base"))))
        val before = dev.image!!.copyOf()
        val s = set(dev)
        val plan = s.bankPlanAdd.execute(Fm1BankPlanAddArgs(file = "sine.wav", name = "sine"))
        assertTrue(plan.contains("\"planned\":true"), plan)
        val id = Regex("\"plan_id\":\"([^\"]+)\"").find(plan)!!.groupValues[1]
        assertTrue(plan.contains("sine") && plan.contains("base"), plan)
        assertTrue(plan.contains("warnings"), plan)
        // planning only reads: no ERASE/BEGIN/WRITE/HDR/END
        assertTrue(dev.log.none { it.first in setOf(Bank.CMD_ERASE, Bank.CMD_BEGIN, Bank.CMD_WRITE, Bank.CMD_HDR, Bank.CMD_END) }, dev.log.map { it.first }.toString())
        assertContentEquals(before, dev.image)
        // path traversal / missing / non-WAV refused
        val bad = s.bankPlanAdd.execute(Fm1BankPlanAddArgs(file = "../sine.wav"))
        assertTrue(bad.contains("plain file name"), bad)
        assertTrue(s.bankPlanAdd.execute(Fm1BankPlanAddArgs(file = "notes.txt")).contains("error"))
        assertTrue(s.bankPlanAdd.execute(Fm1BankPlanAddArgs(file = "missing.wav")).contains("not found"))
        // commit without confirm refused, no writes, plan still usable
        val no = s.bankCommit.execute(Fm1BankCommitArgs(planId = id, confirm = false))
        assertTrue(no.contains("\"committed\":false"), no)
        assertTrue(no.contains("confirm=false"), no)
        assertEquals(0, dev.eraseCount)
        assertTrue(dev.log.none { it.first == Bank.CMD_ERASE })
        // unknown plan id
        assertTrue(s.bankCommit.execute(Fm1BankCommitArgs("nope", true)).contains("не найден"))
        // confirm=true performs upload (BEGIN→WRITE→HDR→END, NO ERASE) + full readback
        val ok = s.bankCommit.execute(Fm1BankCommitArgs(planId = id, confirm = true))
        assertTrue(ok.contains("\"committed\":true"), ok)
        assertTrue(ok.contains("\"readback_warning\"").not(), ok)
        assertTrue(ok.contains("\"samples\":2"), ok)
        assertEquals(0, dev.eraseCount)
        val cmds = dev.log.map { it.first }
        assertTrue(cmds.none { it == Bank.CMD_ERASE }, cmds.toString())
        assertTrue(cmds.containsAll(listOf(Bank.CMD_BEGIN, Bank.CMD_WRITE, Bank.CMD_HDR, Bank.CMD_END)))
        assertEquals(6, cmds.count { it == Bank.CMD_HDR })
        val beginAt = cmds.indexOf(Bank.CMD_BEGIN)
        val endAt = cmds.indexOf(Bank.CMD_END)
        assertTrue(beginAt in 0 until endAt, "BEGIN before END")
        assertTrue(cmds.subList(beginAt, endAt).none { it == Bank.CMD_SINFO || it == Bank.CMD_READ }, "no SINFO/READ during upload")
        assertTrue(dev.sawBusy && !dev.busy)
        assertTrue(dev.progress.any { it.first == "write" } && dev.progress.any { it.first == "done" })
        assertTrue(dev.progress.none { it.first == "erase" }, dev.progress.toString())
        val total = dev.progress.first { it.first == "begin" }.third
        assertTrue(total >= 9 && dev.progress.filter { it.first in setOf("begin", "write", "header", "end") }.all { it.third == total }, dev.progress.toString())
        val after = Bank.keptOf(dev.image!!)
        assertEquals(2, after.size)
        assertEquals("sine", after[1].name)
        // plan id is single-use
        val again = s.bankCommit.execute(Fm1BankCommitArgs(planId = id, confirm = true))
        assertTrue(again.contains("не найден или уже использован"), again)
    }

    @Test
    fun removeReplaceAndLimits() = runBlocking {
        wavFile("new.wav", frames = 600)
        val base = listOf(sampleItem("kick"), sampleItem("factory pad", frames = 400, flags = Bank.E_FACTORY).copy(root = 48))
        val dev = FakeBankDevice(image = Bank.userBank(base))
        val s = set(dev)
        // remove factory warns; abort clears plan
        val pf = s.bankPlanRemove.execute(Fm1BankPlanRemoveArgs(slot = 1))
        assertTrue(pf.contains("factory-слот"), pf)
        val aid = Regex("\"plan_id\":\"([^\"]+)\"").find(pf)!!.groupValues[1]
        val ab = s.bankAbort.execute(Fm1BankAbortArgs(aid))
        assertTrue(ab.contains("\"cleared_plans\":1"), ab)
        assertTrue(s.bankCommit.execute(Fm1BankCommitArgs(aid, true)).contains("не найден"))
        // remove by name (user slot), commit
        val pr = s.bankPlanRemove.execute(Fm1BankPlanRemoveArgs(name = "kick"))
        assertTrue(pr.contains("\"planned\":true") && pr.contains("factory pad"), pr)
        val rid = Regex("\"plan_id\":\"([^\"]+)\"").find(pr)!!.groupValues[1]
        val rc1 = s.bankCommit.execute(Fm1BankCommitArgs(rid, true))
        assertTrue(rc1.contains("\"committed\":true"), rc1)
        assertEquals(1, Bank.keptOf(dev.image!!).size)
        assertEquals("factory pad", Bank.keptOf(dev.image!!)[0].name)
        // replacing a factory slot is refused by default (factory sample would be lost permanently)
        val refused = s.bankPlanReplace.execute(Fm1BankPlanReplaceArgs(slot = 0, file = "new.wav"))
        assertTrue(refused.contains("error") && refused.contains("factory-слот") && refused.contains("allow_factory_replace"), refused)
        assertTrue(refused.contains("\"planned\":true").not(), refused)
        // explicit allow_factory_replace=true plans it, with warning
        val prp = s.bankPlanReplace.execute(Fm1BankPlanReplaceArgs(slot = 0, file = "new.wav", allowFactoryReplace = true))
        assertTrue(prp.contains("\"planned\":true"), prp)
        assertTrue(prp.contains("factory pad") && prp.contains("безвозвратно"), prp)
        val pid = Regex("\"plan_id\":\"([^\"]+)\"").find(prp)!!.groupValues[1]
        val rc2 = s.bankCommit.execute(Fm1BankCommitArgs(pid, true))
        assertTrue(rc2.contains("\"committed\":true"), rc2)
        val items = Bank.keptOf(dev.image!!)
        assertEquals("factory pad", items[0].name)
        assertEquals(48, items[0].root)
        assertEquals(600, items[0].n)
        // replace empty bank refused
        val empty = FakeBankDevice(image = null)
        assertTrue(set(empty).bankPlanReplace.execute(Fm1BankPlanReplaceArgs(slot = 0, file = "new.wav")).contains("банк пуст"))
        assertTrue(set(empty).bankPlanRemove.execute(Fm1BankPlanRemoveArgs(slot = 0)).contains("банк пуст"))
        // too long sample refused at plan time, device untouched
        val huge = File(tmpRoot, "huge.wav")
        // 2*2048*30000 samples of 16-bit ~ 40 s at 22050 -> ~450 KB ADPCM
        run {
            val rate = 22050
            val frames = 900_000
            val data = ByteArray(frames * 2)
            val out = java.io.ByteArrayOutputStream()
            fun ss(x: String) { out.write(x.toByteArray(Charsets.US_ASCII)) }
            fun u32(v: Int) { out.write(v and 255); out.write((v shr 8) and 255); out.write((v shr 16) and 255); out.write((v shr 24) and 255) }
            fun u16(v: Int) { out.write(v and 255); out.write((v shr 8) and 255) }
            ss("RIFF"); u32(36 + data.size); ss("WAVE"); ss("fmt "); u32(16); u16(1); u16(1); u32(rate); u32(rate * 2); u16(2); u16(16)
            ss("data"); u32(data.size); out.write(data)
            huge.writeBytes(out.toByteArray())
        }
        val big = FakeBankDevice(image = null).let { AssistantToolSet(it, maxOps = 100, bankInbox = tmpRoot) }
        val hugePlan = big.bankPlanAdd.execute(Fm1BankPlanAddArgs(file = "huge.wav"))
        assertTrue(hugePlan.contains("error") && hugePlan.contains("too long"), hugePlan)
        // 32 user slots + add -> 33 refused by limit
        val full = listOf(BankItem(name = "f0", samples = IntArray(8) { 100 }, rate = 22050)) +
            List(31) { BankItem(name = "u$it", samples = IntArray(8) { 100 }, rate = 22050) }
        val probe = listOf(BankItem(name = "f0", flags = 1, samples = IntArray(8) { 100 }, rate = 22050)) +
            List(32) { BankItem(name = "u$it", samples = IntArray(8) { 100 }, rate = 22050) }
        val okImage = Bank.userBank(probe)
        val limitDev = FakeBankDevice(image = okImage)
        val lim = AssistantToolSet(limitDev, maxOps = 100, bankInbox = tmpRoot)
        val limPlan = lim.bankPlanAdd.execute(Fm1BankPlanAddArgs(file = "new.wav"))
        assertTrue(limPlan.contains("error") && limPlan.contains("1..32"), limPlan)
    }

    @Test
    fun commitErrorsAreHonestAboutPossibleCorruption() = runBlocking {
        wavFile("sine.wav")
        // END rc 6 -> failure, bank not valid, message warns
        val dev = FakeBankDevice(image = Bank.userBank(listOf(sampleItem("Old"))))
        dev.endRc = Bank.RC_CRC
        val s = set(dev)
        val plan = s.bankPlanAdd.execute(Fm1BankPlanAddArgs(file = "sine.wav"))
        val id = Regex("\"plan_id\":\"([^\"]+)\"").groupValuesFix(plan)
        val fail = s.bankCommit.execute(Fm1BankCommitArgs(id, true))
        assertTrue(fail.contains("\"committed\":false"), fail)
        assertTrue(fail.contains("rc 6"), fail)
        assertTrue(fail.contains("мог остаться невалидным или пустым"), fail)
        assertTrue(!dev.busy)
        // upload was attempted (BEGIN...END) and device reports the old image because the fake only swaps on
        // a successful END; the warning about a possibly invalid/empty bank is still in the result
        assertTrue(dev.log.any { it.first == Bank.CMD_BEGIN && true } && dev.log.any { it.first == Bank.CMD_END })
        // write timeout once -> retried and succeeds
        val dev2 = FakeBankDevice(image = Bank.userBank(listOf(sampleItem("Old"))))
        dev2.writeTimeoutOnce = true
        val s2 = set(dev2)
        val plan2 = s2.bankPlanAdd.execute(Fm1BankPlanAddArgs(file = "sine.wav"))
        val id2 = Regex("\"plan_id\":\"([^\"]+)\"").groupValuesFix(plan2)
        val ok = s2.bankCommit.execute(Fm1BankCommitArgs(id2, true))
        assertTrue(ok.contains("\"committed\":true"), ok)
        // SD card refuses write, nothing erased
        val sd = FakeBankDevice(bankName = "LOOM-8 SD 1.0", image = Bank.userBank(listOf(sampleItem("Old"))))
        val ss = set(sd)
        val info = ss.bankInfo.execute(ToolArgs.Empty())
        assertTrue(info.contains("\"card\":true") && info.contains("\"writes_supported\":false"), info)
        val p = ss.bankPlanAdd.execute(Fm1BankPlanAddArgs(file = "sine.wav"))
        val sid = Regex("\"plan_id\":\"([^\"]+)\"").groupValuesFix(p)
        val sdfail = ss.bankCommit.execute(Fm1BankCommitArgs(sid, true))
        assertTrue(sdfail.contains("LOOM-8 SD") && sdfail.contains("не поддерживается"), sdfail)
        assertEquals(0, sd.eraseCount)
    }


    @Test
    fun bankSessionIsActiveForInfoReadAndPlanAndEndsAfterEachTool() = runBlocking {
        wavFile("sine.wav")
        val dev = FakeBankDevice(image = Bank.userBank(listOf(sampleItem("base"))))
        val s = set(dev)
        assertTrue(!dev.sawSessionActive && dev.sessionBegins == 0)
        s.bankInfo.execute(ToolArgs.Empty())
        assertTrue(dev.sawSessionActive && dev.sessionBegins > 0 && dev.sessionBegins == dev.sessionEnds && dev.sessionDepth == 0, "info session"
        )
        assertEquals(0, dev.requestWithoutSession, "every INFO/SINFO request runs inside a bank session")
        val b1 = dev.sessionBegins
        s.bankRead.execute(ToolArgs.Empty())
        assertTrue(dev.sessionBegins > b1 && dev.sessionBegins == dev.sessionEnds && dev.sessionDepth == 0, "read session")
        assertEquals(0, dev.requestWithoutSession, "every READ/SINFO request runs inside a bank session")
        val b2 = dev.sessionBegins
        val plan = s.bankPlanAdd.execute(Fm1BankPlanAddArgs(file = "sine.wav", name = "sine"))
        assertTrue(plan.contains("\"planned\":true"), plan)
        assertTrue(dev.sessionBegins > b2 && dev.sessionBegins == dev.sessionEnds && dev.sessionDepth == 0, "plan session")
        assertEquals(0, dev.requestWithoutSession, "plan readBank runs inside a bank session")
        // an error path also closes the session (finally)
        val bad = s.bankPlanAdd.execute(Fm1BankPlanAddArgs(file = "missing.wav"))
        assertTrue(bad.contains("not found"), bad)
        assertEquals(dev.sessionBegins, dev.sessionEnds, "session balanced after error")
        assertEquals(0, dev.sessionDepth)
        // lcp gate: while any bank session is open, quiet=true blocks poll/LCP; nested begin/end is refcounted
        val g = BankSessionGate()
        assertTrue(!g.active() && g.lcpAllowed(), "LCP allowed outside a bank session")
        g.begin(); g.begin()
        assertTrue(g.active() && g.depth() == 2, "nested bank sessions keep active")
        assertTrue(!g.lcpAllowed(), "LCP is blocked while a bank session is active")
        g.end()
        assertTrue(g.active() && !g.lcpAllowed(), "outer session still active and blocks LCP")
        g.end()
        assertTrue(!g.active() && g.depth() == 0 && g.lcpAllowed(), "all sessions closed: LCP allowed again")
        g.end()
        assertTrue(!g.active(), "unbalanced end cannot go negative")
        g.begin(); g.reset(); assertTrue(!g.active() && g.lcpAllowed(), "reset closes after link loss")
    }

    @Test
    fun sinfoPaginatesK1AndRefusesIncompleteEntries() = runBlocking {
        val five = listOf("a", "b", "c", "d", "e").map { sampleItem(it, frames = 32) }
        val img = Bank.userBank(five)
        val dev = FakeBankDevice(image = img).also { it.sinfoWindow = 1 }
        val s = set(dev)
        val read = s.bankRead.execute(ToolArgs.Empty())
        assertTrue(read.contains("\"samples\":5"), read)
        for (n in five) assertTrue(read.contains("\"name\":\"${n.name}\""), read)
        val sinfoCalls = dev.log.count { it.first == Bank.CMD_SINFO }
        assertEquals(5, sinfoCalls, "k=1 needs one SINFO window per entry")
        assertTrue(dev.log.filter { it.first == Bank.CMD_SINFO }.map { it.second[0] } == listOf(0, 1, 2, 3, 4), "windows advance by k")
        // incomplete window (k=0 before count) must be an error, never a silently partial list
        val broken = FakeBankDevice(image = img).also { it.sinfoTruncate = true }
        val err = set(broken).bankRead.execute(ToolArgs.Empty())
        assertTrue(err.contains("error") && err.contains("SINFO") && err.contains("k=0"), err)
        assertTrue(err.contains("\"samples\":5").not(), err)
    }

    @Test
    fun readBankValidatesHeaderSizeFieldNotSinfoSizeKb() = runBlocking {
        val img = Bank.userBank(listOf(sampleItem("base", frames = 800)))
        val corrupted = img.copyOf()
        putU32le(corrupted, 16, 2048L) // header says bank size 2048: no room for the data
        val dev = FakeBankDevice(image = corrupted)
        val r = set(dev).bankRead.execute(ToolArgs.Empty())
        assertTrue(r.contains("error") && r.contains("размер банка из заголовка") && r.contains("2048"), r)
        // absurd size above 0x36000 also rejected
        val huge = img.copyOf()
        putU32le(huge, 16, 0x40000L)
        val r2 = set(FakeBankDevice(image = huge)).bankRead.execute(ToolArgs.Empty())
        assertTrue(r2.contains("размер банка из заголовка") && r2.contains("вне допустимых"), r2)
        // intact image works even though SINFO reports its own sizeKb
        val ok = set(FakeBankDevice(image = img)).bankRead.execute(ToolArgs.Empty())
        assertTrue(ok.contains("\"samples\":1") && ok.contains("base"), ok)
    }

    @Test
    fun commitReadbackChecksHeaderEntriesAndFlags() = runBlocking {
        wavFile("sine.wav")
        val dev = FakeBankDevice(image = Bank.userBank(listOf(sampleItem("base"))))
        val s = set(dev)
        val plan = s.bankPlanAdd.execute(Fm1BankPlanAddArgs(file = "sine.wav", name = "sine"))
        val id = Regex("\"plan_id\":\"([^\"]+)\"").groupValuesFix(plan)
        // tamper the name in the first header entry after the upload passes END: data CRC still matches,
        // count/dataLen are unchanged, only entries differ -> must be a readback mismatch.
        dev.tamperUploaded = { raw -> raw.copyOf().also { it[Bank.ENT0] = (it[Bank.ENT0].toInt() xor 1).toByte() } }
        val res = s.bankCommit.execute(Fm1BankCommitArgs(id, true))
        assertTrue(res.contains("\"committed\":true"), res)
        assertTrue(res.contains("\"ok\":false") && res.contains("\"status\":\"readback_mismatch\""), res)
        assertTrue(res.contains("\"error\":\"readback mismatch") && res.contains("readback_warning"), res)
        assertTrue(res.contains("header.entries"), res)
        // tamper data length in header? covered by dataLen/count; tamper a flag byte in second entry
        val dev2 = FakeBankDevice(image = Bank.userBank(listOf(sampleItem("base"))))
        val s2 = set(dev2)
        val p2 = s2.bankPlanAdd.execute(Fm1BankPlanAddArgs(file = "sine.wav", name = "sine"))
        val id2 = Regex("\"plan_id\":\"([^\"]+)\"").groupValuesFix(p2)
        dev2.tamperUploaded = { raw -> raw.copyOf().also { it[Bank.ENT0 + Bank.ENT + 33] = (it[Bank.ENT0 + Bank.ENT + 33].toInt() xor 2).toByte() } }
        val res2 = s2.bankCommit.execute(Fm1BankCommitArgs(id2, true))
        assertTrue(res2.contains("\"ok\":false") && res2.contains("\"status\":\"readback_mismatch\"") && res2.contains("readback mismatch"), res2)
    }

    // Header padding past the entries (flash 0xFF on a real device) must not fail readback: the firmware
    // writes only up to SMP_ENT0 + count*SMP_ENT and never reads the rest of the 2 KiB header.
    @Test
    fun commitReadbackIgnoresUnusedHeaderPadding() = runBlocking {
        wavFile("sine.wav")
        val dev = FakeBankDevice(image = Bank.userBank(listOf(sampleItem("base"))))
        val s = set(dev)
        val plan = s.bankPlanAdd.execute(Fm1BankPlanAddArgs(file = "sine.wav", name = "sine"))
        val id = Regex("\"plan_id\":\"([^\"]+)\"").groupValuesFix(plan)
        dev.tamperUploaded = { raw ->
            raw.copyOf().also { img ->
                val used = Bank.ENT0 + (img[6].toInt() and 0xFF) * Bank.ENT
                for (i in used until Bank.BANK_HDR) img[i] = 0xFF.toByte()
            }
        }
        val ok = s.bankCommit.execute(Fm1BankCommitArgs(planId = id, confirm = true))
        assertTrue(ok.contains("\"ok\":true") && ok.contains("\"status\":\"ok\""), ok)
        assertTrue(ok.contains("\"readback_warning\"").not(), ok)
        // a real data byte still fails
        val dev2 = FakeBankDevice(image = Bank.userBank(listOf(sampleItem("base"))))
        val s2 = set(dev2)
        val p2 = s2.bankPlanAdd.execute(Fm1BankPlanAddArgs(file = "sine.wav", name = "sine"))
        val id2 = Regex("\"plan_id\":\"([^\"]+)\"").groupValuesFix(p2)
        dev2.tamperUploaded = { raw -> raw.copyOf().also { it[Bank.BANK_HDR + 5] = (it[Bank.BANK_HDR + 5].toInt() xor 0xFF).toByte() } }
        val bad = s2.bankCommit.execute(Fm1BankCommitArgs(planId = id2, confirm = true))
        assertTrue(bad.contains("\"status\":\"readback_mismatch\"") || bad.contains("\"status\":\"readback_failed\"") ||
            bad.contains("контрольная сумма") || bad.contains("readback mismatch"), bad)
    }

    @Test
    fun stagedFileOver64MbIsRefusedBeforeReadBytes() = runBlocking {
        val big = File(tmpRoot, "huge_sparse.wav")
        try {
            java.io.RandomAccessFile(big, "rw").use { it.setLength(64L * 1024 * 1024 + 1) }
            val dev = FakeBankDevice(image = null)
            val s = set(dev)
            val r = s.bankPlanAdd.execute(Fm1BankPlanAddArgs(file = "huge_sparse.wav"))
            assertTrue(r.contains("error") && r.contains("larger than 64 MB"), r)
            assertEquals(0, dev.log.size, "oversized file is refused before any device request")
            val listed = s.bankListStaged.execute(ToolArgs.Empty())
            assertTrue(listed.contains("larger than 64 MB"), listed)
        } finally {
            big.delete()
        }
    }

    @Test
    fun inboxOver256MbIsRefusedWithoutReadingFiles() = runBlocking {
        val files = (1..5).map { i -> File(tmpRoot, "big$i.wav").also { java.io.RandomAccessFile(it, "rw").use { r -> r.setLength(60L * 1024 * 1024) } } }
        try {
            val dev = FakeBankDevice(image = null)
            val s = set(dev)
            val plan = s.bankPlanAdd.execute(Fm1BankPlanAddArgs(file = "big1.wav"))
            assertTrue(plan.contains("error") && plan.contains("larger than 256 MB"), plan)
            assertEquals(0, dev.log.size, "inbox size is checked before any device request")
            val listed = s.bankListStaged.execute(ToolArgs.Empty())
            assertTrue(listed.contains("larger than 256 MB"), listed)
        } finally {
            files.forEach { it.delete() }
        }
    }

    @Test
    fun decodedPcmFramesLimitIsCheckedFromHeaderBeforeDecoding() = runBlocking {
        // 44-byte WAV header declaring 9,000,000 8-bit mono frames (9 MB of PCM would be decoded) but tiny file:
        // pre-check must reject from the header without allocating/reading PCM. (9M > MAX_DECODED_FRAMES=8M)
        val f = File(tmpRoot, "too_long.wav")
        val hdr = java.io.ByteArrayOutputStream()
        fun ss(x: String) = hdr.write(x.toByteArray(Charsets.US_ASCII))
        fun u32(v: Int) { hdr.write(v and 255); hdr.write((v shr 8) and 255); hdr.write((v shr 16) and 255); hdr.write((v shr 24) and 255) }
        fun u16(v: Int) { hdr.write(v and 255); hdr.write((v shr 8) and 255) }
        val declared = 9_000_000
        ss("RIFF"); u32(36 + declared); ss("WAVE"); ss("fmt "); u32(16); u16(1); u16(1); u32(22050); u32(22050); u16(1); u16(8)
        ss("data"); u32(declared)
        hdr.write(ByteArray(4)) // only a tiny actual payload; declared data size is what pre-check sees
        f.writeBytes(hdr.toByteArray())
        val dev = FakeBankDevice(image = null)
        val s = set(dev)
        val plan = s.bankPlanAdd.execute(Fm1BankPlanAddArgs(file = "too_long.wav"))
        assertTrue(plan.contains("error") && plan.contains("decoded PCM too long") && plan.contains("9000000"), plan)
        assertEquals(0, dev.log.size, "rejected before reading the WAV into memory")
        val listed = s.bankListStaged.execute(ToolArgs.Empty())
        assertTrue(listed.contains("decoded PCM too long"), listed)
        // at the limit exactly (8M frames) is not rejected by the pre-check
        val okFile = File(tmpRoot, "limit_ok.wav")
        val h2 = hdr.toByteArray()
        // rewrite declared frames to MAX_DECODED_FRAMES (8,000,000): patch data size at offset 40
        h2[40] = (8_000_000 and 255).toByte(); h2[41] = ((8_000_000 shr 8) and 255).toByte()
        h2[42] = ((8_000_000 shr 16) and 255).toByte(); h2[43] = ((8_000_000 shr 24) and 255).toByte()
        okFile.writeBytes(h2)
        try {
            val listed2 = set(FakeBankDevice()).bankListStaged.execute(ToolArgs.Empty())
            assertTrue(listed2.contains("\"file\":\"limit_ok.wav\"") && listed2.contains("\"error\"").not() || listed2.contains("\"file\":\"limit_ok.wav\""), listed2)
            // planAdd will decode the tiny actual payload and may fail later (no audio after truncation), but must NOT
            // fail with the pre-check "decoded PCM too long"; it should decode only the available bytes.
            val res = set(FakeBankDevice()).bankPlanAdd.execute(Fm1BankPlanAddArgs(file = "limit_ok.wav"))
            assertTrue(res.contains("decoded PCM too long").not(), res)
        } finally {
            okFile.delete()
        }
    }

    private fun putU32le(b: ByteArray, o: Int, v: Long) {
        b[o] = (v and 0xFF).toByte(); b[o + 1] = ((v shr 8) and 0xFF).toByte()
        b[o + 2] = ((v shr 16) and 0xFF).toByte(); b[o + 3] = ((v shr 24) and 0xFF).toByte()
    }

    private fun Regex.groupValuesFix(s: String): String = find(s)!!.groupValues[1]
}