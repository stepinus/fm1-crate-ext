package fm1.core

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/**
 * JSON storage for assistant chats: `dir/<id>.json`, written atomically (`.tmp` + rename) like
 * [LibraryStore]. A damaged file is skipped when listing and reads as null, never crashes the app.
 */
class AssistantSessionStore(private val dir: File) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false; explicitNulls = false }

    init { dir.mkdirs() }

    private fun safeId(id: String): String? = id.trim().takeIf { it.matches(Regex("[A-Za-z0-9_.-]{1,80}")) }
    private fun file(id: String): File? = safeId(id)?.let { File(dir, "$it.json") }

    /** All saved sessions, newest first. Damaged or unreadable files are skipped. */
    fun list(): List<SessionMeta> {
        val files = dir.listFiles { f -> f.isFile && f.extension == "json" } ?: return emptyList()
        return files.mapNotNull { f ->
            val raw = runCatching { f.readText() }.getOrNull() ?: return@mapNotNull null
            val s = runCatching { json.decodeFromString<ChatSession>(raw) }.getOrNull() ?: return@mapNotNull null
            SessionMeta(
                id = s.id.ifBlank { f.nameWithoutExtension },
                title = s.title.ifBlank { AssistantSession.titleOf(s.messages) },
                updatedAt = s.updatedAt,
                messageCount = s.messages.size,
                summaryPreview = s.summary.trim().take(120),
            )
        }.sortedByDescending { it.updatedAt }
    }

    fun load(id: String): ChatSession? {
        val f = file(id) ?: return null
        if (!f.isFile) return null
        val raw = runCatching { f.readText() }.getOrNull() ?: return null
        return runCatching { json.decodeFromString<ChatSession>(raw) }.getOrNull()
    }

    @Synchronized fun save(session: ChatSession) {
        val f = file(session.id) ?: return
        dir.mkdirs()
        val text = json.encodeToString(session)
        val t = File(dir, "${session.id}.tmp")
        t.writeText(text)
        if (!t.renameTo(f)) { f.writeText(text); t.delete() }
    }

    fun delete(id: String) {
        val f = file(id) ?: return
        runCatching { f.delete() }
        runCatching { File(dir, "$id.tmp").delete() }
    }

    /**
     * A fresh session with an id like `session_<epochMillis>_<8 random hex>` (UUID-derived suffix,
     * checked against already stored files so two sessions in the same millisecond never collide).
     */
    fun newSession(now: Long = System.currentTimeMillis()): ChatSession {
        var id = ""
        repeat(16) {
            val random = UUID.randomUUID().toString().replace("-", "").take(8)
            val candidate = "session_${now}_$random"
            if (!File(dir, "$candidate.json").exists()) { id = candidate; return ChatSession(id = id, title = "New chat", createdAt = now, updatedAt = now) }
        }
        id = "session_${now}_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        return ChatSession(id = id, title = "New chat", createdAt = now, updatedAt = now)
    }
}

/**
 * Merge-safety for background summarization: applies only the summary fields of [summarized]
 * (summary, summarizedUpTo, summaryUpdatedAt) to [latest], and only when [summarized] is a
 * prefix-compatible snapshot of [latest] (its messages are the beginning of [latest]'s messages)
 * and [latest] does not already carry a newer summary. Messages, title and updatedAt of [latest]
 * are never touched, so messages appended while the summary was being generated are kept.
 * Returns null when the two sessions cannot be merged safely.
 */
fun mergeSummaryInto(latest: ChatSession, summarized: ChatSession): ChatSession? {
    if (latest.id != summarized.id) return null
    if (latest.summaryUpdatedAt > summarized.summaryUpdatedAt) return null
    val n = summarized.messages.size
    if (latest.messages.size < n) return null
    if (latest.messages.take(n) != summarized.messages) return null
    return latest.copy(
        summary = summarized.summary,
        summarizedUpTo = summarized.summarizedUpTo.coerceIn(0, latest.messages.size),
        summaryUpdatedAt = summarized.summaryUpdatedAt,
    )
}

