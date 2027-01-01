package fm1.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** LOOM-8 sample bank image format (F0 7D 46 4C), ported byte-for-byte from app/web/samples/loom_samples.js. */
object Bank {
    const val BANK_SIZE = 0x32000        // 204800: two flash windows 0x1B000 + 0x17000
    const val BANK_HDR = 2048
    const val BANK_MAX_DATA = BANK_SIZE - BANK_HDR // 202752
    const val BANK_N = 32                // user entries
    const val NFENT = 13                 // factory entries
    const val NENT = BANK_N + NFENT      // 45 total
    const val BANK_VER = 3
    const val BLK = 128
    const val BLK_V2 = 64
    const val E_FACTORY = 0x01
    const val E_WT = 0x02
    const val WT_N = 128
    const val WT_RATE = 22050
    const val ENT0 = 64
    const val ENT = 40
    const val BANK_MAGIC = 0x504D534C   // "LSMP"
    const val NAME_LEN = 12
    const val BARS_MAX = 16
    const val HDR_USED = ENT0 + NENT * ENT // 1864: 64 + 45*40 (same as JS HDR_USED)
    const val PART = 320
    const val NPART = (HDR_USED + PART - 1) / PART // 6
    const val READ_MAX = 224
    const val CUT_MAX = 32
    const val CUT_MIN = 64
    const val LOOP_ROOT = 53
    const val NAME_MAX = NAME_LEN - 1    // 11
    const val REC_MARK = 0xF06

    val RATES = intArrayOf(11025, 16000, 22050, 32000)
    val AUTO = intArrayOf(22050, 16000, 11025)

    private val REGION_STARTS = intArrayOf(0, 0x1B000)
    private val REGION_LENS = intArrayOf(0x1B000, 0x17000)
    private val STARTS = intArrayOf(0, 0x1B000, BANK_SIZE)

    // ---- framing ----
    const val CMD_INFO = 1
    const val CMD_PING = 25
    const val CMD_SINFO = 15
    const val CMD_READ = 17
    const val CMD_BEGIN = 11
    const val CMD_ERASE = 14
    const val CMD_WRITE = 12
    const val CMD_HDR = 16
    const val CMD_END = 13
    // Kits (samples.c: SB_KPUT = 31, SB_UGET = 32, SB_KGET = 33, SB_KNAMES = 34; presets.js KIT_PUT/KIT_GET)
    /** Save a 7-bit-packed 343-byte kit image: args [slot, fmt & 127, (fmt >> 7) & 127, packed…], reply [slot, rc]. */
    const val CMD_KIT_PUT = 31
    /** Read one user kit: args [slot], reply [slot, rc, fmt & 127, (fmt >> 7) & 127, packed…]. */
    const val CMD_KIT_GET = 33
    /** Names of the 8 user kits (K1..K8): no args, reply [count, name 0-terminated × count]. */
    const val CMD_KIT_NAMES = 34
    const val RC_OK = 0
    const val RC_SIZE = 1
    const val RC_ERASING = 2
    const val RC_WRITING = 3
    const val RC_NOT_BEGUN = 4
    const val RC_HEADER = 5
    const val RC_CRC = 6
    const val RC_NO_SAMPLES = 7
    const val RC_MARK = 8

    fun rcText(rc: Int): String = when (rc) {
        1 -> "a size or offset"
        2 -> "erasing"
        3 -> "writing"
        4 -> "the bank not begun"
        5 -> "the header"
        6 -> "the data's check"
        7 -> "no samples"
        8 -> "a reserved mark"
        else -> "rc $rc"
    }

    const val REPLY_PREFIX = 0x7D
    const val REPLY_A = 0x46
    const val REPLY_B = 0x4C

    fun encodeRequest(cmd: Int, args: IntArray): ByteArray {
        val out = ByteArray(5 + args.size + 1)
        out[0] = 0xF0.toByte(); out[1] = 0x7D; out[2] = 0x46; out[3] = 0x4C; out[4] = cmd.toByte()
        for (i in args.indices) out[5 + i] = (args[i] and 0x7F).toByte()
        out[out.size - 1] = 0xF7.toByte()
        return out
    }

    data class BankFrame(val cmd: Int, val data: List<Int>)

    /** Parses a reply frame `F0 7D 46 4C cmd data... F7`; null when it is not a bank frame. */
    fun parseReply(frame: ByteArray): BankFrame? {
        if (frame.size < 6) return null
        if (frame[0].toInt() and 0xFF != 0xF0 || frame[1].toInt() and 0xFF != 0x7D ||
            frame[2].toInt() and 0xFF != 0x46 || frame[3].toInt() and 0xFF != 0x4C ||
            frame[frame.size - 1].toInt() and 0xFF != 0xF7) return null
        val cmd = frame[4].toInt() and 0xFF
        if (cmd <= 0) return null
        val data = ArrayList<Int>(frame.size - 6)
        for (i in 5 until frame.size - 1) data.add(frame[i].toInt() and 0x7F)
        return BankFrame(cmd, data)
    }

    // ---- 7-bit packing (pack7 in loom_samples.js) ----
    fun pack7(b: ByteArray): IntArray {
        val out = ArrayList<Int>(b.size + (b.size + 6) / 7)
        var i = 0
        while (i < b.size) {
            val n = min(7, b.size - i)
            var m = 0
            for (j in 0 until n) if ((b[i + j].toInt() and 0xFF) shr 7 and 1 != 0) m = m or (1 shl j)
            out.add(m)
            for (j in 0 until n) out.add(b[i + j].toInt() and 0x7F)
            i += 7
        }
        return out.toIntArray()
    }

