package fm1.core

import fm1.core.Bank.BankItem
import java.io.File
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** Waveform peaks + slot PCM for the Samples tab visual editor. No UI types, JVM only (WAV/ADPCM decode). */
class WaveformData(
    /** Frames in the slot's editing coordinate system: source WAV frames for NEW, effective frames for KEPT/RAW. */
    val frames: Int,
    val rate: Int,
    /** Normalized 0..1 peak per column (buckets == peaks.size). */
    val peaks: FloatArray,
) {
    override fun equals(other: Any?): Boolean =
        other is WaveformData && frames == other.frames && rate == other.rate && peaks.contentEquals(other.peaks)

    override fun hashCode(): Int = 31 * (31 * frames + rate) + peaks.contentHashCode()
}

/**
 * Pure waveform/slice/loop editing helpers matching the official LOOM-8 samples page
 * (`wave`, `addCut`/`cutRange`/`moveCut`/`removeCut`/`cutAt` in loom_samples.js and index.html).
 * The slices themselves are fractions of 65536; loops are in frames.
 */
object Waveform {
    const val PEAK_BUCKETS = 512

    // ---- peaks (index.html wave(): the peak in each pixel column, but normalized 0..1) ----

    /** Peak abs per column of [buckets] columns over Int16 PCM; values clamped to 0..1 (|s| / 32768). */
    fun peaks(samples: IntArray, buckets: Int = PEAK_BUCKETS): FloatArray {
        if (buckets <= 0) return FloatArray(0)
        val out = FloatArray(buckets)
        val n = samples.size
        if (n <= 0) return out
        for (x in 0 until buckets) {
            val from = ((x.toLong() * n) / buckets).toInt()
            val to = (((x + 1).toLong() * n) / buckets).toInt().coerceAtMost(n)
            var pk = 0L
            var i = from
            while (i < to) {
                val a = abs(samples[i].toLong())
                if (a > pk) pk = a
                i++
            }
            out[x] = if (pk <= 0L) 0f else min(1.0, pk / 32768.0).toFloat()
        }
        return out
    }

    /**
     * Peak per column for decoded float samples of a NEW WAV: the file is normalized by its own
     * peak (the official page's picOf scales x to 30000/32768), then max-abs per bucket.
     */
    fun peaksOfDouble(x: DoubleArray, buckets: Int = PEAK_BUCKETS): FloatArray {
        if (buckets <= 0) return FloatArray(0)
        val out = FloatArray(buckets)
        val n = x.size
        if (n <= 0) return out
        var global = 0.0
        for (v in x) {
            val a = abs(v)
            if (a > global) global = a
        }
        if (global <= 0.0) return out
        for (b in 0 until buckets) {
            val from = ((b.toLong() * n) / buckets).toInt()
            val to = (((b + 1).toLong() * n) / buckets).toInt().coerceAtMost(n)
            var pk = 0.0
            var i = from
            while (i < to) {
                val a = abs(x[i])
                if (a > pk) pk = a
                i++
            }
            // Mirror picOf's 30000/32768 scale, clipped to 1.
            out[b] = min(1.0, pk / global * (30000.0 / 32768.0)).toFloat()
        }
        return out
    }

    // ---- coordinates ----

    /** X pixel -> frame in a [frames]-long sample drawn across [width] pixels. */
    fun xToFrame(x: Float, width: Float, frames: Int): Int =
        if (width <= 0f || frames <= 0) 0 else ((x / width) * frames).toDouble().let { Math.round(it) }.toInt().coerceIn(0, frames)

    /** Frame -> X pixel. */
    fun frameToX(frame: Int, frames: Int, width: Float): Float =
        if (frames <= 0 || width <= 0f) 0f else (frame.toFloat() / frames) * width

    /** X pixel -> cut fraction 0..65535 (index.html fracAt: x / width * 65536, Math.round in addCut/moveCut). */
    fun xToCut(x: Float, width: Float): Int =
        if (width <= 0f) 0 else ((x / width) * 65536.0).let { Math.round(it).toInt() }.coerceIn(0, 65535)

    /** Cut fraction -> X pixel. */
    fun cutToX(f: Int, width: Float): Float = (f / 65536f) * width

    // ---- loops (frames) ----

    fun loopValid(loop: IntArray?, frames: Int): Boolean {
        if (loop == null || loop.isEmpty()) return true
        return loop.size == 2 && loop[0] >= 0 && loop[0] < loop[1] && loop[1] <= frames
    }

