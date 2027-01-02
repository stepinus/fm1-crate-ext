package fm1.core

import ai.koog.agents.core.tools.ToolArgs
import ai.koog.agents.core.tools.annotations.LLMDescription
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * Stage 5 (beta.12): LOOM-8 AI v1 tools — append a generated phrase to the active track, undo the
 * last append and read the track's AI info. USB-MIDI only; over BLE the tools answer honestly
 * BLE_AI_UNAVAILABLE. When a stock LOOM-8 does not answer CAPS the tools return an explicit
 * fallback plan (template / raw-MIDI loop / step record) instead of hanging.
 */
data class AiPhraseBuild(
    val loop: MidiLoop,
    val events: List<AiProtocol.AiEvent>,
    val drums: Boolean,
    val source: String,
)

object AiPhraseMapper {
    /** GM drum pitch (Drums Edge / Magenta classes) -> LOOM-8 kit sound 1..11. */
    fun drumKitKey(gmPitch: Int): Int? = when (gmPitch) {
        36 -> 1   // kick
        38 -> 2   // snare
        42 -> 3   // hat_closed -> hat
        39 -> 4   // clap
        46 -> 6   // hat_open -> tamb
        50 -> 7   // tom_high (high) -> (kit 7)
        41 -> 8   // tom_low -> cong
        45, 48 -> 9 // tom_mid/high -> tom
        43 -> 10  // low tom (GM 43) -> kit 10
        49 -> 11  // crash -> smpl
        51 -> 5   // ride -> shakr
        else -> null
    }

    /**
     * Inverse of [drumKitKey] for GET PHRASE: LOOM-8 kit sound 1..11 -> GM drum pitch, chosen so
     * `drumKitKey(kitPitch(k)) == k` for every k (round-trip: GET PHRASE -> context -> APPEND).
     */
    fun kitPitch(kitKey: Int): Int = when (kitKey) {
        1 -> 36; 2 -> 38; 3 -> 42; 4 -> 39; 5 -> 51; 6 -> 46
        7 -> 50; 8 -> 41; 9 -> 45; 10 -> 43; 11 -> 49
        else -> 36 + (kitKey.coerceIn(1, 11) - 1)
    }

    fun isDrumLoop(loop: MidiLoop): Boolean =
        loop.modelId.equals(MidiLoopModels.DRUMS_EDGE, ignoreCase = true) ||
            loop.parts.any { it.role.equals("drums", ignoreCase = true) }

    /**
     * Converts a MIDI loop to AI phrase events on the 16th-note grid of its bars. Drum loops map
     * GM pitches to kit sounds 1..11; melodic notes keep their MIDI pitch. Same step+key merges
     * with the louder velocity. Returns null when the loop has more than [maxEvents] events.
     */
    fun fromLoop(loop: MidiLoop, maxEvents: Int): AiPhraseBuild? {
        val bars = loop.bars.coerceIn(1, AiProtocol.MAX_BARS_DEFAULT)
        val steps = bars * 16
        val stepTicks = MidiLoop.PPQ * 4 / 16
        val drums = isDrumLoop(loop)
        val merged = LinkedHashMap<Int, AiProtocol.AiEvent>()
        for (part in loop.parts) for (n in part.notes) {
            val posRaw = ((n.startTick + stepTicks / 2) / stepTicks).toInt()
            if (posRaw !in 0 until steps) continue
            val key = if (drums) drumKitKey(n.pitch) ?: continue else n.pitch
            if (key !in 1..127) continue
            val vel = n.velocity.coerceIn(1, 127)
            val k = posRaw * 128 + key
            val old = merged[k]
            if (old == null || old.velocity < vel) merged[k] = AiProtocol.AiEvent(posRaw, key, vel)
        }
        val events = merged.values.sortedWith(compareBy<AiProtocol.AiEvent> { it.step }.thenBy { it.note })
        if (events.isEmpty() || events.size > maxEvents) return null
        return AiPhraseBuild(loop, events, drums, source = if (loop.id.isNotBlank()) "loop:${loop.id}" else loop.modelId.ifBlank { "loop" })
    }
}