    fun pack7(a: IntArray): IntArray {
        val b = ByteArray(a.size) { a[it].toByte() }
        return pack7(b)
    }

    fun unpack7(a: IntArray): ByteArray {
        val out = ArrayList<Byte>(a.size)
        var i = 0
        while (i < a.size) {
            val m = a[i++]
            var j = 0
            while (j < 7 && i < a.size) {
                out.add(((a[i++] or (((m shr j) and 1) shl 7)) and 0xFF).toByte())
                j++
            }
        }
        return out.toByteArray()
    }

    fun unpack7(a: List<Int>): ByteArray = unpack7(a.toIntArray())

    // ---- CRC-32 (zlib.crc32) ----
    private val crcTable = IntArray(256) { n ->
        var c = n
        for (k in 0 until 8) c = if (c and 1 != 0) 0xEDB88320.toInt() xor (c ushr 1) else c ushr 1
        c
    }

    fun crc32(b: ByteArray): Long {
        var c = -1
        for (x in b) c = crcTable[(c xor (x.toInt() and 0xFF)) and 0xFF] xor (c ushr 8)
        return (c xor -1).toLong() and 0xFFFFFFFFL
    }

    /** The points of [count] even slices (4/8/16/32), null when one would be too short (loom_samples.evenCuts). */
    fun evenCuts(count: Int, n: Int): IntArray? {
        if (count < 2) return null
        val c = IntArray(count) { k -> ((k.toLong() * 65536L) / count).toInt() }
        return if (cutsValid(c, n)) c else null
    }

    /** Length [resample] makes of n at sr for the rate to (loom_samples.resampledLength / sampleio.resampled_length). */
    fun resampledLength(n: Int, sr: Int, to: Int): Int {
        if (sr == to) return n
        if (n <= 1) return 0
        val len = if (to < sr) max(n, 2 * ceil(8.0 / (0.45 * to / sr)).toInt() + 1) else n
        return ceil((len - 1).toDouble() * to / sr).toInt()
    }

    /** A kept item resampled to a lower rate (loom_samples.atRateKept: one more ADPCM generation, level kept). */
    fun atRateKept(it: BankItem, rate: Int): BankItem {
        val oldRate = it.rate ?: throw BankError("${it.name}: no rate")
        val src = if (it.adpcm.isNotEmpty()) imaDecode(it.adpcm, it.n) else it.samples ?: return it
        val x = DoubleArray(src.size) { src[it].toDouble() }
        val y = resample(x, oldRate, rate)
        if (y.isEmpty()) throw BankError("${it.name}: no audio after resampling")
        val s = IntArray(y.size) { i ->
            max(-32768, min(32767, floor(y[i] + 0.5).toInt()))
        }
        val lp = it.loop?.let { l ->
            intArrayOf(
                (l[0].toLong() * rate / oldRate).toInt(),
                min(s.size.toLong(), l[1].toLong() * rate / oldRate).toInt(),
            )
        }
        return it.copy(samples = s, adpcm = ByteArray(0), ckb = ByteArray(0), n = s.size, loop = lp, rate = rate)
    }

    // ---- slices ----
    fun cutBytes(k: Int): Int = (2 * k + 3) and 3.inv()
    fun cutAt(f: Int, n: Int): Int = ((f.toLong() * n) / 65536L).toInt()

    fun cutsValid(cuts: IntArray?, n: Int): Boolean {
        if (cuts == null || cuts.isEmpty()) return true
        if (cuts.size < 2 || cuts.size > CUT_MAX || cuts[0] != 0) return false
        for (k in cuts.indices) {
            val f = cuts[k]
            if (f < 0 || f >= 65536) return false
            val end = if (k + 1 < cuts.size) cutAt(cuts[k + 1], n) else n
            if (end - cutAt(f, n) < CUT_MIN) return false
        }
        return true
    }

    // ---- IMA ADPCM (sampleio.ima_encode / firmware decoder) ----
    private val IMA_STEP = intArrayOf(
        7, 8, 9, 10, 11, 12, 13, 14, 16, 17,
        19, 21, 23, 25, 28, 31, 34, 37, 41, 45,
        50, 55, 60, 66, 73, 80, 88, 97, 107, 118,
        130, 143, 157, 173, 190, 209, 230, 253, 279, 307,
        337, 371, 408, 449, 494, 544, 598, 658, 724, 796,
        876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066,
        2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358,
        5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487, 12635, 13899,
        15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767,
    )
    private val IMA_IDX = intArrayOf(-1, -1, -1, -1, 2, 4, 6, 8)
    private val IMA_BITS = intArrayOf(4, 2, 1)
    private val IMA_SHIFTS = intArrayOf(0, 1, 2)

    private fun imaNext(predIn: Int, idxIn: Int, code: Int): Long {
        val step = IMA_STEP[idxIn]
        var d = step shr 3
        for (b in 0..2) if (code and IMA_BITS[b] != 0) d += step shr IMA_SHIFTS[b]
        var pred = if (code and 8 != 0) predIn - d else predIn + d
        pred = max(-32768, min(32767, pred))
        val idx = max(0, min(88, idxIn + IMA_IDX[code and 7]))
        return (pred.toLong() shl 8) or idx.toLong()
    }