    /**
     * Moves one loop edge to [frame], clamped so the loop stays valid in [0..frames].
     * [edge] 0 = start, 1 = end. A null loop starts from the whole sample [0, frames].
     */
    fun moveLoop(loop: IntArray?, edge: Int, frame: Int, frames: Int): IntArray? {
        if (frames <= 0) return null
        val cur = if (loop != null && loop.size == 2 && loop[0] >= 0 && loop[0] < loop[1] && loop[1] <= frames) loop
        else intArrayOf(0, frames)
        return if (edge == 0) {
            val s = frame.coerceIn(0, cur[1] - 1)
            intArrayOf(s, cur[1])
        } else {
            val e = frame.coerceIn(cur[0] + 1, frames)
            intArrayOf(cur[0], e)
        }
    }

    // ---- slices (loom_samples.js addCut/cutRange/moveCut/removeCut, exact integer math) ----

    /** First sample of the slice starting at fraction [f] of 65536 (loom_samples.cutAt). */
    fun cutAt(f: Int, n: Int): Int = Bank.cutAt(f, n)

    /** A new point at [f] (rounded): null when it cannot be there or is a duplicate (loom_samples.addCut). */
    fun addCut(cuts: IntArray?, f: Double, n: Int): IntArray? {
        if (f.isNaN() || f.isInfinite()) return null
        val old = if (cuts != null && cuts.isNotEmpty()) cuts else intArrayOf(0)
        val fr = Math.round(f).toInt().coerceIn(0, 65535)
        val c = (old.toList() + fr).distinct().sorted().toIntArray()
        if (c.size <= old.size) return null
        return if (Bank.cutsValid(c, n)) c else null
    }

    /**
     * The least and the most fraction point [k] (not the first) can take while every slice stays
     * >= CUT_MIN samples (loom_samples.cutRange): [lo, hi].
     */
    fun cutRange(cuts: IntArray, k: Int, n: Int): IntArray {
        if (k < 1 || k >= cuts.size || n <= 0) return intArrayOf(cuts.getOrElse(k) { 0 }, cuts.getOrElse(k) { 0 })
        val gap = ceil((Bank.CUT_MIN + 1).toDouble() * 65536.0 / n).toInt()
        val next = if (k + 1 < cuts.size) cuts[k + 1] else 65536
        return intArrayOf(
            min(cuts[k], cuts[k - 1] + gap),
            max(cuts[k], next - gap),
        )
    }

    /** Moves point [k] (not the first) to [f], stopped at its neighbours (loom_samples.moveCut). */
    fun moveCut(cuts: IntArray?, k: Int, f: Double, n: Int): IntArray? {
        if (cuts == null || k < 1 || k >= cuts.size) return cuts
        if (f.isNaN() || f.isInfinite()) return cuts
        val r = cutRange(cuts, k, n)
        val c = cuts.copyOf()
        c[k] = max(r[0], min(r[1], Math.round(f).toInt().coerceIn(0, 65535)))
        return if (Bank.cutsValid(c, n)) c else cuts
    }

    /** Removes point [k] (not the first); the last movable one leaves none (null) (loom_samples.removeCut). */
    fun removeCut(cuts: IntArray?, k: Int): IntArray? {
        if (cuts == null || k < 1 || k >= cuts.size) return cuts
        return if (cuts.size > 2) cuts.filterIndexed { i, _ -> i != k }.toIntArray() else null
    }

    // ---- slot frames / PCM decode ----

    /** Effective rate of a KEPT/RAW slot (patched rate or the item's own). */
    fun itemRate(slot: BankDraftSlot): Int {
        val o = itemOf(slot)
        return slot.rate ?: o?.rate ?: Bank.WT_RATE
    }

    private fun itemOf(slot: BankDraftSlot): BankItem? = when (slot.kind) {
        BankDraftSlot.Kind.KEPT -> slot.original
        BankDraftSlot.Kind.RAW -> slot.raw
        BankDraftSlot.Kind.NEW -> null
    }

    /**
     * Frames in the slot's loop coordinate system: NEW loops live in source WAV frames; KEPT/RAW
     * loops live in the item's (possibly resampled) frames at its current rate.
     */
    fun loopFrames(slot: BankDraftSlot, defaultRate: Int? = null): Int {
        if (slot.kind == BankDraftSlot.Kind.NEW)
            return (slot.srcFrames ?: 0L).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
        val o = itemOf(slot) ?: return 0
        if (Bank.isWt(o)) return o.n
        return resampledFrames(o, itemRate(slot))
    }

