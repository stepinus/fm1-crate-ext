package fm1.core

import ai.koog.agents.core.tools.ToolDescriptor
import ai.koog.prompt.dsl.Prompt
import ai.koog.prompt.executor.model.PromptExecutor
import ai.koog.prompt.llm.LLModel
import ai.koog.prompt.message.Message
import ai.koog.prompt.message.ResponseMetaInfo
import ai.koog.prompt.streaming.StreamFrame
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.Clock
import kotlin.test.assertContains
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The assistant as a Koog tool-calling agent, with a stand-in model and a fake FM-1: no network,
 * no real model. Checks the prompt it builds (system + summary + history + current user message),
 * the tools it offers, the traces it returns and the error path that must never lose a chat.
 */
class AssistantAgentTest {
    private open class FakeDevice : AssistantDevice {
        var connects = 0
        var snapshotReads = 0
        var presses = ArrayList<Pair<Int, Boolean>>()
        var snapshot = DeviceSnapshot(
            connected = true, name = "FM-1", firmware = "loom8", version = "v0.46", source = "sr",
            capabilities = Fm1Capabilities(buttons = true, encoders = true, keys = true, notes = true, transport = true, menuGuard = true, firmware = Fm1Firmware.LOOM8, stateText = true, master = true),
            page = "Steps", menu = "SEQ", rawText = "Steps page 2 of 5, T1, stopped, tempo 128",
        )

        override suspend fun connect(): DeviceSnapshot { connects++; return snapshot }
        override suspend fun disconnect() {}
        override suspend fun snapshot(): DeviceSnapshot { snapshotReads++; return snapshot }
        override suspend fun drainEvents(): List<AssistantEvent> = emptyList()
        override suspend fun press(id: Int, down: Boolean): Boolean { presses += id to down; return true }
        override suspend fun turn(encoder: Int, clicks: Int): Boolean = true
        override suspend fun master(value: Int): Boolean = true
        override suspend fun releaseAll() {}
        override suspend fun play(): Boolean = true
        override suspend fun stop(): Boolean = true
        override suspend fun setFirmware(fw: Fm1Firmware) {}
    }

    /** Fake LOOM-8 Control 0.47 that ACKs every LCP command. */
    private class LcpDevice : FakeDevice() {
        var lcpCommands = 0
        var lcpCmdLog = ArrayList<Int>()
        override suspend fun snapshot(): DeviceSnapshot = snapshot.copy(lcp = true, lcpReason = "ok", version = "v0.47")
        override suspend fun lcpState(): LcpState = LcpState(
            available = true,
            hello = LcpReply.HelloReply(1, 1, 0, 47, Lcp.CAPS_047, 8, 32, 36, 5, 0, 10),
            rev = 10, projGen = 5, projSlot = 0,
            transport = LcpReply.TransportState(10, 0, 0, 0, 0, 0, 0, 1300),
            lastUpdate = 1,
        )
        override suspend fun lcpCommand(cmd: Int, args: IntArray, timeoutMs: Long): LcpCommandResult {
            lcpCommands++; lcpCmdLog += cmd
            return LcpCommandResult(ok = true, ack = LcpReply.Ack(1, cmd, Lcp.ERR_OK, 10))
        }
    }

    /** Scripted sequence of tool calls, then a final answer; one execute() per agent iteration. */
    private class Seq(
        private val calls: List<Pair<String, String>>,
        private val finalAnswer: String = "Готово: план выполнен.",
    ) : PromptExecutor {
        var steps = 0
        val prompts = ArrayList<Prompt>()
        private val meta = ResponseMetaInfo.create(Clock.System)

        override suspend fun execute(prompt: Prompt, model: LLModel, tools: List<ToolDescriptor>): List<Message.Response> {
            prompts += prompt
            val step = steps++
            return if (step < calls.size) {
                val (name, args) = calls[step]
                listOf(Message.Tool.Call(id = "call-$step", tool = name, content = args, metaInfo = meta))
            } else {
                listOf(Message.Assistant(finalAnswer, meta, "stop"))
            }
        }
        override fun executeStreaming(prompt: Prompt, model: LLModel, tools: List<ToolDescriptor>): Flow<StreamFrame> = emptyFlow()
        override suspend fun moderate(prompt: Prompt, model: LLModel): ai.koog.prompt.dsl.ModerationResult = error("not used")
        override fun close() {}
    }

