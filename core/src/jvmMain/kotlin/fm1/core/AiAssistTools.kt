package fm1.core

import ai.koog.agents.core.tools.ToolArgs
import ai.koog.agents.core.tools.annotations.LLMDescription
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Stage 7 (beta.14): live AI-assist of a LOOM-8 track — the chat side of the AI v2 protocol
 * (ASSIST / FEED PHRASE / CLOCK / STOP / UNDO batch). The phone generates the next phrases ahead
 * of the transport and the FM-1 swaps them at the track's bar boundary.
 *
 * User scenarios this tool answers:
 *  - «включи live-assist на дорожке 2 Drums Edge» → action=start, trk=1, model=drumsedge, confirm=true
 *  - «выключи» → action=stop (soft, safe — the track keeps the last phrase)
 *  - «замени модель» → action=model, trk=1, model=midimus-v2, confirm=true
 */
@Serializable
data class Fm1AiAssistArgs(
    @property:LLMDescription("start | stop | status | model | undo. Default = status (read-only).")
    val action: String = "status",
    @property:LLMDescription("Zero-based track 0..7 (дорожка 2 = 1); -1 = активный трек FM-1.")
    val trk: Int = -1,
    @property:LLMDescription("Модель, выбранная ВРУЧНУЮ: drumsedge (по умолчанию) или midimus-v2. Автовыбора нет.")
    val model: String = "drumsedge",
    @property:LLMDescription("continuation (по умолчанию) | variation — как продолжать предыдущую фразу (живой контекст).")
    val mode: String = "continuation",
    @property:LLMDescription("Тактов на фразу: 2..4.")
    val bars: Int = 2,
    @property:LLMDescription("replace (по умолчанию: фраза = паттерн) | queue (фраза дописывается в конец).")
    val policy: String = "replace",
    @property:LLMDescription("Сколько фраз держать впереди (1..3) = буфер 2–6 тактов.")
    val ahead: Int = 2,
    @property:LLMDescription("Базовый seed контекста (0 = каждый раз новый рисунок внутри потока).")
    val seed: Long = 0L,
    @property:LLMDescription("Стиль Drums Edge (rock, funk, jazz, latin, hiphop, soul...).")
    val style: String = "rock",
    @property:LLMDescription("Темп подсказки для пустой дорожки (40..240).")
    val bpm: Int = 120,
    @property:LLMDescription("Drums Edge heat 0.1..2.0.")
    val heat: Double = DrumsEdge.DEFAULT_HEAT,
    @property:LLMDescription("Drums Edge fill.")
    val fill: Boolean = false,
    @property:LLMDescription("action=undo: сколько фраз откатить (0 = все, до 8).")
    val count: Int = 0,
    @property:LLMDescription("false (по умолчанию) = только план; true = выполнить (start/model требуют подтверждения).")
    val confirm: Boolean = false,
) : ToolArgs

@LLMDescription(
    "Live AI-assist дорожки на LOOM-8 (AI v2: ASSIST ON/OFF + FEED PHRASE + CLOCK + STOP + UNDO batch): "
        + "модель на телефоне вперёд генерирует фразы, а FM-1 сама подменяет паттерн на границе такта. "
        + "Действия: start (нужен confirm=true) — включить assist на дорожке с выбранной вручную моделью (drumsedge | midimus-v2); "
        + "model (confirm=true) — заменить модель на ходу; stop — мягко выключить (безопасно, дорожка остаётся с последней фразой); "
        + "status — состояние буфера/очереди; undo — откатить последние AI-фразы пачкой. USB-MIDI, прошивка AI v2 (build 3)."
)
class Fm1AiAssistTool(set: AssistantToolSet) : AssistantArgsTool<Fm1AiAssistArgs>(set) {
    override val argsSerializer: KSerializer<Fm1AiAssistArgs> = Fm1AiAssistArgs.serializer()
    override val name: String = "fm1_ai_assist"
    override val description: String =
        "Live AI-assist дорожки (AI v2): start/model/stop/status/undo. Живой поток фраз вперёд по тактам; " +
            "повторное подтверждение для start и model, stop — безопасная мягкая остановка."

    override fun summary(args: Fm1AiAssistArgs): String = buildString {
        append("{\"action\":\"").append(args.action.trim().lowercase()).append("\"")
        append(",\"trk\":").append(args.trk)
        append(",\"model\":\"").append(args.model.trim().lowercase()).append("\"")
        append(",\"mode\":\"").append(args.mode.trim().lowercase()).append("\"")
        append(",\"bars\":").append(args.bars).append(",\"policy\":\"").append(args.policy.trim().lowercase()).append("\"")
        append(",\"ahead\":").append(args.ahead).append(",\"seed\":").append(args.seed)
        append(",\"confirm\":").append(args.confirm).append("}")
    }