@Serializable
data class Fm1AiAppendArgs(
    @property:LLMDescription("Zero-based track 0..7; -1 = active (selected) track. Must be a track with a pattern (not AUX).")
    val trk: Int = -1,
    @property:LLMDescription("Loop id from fm1_midi_loop_generate / the loop library. Empty = generate Drums Edge with the params below (model, bars, style, seed...).")
    val loopId: String = "",
    @property:LLMDescription("Model when loopId is empty: drumsedge (default) or midimus-v2 (needs the downloaded ONNX model).")
    val model: String = "drumsedge",
    @property:LLMDescription("Bars of the phrase: Drums Edge 2/4/8 (default 2). The phrase is appended after the current pattern.")
    val bars: Int = 2,
    @property:LLMDescription("Tempo for a generated Drums Edge phrase (40..240, default 120).")
    val bpm: Int = 120,
    @property:LLMDescription("Drums Edge style (rock, funk, jazz, latin, hiphop, soul, afrocuban, neworleans...).")
    val style: String = "rock",
    @property:LLMDescription("Seed for a generated Drums Edge phrase (same seed = same phrase).")
    val seed: Long = 1L,
    @property:LLMDescription("Drums Edge heat 0.1..2.0 (default 0.9).")
    val heat: Double = DrumsEdge.DEFAULT_HEAT,
    @property:LLMDescription("Drums Edge fill (default false).")
    val fill: Boolean = false,
    @property:LLMDescription("Start the phrase on the next bar boundary (round the current pattern length up to a multiple of 16).")
    val nextBar: Boolean = false,
    @property:LLMDescription("false (default) = only show the plan/diff; true = actually append (the tool is destructive and needs the «Подтвердить» card in production).")
    val confirm: Boolean = false,
) : ToolArgs

@LLMDescription(
    "Append a generated phrase (Drums Edge / a loop from the library) to the end of the active LOOM-8 track's pattern via AI v1 " +
        "(USB-MIDI only, LOOM-8 AI fork). Existing steps are kept; the phrase is written after them and survives save/reboot. " +
        "confirm=false returns a plan (current length -> new length, events, slots); confirm=true writes the phrase. " +
        "If the firmware does not answer CAPS the tool returns an explicit fallback (template / raw MIDI) instead of hanging."
)
class Fm1AiAppendTool(set: AssistantToolSet) : AssistantArgsTool<Fm1AiAppendArgs>(set) {
    override val argsSerializer: KSerializer<Fm1AiAppendArgs> = Fm1AiAppendArgs.serializer()
    override val name: String = "fm1_ai_append"
    override val description: String =
        "Append a Drums Edge/loop phrase to the active track pattern over the AI v1 SysEx protocol (CAPS + chunked APPEND PHRASE); " +
            "confirm=false = plan only, confirm=true = write. USB-MIDI only; honest fallback when CAPS is not answered."

    override fun summary(args: Fm1AiAppendArgs): String = buildString {
        append("{\"trk\":").append(args.trk)
        append(",\"loopId\":\"").append(args.loopId.replace("\\", "\\\\").replace("\"", "\\\"")).append("\"")
        append(",\"model\":\"").append(args.model.replace("\"", "\\\"")).append("\"")
        append(",\"bars\":").append(args.bars).append(",\"bpm\":").append(args.bpm)
        append(",\"style\":\"").append(args.style.replace("\"", "\\\"")).append("\"")
        append(",\"seed\":").append(args.seed)
        append(",\"nextBar\":").append(args.nextBar)
        append(",\"confirm\":").append(args.confirm).append("}")
    }

    private fun fallback(error: String): String = buildJsonObject {
        put("ok", false)
        put("status", "cap_unavailable")
        put("fallback", true)
        put("error", error)
        put("message", "$error. $AI_FALLBACK_HINT")
        put("fallback_actions", buildJsonArray {
            add("fm1_template_apply"); add("fm1_midi_loop_play"); add("fm1_midi_record_steps")
        })
        put("note", "AI v1 не отправлялся в паттерн. Ничего не изменено.")
    }.toString()

