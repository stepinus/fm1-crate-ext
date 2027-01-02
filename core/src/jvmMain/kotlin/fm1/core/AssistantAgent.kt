package fm1.core

import ai.koog.agents.core.agent.AIAgent
import ai.koog.agents.core.agent.config.AIAgentConfig
import ai.koog.agents.core.agent.singleRunStrategy
import ai.koog.prompt.dsl.prompt
import ai.koog.prompt.executor.model.PromptExecutor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.addJsonObject

/** What one user turn produced: the answer, the FM-1 tool calls, and the offline citation check. */
data class AssistantTurn(
    val answer: String,
    val traces: List<ToolTrace> = emptyList(),
    /** Citation check over `[LOOM-8 guide → MIDI]` references and quoted phrases (empty = no citations). */
    val citations: CitationReport = CitationReport(),
    /** A destructive call held by the gate («План → Подтвердить»); [tools] runs it on confirm. */
    val pending: DestructiveCard? = null,
    /** The per-turn tool set: the UI calls [AssistantToolSet.confirmPending] / [AssistantToolSet.rollbackLast] on it. */
    val tools: AssistantToolSet? = null,
)

/**
 * The FM-1 assistant: one Koog agent per user turn with the [AssistantToolSet] tools, running ONLY
 * against an OpenAI-compatible endpoint (RouterAI by default: [Tutor.DEFAULT_ENDPOINT] /
 * [Tutor.DEFAULT_MODEL]). No local LLM, no other provider and no new dependencies: the client and
 * the model descriptor are the ones [TutorAgent] already uses.
 *
 * The prompt is `system` (built-in rules or the owner's prompt, plus the session summary) and the
 * messages after [ChatSession.summarizedUpTo] except the newest one; `agent.run(userText)` appends
 * the current user message itself. Network/model errors come back as an assistant-visible answer,
 * never as an exception that would lose the chat.
 */
object AssistantAgent {
    /**
     * Default agent loop budget per user turn, sized to the tool budget: Koog 0.5.4's
     * singleRunStrategy() = SINGLE_RUN_SEQUENTIAL counts graph nodes, `iterations = 3 + 2*R`, where R
     * is the number of tool rounds. To make [AssistantToolSet.DEFAULT_MAX_OPS] = 250 sequential
     * tool calls the real ceiling, 3 + 2*250 = 503 iterations are needed; a smaller iteration
     * budget would cut the turn off before 250 ops.
     */
    const val DEFAULT_MAX_ITERATIONS = 503

