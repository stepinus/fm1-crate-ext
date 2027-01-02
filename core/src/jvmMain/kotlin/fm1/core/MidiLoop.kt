package fm1.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.File

/** One sounding note of a MIDI loop. Ticks are at [MidiLoop.PPQ] (480, 4/4). */
@Serializable
data class MidiLoopNote(
    val pitch: Int,
    val velocity: Int = 90,
    val startTick: Int,
    val durTick: Int,
    /** Zero-based MIDI channel (0..15); drums part uses 9 (channel 10). */
    val channel: Int = 0,
)

/** One track/part of a loop: role (`drums`, `bass`, `melody`), channel, GM program and notes. */
@Serializable
data class MidiLoopPart(
    val role: String,
    val channel: Int = 0,
    val program: Int = 0,
    val notes: List<MidiLoopNote> = emptyList(),
)

/**
 * A generated MIDI loop: symbolic notes + model/seed/params provenance. Stored as JSON next to a
 * `.mid` file in the local loop library and exported/imported as Standard MIDI File type 1.
 */
@Serializable
data class MidiLoop(
    val id: String,
    val name: String = "",
    /** `drumsedge` or `midimus-v2` (or `import`). */
    val modelId: String = "",
    val bars: Int = 4,
    val bpm: Int = 120,
    val key: String = "",
    val scale: String = "",
    val style: String = "",
    val prompt: String = "",
    /** MidiMus instrument (melody) / desired note count; stored so «Повторить с тем же seed» rebuilds the same prompt. */
    val instrument: String = "",
    val requestedNotes: Int = 24,
    val heat: Double = DrumsEdge.DEFAULT_HEAT,
    val fill: Boolean = false,
    val seed: Long = 0L,
    val tags: List<String> = emptyList(),
    val parts: List<MidiLoopPart> = emptyList(),
    val createdAt: Long = 0L,
) {
    val ticksPerBeat: Int get() = PPQ
    val barTicks: Int get() = PPQ * 4
    val totalTicks: Int get() = bars * barTicks
    val noteCount: Int get() = parts.sumOf { it.notes.size }
    val durationMs: Long get() = (totalTicks.toLong() * 60_000L / (bpm.coerceAtLeast(1) * PPQ))

    companion object {
        const val PPQ = 480
        const val BARS_PER_BEAT = 4
    }
}

/** Flattened playback/MIDI event. [on] false = note-off. */
data class MidiLoopEvent(
    val tick: Int,
    val channel: Int,
    val pitch: Int,
    val velocity: Int,
    val on: Boolean,
)

/** Pure helpers shared by all loop models: slicing to bars, event/flatten and PPQ conversion. */
object MidiLoopOps {
    /** Clips [loop] to the first [bars] bars (4/4), clamping notes crossing the end. */
    fun sliceBars(loop: MidiLoop, bars: Int): MidiLoop {
        require(bars >= 1) { "bars должен быть >= 1, получено $bars" }
        val limit = bars * loop.barTicks
        val parts = loop.parts.map { part ->
            part.copy(notes = part.notes.mapNotNull { n ->
                if (n.startTick >= limit) null
                else n.copy(durTick = n.durTick.coerceAtMost(limit - n.startTick).coerceAtLeast(1))
            })
        }
        return loop.copy(bars = bars, parts = parts)
    }

    /** Flattens all parts to note-on/note-off events sorted by tick (note-off before note-on on ties). */
    fun events(loop: MidiLoop): List<MidiLoopEvent> {
        val out = ArrayList<MidiLoopEvent>()
        for (part in loop.parts) for (n in part.notes) {
            val ch = if (n.channel in 0..15) n.channel else part.channel
            out += MidiLoopEvent(n.startTick, ch, n.pitch, n.velocity, true)
            out += MidiLoopEvent(n.startTick + n.durTick, ch, n.pitch, 0, false)
        }
        out.sortWith(compareBy<MidiLoopEvent> { it.tick }.thenBy { if (it.on) 1 else 0 }.thenBy { it.channel }.thenBy { it.pitch })
        return out
    }

    /** Snaps note starts (and duration, min 1 grid step) to a `stepsPerBeat` grid (12 for MidiMus). */
    fun quantize(loop: MidiLoop, gridTicks: Int): MidiLoop {
        require(gridTicks >= 1)
        val parts = loop.parts.map { part ->
            part.copy(notes = part.notes.map { n ->
                val st = Math.round(n.startTick.toDouble() / gridTicks).toInt() * gridTicks
                val dur = Math.round(n.durTick.toDouble() / gridTicks).toInt().coerceAtLeast(1) * gridTicks
                n.copy(startTick = st.coerceAtLeast(0), durTick = dur)
            })
        }
        return loop.copy(parts = parts)
    }

