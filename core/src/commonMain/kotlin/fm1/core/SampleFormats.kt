package fm1.core

import kotlin.math.pow

/**
 * AIFF / AIFC (PCM 8/16/24/32-bit mono/stereo, including AIFC `sowt` little-endian and `fl32` float)
 * decoded into a 16-bit PCM WAV (the same shape SampleImport accepts from SAF).
 */
object SampleFormats {
    fun isAiff(buf: ByteArray): Boolean {
        if (buf.size < 12) return false
        if (!tag(buf, 0, "FORM")) return false
        return tag(buf, 8, "AIFF") || tag(buf, 8, "AIFC")
    }

    fun isWav(buf: ByteArray): Boolean = buf.size >= 12 && tag(buf, 0, "RIFF") && tag(buf, 8, "WAVE")

    private fun tag(b: ByteArray, o: Int, s: String): Boolean {
        if (o + s.length > b.size) return false
        for (i in s.indices) if ((b[o + i].toInt() and 0xFF) != s[i].code) return false
        return true
    }

    private fun u16be(b: ByteArray, o: Int): Int = ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)
    private fun i16be(b: ByteArray, o: Int): Int = u16be(b, o).toShort().toInt()
    private fun u32be(b: ByteArray, o: Int): Long =
        ((b[o].toLong() and 0xFF) shl 24) or ((b[o + 1].toLong() and 0xFF) shl 16) or
            ((b[o + 2].toLong() and 0xFF) shl 8) or (b[o + 3].toLong() and 0xFF)

    private fun readExtended(b: ByteArray, o: Int): Double {
        val exp = ((b[o].toInt() and 0x7F) shl 8) or (b[o + 1].toInt() and 0xFF)
        var mant = 0uL
        for (i in 2 until 10) mant = (mant shl 8) or (b[o + i].toUByte().toULong())
        if (exp == 0 && mant == 0uL) return 0.0
        var v = mant.toDouble() * 2.0.pow(-63)
        v *= 2.0.pow(exp - 16383)
        return if (b[o].toInt() and 0x80 != 0) -v else v
    }

    /** Decodes an AIFF/AIFC file to a 16-bit PCM WAV (same channels and sample rate). */
    fun aiffToWav(buf: ByteArray): ByteArray {
        if (!isAiff(buf)) throw IllegalArgumentException("not an AIFF file")
        val isAifc = tag(buf, 8, "AIFC")
        var pos = 12
        var comm: Pair<Int, Int>? = null
        var ssnd: Pair<Int, Int>? = null
        while (pos + 8 <= buf.size) {
            val id = buf.decodeToString(pos, pos + 4)
            val n = u32be(buf, pos + 4).toInt()
            if (n < 0) break
            if (id == "COMM" && comm == null) comm = (pos + 8) to n
            if (id == "SSND" && ssnd == null) ssnd = (pos + 8) to n
            val step = 8L + n + (n and 1)
            if (step <= 8L || pos + step > Int.MAX_VALUE) break
            pos = (pos + step).toInt()
        }
        val c = comm ?: throw IllegalArgumentException("AIFF without a COMM chunk")
        val co = c.first
        if (co + 18 > buf.size) throw IllegalArgumentException("AIFF: truncated COMM chunk")
        val channels = i16be(buf, co)
        val frames = u32be(buf, co + 2)
        val bits = i16be(buf, co + 6)
        val rate = readExtended(buf, co + 8).toInt()
        if (channels <= 0 || channels > 2) throw IllegalArgumentException("AIFF: $channels channels (only mono/stereo)")
        if (rate <= 0) throw IllegalArgumentException("AIFF: invalid sample rate")
        var comp = "NONE"
        if (isAifc && co + 22 <= buf.size) comp = buf.decodeToString(co + 18, co + 22)
        val little = comp == "sowt"
        val float = comp == "fl32" || comp == "FL32"
        if (!(comp == "NONE" || comp == "twos" || little || float || (isAifc && comp == "in24") || comp == "in32"))
            throw IllegalArgumentException("AIFF: unsupported compression '$comp'")
        val bps = if (float) 4 else (bits + 7) / 8
        if (bps !in 1..4) throw IllegalArgumentException("AIFF: $bits-bit samples are not supported")
        val s = ssnd ?: throw IllegalArgumentException("AIFF without an SSND chunk")
        val so = s.first
        if (so + 8 > buf.size) throw IllegalArgumentException("AIFF: truncated SSND chunk")
        val offset = u32be(buf, so).toInt()
        val dataStart = so + 8 + offset
        val avail = (s.first + s.second - dataStart).coerceAtLeast(0)
        val dataLen = minOf(avail, buf.size - dataStart).coerceAtLeast(0)
        val frameBytes = bps * channels
        val nfr = (minOf(frames.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), dataLen / frameBytes.coerceAtLeast(1)))
            .coerceAtLeast(0)
        val pcm = ByteArray(nfr * channels * 2)
        for (i in 0 until nfr * channels) {
            val p = dataStart + i * bps
            val v: Int = when {
                float -> {
                    var bits32 = 0
                    for (k in 0 until 4) bits32 = (bits32 shl 8) or (buf[p + k].toInt() and 0xFF)
                    (Float.fromBits(bits32) * 32767f).toInt().coerceIn(-32768, 32767)
                }
                bps == 1 -> (buf[p].toInt() shl 8) // AIFF 8-bit is signed
                bps == 2 -> if (little) ((buf[p].toInt() and 0xFF) or ((buf[p + 1].toInt() and 0xFF) shl 8)).toShort().toInt()
                    else i16be(buf, p)
                bps == 3 -> {
                    // Assemble the 24-bit sample in host order (byte 0 is the LSB for sowt), then sign-extend
                    // 24 -> 32 and keep the top 16 bits: the high bytes survive the shift.
                    val raw = if (little) (buf[p].toInt() and 0xFF) or ((buf[p + 1].toInt() and 0xFF) shl 8) or ((buf[p + 2].toInt() and 0xFF) shl 16)
                        else ((buf[p].toInt() and 0xFF) shl 16) or ((buf[p + 1].toInt() and 0xFF) shl 8) or (buf[p + 2].toInt() and 0xFF)
                    (raw shl 8) shr 16
                }
                else -> {
                    // 32-bit: host-order assembly (sowt = little-endian), then take the top 16 bits.
                    val raw = if (little) (buf[p].toInt() and 0xFF) or ((buf[p + 1].toInt() and 0xFF) shl 8) or ((buf[p + 2].toInt() and 0xFF) shl 16) or ((buf[p + 3].toInt() and 0xFF) shl 24)
                        else ((buf[p].toInt() and 0xFF) shl 24) or ((buf[p + 1].toInt() and 0xFF) shl 16) or ((buf[p + 2].toInt() and 0xFF) shl 8) or (buf[p + 3].toInt() and 0xFF)
                    raw shr 16
                }
            }
            pcm[2 * i] = (v and 0xFF).toByte()
            pcm[2 * i + 1] = ((v shr 8) and 0xFF).toByte()
        }
        return wrapWav16(pcm, rate, channels)
    }

    private fun wrapWav16(pcm: ByteArray, rate: Int, channels: Int): ByteArray {
        val out = ByteArray(44 + pcm.size)
        fun s(o: Int, v: String) { for (i in v.indices) out[o + i] = v[i].code.toByte() }
        fun u32(o: Int, v: Int) {
            out[o] = (v and 255).toByte(); out[o + 1] = ((v shr 8) and 255).toByte()
            out[o + 2] = ((v shr 16) and 255).toByte(); out[o + 3] = ((v shr 24) and 255).toByte()
        }
        fun u16(o: Int, v: Int) { out[o] = (v and 255).toByte(); out[o + 1] = ((v shr 8) and 255).toByte() }
        s(0, "RIFF"); u32(4, 36 + pcm.size); s(8, "WAVE"); s(12, "fmt "); u32(16, 16)
        u16(20, 1); u16(22, channels); u32(24, rate); u32(28, rate * channels * 2)
        u16(32, channels * 2); u16(34, 16); s(36, "data"); u32(40, pcm.size)
        pcm.copyInto(out, 44)
        return out
    }
}
