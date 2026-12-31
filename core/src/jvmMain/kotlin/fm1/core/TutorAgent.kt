package fm1.core

import ai.koog.agents.core.agent.AIAgent
import ai.koog.agents.core.agent.config.AIAgentConfig
import ai.koog.agents.core.agent.singleRunStrategy
import ai.koog.agents.core.tools.SimpleTool
import ai.koog.agents.core.tools.ToolArgs
import ai.koog.agents.core.tools.ToolRegistry
import ai.koog.agents.core.tools.annotations.LLMDescription
import ai.koog.prompt.dsl.prompt
import ai.koog.prompt.executor.clients.openai.OpenAIClientSettings
import ai.koog.prompt.executor.clients.openai.OpenAILLMClient
import ai.koog.prompt.executor.llms.SingleLLMPromptExecutor
import ai.koog.prompt.executor.model.PromptExecutor
import ai.koog.prompt.llm.LLMCapability
import ai.koog.prompt.llm.LLMProvider
import ai.koog.prompt.llm.LLModel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable

/** What the agent's `readPage` tool takes: one absolute URL. */
@LLMDescription("Reads one web page, such as a firmware manual or a quick start page, and returns its text together with the links on it.")
@Serializable
data class ReadPageArgs(
    @property:LLMDescription("Absolute http(s) address of the page to read")
    val url: String,
) : ToolArgs

/**
 * `readPage(url)` as a Koog tool. Pages are read with the app's plain HTTP client ([PageReader]),
 * which turns HTML into text with its same-site links and GitHub blob links into raw files, so the
 * agent can follow a multi-page manual on its own without a crawler here. Calls are capped so a
 * chatty model cannot read forever.
 */
class ReadPageTool(
    private val readPage: (String) -> String,
    private val maxPages: Int = TutorAgent.MAX_PAGES,
) : SimpleTool<ReadPageArgs>() {
    override val argsSerializer: KSerializer<ReadPageArgs> = ReadPageArgs.serializer()
    override val name: String = "readPage"
    override val description: String =
        "Read an http(s) web page (GitHub file links are read as raw files) and return its text and links. " +
            "Use it on the firmware's manual and on the pages that manual links to (quick start, reference). " +
            "At most $maxPages pages can be read for one lesson."
    private var calls = 0

    override suspend fun doExecute(args: ReadPageArgs): String {
        val url = args.url.trim()
        if (!url.startsWith("https://") && !url.startsWith("http://")) return "Only absolute http(s) links can be read: $url"
        if (calls >= maxPages) return "Page limit reached ($maxPages pages). Write the lesson with what you have read."
        calls++
        return runCatching { readPage(url) }.getOrElse { e ->
            "Could not read $url: ${(e.message ?: "unknown error").take(200)}"
        }
    }
}

/**
 * Reads one page with the app's own plain HTTP client ([Http.getText]): no third-party reader
 * service and no API keys. GitHub file links are rewritten to raw.githubusercontent.com, so a
 * README or a doc page in the firmware's repository comes back as plain text; HTML pages are
 * turned into text and their same-site links are appended so the planner can read the manual
 * page by page. [get] is injectable for tests.
 */
object PageReader {
    private const val MAX_BYTES = 600_000L
    private val ghFile = Regex("""^https?://(?:www\.)?github\.com/([^/]+)/([^/]+)/(?:blob|raw)/(.+)$""", RegexOption.IGNORE_CASE)
    private val HTML_LIKE = Regex("(?i)<(!doctype|html|body|head|div|p|a)\\b")

    /**
     * `https://github.com/<owner>/<repo>/blob/<branch>/<path>` (or `/raw/…`) becomes
     * `https://raw.githubusercontent.com/<owner>/<repo>/<branch>/<path>`; query and fragment are
     * dropped there (a raw file has no use for `#L10`). Any other URL is returned trimmed, as is.
     */
    fun normalize(url: String): String {
        val clean = url.trim().substringBefore('#').substringBefore('?')
        val m = ghFile.matchEntire(clean) ?: return url.trim()
        val (owner, repo, rest) = m.destructured
        return "https://raw.githubusercontent.com/$owner/$repo/${rest.trimStart('/')}"
    }

