package fm1.core

import ai.koog.agents.core.tools.ToolArgs
import ai.koog.agents.core.tools.annotations.LLMDescription
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.File

/**
 * Stage 6 (beta.13): continuation / variation of a phrase with A/B diff and safe writing.
 *
 *  - `fm1_ai_get_phrase` (READ): reads the active track's phrase with AI v1 `GET PHRASE` (chunked
 *    notes/length/channel/tempo/key/scale), or falls back to the local loop library / a `.mid` when
 *    there is no AI fork (stock LOOM-8, old fork, SHRUB, BLE).
 *  - `fm1_ai_develop` (DESTRUCTIVE): explicit mode (continuation | variation | new), explicit model
 *    choice (drumsedge | midimus-v2, never auto), source context (notes/BPM/key/scale/length/channel/seed),
 *    deterministic generation, A/B pair saved to the loop library; `confirm=true` writes the result
 *    with `APPEND PHRASE` on the AI fork, or exports an IMPORT-compatible `.mid` (SHRUB MIDI-only)
 *    / keeps it in the library when there is no fork.
 *  - `fm1_ai_ab_diff` (READ): «покажи, что изменилось» — the A/B diff of the last (or a given) pair.
 */
@Serializable
data class Fm1AiGetPhraseArgs(
    @property:LLMDescription("Zero-based track 0..7; -1 = active (selected) track. READ-only.")
    val trk: Int = -1,
    @property:LLMDescription("Fallback when the device has no AI fork (GET PHRASE unsupported/unavailable): loop id from the local library; empty = the last loop in the library.")
    val loopId: String = "",
) : ToolArgs

@LLMDescription(
    "Read the active LOOM-8 track's phrase with AI v1 GET PHRASE (chunked): notes (kit keys 1..11 on drum tracks, MIDI pitch on melodic), " +
        "pattern length/bars, channel/track, tempo, key/scale, phrase counter. READ-only and USB-only. " +
        "When the device has no AI fork (stock LOOM-8, old fork, SHRUB, BLE) falls back explicitly to the local loop library / .mid and says so."
)
class Fm1AiGetPhraseTool(set: AssistantToolSet) : AssistantArgsTool<Fm1AiGetPhraseArgs>(set) {
    override val argsSerializer: KSerializer<Fm1AiGetPhraseArgs> = Fm1AiGetPhraseArgs.serializer()
    override val name: String = "fm1_ai_get_phrase"
    override val description: String =
        "Read the active track's phrase over AI v1 GET PHRASE (notes, length, tempo, key/scale, channel); library/.mid fallback without the AI fork."
    override fun summary(args: Fm1AiGetPhraseArgs): String = "{\"trk\":${args.trk}}" + (if (args.loopId.isNotBlank()) ",\"loopId\":\"${args.loopId.replace("\"", "\\\"")}\"" else "") + "}"

    private fun libraryFallback(error: String, loopId: String): String {
        val lib = set.loopLibrary
        if (lib == null) {
            return buildJsonObject {
                put("ok", false); put("status", "cap_unavailable"); put("fallback", true)
                put("error", error); put("message", "$error. $AI_FALLBACK_HINT")
                put("fallback_actions", buildJsonArray { add("fm1_midi_loop_generate"); add("fm1_template_apply") })
            }.toString()
        }
        val loop = if (loopId.isNotBlank()) lib.load(loopId) else lib.lastLoopOrNull()
        if (loop == null) {
            return buildJsonObject {
                put("ok", false); put("status", "cap_unavailable"); put("fallback", true)
                put("error", error)
                put("message", "$error. В библиотеке лупов пока пусто — сгенерируй луп (fm1_midi_loop_generate) или импортируй .mid; " +
                    "затем GET PHRASE заменит последний луп библиотеки. $AI_FALLBACK_HINT")
                put("fallback_actions", buildJsonArray { add("fm1_midi_loop_generate"); add("fm1_midi_loop_import"); add("fm1_template_apply") })
            }.toString()
        }
        val ctx = LoopContext.fromLoop(loop, source = "library")
        set.lastSourceContext = ctx
        return buildJsonObject {
            put("ok", true)
            put("fallback", true)
            put("source", "library")
            put("status", "cap_unavailable")
            put("note", "$error — исходник взят из локальной библиотеки лупов: ${loop.name}")
            put("loop_id", loop.id)
            put("name", loop.name)
            put("bars", loop.bars)
            put("length", loop.bars * 16)
            put("bpm", loop.bpm)
            put("key", loop.key.ifBlank { ctx.key })
            put("scale", loop.scale.ifBlank { ctx.scale })
            put("drums", ctx.drums)
            put("channel", ctx.channel)
            put("seed", loop.seed)
            put("notes", loop.noteCount)
            put("events", buildJsonArray { for (e in ctx.gridEvents()) add(buildJsonObject { put("step", e.step); put("key", e.note); put("vel", e.velocity) }) })
            put("context", contextJson(ctx))
        }.toString()
    }

    override suspend fun run(args: Fm1AiGetPhraseArgs): String {
        val snap = runCatching { set.device.snapshot() }.getOrNull()
        if (snap == null || !snap.connected) {
            return buildJsonObject {
                put("ok", false); put("status", "offline"); put("fallback", true)
                put("error", "FM-1 не подключён: GET PHRASE читает трек с устройства; подключи FM-1 по USB (fm1_connect).")
                put("fallback_actions", buildJsonArray { add("fm1_midi_loop_generate"); add("fm1_midi_loop_import") })
            }.toString()
        }
        if (snap.isShrub) {
            return libraryFallback("SHRUB: AI v1 GET PHRASE недоступен (MIDI-only профиль) — используй .mid (EXPORT SEQ) или библиотеку", args.loopId)
        }
        val capsRes = AiClient.caps(set.device)
        val caps = capsRes.caps
        if (caps == null) {
            val err = capsRes.error ?: AI_UNAVAILABLE
            if (err.contains("USB", ignoreCase = true)) return libraryFallback(BLE_AI_UNAVAILABLE + " (AI v1 только USB)", args.loopId)
            return libraryFallback(err, args.loopId)
        }
        if (!caps.hasGetPhrase) {
            return libraryFallback("прошивка AI v${caps.version} build ${caps.build} не поддерживает GET PHRASE (нужен AI-форк build 2+)", args.loopId)
        }
        val trkArg = if (args.trk < 0) 0x7F else args.trk.coerceIn(0, 7)
        val p = AiClient.phrase(set.device, trkArg)
        if (!p.ok) {
            val name = AiProtocol.errName(p.status)
            if (p.timeout || p.status == AiProtocol.ERR_UNSUPPORTED) return libraryFallback("GET PHRASE: $name", args.loopId)
            return buildJsonObject {
                put("ok", false); put("status", name); put("code", p.status)
                put("error", p.error ?: name); put("chunks", p.chunks)
            }.toString()
        }
        val ctx = LoopContext.fromPhrase(p, track = p.trk)
        set.lastSourceContext = ctx
        return buildJsonObject {
            put("ok", true)
            put("source", "device")
            put("fallback", false)
            put("trk", p.trk); put("pat", p.pat); put("phrases", p.phrases)
            put("length", p.length); put("bars", ctx.bars); put("steps", ctx.steps)
            put("drums", p.drum); put("channel", p.trk)
            put("bpm", ctx.bpm); put("tempo", p.tempo)
            put("key", p.keyName); put("scale", p.scaleName)
            put("notes", p.events.size); put("chunks", p.chunks)
            put("events", buildJsonArray { for (e in p.events) add(buildJsonObject { put("step", e.step); put("key", e.note); put("vel", e.velocity) }) })
            put("context", contextJson(ctx))
            put("caps", caps.versionLabel())
            put("mode", "READ: ничего не изменено")
        }.toString()
    }
}

