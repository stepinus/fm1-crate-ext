package fm1.core

import ai.koog.agents.core.tools.ToolDescriptor
import ai.koog.prompt.dsl.Prompt
import ai.koog.prompt.executor.model.PromptExecutor
import ai.koog.prompt.llm.LLModel
import ai.koog.prompt.message.ContentPart
import ai.koog.prompt.message.Message
import ai.koog.prompt.message.ResponseMetaInfo
import ai.koog.prompt.streaming.StreamFrame
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.Clock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The tutor as a Koog team of agents, with a stand-in model and a stand-in page reader: no network,
 * no real model. The fake model answers like a planner (with a readPage tool call, then a plan) and
 * like a section writer (one section per run), so the plan → section split is what gets tested.
 */
class TutorAgentTest {
    private val plan = """
        {"title":"X0X course","sections":[
          {"title":"S1 Start","goal":"G1 find the 909","sources":["https://example.com/manual/"]},
          {"title":"S2 Patterns","goal":"G2 chain patterns","sources":["https://example.com/manual/"]}
        ]}
    """.trimIndent()

    private fun module(title: String) = """
        {"modules":[{"title":"$title","steps":[
          {"text":"Press PLAY to start","highlight":"PLAY","expect":"Sound","source":"https://example.com/manual/"}
        ]}]}
    """.trimIndent()

    /** A model that plays the planner or a section writer, depending on which agent is asking. */
    private class Scripted(
        val planner: (Scripted, Prompt) -> List<Message.Response>,
        val writer: (Scripted, Prompt) -> List<Message.Response>,
    ) : PromptExecutor {
        val systems = ArrayList<String>()
        val users = ArrayList<String>()
        val tools = ArrayList<List<ToolDescriptor>>()
        private val meta = ResponseMetaInfo.create(Clock.System)

        override suspend fun execute(prompt: Prompt, model: LLModel, tools: List<ToolDescriptor>): List<Message.Response> {
            this.tools += tools
            val system = prompt.messages.filterIsInstance<Message.System>().joinToString("\n") { it.content }
            systems += system
            users += prompt.messages.filterIsInstance<Message.User>().joinToString("\n") { it.content }
            return if ("planning the lesson" in system) planner(this, prompt) else writer(this, prompt)
        }

        fun assistant(text: String): List<Message.Response> = listOf(Message.Assistant(text, meta, "stop"))
        fun toolCall(url: String): List<Message.Response> = listOf(
            Message.Tool.Call(id = "call-${systems.size}", tool = "readPage", content = """{"url":"$url"}""", metaInfo = meta)
        )

        fun readFirstThen(answer: String): (Scripted, Prompt) -> List<Message.Response> = { s, p ->
            if (p.messages.lastOrNull() !is Message.Tool.Result) s.toolCall("https://example.com/manual/") else s.assistant(answer)
        }

        override fun executeStreaming(prompt: Prompt, model: LLModel, tools: List<ToolDescriptor>): Flow<StreamFrame> = emptyFlow()
        override suspend fun moderate(prompt: Prompt, model: LLModel): ai.koog.prompt.dsl.ModerationResult = error("not used")
        override fun close() {}
    }

    private fun promptText(p: Prompt): String = p.messages.joinToString("\n") { m ->
        when (m) {
            is Message.System -> "system:" + m.content
            is Message.User -> "user:" + m.content
            is Message.Assistant -> "assistant:" + m.parts.filterIsInstance<ContentPart.Text>().joinToString("") { it.text }
            is Message.Tool.Call -> "call:" + m.tool + ":" + m.content
            is Message.Tool.Result -> "result:" + m.content
            else -> m.toString()
        }
    }