    /**
     * Frames used to validate slice points: the shortest stored length among the allowed target
     * rates, as on the official page (cutLen: NEW auto checks every RATES rate, a chosen rate only
     * that one; KEPT/RAW use their current rate's length).
     */
    fun cutFrames(slot: BankDraftSlot, defaultRate: Int? = null, chosenRate: Int = 0): Int {
        if (slot.kind == BankDraftSlot.Kind.NEW) {
            val srcFrames = (slot.srcFrames ?: 0L).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
            val sr = slot.srcRate ?: 0
            if (srcFrames <= 0 || sr <= 0) return srcFrames
            val rates: List<Int> = when {
                slot.rate != null -> listOf(slot.rate!!)
                defaultRate != null -> listOf(defaultRate)
                chosenRate > 0 -> listOf(chosenRate)
                else -> Bank.RATES.toList()
            }
            return rates.minOf { r -> if (r == sr) srcFrames else Bank.resampledLength(srcFrames, sr, r) }
        }
        return loopFrames(slot, defaultRate)
    }

    private fun resampledFrames(o: BankItem, targetRate: Int): Int {
        val src = if (o.adpcm.isNotEmpty()) o.n else (o.samples?.size ?: o.n)
        val sr = o.rate ?: return src
        return if (targetRate != sr) Bank.resampledLength(src, sr, targetRate) else src
    }

    /** PCM frames of a bank item at its (possibly patched) rate: ADPCM decode, or resample via atRateKept. */
    fun pcmOf(item: BankItem, rate: Int? = null): IntArray {
        if (Bank.isWt(item)) return IntArray(0)
        val target = rate ?: item.rate ?: 0
        if (item.rate != null && target > 0 && target != item.rate) {
            val q = Bank.atRateKept(item, target)
            return q.samples ?: IntArray(0)
        }
        if (item.adpcm.isNotEmpty()) return Bank.imaDecode(item.adpcm, item.n)
        return item.samples ?: IntArray(0)
    }

    /** Decoded PCM for a draft slot (NEW: staged WAV source frames; KEPT/RAW: bank audio at its current rate). */
    fun pcmForSlot(slot: BankDraftSlot, inbox: File?): IntArray? {
        if (slot.isWavetable) return null
        return when (slot.kind) {
            BankDraftSlot.Kind.NEW -> {
                val file = slot.file ?: return null
                val dir = inbox ?: return null
                if (file.isBlank() || file.contains('/') || file.contains('\\') || file == ".." || file == ".") return null
                val f = File(dir, file)
                if (!f.isFile) return null
                runCatching { Bank.readWav(f.readBytes()).x }.getOrNull()?.let { x ->
                    IntArray(x.size) { i -> Math.round(x[i]).toInt().coerceIn(-32768, 32767) }
                }
            }
            BankDraftSlot.Kind.KEPT, BankDraftSlot.Kind.RAW -> itemOf(slot)?.let { pcmOf(it, itemRate(slot)) } ?: IntArray(0)
        }
    }

    /** Waveform peaks + frames for the slot's waveform editor; null for wavetables/no audio. */
    fun forSlot(slot: BankDraftSlot, inbox: File?, buckets: Int = PEAK_BUCKETS): WaveformData? {
        if (slot.isWavetable) return null
        return when (slot.kind) {
            BankDraftSlot.Kind.NEW -> {
                val file = slot.file ?: return null
                val dir = inbox ?: return null
                if (file.isBlank() || file.contains('/') || file.contains('\\') || file == ".." || file == ".") return null
                val f = File(dir, file)
                if (!f.isFile) return null
                val w = runCatching { Bank.readWav(f.readBytes()) }.getOrNull() ?: return null
                WaveformData(frames = w.x.size, rate = w.rate, peaks = peaksOfDouble(w.x, buckets))
            }
            BankDraftSlot.Kind.KEPT, BankDraftSlot.Kind.RAW -> {
                val o = itemOf(slot) ?: return null
                if (Bank.isWt(o)) return null
                val r = itemRate(slot)
                val pcm = pcmOf(o, r)
                WaveformData(frames = pcm.size, rate = r, peaks = peaks(pcm, buckets))
            }
        }
    }
}
