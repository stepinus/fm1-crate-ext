package com.toonvank.crate

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.io.File

/**
 * Minimal 16-bit mono PCM WAV reader and AudioTrack preview for generated tinygroove pads
 * (22.05 kHz, <= 1 s). No streaming/looping: one pad plays once.
 */
object PackAudio {
    data class Pcm(val rate: Int, val samples: ShortArray)

    /** Reads a canonical 16-bit mono WAV; returns null when the file is unreadable/unsupported. */
    fun readWav(file: File): Pcm? = runCatching {
        val b = file.readBytes()
        if (b.size < 44) return null
        fun u16(o: Int): Int = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
        fun u32(o: Int): Int =
            (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) or
                ((b[o + 2].toInt() and 0xFF) shl 16) or ((b[o + 3].toInt() and 0xFF) shl 24)
        var pos = 12
        var rate = 0
        var channels = 0
        var bits = 0
        var dataOff = -1
        var dataLen = 0
        while (pos + 8 <= b.size) {
            val id = String(b, pos, 4, Charsets.US_ASCII)
            val n = u32(pos + 4)
            if (id == "fmt " && pos + 24 <= b.size) {
                channels = u16(pos + 10)
                rate = u32(pos + 12)
                bits = u16(pos + 22)
            }
            if (id == "data") {
                dataOff = pos + 8
                dataLen = minOf(n, b.size - dataOff).coerceAtLeast(0)
                break
            }
            if (n < 0) break
            pos += 8 + n + (n and 1)
        }
        if (dataOff < 0 || channels != 1 || bits != 16 || rate <= 0 || dataLen < 2) return null
        val count = dataLen / 2
        val samples = ShortArray(count) { i ->
            ((b[dataOff + 2 * i].toInt() and 0xFF) or (b[dataOff + 2 * i + 1].toInt() shl 8)).toShort()
        }
        Pcm(rate, samples)
    }.getOrNull()

    /** Builds a static-mode AudioTrack loaded with [pcm] (caller plays and releases it). */
    fun newTrack(pcm: Pcm): AudioTrack {
        val bytes = pcm.samples.size * 2
        val min = runCatching {
            AudioTrack.getMinBufferSize(pcm.rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        }.getOrDefault(bytes).coerceAtLeast(bytes)
        val fmt = AudioFormat.Builder()
            .setSampleRate(pcm.rate)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(fmt)
            .setBufferSizeInBytes(maxOf(min, bytes))
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()
        track.write(pcm.samples, 0, pcm.samples.size)
        return track
    }
}