    fun read(url: String, maxChars: Int = TutorAgent.PAGE_CHARS, get: (String) -> String = { Http.getText(it, MAX_BYTES) }): String {
        val clean = url.trim()
        require(clean.startsWith("https://") || clean.startsWith("http://")) { "Only absolute http(s) links can be read" }
        val target = normalize(clean)
        // A first connection can time out (GitHub Pages does now and then); one short retry is enough.
        var raw: String? = null
        var last: Throwable? = null
        for (attempt in 0 until 2) {
            try {
                raw = get(target); break
            } catch (e: Throwable) {
                last = e
                if (attempt == 0) runCatching { Thread.sleep(500) }
            }
        }
        val body = (raw ?: throw IllegalStateException("Could not read $clean: ${last?.message ?: "unknown error"}", last)).trim()
        if (body.isEmpty()) error("The page is empty")
        val page = if (looksLikeHtml(body)) pageText(target, body) else body
        if (page.isBlank()) error("The page has no readable text")
        return page.take(maxChars)
    }

    private fun looksLikeHtml(s: String) = HTML_LIKE.containsMatchIn(s.take(2_000))

    private fun pageText(url: String, html: String): String {
        val text = TutorManual.htmlToText(html)
        val links = TutorManual.followLinks(url, html, 12)
        return if (links.isEmpty()) text else text + "\n\nLinks on this page:\n" + links.joinToString("\n") { "- $it" }
    }
}

/**
 * The AI Tutor as a team of Koog agents.
 *
 * 1. A planner agent has the README, the links in it and the `readPage` tool. It reads the manual
 *    (and pages the manual links to) and answers with a [TutorPlan]: sections with a goal and the
 *    source URLs they come from.
 * 2. For every section a separate section-writer agent runs: its own system prompt (the owner's
 *    prompt plus the lesson format for one section), its own user message (the section, its goal
 *    and sources) and the same `readPage` tool, sharing a page cache so a page is fetched once.
 *    It answers with the modules of its section in [TutorCourse] shape; the modules are merged
 *    and sanitized like any other model output.
 *
 * If the planner's answer cannot be read, the lesson falls back to a single section so the owner
 * still gets something. The old fixed crawler in [TutorManual] is kept only for its link helpers
 * and as a fallback for tests; the agent reads pages itself.
 */
object TutorAgent {
    const val MAX_PAGES = 6
    const val WRITER_PAGES = 2
    const val PAGE_CHARS = 9_000
    const val MAX_SECTIONS = 5

    /** A model by name for an OpenAI-compatible endpoint: enough capabilities for tools and temperature. */
    fun model(name: String): LLModel = LLModel(
        provider = LLMProvider.OpenAI,
        id = name.trim().ifEmpty { "gpt-4o-mini" },
        capabilities = listOf(
            LLMCapability.Completion,
            LLMCapability.Tools,
            LLMCapability.Temperature,
            LLMCapability.ToolChoice,
            // Koog needs this to pick chat-completions params for a custom model name.
            LLMCapability.OpenAIEndpoint.Completions,
        ),
        contextLength = 128_000,
    )

    /** Splits an OpenAI-compatible base URL (…/v1, …/chat/completions, or a bare host) into base and chat path. */
    fun endpoint(baseUrl: String): Pair<String, String> {
        val raw = baseUrl.trim().trimEnd('/')
        // Koog resolves the chat path relative to the client's base URL: the base must end with '/'
        // (otherwise the last path segment, …/v1, is dropped) and the path must not start with '/'.
        if (raw.endsWith("/chat/completions")) return raw.removeSuffix("/chat/completions") + "/" to "chat/completions"
        val path = runCatching { java.net.URI(raw).path }.getOrNull().orEmpty()
        val base = if (path.isEmpty() || path == "/") "$raw/v1" else raw
        return base + "/" to "chat/completions"
    }

    fun executor(baseUrl: String, apiKey: String): PromptExecutor {
        val (base, chat) = endpoint(baseUrl)
        val settings = OpenAIClientSettings(baseUrl = base, chatCompletionsPath = chat)
        return SingleLLMPromptExecutor(OpenAILLMClient(apiKey = apiKey.trim().ifBlank { "-" }, settings = settings))
    }