    data class Adpcm(val adpcm: ByteArray, val ck: IntArray)

    fun imaEncode(s: IntArray): Adpcm {
        var pred = 0
        var idx = 0
        val adpcm = ByteArray((s.size + 1) shr 1)
        val ck = IntArray((s.size + BLK - 1) / BLK)
        var n = 0
        while (n < s.size) {
            if (n % BLK == 0) ck[n / BLK] = (pred and 0xFFFF) or (idx shl 16)
            val x = s[n]
            val step = IMA_STEP[idx]
            var left = abs(x - pred)
            var code = if (x < pred) 8 else 0
            for (b in 0..2) {
                val q = step shr IMA_SHIFTS[b]
                if (left >= q) { code = code or IMA_BITS[b]; left -= q }
            }
            val shifted = code shl (4 * (n and 1))
            adpcm[n shr 1] = (adpcm[n shr 1].toInt() or shifted).toByte()
            val st = imaNext(pred, idx, code)
            pred = (st shr 8).toInt()
            idx = (st and 0xFF).toInt()
            n++
        }
        return Adpcm(adpcm, ck)
    }

    fun imaDecode(b: ByteArray, n: Int): IntArray {
        val out = IntArray(n)
        var pred = 0
        var idx = 0
        for (i in 0 until n) {
            val byte = if ((i shr 1) < b.size) b[i shr 1].toInt() and 0xFF else 0
            val code = (byte shr (4 * (i and 1))) and 15
            val st = imaNext(pred, idx, code)
            pred = (st shr 8).toInt()
            idx = (st and 0xFF).toInt()
            out[i] = pred
        }
        return out
    }

    fun sampleBytes(n: Int, ncut: Int = 0): Int =
        cutBytes(ncut) + ((n + BLK - 1) / BLK) * 4 + (((n + 1) / 2 + 3) / 4) * 4

    fun bytesPerSecond(rate: Int): Double = rate * (0.5 + 4.0 / BLK)

    // ---- WAV decode ----
    data class Wav(val rate: Int, val x: DoubleArray, val loop: IntArray?, val channels: Int = 1, val bits: Int = 16)

    private fun u16(b: ByteArray, o: Int): Int = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
    private fun u32(b: ByteArray, o: Int): Long =
        (b[o].toLong() and 0xFF) or ((b[o + 1].toLong() and 0xFF) shl 8) or ((b[o + 2].toLong() and 0xFF) shl 16) or ((b[o + 3].toLong() and 0xFF) shl 24)

    private fun i16(b: ByteArray, o: Int): Int = u16(b, o).toShort().toInt()
    private fun i32(b: ByteArray, o: Int): Int = u32(b, o).toInt()
    private fun f32(b: ByteArray, o: Int): Double = Float.fromBits(i32(b, o)).toDouble()

    fun readWav(buf: ByteArray): Wav {
        fun tag(o: Int): String = buildString { for (i in 0 until 4) append((buf[o + i].toInt() and 0xFF).toChar()) }
        if (buf.size < 12 || tag(0) != "RIFF" || tag(8) != "WAVE") throw IllegalArgumentException("not a WAV file")
        var fmt: Pair<Int, Int>? = null
        var data: Pair<Int, Int>? = null
        var smpl: Pair<Int, Int>? = null
        var i = 12
        while (i + 8 <= buf.size) {
            val id = tag(i)
            val n = u32(buf, i + 4).toInt()
            if (id == "fmt " && fmt == null) fmt = (i + 8) to n
            if (id == "data" && data == null) data = (i + 8) to n
            if (id == "smpl" && smpl == null) smpl = (i + 8) to n
            val step = 8L + n.toLong() + (n and 1)
            if (step <= 0 || i + step > Int.MAX_VALUE) break
            i = (i + step).toInt()
        }
        if (fmt == null) throw IllegalArgumentException("WAV without a fmt chunk")
        val fo = fmt.first
        var tag = u16(buf, fo)
        val nch = u16(buf, fo + 2)
        val sr = u32(buf, fo + 4).toInt()
        val bits = u16(buf, fo + 14)
        if (tag == 0xFFFE && fo + 26 <= buf.size) tag = u16(buf, fo + 24)
        val bps = bits shr 3
        if ((tag != 1 && tag != 3) || bps == 0 || nch == 0) throw IllegalArgumentException("unsupported WAV (tag $tag, $bits bit)")
        val o = data?.first ?: 0
        val n = data?.second ?: 0
        val frame = bps * nch
        val nfr = min(n, buf.size - o).coerceAtLeast(0) / frame
        val x = DoubleArray(nfr)
        fun valAt(p: Int): Double {
            if (tag == 3) return if (bps == 4) f32(buf, p) else Double.fromBits(
                (i32(buf, p).toLong() and 0xFFFFFFFFL) or (i32(buf, p + 4).toLong() shl 32)
            )
            return when (bps) {
                2 -> i16(buf, p) / 32768.0
                3 -> (((buf[p].toInt() and 0xFF) shl 8) or ((buf[p + 1].toInt() and 0xFF) shl 16) or ((buf[p + 2].toInt() and 0xFF) shl 24)).toDouble() / 2147483648.0
                4 -> i32(buf, p) / 2147483648.0
                else -> ((buf[p].toInt() and 0xFF) - 128) / 128.0
            }
        }
        for (f in 0 until nfr) {
            val p = o + f * frame
            var acc = 0.0
            for (c in 0 until nch) acc += valAt(p + c * bps)
            x[f] = if (nch > 1) acc / nch else acc
        }
        var loop: IntArray? = null
        if (smpl != null) {
            val so = smpl.first
            if (so + 52 <= buf.size && u32(buf, so + 28) != 0L) {
                loop = intArrayOf(u32(buf, so + 44).toInt(), u32(buf, so + 48).toInt())
            }
        }
        return Wav(sr, x, loop, nch, bits)
    }

