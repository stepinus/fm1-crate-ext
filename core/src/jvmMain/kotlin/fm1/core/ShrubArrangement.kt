package fm1.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * One arrangement for SHRUB: drums on DRUM CH, bass on BASS CH, chords/lead on IN CH, with the
 * channel setup and the warnings/conflicts that came up when it was built.
 */
@Serializable
data class ShrubArrangement(
    val bars: Int = 4,
    val bpm: Int = 120,
    val key: String = "A",
    val scale: String = "minor",
    val style: String = "funk",
    val channels: ShrubChannels = ShrubChannels(),
    val drums: List<MidiLoopNote> = emptyList(),
    val bass: List<MidiLoopNote> = emptyList(),
    val chords: List<MidiLoopNote> = emptyList(),
    val warnings: List<String> = emptyList(),
) {
    val barTicks: Int get() = MidiLoop.PPQ * 4
    val totalTicks: Int get() = bars * barTicks
    val noteCount: Int get() = drums.size + bass.size + chords.size

    /** Parts in playback order (drums, bass, chords); empty parts are left out. */
    fun parts(): List<MidiLoopPart> = buildList {
        if (drums.isNotEmpty()) add(MidiLoopPart("drums", channels.drumMidi, 0, drums))
        if (bass.isNotEmpty()) add(MidiLoopPart("bass", channels.bassMidi, 0, bass))
        if (chords.isNotEmpty()) add(MidiLoopPart("chords", channels.inMidi, 0, chords))
    }

    /** Unified [MidiLoop] view (used for playback, export `.mid` and the local loop library). */
    fun toLoop(): MidiLoop = MidiLoop(
        id = "not-saved",
        name = "SHRUB $bars такт. ${key} $scale, $bpm BPM",
        modelId = "shrub",
        bars = bars, bpm = bpm, key = key, scale = scale, style = style,
        tags = listOf("shrub", "drums", "bass", "chords"),
        parts = parts(),
    )

    /** Channel conflicts and range problems; empty list = playable plan. */
    fun validate(): List<String> {
        val out = ArrayList<String>()
        out += channels.validate()
        if (channels.inCh == channels.drumCh) out += "Конфликт каналов: IN CH и DRUM CH оба ${channels.inCh} — DRUM CH должен отличаться от IN CH"
        if (channels.drumCh == channels.bassCh) out += "Конфликт каналов: DRUM CH и BASS CH оба ${channels.drumCh}"
        if (channels.inCh == channels.bassCh) out += "Конфликт каналов: IN CH и BASS CH оба ${channels.inCh} — аккорды и бас смешаются"
        if (bars !in 1..8) out += "Длина SHRUB-фразы: 1..8 тактов (пресет 1 КБ), запрошено $bars"
        if (bpm !in 40..240) out += "BPM 40..240, запрошено $bpm"
        for (n in drums) {
            if (!ShrubProfile.isGmDrum(n.pitch)) out += "DRUM CH: нота ${n.pitch} не из GM-карты SHRUB"
            if (n.channel != channels.drumMidi) out += "DRUM CH: нота ${n.pitch} назначена на канал ${n.channel}, ожидался ${channels.drumMidi}"
        }
        for (n in bass) {
            if (n.channel != channels.bassMidi) out += "BASS CH: нота ${n.pitch} на канале ${n.channel}, ожидался ${channels.bassMidi}"
        }
        for (n in chords) {
            if (n.channel != channels.inMidi) out += "IN CH: нота ${n.pitch} на канале ${n.channel}, ожидался ${channels.inMidi}"
        }
        for (n in (drums + bass + chords)) {
            if (n.pitch !in 0..127) out += "Нота вне 0..127: ${n.pitch}"
            if (n.velocity !in 1..127) out += "Velocity вне 1..127: ${n.velocity}"
            if (n.startTick < 0 || n.startTick >= totalTicks) out += "Нота ${n.pitch} вне длины $bars тактов"
        }
        for (w in warnings) if (w !in out) out += w
        return out
    }

    /** Conflicting channels only (no warnings), for the UI badge. */
    fun conflicts(): List<String> = validate().filter { it.startsWith("Конфликт") }

    /** Every note as (tick, on, note) sorted in playback order (note-off before note-on on ties). */
    fun events(): List<Triple<Int, Boolean, MidiLoopNote>> {
        val out = ArrayList<Triple<Int, Boolean, MidiLoopNote>>()
        for (n in drums + bass + chords) {
            out += Triple(n.startTick, true, n)
            out += Triple(n.startTick + n.durTick, false, n)
        }
        out.sortWith(compareBy<Triple<Int, Boolean, MidiLoopNote>> { it.first }.thenBy { if (it.second) 1 else 0 }.thenBy { it.third.channel }.thenBy { it.third.pitch })
        return out
    }
}

