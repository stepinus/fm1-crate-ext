package fm1.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Channel setup of a SHRUB unit: channels are 1..16 human-facing, the `*Midi` getters are the
 * zero-based MIDI channels used on the wire. DRUM CH default 10, BASS CH default 2, IN/OUT CH 1.
 */
@Serializable
data class ShrubChannels(
    val inCh: Int = ShrubProfile.DEFAULT_IN_CH,
    val drumCh: Int = ShrubProfile.DEFAULT_DRUM_CH,
    val bassCh: Int = ShrubProfile.DEFAULT_BASS_CH,
    val outCh: Int = ShrubProfile.DEFAULT_OUT_CH,
) {
    val inMidi: Int get() = inCh - 1
    val drumMidi: Int get() = drumCh - 1
    val bassMidi: Int get() = bassCh - 1

    fun validate(): List<String> {
        val out = ArrayList<String>()
        if (inCh !in 1..16) out += "IN CH должен быть 1..16, получено $inCh"
        if (drumCh !in 1..16) out += "DRUM CH должен быть 1..16, получено $drumCh"
        if (bassCh !in 1..16) out += "BASS CH должен быть 1..16 (OFF нельзя для баса), получено $bassCh"
        if (outCh !in 1..16) out += "OUT CH должен быть 1..16, получено $outCh"
        return out
    }
}

/**
 * SHRUB MIDI profile (stage 4 / beta.11) — the alternative FM-1 firmware by Steve Duda (Xfer) as
 * PURE DATA from its manual (section «MIDI and USB» + Appendix C): channels, the factory CC map,
 * NRPN count, program change range, clock/transport and the GM drum map of DRUM CH.
 *
 * Target integration is MIDI-only: notes, CC, NRPN, program change and clock on the documented
 * MIDI inputs. There is no user SysEx for parameters and we never fork SHRUB. The profile is only
 * active when SHRUB is explicitly selected or the port announces itself as SHRUB — it never replaces
 * LOOM-8 automatically, and on any other profile the `shrub_*` tools answer honestly without
 * sending a single CC byte.
 */
object ShrubProfile {
    const val ID = "shrub"
    const val TITLE = "SHRUB"
    const val MANUAL_VERSION = "V2.94 (декабрь 2026)"

    /** How many automatable parameters SHRUB exposes over NRPN (manual: «411»). */
    const val NRPN_PARAM_COUNT = 411
    const val NRPN_MAX_VALUE = 16383

    /** Program change 1..128 selects preset slots 1..128. */
    const val PRESET_MIN = 1
    const val PRESET_MAX = 128

    /** Sequencer: 27 sequences; SEQ select = 0 OFF, 5..95 for SEQ 1..19. */
    const val SEQ_COUNT = 19
    const val SEQ_VALUE_MIN = 5
    const val SEQ_VALUE_STEP = 5
    const val SEQ_VALUE_MAX = 95

    /** Drum machine: 8 patterns; DRUM pattern = 0 OFF, 10..80 for DRUM 1..8. */
    const val DRUM_COUNT = 8
    const val DRUM_VALUE_MIN = 10
    const val DRUM_VALUE_STEP = 10
    const val DRUM_VALUE_MAX = 80

    /** Channel counts on SHRUB: IN CH 1..16 (or OMNI), DRUM CH default 10, BASS CH OFF/1..16, OUT CH 1..16. */
    const val DEFAULT_IN_CH = 1
    const val DEFAULT_DRUM_CH = 10
    const val DEFAULT_BASS_CH = 2
    const val DEFAULT_OUT_CH = 1

    /** BASS CH: velocity above this is an accent (manual: «velocity > 100 = акцент»). */
    const val BASS_ACCENT_VELOCITY = 100
    const val BASS_ACCENT_VELOCITY_OFF = 108

    /** SHRUB preset slot is 1 KB (sound + its lanes). */
    const val PRESET_SLOT_BYTES = 1024

    /** Honest limits the UI and the assistant must state next to SHRUB features. */
    val LIMITS: List<String> = listOf(
        "SHRUB — только синтез: сэмпл-плеера нет, сгенерированные сэмплы/киты в него не завести — только MIDI-партии.",
        "Пресет SHRUB = 1 КБ на звук и его секвенции: длинные дорожки не влезут — держим фразы короткими (2–8 тактов).",
        "Пользовательского SysEx для параметров у SHRUB нет: только CC, NRPN (411 параметров), PC и ноты.",
        "REC NOTES / REC QUANT / каналы / clock / SYNC DELAY настраиваются руками на устройстве; ассистент только подсказывает шаги.",
        "SYNC DELAY (−50…+200 мс) — ручная настройка на SHRUB; ассистент о нём лишь напоминает и не замеряет автоматически.",
        "Форк SHRUB не делаем: работаем только через документированные MIDI-входы.",
    )