    // ---- a WAV as a jacquard wavetable (sampleio.wavetable_of / loom_samples.wavetableOf, the same bytes) ----
    fun wavetableOf(buf: ByteArray, frames: Int = 16): ByteArray {
        var size = 0
        var i = 12
        while (i + 8 <= buf.size) {
            val id = buf.decodeToString(i, i + 4)
            val n = u32(buf, i + 4).toInt()
            if (id == "clm ") {
                val avail = min(n.coerceAtLeast(0), min(64, buf.size - (i + 8)))
                val m = Regex("<!>(\\d+)").find(buf.decodeToString(i + 8, i + 8 + avail))
                if (m != null) size = m.groupValues[1].toInt()
                break
            }
            if (n < 0) break
            i += 8 + n + (n and 1)
        }
        val x = readWav(buf).x
        if (size == 0) size = if (x.size >= 2048 && x.size % 2048 == 0) 2048 else x.size
        if (size <= 0) throw IllegalArgumentException("empty frame")
        val m = x.size / size
        if (m < 1) throw IllegalArgumentException("shorter than a frame of $size")
        val pick = if (m <= frames) List(m) { it }
        else List(frames) { k -> roundHalfEven(k.toDouble() * (m - 1) / (frames - 1)) }
        val out = ArrayList<DoubleArray>(pick.size)
        for (j in pick) {
            val f = x.copyOfRange(j * size, (j + 1) * size)
            val y = DoubleArray(WT_N)
            for (k in 1 until WT_N / 2) {
                var re = 0.0
                var im = 0.0
                for (t in 0 until size) {
                    val a = 2.0 * PI * k * t / size
                    re += f[t] * cos(a)
                    im -= f[t] * sin(a)
                }
                for (nn in 0 until WT_N) {
                    val a = 2.0 * PI * k * nn / WT_N
                    y[nn] += 2.0 / size * (re * cos(a) - im * sin(a))
                }
            }
            out.add(y)
        }
        if (out.size == 1) out.add(out[0])
        var peak = 0.0
        for (y in out) for (v in y) {
            val a = abs(v)
            if (a > peak) peak = a
        }
        if (!(peak > 0)) throw IllegalArgumentException("silent")
        val r = ByteArray(out.size * WT_N)
        for (fi in out.indices) {
            val y = out[fi]
            for (nn in 0 until WT_N) {
                r[fi * WT_N + nn] = roundHalfEven(y[nn] / peak * 127.0).toByte()
            }
        }
        return r
    }

    /** The factory set's items in a factory bank image (factoryOf in loom_samples.js). */
    fun factoryItems(img: ByteArray): List<BankItem> = keptOf(img).filter { isFactory(it) }

    /** Resampled / emphasis / int16 (sampleio) ---- */
    private fun convolveSame(a: DoubleArray, h: DoubleArray): DoubleArray {
        val n = a.size
        val m = h.size
        val l = max(n, m)
        val off = (min(n, m) - 1) shr 1
        val out = DoubleArray(l)
        for (i in 0 until l) {
            val k = i + off
            var acc = 0.0
            val j0 = max(0, k - n + 1)
            val j1 = min(m - 1, k)
            for (j in j0..j1) acc += a[k - j] * h[j]
            out[i] = acc
        }
        return out
    }

    private fun sinc(x: Double): Double {
        if (x == 0.0) return 1.0
        val y = PI * x
        return sin(y) / y
    }

    private fun blackman(m: Int): DoubleArray {
        val w = DoubleArray(m)
        if (m == 1) { w[0] = 1.0; return w }
        for (i in 0 until m) {
            val n = 1 - m + 2 * i
            w[i] = 0.42 + 0.5 * cos(PI * n / (m - 1)) + 0.08 * cos(2.0 * PI * n / (m - 1))
        }
        return w
    }

    fun resample(x: DoubleArray, sr: Int, to: Int): DoubleArray {
        if (sr == to) return x.copyOf()
        var a = x.copyOf()
        if (a.size <= 1) return DoubleArray(0)
        if (to < sr) {
            val fc = 0.45 * to / sr
            val half = ceil(8.0 / fc).toInt()
            val m = 2 * half + 1
            val w = blackman(m)
            val h = DoubleArray(m)
            for (i in 0 until m) {
                val t = i - half
                h[i] = 2.0 * fc * sinc(2.0 * fc * t) * w[i]
            }
            var sum = 0.0
            for (v in h) sum += v
            for (i in 0 until m) h[i] /= sum
            a = convolveSame(a, h)
        }
        val n = ceil((a.size - 1).toDouble() * to / sr).toInt()
        val step = sr.toDouble() / to
        val out = DoubleArray(n)
        val last = a.size - 1
        for (i in 0 until n) {
            val p = i * step
            val j = floor(p).toInt()
            out[i] = if (j >= last) a[last] else (a[j + 1] - a[j]) * (p - j) + a[j]
        }
        return out
    }

