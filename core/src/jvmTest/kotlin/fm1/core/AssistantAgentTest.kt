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
    private class FakeDevice : AssistantDevice {
        var connects = 0
        var presses = ArrayList<Pair<Int, Boolean>>()
        val snapshot = DeviceSnapshot(
            connected = true, name = "FM-1", firmware = "loom8", version = "v0.46", source = "sr",
            capabilities = Fm1Capabilities(buttons = true, encoders = true, keys = true, notes = true, transport = true, menuGuard = true, firmware = Fm1Firmware.LOOM8, stateText = true, master = true),
            page = "Steps", menu = "SEQ", rawText = "Steps page 2 of 5, T1, stopped, tempo 128",
        )

        override suspend fun connect(): DeviceSnapshot { connects++; return snapshot }
        override suspend fun disconnect() {}
        override suspend fun snapshot(): DeviceSnapshot = snapshot
        override suspend fun drainEvents(): List<AssistantEvent> = emptyList()
        override suspend fun press(id: Int, down: Boolean): Boolean { presses += id to down; return true }
        override suspend fun turn(encoder: Int, clicks: Int): Boolean = true
        override suspend fun master(value: Int): Boolean = true
        override suspend fun releaseAll() {}
        override suspend fun play(): Boolean = true
        override suspend fun stop(): Boolean = true
        override suspend fun setFirmware(fw: Fm1Firmware) {}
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

    @Test fun summarizerCallFailsSoftlyWhenTheEndpointIsUnusable() = runBlocking {
        // No network is touched: an unusable endpoint yields null, so the summary falls back deterministically.
        assertEquals(null, AssistantAgent.summarize("not-a-url", "", "", "sys", "user"))
        assertNotNull(AssistantSummarizer.fallback(listOf(ChatMessage("user", "hello"))))
    }
}