@Serializable
data class Fm1AiDevelopArgs(
    @property:LLMDescription("Zero-based track 0..7; -1 = active (selected) track. Used for GET PHRASE and APPEND PHRASE.")
    val trk: Int = -1,
    @property:LLMDescription("Режим, выбранный пользователем ЯВНО: \"continuation\" (продолжить фразу: следующие 2..8 тактов в том же контексте), \"variation\" (вариация исходной фразы: та же длина, ноты изменены) или \"new\" (новый луп). Автовыбора нет.")
    val mode: String = "continuation",
    @property:LLMDescription("Модель, выбранная пользователем ЯВНО: \"drumsedge\" (в APK) или \"midimus-v2\" (ONNX 48 МБ по требованию). Автовыбора нет.")
    val model: String,
    @property:LLMDescription("Такты для continuation/new: 2..8 (для variation — длина исходной фразы).")
    val bars: Int = 2,
    @property:LLMDescription("Seed (одинаковый вход и seed → тот же результат); -1 = взять seed исходника/0.")
    val seed: Long = -1L,
    @property:LLMDescription("Источник исходной фразы: \"device\" (GET PHRASE с FM-1), \"library:<id>\"/\"loop:<id>\" (луп из библиотеки), \"last\" (последний луп библиотеки). Пусто/device — с устройства, а без AI-форка — последний луп библиотеки.")
    val source: String = "device",
    @property:LLMDescription("Стиль (Drums Edge); пусто = из исходника.")
    val style: String = "",
    @property:LLMDescription("BPM; 0 = из контекста исходника.")
    val bpm: Int = 0,
    @property:LLMDescription("Тональность (MidiMus); пусто = из исходника.")
    val key: String = "",
    @property:LLMDescription("Лад (MidiMus); пусто = из исходника.")
    val scale: String = "",
    @property:LLMDescription("Промпт MidiMus (контекст фразы добавится сам); пусто = контекст исходника.")
    val prompt: String = "",
    @property:LLMDescription("Инструмент MidiMus; пусто = из исходника.")
    val instrument: String = "",
    @property:LLMDescription("Желаемое число нот MidiMus (по умолчанию 24).")
    val noteCount: Int = 24,
    @property:LLMDescription("Drums Edge heat 0.1..2.0; 0 = из исходника/0.9.")
    val heat: Double = 0.0,
    @property:LLMDescription("Drums Edge fill (по умолчанию false).")
    val fill: Boolean = false,
    @property:LLMDescription("Сохранить пару «исходник + развитие» в библиотеку лупов (переживает перезапуск). По умолчанию true.")
    val savePair: Boolean = true,
    @property:LLMDescription("Куда записать результат: \"device\" (APPEND PHRASE в тот же трек на AI-форке; без форка/SHRUB — .mid + библиотека), \"mid\" (IMPORT-совместимый .mid для SHRUB EXPORT/IMPORT SEQ + библиотека), \"library\" (только библиотека).")
    val target: String = "device",
    @property:LLMDescription("Начать APPEND PHRASE со следующего такта (flags bit0).")
    val nextBar: Boolean = false,
    @property:LLMDescription("false (по умолчанию) = план и A/B diff без записи; true = выполнить запись (в production — карточка «Подтвердить»).")
    val confirm: Boolean = false,
) : ToolArgs