    /** One row of the factory MIDI CC map (Appendix C) as data. */
    data class Cc(
        val cc: Int,
        val id: String,
        val label: String,
        val group: String,
        val kind: Kind = Kind.RANGE,
        val note: String = "",
    ) {
        enum class Kind { RANGE, TOGGLE, SELECT_SEQ, SELECT_DRUM, OFF_OR_RESET }
    }

    /** Factory CC map of Appendix C in manual order (~70 rows). */
    val CC_MAP: List<Cc> = listOf(
        Cc(5, "glide", "GLIDE", "glide"),
        Cc(7, "level", "LEVEL (пресета)", "glide"),
        Cc(8, "play_stop", "PLAY / STOP (нажатие переключает)", "transport", Cc.Kind.TOGGLE),
        Cc(9, "rec", "REC (нажатие переключает)", "transport", Cc.Kind.TOGGLE),
        Cc(12, "bass_lvl", "BASS LVL", "bass"),
        Cc(13, "bass_gld", "BASS GLD", "bass"),
        Cc(14, "seq_select", "SEQ select (0 = OFF, 5–95 = SEQ 1–19)", "transport", Cc.Kind.SELECT_SEQ),
        Cc(15, "drum_pattern", "DRUM pattern (0 = OFF, 10–80 = DRUM 1–8)", "transport", Cc.Kind.SELECT_DRUM),
        Cc(16, "macro1", "MACRO 1", "macro"),
        Cc(17, "macro2", "MACRO 2", "macro"),
        Cc(18, "macro3", "MACRO 3", "macro"),
        Cc(19, "macro4", "MACRO 4", "macro"),
        Cc(20, "wt_pos_a", "WT POS, OSC A", "osc"),
        Cc(21, "wt_pos_b", "WT POS, OSC B", "osc"),
        Cc(22, "warp_a", "warp AMOUNT, A", "osc"),
        Cc(23, "warp_b", "warp AMOUNT, B", "osc"),
        Cc(24, "osc_level_a", "LEVEL, A", "osc"),
        Cc(25, "osc_level_b", "LEVEL, B", "osc"),
        Cc(26, "sub_level", "SUB level", "osc"),
        Cc(27, "noise_level", "NOISE level", "osc"),
        Cc(28, "detune_a", "DETUNE, A", "osc"),
        Cc(29, "detune_b", "DETUNE, B", "osc"),
        Cc(30, "blend_a", "BLEND, A", "osc"),
        Cc(31, "filter_mix", "filter MIX", "filter"),
        Cc(70, "filter_drive", "filter DRIVE", "filter"),
        Cc(71, "res", "RES", "filter"),
        Cc(72, "env1_release", "ENV 1 RELEASE", "env"),
        Cc(73, "env1_attack", "ENV 1 ATTACK", "env"),
        Cc(74, "cutoff", "CUTOFF", "filter"),
        Cc(75, "env1_decay", "ENV 1 DECAY", "env"),
        Cc(76, "lfo1_rate", "LFO 1 RATE", "lfo"),
        Cc(77, "lfo2_rate", "LFO 2 RATE", "lfo"),
        Cc(78, "env1_sustain", "ENV 1 SUSTAIN", "env"),
        Cc(79, "fat", "FAT", "osc"),
        Cc(80, "env2_to_cutoff", "ENV 2 to cutoff", "env"),
        Cc(81, "env2_attack", "ENV 2 ATTACK", "env"),
        Cc(82, "env2_decay", "ENV 2 DECAY", "env"),
        Cc(83, "env2_sustain", "ENV 2 SUSTAIN", "env"),
        Cc(85, "env2_release", "ENV 2 RELEASE", "env"),
        Cc(86, "lfo3_rate", "LFO 3 RATE", "lfo"),
        Cc(87, "lfo4_rate", "LFO 4 RATE", "lfo"),
        Cc(89, "bass_wave", "BASS WAVE (SAW / SQUARE)", "bass"),
        Cc(90, "hyper_mix", "HYPER MIX", "fx"),
        Cc(91, "reverb_mix", "REVERB MIX", "fx"),
        Cc(92, "distortion_mix", "DISTORTION MIX", "fx"),
        Cc(93, "chorus_mix", "CHORUS MIX", "fx"),
        Cc(94, "delay_mix", "DELAY MIX", "fx"),
        Cc(95, "phaser_mix", "PHASER MIX", "fx"),
        Cc(102, "flanger_mix", "FLANGER MIX", "fx"),
        Cc(103, "compressor_mix", "COMPRESSOR MIX", "fx"),
        Cc(104, "distortion_drive", "DISTORTION DRIVE", "fx"),
        Cc(105, "delay_feedback", "DELAY FEEDBACK", "fx"),
        Cc(106, "reverb_size", "REVERB SIZE", "fx"),
        Cc(107, "reverb_decay", "REVERB DECAY", "fx"),
        Cc(108, "fx_filter_cutoff", "FX FILTER CUTOFF", "fx"),
        Cc(109, "fx_filter_res", "FX FILTER RES", "fx"),
        Cc(110, "fx_filter_mix", "FX FILTER MIX", "fx"),
        Cc(111, "eq_gain1", "EQ GAIN 1", "fx"),
        Cc(112, "eq_gain2", "EQ GAIN 2", "fx"),
        Cc(113, "arp_rate", "ARP RATE", "arp"),
        Cc(114, "arp_gate", "ARP GATE", "arp"),
        Cc(115, "bass_cut", "BASS CUT", "bass"),
        Cc(116, "bass_res", "BASS RES", "bass"),
        Cc(117, "bass_env", "BASS ENV", "bass"),
        Cc(118, "bass_dcy", "BASS DCY", "bass"),
        Cc(119, "bass_acc", "BASS ACC (accent depth)", "bass"),
        Cc(64, "sustain", "sustain (педаль)", "note", Cc.Kind.TOGGLE),
        Cc(120, "all_notes_off", "all notes off", "note", Cc.Kind.OFF_OR_RESET),
        Cc(121, "reset_controllers", "reset controllers", "note", Cc.Kind.OFF_OR_RESET),
        Cc(123, "all_notes_off2", "all notes off", "note", Cc.Kind.OFF_OR_RESET),
    )