/**
 * Auto-summarization of long chats. The full history stays in the JSON; only the prompt gets
 * `summary` + the messages after `summarizedUpTo`.
 *
 * Trigger: 12 or more uncovered messages (not counting the newest one), or more than 12 000
 * characters across the uncovered messages. Everything up to `messages.size - 8` is summarized;
 * the last 8 messages always stay verbatim. A failing model call never fails the turn: a
 * deterministic `[fallback summary]` is stored instead and [ChatSession.summarizedUpTo] still moves.
 */
object AssistantSummarizer {
    const val UNCOVERED_MESSAGES = 12
    const val UNCOVERED_CHARS = 12_000
    const val KEEP_RECENT = 8
    const val MAX_SUMMARY_CHARS = 1_200
    const val FALLBACK_MARK = "[fallback summary]"

    const val SYSTEM = "Ты ведёшь краткую память чата между владельцем и ассистентом fm1-assistant. " +
        "Сожми старую часть разговора в одном абзаце ≤ 1200 символов: цель пользователя, факты об FM-1, " +
        "его прошивке и состоянии, выполненные команды и их результат, открытые вопросы и следующие шаги. " +
        "Не выдумывай ничего, чего не было в сообщениях. Отвечай только текстом резюме."

    /** True when the uncovered part of the chat grew past either threshold. */
    fun due(messages: List<ChatMessage>, summarizedUpTo: Int): Boolean {
        val upTo = summarizedUpTo.coerceIn(0, messages.size)
        val uncovered = messages.size - 1 - upTo
        if (uncovered >= UNCOVERED_MESSAGES) return true
        val chars = messages.drop(upTo).sumOf { it.content.length }
        return chars > UNCOVERED_CHARS
    }

    /** End (exclusive) of the range to fold into the summary: everything except the newest 8 messages. */
    fun summarizeUntil(messages: List<ChatMessage>): Int = (messages.size - KEEP_RECENT).coerceAtLeast(0)

    /** Deterministic fallback used when the model is unreachable: roles + first 160 characters of each message. */
    fun fallback(oldMessages: List<ChatMessage>): String {
        val body = oldMessages.joinToString("\n") { m -> "${m.role}: ${m.content.replace(Regex("\\s+"), " ").take(160)}" }
        return "$FALLBACK_MARK ${body.take(MAX_SUMMARY_CHARS)}"
    }

    private fun userPrompt(existingSummary: String?, oldMessages: List<ChatMessage>): String = buildString {
        if (!existingSummary.isNullOrBlank()) append("Previous summary:\n").append(existingSummary.trim()).append("\n\n")
        append("Older messages to fold into the summary:\n")
        for (m in oldMessages) append(m.role).append(": ").append(m.content).append('\n')
    }

    /**
     * Folds [oldMessages] (with the optional [existingSummary]) into a new short summary via
     * [complete] (system, user -> answer or null). Returns null only when there is nothing to summarize;
     * a failed or empty answer yields the deterministic fallback.
     */
    suspend fun summarize(
        existingSummary: String?,
        oldMessages: List<ChatMessage>,
        complete: suspend (system: String, user: String) -> String?,
    ): String? {
        if (oldMessages.isEmpty()) return existingSummary?.takeIf { it.isNotBlank() }
        val answer = runCatching { complete(SYSTEM, userPrompt(existingSummary, oldMessages)) }.getOrNull()
        val clean = answer?.trim()?.takeIf { it.isNotBlank() }?.take(MAX_SUMMARY_CHARS)
        return clean ?: fallback(oldMessages)
    }

    /**
     * Applies the summary if the trigger fires: returns the updated session, or null when nothing
     * changed (no trigger, or nothing older than the newest 8 messages).
     */
    suspend fun maybeSummarize(
        session: ChatSession,
        now: Long,
        complete: suspend (system: String, user: String) -> String?,
    ): ChatSession? {
        if (!due(session.messages, session.summarizedUpTo)) return null
        val from = session.summarizedUpTo.coerceIn(0, session.messages.size)
        val until = summarizeUntil(session.messages)
        if (until <= from) return null
        val old = session.messages.subList(from, until)
        val summary = summarize(session.summary.takeIf { it.isNotBlank() }, old, complete) ?: return null
        return session.copy(summary = summary, summarizedUpTo = until, summaryUpdatedAt = now)
    }
}