    /** A model that makes one tool call and then answers; records every prompt and tool list it was given. */
    private class Scripted(
        private val toolCall: String? = """{"button":"HOME","holdMs":80}""",
        private val toolName: String = "fm1_button",
        private val fail: Throwable? = null,
    ) : PromptExecutor {
        val prompts = ArrayList<Prompt>()
        val toolNames = ArrayList<List<String>>()
        private val meta = ResponseMetaInfo.create(Clock.System)

        override suspend fun execute(prompt: Prompt, model: LLModel, tools: List<ToolDescriptor>): List<Message.Response> {
            prompts += prompt
            toolNames += tools.map { it.name }
            fail?.let { throw it }
            val last = prompt.messages.lastOrNull()
            return if (toolCall != null && last !is Message.Tool.Result) {
                listOf(Message.Tool.Call(id = "call-1", tool = toolName, content = toolCall, metaInfo = meta))
            } else {
                listOf(Message.Assistant("Готово: нажал HOME, экран открыт.", meta, "stop"))
            }
        }

        override fun executeStreaming(prompt: Prompt, model: LLModel, tools: List<ToolDescriptor>): Flow<StreamFrame> = emptyFlow()
        override suspend fun moderate(prompt: Prompt, model: LLModel): ai.koog.prompt.dsl.ModerationResult = error("not used")
        override fun close() {}
    }

    private fun sessionWithHistory() = ChatSession(
        id = "session_42_abcd",
        title = "Что на экране?",
        summary = "SUMMARY-MARKER: ранее включили PLAY.",
        summarizedUpTo = 1,
        messages = listOf(
            ChatMessage("user", "OLD-MESSAGE-BEFORE-SUMMARY", 1),
            ChatMessage("user", "Что на экране?", 2),
            ChatMessage("assistant", "Открыт экран Steps, идёт воспроизведение.", 3),
            ChatMessage("user", "Нажми HOME", 4),
        ),
    )

    private val settings = AssistantSettings(endpoint = "https://routerai.ru/api/v1", apiKey = "test-key", model = "~deepseek/deepseek-v4-flash-latest")

    private fun promptText(p: Prompt): String = p.messages.joinToString("\n") { m ->
        when (m) {
            is Message.System -> "system:" + m.content
            is Message.User -> "user:" + m.content
            is Message.Assistant -> "assistant:" + m.content
            is Message.Tool.Call -> "call:" + m.tool + ":" + m.content
            is Message.Tool.Result -> "result:" + m.content
            else -> m.toString()
        }
    }

