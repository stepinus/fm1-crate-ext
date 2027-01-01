package fm1.core

/**
 * Kit protocol driver (KIT_PUT = 31, KIT_GET = 33, KIT_NAMES = 34) on top of [AssistantDevice.bankRequest],
 * ported from app/web/samples/kit.js and app/web/presets/presets.js:
 *  - KIT_NAMES: no args, reply [count(=8), name 0-terminated × count], retry 3 × 2000 ms;
 *  - KIT_GET: args [slot], reply [slot, rc, fmt & 127, (fmt >> 7) & 127, packed…], retry 3 × 3000 ms;
 *    null when the slot is empty (rc 1), the format is outside 18..layout.format, the image is not
 *    layout.kitLen bytes or its name is empty;
 *  - KIT_PUT: args [slot, fmt & 127, (fmt >> 7) & 127, ...pack7(image)], single request with 5000 ms,
 *    returns LOOM-8's rc (0 = saved, 1 size/slot, 3 write, 5 not a kit, 9 newer format; 99 = malformed reply).
 * Every call runs inside one bank session (beginBankSession/endBankSession) like [BankClient].
 */
class KitClient(private val device: AssistantDevice, private val layout: KitLayout) {

    private suspend fun <T> session(block: suspend () -> T): T {
        device.beginBankSession()
        try {
            return block()
        } finally {
            device.endBankSession()
        }
    }

    private suspend fun request(cmd: Int, args: IntArray, ms: Long, tries: Int): BankReply {
        var last: BankReply? = null
        repeat(tries) {
            val r = device.bankRequest(cmd, args, ms)
            if (r.ok) return r
            last = r
            // Like link.retry: a timeout is retried, any other error is reported at once.
            if (!r.timeout) throw BankProtocolError(r.error ?: "сэмпл-банк: ошибка (cmd $cmd)")
        }
        throw BankProtocolError(last?.error ?: "FM-1 не отвечает (cmd $cmd)")
    }

    /** Names of the 8 user kits K1..K8 ("" for an empty slot). */
    suspend fun kitNames(): List<String> = session {
        val r = request(Bank.CMD_KIT_NAMES, intArrayOf(), 2000, 3)
        val d = r.data
        if (d.isEmpty()) throw BankProtocolError("KIT_NAMES: пустой ответ FM-1")
        val count = d[0].coerceIn(0, 64)
        val out = ArrayList<String>(count)
        var p = 1
        for (i in 0 until count) {
            val sb = StringBuilder()
            while (p < d.size && d[p] != 0) {
                val c = d[p] and 0x7F
                if (c in 32..126) sb.append(c.toChar())
                p++
            }
            if (p < d.size && d[p] == 0) p++
            out.add(sb.toString().trim())
        }
        out
    }

    /** Reads user kit [slot] (0..7) as an image, or null when empty / old format / malformed (kit.js getKit). */
    suspend fun kitGet(slot: Int): KitImage? = session {
        require(slot in 0 until KitLayout.USER_KITS) { "slot $slot outside 0..${KitLayout.USER_KITS - 1}" }
        val r = request(Bank.CMD_KIT_GET, intArrayOf(slot), 3000, 3)
        val d = r.data
        if (d.size <= 4 || d.getOrElse(1) { 1 } != 0) return@session null
        val fmt = d[2] or (d[3] shl 7)
        val imgBytes = Bank.unpack7(d.drop(4))
        if (fmt < KitLayout.MIN_READ_FORMAT || fmt > layout.format) return@session null
        if (imgBytes.size != layout.kitLen) return@session null
        if ((imgBytes[0].toInt() and 0xFF) == 0) return@session null
        KitImage.parse(imgBytes, layout)
    }

    /** Sends [image] to user kit [slot] (0..7); returns LOOM-8's rc (0 = saved) or 99 for a malformed reply. */
    suspend fun kitPut(slot: Int, image: KitImage): Int = session {
        require(slot in 0 until KitLayout.USER_KITS) { "slot $slot outside 0..${KitLayout.USER_KITS - 1}" }
        val fmt = layout.format
        val args = intArrayOf(slot, fmt and 0x7F, (fmt shr 7) and 0x7F) + Bank.pack7(image.toBytes())
        val r = request(Bank.CMD_KIT_PUT, args, 5000, 1)
        if (r.data.size < 2) 99 else r.data[1]
    }

    /** Sends raw kit bytes (must be layout.kitLen long) to user kit [slot]. */
    suspend fun kitPut(slot: Int, image: ByteArray): Int = kitPut(slot, KitImage.of(image, layout))
}