    private suspend fun buildPhrase(args: Fm1AiAppendArgs, maxEvents: Int): Pair<AiPhraseBuild?, String?> {
        val id = args.loopId.trim()
        if (id.isNotEmpty()) {
            val loop = Fm1MidiLoopPlayTool.resolveLoop(set, id)
                ?: return null to "луп '$id' не найден (сначала fm1_midi_loop_generate или укажи loopId)"
            val b = AiPhraseMapper.fromLoop(loop, maxEvents)
                ?: return null to "в лупе нет событий для AI-фразы (или событий > лимита $maxEvents)"
            return b to null
        }
        val modelId = args.model.trim().lowercase().replace("_", "-").ifBlank { MidiLoopModels.DRUMS_EDGE }
        val req = MidiLoopGenerateRequest(
            modelId = modelId, bars = args.bars, bpm = args.bpm, style = args.style.trim(),
            seed = args.seed, heat = args.heat.coerceIn(DrumsEdge.HEAT_MIN, DrumsEdge.HEAT_MAX), fill = args.fill,
        )
        val res = when (modelId) {
            MidiLoopModels.DRUMS_EDGE -> DrumsEdgeLoopModel.generate(req)
            MidiLoopModels.MIDIMUS_V2 -> {
                val gen = set.midiLoopGenerator
                if (gen == null) return null to "MidiMus-GPT v2 не подключена: доступен Drums Edge (model=drumsedge) или loopId из библиотеки"
                gen.generate(req)
            }
            else -> return null to "модель '$modelId' не поддерживается: доступны drumsedge, midimus-v2"
        }
        if (!res.ok || res.loop == null) return null to (res.error ?: "генерация лупа не удалась")
        val loop = res.loop.copy(
            id = "loop-" + java.util.UUID.randomUUID(),
            name = res.loop.name.ifBlank { "$modelId ${res.loop.bars} такта, ${res.loop.bpm} BPM, seed ${res.loop.seed}" },
            createdAt = System.currentTimeMillis(),
        )
        runCatching { set.loopLibrary?.save(loop) }
        set.rememberLoop(loop)
        val b = AiPhraseMapper.fromLoop(loop, maxEvents)
            ?: return null to "фраза пуста или событий > лимита $maxEvents (уменьши bars или выбери другой seed)"
        return b to null
    }