    private val byNumber: Map<Int, Cc> = CC_MAP.associateBy { it.cc }
    private val byId: Map<String, Cc> = CC_MAP.associateBy { it.id }

    fun cc(number: Int): Cc? = byNumber[number]

    /** Resolves a CC by number (`14`), by id (`seq_select`) or by a loose label (`SEQ select`, `Macro 1`). */
    fun find(query: String): Cc? {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return null
        q.toIntOrNull()?.let { return byNumber[it] }
        byId[q]?.let { return it }
        val norm = q.replace('-', '_').replace(' ', '_')
        byId[norm]?.let { return it }
        return CC_MAP.firstOrNull { it.label.lowercase().contains(q) || it.id.replace('_', ' ').contains(q.replace('_', ' ')) }
    }

    // ---- value encodings (Appendix C is in raw CC values) ----

    /** SEQ select CC value for SEQ 1..19; 0 = OFF. Null outside 0..19. */
    fun seqValue(seq: Int): Int? = when {
        seq == 0 -> 0
        seq in 1..SEQ_COUNT -> SEQ_VALUE_MIN + (seq - 1) * SEQ_VALUE_STEP
        else -> null
    }

    /** SEQ number from a raw CC 14 value (0 = OFF; 5..95 = SEQ 1..19), null for values in between. */
    fun seqOfValue(value: Int): Int? = when {
        value == 0 -> 0
        value in SEQ_VALUE_MIN..SEQ_VALUE_MAX && (value - SEQ_VALUE_MIN) % SEQ_VALUE_STEP == 0 -> SEQ_VALUE_MIN.let { (value - it) / SEQ_VALUE_STEP + 1 }
        else -> null
    }

    /** DRUM pattern CC value for DRUM 1..8; 0 = OFF. Null outside 0..8. */
    fun drumValue(drum: Int): Int? = when {
        drum == 0 -> 0
        drum in 1..DRUM_COUNT -> DRUM_VALUE_MIN + (drum - 1) * DRUM_VALUE_STEP
        else -> null
    }