    @Test fun plannerPlansAndEverySectionGetsItsOwnWriterAgent() = runBlocking {
        val read = ArrayList<String>()
        val fake = Scripted(
            planner = { s, p ->
                if (p.messages.lastOrNull() !is Message.Tool.Result) s.toolCall("https://example.com/manual/")
                else s.assistant(plan)
            },
            writer = { s, p ->
                s.assistant(module(if ("G2 chain patterns" in promptText(p)) "S2 Patterns" else "S1 Start"))
            },
        )

        val course = TutorAgent.generate(
            entryName = "X0X",
            author = "Charles Vestal",
            version = "1.4",
            readme = "# X0X\n- **Read the manual**: <https://example.com/manual/>",
            links = listOf("https://example.com/manual/"),
            baseUrl = "https://api.example.com/v1",
            apiKey = "test",
            model = "test-model",
            readPage = { url -> read += url; "MANUAL PAGE: the 909 has eleven voices" },
            promptExecutor = fake,
        )

        // The lesson: the planner's title, one module per section, in order, sanitized.
        assertEquals("X0X course", course.title)
        assertEquals("X0X", course.firmware)
        assertEquals(listOf("S1 Start", "S2 Patterns"), course.modules.map { it.title })
        assertEquals(2, course.stepCount)
        assertEquals("https://example.com/manual/", course.modules[0].steps[0].source)

        // Planner: two calls (ask for the page, then plan). Then one writer call per section: four in all.
        assertEquals(4, fake.systems.size)
        assertTrue("planning the lesson" in fake.systems[0] && "planning the lesson" in fake.systems[1])
        assertTrue("You write ONE section" in fake.systems[2] && "You write ONE section" in fake.systems[3])
        // Each writer got its own section: title and goal of S1, then of S2.
        assertTrue("S1 Start" in fake.users[2] && "G1 find the 909" in fake.users[2])
        assertTrue("S2 Patterns" in fake.users[3] && "G2 chain patterns" in fake.users[3])
        // The tool was offered as readPage to every agent, and the manual was read once (shared cache).
        assertTrue(fake.tools.all { t -> t.map { it.name } == listOf("readPage") })
        assertEquals(listOf("https://example.com/manual/"), read)
    }

    @Test fun toolResultReachesThePlannerBeforeItPlans() = runBlocking {
        val seen = ArrayList<String>()
        val fake = Scripted(
            planner = { s, p ->
                seen += promptText(p)
                if (p.messages.lastOrNull() !is Message.Tool.Result) s.toolCall("https://example.com/manual/")
                else s.assistant(plan)
            },
            writer = { s, _ -> s.assistant(module("S1 Start")) },
        )
        TutorAgent.generate(
            "X0X", "Charles Vestal", "1.4", "README [manual](https://example.com/manual/)", listOf("https://example.com/manual/"),
            "https://api.example.com/v1", "test", "m",
            readPage = { "MANUAL PAGE: the 909 has eleven voices" },
            promptExecutor = fake,
        )
        assertEquals(2, seen.size, "planner talks twice: it asks for the page, then plans")
        assertTrue("MANUAL PAGE: the 909 has eleven voices" in seen[1], seen[1])
        assertTrue("result:" in seen[1])
        assertTrue("MANUAL PAGE" !in seen[0])
    }

    @Test fun theOwnersSystemPromptGoesToPlannerAndEveryWriter() = runBlocking {
        val fake = Scripted(
            planner = { s, _ -> s.assistant(plan) },
            writer = { s, p -> s.assistant(module(if ("G2 chain patterns" in promptText(p)) "S2 Patterns" else "S1 Start")) },
        )
        val custom = "Пиши урок по-русски, коротко. CUSTOM-OWNER-MARKER"
        TutorAgent.generate(
            "X0X", "Charles Vestal", "1.4", "README", listOf("https://example.com/manual/"),
            "https://api.example.com/v1", "test", "m",
            systemPrompt = custom, readPage = { "page" }, promptExecutor = fake,
        )
        assertEquals(3, fake.systems.size)
        for (s in fake.systems) {
            assertTrue(custom in s, "every agent got the owner's prompt: ${s.take(120)}")
            // The built-in default language rule is not smuggled back in when the owner wrote their own.
            assertTrue(TutorPrompt.LANGUAGE_RULE !in s)
        }
        assertTrue("planning the lesson" in fake.systems[0])
        assertTrue("You write ONE section" in fake.systems[1])
    }