    @Test fun turnOffersAllFm1ToolsBuildsThePromptAndReturnsTraces() = runBlocking {
        val d = FakeDevice()
        val fake = Scripted()
        val session = sessionWithHistory()
        val turn = AssistantAgent.runTurn(session, "Нажми HOME", settings, d, promptExecutor = fake)

        assertEquals("Готово: нажал HOME, экран открыт.", turn.answer)
        assertEquals(1, turn.traces.size, "one tool call was made")
        val trace = turn.traces.single()
        assertEquals("fm1_button", trace.tool)
        assertTrue(trace.args.contains("HOME"), trace.args)
        assertTrue(trace.result.contains("pressed HOME"), trace.result)
        assertEquals(listOf(8 to true, 8 to false), d.presses)

        // First model call: all tools (base 12 + LCP 31), the built-in system prompt + summary, history after summarizedUpTo, current user.
        assertEquals(2, fake.prompts.size, "tool call round, then final answer")
        val expectedTools = setOf(
            "fm1_manual_outline", "fm1_manual_read", "fm1_manual_search",
            "fm1_connect", "fm1_disconnect", "fm1_status", "fm1_events", "fm1_button", "fm1_turn", "fm1_note",
            "fm1_play", "fm1_stop", "fm1_master", "fm1_release_all", "fm1_wait",
        ) + setOf(
            "fm1_lcp_status", "fm1_lcp_get_state", "fm1_lcp_menu", "fm1_lcp_menu_action", "fm1_lcp_confirm", "fm1_lcp_ui_nav",
            "fm1_lcp_param_set", "fm1_lcp_param_delta", "fm1_lcp_param_options", "fm1_lcp_select_track",
            "fm1_lcp_transport", "fm1_lcp_tempo", "fm1_lcp_preset_step", "fm1_lcp_record_set", "fm1_lcp_mute_set", "fm1_lcp_brain_key", "fm1_lcp_scene_select", "fm1_lcp_scene_create", "fm1_lcp_scene_clear", "fm1_lcp_scene_page",
            "fm1_lcp_pattern_select", "fm1_lcp_pattern_clear", "fm1_lcp_pattern_clone", "fm1_lcp_pattern_length", "fm1_lcp_clip_paste",
            "fm1_lcp_step_toggle", "fm1_lcp_track_steps", "fm1_lcp_drum_steps", "fm1_lcp_drum_step_toggle",
            "fm1_lcp_project_list", "fm1_lcp_project_save", "fm1_lcp_project_load",
            "fm1_lcp_song_play", "fm1_lcp_song_edit_slot", "fm1_lcp_song_action", "fm1_lcp_song_stop",
            "fm1_bank_info", "fm1_bank_read", "fm1_bank_list_staged", "fm1_bank_plan_add_sample", "fm1_bank_plan_remove_sample", "fm1_bank_plan_replace_sample", "fm1_bank_commit", "fm1_bank_abort",
            "fm1_audio_analyze", "review_audio",
            "fm1_template_list", "fm1_template_plan", "fm1_template_apply",
            "fm1_midi_note", "fm1_midi_cc", "fm1_midi_record_steps", "fm1_midi_listen",
            "fm1_sample_generate",
            "fm1_pattern_generate",
            "fm1_texture_generate",
            "fm1_midi_loop_generate", "fm1_midi_loop_play", "fm1_midi_loop_stop",
            "fm1_sample_pack_generate", "fm1_kit_build", "fm1_generated_library",
            "shrub_cc", "shrub_nrpn", "shrub_program", "shrub_transport", "shrub_seq_select",
            "shrub_drum_pattern", "shrub_macro", "shrub_clock", "shrub_listen", "shrub_arrangement",
            "fm1_ai_append", "fm1_ai_undo", "fm1_ai_track_info",
            "fm1_ai_get_phrase", "fm1_ai_develop", "fm1_ai_ab_diff", "fm1_ai_assist",
        )
        assertEquals(expectedTools, fake.toolNames.first().toSet())
        val first = promptText(fake.prompts.first())
        assertTrue(first.contains(AssistantAgent.DEFAULT_SYSTEM.take(60)), first.take(300))
        assertTrue(first.contains("SUMMARY-MARKER"), "session summary goes into the system prompt: $first")
        assertTrue(first.contains("Открыт экран Steps"), "history after summarizedUpTo is included: $first")
        assertFalse(first.contains("OLD-MESSAGE-BEFORE-SUMMARY"), "history before summarizedUpTo is replaced by the summary")
        assertTrue(first.contains("Нажми HOME"), first)
        assertEquals(1, Regex("user:Нажми HOME").findAll(first).count(), "the current user message appears once: $first")
        // The current user message is the last prompt message.
        assertEquals("Нажми HOME", (fake.prompts.first().messages.last() as Message.User).content)

        // Second call sees the tool result as a Tool.Result message.
        val second = promptText(fake.prompts[1])
        assertTrue(second.contains("pressed HOME"), second.takeLast(400))
    }