    const val DEFAULT_SYSTEM: String =
        "Ты — ассистент fm1-assistant, встроенного чата приложения для синтезатора FM-1. " +
            "Управляй подключённым FM-1 только через доступные tools (fm1_*) и не выдумывай его возможности. " +
            "Сначала вызови fm1_status или fm1_connect, чтобы узнать прошивку и состояние; при неподключённом устройстве — fm1_connect. " +
            "Прошивка LOOM-8 умеет кнопки/энкодеры/MASTER (LC) и текстовое состояние экрана (SR); x0x — только ноты и start/stop, " +
            "остальные команды отклоняются с ошибкой — передавай это честно. " +
            "LOOM-8 Control дополнительно поддерживает LCP v1: tools fm1_lcp_* (состояние/снимок fm1_lcp_status и fm1_lcp_get_state, " +
            "зеркальный SEL-меню fm1_lcp_menu/fm1_lcp_menu_action/fm1_lcp_confirm, параметры, паттерны/сцены/шаги, транспорт, " +
            "пресет (fm1_lcp_preset_step), запись (fm1_lcp_record_set), мьюты/соло (fm1_lcp_mute_set), conductor (fm1_lcp_brain_key), " +
            "проекты через SEL, song через SEL). Проверь fm1_lcp_status: если LCP недоступен (stock LOOM-8 или x0x), не пытайся " +
            "LCP-команды и скажи «LCP недоступен: установи/перешей LOOM-8 Control (0.47)». Не выдумывай несуществующие LCP-команды. " +
            "Перед сохранением/загрузкой проекта транспорт останавливается; подтверждай потерю несохранённых изменений или " +
            "создание нового проекта только с явными allowDiscard/allowCreate/allowReplace. " +
            "Не делай прошивку, установку, ремонт или изменение библиотеки: таких tools нет. " +
            "Сэмпл-банк LOOM-8 (stock и Control): fm1_bank_info, fm1_bank_read, fm1_bank_list_staged, " +
            "fm1_bank_plan_add_sample/remove_sample/replace_sample, fm1_bank_commit, fm1_bank_abort. " +
            "Сборка банка всегда двухступенчатая: сначала план (fm1_bank_plan_*; на устройство НИЧЕГО не пишется), покажи пользователю " +
            "сводку/предупреждения и спроси явное согласие; только после его согласия вызывай fm1_bank_commit с plan_id и confirm=true. " +
            "НИКОГДА не ставь confirm=true без явной просьбы пользователя. Загрузка пересобирает банк целиком (стирает и пишет все слоты); " +
            "предупреди, что обрыв/выключение может оставить банк невалидным или пустым. На x0x банк недоступен; LOOM-8 SD — запись по USB-MIDI " +
            "Файлы выбирает пользователь в панели Samples (SAF); тулы работают только со staged inbox — файлового пикера в тулах нет. " +
            "После commit проверь фактическое состояние через fm1_bank_read/результат commit. " +
            "Анализ и self-review звука: fm1_audio_analyze и review_audio шлют WAV (Samples inbox/Recordings) в облачную аудио-модель RouterAI " +
            "(Settings → Assistant → «Аудио модель», напр. google/gemini-2.5-flash; пусто = ошибка до сети) только по явной просьбе пользователя " +
            "или в цикле self-review по мануалу; FM-1 по USB звук не передаёт, запись берётся из Recordings превью эмулятора или из review. " +
            "Он-девайс сэмплы и киты (пайплайн этапа 3): fm1_sample_pack_generate генерирует пак до 32 сэмплов (tinygroove драм-пэды или TinyAudio-MF текстуры) " +
            "в Samples inbox и локальную библиотеку, при applyToBank=true строит план банка (fm1_bank_commit с confirm=true — только после явного согласия); " +
            "fm1_kit_build собирает кит из последних 11 сгенерированных падов (+ factory на добор) и сохраняет его как KIT в K1..K8 — " +
            "confirm=false только показывает план, confirm=true (деструктивный вызов: пересборка банка + KIT_PUT/KIT_GET) только после подтверждения на карточке; " +
            "fm1_generated_library показывает локальную библиотеку падов/китов (имя, модель, seed, теги). " +
            "Развитие фраз (beta.13): fm1_ai_get_phrase (READ, GET PHRASE), fm1_ai_develop (mode=continuation|variation|new, модель явно drumsedge|midimus-v2; без confirm — план+diff, с confirm — APPEND PHRASE), fm1_ai_ab_diff; без AI-форка — фолбэк .mid/библиотека. A/B — в «Лупах (MIDI)». " +
            "Live AI-assist (beta.14): fm1_ai_assist (action=start|stop|status|model|undo; модель вручную drumsedge|midimus-v2) — очередь фраз вперёд по CLOCK FM-1 (AI v2). start/model — confirm=true, stop/status/undo — нет; STOP мягкий: дорожка остаётся с последней фразой и при обрыве связи; UNDO пачкой. Без AI v2 — отказ и фолбэк на fm1_ai_append/develop. Панель «Лупы (MIDI) → Live-assist». " +
            "Говори кратко по-русски. После действий проверяй результат через fm1_status/fm1_lcp_status или fm1_events."

    /**
     * System prompt actually sent: owner's prompt (or the built-in one), the LOOM-8 wiki manual
     * (always present, even with a custom owner's prompt) and the session summary when present.
     */
    fun systemPrompt(settings: AssistantSettings, session: ChatSession, manuals: ManualLibrary? = null): String = buildString {
        append(settings.systemPrompt.trim().ifBlank { DEFAULT_SYSTEM })
        append("\n\n")
        append(AssistantManual.PROMPT)
        append(ManualPrompt.build(manuals))
        val summary = session.summary.trim()
        if (summary.isNotEmpty()) {
            append("\n\nКраткое содержание предыдущей части разговора:\n")
            append(summary)
        }
    }