    private val EMPHASIS = doubleArrayOf(0.0517, -0.21, 1.3362, -0.21, 0.0517).map { it / 1.0196 }.toDoubleArray()

    fun emphasis(x: DoubleArray): DoubleArray = convolveSame(x, EMPHASIS)

    private fun roundHalfEven(v: Double): Int {
        val f = floor(v)
        val d = v - f
        if (d > 0.5) return f.toInt() + 1
        if (d < 0.5) return f.toInt()
        return if (f.toInt() % 2 == 0) f.toInt() else f.toInt() + 1
    }

    fun toInt16(x: DoubleArray, peakTo: Int = 30000): IntArray {
        var pk = 1e-9
        for (v in x) {
            val a = abs(v)
            if (a > pk) pk = a
        }
        val out = IntArray(x.size)
        for (i in x.indices) out[i] = max(-32768, min(32767, roundHalfEven(x[i] / pk * peakTo)))
        return out
    }

    data class AtRate(val s: IntArray, val loop: IntArray?)

    fun atRate(x: DoubleArray, sr: Int, loop: IntArray?, rate: Int): AtRate {
        val s = toInt16(emphasis(resample(x, sr, rate)))
        val lp = if (loop != null) intArrayOf((loop[0].toLong() * rate / sr).toInt(), ((loop[1] + 1).toLong() * rate / sr).toInt()) else null
        return AtRate(s, lp)
    }

    fun lengthAt(nx: Int, sr: Int, rate: Int): Int = ((nx.toLong() * rate) / sr).toInt()

    fun noteFromName(name: String, def: Int = 60): Int {
        val m = Regex("(?<![A-Za-z])([A-G])([#b]?)(-?\\d)(?!\\d)").find(name) ?: return def
        val names = "C D EF G A B"
        val pc = names.indexOf(m.groupValues[1]) + when (m.groupValues[2]) { "#" -> 1; "b" -> -1; else -> 0 }
        return max(0, min(127, (m.groupValues[3].toInt() + 1) * 12 + pc))
    }

    fun cleanName(name: String): String {
        val s = name.lowercase().replace('_', ' ').replace(Regex("[^a-z0-9 _.-]"), "").trim()
        return (s.ifEmpty { "sample" }).take(NAME_MAX)
    }

    // ---- bank image ----
    data class BankEntry(
        val name: String, val adpOff: Int, val ckOff: Int, val n: Int,
        val ls: Int, val le: Int, val root: Int, val flags: Int, val bars: Int, val ncut: Int, val rate: Int,
    )

    data class BankHeader(
        val count: Int, val ver: Int, val dataLen: Int, val crc: Long, val entries: List<BankEntry>,
    )

    data class BankItem(
        val name: String,
        val n: Int = 0,
        val root: Int = 60,
        val loop: IntArray? = null,
        val bars: Int = 0,
        val rate: Int? = null,
        val flags: Int = 0,
        val cuts: IntArray? = null,
        val ckb: ByteArray = ByteArray(0),
        val adpcm: ByteArray = ByteArray(0),
        val samples: IntArray? = null,
        val x: DoubleArray? = null,
        val xRate: Int = 0,
    )

    fun isFactory(it: BankItem): Boolean = (it.flags and E_FACTORY) != 0
    fun isWt(it: BankItem): Boolean = (it.flags and E_WT) != 0

    class BankError(message: String) : Exception(message)
    class TooLong(message: String) : Exception(message)

    private fun regionOf(v: Int): Int {
        for (r in 0 until 2) if (REGION_STARTS[r] <= v && v < REGION_STARTS[r] + REGION_LENS[r]) return r
        return 2
    }

    private fun audioOf(smp: BankItem): Pair<ByteArray, ByteArray> {
        if (smp.adpcm.isNotEmpty()) return Pair(smp.ckb, smp.adpcm)
        val enc = imaEncode(smp.samples ?: IntArray(0))
        val ckb = ByteArray(enc.ck.size * 4)
        for (i in enc.ck.indices) putU32(ckb, i * 4, enc.ck[i].toLong() and 0xFFFFFFFFL)
        return Pair(ckb, enc.adpcm)
    }

    private fun blobOf(smp: BankItem): Pair<ByteArray, ByteArray> {
        if (isWt(smp)) return Pair(ByteArray(0), smp.adpcm)
        val (ckb, adpb) = audioOf(smp)
        val cuts = smp.cuts
        if (cuts == null || cuts.isEmpty()) return Pair(ckb, adpb)
        val tb = cutBytes(cuts.size)
        val b = ByteArray(tb + ckb.size)
        for (k in cuts.indices) { b[2 * k] = (cuts[k] and 255).toByte(); b[2 * k + 1] = (cuts[k] shr 8).toByte() }
        ckb.copyInto(b, tb)
        return Pair(b, adpb)
    }

    private data class Placed(val where: List<Pair<Int, Int>>, val end: Int)

