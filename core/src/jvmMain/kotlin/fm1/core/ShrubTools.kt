package fm1.core

import ai.koog.agents.core.tools.ToolArgs
import ai.koog.agents.core.tools.annotations.LLMDescription
import kotlinx.coroutines.delay
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * SHRUB MIDI profile tools (stage 4 / beta.11).
 *
 * Every `shrub_*` tool first checks that the active profile really is SHRUB ([ShrubProfile.isShrub]):
 * on LOOM-8 / x0x / any other profile it answers honestly ([ShrubProfile.wrongProfile]) and sends
 * NOTHING (not a single CC byte, not a note). SHRUB-specific state (preset, seq, drum pattern,
 * transport, macros) is tracked in [set]'s [ShrubStateTracker] from both tool calls and MIDI IN, and
 * exposed by `shrub_listen`.
 */

/** What the app knows about SHRUB right now: from its own CC/PC calls and from MIDI IN (PROGRAM/CC/clock). */
class ShrubStateTracker {
    var preset: Int? = null
    var seq: Int? = null
    var drumPattern: Int? = null
    var playing: Boolean? = null
    var recording: Boolean? = null
    var bpm: Double? = null
    var macros: Array<Int?> = arrayOfNulls(4)
    /** Where the state last came from: `tool`, `midi_in` or null. */
    var source: String? = null
    var clockTicks: Int = 0
    var lastProgramAt: Long = 0

    fun applyCc(cc: Int, value: Int, fromMidiIn: Boolean = false) {
        when (cc) {
            8 -> if (value >= 64) playing = !(playing ?: false)
            9 -> if (value >= 64) recording = !(recording ?: false)
            14 -> ShrubProfile.seqOfValue(value)?.let { seq = it }
            15 -> ShrubProfile.drumOfValue(value)?.let { drumPattern = it }
            in 16..19 -> macros[cc - 16] = value
        }
        source = if (fromMidiIn) "midi_in" else "tool"
    }

    fun applyProgram(slot: Int) {
        preset = slot.coerceIn(1, ShrubProfile.PRESET_MAX)
        source = "midi_in"
        lastProgramAt = System.currentTimeMillis()
    }

    /** Updates the tracker from one MIDI IN message (SHRUB sends PROGRAM/CC only when MIDI OUT is on). */
    fun applyIncoming(m: MidiInMessage) {
        when (m.kind) {
            "program" -> m.data1?.let { applyProgram(it + 1) }
            "cc" -> {
                val cc = m.data1 ?: return
                val v = m.data2 ?: return
                applyCc(cc, v, fromMidiIn = true)
            }
            "start", "continue" -> { playing = true; source = "midi_in" }
            "stop" -> { playing = false; source = "midi_in" }
            "clock" -> { clockTicks++; if (source == null) source = "midi_in" }
        }
    }

    fun reset() {
        preset = null; seq = null; drumPattern = null; playing = null; recording = null; bpm = null
        macros = arrayOfNulls(4); source = null; clockTicks = 0
    }
}

/** Errors/wording shared by the SHRUB tools. */
internal object ShrubTool {
    fun err(msg: String): String = buildJsonObject {
        put("ok", false); put("sent", false); put("error", msg)
    }.toString()

    fun inChannel(set: AssistantToolSet): Int = (set.shrubChannels.inCh - 1).coerceIn(0, 15)

    fun channelArg(arg: Int, set: AssistantToolSet): Int =
        if (arg >= 0) arg.coerceIn(0, 15) else inChannel(set)

    const val SYNC_DELAY_HINT =
        "SYNC DELAY (−50…+200 мс) выставляется только руками на SHRUB (GLOBAL → MIDI → SYNC DELAY): ассистент его не измеряет и не крутит, " +
            "он лишь напоминает выровнять задержку на слух под clock."
    const val REC_NOTES_HINT =
        "На SHRUB включи «REC NOTES = ON» (RECORD → REC NOTES), иначе запись не сохранит ноты в дорожку."
    const val LIMITS_HINT =
        "SHRUB: 1 КБ на пресет, сэмпл-плеера нет, пользовательского SysEx нет — только CC/NRPN/PC/ноты/clock."

    fun channelJson(ch: ShrubChannels) = buildJsonObject {
        put("inCh", ch.inCh); put("drumCh", ch.drumCh); put("bassCh", ch.bassCh); put("outCh", ch.outCh)
    }

    fun stateJson(set: AssistantToolSet) = buildJsonObject {
        val st = set.shrubState
        st.preset?.let { put("preset", it) }
        st.seq?.let { put("seq", it) }
        st.drumPattern?.let { put("drumPattern", it) }
        st.playing?.let { put("playing", it) }
        st.recording?.let { put("recording", it) }
        st.bpm?.let { put("bpm", it) }
        st.source?.let { put("source", it) }
        putJsonArray("macros") { for (m in st.macros) add(if (m == null) JsonPrimitive("") else JsonPrimitive(m)) }
    }
}

// ---------------------------------------------------------------- shrub_cc

@Serializable
data class ShrubCcArgs(
    @property:LLMDescription("CC-номер из Appendix C SHRUB (например 74 = CUTOFF, 16..19 = MACRO 1..4, 5 = GLIDE, 7 = LEVEL). Заполни cc ИЛИ name.")
    val cc: Int = -1,
    @property:LLMDescription("Имя контроллера из Appendix C: glide, level, macro1..4, bass_lvl, cutoff, res, env1_attack, delay_mix, bass_wave, ...")
    val name: String = "",
    @property:LLMDescription("Значение 0..127 (сырое значение CC из Appendix C).")
    val value: Int = -1,
    @property:LLMDescription("Zero-based MIDI-канал; -1 = IN CH профиля SHRUB (по умолчанию 0 = канал 1).")
    val channel: Int = -1,
) : ToolArgs

@LLMDescription(
    "Sends one Control Change from the SHRUB factory CC map (manual Appendix C: ~70 CC — glide, level, macro1..4, osc/filter, env/lfo, fx, bass, arp, all notes off). " +
        "Only on the SHRUB profile; on LOOM-8/x0x it refuses and sends nothing. For SEQ/DRUM use shrub_seq_select / shrub_drum_pattern."
)
class ShrubCcTool(set: AssistantToolSet) : AssistantArgsTool<ShrubCcArgs>(set) {
    override val argsSerializer: KSerializer<ShrubCcArgs> = ShrubCcArgs.serializer()
    override val name: String = "shrub_cc"
    override val description: String =
        "Send one SHRUB factory CC (Appendix C) with a value 0..127. Give cc number or name (glide, level, macro1..4, cutoff, ...). SHRUB profile only."