    @Test fun customSystemPromptReplacesTheDefaultButKeepsTheSummary() = runBlocking {
        val fake = Scripted(toolCall = null)
        val custom = AssistantSettings(systemPrompt = "CUSTOM-PROMPT: отвечай одной строкой")
        val turn = AssistantAgent.runTurn(sessionWithHistory(), "привет", custom, FakeDevice(), promptExecutor = fake)
        assertTrue(turn.answer.isNotBlank())
        assertTrue(turn.traces.isEmpty(), "no tool call was made")
        val text = promptText(fake.prompts.single())
        assertTrue(text.contains("CUSTOM-PROMPT: отвечай одной строкой"), text.take(300))
        assertFalse(text.contains(AssistantAgent.DEFAULT_SYSTEM.take(40)), "the built-in rules are not smuggled back in")
        assertTrue(text.contains("SUMMARY-MARKER"), text)
    }

    @Test fun networkOrModelFailureBecomesAnAnswerNotAnException() = runBlocking {
        val turn = AssistantAgent.runTurn(sessionWithHistory(), "Нажми HOME", settings, FakeDevice(), promptExecutor = Scripted(fail = IllegalStateException("HTTP 500 upstream boom")))
        assertTrue(turn.answer.contains("Не удалось получить ответ от модели"), turn.answer)
        assertTrue(turn.answer.contains("boom"), "the short reason is shown: ${turn.answer}")
        assertFalse(turn.answer.contains("test-key"), "the API key never leaks into an answer: ${turn.answer}")
    }

    @Test fun onlyTheRouterAiOpenAiCompatibleDefaultsAreUsed() {
        val defaults = AssistantSettings().resolved()
        assertEquals("https://routerai.ru/api/v1", defaults.endpoint)
        assertEquals("~deepseek/deepseek-v4-flash-latest", defaults.model)
        // The same OpenAI-compatible model descriptor the tutor uses (tools + chat completions).
        val model = TutorAgent.model(defaults.model)
        assertEquals("~deepseek/deepseek-v4-flash-latest", model.id)
        assertTrue(model.capabilities.contains(ai.koog.prompt.llm.LLMCapability.Tools))
        assertTrue(model.capabilities.contains(ai.koog.prompt.llm.LLMCapability.OpenAIEndpoint.Completions))
    }

    @Test fun summarizerCallFailsSoftlyWhenTheEndpointIsUnusable(): Unit = runBlocking {
        // No network is touched: an unusable endpoint yields null, so the summary falls back deterministically.
        assertEquals(null, AssistantAgent.summarize("not-a-url", "", "", "sys", "user"))
        val fallback = AssistantSummarizer.fallback(listOf(ChatMessage("user", "hello")))
        assertNotNull(fallback)
        assertTrue(fallback.contains("hello"), fallback)
        Unit
    }

    @Test fun defaultIterationBudgetMatchesToolBudgetAndLimitErrorDoesNotBlameEndpoint() {
        assertEquals(503, AssistantAgent.DEFAULT_MAX_ITERATIONS)
        assertEquals(2 * AssistantToolSet.DEFAULT_MAX_OPS + 3, AssistantAgent.DEFAULT_MAX_ITERATIONS,
            "Koog SINGLE_RUN_SEQUENTIAL: iterations = 3 + 2*R, so 503 iterations are needed for 250 sequential tool calls")
        val limit = AssistantAgent.failureAnswer(RuntimeException("maxAgentIterations reached"), 503)
        assertTrue(limit.contains("лимиту шагов"), limit)
        assertTrue(limit.contains("maxAgentIterations=503"), limit)
        assertTrue(limit.contains("не ошибка Endpoint"), limit)
        assertFalse(limit.contains("Проверь Endpoint"), limit)
        val net = AssistantAgent.failureAnswer(IllegalStateException("HTTP 500"), 503)
        assertTrue(net.contains("Не удалось получить ответ от модели"), net)
    }