    private fun place(blobs: List<Pair<ByteArray, ByteArray>>, pad: IntArray): Placed {
        val out = ArrayList<Pair<Int, Int>>()
        var v = BANK_HDR
        for (k in blobs.indices) {
            val ckb = blobs[k].first
            val adpb = blobs[k].second
            v = (v + pad[k] + 3) and 3.inv()
            var a: Int
            while (true) {
                val r = regionOf(v)
                if (r >= 2) throw TooLong("too long")
                if (v + ckb.size > STARTS[r + 1]) { v = STARTS[r + 1]; continue }
                a = v + ckb.size
                val ra = if (a < BANK_SIZE) regionOf(a) else 2
                if (ra >= 2 || a + adpb.size > STARTS[min(ra + 2, 2)]) {
                    if (ra + 1 >= 2) throw TooLong("too long")
                    v = STARTS[ra + 1]
                    continue
                }
                break
            }
            out.add(Pair(v, a))
            v = a + adpb.size
        }
        if (v > BANK_SIZE) throw TooLong("too long")
        return Placed(out, v)
    }

    private fun marks(img: ByteArray, end: Int): List<Int> {
        val out = ArrayList<Int>()
        // XDATA = [1]: only window 1 has the update record sector mark
        var sec = 0
        while (sec < REGION_LENS[1]) {
            val v = REGION_STARTS[1] + sec + REC_MARK
            if (v + 2 <= end && v + 1 < img.size && (img[v].toInt() and 0xFF) == 0x41 && (img[v + 1].toInt() and 0xFF) == 0x54) out.add(v)
            sec += 0x1000
        }
        return out
    }

    /** Builds a complete bank image (header 2048 + data), exactly as userBank() in loom_samples.js. */
    fun userBank(samples: List<BankItem>): ByteArray {
        val own = samples.count { !isFactory(it) }
        if (samples.size < 1 || own > BANK_N || samples.size - own > NFENT)
            throw BankError("1..$BANK_N samples in the bank (and the factory set's $NFENT)")
        val blobs = ArrayList<Pair<ByteArray, ByteArray>>()
        data class Meta(val nm: String, val n: Int, val ls: Int, val le: Int, val root: Int, val flags: Int, val bars: Int, val rate: Int, val ncut: Int)
        val meta = ArrayList<Meta>()
        for (smp in samples) {
            if (isWt(smp)) {
                blobs.add(blobOf(smp))
                meta.add(Meta(cleanName(smp.name), smp.adpcm.size, 0, 0, 60, smp.flags, 0, WT_RATE, 0))
                continue
            }
            val n = if (smp.adpcm.isNotEmpty()) smp.n else (smp.samples?.size ?: 0)
            val bars = smp.bars
            val rate = smp.rate ?: 0
            if (bars < 0 || bars > BARS_MAX) throw BankError("${smp.name}: $bars bars (0..$BARS_MAX)")
            if (rate < 4000 || rate > 48000) throw BankError("${smp.name}: $rate Hz (4000..48000)")
            if (n == 0) throw BankError("${smp.name}: no audio")
            if (!cutsValid(smp.cuts, n))
                throw BankError("${smp.name}: a slice is too short at this quality, or its slice points aren't valid (2..$CUT_MAX slices, the first at 0, each at least $CUT_MIN samples)")
            blobs.add(blobOf(smp))
            var ls = smp.loop?.get(0) ?: 0
            var le = smp.loop?.get(1) ?: 0
            le = min(le, n)
            if (le <= ls) { ls = 0; le = 0 }
            meta.add(Meta(cleanName(smp.name), n, ls, le, max(0, min(127, smp.root)), smp.flags, bars, rate, if (smp.cuts != null && smp.cuts.isNotEmpty()) smp.cuts.size else 0))
        }
        val pad = IntArray(blobs.size)
        var where: List<Pair<Int, Int>>
        var end: Int
        var img: ByteArray
        var t = 0
        while (true) {
            if (t >= 4096) throw BankError("could not keep the update record's mark out of the bank")
            try {
                val p = place(blobs, pad); where = p.where; end = p.end
            } catch (e: TooLong) {
                val used = blobs.sumOf { it.first.size + it.second.size }
                throw TooLong("too long: $used B, the bank holds $BANK_MAX_DATA B")
            }
            img = ByteArray(end) { 0xFF.toByte() }
            for (k in blobs.indices) {
                blobs[k].first.copyInto(img, where[k].first)
                blobs[k].second.copyInto(img, where[k].second)
            }
            val mk = marks(img, end)
            if (mk.isEmpty()) break
            val k = where.indices.firstOrNull { i ->
                where[i].first <= mk[0] && mk[0] < where[i].second + blobs[i].second.size
            } ?: throw BankError("an update record's mark outside the samples")
            pad[k] += 4
            t++
        }
        val data = img.copyOfRange(BANK_HDR, end)
        val hdr = ByteArray(BANK_HDR)
        putU32(hdr, 0, BANK_MAGIC.toLong())
        putU16(hdr, 4, BANK_VER)
        hdr[6] = meta.size.toByte()
        hdr[7] = 0
        putU32(hdr, 8, data.size.toLong())
        putU32(hdr, 12, crc32(data))
        putU32(hdr, 16, BANK_SIZE.toLong())
        for (k in meta.indices) {
            val m = meta[k]
            val o = ENT0 + k * ENT
            for (i in m.nm.indices) hdr[o + i] = m.nm[i].code.toByte()
            putU32(hdr, o + 12, where[k].second.toLong())
            putU32(hdr, o + 16, (where[k].first + if (m.ncut > 0) cutBytes(m.ncut) else 0).toLong())
            putU32(hdr, o + 20, m.n.toLong())
            putU32(hdr, o + 24, m.ls.toLong())
            putU32(hdr, o + 28, m.le.toLong())
            hdr[o + 32] = m.root.toByte(); hdr[o + 33] = m.flags.toByte()
            hdr[o + 34] = m.bars.toByte(); hdr[o + 35] = m.ncut.toByte()
            putU16(hdr, o + 36, m.rate)
        }
        val out = ByteArray(BANK_HDR + data.size)
        hdr.copyInto(out)
        data.copyInto(out, BANK_HDR)
        return out
    }