    @Test fun theDefaultPromptCarriesTheRussianLanguageRule() = runBlocking {
        val fake = Scripted(
            planner = { s, _ -> s.assistant(plan) },
            writer = { s, _ -> s.assistant(module("S1 Start")) },
        )
        TutorAgent.generate(
            "X0X", "Charles Vestal", "1.4", "README", listOf("https://example.com/manual/"),
            "https://api.example.com/v1", "test", "m",
            systemPrompt = "   ", readPage = { "page" }, promptExecutor = fake,
        )
        assertTrue(fake.systems.isNotEmpty())
        for (s in fake.systems) assertTrue("in Russian" in s && TutorPrompt.SYSTEM.take(60) in s)
    }

    @Test fun aBrokenPlanFallsBackToOneSectionAndSectionsAreCapped() = runBlocking {
        val fake = Scripted(
            planner = { s, _ -> s.assistant("I cannot make a plan, sorry") },
            writer = { s, _ -> s.assistant(module("Fallback section")) },
        )
        val course = TutorAgent.generate(
            "X0X", "Charles Vestal", "1.4", "README", listOf("https://example.com/manual/"),
            "https://api.example.com/v1", "test", "m",
            readPage = { "page" }, promptExecutor = fake,
        )
        assertEquals("X0X", course.title)
        assertEquals(listOf("Fallback section"), course.modules.map { it.title })
        assertEquals(2, fake.systems.size, "planner + one fallback writer")

        // A valid plan with more sections than allowed: only maxSections writers run.
        val capped = Scripted(
            planner = { s, _ -> s.assistant(plan) },
            writer = { s, p -> s.assistant(module(if ("G2 chain patterns" in promptText(p)) "S2 Patterns" else "S1 Start")) },
        )
        val one = TutorAgent.generate(
            "X0X", "Charles Vestal", "1.4", "README", listOf("https://example.com/manual/"),
            "https://api.example.com/v1", "test", "m",
            maxSections = 1, readPage = { "page" }, promptExecutor = capped,
        )
        assertEquals(2, capped.systems.size, "planner + one writer for the first section")
        assertEquals(listOf("S1 Start"), one.modules.map { it.title })
    }

    @Test fun plansParseFromFencesProseAndRejectJunk() {
        val p = Tutor.parsePlan("```json\n" + plan + "\n```")
        assertEquals("X0X course", p.title)
        assertEquals(listOf("S1 Start", "S2 Patterns"), p.sections.map { it.title })
        assertEquals("G2 chain patterns", p.sections[1].goal)
        assertEquals(listOf("https://example.com/manual/"), p.sections[0].sources)
        val wrapped = Tutor.parsePlan("Here is the plan:\n" + plan + "\nEnjoy.")
        assertEquals(2, wrapped.sections.size)
        assertFailsWith<IllegalArgumentException> { Tutor.parsePlan("no json here") }
    }

    @Test fun readPageToolStopsAfterItsPageLimitAndExplainsBadLinks() = runBlocking {
        val asked = ArrayList<String>()
        val tool = ReadPageTool({ url -> asked += url; "text of $url" }, maxPages = 2)
        assertEquals("text of https://a.example/", tool.execute(ReadPageArgs("https://a.example/")))
        assertEquals("text of https://b.example/", tool.execute(ReadPageArgs("https://b.example/")))
        assertTrue("limit" in tool.execute(ReadPageArgs("https://c.example/")))
        assertEquals(listOf("https://a.example/", "https://b.example/"), asked)

        val bad = ReadPageTool({ url -> "text of $url" })
        assertTrue("Only absolute http(s)" in bad.execute(ReadPageArgs("/manual/")))
        val failing = ReadPageTool({ error("HTTP 403") })
        assertTrue("Could not read https://x.example/: HTTP 403" in failing.execute(ReadPageArgs("https://x.example/")))
        assertEquals("readPage", tool.name)
    }