    override fun summary(args: ShrubCcArgs) =
        "{\"cc\":${args.cc},\"name\":\"${args.name.take(32)}\",\"value\":${args.value},\"channel\":${args.channel}}"

    override suspend fun run(args: ShrubCcArgs): String {
        val snap = set.device.snapshot()
        if (!ShrubProfile.isShrub(snap)) return ShrubProfile.wrongProfile(snap)
        val c = when {
            args.name.isNotBlank() -> ShrubProfile.find(args.name)
            args.cc >= 0 -> ShrubProfile.cc(args.cc)
            else -> null
        } ?: return ShrubTool.err(
            "нет такого CC в Appendix C SHRUB (${if (args.name.isNotBlank()) "name='${args.name}'" else "cc=${args.cc}"}). " +
                "SHRUB принимает только свои CC: ${ShrubProfile.CC_MAP.joinToString(", ") { it.cc.toString() }}; список с именами — shrub_cc по имени или мануал SHRUB, секция MIDI / Appendix C."
        )
        if (args.cc >= 0 && args.name.isNotBlank() && c.cc != args.cc) {
            return ShrubTool.err("cc=${args.cc} и name='${args.name}' указывают на разные контроллеры (${c.cc} = ${c.label})")
        }
        if (args.value !in 0..127) return ShrubTool.err("value должен быть 0..127, получено ${args.value}")
        val ch = ShrubTool.channelArg(args.channel, set)
        val res = set.device.midiCc(ch, c.cc, args.value)
        if (!res.ok) return ShrubTool.err("CC ${c.cc} не отправлен: ${res.error ?: "транспорт не принял сообщение"}")
        set.shrubState.applyCc(c.cc, args.value)
        return buildJsonObject {
            put("ok", true); put("sent", true)
            put("cc", c.cc); put("name", c.label); put("group", c.group)
            put("value", args.value); put("channel", ch); put("midiChannel", ch + 1)
            put("raw", "B${ch.toString(16).uppercase()} ${c.cc} ${args.value}")
        }.toString()
    }
}

// ---------------------------------------------------------------- shrub_nrpn

@Serializable
data class ShrubNrpnArgs(
    @property:LLMDescription("Номер NRPN-параметра SHRUB, 0..410 (всего 411 автоматизируемых параметров).")
    val param: Int,
    @property:LLMDescription("Значение 0..16383 (14 бит).")
    val value: Int,
    @property:LLMDescription("Zero-based MIDI-канал; -1 = IN CH профиля (по умолчанию 0).")
    val channel: Int = -1,
) : ToolArgs

@LLMDescription(
    "Generic NRPN helper for SHRUB: sends a 14-bit value to NRPN parameter 0..410 (manual: 411 automatable parameters) as CC 99/98 + CC 6/38 on IN CH. " +
        "The parameter list is not published, so this is a helper by number — check the value on the device. SHRUB profile only."
)
class ShrubNrpnTool(set: AssistantToolSet) : AssistantArgsTool<ShrubNrpnArgs>(set) {
    override val argsSerializer: KSerializer<ShrubNrpnArgs> = ShrubNrpnArgs.serializer()
    override val name: String = "shrub_nrpn"
    override val description: String =
        "Send a generic SHRUB NRPN parameter 0..410 with a 14-bit value 0..16383 (CC 99/98 + CC 6/38). SHRUB profile only."

    override fun summary(args: ShrubNrpnArgs) = "{\"param\":${args.param},\"value\":${args.value},\"channel\":${args.channel}}"

    override suspend fun run(args: ShrubNrpnArgs): String {
        val snap = set.device.snapshot()
        if (!ShrubProfile.isShrub(snap)) return ShrubProfile.wrongProfile(snap)
        if (args.param !in 0 until ShrubProfile.NRPN_PARAM_COUNT) {
            return ShrubTool.err("NRPN параметр должен быть 0..${ShrubProfile.NRPN_PARAM_COUNT - 1}, получено ${args.param}")
        }
        if (args.value !in 0..ShrubProfile.NRPN_MAX_VALUE) {
            return ShrubTool.err("NRPN значение должно быть 0..${ShrubProfile.NRPN_MAX_VALUE}, получено ${args.value}")
        }
        val ch = ShrubTool.channelArg(args.channel, set)
        var bytes = 0
        for (msg in ShrubProfile.nrpn(args.param, args.value, ch)) {
            val res = set.device.midiCc(ch, msg[1], msg[2])
            if (!res.ok) return ShrubTool.err("NRPN ${args.param} не отправлен: ${res.error ?: "транспорт не принял сообщение"}")
            bytes++
        }
        return buildJsonObject {
            put("ok", true); put("sent", true)
            put("param", args.param); put("value", args.value)
            put("channel", ch); put("messages", bytes)
            put("note", "Пользовательского SysEx у SHRUB нет; номер параметра не опубликован — проверь результат на устройстве (shrub_listen / уши).")
        }.toString()
    }
}

// ---------------------------------------------------------------- shrub_program

@Serializable
data class ShrubProgramArgs(
    @property:LLMDescription("Номер пресета SHRUB 1..128 (Program Change 0..127 на IN CH).")
    val preset: Int,
    @property:LLMDescription("Zero-based MIDI-канал; -1 = IN CH профиля (по умолчанию 0).")
    val channel: Int = -1,
) : ToolArgs

@LLMDescription("Selects a SHRUB preset by Program Change 1..128 (PC 0..127 on IN CH). SHRUB profile only.")
class ShrubProgramTool(set: AssistantToolSet) : AssistantArgsTool<ShrubProgramArgs>(set) {
    override val argsSerializer: KSerializer<ShrubProgramArgs> = ShrubProgramArgs.serializer()
    override val name: String = "shrub_program"
    override val description: String = "Send Program Change for SHRUB preset 1..128 on IN CH. SHRUB profile only."

    override fun summary(args: ShrubProgramArgs) = "{\"preset\":${args.preset},\"channel\":${args.channel}}"