    private fun config(args: Fm1AiAssistArgs): LiveAssistConfig {
        val modelId = args.model.trim().lowercase().replace("_", "-").ifBlank { MidiLoopModels.DRUMS_EDGE }
        val pol = if (args.policy.trim().lowercase().startsWith("q")) AiProtocol.POLICY_QUEUE else AiProtocol.POLICY_REPLACE
        return LiveAssistConfig(
            trk = args.trk.coerceIn(-1, 7),
            modelId = modelId,
            mode = LoopMode.parse(args.mode) ?: LoopMode.CONTINUATION,
            bars = args.bars.coerceIn(2, 4),
            policy = pol,
            ahead = args.ahead.coerceIn(1, AiProtocol.MAX_ASSIST_SLOTS - 1),
            seed = args.seed,
            style = args.style.trim().ifBlank { "rock" },
            bpm = args.bpm.coerceIn(40, 240),
            heat = args.heat.coerceIn(DrumsEdge.HEAT_MIN, DrumsEdge.HEAT_MAX),
            fill = args.fill,
        )
    }

    private fun statusJson(st: LiveAssistStatus) = buildJsonObject {
        put("on", st.on)
        put("trk", st.trk)
        put("model", st.modelId)
        put("mode", st.mode)
        put("bars", st.bars)
        put("policy", if (st.policy == AiProtocol.POLICY_QUEUE) "queue" else "replace")
        put("ahead", st.ahead)
        put("buffer_bars", st.bufferBars)
        put("bar", st.bar)
        put("playing", st.playing)
        put("staged", st.staged)
        put("queued", st.queued)
        put("generated", st.generated)
        put("applied", st.applied)
        put("dropped", st.dropped)
        put("lag", st.lag)
        put("lag_count", st.lagCount)
        put("missed", st.missed)
        put("phrases", st.phrases)
        put("applied_slot", st.appliedSlot)
        put("applied_bar", st.appliedBar)
        put("next_bar", st.nextBar)
        st.lastError?.let { put("last_error", it) }
    }

    private fun unavailable(caps: AiProtocol.AiCaps?, err: String): String = buildJsonObject {
        put("ok", false)
        put("status", "unsupported")
        put("fallback", true)
        put("error", err)
        put("need", "LOOM-8 AI v2 (build 3): ASSIST ON/OFF, FEED PHRASE, CLOCK, STOP, UNDO batch — USB-MIDI")
        if (caps != null) {
            put("caps_version", caps.version)
            put("caps_build", caps.build)
            put("caps_ops", caps.ops)
        }
        put("fallback_actions", buildJsonArray { add("fm1_ai_append"); add("fm1_ai_develop"); add("fm1_midi_loop_play") })
        put("message", "$err. Без live-assist: fm1_ai_develop (одна фраза, подтверждаемая) или fm1_midi_loop_play. Дорожка не изменена.")
    }.toString()

