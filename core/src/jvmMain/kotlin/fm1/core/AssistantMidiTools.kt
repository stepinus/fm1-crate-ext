package fm1.core

import ai.koog.agents.core.tools.ToolArgs
import ai.koog.agents.core.tools.annotations.LLMDescription
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * Raw MIDI tools: send pitches/velocity/CC straight to the USB-MIDI link (LOOM-8 Control step
 * record writes the step under the cursor from incoming notes; x0x plays the part's channel) and
 * write a melodic pattern through step record (STOP → SELECT_TRACK → RECORD_SET 2 → noteOn/noteOff
 * chords → RECORD_SET 0).
 *
 * Every call counts against the per-turn 250-operation budget; the mutation tools are not in
 * [AssistantToolSet.REPEAT_EXEMPT]. Unsupported transports report honestly: the default
 * [AssistantDevice.midiRaw]/[midiNote]/[midiCc] return [DeviceResult.ok] = false and are never
 * faked into a success.
 */
internal object MidiTooling {
    const val MAX_NOTES = 16
    const val MAX_CHORDS = 64
    const val MAX_CHORD_NOTES = 8
    const val RECORD_HOLD_MS = 40L
    const val RECORD_GAP_MS = 30L

    /** Parses `pitch[:velocity]` tokens separated by commas/whitespace; velocity defaults to [defaultVelocity]. */
    fun parseNotes(text: String, defaultVelocity: Int): Pair<List<MidiNoteSpec>?, String?> {
        val tokens = text.trim().split(Regex("[,;\\s]+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return null to "notes пуст: укажи pitch[:velocity], например \"60:100,64:90\""
        if (tokens.size > MAX_NOTES) return null to "слишком много нот (${tokens.size}); максимум $MAX_NOTES"
        val out = ArrayList<MidiNoteSpec>(tokens.size)
        for (t in tokens) {
            val parts = t.split(':')
            if (parts.size !in 1..2) return null to "плохой токен ноты '$t' (ожидается pitch или pitch:velocity)"
            val pitch = parts[0].toIntOrNull() ?: return null to "плохой pitch в '$t' (нужно 0..127)"
            if (pitch !in 0..127) return null to "pitch $pitch вне диапазона 0..127"
            val vel = if (parts.size == 2) {
                parts[1].toIntOrNull() ?: return null to "плохая velocity в '$t' (нужно 1..127)"
            } else defaultVelocity
            if (vel !in 1..127) return null to "velocity $vel вне диапазона 1..127"
            out += MidiNoteSpec(pitch, vel)
        }
        return out to null
    }

    /** Parses chords: chords separated by `;`, notes inside a chord by `,`/whitespace, each `pitch[:velocity]`. */
    fun parseChords(text: String): Pair<List<List<MidiNoteSpec>>?, String?> {
        val groups = text.split(';').map { it.trim() }.filter { it.isNotEmpty() }
        if (groups.isEmpty()) return null to "chords пуст: аккорды через ';', ноты через ',', например \"60:100; 63:90,67:100\""
        if (groups.size > MAX_CHORDS) return null to "слишком много аккордов (${groups.size}); максимум $MAX_CHORDS"
        val out = ArrayList<List<MidiNoteSpec>>(groups.size)
        for ((i, g) in groups.withIndex()) {
            val (notes, err) = parseNotes(g, 100)
            if (notes == null) return null to "аккорд ${i + 1}: $err"
            if (notes.size > MAX_CHORD_NOTES) return null to "аккорд ${i + 1}: слишком много нот (${notes.size}); максимум $MAX_CHORD_NOTES на аккорд"
            out += notes
        }
        return out to null
    }

    fun failJson(error: String, status: String = "error"): String = buildJsonObject {
        put("ok", false)
        put("sent", false)
        put("status", status)
        put("error", error)
    }.toString()
}

private fun JsonObjectBuilder.notesArray(notes: List<MidiNoteSpec>) {
    putJsonArray("notes") {
        for (n in notes) addJsonObject { put("note", n.note); put("velocity", n.velocity) }
    }
}

@Serializable
data class Fm1MidiNoteArgs(
    @property:LLMDescription("Notes as pitch[:velocity] separated by commas/spaces, pitch 0..127, velocity 1..127, e.g. \"60:100,64:90\". 1..16 notes = chord sent together.")
    val notes: String,
    @property:LLMDescription("Zero-based MIDI channel 0..15 (default 13 = selected track in LOOM-8 Control; T1..T8 = 0..7, channels 12..16 always the selected track).")
    val channel: Int = 13,
    @property:LLMDescription("Velocity 1..127 for notes written without :velocity (default 100).")
    val velocity: Int = 100,
    @property:LLMDescription("How long the notes are held in milliseconds, 1..2000 (default 150).")
    val durationMs: Int = 150,
) : ToolArgs

@LLMDescription(
    "Sends raw MIDI note-on then note-off (pitches 0..127, real velocity 1..127, not the fixed-100 keyboard path) to the FM-1 " +
        "on a zero-based MIDI channel (default 13). Several notes are sent as one simultaneous chord. With LOOM-8 Control step record armed " +
        "(RECORD_SET 2) a note writes the step under the cursor with its pitch and velocity; release moves the cursor. Use fm1_midi_record_steps for whole patterns."
)
class Fm1MidiNoteTool(set: AssistantToolSet) : AssistantArgsTool<Fm1MidiNoteArgs>(set) {
    override val argsSerializer: KSerializer<Fm1MidiNoteArgs> = Fm1MidiNoteArgs.serializer()
    override val name: String = "fm1_midi_note"
    override val description: String =
        "Sends raw MIDI note-on/note-off (pitch 0..127, velocity 1..127) on a zero-based channel (default 13 = selected track); " +
            "comma-separated notes sound as one chord and are held durationMs (1..2000)."

    override fun summary(args: Fm1MidiNoteArgs): String =
        "{\"notes\":\"${args.notes.trim().take(60)}\",\"channel\":${args.channel},\"velocity\":${args.velocity},\"durationMs\":${args.durationMs}}"

    override suspend fun run(args: Fm1MidiNoteArgs): String {
        if (args.channel !in 0..15) return MidiTooling.failJson("channel must be 0..15, got ${args.channel}", "invalid_args")
        if (args.velocity !in 1..127) return MidiTooling.failJson("velocity must be 1..127, got ${args.velocity}", "invalid_args")
        if (args.durationMs !in 1..2000) return MidiTooling.failJson("durationMs must be 1..2000, got ${args.durationMs}", "invalid_args")
        val (notes, err) = MidiTooling.parseNotes(args.notes, args.velocity)
        if (notes == null) return MidiTooling.failJson(err ?: "bad notes", "invalid_args")
        val on = set.device.midiNote(notes, args.channel, on = true)
        if (!on.ok) return MidiTooling.failJson("не удалось отправить noteOn: ${on.error ?: "ошибка транспорта"}", "send_failed")
        var off: DeviceResult? = null
        try {
            delay(args.durationMs.toLong())
        } finally {
            off = withContext(NonCancellable) { set.device.midiNote(notes, args.channel, on = false) }
        }
        val offRes = off
        if (offRes != null && !offRes.ok) {
            return buildJsonObject {
                put("ok", false); put("sent", true); put("status", "note_off_failed")
                put("error", "noteOn отправлен, но noteOff не прошёл: ${offRes.error ?: "ошибка транспорта"} — нота может остаться удержанной")
            }.toString()
        }
        return buildJsonObject {
            put("ok", true); put("sent", true); put("channel", args.channel); put("durationMs", args.durationMs)
            notesArray(notes)
            putJsonArray("bytes") {
                for (b in MidiRaw.chord(notes, args.channel, true)) add(b.toInt() and 0xFF)
                for (b in MidiRaw.chord(notes, args.channel, false)) add(b.toInt() and 0xFF)
            }
        }.toString()
    }
}

@Serializable
data class Fm1MidiCcArgs(
    @property:LLMDescription("Controller number 0..127 (e.g. 74 cutoff, 7 volume, 1 mod).")
    val cc: Int,
    @property:LLMDescription("Controller value 0..127.")
    val value: Int,
    @property:LLMDescription("Zero-based MIDI channel 0..15 (default 13 = selected track in LOOM-8 Control).")
    val channel: Int = 13,
) : ToolArgs

@LLMDescription(
    "Sends one raw MIDI Control Change (status 0xB0 | channel, cc 0..127, value 0..127) to the FM-1 on a zero-based channel (default 13). " +
        "During live record (REC+PLAY) CC moves are written as locks by LOOM-8 Control; outside record they just reach the MIDI input."
)
class Fm1MidiCcTool(set: AssistantToolSet) : AssistantArgsTool<Fm1MidiCcArgs>(set) {
    override val argsSerializer: KSerializer<Fm1MidiCcArgs> = Fm1MidiCcArgs.serializer()
    override val name: String = "fm1_midi_cc"
    override val description: String = "Sends one raw MIDI CC (cc 0..127, value 0..127) on a zero-based channel (default 13 = selected track)."

    override fun summary(args: Fm1MidiCcArgs): String =
        "{\"channel\":${args.channel},\"cc\":${args.cc},\"value\":${args.value}}"

    override suspend fun run(args: Fm1MidiCcArgs): String {
        if (args.channel !in 0..15) return MidiTooling.failJson("channel must be 0..15, got ${args.channel}", "invalid_args")
        if (args.cc !in 0..127) return MidiTooling.failJson("cc must be 0..127, got ${args.cc}", "invalid_args")
        if (args.value !in 0..127) return MidiTooling.failJson("value must be 0..127, got ${args.value}", "invalid_args")
        val res = set.device.midiCc(args.channel, args.cc, args.value)
        if (!res.ok) return MidiTooling.failJson("не удалось отправить CC: ${res.error ?: "ошибка транспорта"}", "send_failed")
        return buildJsonObject {
            put("ok", true); put("sent", true); put("channel", args.channel); put("cc", args.cc); put("value", args.value)
            putJsonArray("bytes") { for (b in MidiRaw.cc(args.channel, args.cc, args.value)) add(b.toInt() and 0xFF) }
        }.toString()
    }
}

@Serializable
data class Fm1MidiRecordStepsArgs(
    @property:LLMDescription("Track 0..7 (T1..T8 instrument tracks; 0 = T1). The step record writes into this track's pattern under the cursor.")
    val track: Int,
    @property:LLMDescription("Chords separated by ';', notes inside a chord by ','; each note pitch[:velocity] (pitch 0..127, velocity 1..127), e.g. \"60:100; 63:90,67:100\". 1..64 chords, 1..8 notes per chord. One chord = one step (cursor advances after each note-off).")
    val chords: String,
    @property:LLMDescription("false/omitted returns only the plan and sends nothing; true records (send only after the user explicitly asked to write the pattern).")
    val confirm: Boolean = false,
    @property:LLMDescription("Zero-based MIDI channel 0..15 (default 13 = selected track in LOOM-8 Control; channels 12..16 always write the selected track).")
    val channel: Int = 13,
) : ToolArgs

@LLMDescription(
    "Writes a melodic pattern through LOOM-8 Control step record: STOP, SELECT_TRACK(track), RECORD_SET(2) step arm, then for every chord " +
        "note-on of all notes together (pitch 0..127, velocity 1..127, channel default 13 = the selected track), short hold, note-off of all notes; " +
        "each note-off moves the cursor to the next step. Always finishes with RECORD_SET(0). confirm=false only returns the plan; " +
        "confirm=true performs it. Requires LOOM-8 Control LCP; honest errors otherwise."
)
class Fm1MidiRecordStepsTool(set: AssistantToolSet) : AssistantArgsTool<Fm1MidiRecordStepsArgs>(set) {
    override val argsSerializer: KSerializer<Fm1MidiRecordStepsArgs> = Fm1MidiRecordStepsArgs.serializer()
    override val name: String = "fm1_midi_record_steps"
    override val description: String =
        "Records chords into a pattern via step record: STOP, SELECT_TRACK, RECORD_SET 2, note-on/note-off per chord (cursor advances), RECORD_SET 0. " +
            "confirm=false only returns the plan and touches nothing; confirm=true records after the user's explicit request."

    override fun summary(args: Fm1MidiRecordStepsArgs): String =
        "{\"track\":${args.track},\"channel\":${args.channel},\"chords\":\"${args.chords.trim().take(60)}\",\"confirm\":${args.confirm}}"

    override suspend fun run(args: Fm1MidiRecordStepsArgs): String {
        if (args.track !in 0..7) return MidiTooling.failJson("track must be 0..7 (T1..T8), got ${args.track}", "invalid_args")
        if (args.channel !in 0..15) return MidiTooling.failJson("channel must be 0..15, got ${args.channel}", "invalid_args")
        val (chords, err) = MidiTooling.parseChords(args.chords)
        if (chords == null) return MidiTooling.failJson(err ?: "bad chords", "invalid_args")
        if (!args.confirm) return planJson(args.track, args.channel, chords)

        val s = set.device.lcpState()
        if (!s.available) {
            return buildJsonObject {
                put("ok", false); put("sent", false); put("status", "lcp_unavailable")
                put("error", LcpH.unavailable())
            }.toString()
        }

        // 1) STOP first: step record only arms while stopped.
        val stopRes = set.device.lcpCommand(Lcp.CMD_TRANSPORT_SET, LcpCmd.transportSet(0), 800)
        LcpH.ackError(stopRes)?.let { return MidiTooling.failJson(it, "stop_failed") }
        val afterStop = set.device.lcpAwait(600) { it.transport?.play == 0 } ?: set.device.lcpState()
        afterStop.transport?.play?.let { play ->
            if (play != 0) return MidiTooling.failJson("транспорт не остановился (play=$play); step record требует STOP", "stop_failed")
        }

        // 2) Select the track whose steps are written (channels 12..16 of LOOM-8 Control always follow the selected track).
        val selRes = set.device.lcpCommand(Lcp.CMD_SELECT_TRACK, LcpCmd.selectTrack(args.track), 800)
        LcpH.ackError(selRes)?.let { return MidiTooling.failJson(it, "select_track_failed") }
        val afterSel = set.device.lcpAwait(600) { it.selected?.uiTrk == args.track || it.selected?.instTrk == args.track } ?: set.device.lcpState()
        val sel = afterSel.selected
        if (sel != null && sel.uiTrk != args.track && sel.instTrk != args.track) {
            return MidiTooling.failJson(
                "FM-1 не выбрал трек ${args.track} (selected uiTrk=${sel.uiTrk}, instTrk=${sel.instTrk})", "select_track_failed",
            )
        }

        // 3) Arm step record.
        val armRes = set.device.lcpCommand(Lcp.CMD_RECORD_SET, LcpCmd.recordSet(2), 800)
        LcpH.ackError(armRes)?.let { return MidiTooling.failJson(it, "record_arm_failed") }

        // 4) Note-on all notes of the chord, hold briefly, note-off all notes (release advances the cursor).
        var recorded = 0
        var failure: String? = null
        try {
            for ((i, chord) in chords.withIndex()) {
                val on = set.device.midiNote(chord, args.channel, on = true)
                if (!on.ok) {
                    failure = "шаг ${i + 1}: не удалось отправить noteOn: ${on.error ?: "ошибка транспорта"}"
                    break
                }
                delay(MidiTooling.RECORD_HOLD_MS)
                val off = set.device.midiNote(chord, args.channel, on = false)
                if (!off.ok) {
                    failure = "шаг ${i + 1}: не удалось отправить noteOff: ${off.error ?: "ошибка транспорта"}"
                    break
                }
                recorded++
                if (i < chords.lastIndex) delay(MidiTooling.RECORD_GAP_MS)
            }
        } finally {
            // 5) Always disarm step record, even on failure or cancellation.
            withContext(NonCancellable) {
                runCatching { set.device.lcpCommand(Lcp.CMD_RECORD_SET, LcpCmd.recordSet(0), 800) }
            }
        }
        val fail = failure
        if (fail != null) {
            return buildJsonObject {
                put("ok", false); put("sent", true); put("status", "error")
                put("track", args.track); put("channel", args.channel)
                put("recorded", recorded); put("chords", chords.size)
                put("error", fail)
                put("message", "step record выключен (RECORD_SET 0); записано шагов: $recorded из ${chords.size}")
            }.toString()
        }
        return buildJsonObject {
            put("ok", true); put("sent", true); put("status", "recorded")
            put("track", args.track); put("channel", args.channel)
            put("recorded", recorded); put("chords", chords.size)
            putJsonArray("steps") {
                for ((i, chord) in chords.withIndex()) addJsonObject {
                    put("step", i)
                    putJsonArray("notes") { for (n in chord) addJsonObject { put("note", n.note); put("velocity", n.velocity) } }
                    putJsonArray("noteOnBytes") { for (b in MidiRaw.chord(chord, args.channel, true)) add(b.toInt() and 0xFF) }
                    putJsonArray("noteOffBytes") { for (b in MidiRaw.chord(chord, args.channel, false)) add(b.toInt() and 0xFF) }
                }
            }
            put("disarmed", true)
            put(
                "message",
                "Записано шагов: $recorded на треке ${args.track} (канал ${args.channel}); RECORD_SET 0 отправлен. " +
                    "Проверь результат через fm1_lcp_track_steps/fm1_lcp_status.",
            )
        }.toString()
    }

    private fun planJson(track: Int, channel: Int, chords: List<List<MidiNoteSpec>>): String = buildJsonObject {
        put("ok", true); put("sent", false); put("status", "not_sent"); put("confirm", false)
        put("track", track); put("channel", channel)
        put("chords", chords.size); put("notes", chords.sumOf { it.size })
        putJsonArray("steps") {
            for ((i, chord) in chords.withIndex()) addJsonObject {
                put("step", i)
                putJsonArray("notes") { for (n in chord) addJsonObject { put("note", n.note); put("velocity", n.velocity) } }
            }
        }
        putJsonArray("requires") {
            addJsonObject { put("step", "STOP"); put("text", "транспорт остановлен (TRANSPORT_SET 0)") }
            addJsonObject { put("step", "SELECT_TRACK"); put("text", "выбран трек $track (T${track + 1})") }
            addJsonObject { put("step", "RECORD_SET(2)"); put("text", "взведён step record; канал $channel (по умолчанию 13) пишет выбранный трек") }
            addJsonObject { put("step", "chords"); put("text", "на каждый аккорд noteOn всех нот, пауза ${MidiTooling.RECORD_HOLD_MS} мс, noteOff всех нот; курсор сам сдвигается") }
            addJsonObject { put("step", "RECORD_SET(0)"); put("text", "step record выключается в конце") }
        }
        put(
            "message",
            "confirm=false: ничего не отправлено. Покажи план пользователю и вызови fm1_midi_record_steps с confirm=true после его согласия: " +
                "step record перезапишет шаги под курсором на треке $track.",
        )
    }.toString()
}

@Serializable
data class Fm1MidiListenArgs(
    @property:LLMDescription("Listen window in milliseconds, 50..3000 (default 500).")
    val ms: Int = 500,
) : ToolArgs

@LLMDescription(
    "Collects raw MIDI IN messages from the FM-1 for ms milliseconds: channel messages (note_on/note_off, CC, pitch_bend, program) and real-time " +
        "(clock/start/stop); SysEx frames are excluded (they go to the normal LCP/SR event path). Returns {listenedMs, count, messages[{kind, channel, data1, data2, bytes}]}. " +
        "Useful to verify what the device's MIDI IN sees (TRS is MIDI IN only; USB-MIDI is IN/OUT)."
)
class Fm1MidiListenTool(set: AssistantToolSet) : AssistantArgsTool<Fm1MidiListenArgs>(set) {
    override val argsSerializer: KSerializer<Fm1MidiListenArgs> = Fm1MidiListenArgs.serializer()
    override val name: String = "fm1_midi_listen"
    override val description: String =
        "Listens to raw MIDI IN for ms ms (50..3000) and returns incoming channel/real-time messages (SysEx excluded)."

    override fun summary(args: Fm1MidiListenArgs): String = "{\"ms\":${args.ms}}"

    override suspend fun run(args: Fm1MidiListenArgs): String {
        val s = set.device.snapshot()
        if (!s.connected) return MidiTooling.failJson("not connected; call fm1_connect first", "not_connected")
        val ms = args.ms.coerceIn(50, 3000)
        set.device.drainMidiIn() // drop stale messages from before the listen window
        val collected = ArrayList<MidiInMessage>()
        var waited = 0
        while (waited < ms) {
            val step = minOf(ms - waited, 100)
            delay(step.toLong())
            waited += step
            collected += set.device.drainMidiIn()
        }
        return buildJsonObject {
            put("ok", true)
            put("listenedMs", ms)
            put("count", collected.size)
            putJsonArray("messages") {
                for (m in collected) addJsonObject {
                    put("kind", m.kind)
                    if (m.channel != null) put("channel", m.channel)
                    if (m.data1 != null) put("data1", m.data1)
                    if (m.data2 != null) put("data2", m.data2)
                    putJsonArray("bytes") { for (b in m.bytes) add(b) }
                }
            }
            put(
                "note",
                "Raw MIDI IN (channel/realtime); SysEx не включён. TRS у FM-1 — только MIDI IN; USB-MIDI IN/OUT. " +
                    "Пустой список не доказывает, что устройство ничего не получило, если оно играло само.",
            )
        }.toString()
    }
}