    override suspend fun run(args: ShrubProgramArgs): String {
        val snap = set.device.snapshot()
        if (!ShrubProfile.isShrub(snap)) return ShrubProfile.wrongProfile(snap)
        if (args.preset !in ShrubProfile.PRESET_MIN..ShrubProfile.PRESET_MAX) {
            return ShrubTool.err("пресет SHRUB 1..${ShrubProfile.PRESET_MAX}, получено ${args.preset}")
        }
        val ch = ShrubTool.channelArg(args.channel, set)
        val res = set.device.midiRaw(byteArrayOf((0xC0 or ch).toByte(), (args.preset - 1).toByte()))
        if (!res.ok) return ShrubTool.err("Program Change не отправлен: ${res.error ?: "транспорт не принял сообщение"}")
        set.shrubState.applyProgram(args.preset)
        return buildJsonObject {
            put("ok", true); put("sent", true)
            put("preset", args.preset); put("programChange", args.preset - 1)
            put("channel", ch); put("midiChannel", ch + 1)
        }.toString()
    }
}

// ---------------------------------------------------------------- shrub_transport

@Serializable
data class ShrubTransportArgs(
    @property:LLMDescription("Действие: play | stop | toggle | rec | rec_on | rec_off. PLAY/STOP — переключатель CC 8, REC — переключатель CC 9.")
    val action: String,
    @property:LLMDescription("Zero-based MIDI-канал для CC; -1 = IN CH профиля (по умолчанию 0).")
    val channel: Int = -1,
) : ToolArgs

@LLMDescription(
    "SHRUB transport: CC 8 PLAY/STOP (toggle) and CC 9 REC (toggle). Actions: play, stop, toggle (sends CC 8), rec (toggles CC 9), rec_on, rec_off (send CC 9 only when needed using the tracked state). " +
        "SHRUB's PLAY/STOP and REC are toggles, so the tool tracks what it sent. SHRUB profile only."
)
class ShrubTransportTool(set: AssistantToolSet) : AssistantArgsTool<ShrubTransportArgs>(set) {
    override val argsSerializer: KSerializer<ShrubTransportArgs> = ShrubTransportArgs.serializer()
    override val name: String = "shrub_transport"
    override val description: String =
        "SHRUB transport and REC via CC 8 / CC 9: action = play | stop | toggle | rec | rec_on | rec_off. SHRUB profile only."

    override fun summary(args: ShrubTransportArgs) = "{\"action\":\"${args.action.take(16)}\",\"channel\":${args.channel}}"

    override suspend fun run(args: ShrubTransportArgs): String {
        val snap = set.device.snapshot()
        if (!ShrubProfile.isShrub(snap)) return ShrubProfile.wrongProfile(snap)
        val st = set.shrubState
        val action = args.action.trim().lowercase()
        val ch = ShrubTool.channelArg(args.channel, set)
        val isRec = action.startsWith("rec")
        val cc = if (isRec) 9 else 8
        val target: Boolean? = when (action) {
            "play" -> true
            "stop" -> false
            "toggle" -> null
            "rec", "rec_toggle" -> null
            "rec_on", "rec_on_force" -> true
            "rec_off" -> false
            else -> return ShrubTool.err("action должен быть play | stop | toggle | rec | rec_on | rec_off, получено '${args.action}'")
        }
        if (!isRec && action == "rec") return ShrubTool.err("неизвестное действие '${args.action}'")
        val current = if (isRec) st.recording else st.playing
        val needSend = when {
            action == "toggle" -> true
            action == "rec" || action == "rec_toggle" -> true
            target == null -> true
            current == null -> true
            current != target -> true
            else -> false
        }
        if (!needSend) { /* toggle already in the needed state: nothing sent */ }
        if (needSend) {
            val res = set.device.midiCc(ch, cc, 127)
            if (!res.ok) return ShrubTool.err("CC $cc не отправлен: ${res.error ?: "транспорт не принял сообщение"}")
            st.applyCc(cc, 127)
        }
        val nowPlaying: Boolean? = st.playing
        val nowRec: Boolean? = st.recording
        return buildJsonObject {
            put("ok", true); put("sent", needSend); put("action", action)
            put("cc", cc); put("value", 127); put("channel", ch)
            put("playing", if (nowPlaying != null) JsonPrimitive(nowPlaying) else JsonPrimitive(""))
            put("recording", if (nowRec != null) JsonPrimitive(nowRec) else JsonPrimitive(""))
            put("note", if (isRec) "REC — переключатель; включённый REC пишет в выбранную дорожку. ${ShrubTool.REC_NOTES_HINT}"
            else "PLAY/STOP — переключатель (CC 8 = 127); если уже играет, повторное нажатие остановит.")
        }.toString()
    }
}

// ---------------------------------------------------------------- shrub_seq_select / drum_pattern / macro

@Serializable
data class ShrubSeqSelectArgs(
    @property:LLMDescription("Номер секвенции SHRUB 0..19: 0 = OFF, 1..19 = SEQ 1..19 (CC 14 = 0 или 5..95).")
    val seq: Int,
    @property:LLMDescription("Zero-based MIDI-канал; -1 = IN CH профиля (по умолчанию 0).")
    val channel: Int = -1,
) : ToolArgs

@LLMDescription("Selects a SHRUB sequencer slot (0 = OFF, 1..19 = SEQ 1..19) with CC 14 (values 0 or 5..95). SHRUB profile only.")
class ShrubSeqSelectTool(set: AssistantToolSet) : AssistantArgsTool<ShrubSeqSelectArgs>(set) {
    override val argsSerializer: KSerializer<ShrubSeqSelectArgs> = ShrubSeqSelectArgs.serializer()
    override val name: String = "shrub_seq_select"
    override val description: String = "Select SHRUB sequence 0..19 (0 = OFF, CC 14 = 0 or 5..95). SHRUB profile only."

    override fun summary(args: ShrubSeqSelectArgs) = "{\"seq\":${args.seq},\"channel\":${args.channel}}"