    fun drumOfValue(value: Int): Int? = when {
        value == 0 -> 0
        value in DRUM_VALUE_MIN..DRUM_VALUE_MAX && (value - DRUM_VALUE_MIN) % DRUM_VALUE_STEP == 0 -> (value - DRUM_VALUE_MIN) / DRUM_VALUE_STEP + 1
        else -> null
    }

    /**
     * Generic NRPN helper: a 14-bit value on parameter 0..410 is encoded the standard way as
     * CC 99/98 (parameter MSB/LSB) + CC 6/38 (data MSB/LSB) on the IN CH. The SHRUB manual only
     * says «every automatable parameter has one — 411 in total», so the map itself is not
     * published: this is the honest generic helper by number.
     */
    fun nrpn(param: Int, value: Int, channel: Int): List<IntArray> {
        require(param in 0 until NRPN_PARAM_COUNT) { "NRPN параметр 0..${NRPN_PARAM_COUNT - 1}, получено $param" }
        require(value in 0..NRPN_MAX_VALUE) { "NRPN значение 0..$NRPN_MAX_VALUE, получено $value" }
        val ch = channel and 0x0F
        return listOf(
            intArrayOf(0xB0 or ch, 99, (param shr 7) and 0x7F),
            intArrayOf(0xB0 or ch, 98, param and 0x7F),
            intArrayOf(0xB0 or ch, 6, (value shr 7) and 0x7F),
            intArrayOf(0xB0 or ch, 38, value and 0x7F),
        )
    }

    // ---- GM drum map of DRUM CH (12-voice machine, GM layout) ----

    /** GM pitches accepted by DRUM CH. */
    val GM_NOTES: Map<String, Int> = linkedMapOf(
        "kick" to 36, "kick_alt" to 35,
        "snare" to 38, "snare_alt" to 40,
        "clap" to 39,
        "rim" to 37,
        "tom_low" to 41, "tom_low2" to 43, "tom_low_mid" to 45,
        "tom_mid" to 47, "tom_high" to 48, "tom_high2" to 50,
        "hat_closed" to 42, "hat_pedal" to 44, "hat_open" to 46,
        "crash" to 49, "crash2" to 57,
        "ride" to 51, "ride_bell" to 53, "ride2" to 59,
        "tambourine" to 54, "cowbell" to 56,
        "shaker" to 70, "claves" to 75, "conga_hi" to 62, "conga_lo" to 64, "bongo_hi" to 60, "bongo_lo" to 61,
    )

    /** Every GM drum pitch → canonical name. */
    val GM_BY_PITCH: Map<Int, String> = GM_NOTES.entries.associate { (k, v) -> v to k }

    /** GM pitch for a role name (null when the role is unknown). */
    fun gmNote(role: String): Int? = GM_NOTES[role.trim().lowercase().replace('-', '_').replace(' ', '_')]

    /** The GM pitch SHRUB's DRUM CH expects for [role], falling back to [default] (kick 36). */
    fun gmNoteOr(role: String, default: Int): Int = gmNote(role) ?: default

    fun isGmDrum(pitch: Int): Boolean = pitch in GM_BY_PITCH

    /** Drum roles Drums Edge emits, mapped onto SHRUB's GM drum map. */
    val DRUMS_EDGE_GM: Map<String, Int> = mapOf(
        "kick" to 36, "snare" to 38, "hat_closed" to 42, "hat_open" to 46,
        "tom_low" to 41, "tom_mid" to 47, "tom_high" to 48, "crash" to 49, "ride" to 51,
    )

    // ---- SHRUB as a device profile ----

    /** True only when SHRUB was explicitly selected or the port names itself SHRUB; never guesses from LOOM-8. */
    fun isShrub(snap: DeviceSnapshot): Boolean {
        if (!snap.connected) return false
        if (snap.firmware.equals(ID, ignoreCase = true)) return true
        if (snap.name.contains("shrub", ignoreCase = true)) return true
        return false
    }

    /** Honest refusal payload for every `shrub_*` tool when the active profile is not SHRUB. */
    fun wrongProfile(snapshot: DeviceSnapshot): String {
        val fw = snapshot.firmware.ifBlank { "?" }
        val msg = if (!snapshot.connected) "FM-1 не подключён: сначала fm1_connect (нужен профиль SHRUB)"
        else "Активен профиль '$fw', а не SHRUB: выбери профиль SHRUB в «My FM1 → Режимы» (или подключи порт с именем SHRUB). " +
            "SHRUB-инструменты на этом профиле недоступны и ничего не отправляют; LOOM-8 инструменты работают как обычно."
        return "{\"ok\":false,\"sent\":false,\"status\":\"wrong_profile\",\"error\":\"${jsonEscape(msg)}\"}"
    }

