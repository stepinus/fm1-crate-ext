package fm1.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/** How much damage a tool call can do on the FM-1. */
enum class ToolClass {
    /** Only reads the device, the manuals or local files; never changes FM-1 state. */
    READ,
    /** Changes the FM-1, but the previous state can be restored from a snapshot or is not data loss. */
    REVERSIBLE,
    /** Can overwrite/erase user data (patterns, scenes, projects, bank, slots, preset edits). */
    DESTRUCTIVE,
}

/**
 * Safety registry over every assistant tool: classification (read/reversible/destructive), which
 * calls actually mutate, and what they touch. The tool gate ([AssistantToolSet.track]) refuses to
 * run a destructive call until the user pressed «Подтвердить» on the plan card, so no destructive
 * tool is reachable from the model without the dialog.
 */
object ToolSafety {
    val READ: Set<String> = linkedSetOf(
        "fm1_status", "fm1_events", "fm1_connect", "fm1_disconnect", "fm1_wait", "fm1_release_all",
        "fm1_lcp_status", "fm1_lcp_get_state", "fm1_lcp_menu", "fm1_lcp_param_options",
        "fm1_lcp_drum_steps", "fm1_lcp_track_steps", "fm1_lcp_project_list",
        "fm1_bank_info", "fm1_bank_read", "fm1_bank_list_staged",
        "fm1_template_list", "fm1_template_plan",
        "fm1_audio_analyze", "review_audio",
        "fm1_generated_library",
        "fm1_manual_outline", "fm1_manual_read", "fm1_manual_search",
        // stage 4: SHRUB listen only reads what came in over MIDI IN
        "shrub_listen",
        // stage 5: AI v1 TRACK INFO/CAPS only reads the device
        "fm1_ai_track_info",
        // stage 6: GET PHRASE reads the active track; A/B diff only reads the local library
        "fm1_ai_get_phrase", "fm1_ai_ab_diff",
    )

    /** Live MIDI loop playback and local loop generation: no stored FM-1 data changes. */
    val REVERSIBLE: Set<String> = linkedSetOf(
        "fm1_midi_loop_generate", "fm1_midi_loop_play", "fm1_midi_loop_stop",
        // stage 4 (beta.11): SHRUB live control (CC, NRPN, PC, transport, SEQ/DRUM/macros, clock, playing notes).
        // None of these writes stored data: transport/REC only matter when notes are recorded, and the
        // recording path is `shrub_arrangement action=record` (DESTRUCTIVE, needs confirm=true).
        "shrub_cc", "shrub_nrpn", "shrub_program", "shrub_transport",
        "shrub_seq_select", "shrub_drum_pattern", "shrub_macro", "shrub_clock",
        // stage 5 (beta.12): UNDO LAST removes only the last AI-appended phrase and restores the
        // previous pattern length (the inverse of the confirmed APPEND PHRASE).
        "fm1_ai_undo",
    )

    val DESTRUCTIVE: Set<String> = linkedSetOf(
        // overwrite/restore of projects, bank, slots
        "fm1_template_apply", "fm1_bank_commit",
        // patterns, scenes, clip paste
        "fm1_lcp_pattern_clear", "fm1_lcp_pattern_clone", "fm1_lcp_clip_paste",
        "fm1_lcp_scene_clear", "fm1_lcp_scene_create",
        // projects and song
        "fm1_lcp_project_save", "fm1_lcp_project_load",
        "fm1_lcp_song_edit_slot", "fm1_lcp_song_action",
        // preset/slot changes (unsaved sound edits are lost)
        "fm1_lcp_preset_step",
        // generic SEL row / yes-no answers (rows can save, reset or replace)
        "fm1_lcp_menu_action", "fm1_lcp_confirm",
        // step recording overwrites the pattern
        "fm1_midi_record_steps",
        // stage 3: bank commit + KIT_PUT (kit K1..K8 overwritten) from generated pads
        "fm1_kit_build",
        // stage 4: recording a SHRUB arrangement into a track (REC CC 9 → notes → REC off) overwrites that track
        "shrub_arrangement",
        // stage 5: APPEND PHRASE grows a pattern (new steps/len) and changes project data; confirm required
        "fm1_ai_append",
        // stage 6: develop writes the continuation/variation into the track via APPEND PHRASE (confirm=true, target=device)
        "fm1_ai_develop",
        // stage 7: live assist replaces the track's pattern at every bar boundary while it runs
        // (start/model need confirm=true; stop/status/undo are not mutating and go straight through)
        "fm1_ai_assist",
    )