    override suspend fun run(args: ShrubSeqSelectArgs): String {
        val snap = set.device.snapshot()
        if (!ShrubProfile.isShrub(snap)) return ShrubProfile.wrongProfile(snap)
        val value = ShrubProfile.seqValue(args.seq)
            ?: return ShrubTool.err("SEQ номер 0..${ShrubProfile.SEQ_COUNT} (0 = OFF), получено ${args.seq}")
        val ch = ShrubTool.channelArg(args.channel, set)
        val res = set.device.midiCc(ch, 14, value)
        if (!res.ok) return ShrubTool.err("CC 14 не отправлен: ${res.error ?: "транспорт не принял сообщение"}")
        set.shrubState.applyCc(14, value)
        return buildJsonObject {
            put("ok", true); put("sent", true)
            put("cc", 14); put("value", value); put("channel", ch)
            put("seq", args.seq); put("label", if (args.seq == 0) "OFF" else "SEQ ${args.seq}")
        }.toString()
    }
}

@Serializable
data class ShrubDrumPatternArgs(
    @property:LLMDescription("Номер драм-паттерна SHRUB 0..8: 0 = OFF, 1..8 = DRUM 1..8 (CC 15 = 0 или 10..80).")
    val pattern: Int,
    @property:LLMDescription("Zero-based MIDI-канал; -1 = IN CH профиля (по умолчанию 0).")
    val channel: Int = -1,
) : ToolArgs

@LLMDescription("Selects a SHRUB drum-machine pattern (0 = OFF, 1..8 = DRUM 1..8) with CC 15 (values 0 or 10..80). SHRUB profile only.")
class ShrubDrumPatternTool(set: AssistantToolSet) : AssistantArgsTool<ShrubDrumPatternArgs>(set) {
    override val argsSerializer: KSerializer<ShrubDrumPatternArgs> = ShrubDrumPatternArgs.serializer()
    override val name: String = "shrub_drum_pattern"
    override val description: String = "Select SHRUB drum pattern 0..8 (0 = OFF, CC 15 = 0 or 10..80). SHRUB profile only."

    override fun summary(args: ShrubDrumPatternArgs) = "{\"pattern\":${args.pattern},\"channel\":${args.channel}}"

    override suspend fun run(args: ShrubDrumPatternArgs): String {
        val snap = set.device.snapshot()
        if (!ShrubProfile.isShrub(snap)) return ShrubProfile.wrongProfile(snap)
        val value = ShrubProfile.drumValue(args.pattern)
            ?: return ShrubTool.err("DRUM паттерн 0..${ShrubProfile.DRUM_COUNT} (0 = OFF), получено ${args.pattern}")
        val ch = ShrubTool.channelArg(args.channel, set)
        val res = set.device.midiCc(ch, 15, value)
        if (!res.ok) return ShrubTool.err("CC 15 не отправлен: ${res.error ?: "транспорт не принял сообщение"}")
        set.shrubState.applyCc(15, value)
        return buildJsonObject {
            put("ok", true); put("sent", true)
            put("cc", 15); put("value", value); put("channel", ch)
            put("pattern", args.pattern); put("label", if (args.pattern == 0) "OFF" else "DRUM ${args.pattern}")
        }.toString()
    }
}

@Serializable
data class ShrubMacroArgs(
    @property:LLMDescription("Номер макро 1..4 (CC 16..19).")
    val macro: Int,
    @property:LLMDescription("Значение 0..127.")
    val value: Int,
    @property:LLMDescription("Zero-based MIDI-канал; -1 = IN CH профиля (по умолчанию 0).")
    val channel: Int = -1,
) : ToolArgs

@LLMDescription("Sets one of the four SHRUB performance macros (MACRO 1..4 = CC 16..19) to 0..127. SHRUB profile only.")
class ShrubMacroTool(set: AssistantToolSet) : AssistantArgsTool<ShrubMacroArgs>(set) {
    override val argsSerializer: KSerializer<ShrubMacroArgs> = ShrubMacroArgs.serializer()
    override val name: String = "shrub_macro"
    override val description: String = "Set SHRUB macro 1..4 (CC 16..19) to 0..127. SHRUB profile only."

    override fun summary(args: ShrubMacroArgs) = "{\"macro\":${args.macro},\"value\":${args.value},\"channel\":${args.channel}}"

    override suspend fun run(args: ShrubMacroArgs): String {
        val snap = set.device.snapshot()
        if (!ShrubProfile.isShrub(snap)) return ShrubProfile.wrongProfile(snap)
        if (args.macro !in 1..4) return ShrubTool.err("macro 1..4, получено ${args.macro}")
        if (args.value !in 0..127) return ShrubTool.err("value 0..127, получено ${args.value}")
        val cc = 15 + args.macro
        val ch = ShrubTool.channelArg(args.channel, set)
        val res = set.device.midiCc(ch, cc, args.value)
        if (!res.ok) return ShrubTool.err("CC $cc не отправлен: ${res.error ?: "транспорт не принял сообщение"}")
        set.shrubState.applyCc(cc, args.value)
        return buildJsonObject {
            put("ok", true); put("sent", true)
            put("macro", args.macro); put("cc", cc); put("value", args.value); put("channel", ch)
        }.toString()
    }
}

// ---------------------------------------------------------------- shrub_clock

@Serializable
data class ShrubClockArgs(
    @property:LLMDescription("Режим: follow (SHRUB ведёт clock → ассистент слушает и оценивает темп) или leader (ассистент шлёт Start + clock 24 ppqn + Stop в SHRUB).")
    val mode: String,
    @property:LLMDescription("BPM для режима leader (40..240); для follow не используется.")
    val bpm: Int = 0,
    @property:LLMDescription("Окно прослушивания clock в мс для follow (100..2000, по умолчанию 600).")
    val ms: Int = 600,
    @property:LLMDescription("Сколько долей (битов) гнать clock в режиме leader (1..16, по умолчанию 4).")
    val beats: Int = 4,
) : ToolArgs

@LLMDescription(
    "SHRUB clock modes. mode=follow: SHRUB is the clock master; the tool listens on MIDI IN for ms and estimates BPM from the 24 ppqn clock it sends (SHRUB: MIDI → CLOCK OUT ON). " +
        "mode=leader: the app sends MIDI Start, 24*beats clock ticks at bpm and Stop, so SHRUB (CLOCK SRC = MIDI/EXT) follows. " +
        "SYNC DELAY is a manual SHRUB setting — the tool only reminds about it and never measures it. SHRUB profile only."
)
class ShrubClockTool(set: AssistantToolSet) : AssistantArgsTool<ShrubClockArgs>(set) {
    override val argsSerializer: KSerializer<ShrubClockArgs> = ShrubClockArgs.serializer()
    override val name: String = "shrub_clock"
    override val description: String = "SHRUB clock: mode=follow (listen and estimate BPM) or mode=leader (send Start/clock/Stop at bpm, beats). SYNC DELAY is only a reminder."