    internal fun jsonEscape(s: String): String = s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ")
}

/**
 * Scale helper for SHRUB: the device has SCALE snap, but the app still places chords/lead in the
 * asked key/scale so the parts land in a usable register before SHRUB snaps them.
 */
object ShrubScale {
    val SCALES: Map<String, List<Int>> = mapOf(
        "major" to listOf(0, 2, 4, 5, 7, 9, 11),
        "minor" to listOf(0, 2, 3, 5, 7, 8, 10),
        "dorian" to listOf(0, 2, 3, 5, 7, 9, 10),
        "phrygian" to listOf(0, 1, 3, 5, 7, 8, 10),
        "lydian" to listOf(0, 2, 4, 6, 7, 9, 11),
        "mixolydian" to listOf(0, 2, 4, 5, 7, 9, 10),
        "locrian" to listOf(0, 1, 3, 5, 6, 8, 10),
        "harmonic_minor" to listOf(0, 2, 3, 5, 7, 8, 11),
        "pentatonic_minor" to listOf(0, 3, 5, 7, 10),
        "pentatonic_major" to listOf(0, 2, 4, 7, 9),
    )

    private val NOTE_PC: Map<String, Int> = mapOf(
        "c" to 0, "c#" to 1, "db" to 1, "d" to 2, "d#" to 3, "eb" to 3, "e" to 4, "f" to 5, "f#" to 6,
        "gb" to 6, "g" to 7, "g#" to 8, "ab" to 8, "a" to 9, "a#" to 10, "bb" to 10, "b" to 11,
        // Cyrillic note names used in chat.
        "до" to 0, "до#" to 1, "ре" to 2, "ре#" to 3, "ми" to 4, "фа" to 5, "фа#" to 6, "соль" to 7, "соль#" to 8, "ля" to 9, "ля#" to 10, "си" to 11,
    )

    /** Normalises a scale name; null when unknown. */
    fun canonicalScale(name: String): String? {
        val k = name.trim().lowercase().replace('-', '_').replace(' ', '_')
        if (k.isEmpty()) return "minor"
        if (k in SCALES) return k
        return when (k) {
            "ионийский", "ionian" -> "major"
            "эолийский", "aeolian", "natural_minor", "min" -> "minor"
            "дорийский" -> "dorian"
            "фригийский" -> "phrygian"
            "лидийский" -> "lydian"
            "миксолидийский" -> "mixolydian"
            "локрийский" -> "locrian"
            "мажор", "мажорный", "maj" -> "major"
            "минор", "минорный", "moll" -> "minor"
            else -> null
        }
    }

    /** Pitch class 0..11 of a note name (`A`, `F#`, `Bb`, `ля`), or null. */
    fun pitchClass(name: String): Int? = NOTE_PC[name.trim().lowercase()]

    /** Snaps [pitch] to the nearest pitch of root+scale (SHRUB would do this itself with SCALE snap). */
    fun snap(pitch: Int, root: String, scale: String): Int {
        val rootPc = pitchClass(root) ?: 9
        val steps = SCALES[canonicalScale(scale) ?: "minor"] ?: SCALES.getValue("minor")
        val pcs = steps.map { (it + rootPc) % 12 }.toSet()
        for (d in 0..6) {
            if (((pitch + d) % 12) in pcs) return (pitch + d).coerceAtMost(127)
            if (((pitch - d) % 12 + 12) % 12 in pcs) return (pitch - d).coerceAtLeast(0)
        }
        return pitch.coerceIn(0, 127)
    }

    /** Scale degree (0-based, may exceed the octave) above [root] octave [octave] (MIDI octave: C4 = 60). */
    fun degree(root: String, scale: String, degree: Int, octave: Int): Int {
        val rootPc = pitchClass(root) ?: 9
        val steps = SCALES[canonicalScale(scale) ?: "minor"] ?: SCALES.getValue("minor")
        val oct = degree.floorDiv(steps.size)
        val idx = degree - oct * steps.size
        return ((octave + 1) * 12 + rootPc + steps[idx % steps.size] + oct * 12).coerceIn(0, 127)
    }
}