    /** Tempo-tagged MIDI type-1 bytes for [loop] (format 1, PPQ 480, tempo track + one track per part). */
    fun toMidiBytes(loop: MidiLoop): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("MThd".toByteArray(Charsets.US_ASCII))
        writeInt32(out, 6)
        writeInt16(out, 1) // format 1
        writeInt16(out, 1 + loop.parts.size)
        writeInt16(out, loop.ticksPerBeat)

        // Tempo/meta track
        val meta = TrackWriter()
        val tempoUsPerBeat = (60_000_000 / loop.bpm.coerceAtLeast(1)).coerceAtLeast(1000)
        meta.event(0, byteArrayOf(0xFF.toByte(), 0x51, 0x03, (tempoUsPerBeat shr 16).toByte(), (tempoUsPerBeat shr 8).toByte(), tempoUsPerBeat.toByte()))
        meta.end(loop.totalTicks.coerceAtLeast(1))
        meta.writeTo(out)

        for (part in loop.parts) {
            val tr = TrackWriter()
            val ch = part.channel.coerceIn(0, 15)
            tr.event(0, byteArrayOf(((0xC0 or ch) and 0xFF).toByte(), (part.program and 0x7F).toByte()))
            val evs = ArrayList<Triple<Int, Boolean, MidiLoopNote>>()
            for (n in part.notes) {
                val c = if (n.channel in 0..15) n.channel else ch
                evs += Triple(n.startTick, true, n.copy(channel = c))
                evs += Triple(n.startTick + n.durTick, false, n.copy(channel = c))
            }
            evs.sortWith(compareBy<Triple<Int, Boolean, MidiLoopNote>> { it.first }.thenBy { if (it.second) 1 else 0 }.thenBy { it.third.pitch })
            for ((tick, on, n) in evs) {
                val c = n.channel
                val status = ((if (on) 0x90 else 0x80) or c).toByte()
                val vel = if (on) n.velocity.coerceIn(1, 127) else 0
                tr.event(tick, byteArrayOf(status, (n.pitch and 0x7F).toByte(), vel.toByte()))
            }
            tr.end(maxOf(loop.totalTicks, evs.lastOrNull()?.first ?: 0))
            tr.writeTo(out)
        }
        return out.toByteArray()
    }

    /** Parses Standard MIDI File bytes (format 0/1) into a [MidiLoop] at PPQ 480. Null when not a valid SMF. */
    fun fromMidiBytes(bytes: ByteArray, id: String, name: String = "", modelId: String = "import"): MidiLoop? {
        if (bytes.size < 14 || String(bytes, 0, 4, Charsets.US_ASCII) != "MThd") return null
        val format = readInt16(bytes, 8)
        val ntrks = readInt16(bytes, 10)
        val division = readInt16(bytes, 12)
        if (format !in 0..1 || ntrks < 1 || division <= 0 || (division and 0x8000) != 0) return null
        var pos = 8 + readInt32(bytes, 4)
        // Collect tempo + note events per track.
        var tempoUsPerBeat = 500_000
        val rawParts = ArrayList<MidiLoopPart>()
        var maxTick = 0
        var globalChannel = 0
        for (t in 0 until ntrks) {
            if (pos + 8 > bytes.size) return rawParts.isEmpty()?.let { null } ?: null
            if (String(bytes, pos, 4, Charsets.US_ASCII) != "MTrk") return null
            val len = readInt32(bytes, pos + 4)
            var p = pos + 8
            val end = minOf(bytes.size, p + len)
            var tick = 0
            var running = 0
            // Open notes: key (channel, pitch) -> (startTick, velocity)
            val open = LinkedHashMap<Int, Pair<Int, Int>>()
            var notes = ArrayList<MidiLoopNote>()
            var program = 0
            var trackChannel = -1
            while (p < end) {
                val (delta, np) = readVarLen(bytes, p)
                p = np
                if (p >= end) break
                tick += delta
                var b = bytes[p].toInt() and 0xFF
                if (b < 0x80) {
                    if (running == 0) return null
                    b = running
                } else {
                    p++
                    if (b < 0xF0) running = b
                }
                when {
                    b == 0xFF -> {
                        if (p >= end) break
                        val type = bytes[p++].toInt() and 0xFF
                        val (mlen, np2) = readVarLen(bytes, p)
                        p = np2
                        if (type == 0x51 && mlen >= 3 && p + 2 < bytes.size) {
                            tempoUsPerBeat = ((bytes[p].toInt() and 0xFF) shl 16) or ((bytes[p + 1].toInt() and 0xFF) shl 8) or (bytes[p + 2].toInt() and 0xFF)
                        }
                        p += mlen
                    }
                    b == 0xF0 || b == 0xF7 -> {
                        val (slen, np2) = readVarLen(bytes, p)
                        p = np2 + slen
                    }
                    b in 0x80..0xEF -> {
                        val kind = b and 0xF0
                        val ch = b and 0x0F
                        when (kind) {
                            0xC0 -> {
                                if (p >= end) break
                                val prog = bytes[p++].toInt() and 0x7F
                                if (notes.isEmpty()) { program = prog; trackChannel = ch }
                                else {
                                    rawParts += MidiLoopPart(roleOf(ch), ch, program, notes)
                                    notes = ArrayList()
                                    program = prog
                                    trackChannel = ch
                                }
                                running = b
                            }
                            0xD0 -> { if (p < end) p++; running = b }
                            else -> {
                                if (p + 1 >= end) break
                                val d1 = bytes[p++].toInt() and 0x7F
                                val d2 = bytes[p++].toInt() and 0x7F
                                running = b
                                when (kind) {
                                    0x90 -> if (d2 > 0) open[ch * 128 + d1] = tick to d2
                                        else open.remove(ch * 128 + d1)?.let { (st, v) ->
                                            notes += MidiLoopNote(d1, v, st, (tick - st).coerceAtLeast(1), ch)
                                        }
                                    0x80 -> open.remove(ch * 128 + d1)?.let { (st, v) ->
                                        notes += MidiLoopNote(d1, v, st, (tick - st).coerceAtLeast(1), ch)
                                    }
                                    else -> {}
                                }
                            }
                        }
                    }
                    else -> {}
                }
                if (tick > maxTick) maxTick = tick
                if (globalChannel < 0) globalChannel = 0
            }
            for ((key, pair) in open) {
                val (st, v) = pair
                notes += MidiLoopNote(key and 0x7F, v, st, (tick - st).coerceAtLeast(1), key shr 7)
            }
            if (notes.isNotEmpty()) {
                rawParts += MidiLoopPart(roleOf(if (trackChannel >= 0) trackChannel else 0), if (trackChannel >= 0) trackChannel else 0, program, notes)
            }
            pos = end
        }
        if (rawParts.isEmpty() && maxTick == 0) return null
        val scale = MidiLoop.PPQ.toDouble() / division
        fun norm(t: Int) = Math.round(t * scale).toInt()
        val parts = rawParts.map { part ->
            part.copy(notes = part.notes.map { n -> n.copy(startTick = norm(n.startTick), durTick = norm(n.durTick).coerceAtLeast(1)) })
        }
        val scaledMax = norm(maxTick)
        val barTicks = MidiLoop.PPQ * 4
        val bars = maxOf(1, (scaledMax + barTicks - 1) / barTicks)
        val bpm = (60_000_000.0 / tempoUsPerBeat).toInt().coerceIn(20, 300)
        return MidiLoop(
            id = id, name = name, modelId = modelId, bars = bars, bpm = bpm,
            parts = parts,
        )
    }

    private fun roleOf(channel: Int): String = when (channel) {
        9 -> "drums"
        1 -> "bass"
        else -> "melody"
    }

    private fun readInt16(b: ByteArray, o: Int) = ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)
    private fun readInt32(b: ByteArray, o: Int) =
        ((b[o].toInt() and 0xFF) shl 24) or ((b[o + 1].toInt() and 0xFF) shl 16) or ((b[o + 2].toInt() and 0xFF) shl 8) or (b[o + 3].toInt() and 0xFF)
    private fun writeInt16(out: ByteArrayOutputStream, v: Int) { out.write((v shr 8) and 0xFF); out.write(v and 0xFF) }
    private fun writeInt32(out: ByteArrayOutputStream, v: Int) {
        out.write((v shr 24) and 0xFF); out.write((v shr 16) and 0xFF); out.write((v shr 8) and 0xFF); out.write(v and 0xFF)
    }
    private fun writeVarLen(out: ByteArrayOutputStream, v0: Int) {
        var v = v0 and 0x0FFFFFFF
        val buf = IntArray(5); var n = 0
        buf[n++] = v and 0x7F
        while (true) { v = v shr 7; if (v == 0) break; buf[n++] = (v and 0x7F) or 0x80 }
        for (i in n - 1 downTo 0) out.write(buf[i])
    }
    private fun readVarLen(b: ByteArray, start: Int): Pair<Int, Int> {
        var p = start; var v = 0
        for (i in 0 until 4) {
            if (p >= b.size) return v to p
            val c = b[p++].toInt() and 0xFF
            v = (v shl 7) or (c and 0x7F)
            if ((c and 0x80) == 0) break
        }
        return v to p
    }

    private class TrackWriter {
        private val events = ArrayList<Pair<Int, ByteArray>>()
        fun event(tick: Int, data: ByteArray) { events += tick to data }
        fun end(tick: Int) { events += tick to byteArrayOf(0xFF.toByte(), 0x2F, 0x00) }
        fun writeTo(out: ByteArrayOutputStream) {
            val body = ByteArrayOutputStream()
            var last = 0
            for ((tick, data) in events.sortedBy { it.first }) {
                writeVarLen(body, (tick - last).coerceAtLeast(0))
                body.write(data)
                last = tick
            }
            out.write("MTrk".toByteArray(Charsets.US_ASCII))
            writeInt32(out, body.size())
            out.write(body.toByteArray())
        }
    }
}