    override fun summary(args: ShrubClockArgs) =
        "{\"mode\":\"${args.mode.take(12)}\",\"bpm\":${args.bpm},\"ms\":${args.ms},\"beats\":${args.beats}}"

    override suspend fun run(args: ShrubClockArgs): String {
        val snap = set.device.snapshot()
        if (!ShrubProfile.isShrub(snap)) return ShrubProfile.wrongProfile(snap)
        val mode = args.mode.trim().lowercase()
        val ch = ShrubTool.inChannel(set)
        when (mode) {
            "follow" -> {
                val window = args.ms.coerceIn(100, 2000)
                // Drain stale input so the window only counts fresh clock.
                set.device.drainMidiIn()
                delay(window.toLong())
                val msgs = set.device.drainMidiIn()
                var ticks = 0
                var start = false
                var stop = false
                for (m in msgs) {
                    when (m.kind) {
                        "clock" -> ticks++
                        "start" -> start = true
                        "stop" -> stop = true
                    }
                }
                val bpm = if (ticks > 0) (ticks * 60_000.0 / (24.0 * window)) else null
                if (bpm != null) set.shrubState.bpm = bpm
                if (start) set.shrubState.playing = true
                if (stop) set.shrubState.playing = false
                return buildJsonObject {
                    put("ok", true); put("mode", "follow")
                    put("clockTicks", ticks); put("windowMs", window)
                    if (bpm != null) { put("bpm", (bpm * 10).toInt() / 10.0) } else put("bpm", "")
                    put("clockDetected", ticks > 0)
                    put("started", start); put("stopped", stop)
                    put("hint", if (ticks == 0)
                        "Clock не пришёл: на SHRUB включи MIDI → CLOCK OUT ON (и USB-MIDI/BLE в приложении); SHRUB должен идти первым (PLAY на SHRUB)."
                    else "Темп оценён по 24 ppqn clock за $window мс (±). Для лидера выбери shrub_clock mode=leader.")
                    put("syncDelay", ShrubTool.SYNC_DELAY_HINT)
                }.toString()
            }
            "leader" -> {
                val bpm = (if (args.bpm in 40..240) args.bpm else (set.shrubState.bpm?.toInt() ?: 120)).coerceIn(40, 240)
                val beats = args.beats.coerceIn(1, 16)
                val tickMs = 60_000.0 / (bpm * 24.0)
                val startRes = set.device.midiRaw(byteArrayOf(0xFA.toByte()))
                if (!startRes.ok) return ShrubTool.err("Start не отправлен: ${startRes.error ?: "транспорт не принял сообщение"}")
                var sent = 0
                val tickBytes = byteArrayOf(0xF8.toByte())
                for (i in 0 until beats * 24) {
                    val res = set.device.midiRaw(tickBytes)
                    if (!res.ok) return ShrubTool.err("clock не отправлен на тике ${i + 1}: ${res.error ?: "транспорт не принял сообщение"}")
                    sent++
                    delay(tickMs.toLong().coerceAtLeast(1))
                }
                val stopRes = set.device.midiRaw(byteArrayOf(0xFC.toByte()))
                set.shrubState.bpm = bpm.toDouble()
                return buildJsonObject {
                    put("ok", true); put("mode", "leader")
                    put("bpm", bpm); put("beats", beats); put("clockTicks", sent)
                    put("start", true); put("stop", stopRes.ok)
                    put("hint", "На SHRUB: MIDI → CLOCK SRC = USB/MIDI (внешний), CLOCK IN ON; SHRUB пойдёт за Start/Stop. " + ShrubTool.SYNC_DELAY_HINT)
                    put("syncDelay", ShrubTool.SYNC_DELAY_HINT)
                    put("channel", ch)
                }.toString()
            }
            else -> return ShrubTool.err("mode должен быть follow или leader, получено '${args.mode}'")
        }
    }
}

// ---------------------------------------------------------------- shrub_listen

@Serializable
data class ShrubListenArgs(
    @property:LLMDescription("Сколько миллисекунд слушать MIDI IN перед ответом (0..3000, по умолчанию 0 — только уже принятые сообщения).")
    val ms: Int = 0,
    @property:LLMDescription("Сбросить накопленное состояние BEFORE listening (true = начать с чистого листа).")
    val reset: Boolean = false,
) : ToolArgs

@LLMDescription(
    "Reports what SHRUB is set to right now: preset (from Program Change on MIDI OUT), sequencer slot (CC 14), drum pattern (CC 15), playing/recording (CC 8/9), " +
        "BPM (clock) and macros — as far as the app has seen them via MIDI IN or its own calls. " +
        "SHRUB sends these only when MIDI OUT: PROGRAM/CC is ON. SHRUB profile only."
)
class ShrubListenTool(set: AssistantToolSet) : AssistantArgsTool<ShrubListenArgs>(set) {
    override val argsSerializer: KSerializer<ShrubListenArgs> = ShrubListenArgs.serializer()
    override val name: String = "shrub_listen"
    override val description: String = "Report SHRUB preset / sequence / drum pattern / transport / BPM from MIDI IN (needs MIDI OUT: PROGRAM/CC ON)."

    override fun summary(args: ShrubListenArgs) = "{\"ms\":${args.ms},\"reset\":${args.reset}}"

