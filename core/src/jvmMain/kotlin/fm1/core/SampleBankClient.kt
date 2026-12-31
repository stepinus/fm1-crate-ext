package fm1.core

import fm1.core.Bank.BankItem
import kotlin.math.min

class BankProtocolError(message: String) : Exception(message)

data class BankDeviceInfo(val name: String, val isCard: Boolean)

data class BankSnapshot(
    val info: BankDeviceInfo?,
    val sinfo: Bank.Sinfo,
    val image: ByteArray?,
    val header: Bank.BankHeader?,
    val items: List<BankItem>,
    val freeBytes: Int?,
    val dataLen: Int,
)

data class BankProgress(val stage: String, val done: Int, val total: Int)

/** Whole-bank protocol driver on top of [AssistantDevice.bankRequest] (frames/rc per loom_samples.js). */
class BankClient(private val device: AssistantDevice) {

    private fun ascii(data: List<Int>, max: Int = 64): String {
        val sb = StringBuilder()
        for (b in data.take(max)) {
            if (b == 0) break
            if (b in 32..126) sb.append(b.toChar())
        }
        return sb.toString()
    }

    /** Runs a device operation inside a bank session so the controller suppresses poll traffic and LCP meanwhile. */
    private suspend fun <T> session(block: suspend () -> T): T {
        device.beginBankSession()
        try {
            return block()
        } finally {
            device.endBankSession()
        }
    }

    suspend fun info(): BankDeviceInfo = session {
        val r = device.bankRequest(Bank.CMD_INFO, intArrayOf(), 3000)
        if (!r.ok) throw BankProtocolError(r.error ?: "INFO: нет ответа от сэмпл-банка")
        val name = ascii(r.data).trim()
        BankDeviceInfo(name, name.startsWith("LOOM-8 SD"))
    }

    suspend fun sinfo(): Bank.Sinfo = session {
        val entries = ArrayList<Bank.SinfoEntry>()
        var base: Bank.Sinfo? = null
        var expected = -1
        var from = 0
        var windows = 0
        // k is at most 12 per reply; count is the total entries (user + factory, <=45). Read every window
        // until all `count` entries arrived; an empty window or a cap means the bank is damaged, never "partially fine".
        while (true) {
            if (windows++ >= MAX_SINFO_WINDOWS) throw BankProtocolError("SINFO: банк не вернул все $expected записей за $MAX_SINFO_WINDOWS окон (получено ${entries.size})")
            val r = device.bankRequest(Bank.CMD_SINFO, intArrayOf(from), 3000)
            if (!r.ok) throw BankProtocolError(r.error ?: "SINFO: нет ответа от сэмпл-банка")
            val s = Bank.parseSinfo(r.data) ?: throw BankProtocolError("SINFO: некорректный ответ банка")
            if (r.data[0] != 2) throw BankProtocolError("SINFO: протокол банка v${r.data[0]} не поддерживается (нужен v2)")
            if (base == null) {
                base = s
                expected = s.count
                from = s.from
            } else if (s.count != expected || s.from != from) {
                throw BankProtocolError("SINFO: окна не совпадают (count ${s.count} вместо $expected, from ${s.from} вместо $from)")
            }
            if (s.k <= 0) {
                if (entries.size < expected) throw BankProtocolError("SINFO: банк вернул ${entries.size} записей из $expected (окно k=0)")
                break
            }
            entries.addAll(s.entries)
            if (entries.size >= expected) break
            if (s.entries.size < s.k) throw BankProtocolError("SINFO: окно $from заявлено k=${s.k}, разобрано ${s.entries.size} записей")
            from += s.k
        }
        val b = base ?: throw BankProtocolError("SINFO: пустой ответ банка")
        if (entries.size != expected) throw BankProtocolError("SINFO: банк вернул ${entries.size} записей вместо $expected")
        b.copy(entries = entries)
    }

    suspend fun readBytes(off: Int, len: Int, onChunk: ((Int, Int) -> Unit)? = null): ByteArray = session {
        val out = ByteArray(len)
        var done = 0
        while (done < len) {
            val n = min(Bank.READ_MAX, len - done)
            val o = off + done
            val args = intArrayOf(
                0, o and 0x7F, (o shr 7) and 0x7F, (o shr 14) and 0x7F,
                n and 0x7F, (n shr 7) and 0x7F,
            )
            var lastError = "READ: нет ответа от сэмпл-банка"
            var got: List<Int>? = null
            var tries = 0
            while (tries < 3 && got == null) {
                tries++
                val r = device.bankRequest(Bank.CMD_READ, args, 3000)
                if (!r.ok) {
                    lastError = r.error ?: "READ: ошибка"
                    if (r.timeout) continue
                    throw BankProtocolError(lastError)
                }
                if (r.data.size < 5) throw BankProtocolError("READ: короткий ответ банка (${r.data.size} байт)")
                val rc = r.data[4]
                if (rc != 0) {
                    val why = when (rc) {
                        4 -> "FM-1 сейчас занят записью своих сэмплов (rc 4)"
                        1 -> "не удалось прочитать по этому адресу (rc 1)"
                        else -> "ошибка чтения банка (rc $rc: ${Bank.rcText(rc)})"
                    }
                    throw BankProtocolError(why)
                }
                val b = Bank.unpack7(r.data.drop(5))
                if (b.size < n) throw BankProtocolError("READ: банк вернул ${b.size} байт вместо $n")
                got = b.copyOfRange(0, n).map { it.toInt() and 0xFF }
            }
            val chunk = got ?: throw BankProtocolError(lastError)
            for (i in 0 until n) out[done + i] = chunk[i].toByte()
            done += n
            onChunk?.invoke(done, len)
        }
        out
    }