    fun parseHeader(hdr: ByteArray): BankHeader? {
        if (hdr.size < ENT0) return null
        val ver = u16(hdr, 4)
        if (u32(hdr, 0) != BANK_MAGIC.toLong() || (ver != 2 && ver != 3)) return null
        val count = hdr[6].toInt() and 0xFF
        if (count > NENT || hdr.size < ENT0 + count * ENT) return null
        val entries = ArrayList<BankEntry>(count)
        for (k in 0 until count) {
            val o = ENT0 + k * ENT
            val name = buildString {
                var i = 0
                while (i < NAME_LEN && (hdr[o + i].toInt() and 0xFF) != 0) { append((hdr[o + i].toInt() and 0xFF).toChar()); i++ }
            }
            entries.add(
                BankEntry(
                    name = name,
                    adpOff = u32(hdr, o + 12).toInt(),
                    ckOff = u32(hdr, o + 16).toInt(),
                    n = u32(hdr, o + 20).toInt(),
                    ls = u32(hdr, o + 24).toInt(),
                    le = u32(hdr, o + 28).toInt(),
                    root = hdr[o + 32].toInt() and 0xFF,
                    flags = hdr[o + 33].toInt() and 0xFF,
                    bars = hdr[o + 34].toInt() and 0xFF,
                    ncut = hdr[o + 35].toInt() and 0xFF,
                    rate = u16(hdr, o + 36),
                )
            )
        }
        return BankHeader(count, ver, u32(hdr, 8).toInt(), u32(hdr, 12), entries)
    }

    private fun slice(img: ByteArray, from: Int, to: Int): ByteArray {
        val a = from.coerceIn(0, img.size)
        val b = to.coerceIn(a, img.size)
        return img.copyOfRange(a, b)
    }

    private fun u16At(img: ByteArray, o: Int): Int = if (o + 1 < img.size) u16(img, o) else 0

    /** Items as a read-back bank holds them (keptOf in loom_samples.js). */
    fun keptOf(img: ByteArray): List<BankItem> {
        val h = parseHeader(slice(img, 0, min(BANK_HDR, img.size))) ?: return emptyList()
        val blk = if (h.ver == 2) BLK_V2 else BLK
        return h.entries.map { e ->
            var ckb = slice(img, e.ckOff, e.ckOff + ((e.n + blk - 1) / blk) * 4)
            if (blk != BLK) {
                val step = BLK / blk
                val out = ByteArray(((e.n + BLK - 1) / BLK) * 4)
                for (i in 0 until out.size / 4) {
                    val from = i * step * 4
                    if (from < ckb.size) {
                        val avail = min(4, ckb.size - from)
                        ckb.copyInto(out, i * 4, from, from + avail)
                    }
                }
                ckb = out
            }
            if (e.flags and E_WT != 0) {
                return@map BankItem(
                    name = e.name, n = e.n, root = 60, loop = null, bars = 0, rate = WT_RATE, flags = e.flags,
                    ckb = ByteArray(0), adpcm = slice(img, e.adpOff, e.adpOff + e.n), cuts = null,
                )
            }
            val at = e.ckOff - cutBytes(e.ncut)
            var cuts: IntArray? = null
            if (blk == BLK && e.ncut >= 2 && e.ncut <= CUT_MAX && at >= BANK_HDR && regionOf(at) == regionOf(e.ckOff)) {
                val c = IntArray(e.ncut) { k -> u16At(img, at + 2 * k) }
                if (cutsValid(c, e.n)) cuts = c
            }
            BankItem(
                name = e.name, n = e.n, root = e.root, loop = if (e.le > e.ls) intArrayOf(e.ls, e.le) else null,
                bars = e.bars, rate = e.rate, flags = e.flags, ckb = ckb,
                adpcm = slice(img, e.adpOff, e.adpOff + ((e.n + 1) shr 1)), cuts = cuts,
            )
        }
    }

    data class Built(val img: ByteArray, val chose: Int)