    override suspend fun run(args: ShrubListenArgs): String {
        val snap = set.device.snapshot()
        if (!ShrubProfile.isShrub(snap)) return ShrubProfile.wrongProfile(snap)
        if (args.reset) set.shrubState.reset()
        val wait = args.ms.coerceIn(0, 3000)
        if (wait > 0) delay(wait.toLong())
        val msgs = set.device.drainMidiIn()
        var heardProgram = false
        var heardCc = 0
        var ticks = 0
        for (m in msgs) {
            set.shrubState.applyIncoming(m)
            when (m.kind) {
                "program" -> heardProgram = true
                "cc" -> heardCc++
                "clock" -> ticks++
            }
        }
        val st = set.shrubState
        return buildJsonObject {
            put("ok", true)
            put("known", st.preset != null || st.seq != null || st.drumPattern != null || st.playing != null || st.recording != null)
            put("preset", st.preset?.let { JsonPrimitive(it) } ?: JsonPrimitive(""))
            put("seq", st.seq?.let { JsonPrimitive(it) } ?: JsonPrimitive(""))
            put("seqLabel", st.seq?.let { JsonPrimitive(if (it == 0) "OFF" else "SEQ $it") } ?: JsonPrimitive(""))
            put("drumPattern", st.drumPattern?.let { JsonPrimitive(it) } ?: JsonPrimitive(""))
            put("drumLabel", st.drumPattern?.let { JsonPrimitive(if (it == 0) "OFF" else "DRUM $it") } ?: JsonPrimitive(""))
            put("playing", st.playing?.let { JsonPrimitive(it) } ?: JsonPrimitive(""))
            put("recording", st.recording?.let { JsonPrimitive(it) } ?: JsonPrimitive(""))
            put("bpm", st.bpm?.let { JsonPrimitive((it * 10).toInt() / 10.0) } ?: JsonPrimitive(""))
            putJsonArray("macros") { for (m in st.macros) add(if (m == null) JsonPrimitive("") else JsonPrimitive(m)) }
            put("receivedMessages", msgs.size)
            put("heardProgram", heardProgram); put("heardCc", heardCc); put("heardClock", ticks)
            put("source", st.source ?: "")
            put("hint", if (msgs.isEmpty() && st.source == null)
                "Пока ничего не слышно. На SHRUB включи MIDI → OUT: PROGRAM/CC ON (и при желании CLOCK OUT ON), затем смени пресет/секвенцию на устройстве — прибор пришлёт PC/CC в MIDI OUT."
            else "Состояние SHRUB собрано из MIDI IN и вызовов ассистента в этом ходе.")
        }.toString()
    }
}

// ---------------------------------------------------------------- shrub_arrangement

@Serializable
data class ShrubArrangementArgs(
    @property:LLMDescription("Действие: build (только план) | play (сыграть нотами) | record (REC CC 9 → сыграть партии в дорожку → REC off; нужен confirm=true) | export (сохранить .mid для IMPORT SEQ).")
    val action: String = "build",
    @property:LLMDescription("Такты 1..8 (по умолчанию 4); фраза SHRUB — кратно тактам.")
    val bars: Int = 4,
    @property:LLMDescription("BPM 40..240 (по умолчанию 120).")
    val bpm: Int = 120,
    @property:LLMDescription("Тональность, например A, C, F#, D (по умолчанию A).")
    val key: String = "A",
    @property:LLMDescription("Лад: major, minor, dorian, phrygian, lydian, mixolydian, harmonic_minor, pentatonic_minor (по умолчанию minor).")
    val scale: String = "minor",
    @property:LLMDescription("Стиль Drums Edge: rock, funk, jazz, latin, hiphop, soul, afrocuban, neworleans (по умолчанию funk).")
    val style: String = "funk",
    @property:LLMDescription("Seed Drums Edge (одинаковый seed → тот же рисунок).")
    val seed: Long = 0,
    @property:LLMDescription("Включить барабаны (DRUM CH, GM-карта).")
    val drums: Boolean = true,
    @property:LLMDescription("Включить бас (BASS CH; перекрытие = слайд, velocity > 100 = акцент).")
    val bass: Boolean = true,
    @property:LLMDescription("Включить аккорды (IN CH, в нужном ладу).")
    val chords: Boolean = true,
    @property:LLMDescription("Drums Edge heat 0.1..2.0.")
    val heat: Double = DrumsEdge.DEFAULT_HEAT,
    @property:LLMDescription("Drums Edge fill.")
    val fill: Boolean = false,
    @property:LLMDescription("IN CH (человеческий номер 1..16; по умолчанию из профиля SHRUB = 1).")
    val inCh: Int = 0,
    @property:LLMDescription("DRUM CH (1..16; по умолчанию 10).")
    val drumCh: Int = 0,
    @property:LLMDescription("BASS CH (1..16; по умолчанию 2).")
    val bassCh: Int = 0,
    @property:LLMDescription("Сколько проходов сыграть (1..4, по умолчанию 1).")
    val passes: Int = 1,
    @property:LLMDescription("Подтверждение для record=true: запись перезаписывает выбранную дорожку SHRUB.")
    val confirm: Boolean = false,
) : ToolArgs

@LLMDescription(
    "SHRUB arrangement: builds one plan with drums on DRUM CH (Drums Edge → GM drum map), bass on BASS CH (overlap = slide, velocity > 100 = accent) and chords on IN CH in the asked key/scale, " +
        "checks channel conflicts and plays the notes. action=build returns the plan; action=play plays the notes in real time; " +
        "action=record turns REC ON (CC 9, needs confirm=true and REC NOTES = ON on the device), plays the parts into the selected track and turns REC OFF; " +
        "action=export writes a .mid file for SHRUB's IMPORT SEQ (offline alternative). SHRUB profile only."
)
class ShrubArrangementTool(set: AssistantToolSet) : AssistantArgsTool<ShrubArrangementArgs>(set) {
    override val argsSerializer: KSerializer<ShrubArrangementArgs> = ShrubArrangementArgs.serializer()
    override val name: String = "shrub_arrangement"
    override val description: String =
        "Build/play/record/export a SHRUB arrangement (drums→DRUM CH GM map, bass→BASS CH, chords→IN CH) with channel conflict checks. action=build|play|record|export."

    override fun summary(args: ShrubArrangementArgs) =
        "{\"action\":\"${args.action.take(12)}\",\"bars\":${args.bars},\"bpm\":${args.bpm},\"key\":\"${args.key.take(4)}\",\"scale\":\"${args.scale.take(12)}\",\"style\":\"${args.style.take(16)}\"}"