/** Serialization of a [MidiLoop] to/from JSON (used by the loop library and chat tool responses). */
object MidiLoopJson {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    fun encode(loop: MidiLoop): String = json.encodeToString(loop)
    fun decode(text: String): MidiLoop? = runCatching { json.decodeFromString<MidiLoop>(text) }.getOrNull()
}

/**
 * Local loop library: `filesDir/loops/<id>.json` (metadata + notes) and `<id>.mid` (Standard MIDI
 * File), survives app restarts. Import of a `.mid` file parses it into a loop and stores both
 * files; export returns the `.mid` bytes.
 */
class MidiLoopLibrary(val dir: File) {
    init { dir.mkdirs() }

    fun list(): List<MidiLoop> {
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: return emptyList()
        return files.mapNotNull { f -> MidiLoopJson.decode(runCatching { f.readText() }.getOrDefault("")) }
            .sortedByDescending { it.createdAt }
    }

    fun load(id: String): MidiLoop? {
        if (!safeId(id)) return null
        val f = File(dir, "$id.json")
        if (!f.isFile) return null
        return MidiLoopJson.decode(runCatching { f.readText() }.getOrDefault(""))
    }

    /** Saves JSON + `.mid`; returns the stored loop. */
    fun save(loop: MidiLoop): MidiLoop {
        require(safeId(loop.id)) { "некорректный id лупа '${loop.id}'" }
        dir.mkdirs()
        val jsonFile = File(dir, "${loop.id}.json")
        val midFile = File(dir, "${loop.id}.mid")
        jsonFile.writeText(MidiLoopJson.encode(loop))
        midFile.writeBytes(MidiLoopOps.toMidiBytes(loop))
        return loop
    }

