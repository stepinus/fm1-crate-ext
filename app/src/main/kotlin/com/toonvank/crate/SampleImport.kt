package com.toonvank.crate

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import fm1.core.Bank
import fm1.core.SampleFormats
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** SAF import into the Samples inbox: WAV is validated and copied; other audio is decoded to 16-bit WAV via MediaExtractor/MediaCodec. */
object SampleImport {
    private const val MAX_BYTES = 64 * 1024 * 1024
    /** Decoded PCM buffer cap (16 MB = 8M mono 16-bit frames). */
    private const val MAX_DECODED_BYTES = 16 * 1024 * 1024
    private const val ENCODING_PCM_24BIT_PACKED = 21
    private const val ENCODING_PCM_32BIT = 22

    /** True only for PCM (tag 1 with 8/16/24/32 bits) or IEEE float (tag 3 with 32 bits), incl. WAVE_FORMAT_EXTENSIBLE. */
    private fun isPcmOrFloatWav(buf: ByteArray): Boolean {
        if (buf.size < 12) return false
        fun tag(o: Int): String = buildString { for (i in 0 until 4) append((buf[o + i].toInt() and 0xFF).toChar()) }
        if (tag(0) != "RIFF" || tag(8) != "WAVE") return false
        var i = 12L
        val len = buf.size.toLong()
        while (i + 8 <= len) {
            // chunk header bounds are guaranteed by the loop condition; chunk payload/counters use Long to avoid overflow
            val id = tag(i.toInt())
            val o4 = i.toInt() + 4
            val n = (buf[o4].toLong() and 0xFF) or ((buf[o4 + 1].toLong() and 0xFF) shl 8) or
                ((buf[o4 + 2].toLong() and 0xFF) shl 16) or ((buf[o4 + 3].toLong() and 0xFF) shl 24)
            if (id == "fmt ") {
                if (n < 16 || n > len - (i + 8)) return false
                val fo = (i + 8).toInt()
                fun u16(o: Int): Int = (buf[o].toInt() and 0xFF) or ((buf[o + 1].toInt() and 0xFF) shl 8)
                var t = u16(fo)
                val bits = u16(fo + 14)
                if (t == 0xFFFE) {
                    if (n < 40) return false
                    t = u16(fo + 24) // first two bytes of the SubFormat GUID
                }
                return (t == 1 && bits in setOf(8, 16, 24, 32)) || (t == 3 && bits == 32)
            }
            val step = 8L + n + (n and 1L)
            if (step <= 8L || i + step > len) return false // malformed/truncated before fmt
            i += step
        }
        return false
    }

    fun displayName(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
    }