    override suspend fun run(args: ShrubArrangementArgs): String {
        val snap = set.device.snapshot()
        if (!ShrubProfile.isShrub(snap)) return ShrubProfile.wrongProfile(snap)
        val action = args.action.trim().lowercase()
        if (action !in setOf("build", "play", "record", "export")) {
            return ShrubTool.err("action должен быть build | play | record | export, получено '${args.action}'")
        }
        val base = set.shrubChannels
        val channels = ShrubChannels(
            inCh = if (args.inCh in 1..16) args.inCh else base.inCh,
            drumCh = if (args.drumCh in 1..16) args.drumCh else base.drumCh,
            bassCh = if (args.bassCh in 1..16) args.bassCh else base.bassCh,
            outCh = base.outCh,
        )
        val scale = ShrubScale.canonicalScale(args.scale)
            ?: return ShrubTool.err("неизвестный лад '${args.scale}'. Доступно: ${ShrubScale.SCALES.keys.joinToString(", ")}")
        if (ShrubScale.pitchClass(args.key) == null) return ShrubTool.err("неизвестная тональность '${args.key}' (например A, C, F#, Bb)")
        val arr = ShrubArrangementBuilder.build(
            bars = args.bars, bpm = args.bpm, key = args.key, scale = scale, style = args.style, seed = args.seed,
            channels = channels, withDrums = args.drums, withBass = args.bass, withChords = args.chords,
            heat = args.heat, fill = args.fill,
        )
        val problems = arr.validate()
        val conflicts = arr.conflicts()
        if (action == "build") return planJson(arr, problems)

        if (conflicts.isNotEmpty()) {
            return buildJsonObject {
                put("ok", false); put("sent", false); put("action", action)
                putJsonArray("conflicts") { for (c in conflicts) add(JsonPrimitive(c)) }
                put("error", "План не сыгран: конфликт каналов/диапазонов. Исправь каналы (drumCh/bassCh/inCh) и повтори.")
                putJsonObject("channels") { put("inCh", channels.inCh); put("drumCh", channels.drumCh); put("bassCh", channels.bassCh) }
            }.toString()
        }
        if (arr.noteCount == 0) return ShrubTool.err("план пуст: все партии отключены или генератор не дал нот")

        when (action) {
            "export" -> {
                val bytes = MidiLoopOps.toMidiBytes(arr.toLoop())
                val dir = set.shrubDir ?: java.io.File(System.getProperty("java.io.tmpdir") ?: "/tmp", "fm1-shrub").also { it.mkdirs() }
                if (!dir.exists()) dir.mkdirs()
                val file = java.io.File(dir, "shrub-${arr.key.lowercase()}-${arr.scale}-${arr.bars}bar-${arr.bpm}bpm.mid")
                file.writeBytes(bytes)
                return buildJsonObject {
                    put("ok", true); put("action", "export"); put("path", file.absolutePath); put("bytes", bytes.size)
                    put("noteCount", arr.noteCount); put("bars", arr.bars); put("bpm", arr.bpm)
                    put("hint", "Офлайн-альтернатива REC: перенеси .mid на SHRUB через IMPORT SEQ (SEQUENCER → IMPORT SEQ, дорожка/слот SEQ выбери на устройстве) — 1 КБ на пресет, длинные файлы не влезут.")
                    putJsonObject("channels") { put("inCh", channels.inCh); put("drumCh", channels.drumCh); put("bassCh", channels.bassCh) }
                }.toString()
            }
            "play", "record" -> {
                val st = set.shrubState
                if (action == "record") {
                    if (!args.confirm) {
                        return buildJsonObject {
                            put("ok", true); put("sent", false); put("action", "record"); put("needsConfirm", true)
                            put("plan", "REC (CC 9) → сыграть ${arr.bars} такт. drums ${arr.drums.size} / bass ${arr.bass.size} / chords ${arr.chords.size} нот → REC off")
                            put("hint", "Запиши с confirm=true, когда пользователь подтвердит: запись идёт в выбранную дорожку SHRUB (перезаписывает её). ${ShrubTool.REC_NOTES_HINT}")
                        }.toString()
                    }
                    val wasRec = st.recording ?: false
                    if (!wasRec) {
                        val on = set.device.midiCc(ShrubTool.inChannel(set), 9, 127)
                        if (!on.ok) return ShrubTool.err("REC (CC 9) не включён: ${on.error ?: "транспорт не принял сообщение"}")
                        st.applyCc(9, 127)
                    }
                    val stats = try {
                        playArrangement(arr, args.passes)
                    } catch (e: Throwable) {
                        // Always try to leave REC off, whatever happened.
                        runCatching { set.device.midiCc(ShrubTool.inChannel(set), 9, 127); st.applyCc(9, 127) }
                        return ShrubTool.err("запись прервана: ${(e.message ?: e::class.simpleName ?: "ошибка").take(160)}")
                    }
                    if (!wasRec && (st.recording == true)) {
                        val off = set.device.midiCc(ShrubTool.inChannel(set), 9, 127)
                        if (off.ok) st.applyCc(9, 127)
                    }
                    return buildJsonObject {
                        put("ok", true); put("action", "record"); put("sent", true)
                        put("recOnSent", !wasRec); put("recOffSent", !wasRec && st.recording != true)
                        put("recording", st.recording ?: false)
                        put("bars", arr.bars); put("bpm", arr.bpm); put("passes", args.passes)
                        put("drumNotes", arr.drums.size); put("bassNotes", arr.bass.size); put("chordNotes", arr.chords.size)
                        put("eventsSent", stats.first); put("noteOns", stats.second)
                        put("hint", "Ноты ушли в SHRUB при включённом REC: ${ShrubTool.REC_NOTES_HINT} Если дорожка пустая — проверь, что выбран активный трек и REC NOTES = ON; альтернатива офлайн — action=export (IMPORT SEQ).")
                        put("syncDelay", ShrubTool.SYNC_DELAY_HINT)
                    }.toString()
                }
                val stats = playArrangement(arr, args.passes)
                return buildJsonObject {
                    put("ok", true); put("action", "play"); put("sent", true)
                    put("bars", arr.bars); put("bpm", arr.bpm); put("passes", args.passes)
                    put("drumNotes", arr.drums.size); put("bassNotes", arr.bass.size); put("chordNotes", arr.chords.size)
                    put("eventsSent", stats.first); put("noteOns", stats.second)
                    put("durationMs", arr.toLoop().durationMs * args.passes)
                    putJsonObject("channels") { put("inCh", channels.inCh); put("drumCh", channels.drumCh); put("bassCh", channels.bassCh) }
                    put("hint", "Драм-партия ушла на DRUM CH ${channels.drumCh} (GM-карта), бас — на BASS CH ${channels.bassCh}, аккорды — на IN CH ${channels.inCh}. Если SHRUB молчит — проверь его MIDI-каналы (GLOBAL → MIDI) и что ноты не заглушены ARP/SEQ.")
                    put("syncDelay", ShrubTool.SYNC_DELAY_HINT)
                }.toString()
            }
            else -> return ShrubTool.err("неизвестное действие '${args.action}'")
        }
    }