@LLMDescription(
    "Develop an existing phrase: mode=continuation (next 2..8 bars in the same context) or variation (change the phrase itself) or new; " +
        "model is chosen explicitly by the user (drumsedge or midimus-v2, no auto-selection). Reads the source phrase with GET PHRASE (or the library/.mid fallback), " +
        "generates deterministically (same input+seed = same MIDI), saves the «исходник + развитие» pair to the loop library and returns the A/B diff. " +
        "confirm=false is a plan only; confirm=true appends the result with APPEND PHRASE on the AI fork (same track) or exports an IMPORT-compatible .mid for SHRUB."
)
class Fm1AiDevelopTool(set: AssistantToolSet) : AssistantArgsTool<Fm1AiDevelopArgs>(set) {
    override val argsSerializer: KSerializer<Fm1AiDevelopArgs> = Fm1AiDevelopArgs.serializer()
    override val name: String = "fm1_ai_develop"
    override val description: String =
        "Continue/vary an FM-1 phrase with an explicitly chosen model: GET PHRASE -> deterministic continuation/variation -> A/B diff -> library pair -> " +
            "APPEND PHRASE (confirm=true) or .mid for SHRUB; honest fallback to the library when there is no AI fork."

    override fun summary(args: Fm1AiDevelopArgs): String = buildString {
        append("{\"trk\":").append(args.trk)
        append(",\"mode\":\"").append(args.mode.replace("\"", "\\\"")).append("\"")
        append(",\"model\":\"").append(args.model.replace("\"", "\\\"")).append("\"")
        append(",\"bars\":").append(args.bars)
        append(",\"seed\":").append(args.seed)
        append(",\"source\":\"").append(args.source.replace("\"", "\\\"")).append("\"")
        append(",\"target\":\"").append(args.target.replace("\"", "\\\"")).append("\"")
        append(",\"savePair\":").append(args.savePair)
        append(",\"nextBar\":").append(args.nextBar)
        append(",\"confirm\":").append(args.confirm).append("}")
    }

    private fun fail(error: String, extra: Map<String, Any?> = emptyMap()): String = buildJsonObject {
        put("ok", false); put("error", error)
        for ((k, v) in extra) when (v) {
            is Boolean -> put(k, v)
            is Number -> put(k, v.toLong())
            is String -> put(k, v)
            else -> {}
        }
    }.toString()