    @Test fun promptsDoNotStateAStaleOrWrongLimit() {
        val prompts = AssistantAgent.DEFAULT_SYSTEM + "\n" + AssistantManual.PROMPT
        for (stale in listOf("36 итерац", "36 шаг", "8 итерац", "8 шаг", "лимит 36", "лимит 8", "maxAgentIterations",
            "лимит 16 операций", "16 операций на ход", "до 16 операций", "17-й вызов",
            "бюджет 500", "500 операций", "из 500", "до 500", "501-й", "лимит 500")) {
            assertFalse(prompts.contains(stale), "prompt states a stale limit: $stale")
        }
        // The manual states the real per-turn device budget, matching AssistantToolSet.
        assertEquals(AssistantToolSet.DEFAULT_MAX_OPS, 250)
        assertContains(AssistantManual.PROMPT, "бюджет 250")
        assertContains(AssistantManual.PROMPT, "250 операций")
        // Iterations are counted by Koog graph nodes: iterations = 3 + 2*R. One tool call per round
        // is the slowest case, so the iteration budget must be at least 3 + 2*250 = 503 to make all
        // 250 operations actually reachable.
        assertTrue(AssistantAgent.DEFAULT_MAX_ITERATIONS >= 2 * AssistantToolSet.DEFAULT_MAX_OPS + 3,
            "iteration budget must not cut the user turn off before 250 sequential tool calls")
        assertTrue(AssistantToolSet.DEFAULT_MAX_OPS > 16, "per-turn tool budget must be raised above the old 16")
        assertFalse(prompts.contains("500"), "stale 500 budget wording in prompt/manual")
    }

    @Test fun twelveStepPlanNowFitsTheDefaultLimit() = runBlocking {
        val calls = (1..12).map { i -> "fm1_wait" to "{\"ms\":$i}" }
        val fake = Seq(calls, finalAnswer = "План из 12 шагов выполнен.")
        val turn = AssistantAgent.runTurn(sessionWithHistory(), "сделай план", settings, FakeDevice(), promptExecutor = fake)
        assertEquals("План из 12 шагов выполнен.", turn.answer)
        assertEquals(12, turn.traces.size)
        assertTrue(turn.traces.all { it.tool == "fm1_wait" && it.result.startsWith("waited") }, turn.traces.joinToString { it.result })
    }

    @Test fun twoHundredFiftySequentialToolCallsFitThe503IterationBudget() = runBlocking {
        // Worst case: the model emits exactly one tool call per agent round. With Koog's
        // SINGLE_RUN_SEQUENTIAL counting iterations = 3 + 2*R, 503 iterations must still allow the
        // full 250-operation budget to be spent; a 251st call would be refused.
        val calls = (1..250).map { "fm1_status" to "{}" }
        val fake = Seq(calls, finalAnswer = "Все 250 операций выполнены.")
        val device = FakeDevice()
        val turn = AssistantAgent.runTurn(sessionWithHistory(), "сделай 250 шагов", settings, device, promptExecutor = fake)
        assertEquals("Все 250 операций выполнены.", turn.answer)
        assertEquals(250, turn.traces.size, "all 250 sequential tool calls must run within 503 iterations")
        assertTrue(turn.traces.all { it.tool == "fm1_status" }, turn.traces.joinToString { it.tool })
        assertTrue(turn.traces.none { it.result.contains("limit reached") }, turn.traces.joinToString { it.result })
        assertEquals(250, device.snapshotReads, "each of the 250 calls reached the device")
    }