    fun classOf(tool: String): ToolClass = when (tool) {
        in DESTRUCTIVE -> ToolClass.DESTRUCTIVE
        in READ -> ToolClass.READ
        in REVERSIBLE -> ToolClass.REVERSIBLE
        else -> ToolClass.REVERSIBLE
    }

    private val json = Json { ignoreUnknownKeys = true }

    fun parseObj(argsJson: String): JsonObject? = runCatching {
        json.parseToJsonElement(argsJson.ifBlank { "{}" }) as? JsonObject
    }.getOrNull()

    private fun JsonObject.bool(name: String): Boolean? = (this[name] as? JsonPrimitive)?.booleanOrNull
    private fun JsonObject.int(name: String): Int? = (this[name] as? JsonPrimitive)?.let { it.content.toIntOrNull() }
    private fun JsonObject.str(name: String): String? = (this[name] as? JsonPrimitive)?.let { if (it.isString) it.content else null }

    /**
     * True when this call would change FM-1 data. Plan-only calls (`confirm=false`,
     * `allowReplace=false`, `allowDiscard=false`, `overwrite=false`) are not destructive and go
     * straight through: the tools answer them with a plan and write nothing.
     */
    fun wouldMutate(tool: String, argsJson: String): Boolean {
        if (classOf(tool) != ToolClass.DESTRUCTIVE) return false
        val o = parseObj(argsJson) ?: return true
        return when (tool) {
            "fm1_template_apply", "fm1_bank_commit", "fm1_midi_record_steps", "fm1_lcp_song_action", "fm1_kit_build" ->
                o.bool("confirm") == true
            "fm1_lcp_project_save" -> o.bool("allowReplace") == true
            "fm1_lcp_project_load" -> o.bool("allowDiscard") == true || o.bool("allowCreate") == true
            "fm1_lcp_pattern_clone" -> o.bool("overwrite") == true
            "fm1_lcp_confirm" -> o.bool("yes") == true
            // SHRUB: only recording into a track mutates device data; build/play/export are local/live.
            "shrub_arrangement" -> o.str("action")?.trim()?.lowercase() == "record" && o.bool("confirm") == true
            // AI v1: confirm=false is a plan (CAPS + TRACK INFO only); confirm=true writes via APPEND PHRASE
            "fm1_ai_append" -> o.bool("confirm") == true
            // stage 6: develop is a plan/A-B diff until confirm=true; target=library only saves locally
            "fm1_ai_develop" -> o.bool("confirm") == true && (o.str("target") ?: "device").trim().lowercase() != "library"
            // stage 7: live assist — start/model change the track's pattern at every bar boundary and
            // need confirm=true; stop is the safe soft end; status/undo never extend the mutation.
            "fm1_ai_assist" -> when ((o.str("action") ?: "status").trim().lowercase()) {
                "stop", "status", "undo" -> false
                "start", "model" -> o.bool("confirm") == true
                else -> true
            }
            else -> true
        }
    }

