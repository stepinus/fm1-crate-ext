package fm1.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin

/**
 * Small offline MIDI synth for loop preview in the app (no external soundfont): renders a
 * [MidiLoop] into mono 16-bit PCM at [SAMPLE_RATE]. Melody uses a soft square/triangle tone,
 * bass a triangle, drums (channel 10) simple kick/snare/hat/tom/crash models. Deterministic.
 */
object MidiLoopSynth {
    const val SAMPLE_RATE = 44_100

    fun render(loop: MidiLoop, sampleRate: Int = SAMPLE_RATE): ShortArray {
        val totalTicks = loop.totalTicks.coerceAtLeast(loop.barTicks)
        val ms = totalTicks.toLong() * 60_000L / (loop.bpm.coerceAtLeast(1) * MidiLoop.PPQ)
        val frames = ((ms * sampleRate) / 1000L).toInt().coerceIn(1, sampleRate * 64)
        val buf = DoubleArray(frames)
        val ticksPerSec = loop.bpm.toDouble() * MidiLoop.PPQ / 60.0
        val noise = Lcg(0x5EED1234L)
        for (part in loop.parts) {
            for (n in part.notes) {
                val start = (n.startTick / ticksPerSec * sampleRate).toInt()
                val dur = (n.durTick / ticksPerSec * sampleRate).toInt().coerceAtLeast(1)
                if (start >= frames) continue
                val vel = n.velocity.coerceIn(1, 127) / 127.0
                if ((n.channel and 0x0F) == 9) renderDrum(buf, start, n.pitch, vel, sampleRate, noise)
                else renderTone(buf, start, dur, n.pitch, vel, part.role == "bass", sampleRate)
            }
        }
        var peak = 0.0
        for (v in buf) if (abs(v) > peak) peak = abs(v)
        val gain = if (peak > 0.0) 0.85 / peak else 1.0
        return ShortArray(frames) { i -> (buf[i] * gain * 32767.0).toInt().coerceIn(-32768, 32767).toShort() }
    }

    private fun renderTone(buf: DoubleArray, start: Int, dur: Int, pitch: Int, vel: Double, bass: Boolean, sr: Int) {
        val freq = 440.0 * 2.0.pow((pitch - 69) / 12.0)
        val end = minOf(buf.size, start + dur + sr / 50)
        val phaseInc = 2.0 * PI * freq / sr
        val amp = vel * (if (bass) 0.55 else 0.38)
        var ph = 0.0
        for (i in start until end) {
            val t = (i - start).toDouble() / sr
            val env = if (i < start + dur) 1.0 else exp(-(t - dur.toDouble() / sr) * 18.0)
            val attack = minOf(1.0, t / 0.008)
            val x = (ph % (2 * PI)) / (2 * PI)
            val wave = if (bass) {
                // triangle
                4.0 * abs(x - 0.5) - 1.0
            } else {
                // soft square (sum of odd harmonics approximated) blended with sine
                0.6 * (if (x < 0.5) 1.0 else -1.0) + 0.4 * sin(2 * PI * x)
            }
            val decay = if (bass) exp(-t * 2.0) else exp(-t * 5.0)
            buf[i] += wave * amp * env * decay * attack
            ph += phaseInc
        }
    }

    private fun renderDrum(buf: DoubleArray, start: Int, pitch: Int, vel: Double, sr: Int, noise: Lcg) {
        val len = when (pitch) {
            36 -> (sr * 0.28).toInt()      // kick
            38, 39 -> (sr * 0.18).toInt()  // snare/clap
            42 -> (sr * 0.06).toInt()      // closed hat
            46 -> (sr * 0.28).toInt()      // open hat
            49, 51 -> (sr * 0.9).toInt()   // crash/ride
            else -> (sr * 0.22).toInt()    // toms
        }
        val end = minOf(buf.size, start + len)
        var ph = 0.0
        for (i in start until end) {
            val t = (i - start).toDouble() / sr
            val v: Double
            when (pitch) {
                36 -> {
                    val f = 115.0 * exp(-t * 18.0) + 42.0
                    ph += 2 * PI * f / sr
                    v = sin(ph) * exp(-t * 11.0)
                }
                38, 39 -> {
                    ph += 2 * PI * 185.0 / sr
                    v = 0.55 * sin(ph) * exp(-t * 20.0) + 0.45 * noise.nextDoubleSigned() * exp(-t * 26.0)
                }
                42, 46, 49, 51 -> {
                    val decay = if (pitch == 42) 70.0 else if (pitch == 46) 12.0 else 4.0
                    v = noise.nextDoubleSigned() * exp(-t * decay) * (if (pitch == 42) 0.45 else 0.6)
                }
                else -> {
                    val base = when (pitch) { 41 -> 82.0; 45 -> 110.0; else -> 147.0 }
                    ph += 2 * PI * base / sr
                    v = sin(ph) * exp(-t * 13.0)
                }
            }
            buf[i] += v * vel
        }
    }

    private class Lcg(seed: Long) {
        private var s = seed
        fun nextDoubleSigned(): Double {
            s = s * 6364136223846793005L + 1442695040888963407L
            val x = (s ushr 33).toInt()
            return (x / 2147483648.0).coerceIn(-1.0, 1.0) * 0.999
        }
    }
}