    /** build() in loom_samples.js: resamples/encodes new items, picks the highest AUTO rate that fits. */
    fun build(items: List<BankItem>, rate: Int? = null): Built {
        val own = items.count { !isFactory(it) }
        if (items.size < 1 || own > BANK_N) throw BankError("1..$BANK_N samples in the bank")
        val tries = if (rate != null) intArrayOf(rate) else AUTO
        fun estBytes(it: BankItem, r: Int): Int {
            val len = when {
                isWt(it) -> it.adpcm.size
                it.adpcm.isNotEmpty() -> it.n
                it.samples != null -> it.samples.size
                else -> lengthAt(it.x?.size ?: 0, it.xRate, it.rate ?: r)
            }
            return sampleBytes(len, it.cuts?.size ?: 0)
        }
        for (r in tries) {
            val est = items.sumOf { estBytes(it, r) }
            if (est > BANK_MAX_DATA) continue
            val smps = items.map { it0 ->
                if (it0.adpcm.isNotEmpty() || it0.samples != null) it0
                else {
                    val rr = it0.rate ?: r
                    val ar = atRate(it0.x ?: DoubleArray(0), it0.xRate, it0.loop, rr)
                    it0.copy(samples = ar.s, loop = ar.loop, rate = rr)
                }
            }
            try {
                return Built(userBank(smps), r)
            } catch (e: TooLong) {
                // try the next AUTO rate
            }
        }
        val last = tries[tries.size - 1]
        val need = items.sumOf { estBytes(it, it.rate ?: last) }
        fun fmt1(x: Double): String {
            val v = (x * 10.0).roundToInt() / 10.0
            return if (v == v.toLong().toDouble()) "${v.toLong()}.0" else v.toString()
        }
        throw TooLong("too long: ${fmt1(need / 1024.0)} KB at $last Hz, the bank holds ${fmt1(BANK_MAX_DATA / 1024.0)} KB")
    }

    /** New item from decoded WAV/file samples at [rate] (auto when null via build). */
    fun newItem(name: String, x: DoubleArray, sr: Int, loop: IntArray?, root: Int, bars: Int, rate: Int?, cuts: IntArray?): BankItem =
        BankItem(name = name, root = root, loop = loop, bars = bars, rate = rate, cuts = cuts, x = x, xRate = sr)

    /** SINFO reply data parser (after the cmd byte). */
    data class SinfoEntry(val name: String, val rate: Int, val n: Int)
    data class Sinfo(val version: Int, val sizeKb: Int, val usedKb: Int, val count: Int, val from: Int, val k: Int, val entries: List<SinfoEntry>)

    fun parseSinfo(data: List<Int>): Sinfo? {
        if (data.size < 8) return null
        val version = data[0]
        val sizeKb = u14(data, 1)
        val usedKb = u14(data, 3)
        val count = data[5]
        val from = data[6]
        val k = data[7]
        var i = 8
        val entries = ArrayList<SinfoEntry>()
        for (e in 0 until k) {
            val sb = StringBuilder()
            while (i < data.size && data[i] != 0) { sb.append(data[i].toChar()); i++ }
            if (i >= data.size) break
            i++ // NUL
            if (i + 6 > data.size) break
            val rate = data[i] or (data[i + 1] shl 7) or (data[i + 2] shl 14)
            val n = data[i + 3] or (data[i + 4] shl 7) or (data[i + 5] shl 14)
            i += 6
            entries.add(SinfoEntry(sb.toString(), rate, n))
        }
        return Sinfo(version, sizeKb, usedKb, count, from, k, entries)
    }

    private fun u14(b: List<Int>, pos: Int): Int = (b[pos] and 0x7F) or ((b[pos + 1] and 0x7F) shl 7)

    /** Upload frames generator: [BEGIN, WRITE pages 256, HDR 6 parts, END]. */
    data class UploadFrame(val cmd: Int, val args: IntArray, val timeoutMs: Long, val what: String)

    fun uploadFrames(image: ByteArray): List<UploadFrame> {
        val out = ArrayList<UploadFrame>()
        out.add(UploadFrame(CMD_BEGIN, intArrayOf(0), 10_000, "begin"))
        var off = BANK_HDR
        while (off < image.size) {
            val chunk = ByteArray(min(256, image.size - off)) { image[off + it] }
            val packed = pack7(chunk)
            val args = ArrayList<Int>(4 + packed.size)
            args.add(0); args.add(off and 0x7F); args.add((off shr 7) and 0x7F); args.add((off shr 14) and 0x7F)
            for (v in packed) args.add(v)
            out.add(UploadFrame(CMD_WRITE, args.toIntArray(), 5_000, "$off"))
            off += 256
        }
        for (part in 0 until NPART) {
            val a = part * PART
            val b = min(a + PART, BANK_HDR)
            val chunk = if (a < BANK_HDR) slice(image, a, min(b, image.size)) else ByteArray(0)
            val packed = pack7(chunk)
            val args = ArrayList<Int>(2 + packed.size)
            args.add(0); args.add(part)
            for (v in packed) args.add(v)
            out.add(UploadFrame(CMD_HDR, args.toIntArray(), 3_000, "header part $part"))
        }
        out.add(UploadFrame(CMD_END, intArrayOf(0), 20_000, "end"))
        return out
    }

    fun freeBytes(dataLen: Int): Int = BANK_MAX_DATA - dataLen
}

fun ByteArray.putU16le(o: Int, v: Int) { this[o] = (v and 0xFF).toByte(); this[o + 1] = ((v shr 8) and 0xFF).toByte() }
private fun putU16(b: ByteArray, o: Int, v: Int) { b[o] = (v and 0xFF).toByte(); b[o + 1] = ((v shr 8) and 0xFF).toByte() }
private fun putU32(b: ByteArray, o: Int, v: Long) {
    b[o] = (v and 0xFF).toByte(); b[o + 1] = ((v shr 8) and 0xFF).toByte()
    b[o + 2] = ((v shr 16) and 0xFF).toByte(); b[o + 3] = ((v shr 24) and 0xFF).toByte()
}