    /** What a destructive call touches, in words (shown on the «План → Подтвердить» card). */
    fun targets(tool: String, argsJson: String, snap: DeviceSnapshot? = null): List<String> {
        val o = parseObj(argsJson) ?: JsonObject(emptyMap())
        fun trkLabel(t: Int): String = if (t < 0) "активный трек" + (snap?.track?.let { " (T${it + 1})" } ?: "") else "T${t + 1}"
        return when (tool) {
            "fm1_template_apply" -> listOf(
                "Слот 1 проекта (полная замена .loom8: паттерны, сцены, проект, пресеты слота 1)",
                "Слоты 2, 3 и пользовательские пресеты не трогаются",
            )
            "fm1_bank_commit" -> listOf(
                "Сэмпл-банк целиком: все 32 слота пересобираются и перезаписываются",
                "Слоты, не вошедшие в план, будут пустыми",
            )
            "fm1_lcp_pattern_clear" ->
                listOf("Паттерн P${(o.int("pat") ?: 0) + 1} на треке ${trkLabel(o.int("trk") ?: -1)} — все шаги стираются")
            "fm1_lcp_pattern_clone" ->
                listOf("Паттерн P${(o.int("dst") ?: 0) + 1} на треке ${trkLabel(o.int("trk") ?: -1)} перезаписывается копией P${(o.int("src") ?: 0) + 1}")
            "fm1_lcp_clip_paste" -> listOf("Шаги целевого паттерна перезаписываются вставкой из буфера")
            "fm1_lcp_scene_clear" -> listOf("Сцена ${(o.int("scene") ?: 0) + 1} — содержимое сцены стирается")
            "fm1_lcp_scene_create" -> listOf("Сцена ${(o.int("scene") ?: 0) + 1} создаётся/перезаписывается")
            "fm1_lcp_project_save" -> listOf("Слот проекта ${o.int("slot") ?: 0} (на FM-1 он перезаписывается этим проектом)")
            "fm1_lcp_project_load" -> listOf("Текущий проект заменяется проектом из слота ${o.int("slot") ?: 0}; несохранённые изменения теряются")
            "fm1_lcp_song_edit_slot" -> listOf("Слот сонга ${o.int("slot") ?: 0} (сцена/такты/loop)")
            "fm1_lcp_song_action" -> listOf("Song: действие «${o.str("action") ?: "?"}»")
            "fm1_lcp_preset_step" -> listOf("Пресет текущего трека меняется (${if ((o.int("dir") ?: 1) >= 0) "+" else "−"}1); несохранённые правки звука теряются")
            "fm1_lcp_menu_action" -> listOf("Пункт SEL-меню «${o.str("rowName") ?: o.str("row") ?: "?"}»" + (if ((o.int("opt") ?: -1) >= 0) " → вариант ${o.int("opt")}" else ""))
            "fm1_lcp_confirm" -> listOf("Ответ YES на открытый вопрос FM-1 (может стереть/заменить данные)")
            "fm1_midi_record_steps" -> listOf("Запись шагов на трек ${trkLabel(o.int("trk") ?: 0)} — паттерн перезаписывается")
            "fm1_kit_build" -> listOf(
                "Сэмпл-банк: пересобирается целиком с падами кита «${o.str("name") ?: "GenKit"}» (fm1_bank_commit)",
                "Кит K${(o.int("slot") ?: 0) + 1} на FM-1 перезаписывается (KIT_PUT + KIT_GET)",
            )
            "fm1_midi_loop_generate" -> listOf("Локальный MIDI-луп: ${o.str("model") ?: "модель?"} (${o.int("bars") ?: 4} такта, seed ${o.int("seed") ?: 0}) — FM-1 не меняется")
            "fm1_midi_loop_play" -> listOf("Живые MIDI-ноты на FM-1 (канал ${o.int("channel") ?: 13}) — данные FM-1 не меняются")
            "fm1_midi_loop_stop" -> listOf("Остановка отправки нот (note-off)")
            "shrub_arrangement" -> listOf(
                "SHRUB: запись в выбранную дорожку через REC (CC 9) — нота за нотой, поверх текущего содержимого дорожки",
                "Прежние ноты дорожки SHRUB не восстанавливаются (откат LCP тут не работает; спасает только сохранённый пресет/проект на SHRUB)",
                "Требуется REC NOTES = ON на устройстве; дорожка: ${o.str("track")?.takeIf { it.isNotBlank() } ?: "активная"}",
            )
            "fm1_ai_append" -> listOf(
                "Трек " + trkLabel(o.int("trk") ?: -1) + ": в конец паттерна добавляется фраза " + (o.int("bars") ?: 2) + " такта (" + ((o.int("bars") ?: 2) * 16) + " шагов), старые шаги сохраняются",
                "Источник: " + (o.str("loopId")?.takeIf { it.isNotBlank() }?.let { "луп " + it } ?: (o.str("model") ?: "drumsedge")) + "; события из генератора/лупа (Drums Edge → kit 1..11)",
                "Длина паттерна увеличивается; запись через AI v1 APPEND PHRASE (USB-MIDI); откат — UNDO LAST (fm1_ai_undo / кнопка «Откатить»)",
            )
            "fm1_ai_develop" -> {
                val mode = o.str("mode") ?: "continuation"
                val model = o.str("model") ?: "?"
                val tgt = (o.str("target") ?: "device").trim().lowercase()
                when (tgt) {
                    "mid" -> listOf(
                        "Локально: IMPORT-совместимый .mid («$model», режим $mode) + пара «исходник + развитие» в библиотеке лупов",
                        "Трек на FM-1 не меняется (SHRUB: загрузить .mid через IMPORT SEQ)",
                    )
                    "library" -> listOf(
                        "Только локальная библиотека лупов: пара «исходник + развитие» («$model», режим $mode)",
                        "FM-1 не меняется",
                    )
                    else -> listOf(
                        "Трек " + trkLabel(o.int("trk") ?: -1) + ": APPEND PHRASE добавляет развитие фразы (режим $mode, модель $model, " + (o.int("bars") ?: 2) + " такта) в конец паттерна",
                        "Длина паттерна увеличивается; исходная фраза остаётся, A/B-пара сохраняется в библиотеке",
                        "Запись через AI v1 APPEND PHRASE (USB-MIDI); без AI-форка/SHRUB — только .mid + библиотека; откат — UNDO LAST (fm1_ai_undo / «Откатить»)",
                    )
                }
            }
            "fm1_ai_assist" -> {
                val act = (o.str("action") ?: "status").trim().lowercase()
                val model = o.str("model") ?: "drumsedge"
                val bars = o.int("bars") ?: 2
                val ahead = o.int("ahead") ?: 2
                val trk = trkLabel(o.int("trk") ?: -1)
                when (act) {
                    "start" -> listOf(
                        "Live AI-assist на треке $trk: модель $model (выбрана вручную) будет заменять паттерн каждые $bars такта",
                        "Впереди держится $ahead фраз(ы) (буфер ${ahead * bars} такта); предыдущее содержимое паттерна при замене перезаписывается",
                        "AI v2 (ASSIST ON + FEED PHRASE): USB-MIDI; выключение — безопасное (fm1_ai_assist action=stop), откат — action=undo пачкой",
                    )
                    "model" -> listOf(
                        "Смена модели live-assist на $model: assist перезапускается на том же треке ($trk)",
                        "Фразы в слотах сбрасываются; последняя сыгранная фраза остаётся в паттерне",
                    )
                    else -> listOf("fm1_ai_assist $act")
                }
            }
            else -> listOf(tool)
        }
    }
}