/**
 * Builds [ShrubArrangement] plans from the app's generators:
 * - Drums Edge (2-bar GRU pattern) → DRUM CH mapped onto SHRUB's GM drum map;
 * - bass model → BASS CH (overlap = slide, velocity > 100 = accent);
 * - chords/lead → IN CH in the asked key/scale.
 */
object ShrubArrangementBuilder {
    /**
     * Builds a full drums + bass + chords plan. Deterministic: same seed and arguments give the
     * same arrangement. Drum style is a Drums Edge style (`funk`, `rock`, `house`, ...).
     */
    fun build(
        bars: Int = 4,
        bpm: Int = 120,
        key: String = "A",
        scale: String = "minor",
        style: String = "funk",
        seed: Long = 0L,
        channels: ShrubChannels = ShrubChannels(),
        withDrums: Boolean = true,
        withBass: Boolean = true,
        withChords: Boolean = true,
        heat: Double = DrumsEdge.DEFAULT_HEAT,
        fill: Boolean = false,
    ): ShrubArrangement {
        val b = bars.coerceIn(1, 8)
        val sc = ShrubScale.canonicalScale(scale) ?: "minor"
        val barTicks = MidiLoop.PPQ * 4
        val warnings = ArrayList<String>()

        val drums = if (withDrums) drumsEdgeNotes(b, bpm, style, seed, heat, fill, channels.drumMidi) else emptyList()
        val prog = progression(sc)
        val bass = if (withBass) bassNotes(b, sc, key, prog, barTicks, channels.bassMidi) else emptyList()
        val chords = if (withChords) chordNotes(b, sc, key, prog, barTicks, channels.inMidi) else emptyList()

        if (drums.isEmpty() && withDrums) warnings += "Drums Edge не дал нот для стиля '$style'"
        if (drums.any { !ShrubProfile.isGmDrum(it.pitch) }) warnings += "В DRUM CH попали ноты вне GM-карты SHRUB"
        if (bass.any { it.pitch > 60 }) warnings += "Бас выше C4: SHRUB BASS — моно-синт, обычно ниже C4"
        return ShrubArrangement(
            bars = b, bpm = bpm, key = key.uppercase(), scale = sc, style = style,
            channels = channels, drums = drums, bass = bass, chords = chords, warnings = warnings,
        )
    }

    /** Drums Edge (in-APK GRU) → SHRUB DRUM CH with the GM map; 2-bar pattern tiled to [bars]. */
    fun drumsEdgeNotes(bars: Int, bpm: Int, style: String, seed: Long, heat: Double, fill: Boolean, channel: Int): List<MidiLoopNote> {
        val styleName = style.trim().ifBlank { "rock" }
        if (DrumsEdge.styleOf(styleName) == null) return emptyList()
        val pattern = runCatching {
            DrumsEdge.generate(style = styleName, bpm = bpm.toDouble(), heat = heat.coerceIn(DrumsEdge.HEAT_MIN, DrumsEdge.HEAT_MAX), fill = fill, seed = seed, bar = 1)
        }.getOrNull() ?: return emptyList()
        val barTicks = MidiLoop.PPQ * 4
        val stepTicks = barTicks / DrumsEdge.STEPS_PER_BAR
        val barLen = pattern.steps.size.toLong() * stepTicks / DrumsEdge.STEPS_PER_BAR
        val native = ArrayList<MidiLoopNote>()
        for ((step, strokes) in pattern.steps.withIndex()) {
            for (stroke in strokes) {
                val pitch = ShrubProfile.DRUMS_EDGE_GM[stroke.cls] ?: ShrubProfile.gmNote(stroke.cls) ?: continue
                native += MidiLoopNote(pitch = pitch, velocity = stroke.velocity.coerceIn(1, 127), startTick = step * stepTicks, durTick = (stepTicks / 2).coerceAtLeast(1), channel = channel)
            }
        }
        val totalTicks = bars * barTicks
        val out = ArrayList<MidiLoopNote>()
        var offset = 0
        while (offset < totalTicks) {
            for (n in native) {
                val st = n.startTick + offset
                if (st < totalTicks) out += n.copy(startTick = st, durTick = n.durTick.coerceAtMost(totalTicks - st).coerceAtLeast(1))
            }
            offset += maxOf(barLen.toInt(), 1)
        }
        return out.sortedWith(compareBy<MidiLoopNote> { it.startTick }.thenBy { it.pitch })
    }

    /** Scale-degree chord progression (one degree per bar, 0-based). */
    fun progression(scale: String): List<Int> = when (scale) {
        "major", "lydian", "mixolydian" -> listOf(0, 5, 3, 4)
        "dorian" -> listOf(0, 3, 0, 4)
        "phrygian" -> listOf(0, 1, 0, 6)
        else -> listOf(0, 5, 3, 4) // i–VI–III–VII (natural / harmonic minor)
    }