    override suspend fun run(args: Fm1AiDevelopArgs): String {
        val mode = LoopMode.parse(args.mode) ?: return fail("режим '${args.mode}' не поддерживается: выбери continuation, variation или new (автовыбора нет)")
        val modelRaw = args.model.trim().lowercase().replace("_", "-")
        if (modelRaw.isEmpty()) return fail("модель не выбрана: укажи model=drumsedge или model=midimus-v2 вручную (автовыбора нет)")
        if (modelRaw != MidiLoopModels.DRUMS_EDGE && modelRaw != MidiLoopModels.MIDIMUS_V2) {
            return fail("модель '$modelRaw' не поддерживается: доступны drumsedge, midimus-v2 (выбери вручную)")
        }
        if (args.bars < LoopContinuation.MIN_BARS || args.bars > LoopContinuation.MAX_BARS) {
            return fail("bars ${args.bars} вне ${LoopContinuation.MIN_BARS}..${LoopContinuation.MAX_BARS}")
        }
        val target = args.target.trim().lowercase().ifBlank { "device" }
        if (target != "device" && target != "mid" && target != "library") return fail("target '$target' не поддерживается: device, mid или library")
        val snap = runCatching { set.device.snapshot() }.getOrNull()
        val connected = snap?.connected == true
        val shrub = snap?.isShrub == true
        if (!connected && (args.source.trim().isEmpty() || args.source.trim().equals("device", true))) {
            return fail("FM-1 не подключён, а источник 'device' недоступен: подключи FM-1 по USB (fm1_develop с source=last/library:<id> возьмёт луп из библиотеки)")
        }

        // ---- 1. source context: GET PHRASE on the AI fork, else library / .mid fallback ----
        val srcArg = args.source.trim().ifEmpty { "device" }
        var caps: AiProtocol.AiCaps? = null
        var capsError: String? = null
        var usedFallback = false
        var sourceCtx: LoopContext? = null
        var sourceLoop: MidiLoop? = null
        var fallbackReason: String? = null
        val wantDevice = srcArg.equals("device", true)
        if (wantDevice && connected && !shrub) {
            val capsRes = AiClient.caps(set.device)
            caps = capsRes.caps
            capsError = capsRes.error
            if (caps != null && caps.hasGetPhrase && !TransportLcpProfile.usbOnlyTransport(set.device.kind)) {
                val trkArg = if (args.trk < 0) 0x7F else args.trk.coerceIn(0, 7)
                val p = AiClient.phrase(set.device, trkArg)
                if (p.ok) {
                    sourceCtx = LoopContext.fromPhrase(p, track = p.trk)
                    sourceLoop = sourceCtx.toLoop(
                        id = "loop-" + java.util.UUID.randomUUID(),
                        name = "Исходник: T${p.trk + 1} P${p.pat + 1}, ${p.length} шагов, ${p.tempo} BPM",
                        modelId = "device", bars = sourceCtx.bars, seed = 0L,
                        tags = listOf("stage6", "source", "device"),
                    )
                } else if (p.status != AiProtocol.ERR_UNSUPPORTED) {
                    return fail("GET PHRASE: ${p.error ?: AiProtocol.errName(p.status)}", mapOf("status" to AiProtocol.errName(p.status), "chunks" to p.chunks))
                } else {
                    fallbackReason = "AI v${caps.version} build ${caps.build} не поддерживает GET PHRASE"
                }
            } else if (caps == null) {
                fallbackReason = if (capsError != null && capsError.contains("USB", true)) BLE_AI_UNAVAILABLE else (capsError ?: AI_UNAVAILABLE)
            } else if (!caps.hasGetPhrase) {
                fallbackReason = "AI v${caps.version} build ${caps.build} не поддерживает GET PHRASE"
            }
        } else if (shrub) {
            fallbackReason = "SHRUB: MIDI-only профиль, AI v1 недоступен"
        } else if (!connected) {
            fallbackReason = "FM-1 не подключён"
        }
        if (sourceCtx == null) {
            val lib = set.loopLibrary
            if (lib == null) return fail(fallbackReason ?: "нет источника фразы", mapOf("fallback" to true))
            val explicit = srcArg.removePrefix("library:").removePrefix("loop:").takeIf { it != srcArg }
            val libLoop = when {
                !explicit.isNullOrBlank() -> lib.load(explicit) ?: return fail("луп '$explicit' не найден в библиотеке")
                else -> lib.lastLoopOrNull() ?: return fail(
                    "${fallbackReason ?: "AI v1 недоступен"}: в библиотеке лупов пусто — сгенерируй/импортируй луп (fm1_midi_loop_generate / fm1_midi_loop_import) или подключи AI-форк по USB. $AI_FALLBACK_HINT",
                    mapOf("fallback" to true, "status" to "cap_unavailable"),
                )
            }
            sourceCtx = LoopContext.fromLoop(libLoop, source = "library")
            sourceLoop = libLoop
            usedFallback = true
        }
        val src = sourceCtx!!

        // ---- 2. deterministic generation (manual model; Drums Edge in APK, MidiMus via ONNX) ----
        val seedBase = if (args.seed < 0) src.seed.coerceAtLeast(0L) else args.seed
        val model: MidiLoopModel? = when (modelRaw) {
            MidiLoopModels.DRUMS_EDGE -> DrumsEdgeLoopModel
            MidiLoopModels.MIDIMUS_V2 -> set.midiLoopGenerator
            else -> null
        }
        if (modelRaw == MidiLoopModels.MIDIMUS_V2 && model == null) {
            return fail("MidiMus-GPT v2 не подключена (ONNX не скачана?): выбери Drums Edge вручную (model=drumsedge) или скачай модель в «Лупы (MIDI)»")
        }
        val heatValue = if (args.heat > 0.0) args.heat else src.heat
        val out = LoopContinuation.generate(
            source = src, mode = mode, modelId = modelRaw, bars = args.bars, seed = seedBase, model = model,
            heat = heatValue, fill = args.fill, style = args.style, bpm = args.bpm.takeIf { it > 0 },
            key = args.key, scale = args.scale, prompt = args.prompt, instrument = args.instrument,
            noteCount = args.noteCount,
        )
        if (!out.ok || out.loop == null || out.diff == null || out.result == null) {
            return fail(out.error ?: "не удалось построить развитие фразы")
        }
        val resultLoop = out.loop
        val diff = out.diff
        val resultCtx = out.result

        // ---- 3. save the A/B pair to the local library (survives restart) ----
        var pairId: String? = null
        var srcLoopId: String? = null
        var resLoopId: String? = null
        val lib = set.loopLibrary
        if (lib != null && args.savePair) {
            val pair = runCatching {
                val sLoop = sourceLoop?.copy(id = if (sourceLoop.id.startsWith("pair-") || sourceLoop.id.isBlank()) "loop-" + java.util.UUID.randomUUID() else sourceLoop.id)
                    ?: src.toLoop("loop-" + java.util.UUID.randomUUID(), name = "Исходник", tags = listOf("stage6", "source"))
                // a library source is kept as-is (same id) so the pair references the existing user loop
                val pid = "pair-" + java.util.UUID.randomUUID()
                lib.savePair(
                    source = sLoop, result = resultLoop, pairId = pid, mode = mode.id, modelId = modelRaw,
                    seed = seedBase, summary = diff.summary + "; eff_seed=" + diff.effectiveSeed,
                )
            }.getOrNull()
            if (pair != null) {
                pairId = pair.pairId; srcLoopId = pair.sourceId; resLoopId = pair.resultId
            }
            set.lastSourceContext = src
            set.lastDiff = diff
        }
        val abPair = pairId?.let { pid -> lib?.pairs()?.firstOrNull { it.pairId == pid } }
        if (abPair != null) set.lastPair = abPair
        set.lastDevelopedLoop = resultLoop

        // ---- 4. write path ----
        val abJson = buildJsonObject {
            put("pair_id", pairId ?: "")
            put("source_id", srcLoopId ?: sourceLoop?.id ?: "")
            put("result_id", resLoopId ?: resultLoop.id)
            put("source_name", sourceLoop?.name ?: "источник")
            put("result_name", resultLoop.name)
            put("saved", pairId != null)
        }
        val diffJson = buildJsonObject {
            put("summary", diff.summary)
            put("mode", diff.mode); put("model", diff.modelId)
            put("added", diff.added.size); put("removed", diff.removed.size); put("shifted", diff.shifted.size)
            put("source_bars", diff.sourceBars); put("result_bars", diff.resultBars)
            put("source_length", diff.sourceLengthSteps); put("new_length", diff.newLengthSteps)
            put("seed", diff.resultSeed); put("effective_seed", diff.effectiveSeed)
            putJsonArray("added_notes") { for (n in diff.added.take(32)) add(buildJsonObject { put("step", n.step); put("pitch", n.pitch); put("key", n.key); put("vel", n.velocity) }) }
            putJsonArray("removed_notes") { for (n in diff.removed.take(32)) add(buildJsonObject { put("step", n.step); put("pitch", n.pitch); put("key", n.key); put("vel", n.velocity) }) }
            putJsonArray("shifted_notes") { for (s in diff.shifted.take(32)) add(buildJsonObject { put("pitch", s.pitch); put("from", s.fromStep); put("to", s.toStep) }) }
        }
        val resultJson = buildJsonObject {
            put("mode", mode.id); put("model", modelRaw)
            put("bars", resultLoop.bars); put("bpm", resultLoop.bpm); put("notes", resultLoop.noteCount)
            put("key", resultCtx.key); put("scale", resultCtx.scale)
            put("drums", resultCtx.drums); put("channel", resultCtx.channel)
            put("seed", seedBase); put("effective_seed", diff.effectiveSeed)
            put("source", src.source); put("trk", src.track)
            put("file_name", resultLoop.name)
        }
        val srcJson = contextJson(src)

        val exportDir = set.shrubDir ?: File(set.loopLibraryDirOrNull() ?: System.getProperty("java.io.tmpdir"), "exports")

        if (target == "library") {
            return buildJsonObject {
                put("ok", true); put("plan", false); put("written", "library")
                put("mode", mode.id); put("model", modelRaw)
                putJsonObject("source") { put("kind", src.source); put("bars", src.bars); put("bpm", src.bpm); put("notes", src.noteCount); put("key", src.key); put("scale", src.scale); put("drums", src.drums); put("channel", src.channel); put("seed", src.seed) }
                putJsonObject("result") { for ((k, v) in resultJson) put(k, v) }
                putJsonObject("diff") { for ((k, v) in diffJson) put(k, v) }
                putJsonObject("ab") { for ((k, v) in abJson) put(k, v) }
                put("context", srcJson)
                put("message", "Развитие сохранено в библиотеку лупов (пара «исходник + развитие», переживает перезапуск)")
            }.toString()
        }

        val devEvents = AiPhraseMapper.fromLoop(resultLoop, caps?.maxEvents ?: AiProtocol.MAX_EVENTS_DEFAULT)
        val events = devEvents?.events ?: emptyList()

        if (target == "mid" || !wantDevice && target == "device" && (shrub || caps == null || caps.hasAppend.not())) {
            // IMPORT-compatible .mid for SHRUB `IMPORT SEQ` / SHRUB REC path, plus the library pair.
            val file = runCatching { writeMidiForImport(resultLoop, exportDir) }.getOrNull()
            return buildJsonObject {
                put("ok", true); put("plan", false); put("written", "mid")
                put("mode", mode.id); put("model", modelRaw)
                put("mid_file", file?.absolutePath ?: "")
                put("mid_bytes", file?.length() ?: 0L)
                put("import_hint", if (shrub) "SHRUB: загрузи .mid через IMPORT SEQ (или запиши через shrub_arrangement action=record, confirm=true)" else "IMPORT-совместимый .mid: SHRUB IMPORT SEQ / экспорт")
                put("fallback", usedFallback)
                if (usedFallback) put("fallback_reason", fallbackReason ?: "AI v1 недоступен")
                putJsonObject("source") { put("kind", src.source); put("bars", src.bars); put("bpm", src.bpm); put("notes", src.noteCount); put("key", src.key); put("scale", src.scale); put("drums", src.drums); put("channel", src.channel); put("seed", src.seed) }
                putJsonObject("result") { for ((k, v) in resultJson) put(k, v) }
                putJsonObject("diff") { for ((k, v) in diffJson) put(k, v) }
                putJsonObject("ab") { for ((k, v) in abJson) put(k, v) }
                put("context", srcJson)
                put("message", "Результат выгружен .mid и сохранён в библиотеку" + if (pairId != null) " (пара $pairId)" else "")
            }.toString()
        }

        // target == device: AI fork APPEND PHRASE, or honest fallback (.mid + library) when no fork / SHRUB.
        val aiUsable = connected && !shrub && caps != null && caps.hasAppend && !TransportLcpProfile.usbOnlyTransport(set.device.kind)
        if (!aiUsable) {
            val file = runCatching { writeMidiForImport(resultLoop, exportDir) }.getOrNull()
            return buildJsonObject {
                put("ok", true); put("plan", false); put("written", "mid_fallback")
                put("fallback", true)
                put("fallback_reason", fallbackReason ?: capsError ?: AI_UNAVAILABLE)
                put("status", "cap_unavailable")
                put("mode", mode.id); put("model", modelRaw)
                put("mid_file", file?.absolutePath ?: "")
                put("mid_bytes", file?.length() ?: 0L)
                put("import_hint", "Без AI-форка (stock LOOM-8 / SHRUB / BLE): результат в библиотеке и .mid — SHRUB IMPORT SEQ или fm1_template_apply / fm1_midi_loop_play")
                put("fallback_actions", buildJsonArray { add("fm1_midi_loop_play"); add("fm1_template_apply"); add("fm1_midi_loop_generate") })
                putJsonObject("source") { put("kind", src.source); put("bars", src.bars); put("bpm", src.bpm); put("notes", src.noteCount); put("key", src.key); put("scale", src.scale); put("drums", src.drums); put("channel", src.channel); put("seed", src.seed) }
                putJsonObject("result") { for ((k, v) in resultJson) put(k, v) }
                putJsonObject("diff") { for ((k, v) in diffJson) put(k, v) }
                putJsonObject("ab") { for ((k, v) in abJson) put(k, v) }
                put("context", srcJson)
                put("message", "AI v1 APPEND недоступен (${fallbackReason ?: capsError ?: "нет AI-форка"}): пара сохранена в библиотеке, развитие выгружено в .mid. $AI_FALLBACK_HINT")
            }.toString()
        }

        // AI fork is able to APPEND: read TRACK INFO for the plan (length/phrases) on the target track.
        val infoRes = AiClient.info(set.device, args.trk.coerceIn(-1, 7))
        if (!infoRes.ok || infoRes.info == null) {
            val st = infoRes.status
            return fail("AI TRACK INFO: ${AiProtocol.errName(st)} (${infoRes.error ?: "нет ответа"})", mapOf("status" to AiProtocol.errName(st), "code" to st))
        }
        val info = infoRes.info
        if (events.isEmpty()) {
            return fail("в результате нет событий для APPEND (фраза пуста или событий больше лимита ${caps.maxEvents})")
        }
        val oldLen = info.length
        val start = if (args.nextBar) maxOf(16, (oldLen + 15) / 16 * 16) else oldLen
        val newLen = start + resultLoop.bars * 16
        if (newLen > 256) {
            return fail("После добавления длина трека станет $newLen шагов (> 256). Укороти текущий паттерн или выбери фразу короче.",
                mapOf("status" to "NO SPACE", "old_length" to oldLen, "new_length" to newLen))
        }
        val planFields = buildJsonObject {
            put("ok", true); put("plan", true); put("written", "device")
            put("confirm_required", !args.confirm)
            put("mode", mode.id); put("model", modelRaw)
            put("trk", info.trk); put("pat", info.pat)
            put("old_length", oldLen); put("new_length", newLen); put("start_step", start); put("bars", resultLoop.bars)
            put("events", events.size); put("phrases_before", info.phrases)
            putJsonObject("source") { put("kind", src.source); put("bars", src.bars); put("bpm", src.bpm); put("notes", src.noteCount); put("key", src.key); put("scale", src.scale); put("drums", src.drums); put("channel", src.channel); put("seed", src.seed) }
            putJsonObject("result") { for ((k, v) in resultJson) put(k, v) }
            putJsonObject("diff") { for ((k, v) in diffJson) put(k, v) }
            putJsonObject("ab") { for ((k, v) in abJson) put(k, v) }
            put("context", srcJson)
            putJsonObject("caps") { put("ai", caps.versionLabel()); put("ops", caps.ops); put("max_events", caps.maxEvents); put("max_chunk", caps.maxChunk); put("max_bars", caps.maxBars) }
            put("slots", "T${info.trk + 1} P${info.pat + 1}: шаги $oldLen→$newLen (+${resultLoop.bars} такта), старые шаги сохраняются")
            put("undo", "UNDO LAST (fm1_ai_undo) откатит добавленную фразу")
            put("hint", if (args.confirm) "Выполняю APPEND PHRASE..." else "План без записи. Подтверди confirm=true (в чате — кнопка «Подтвердить»).")
            put("message", "План: ${diff.summary}. Пара A/B сохранена в библиотеку" + (if (pairId != null) " ($pairId)" else ""))
        }
        if (!args.confirm) return planFields.toString()

        val app = AiClient.append(set.device, caps, info.trk, resultLoop.bars, events, nextBar = args.nextBar)
        if (!app.ok) {
            return buildJsonObject {
                put("ok", false)
                put("planned", true)
                put("status", AiProtocol.errName(app.status)); put("code", app.status)
                put("error", app.error ?: AiProtocol.errName(app.status))
                put("chunks_sent", app.chunks); put("events_sent", app.events)
                if (app.timeout) put("timeout", true)
                putJsonObject("ab") { for ((k, v) in abJson) put(k, v) }
                putJsonObject("diff") { for ((k, v) in diffJson) put(k, v) }
                put("mid_file", runCatching { writeMidiForImport(resultLoop, exportDir).absolutePath }.getOrDefault(""))
                put("message", "APPEND не удался; пара сохранена в библиотеке, .mid выгружен. $AI_FALLBACK_HINT")
            }.toString()
        }
        return buildJsonObject {
            put("ok", true); put("plan", false); put("written", "device")
            put("mode", mode.id); put("model", modelRaw)
            put("trk", info.trk); put("pat", info.pat)
            put("old_length", oldLen); put("new_length", app.length)
            put("bars", resultLoop.bars); put("events", app.events); put("chunks", app.chunks); put("phrases", app.phrases)
            putJsonObject("source") { put("kind", src.source); put("bars", src.bars); put("bpm", src.bpm); put("notes", src.noteCount); put("key", src.key); put("scale", src.scale); put("drums", src.drums); put("channel", src.channel); put("seed", src.seed) }
            putJsonObject("result") { for ((k, v) in resultJson) put(k, v) }
            putJsonObject("diff") { for ((k, v) in diffJson) put(k, v) }
            putJsonObject("ab") { for ((k, v) in abJson) put(k, v) }
            put("context", srcJson)
            put("undo", "fm1_ai_undo")
            put("undo_message", "Откат: UNDO LAST (fm1_ai_undo) снимает добавленную фразу и возвращает длину $oldLen шагов")
            put("saved", "Паттерн изменён (autosave/.loom8 сохраняет фразу; перезагрузка её сохраняет)")
            put("caps", caps.versionLabel())
            put("message", "APPEND PHRASE: T${info.trk + 1} P${info.pat + 1}, шаги $oldLen→${app.length}, +${app.events} событий. ${diff.summary}")
        }.toString()
    }
}