    @Test fun gitHubFileLinksBecomeRawFiles() {
        assertEquals(
            "https://raw.githubusercontent.com/charlesvestal/fm1-x0x/v1.4/README.md",
            PageReader.normalize("https://github.com/charlesvestal/fm1-x0x/blob/v1.4/README.md"),
        )
        assertEquals(
            "https://raw.githubusercontent.com/dmajka/elixir/main/docs/manual.md",
            PageReader.normalize("https://github.com/dmajka/elixir/blob/main/docs/manual.md#L10"),
        )
        assertEquals(
            "https://raw.githubusercontent.com/dmajka/elixir/v1.7.1/README.md",
            PageReader.normalize("https://github.com/dmajka/elixir/raw/v1.7.1/README.md?raw=true"),
        )
        assertEquals(
            "https://raw.githubusercontent.com/o/r/refs/heads/main/manual.md",
            PageReader.normalize("https://www.github.com/o/r/blob/refs/heads/main/manual.md"),
        )
        // Already raw, a manual site, a repo root or a tree page are left alone.
        assertEquals("https://raw.githubusercontent.com/o/r/main/README.md", PageReader.normalize("https://raw.githubusercontent.com/o/r/main/README.md"))
        assertEquals("https://charlesvestal.github.io/fm1-x0x/manual/", PageReader.normalize("https://charlesvestal.github.io/fm1-x0x/manual/"))
        assertEquals("https://github.com/charlesvestal/fm1-x0x", PageReader.normalize("https://github.com/charlesvestal/fm1-x0x"))
        assertEquals("https://github.com/o/r/tree/main/docs", PageReader.normalize("https://github.com/o/r/tree/main/docs"))
    }

    @Test fun pageReaderUsesPlainHttpAndKeepsRawFilesAndHtmlLinks() = runBlocking {
        // A GitHub blob link: the transport is asked for the raw URL, and markdown comes back as is.
        val asked = ArrayList<String>()
        val readme = PageReader.read("https://github.com/dmajka/elixir/blob/v1.7.1/README.md") { url ->
            asked += url
            "# Elixir\nBefore you install…"
        }
        assertEquals(listOf("https://raw.githubusercontent.com/dmajka/elixir/v1.7.1/README.md"), asked)
        assertTrue("# Elixir" in readme && "Before you install" in readme)

        // An HTML manual on its own site: turned into text, its same-site links appended for the planner.
        val html = "<html><body><h1>X0X manual</h1><p>Press PLAY.</p><p>Next: <a href=\"/fm1-x0x/quickstart/\">Quick start</a></p><p><a href=\"/fm1-x0x/manual-ja/\">Japanese</a></p></body></html>"
        val page = PageReader.read("https://charlesvestal.github.io/fm1-x0x/manual/") { html }
        assertTrue("X0X manual" in page && "Press PLAY." in page, page)
        assertTrue("https://charlesvestal.github.io/fm1-x0x/quickstart/" in page, page)
        // A translated variant of the same page (manual-ja) is not offered as a subpage.
        assertTrue("/fm1-x0x/manual-ja/" !in page, page)
        assertTrue("!doctype" !in page && "<h1>" !in page)

        // A flaky transport is retried once; a permanent failure comes back as a message for the model.
        var tries = 0
        val retried = PageReader.read("https://a.example/") { tries++; if (tries == 1) error("Connect timed out") else "page text" }
        assertEquals("page text", retried)
        assertEquals(2, tries)
        var failing = 0
        val err = runCatching { PageReader.read("https://a.example/") { failing++; error("Connect timed out") } }
        assertEquals(2, failing)
        assertTrue("Connect timed out" in (err.exceptionOrNull()?.message.orEmpty()))

        // A bad link or an empty page fails with a message the tool can hand back to the model.
        assertFailsWith<IllegalArgumentException> { PageReader.read("/manual/") }
        assertFailsWith<IllegalStateException> { PageReader.read("https://a.example/") { "   " } }
        assertTrue("Only absolute http(s)" in ReadPageTool({ "/manual/" }).execute(ReadPageArgs("/manual/")))
    }