    data class ReadResult(val image: ByteArray?, val header: Bank.BankHeader?, val items: List<BankItem>, val dataLen: Int)

    suspend fun readBank(onProgress: ((Int, Int) -> Unit)? = null): ReadResult = session {
        val s = sinfo()
        if (s.count == 0) return@session ReadResult(null, null, emptyList(), 0)
        val hdrBytes = readBytes(0, Bank.HDR_USED)
        val hdr = Bank.parseHeader(hdrBytes) ?: throw BankProtocolError("банк: заголовок не распознан")
        if (hdr.count != s.count)
            throw BankProtocolError("банк: заголовок описывает ${hdr.count} сэмплов, а SINFO — ${s.count}")
        // The bank's own size lives at header+16 (getUint32(16, true) in loom_samples.js); SINFO size KB is not
        // trusted for validation. A size outside the allowed range or too small for dataLen means a damaged bank.
        if (hdrBytes.size < 20) throw BankProtocolError("банк: заголовок короче 20 байт")
        val hdrSize = (hdrBytes[16].toLong() and 0xFF) or ((hdrBytes[17].toLong() and 0xFF) shl 8) or
            ((hdrBytes[18].toLong() and 0xFF) shl 16) or ((hdrBytes[19].toLong() and 0xFF) shl 24)
        if (hdrSize < Bank.BANK_HDR || hdrSize > BANK_SIZE_MAX)
            throw BankProtocolError("банк: размер банка из заголовка $hdrSize B вне допустимых ${Bank.BANK_HDR}..$BANK_SIZE_MAX B (банк повреждён)")
        val room = min(hdrSize, BANK_SIZE_MAX.toLong()).toInt() - Bank.BANK_HDR
        if (hdr.dataLen < 0 || hdr.dataLen > room)
            throw BankProtocolError("банк: размер данных ${hdr.dataLen} B не помещается в размер банка из заголовка ${hdrSize} B (место под данные $room B)")
        val data = readBytes(Bank.BANK_HDR, hdr.dataLen) { d, t ->
            onProgress?.invoke(d, t + Bank.HDR_USED)
        }
        val crc = Bank.crc32(data)
        if (crc != hdr.crc)
            throw BankProtocolError("банк: контрольная сумма не совпала (0x${crc.toString(16)} вместо 0x${hdr.crc.toString(16)})")
        val img = ByteArray(Bank.BANK_HDR + hdr.dataLen)
        hdrBytes.copyInto(img, 0, 0, min(hdrBytes.size, Bank.BANK_HDR))
        data.copyInto(img, Bank.BANK_HDR)
        ReadResult(img, hdr, Bank.keptOf(img), hdr.dataLen)
    }

    private suspend fun sendFrame(cmd: Int, args: IntArray, timeoutMs: Long, attempts: Int = 1): BankReply {
        var last: BankReply? = null
        for (i in 0 until attempts) {
            last = device.bankRequest(cmd, args, timeoutMs)
            if (!last.timeout) return last
            if (i + 1 < attempts) continue
        }
        return last!!
    }

    /**
     * Full upload as in loom_samples.js sendBank(img): BEGIN, WRITE pages, HDR parts, END. No ERASE is sent: the
     * bank is rebuilt in place by this sequence (ERASE is a separate destructive operation in the JS page and is
     * intentionally not exposed here).
     */
    suspend fun sendBank(image: ByteArray, planId: String, onProgress: ((BankProgress) -> Unit)? = null) = session {
        if (image.size <= Bank.BANK_HDR) throw BankProtocolError("банк: пустой образ для загрузки")
        val frames = Bank.uploadFrames(image)
        val total = frames.size
        fun prog(stage: String, done: Int) {
            onProgress?.invoke(BankProgress(stage, done, total))
        }
        prog("begin", 0)
        this.device.bankProgress(planId, "begin", 0, total)
        var done = 0
        for (fr in frames) {
            val attempts = if (fr.cmd == Bank.CMD_WRITE) 4 else 1
            val r = sendFrame(fr.cmd, fr.args, fr.timeoutMs, attempts)
            if (!r.ok) throw BankProtocolError("${fr.what}: ${r.error ?: "таймаут"}")
            val rc = r.data.lastOrNull() ?: 99
            if (rc != 0) {
                val at = if (fr.cmd == Bank.CMD_WRITE) " (на смещении ${fr.what})" else ""
                throw BankProtocolError("FM-1 не принял сэмплы: rc $rc — ${Bank.rcText(rc)}$at")
            }
            done++
            val stage = when (fr.cmd) {
                Bank.CMD_BEGIN -> "begin"
                Bank.CMD_WRITE -> "write"
                Bank.CMD_HDR -> "header"
                else -> "end"
            }
            prog(stage, done)
            this.device.bankProgress(planId, stage, done, total)
        }
    }

    companion object {
        /** Allowed bank size from header+16: 216 KB upper bound (loom_samples.js BANK_SIZE_MAX). */
        const val BANK_SIZE_MAX = 0x36000
        /** Hard cap on SINFO windows (k >= 1, count <= 45): prevents an endless/damaged loop. */
        const val MAX_SINFO_WINDOWS = 64
    }
}