    private suspend fun ask(
        executor: PromptExecutor,
        llm: LLModel,
        id: String,
        system: String,
        user: String,
        registry: ToolRegistry,
        maxIterations: Int,
    ): String {
        // Agents share one executor and are not closed one by one; the executor is closed at the end.
        val agent = AIAgent(
            promptExecutor = executor,
            agentConfig = AIAgentConfig(
                prompt = prompt(id) { system(system) },
                model = llm,
                maxAgentIterations = maxIterations,
            ),
            strategy = singleRunStrategy(),
            toolRegistry = registry,
        )
        return agent.run(user)
    }

    /**
     * Plans the lesson with one agent, then writes every section with its own agent. Blocking;
     * call off the UI thread. [systemPrompt] is the owner's editable prompt (null/blank = default).
     * [readPage] and [promptExecutor] are injectable so tests run without a network or a model.
     */
    fun generate(
        entryName: String,
        author: String,
        version: String?,
        readme: String,
        links: List<String>,
        baseUrl: String,
        apiKey: String,
        model: String,
        systemPrompt: String? = null,
        goal: TutorGoal = TutorGoal.LIVE,
        maxSections: Int = MAX_SECTIONS,
        readPage: (String) -> String = { PageReader.read(it) },
        promptExecutor: PromptExecutor? = null,
    ): TutorCourse = runBlocking {
        // Tutor only teaches x0x-family firmware; refuse anything else instead of inventing a lesson.
        require(Tutor.supportsFirmware(entryName)) { Tutor.X0X_ONLY }
        val llm = model(model)
        val executor = promptExecutor ?: executor(baseUrl, apiKey)
        try {
            val pages = HashMap<String, String>()
            val cachedRead: (String) -> String = { url -> pages[url] ?: readPage(url).also { pages[url] = it } }

            // 1) Planner agent: reads the manual with readPage and answers with a plan.
            val planned = runCatching {
                ask(
                    executor, llm, "fm1-tutor-planner",
                    TutorPrompt.planSystem(systemPrompt, MAX_PAGES, maxSections, goal),
                    TutorPrompt.agentUser(entryName, author, version, readme, links),
                    ToolRegistry { tool(ReadPageTool(cachedRead, MAX_PAGES)) },
                    MAX_PAGES * 3 + 4,
                )
            }
            val parsedPlan = planned.getOrNull()?.let { raw -> runCatching { Tutor.parsePlan(raw) }.getOrNull() }
                ?.takeIf { p -> p.sections.any { it.title.isNotBlank() || it.goal.isNotBlank() } }
            // A planner that failed or answered nonsense still leaves one section to write.
            val plan = parsedPlan ?: TutorPlan(
                title = entryName,
                sections = listOf(TutorPlanSection(title = entryName, goal = "A practical tour of $entryName's controls and main features", sources = links)),
            )
            val sections = plan.sections.take(maxSections.coerceIn(1, 12))

            // 2) One writer agent per section: its own prompt, its own run, its own readPage budget.
            val steps = ArrayList<TutorStep>()
            var lastError: Throwable? = planned.exceptionOrNull()
            val titles = sections.map { it.title.ifBlank { entryName } }
            for ((index, section) in sections.withIndex()) {
                val outcome = runCatching {
                    val raw = ask(
                        executor, llm, "fm1-tutor-section-${index + 1}",
                        TutorPrompt.sectionSystem(systemPrompt, WRITER_PAGES, goal),
                        TutorPrompt.sectionUser(entryName, author, version, plan.title, titles, section, readme, links, goal),
                        ToolRegistry { tool(ReadPageTool(cachedRead, WRITER_PAGES)) },
                        WRITER_PAGES * 3 + 4,
                    )
                    Tutor.parse(raw)
                }
                outcome.onSuccess { part ->
                    // A section writer returns steps JSON; tag steps that do not name a module themselves.
                    val moduleTitle = section.title.ifBlank { entryName }
                    steps += part.steps.map { s -> if (s.module.isBlank()) s.copy(module = moduleTitle) else s }
                }
                outcome.onFailure { lastError = it }
            }
            if (steps.isEmpty()) throw lastError ?: IllegalStateException("The tutor did not return any section")
            Tutor.sanitize(
                TutorCourse(title = plan.title.trim().ifBlank { entryName }, firmware = entryName, steps = steps),
                System.currentTimeMillis(),
                goal = goal.id,
            )
        } finally {
            if (promptExecutor == null) runCatching { executor.close() }
        }
    }
}