    fun delete(id: String): Boolean {
        if (!safeId(id)) return false
        val ok = File(dir, "$id.json").delete()
        File(dir, "$id.mid").delete()
        return ok
    }

    /** Parses `.mid` bytes and stores the loop; returns the stored loop or null for an invalid file. */
    fun importMidi(bytes: ByteArray, name: String, createdAt: Long = 0L, tags: List<String> = emptyList()): MidiLoop? {
        val id = newId("import")
        val parsed = MidiLoopOps.fromMidiBytes(bytes, id, name = name.takeIf { it.isNotBlank() } ?: id, modelId = "import") ?: return null
        return save(parsed.copy(tags = tags, createdAt = createdAt))
    }

    /** Bytes of the stored `.mid` (re-encoded if the file is missing). */
    fun exportMidi(id: String): ByteArray? {
        if (!safeId(id)) return null
        val mid = File(dir, "$id.mid")
        if (mid.isFile) return runCatching { mid.readBytes() }.getOrNull()
        val loop = load(id) ?: return null
        return MidiLoopOps.toMidiBytes(loop)
    }

    fun newId(prefix: String): String = "$prefix-${java.util.UUID.randomUUID().toString()}"

    private fun safeId(id: String): Boolean = id.isNotBlank() && id.length <= 96 && id.all { it.isLetterOrDigit() || it == '-' || it == '_' || it == '.' }
}