/** Device reachability and firmware/transport profile: honest refusals instead of fake success. */
object Reachability {
    const val NOT_FOUND = "FM-1 не найден"
    const val NEEDS_USB = "нужен USB"
    const val WRONG_PROFILE = "не тот профиль прошивки"

    enum class Need {
        /** Any firmware over any transport (notes/start/stop). */
        ANY,
        /** LOOM-8 screen reader / LC remote (button, encoder, notes). */
        LOOM8_REMOTE,
        /** LOOM-8 Control LCP v1 (steps, tempo, patterns, scenes). */
        LCP,
        /** USB only: sample bank, .loom8 restore, full backup/read. */
        USB_ONLY,
        /** SHRUB over MIDI CC (no LCP, no bank). */
        MIDI_CC,
    }

    /**
     * Checks whether the current snapshot/profile can do [need]. Returns an honest message when it
     * cannot (device not connected, BLE transport for a USB-only operation, stock firmware for LCP)
     * or null when everything is in place.
     */
    fun check(snap: DeviceSnapshot, need: Need): String? {
        if (!snap.connected) return "$NOT_FOUND: подключи FM-1 по USB (или Bluetooth) и повтори"
        return when (need) {
            Need.ANY -> null
            Need.LOOM8_REMOTE -> if (snap.isX0x) "$WRONG_PROFILE: x0x/стоковая прошивка — кнопки/энкодеры не поддерживаются; нужна LOOM-8" else null
            Need.LCP -> if (snap.lcp) null
                else "$WRONG_PROFILE: LCP недоступен (${snap.lcpReason?.takeIf { it.isNotBlank() && it != "no_hello_reply" } ?: "нужна LOOM-8 Control 0.47"})"
            Need.USB_ONLY -> if (snap.transport.equals("ble", ignoreCase = true))
                "$NEEDS_USB: банк сэмплов и .loom8-restore по Bluetooth недоступны — подключи FM-1 по USB"
            else if (snap.transport.isBlank()) "$NOT_FOUND: USB-соединение отсутствует"
            else null
            Need.MIDI_CC -> if (snap.transport.isBlank()) "$NOT_FOUND: MIDI-транспорт недоступен" else null
        }
    }

