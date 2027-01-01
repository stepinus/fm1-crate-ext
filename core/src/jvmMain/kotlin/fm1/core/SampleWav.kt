package fm1.core

import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Shared WAV post-processing for tinygroove samples: trim trailing silence, resample to 22.05 kHz
 * mono, peak-normalize to 0.89, 2 ms fade-in + 10 ms fade-out, 16-bit PCM WAV. Used by both the
 * single-sample assistant tool (`fm1_sample_generate`) and the drum-pack generator.
 */
object SampleWav {
    const val TARGET_RATE = 22_050
    const val TARGET_PEAK = 0.89
    const val FADE_IN_MS = 2
    const val FADE_OUT_MS = 10

    data class Processed(val wavBytes: ByteArray, val rate: Int, val frames: Int, val durationMs: Double)

    fun postProcess(samples: DoubleArray, srcRate: Int): Processed? {
        if (srcRate !in 1..384000) return null
        var peak = 0.0
        for (v in samples) if (v.isFinite()) peak = max(peak, abs(v))
        if (peak <= 1e-5) return null
        val threshold = max(peak * 0.001, 1e-4)
        var last = -1
        for (i in samples.indices) {
            val v = if (samples[i].isFinite()) samples[i] else 0.0
            if (abs(v) > threshold) last = i
        }
        if (last < 0) return null
        val keepTail = max(1, srcRate * 10 / 1000) // keep a 10 ms tail for the fade-out
        val end = minOf(samples.size, last + 1 + keepTail)
        val trimmed = DoubleArray(end) { val v = samples[it]; if (v.isFinite()) v else 0.0 }

        val rate = TARGET_RATE
        val resampled = Bank.resample(trimmed, srcRate, rate)
        if (resampled.isEmpty()) return null
        var p2 = 0.0
        for (v in resampled) p2 = max(p2, abs(v))
        if (p2 <= 1e-6) return null
        val norm = DoubleArray(resampled.size) { resampled[it] / p2 * TARGET_PEAK }
        val fadeIn = max(1, rate * FADE_IN_MS / 1000)
        val fadeOut = max(1, rate * FADE_OUT_MS / 1000)
        for (i in norm.indices) {
            var s = norm[i]
            if (i < fadeIn) s *= i.toDouble() / fadeIn
            val fromEnd = norm.size - 1 - i
            if (fromEnd < fadeOut) s *= (norm.size - i).toDouble() / fadeOut.coerceAtLeast(1)
            norm[i] = s
        }
        val pcm = IntArray(norm.size) { (norm[it] * 32767.0).roundToInt().coerceIn(-32768, 32767) }
        val wav = wav16(pcm, rate)
        return Processed(wav, rate, pcm.size, pcm.size * 1000.0 / rate)
    }

    fun wav16(pcm: IntArray, rate: Int): ByteArray {
        val dataLen = pcm.size * 2
        val out = ByteArray(44 + dataLen)
        fun ascii(o: Int, s: String) { for (i in s.indices) out[o + i] = s[i].code.toByte() }
        fun le16(o: Int, v: Int) { out[o] = (v and 0xFF).toByte(); out[o + 1] = ((v shr 8) and 0xFF).toByte() }
        fun le32(o: Int, v: Int) {
            out[o] = (v and 0xFF).toByte(); out[o + 1] = ((v shr 8) and 0xFF).toByte()
            out[o + 2] = ((v shr 16) and 0xFF).toByte(); out[o + 3] = ((v shr 24) and 0xFF).toByte()
        }
        ascii(0, "RIFF"); le32(4, 36 + dataLen); ascii(8, "WAVE")
        ascii(12, "fmt "); le32(16, 16); le16(20, 1); le16(22, 1)
        le32(24, rate); le32(28, rate * 2); le16(32, 2); le16(34, 16)
        ascii(36, "data"); le32(40, dataLen)
        var p = 44
        for (v in pcm) { le16(p, v and 0xFFFF); p += 2 }
        return out
    }

    /**
     * Claims a fresh WAV name in [dir] without ever overwriting an existing file.
     * With [noSuffixOnFirst] the first candidate is `<base>.wav`, then `<base>_2.wav`, `_3.wav`...
     * Otherwise names start at `<base>_<start>.wav` (used by `fm1_sample_generate`: `tg_kick_0_1.wav`).
     */
    fun writeNewWav(dir: File, base: String, bytes: ByteArray, start: Int = 1, noSuffixOnFirst: Boolean = false): File {
        var n = if (noSuffixOnFirst) 0 else start
        while (true) {
            val name = if (noSuffixOnFirst && n == 0) "$base.wav" else "${base}_$n.wav"
            val f = File(dir, name)
            if (!f.exists()) {
                if (f.createNewFile()) {
                    try {
                        f.writeBytes(bytes)
                    } catch (e: Throwable) {
                        f.delete()
                        throw e
                    }
                    return f
                }
            }
            n = if (n == 0 && noSuffixOnFirst) 2 else n + 1
            if (n > 10_000) throw IllegalStateException("не удалось подобрать свободное имя файла для $base")
        }
    }
}