    private fun assertRecipeFits(recipe: List<Pair<String, String>>, device: LcpDevice, turn: AssistantTurn, expectedOps: Int) {
        assertEquals(expectedOps, recipe.size, "manual route must have $expectedOps operations")
        assertTrue(turn.answer.startsWith("Бит записан"), turn.answer)
        assertEquals(expectedOps, turn.traces.size, "exact manual route must produce $expectedOps traces")
        assertTrue(turn.traces.all { it.result.isNotBlank() }, "every accepted tool call must return a result")
        assertTrue(turn.traces.none { it.result.contains("Device operation limit") }, turn.traces.joinToString { it.result })
        assertTrue(turn.traces.none { it.result.contains("LCP недоступен") }, turn.traces.joinToString { it.result })
        assertTrue(turn.traces.none { it.result.contains("повторный вызов") }, turn.traces.joinToString { it.result })
        assertTrue(turn.traces.none { it.result.contains("error:") }, turn.traces.joinToString { it.result })
        assertTrue(device.lcpCommands >= 14, "device received the actual LCP commands: ${device.lcpCommands}")
        Unit
    }

    @Test fun minimalTechnoRecipeRunsInBudgetAndStopsAfterLcpUnavailable() = runBlocking {
        // Exact manual route for an empty T1/P1: 16 operations including the leading fm1_status and
        // fm1_lcp_status. Well over the old 8-iteration limit and within the 503-iteration + 250-op budget.
        val recipe = mutableListOf(
            "fm1_status" to "{}",
            "fm1_lcp_status" to "{}",
            "fm1_lcp_tempo" to "{\"bpm\":130.0}",
            "fm1_lcp_select_track" to "{\"trk\":0}",
            "fm1_lcp_drum_steps" to "{\"trk\":0,\"sound\":-1,\"page\":0}",
        )
        for (step in listOf(0, 4, 8, 12)) recipe += "fm1_lcp_drum_step_toggle" to "{\"trk\":0,\"sound\":0,\"step\":$step}"
        for (step in listOf(2, 6, 10, 14)) recipe += "fm1_lcp_drum_step_toggle" to "{\"trk\":0,\"sound\":2,\"step\":$step}"
        for (step in listOf(4, 12)) recipe += "fm1_lcp_drum_step_toggle" to "{\"trk\":0,\"sound\":3,\"step\":$step}"
        recipe += "fm1_lcp_transport" to "{\"mode\":\"play\"}"
        assertEquals(16, recipe.size, "manual route must be exactly 16 ops incl. status")
        val device = LcpDevice()
        val turn = AssistantAgent.runTurn(sessionWithHistory(), "накидай бит минимал техно", settings, device, promptExecutor = Seq(recipe, "Бит записан: kick 0/4/8/12, hat 2/6/10/14, clap 4/12."))
        assertRecipeFits(recipe, device, turn, 16)
        assertEquals("fm1_status", turn.traces.first().tool)
        assertEquals("fm1_lcp_status", turn.traces[1].tool)
        assertEquals("fm1_lcp_transport", turn.traces.last().tool)
        assertContains(turn.traces[1].result, "\"available\":true")

        // Stock LOOM-8 v0.47: the model probes LCP once, tries two more LCP tools and must be stopped by the latch.
        val stockCalls = listOf(
            "fm1_status" to "{}",
            "fm1_lcp_status" to "{}",
            "fm1_lcp_menu" to "{}",
            "fm1_lcp_tempo" to "{\"bpm\":130.0}",
        )
        val stock = FakeDevice()
        val stockTurn = AssistantAgent.runTurn(sessionWithHistory(), "накидай бит", settings, stock, promptExecutor = Seq(stockCalls, "На устройстве стоковая прошивка; для шагов нужна LOOM-8 Control 0.47."))
        assertTrue(stockTurn.answer.contains("LOOM-8 Control 0.47"), stockTurn.answer)
        val lcpTraces = stockTurn.traces.filter { it.tool.startsWith("fm1_lcp_") }
        assertEquals(3, lcpTraces.size)
        assertContains(lcpTraces[0].result, "\"available\":false")
        assertContains(lcpTraces[1].result, "не повторяй LCP-инструменты")
        assertContains(lcpTraces[2].result, "не повторяй LCP-инструменты")
    }
}