@Serializable
data class Fm1AiAbDiffArgs(
    @property:LLMDescription("Id пары «исходник + развитие» из библиотеки; пусто = последняя сохранённая пара.")
    val pairId: String = "",
) : ToolArgs

@LLMDescription("Show the A/B «что изменилось» report for a saved «исходник + развитие» pair (or the last developed phrase): added/removed/shifted notes, length, seed, model, mode.")
class Fm1AiAbDiffTool(set: AssistantToolSet) : AssistantArgsTool<Fm1AiAbDiffArgs>(set) {
    override val argsSerializer: KSerializer<Fm1AiAbDiffArgs> = Fm1AiAbDiffArgs.serializer()
    override val name: String = "fm1_ai_ab_diff"
    override val description: String = "A/B report: what changed between the source phrase and its continuation/variation (notes, length, seed); READ-only."
    override fun summary(args: Fm1AiAbDiffArgs): String = "{\"pairId\":\"${args.pairId.replace("\"", "\\\"")}\"}"

    override suspend fun run(args: Fm1AiAbDiffArgs): String {
        val lib = set.loopLibrary
        val pair: LoopPair? = if (args.pairId.isNotBlank()) {
            lib?.pairs()?.firstOrNull { it.pairId == args.pairId }
        } else set.lastPair ?: lib?.lastPair()
        if (pair == null) {
            val d = set.lastDiff
            if (d != null) {
                return buildJsonObject {
                    put("ok", true); put("pair_id", ""); put("from_memory", true)
                    putJsonObject("diff") {
                        put("summary", d.summary); put("mode", d.mode); put("model", d.modelId)
                        put("added", d.added.size); put("removed", d.removed.size); put("shifted", d.shifted.size)
                        put("source_length", d.sourceLengthSteps); put("new_length", d.newLengthSteps)
                        put("seed", d.resultSeed); put("effective_seed", d.effectiveSeed)
                        putJsonArray("added_notes") { for (n in d.added.take(32)) add(buildJsonObject { put("step", n.step); put("pitch", n.pitch); put("key", n.key); put("vel", n.velocity) }) }
                        putJsonArray("shifted_notes") { for (s in d.shifted.take(32)) add(buildJsonObject { put("pitch", s.pitch); put("from", s.fromStep); put("to", s.toStep) }) }
                    }
                }.toString()
            }
            return buildJsonObject { put("ok", false); put("error", "пар «исходник + развитие» ещё нет: сначала fm1_ai_develop (continuation или variation)") }.toString()
        }
        if (lib == null) return buildJsonObject { put("ok", false); put("error", "локальная библиотека лупов недоступна") }.toString()
        val loops = lib.pairLoops(pair) ?: return buildJsonObject { put("ok", false); put("error", "лупы пары ${pair.pairId} не найдены в библиотеке") }.toString()
        val (srcLoop, resLoop) = loops
        val srcCtx = LoopContext.fromLoop(srcLoop, source = "library")
        val resCtx = LoopContext.fromLoop(resLoop, source = "library")
        val mode = LoopMode.parse(pair.mode) ?: LoopMode.CONTINUATION
        val diff = LoopContinuation.diff(srcCtx, resCtx, mode, pair.modelId, pair.seed, LoopContinuation.effectiveSeed(srcCtx, mode, pair.seed))
        set.lastSourceContext = srcCtx
        set.lastDiff = diff
        set.lastPair = pair
        return buildJsonObject {
            put("ok", true)
            put("pair_id", pair.pairId)
            put("created_at", pair.createdAt)
            put("saved_summary", pair.summary)
            putJsonObject("source") {
                put("id", srcLoop.id); put("name", srcLoop.name); put("bars", srcLoop.bars); put("bpm", srcLoop.bpm)
                put("notes", srcLoop.noteCount); put("drums", srcCtx.drums); put("channel", srcCtx.channel); put("seed", pair.seed)
            }
            putJsonObject("result") {
                put("id", resLoop.id); put("name", resLoop.name); put("bars", resLoop.bars); put("bpm", resLoop.bpm)
                put("notes", resLoop.noteCount); put("drums", resCtx.drums); put("model", pair.modelId); put("mode", pair.mode)
                put("seed", pair.seed); put("effective_seed", diff.effectiveSeed)
            }
            putJsonObject("diff") {
                put("summary", diff.summary)
                put("mode", diff.mode); put("model", diff.modelId)
                put("added", diff.added.size); put("removed", diff.removed.size); put("shifted", diff.shifted.size)
                put("source_bars", diff.sourceBars); put("result_bars", diff.resultBars)
                put("source_length", diff.sourceLengthSteps); put("new_length", diff.newLengthSteps)
                put("seed", diff.resultSeed); put("effective_seed", diff.effectiveSeed)
                putJsonArray("added_notes") { for (n in diff.added.take(32)) add(buildJsonObject { put("step", n.step); put("pitch", n.pitch); put("key", n.key); put("vel", n.velocity) }) }
                putJsonArray("removed_notes") { for (n in diff.removed.take(32)) add(buildJsonObject { put("step", n.step); put("pitch", n.pitch); put("key", n.key); put("vel", n.velocity) }) }
                putJsonArray("shifted_notes") { for (s in diff.shifted.take(32)) add(buildJsonObject { put("pitch", s.pitch); put("from", s.fromStep); put("to", s.toStep) }) }
            }
            put("ab", "A = исходник (${srcLoop.id}), B = развитие (${resLoop.id}); в UI переключатель A/B играет оба локально")
        }.toString()
    }
}

/** Shared JSON of a [LoopContext] for chat tool replies. */
internal fun contextJson(ctx: LoopContext): kotlinx.serialization.json.JsonObject = buildJsonObject {
    put("notes", ctx.noteCount)
    put("bpm", ctx.bpm)
    put("key", ctx.key)
    put("scale", ctx.scale)
    put("bars", ctx.bars)
    put("steps", ctx.steps)
    put("length", ctx.steps)
    put("channel", ctx.channel)
    put("trk", ctx.track)
    put("drums", ctx.drums)
    put("seed", ctx.seed)
    put("style", ctx.style)
    put("source", ctx.source)
    put("source_id", ctx.sourceId)
}

private fun AssistantToolSet.loopLibraryDirOrNull(): String? = loopLibrary?.dir?.absolutePath