    override suspend fun run(args: Fm1AiAppendArgs): String {
        val snap = runCatching { set.device.snapshot() }.getOrNull()
        if (snap != null && !snap.connected) {
            return buildJsonObject { put("ok", false); put("error", "FM-1 не подключён: сначала fm1_connect (AI v1 работает по USB)"); put("fallback", true) }.toString()
        }
        val capsRes = AiClient.caps(set.device)
        val caps = capsRes.caps
        if (caps == null) {
            val err = capsRes.error ?: AI_UNAVAILABLE
            return if (err.contains("USB", ignoreCase = true)) {
                buildJsonObject { put("ok", false); put("status", "ble_only"); put("fallback", true); put("error", BLE_AI_UNAVAILABLE); put("message", "$BLE_AI_UNAVAILABLE. $AI_FALLBACK_HINT") }.toString()
            } else fallback(err)
        }
        if (!caps.hasAppend) return buildJsonObject { put("ok", false); put("status", "UNSUPPORTED"); put("error", "AI v${caps.version} не поддерживает APPEND PHRASE"); put("caps", caps.versionLabel()) }.toString()

        val phrase = buildPhrase(args, caps.maxEvents)
        if (phrase.first == null) return buildJsonObject { put("ok", false); put("error", phrase.second ?: "не удалось собрать фразу") }.toString()
        val build = phrase.first!!
        val loop = build.loop
        val bars = loop.bars
        if (bars > caps.maxBars) return buildJsonObject { put("ok", false); put("status", "NO SPACE"); put("error", "bars $bars > лимита прошивки ${caps.maxBars}") }.toString()
        val infoRes = AiClient.info(set.device, args.trk.coerceIn(-1, 7))
        if (!infoRes.ok || infoRes.info == null) {
            val st = infoRes.status
            val name = AiProtocol.errName(st)
            return if (st == AiProtocol.ERR_UNSUPPORTED || st == AiProtocol.ERR_STATE) {
                buildJsonObject { put("ok", false); put("status", name); put("error", "AI TRACK INFO: $name (нужен обычный трек с паттерном; AUX/без паттерна не поддерживается)") }.toString()
            } else fallback(infoRes.error ?: AI_UNAVAILABLE)
        }
        val info = infoRes.info
        val oldLen = info.length
        val start = if (args.nextBar) maxOf(16, (oldLen + 15) / 16 * 16) else oldLen
        val newLen = start + bars * 16
        if (newLen > 256) {
            return buildJsonObject {
                put("ok", false); put("status", "NO SPACE")
                put("error", "После добавления длина трека станет $newLen шагов (> 256). Укороти текущий паттерн или выбери фразу короче.")
                put("old_length", oldLen); put("new_length", newLen)
            }.toString()
        }
        val planJson = buildJsonObject {
            put("ok", true)
            put("plan", true)
            put("confirm_required", !args.confirm)
            put("trk", info.trk)
            put("pat", info.pat)
            put("old_length", oldLen)
            put("new_length", newLen)
            put("start_step", start)
            put("bars", bars)
            put("events", build.events.size)
            put("phrases_before", info.phrases)
            put("source", build.source)
            put("drums", build.drums)
            put("next_bar", args.nextBar)
            putJsonObject("caps") {
                put("ai", caps.versionLabel()); put("ops", caps.ops)
                put("max_events", caps.maxEvents); put("max_chunk", caps.maxChunk); put("max_bars", caps.maxBars)
            }
            put("slots", "T${info.trk + 1} P${info.pat + 1}: шаги $oldLen→$newLen (+$bars такта), старые шаги сохраняются")
            put("undo", "UNDO LAST (fm1_ai_undo) откатит добавленную фразу")
            put("hint", if (args.confirm) "Выполняю APPEND PHRASE..." else "План без записи. Подтверди confirm=true (в чате — кнопка «Подтвердить»).")
        }
        if (!args.confirm) return planJson.toString()

        val out = AiClient.append(set.device, caps, info.trk, bars, build.events, nextBar = args.nextBar)
        if (!out.ok) {
            return buildJsonObject {
                put("ok", false)
                put("status", AiProtocol.errName(out.status))
                put("code", out.status)
                put("error", out.error ?: AiProtocol.errName(out.status))
                put("chunks_sent", out.chunks)
                put("events_sent", out.events)
                if (out.timeout) put("timeout", true)
                put("fallback", out.timeout)
                if (out.timeout) put("message", "APPEND не ответил; проверь USB и AI-прошивку. $AI_FALLBACK_HINT")
            }.toString()
        }
        return buildJsonObject {
            put("ok", true)
            put("plan", false)
            put("trk", info.trk)
            put("pat", info.pat)
            put("old_length", oldLen)
            put("new_length", out.length)
            put("bars", bars)
            put("events", out.events)
            put("chunks", out.chunks)
            put("phrases", out.phrases)
            put("source", build.source)
            put("drums", build.drums)
            put("undo", "fm1_ai_undo")
            put("undo_message", "Откат: UNDO LAST (fm1_ai_undo) снимает добавленную фразу и возвращает длину $oldLen шагов")
            put("saved", "Паттерн изменён (autosave/.loom8 сохраняет фразу; перезагрузка её сохраняет)")
            put("caps", caps.versionLabel())
        }.toString()
    }
}

@Serializable
data class Fm1AiUndoArgs(
    @property:LLMDescription("Пусто/0 — по умолчанию; откатывает последнюю AI-фразу, добавленную через APPEND PHRASE (UNDO LAST).")
    val dummy: Int = 0,
) : ToolArgs

@LLMDescription("Undo the last phrase appended via LOOM-8 AI v1 (UNDO LAST): restores the previous pattern length and clears the appended steps.")
class Fm1AiUndoTool(set: AssistantToolSet) : AssistantArgsTool<Fm1AiUndoArgs>(set) {
    override val argsSerializer: KSerializer<Fm1AiUndoArgs> = Fm1AiUndoArgs.serializer()
    override val name: String = "fm1_ai_undo"
    override val description: String = "Undo the last LOOM-8 AI v1 APPEND PHRASE (UNDO LAST) over USB-MIDI."
    override fun summary(args: Fm1AiUndoArgs): String = "{}"