    /** One-line status for the UI chip: what the current firmware × transport profile allows. */
    fun profileLine(snap: DeviceSnapshot): String {
        if (!snap.connected) return "$NOT_FOUND — офлайн-подготовка (мануалы, планы, шаблоны) доступна"
        val fw = when {
            snap.isLoom8 -> "LOOM-8" + (if (snap.version.isNotBlank()) " ${snap.version}" else "")
            snap.isX0x -> "x0x (stock)"
            snap.firmware.isNotBlank() -> snap.firmware
            else -> "FM-1"
        }
        val lcp = if (snap.lcp) "LCP v1" else "без LCP"
        val ble = snap.transport.equals("ble", ignoreCase = true)
        return "$fw · ${if (ble) "BLE" else "USB"} · $lcp · банк/restore: ${if (ble) "только USB" else "доступны"}"
    }
}

/**
 * Auto-snapshot taken before every destructive call: the device snapshot (screen/firmware/page)
 * plus the LCP state (transport, tempo, scene, selected track, pattern per track, params).
 * «Откатить» re-applies that LCP state; data the protocol cannot rewrite (pattern steps after
 * clear, the sample bank after commit, slot 1 after a .loom8 restore) is reported honestly.
 */
data class SafetySnapshot(
    val snapshot: DeviceSnapshot,
    val lcp: LcpState = LcpState(),
    val takenAt: Long = 0,
    /** Stage 5: the last destructive call was an AI v1 APPEND PHRASE — «Откатить» runs UNDO LAST. */
    val aiUndo: Boolean = false,
) {
    val lcpAvailable: Boolean get() = lcp.available

    fun summary(): String {
        val parts = ArrayList<String>()
        if (aiUndo) parts += "AI v1: откат через UNDO LAST"
        val t = lcp.transport
        if (t != null) parts += "темп ${t.bpmX10 / 10.0}"
        lcp.scene?.let { parts += "сцена ${it.active + 1}" }
        lcp.selected?.let { parts += "трек T${it.instTrk + 1}" }
        lcp.patterns?.pat?.let { pats ->
            val used = pats.mapIndexedNotNull { i, pat -> if (pat >= 0) "T${i + 1}:P${pat + 1}" else null }
            if (used.isNotEmpty()) parts += "паттерны ${used.joinToString(" ")}"
        }
        if (!lcp.available) parts += "LCP не активен — откат по LCP невозможен"
        return parts.joinToString(" · ").ifBlank { "снимок устройства без LCP-состояния" }
    }

    /** Re-applies the snapshot over LCP; returns a human-readable result. */
    suspend fun restore(device: AssistantDevice): String {
        if (aiUndo) {
            val r = AiClient.undo(device)
            return if (r.ok) "Откат AI выполнен: UNDO LAST — трек T${r.trk + 1}, паттерн P${r.pat + 1}, длина ${r.oldLength} шагов, фраз осталось ${r.phrases}"
            else "Откат AI не удался: ${r.error ?: AiProtocol.errName(r.status)} (UNDO LAST)"
        }
        if (!lcp.available) {
            return "Откат недоступен: LCP не был активен при снимке (снимок экрана/firmware сохранён: ${snapshot.firmware} ${snapshot.version.trim()})"
        }
        val done = ArrayList<String>()
        val failed = ArrayList<String>()
        suspend fun cmd(c: Int, a: IntArray, label: String) {
            val r = runCatching { device.lcpCommand(c, a, 700) }.getOrNull()
            if (r?.ok == true) done += label else failed += label + (r?.error?.let { ": $it" } ?: "")
        }
        val t = lcp.transport
        if (t != null) {
            cmd(Lcp.CMD_TRANSPORT_SET, LcpCmd.transportSet(if (t.play != 0) 1 else 0), if (t.play != 0) "транспорт play" else "транспорт stop")
            if (t.bpmX10 > 0) cmd(Lcp.CMD_TEMPO_SET, LcpCmd.tempoSet(t.bpmX10), "темп ${t.bpmX10 / 10.0}")
        }
        lcp.scene?.let { sc -> if (sc.active in 0..31) cmd(Lcp.CMD_SCENE_SELECT, LcpCmd.sceneSelect(sc.active, 2), "сцена ${sc.active + 1}") }
        lcp.patterns?.pat?.forEachIndexed { trk, pat ->
            if (trk in 0..13 && pat in 0..7 && lcp.tracks.containsKey(trk)) cmd(Lcp.CMD_PATTERN_SELECT, LcpCmd.patternSelect(trk, pat), "T${trk + 1}:P${pat + 1}")
        }
        lcp.selected?.let { sel -> cmd(Lcp.CMD_SELECT_TRACK, LcpCmd.selectTrack(sel.instTrk), "выбран трек T${sel.instTrk + 1}") }
        var params = 0
        for (p in lcp.params.values) {
            if (p.hi <= p.lo || p.value < p.lo || p.value > p.hi) continue
            // MASTER (pid 0) is a physical knob in 0..4096; leave it alone.
            if (p.pid == 0) continue
            val r = runCatching { device.lcpCommand(Lcp.CMD_PARAM_SET, LcpCmd.paramSet(p.trk, p.pid, p.value), 500) }.getOrNull()
            if (r?.ok == true) params++ else failed += "param ${p.trk}:${p.pid}"
        }
        if (params > 0) done += "параметров: $params"
        val head = if (done.isEmpty() && failed.isNotEmpty()) "Откат не удался" else "Откат выполнен"
        val tail = "шаги паттернов, банк и содержимое слота (.loom8) этим снимком не перезаписываются — если они менялись, проверь их вручную"
        return head + ": " + (if (done.isEmpty()) "нечего применять" else done.joinToString(", ")) +
            (if (failed.isNotEmpty()) "; не удалось: " + failed.joinToString(", ") else "") + ". " + tail
    }
}