    override suspend fun run(args: Fm1AiAssistArgs): String {
        val action = args.action.trim().lowercase().ifBlank { "status" }
        val snap = runCatching { set.device.snapshot() }.getOrNull()
        if (snap != null && !snap.connected) {
            return buildJsonObject { put("ok", false); put("error", "FM-1 не подключён: сначала fm1_connect (AI v2 работает по USB)"); put("fallback", true) }.toString()
        }
        val svc = set.liveAssistService

        if (action == "status") {
            val capsRes = AiClient.caps(set.device)
            val caps = capsRes.caps
            return buildJsonObject {
                put("ok", true)
                put("action", "status")
                put("live_assist", statusJson(svc.status))
                if (caps == null) {
                    put("works", false)
                    put("error", capsRes.error ?: AI_UNAVAILABLE)
                } else {
                    put("works", caps.hasLiveAssist)
                    putJsonObject("caps") {
                        put("label", caps.versionLabel()); put("build", caps.build); put("ops", caps.ops)
                        put("assist", caps.hasAssist); put("feed", caps.hasFeed); put("clock", caps.hasClock)
                        put("stop", caps.hasStop); put("undo_batch", caps.hasUndoBatch)
                        put("max_slots", AiProtocol.MAX_ASSIST_SLOTS); put("max_events", AiProtocol.MAX_ASSIST_EVENTS)
                    }
                }
                put("hint", "Действия: start (confirm=true) · model (confirm=true) · stop · undo")
            }.toString()
        }

        if (action == "stop") {
            val r = svc.stop()
            return buildJsonObject {
                put("ok", r.ok)
                put("action", "stop")
                put("message", r.message)
                if (r.error != null) put("error", r.error)
                put("live_assist", statusJson(r.status))
                put("safe", true)
                put("note", "Мягкая остановка: слоты-фразы сброшены, паттерн дорожки не тронут — играет последняя фраза. STOP/UNDO не нужен.")
            }.toString()
        }

        if (action == "undo") {
            val r = svc.undoBatch(args.count.coerceIn(0, 8))
            return buildJsonObject {
                put("ok", r.ok)
                put("action", "undo")
                put("status_code", r.status)
                put("undone", r.undone)
                put("trk", r.trk)
                put("old_length", r.oldLength)
                put("phrases", r.phrases)
                if (!r.ok) put("error", r.error ?: AiProtocol.errName(r.status))
                if (r.ok) put("message", "UNDO пачкой: откачено фраз ${r.undone}, длина ${r.oldLength} шагов, AI-фраз осталось ${r.phrases}")
                if (r.status == AiProtocol.ERR_NOTFOUND) put("note", "UNDO-стек AI пуст — откатывать нечего")
            }.toString()
        }

        if (action != "start" && action != "model") {
            return buildJsonObject { put("ok", false); put("error", "неизвестное действие '$action': start | stop | status | model | undo") }.toString()
        }

        // start / model: CAPS + plan + confirm
        val capsRes = AiClient.caps(set.device)
        val caps = capsRes.caps
        if (caps == null) {
            val err = capsRes.error ?: AI_UNAVAILABLE
            return if (err.contains("USB", ignoreCase = true)) {
                buildJsonObject { put("ok", false); put("status", "ble_only"); put("fallback", true); put("error", BLE_AI_UNAVAILABLE); put("message", "$BLE_AI_UNAVAILABLE. $AI_FALLBACK_HINT") }.toString()
            } else unavailable(null, err)
        }
        if (!caps.hasLiveAssist) return unavailable(caps, "прошивка не поддерживает live-assist (${caps.versionLabel()})")

        val cfg0 = config(args)
        if (action == "model") {
            val cur = svc.status
            if (!cur.on) {
                return buildJsonObject {
                    put("ok", false); put("error", "live-assist не включён — сначала action=start")
                    put("live_assist", statusJson(cur))
                }.toString()
            }
        }
        if (cfg0.modelId != MidiLoopModels.DRUMS_EDGE && cfg0.modelId != MidiLoopModels.MIDIMUS_V2) {
            return buildJsonObject { put("ok", false); put("error", "модель '${cfg0.modelId}' не поддерживается: выбери вручную drumsedge или midimus-v2") }.toString()
        }
        val trkTxt = if (cfg0.trk < 0) "активный трек" else "T${cfg0.trk + 1}"
        if (!args.confirm) {
            return buildJsonObject {
                put("ok", true); put("plan", true); put("confirm_required", true)
                put("action", action)
                put("live_assist", statusJson(svc.status))
                put("would", if (action == "start") "включить live-assist" else "заменить модель на ${cfg0.modelLabel}")
                put("trk", cfg0.trk)
                put("model", cfg0.modelId); put("model_label", cfg0.modelLabel)
                put("mode", cfg0.mode.id); put("bars", cfg0.barsClamped); put("ahead", cfg0.aheadClamped)
                put("buffer_bars", cfg0.bufferBars)
                put("policy", if (cfg0.policy == AiProtocol.POLICY_QUEUE) "queue" else "replace")
                put("targets", buildJsonArray {
                    add("Трек $trkTxt: фразы по ${cfg0.barsClamped} такта, впереди ${cfg0.aheadClamped} (буфер ${cfg0.bufferBars} такта), политика ${if (cfg0.policy == AiProtocol.POLICY_QUEUE) "queue" else "replace"}")
                    add("Модель: ${cfg0.modelLabel} (выбрана вручную, без автовыбора)")
                    add("Паттерн трека будет заменяться на границе каждого такта; последнюю фразу можно откатить (fm1_ai_assist action=undo, пачкой) или выключить без потери (action=stop)")
                })
                put("hint", "План без записи. Подтверди confirm=true (в чате — кнопка «Подтвердить»).")
            }.toString()
        }
        if (action == "model") {
            val r = svc.setModel(cfg0)
            return buildJsonObject {
                put("ok", r.ok)
                put("action", "model")
                put("message", r.message)
                if (r.error != null) put("error", r.error)
                put("live_assist", statusJson(r.status))
            }.toString()
        }
        val r = svc.start(cfg0)
        return buildJsonObject {
            put("ok", r.ok)
            put("action", "start")
            put("message", r.message)
            if (r.error != null) put("error", r.error)
            put("live_assist", statusJson(r.status))
            put("undo", "fm1_ai_assist action=undo (пачкой) или fm1_ai_undo (последняя фраза)")
            put("safe_stop", "fm1_ai_assist action=stop — мягко, паттерн остаётся с последней фразой")
            putJsonObject("caps") { put("label", caps.versionLabel()); put("build", caps.build); put("ops", caps.ops) }
        }.toString()
    }
}