    private suspend fun playArrangement(arr: ShrubArrangement, passes: Int): Pair<Int, Int> {
        val player = ShrubArrangementPlayer(arr) { spec, ch, on -> set.device.midiNote(listOf(spec), ch, on) }
        set.registerSounding(player)
        var events = 0
        var ons = 0
        try {
            for (p in 0 until passes.coerceIn(1, 4)) {
                val st = player.playOnce()
                events += st.eventsSent
                ons += st.noteOns
                if (!st.ok) throw IllegalStateException(st.error ?: "ошибка отправки MIDI")
            }
        } finally {
            set.unregisterSounding(player)
        }
        return events to ons
    }

    private fun planJson(arr: ShrubArrangement, problems: List<String>): String = buildJsonObject {
        put("ok", true); put("action", "build")
        put("bars", arr.bars); put("bpm", arr.bpm); put("key", arr.key); put("scale", arr.scale); put("style", arr.style)
        putJsonObject("channels") {
            put("inCh", arr.channels.inCh); put("drumCh", arr.channels.drumCh); put("bassCh", arr.channels.bassCh)
        }
        putJsonObject("parts") {
            putJsonObject("drums") {
                put("channel", arr.channels.drumCh); put("notes", arr.drums.size)
                put("gmNotes", arr.drums.map { it.pitch }.distinct().sorted().joinToString(","))
            }
            putJsonObject("bass") {
                put("channel", arr.channels.bassCh); put("notes", arr.bass.size)
                put("accents", arr.bass.count { it.velocity > ShrubProfile.BASS_ACCENT_VELOCITY })
                put("slides", countSlides(arr.bass))
            }
            putJsonObject("chords") {
                put("channel", arr.channels.inCh); put("notes", arr.chords.size)
                put("pitches", arr.chords.map { it.pitch }.distinct().sorted().joinToString(","))
            }
        }
        put("noteCount", arr.noteCount)
        put("durationMs", arr.toLoop().durationMs)
        put("conflicts", arr.conflicts().size)
        putJsonArray("problems") { for (p in problems) add(JsonPrimitive(p)) }
        put("hint", "План SHRUB: сыграть — action=play; записать в дорожку — action=record с confirm=true (REC NOTES = ON); офлайн — action=export (.mid → IMPORT SEQ).")
        put("limits", ShrubTool.LIMITS_HINT)
    }.toString()

    private fun countSlides(notes: List<MidiLoopNote>): Int {
        var slides = 0
        for (i in 0 until notes.size - 1) {
            val a = notes[i]
            val b = notes[i + 1]
            if (a.pitch == b.pitch && a.startTick + a.durTick > b.startTick) slides++
        }
        return slides
    }
}

/** Result of one [ShrubArrangementPlayer] pass. */
data class ShrubPlayStats(val ok: Boolean, val eventsSent: Int = 0, val noteOns: Int = 0, val error: String? = null)

/**
 * Plays a [ShrubArrangement] with per-part channels (drums on DRUM CH, bass on BASS CH, chords on
 * IN CH). Every sounding note is tracked so a stop or cancel always sends note-off.
 */
class ShrubArrangementPlayer(
    private val arrangement: ShrubArrangement,
    private val send: suspend (MidiNoteSpec, Int, Boolean) -> DeviceResult,
) : MidiLoopSource {
    private val sounding: MutableList<Pair<Int, MidiNoteSpec>> = ArrayList()
    private var released = false

    val durationMs: Long get() = arrangement.toLoop().durationMs

    private fun eventsWithMs(): List<Pair<Long, Triple<Int, Boolean, MidiLoopNote>>> {
        val tickMs = 60_000.0 / (arrangement.bpm.coerceAtLeast(1) * MidiLoop.PPQ)
        return arrangement.events().map { (tick, on, n) -> (tick * tickMs).toLong() to Triple(tick, on, n) }
            .sortedWith(compareBy<Pair<Long, Triple<Int, Boolean, MidiLoopNote>>> { it.first }.thenBy { if (it.second.second) 1 else 0 }.thenBy { it.second.third.channel })
    }

    suspend fun playOnce(stopRequested: () -> Boolean = { false }): ShrubPlayStats {
        val events = eventsWithMs()
        if (events.isEmpty()) return ShrubPlayStats(false, error = "в плане нет нот")
        var sent = 0
        var ons = 0
        var lastMs = 0L
        try {
            for ((ms, ev) in events) {
                if (stopRequested()) break
                val wait = ms - lastMs
                if (wait > 0) delay(wait)
                lastMs = ms
                val (_, on, n) = ev
                val spec = MidiNoteSpec(n.pitch.coerceIn(0, 127), n.velocity.coerceIn(1, 127))
                val res = send(spec, n.channel, on)
                if (!res.ok) return ShrubPlayStats(false, sent, ons, "не удалось отправить MIDI-ноту: ${res.error ?: "ошибка транспорта"}")
                sent++
                if (on) {
                    ons++
                    synchronized(sounding) { sounding += n.channel to spec }
                } else {
                    synchronized(sounding) {
                        val i = sounding.indexOfFirst { it.first == n.channel && it.second.note == spec.note }
                        if (i >= 0) sounding.removeAt(i)
                    }
                }
            }
            val tail = (durationMs - lastMs).coerceIn(0, 50)
            if (tail > 0 && !stopRequested()) delay(tail)
        } finally {
            releaseSounding()
        }
        return ShrubPlayStats(true, sent, ons)
    }

    override suspend fun releaseSounding(channelFilter: Int?): Int {
        val list = synchronized(sounding) {
            val l = sounding.filter { channelFilter == null || it.first == channelFilter }
            sounding.removeAll { channelFilter == null || it.first == channelFilter }
            l
        }
        var n = 0
        for ((ch, spec) in list) {
            val res = send(spec.copy(velocity = 0), ch, false)
            if (res.ok) n++
        }
        return n
    }
}