    override suspend fun run(args: Fm1AiUndoArgs): String {
        val capsRes = AiClient.caps(set.device)
        val caps = capsRes.caps
        if (caps == null) {
            val err = capsRes.error ?: AI_UNAVAILABLE
            return buildJsonObject {
                put("ok", false); put("status", "cap_unavailable"); put("fallback", true)
                put("error", err); put("message", "$err. $AI_FALLBACK_HINT")
                put("fallback_actions", buildJsonArray { add("fm1_lcp_pattern_clear"); add("fm1_midi_record_steps") })
            }.toString()
        }
        if (!caps.hasUndo) return buildJsonObject { put("ok", false); put("status", "UNSUPPORTED"); put("error", "AI v${caps.version} не поддерживает UNDO LAST") }.toString()
        val r = AiClient.undo(set.device)
        return buildJsonObject {
            put("ok", r.ok)
            put("status", AiProtocol.errName(r.status))
            put("code", r.status)
            if (!r.ok) {
                put("error", r.error ?: AiProtocol.errName(r.status))
                if (r.status == AiProtocol.ERR_NOTFOUND) put("message", "Нет AI-фразы для отката (UNDO LAST: стек пуст)")
            } else {
                put("trk", r.trk); put("pat", r.pat)
                put("old_length", r.oldLength); put("phrases", r.phrases)
                put("message", "UNDO LAST выполнен: трек T${r.trk + 1}, паттерн P${r.pat + 1}, длина ${r.oldLength} шагов, фраз осталось ${r.phrases}")
            }
        }.toString()
    }
}

@Serializable
data class Fm1AiTrackInfoArgs(
    @property:LLMDescription("Zero-based track 0..7; -1 = active (selected) track.")
    val trk: Int = -1,
) : ToolArgs

@LLMDescription("Read LOOM-8 AI v1 CAPS and TRACK INFO: AI version/build, supported operations, number of AI phrases, current pattern length, active track and slot.")
class Fm1AiTrackInfoTool(set: AssistantToolSet) : AssistantArgsTool<Fm1AiTrackInfoArgs>(set) {
    override val argsSerializer: KSerializer<Fm1AiTrackInfoArgs> = Fm1AiTrackInfoArgs.serializer()
    override val name: String = "fm1_ai_track_info"
    override val description: String = "Read LOOM-8 AI v1 capabilities (CAPS) and the track's AI phrase count / pattern length / active slot (TRACK INFO)."
    override fun summary(args: Fm1AiTrackInfoArgs): String = "{\"trk\":${args.trk}}"

    override suspend fun run(args: Fm1AiTrackInfoArgs): String {
        val capsRes = AiClient.caps(set.device)
        val caps = capsRes.caps
        if (caps == null) {
            val err = capsRes.error ?: AI_UNAVAILABLE
            return buildJsonObject {
                put("ok", false); put("status", "cap_unavailable"); put("fallback", true)
                put("error", err); put("message", "$err. $AI_FALLBACK_HINT")
                put("fallback_actions", buildJsonArray { add("fm1_midi_loop_play"); add("fm1_template_apply") })
            }.toString()
        }
        val infoRes = AiClient.info(set.device, args.trk.coerceIn(-1, 7))
        return buildJsonObject {
            put("ok", infoRes.ok)
            putJsonObject("caps") {
                put("ai_version", caps.version); put("build", caps.build)
                put("fw", "${caps.fwMajor}.${caps.fwMinor}"); put("label", caps.versionLabel())
                put("ops", caps.ops); put("ntrk", caps.ntrk); put("npat", caps.npat)
                put("max_events", caps.maxEvents); put("max_chunk", caps.maxChunk)
                put("max_bars", caps.maxBars); put("max_undo", caps.maxUndo)
                put("append", caps.hasAppend); put("undo", caps.hasUndo); put("track_info", caps.hasInfo)
                put("transport", "USB-MIDI only")
            }
            if (infoRes.ok && infoRes.info != null) {
                val i = infoRes.info
                put("trk", i.trk); put("pat", i.pat); put("phrases", i.phrases)
                put("length", i.length); put("active_trk", i.activeTrk); put("active_slot", i.activeSlot)
                put("ai_version", i.aiVersion); put("build", i.build)
            } else {
                put("status", AiProtocol.errName(infoRes.status))
                put("error", infoRes.error ?: AiProtocol.errName(infoRes.status))
            }
        }.toString()
    }
}