    /**
     * Runs one user turn: history from the session, [userText] as the new user message, the FM-1
     * tools in a fresh [AssistantToolSet] (which also enforces the 250-operation budget). Blocking;
     * call off the UI thread. [promptExecutor] is injectable for tests.
     */
    suspend fun runTurn(
        session: ChatSession,
        userText: String,
        settings: AssistantSettings,
        device: AssistantDevice,
        maxIterations: Int = DEFAULT_MAX_ITERATIONS,
        promptExecutor: PromptExecutor? = null,
        bankInbox: java.io.File? = null,
        recordingsDir: java.io.File? = null,
        reviewDir: java.io.File? = null,
        audioPost: AudioPost? = null,
        templates: TemplateCatalog? = null,
        sampleGenerator: SampleGenerator? = null,
        patternGenerator: PatternGenerator? = null,
        patternStore: GeneratedPatternStore? = null,
        textureGenerator: TextureGenerator? = null,
        textureLocalReady: Boolean = textureGenerator != null,
        sfxBackend: SfxBackend? = null,
        manuals: ManualLibrary? = null,
        manualCache: ManualReadCache = ManualReadCache(),
        loopLibrary: MidiLoopLibrary? = null,
        midiLoopGenerator: MidiLoopModel? = null,
        liveAssist: LiveAssistService? = null,
        stage3Dir: java.io.File? = null,
        kitLayout: KitLayout? = null,
    ): AssistantTurn {
        val resolved = settings.resolved()
        val audio = AudioAnalysisConfig(
            model = resolved.audioModel,
            endpoint = resolved.endpoint,
            apiKey = resolved.apiKey,
            inbox = bankInbox,
            recordings = recordingsDir,
            review = reviewDir,
        )
        val toolSet = AssistantToolSet(device, bankInbox = bankInbox, recordingsDir = recordingsDir, reviewDir = reviewDir, audio = audio, audioPost = audioPost, templates = templates, sampleGenerator = sampleGenerator, patternGenerator = patternGenerator, patternStore = patternStore, textureGenerator = textureGenerator, textureLocalReady = textureLocalReady, sfxBackend = sfxBackend, manuals = manuals, manualCache = manualCache, loopLibrary = loopLibrary, midiLoopGenerator = midiLoopGenerator, gated = true, stage3Dir = stage3Dir, kitLayout = kitLayout, liveAssist = liveAssist)
        val llm = TutorAgent.model(resolved.model)
        val msgs = session.messages
        val from = session.summarizedUpTo.coerceIn(0, msgs.size)
        val until = (msgs.size - 1).coerceAtLeast(from)
        val history = msgs.subList(from, until)
        val systemText = systemPrompt(resolved, session, manuals)
        val p = prompt("assistant-${session.id}") {
            system(systemText)
            for (m in history) {
                when (m.role) {
                    "user" -> if (m.content.isNotBlank()) user(m.content)
                    "assistant" -> if (m.content.isNotBlank()) assistant(m.content)
                }
            }
        }
        val executor = promptExecutor ?: TutorAgent.executor(resolved.endpoint, resolved.apiKey)
        return try {
            val agent = AIAgent(
                promptExecutor = executor,
                agentConfig = AIAgentConfig(prompt = p, model = llm, maxAgentIterations = maxIterations.coerceAtLeast(1)),
                strategy = singleRunStrategy(),
                toolRegistry = toolSet.registry(),
            )
            val answer = runCatching { agent.run(userText) }
            val text = answer.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
            when {
                text != null -> AssistantTurn(text, toolSet.traces, ManualCitations.check(text, manuals), toolSet.pending, toolSet)
                else -> AssistantTurn(failureAnswer(answer.exceptionOrNull(), maxIterations), toolSet.traces, pending = toolSet.pending, tools = toolSet)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            AssistantTurn(failureAnswer(e, maxIterations), toolSet.traces, pending = toolSet.pending, tools = toolSet)
        } finally {
            if (promptExecutor == null) runCatching { executor.close() }
        }
    }

    /** Honest error text: a step-limit stop must not blame the endpoint, API key or model. */
    internal fun failureAnswer(e: Throwable?, maxIterations: Int): String {
        val name = e?.let { it::class.simpleName }.orEmpty()
        val msg = e?.message.orEmpty()
        val limit = name.contains("MaxNumberOfIterations", ignoreCase = true) || msg.contains("maxAgentIterations", ignoreCase = true)
        return if (limit) {
            "Ассистент остановлен по лимиту шагов (maxAgentIterations=$maxIterations): модель не успела завершить план. " +
                "Это не ошибка Endpoint, API key или Model. Упрости запрос или разбей его на части и повтори."
        } else {
            "Не удалось получить ответ от модели: ${describeError(e)}. Проверь Endpoint, API key и Model в Settings → Assistant."
        }
    }

    private fun describeError(e: Throwable?): String {
        if (e == null) return "пустой ответ"
        val name = e::class.simpleName ?: "ошибка"
        return name + (e.message?.takeIf { it.isNotBlank() }?.let { ": ${it.take(200)}" } ?: "")
    }

    /**
     * Summarization call through the same OpenAI-compatible chat-completions endpoint, as a plain
     * text request (no `response_format`); null on any failure. Uses HTTP only through [Http.postJson].
     */
    suspend fun summarize(baseUrl: String, apiKey: String, model: String, system: String, user: String): String? =
        withContext(Dispatchers.IO) {
            runCatching {
                val b = baseUrl.trim().ifBlank { Tutor.DEFAULT_ENDPOINT }.trimEnd('/')
                require(b.startsWith("https://") || b.startsWith("http://")) { "The endpoint must start with https:// or http://" }
                val url = if (b.endsWith("/chat/completions")) b else "$b/chat/completions"
                val headers = if (apiKey.isBlank()) emptyMap() else mapOf("Authorization" to ("Bearer " + apiKey.trim()))
                val body = buildJsonObject {
                    put("model", model.trim().ifBlank { Tutor.DEFAULT_MODEL })
                    put("temperature", 0.3)
                    putJsonArray("messages") {
                        addJsonObject { put("role", "system"); put("content", system) }
                        addJsonObject { put("role", "user"); put("content", user) }
                    }
                }.toString()
                val raw = Http.postJson(url, body, headers)
                val root = Json.parseToJsonElement(raw).jsonObject
                val content = root["choices"]?.jsonArray?.firstOrNull()?.jsonObject?.get("message")?.jsonObject?.get("content")
                (content as? JsonPrimitive)?.contentOrNull
            }.getOrNull()
        }
}