    @Test fun endpointsAndModelsFitOpenAICompatibleServers() {
        assertEquals("https://api.openai.com/v1/" to "chat/completions", TutorAgent.endpoint("https://api.openai.com/v1"))
        assertEquals("https://api.openai.com/v1/" to "chat/completions", TutorAgent.endpoint("https://api.openai.com/v1/chat/completions"))
        assertEquals("https://api.openai.com/v1/" to "chat/completions", TutorAgent.endpoint("https://api.openai.com/"))
        assertEquals("http://10.0.2.2:1234/v1/" to "chat/completions", TutorAgent.endpoint("http://10.0.2.2:1234/v1"))
        assertEquals("http://127.0.0.1:8080/v1/" to "chat/completions", TutorAgent.endpoint("http://127.0.0.1:8080"))
        val m = TutorAgent.model("llama-3.1-8b")
        assertEquals("llama-3.1-8b", m.id)
        assertNotNull(m.provider)
        assertEquals("gpt-4o-mini", TutorAgent.model("  ").id)
    }

    @Test fun eachGoalReachesThePlannerAndEveryWriterAndIsStoredOnTheCourse() = runBlocking {
        for (goal in TutorGoal.entries) {
            val fake = Scripted(
                planner = { s, _ -> s.assistant(plan) },
                writer = { s, p -> s.assistant(module(if ("G2 chain patterns" in promptText(p)) "S2 Patterns" else "S1 Start")) },
            )
            val course = TutorAgent.generate(
                "X0X", "Charles Vestal", "1.4", "README", listOf("https://example.com/manual/"),
                "https://api.example.com/v1", "test", "m",
                goal = goal, readPage = { "page" }, promptExecutor = fake,
            )
            assertEquals(goal.id, course.goal)
            // Planner and every writer carry the goal's musical scenario and the x0x-only note.
            assertTrue(fake.systems.isNotEmpty())
            for (s in fake.systems) {
                assertTrue(TutorPrompt.goalGuide(goal).take(50) in s, "goal guide missing for $goal")
                assertTrue("supports only the x0x firmware" in s, "x0x note missing for $goal")
            }
            assertTrue(fake.users.any { "Learning goal: ${TutorPrompt.goalBrief(goal).take(20)}" in it }, "goal brief missing in writer user message")
        }
        // The three scenarios are distinct and concrete.
        assertTrue("124–130 BPM" in TutorPrompt.goalGuide(TutorGoal.LIVE) && "4-on-the-floor" in TutorPrompt.goalGuide(TutorGoal.LIVE))
        assertTrue("Stage 1, sound design" in TutorPrompt.goalGuide(TutorGoal.PRODUCTION) && "Stage 4, arrangement" in TutorPrompt.goalGuide(TutorGoal.PRODUCTION))
        assertTrue(TutorPrompt.goalGuide(TutorGoal.OTHER) != TutorPrompt.goalGuide(TutorGoal.LIVE))
    }

    @Test fun nonX0xFirmwareIsRefusedBeforeAnyAgentRuns() = runBlocking {
        val fake = Scripted(
            planner = { s, _ -> s.assistant(plan) },
            writer = { s, _ -> s.assistant(module("x")) },
        )
        val error = runCatching {
            TutorAgent.generate(
                "Elixir", "Dan Majka", "1.7.1", "README", listOf("https://example.com/manual/"),
                "https://api.example.com/v1", "test", "m",
                readPage = { "page" }, promptExecutor = fake,
            )
        }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException, "expected a refusal, got $error")
        assertEquals(Tutor.X0X_ONLY, error?.message)
        assertTrue(fake.systems.isEmpty() && fake.users.isEmpty(), "no model call should run for a non-x0x firmware")
    }
}