/** The «План → Подтвердить» card shown for a destructive tool call before anything is written. */
data class DestructiveCard(
    val id: String,
    val tool: String,
    val argsJson: String,
    val targets: List<String>,
    val summary: String,
    val snapshot: SafetySnapshot? = null,
    val createdAt: Long = 0,
) {
    val confirmRequired: Boolean get() = true
    fun toJson(): String = buildString {
        append("{\"confirm_required\":true,\"card_id\":\"").append(id).append("\",\"tool\":\"").append(tool).append("\",")
        append("\"args\":").append(argsJson.ifBlank { "{}" }).append(",\"summary\":\"").append(jsonEscape(summary)).append("\",")
        append("\"targets\":[")
        targets.forEachIndexed { i, t -> if (i > 0) append(","); append("\"").append(jsonEscape(t)).append("\"") }
        append("],\"snapshot\":\"").append(jsonEscape(snapshot?.summary().orEmpty())).append("\",")
        append("\"message\":\"").append(jsonEscape("Ничего не изменено. Перед записью на FM-1 пользователь должен подтвердить план кнопкой «Подтвердить» (снимок состояния уже сделан для «Откатить»).")).append("\"}")
    }.toString()

    private fun jsonEscape(s: String): String = s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ").replace("\r", " ")
}