    fun importToInbox(context: Context, uri: Uri, inbox: File): File {
        inbox.mkdirs()
        val name = displayName(context, uri) ?: "sample.wav"
        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > MAX_BYTES) throw IllegalArgumentException("file larger than 64 MB")
                out.write(buf, 0, n)
            }
            out.toByteArray()
        } ?: throw IllegalArgumentException("cannot open the selected file")
        // Only PCM/float WAV is copied as-is; AIFF/AIFC is decoded to 16-bit WAV; other audio goes through MediaExtractor/MediaCodec.
        val wav: ByteArray = if (isPcmOrFloatWav(bytes)) {
            Bank.readWav(bytes) // validates RIFF/WAVE/fmt/data and supported encoding
            bytes
        } else if (SampleFormats.isAiff(bytes)) {
            val decoded = try {
                SampleFormats.aiffToWav(bytes)
            } catch (e: Throwable) {
                throw IllegalArgumentException("AIFF: ${e.message ?: e::class.simpleName}")
            }
            Bank.readWav(decoded)
            decoded
        } else {
            try {
                transcodeToWav(context, uri)
            } catch (e: IllegalArgumentException) {
                throw e
            } catch (e: Throwable) {
                throw IllegalArgumentException("не удалось декодировать аудио: ${e.message ?: e::class.simpleName}", e)
            }
        }
        Bank.readWav(wav)
        val base = Bank.cleanName(name.substringBeforeLast('.')).ifBlank { "sample" }
        var f = File(inbox, "$base.wav")
        var k = 2
        while (f.exists()) { f = File(inbox, "${base}_$k.wav"); k++ }
        f.writeBytes(wav)
        return f
    }

    /** Decodes the first audio track (mp3/ogg/m4a/aac...) into a mono/stereo 16-bit PCM WAV. */
    private fun transcodeToWav(context: Context, uri: Uri): ByteArray {
        val ex = MediaExtractor()
        var dec: MediaCodec? = null
        try {
            ex.setDataSource(context, uri, null)
            var track = -1
            var fmt: MediaFormat? = null
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) { track = i; fmt = f; break }
            }
            if (track < 0 || fmt == null) throw IllegalArgumentException("no audio track in the selected file")
            ex.selectTrack(track)
            val mime = fmt.getString(MediaFormat.KEY_MIME)!!
            var ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            dec = MediaCodec.createDecoderByType(mime)
            dec.configure(fmt, null, null, 0)
            dec.start()
            val out = ByteArrayOutputStream()
            val info = MediaCodec.BufferInfo()
            var inDone = false
            var outDone = false
            var pcmEnc = AudioFormat.ENCODING_PCM_16BIT
            var guard = 0
            while (!outDone && guard++ < 200_000) {
                if (!inDone) {
                    val ii = dec.dequeueInputBuffer(10_000)
                    if (ii >= 0) {
                        val ib = dec.getInputBuffer(ii)!!
                        val sz = ex.readSampleData(ib, 0)
                        if (sz < 0) {
                            dec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inDone = true
                        } else {
                            dec.queueInputBuffer(ii, 0, sz, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val oi = dec.dequeueOutputBuffer(info, 10_000)
                if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val nf = dec.outputFormat
                    ch = nf.getInteger(MediaFormat.KEY_CHANNEL_COUNT, ch)
                    rate = nf.getInteger(MediaFormat.KEY_SAMPLE_RATE, rate)
                    if (Build.VERSION.SDK_INT >= 24) {
                        pcmEnc = runCatching { nf.getInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT) }
                            .getOrDefault(AudioFormat.ENCODING_PCM_16BIT)
                    }
                } else if (oi >= 0) {
                    if (info.size > 0) {
                        val ob = dec.getOutputBuffer(oi)!!
                        ob.position(info.offset); ob.limit(info.offset + info.size)
                        val arr = ByteArray(info.size)
                        ob.get(arr)
                        val pcm16 = when (pcmEnc) {
                            AudioFormat.ENCODING_PCM_16BIT -> arr
                            AudioFormat.ENCODING_PCM_FLOAT -> floatToPcm16(arr)
                            AudioFormat.ENCODING_PCM_8BIT -> pcm8To16(arr)
                            ENCODING_PCM_24BIT_PACKED -> pcm24To16(arr)
                            ENCODING_PCM_32BIT -> pcm32To16(arr)
                            else -> throw IllegalArgumentException("decoder output PCM encoding $pcmEnc is not supported (only 8/16/24/32-bit int and float32)")
                        }
                        if (out.size() + pcm16.size > MAX_DECODED_BYTES)
                            throw IllegalArgumentException("decoded PCM larger than ${MAX_DECODED_BYTES / (1024 * 1024)} MB")
                        out.write(pcm16)
                    }
                    dec.releaseOutputBuffer(oi, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outDone = true
                }
            }
            val pcm = out.toByteArray()
            if (pcm.size < 2) throw IllegalArgumentException("decoder produced no PCM")
            return wrapWav(pcm, rate, ch)
        } finally {
            runCatching { dec?.stop() }
            runCatching { dec?.release() }
            runCatching { ex.release() }
        }
    }

    private fun floatToPcm16(src: ByteArray): ByteArray {
        val n = src.size / 4
        val bb = ByteBuffer.wrap(src).order(ByteOrder.LITTLE_ENDIAN)
        val le = ByteBuffer.allocate(2 * n).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until n) {
            val v = (bb.float * 32767f).coerceIn(-32768f, 32767f).toInt()
            le.putShort(v.toShort())
        }
        return le.array()
    }

    private fun pcm8To16(src: ByteArray): ByteArray {
        val le = ByteBuffer.allocate(src.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (b in src) {
            val s = ((b.toInt() and 0xFF) - 128) shl 8
            le.putShort(s.toShort())
        }
        return le.array()
    }

    private fun pcm24To16(src: ByteArray): ByteArray {
        val n = src.size / 3
        val le = ByteBuffer.allocate(n * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until n) {
            val p = i * 3
            val v = (src[p].toInt() and 0xFF) or ((src[p + 1].toInt() and 0xFF) shl 8) or ((src[p + 2].toInt() and 0xFF) shl 16)
            le.putShort((v shr 8).toShort())
        }
        return le.array()
    }

    private fun pcm32To16(src: ByteArray): ByteArray {
        val n = src.size / 4
        val bb = ByteBuffer.wrap(src).order(ByteOrder.LITTLE_ENDIAN)
        val le = ByteBuffer.allocate(n * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until n) le.putShort((bb.int shr 16).toShort())
        return le.array()
    }

    private fun wrapWav(pcm: ByteArray, rate: Int, channels: Int): ByteArray {
        val hdr = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        hdr.put("RIFF".toByteArray(Charsets.US_ASCII)); hdr.putInt(36 + pcm.size)
        hdr.put("WAVE".toByteArray(Charsets.US_ASCII)); hdr.put("fmt ".toByteArray(Charsets.US_ASCII))
        hdr.putInt(16); hdr.putShort(1); hdr.putShort(channels.toShort())
        hdr.putInt(rate); hdr.putInt(rate * channels * 2)
        hdr.putShort((channels * 2).toShort()); hdr.putShort(16)
        hdr.put("data".toByteArray(Charsets.US_ASCII)); hdr.putInt(pcm.size)
        return hdr.array() + pcm
    }
}