    /**
     * Bass model on BASS CH: root of each bar's chord with a syncopated eighth pattern.
     * Overlap = slide (a note rings into the next same-pitch note) and velocity > 100 = accent.
     */
    fun bassNotes(bars: Int, scale: String, key: String, prog: List<Int>, barTicks: Int, channel: Int): List<MidiLoopNote> {
        val out = ArrayList<MidiLoopNote>()
        val eighth = barTicks / 8
        val hits = listOf(0 to false, 3 to true, 6 to false, 7 to false)
        for (bar in 0 until bars) {
            val deg = prog[bar % prog.size]
            val root = ShrubScale.degree(key, scale, deg, 2)
            val bassRoot = if (root > 52) root - 12 else root
            val pickup = bar % 2 == 1
            for ((i, h) in hits.withIndex()) {
                if (h.first == 7 && !pickup) continue
                val st = bar * barTicks + h.first * eighth
                val accent = h.second || (i == 0)
                val vel = if (accent) ShrubProfile.BASS_ACCENT_VELOCITY_OFF else 88
                val nextStep = hits.getOrNull(i + 1)?.first ?: 8
                val len = (nextStep - h.first) * eighth
                val slide = i % 2 == 0 && i < hits.lastIndex
                val dur = if (slide) len + eighth / 2 else (len - eighth / 4).coerceAtLeast(eighth / 2)
                out += MidiLoopNote(pitch = bassRoot, velocity = vel, startTick = st, durTick = dur.coerceIn(1, barTicks - h.first * eighth), channel = channel)
            }
        }
        return out
    }

    /** Chord/lead model on IN CH: a triad in the asked key/scale, one chord per bar. */
    fun chordNotes(bars: Int, scale: String, key: String, prog: List<Int>, barTicks: Int, channel: Int): List<MidiLoopNote> {
        val out = ArrayList<MidiLoopNote>()
        for (bar in 0 until bars) {
            val deg = prog[bar % prog.size]
            val notes = listOf(0, 2, 4).map { k -> ShrubScale.degree(key, scale, deg + k, 3) }.distinct().sorted()
            val st = bar * barTicks
            for (p in notes) {
                out += MidiLoopNote(pitch = p, velocity = 84, startTick = st, durTick = barTicks / 2 - MidiLoop.PPQ / 8, channel = channel)
                out += MidiLoopNote(pitch = p, velocity = 72, startTick = st + barTicks / 2, durTick = barTicks / 2 - MidiLoop.PPQ / 8, channel = channel)
            }
        }
        return out.sortedWith(compareBy<MidiLoopNote> { it.startTick }.thenBy { it.pitch })
    }

    /**
     * Re-channels a generated [MidiLoop] to SHRUB's layout: drums → DRUM CH (GM map check),
     * bass → BASS CH, everything else (melody/Jam) → IN CH.
     */
    fun fromLoop(loop: MidiLoop, channels: ShrubChannels = ShrubChannels()): ShrubArrangement {
        val barTicks = MidiLoop.PPQ * 4
        val bars = loop.bars.coerceIn(1, 8)
        val limit = bars * barTicks
        val drums = ArrayList<MidiLoopNote>()
        val bass = ArrayList<MidiLoopNote>()
        val chords = ArrayList<MidiLoopNote>()
        val warnings = ArrayList<String>()
        for (part in loop.parts) {
            val target = when {
                part.role.equals("drums", true) || part.channel == 9 -> channels.drumMidi
                part.role.equals("bass", true) || part.role.equals("bassline", true) -> channels.bassMidi
                else -> channels.inMidi
            }
            for (n in part.notes) {
                if (n.startTick >= limit) continue
                val note = n.copy(channel = target, durTick = n.durTick.coerceAtMost(limit - n.startTick).coerceAtLeast(1))
                when (target) {
                    channels.drumMidi -> {
                        if (ShrubProfile.isGmDrum(n.pitch)) drums += note
                        else warnings += "DRUM CH: ноты ${n.pitch} нет в GM-карте SHRUB — пропущена"
                    }
                    channels.bassMidi -> bass += if (note.velocity > ShrubProfile.BASS_ACCENT_VELOCITY) note.copy(velocity = ShrubProfile.BASS_ACCENT_VELOCITY_OFF) else note
                    else -> chords += note
                }
            }
        }
        return ShrubArrangement(
            bars = bars, bpm = loop.bpm, key = loop.key, scale = loop.scale, style = loop.style,
            channels = channels,
            drums = drums.sortedWith(compareBy<MidiLoopNote> { it.startTick }.thenBy { it.pitch }),
            bass = bass.sortedWith(compareBy<MidiLoopNote> { it.startTick }.thenBy { it.pitch }),
            chords = chords.sortedWith(compareBy<MidiLoopNote> { it.startTick }.thenBy { it.pitch }),
            warnings = warnings,
        )
    }
}

/** JSON codec for [ShrubArrangement]. */
object ShrubArrangementJson {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    fun encode(a: ShrubArrangement): String = json.encodeToString(a)
    fun decode(text: String): ShrubArrangement? = runCatching { json.decodeFromString<ShrubArrangement>(text) }.getOrNull()
}
