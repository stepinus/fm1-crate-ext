package fm1.core

import kotlinx.serialization.Serializable

/** One tool call the assistant made while answering: which tool, with what arguments, and what it returned. */
@Serializable
data class ToolTrace(
    val tool: String,
    val args: String = "",
    val result: String = "",
)

/** One message of an assistant chat. [role] is `user`, `assistant` or `tool`. */
@Serializable
data class ChatMessage(
    val role: String,
    val content: String,
    val at: Long = 0,
    val traces: List<ToolTrace> = emptyList(),
)

/**
 * One assistant chat, stored as `assistant/sessions/<id>.json`.
 *
 * The full message list is always kept. Auto-summarization only affects the prompt: everything
 * before [summarizedUpTo] is represented by [summary] (plus the newest [ChatMessage]s).
 */
@Serializable
data class ChatSession(
    val id: String,
    val title: String = "New chat",
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
    val summary: String = "",
    val summarizedUpTo: Int = 0,
    val summaryUpdatedAt: Long = 0,
    val messages: List<ChatMessage> = emptyList(),
)

/** Light metadata of a session for the history sheet. */
@Serializable
data class SessionMeta(
    val id: String,
    val title: String = "New chat",
    val updatedAt: Long = 0,
    val messageCount: Int = 0,
    val summaryPreview: String = "",
)

/** Endpoint/key/model/system prompt for the assistant. OpenAI-compatible endpoints only (RouterAI by default). */
@Serializable
data class AssistantSettings(
    val endpoint: String = Tutor.DEFAULT_ENDPOINT,
    val apiKey: String = "",
    val model: String = Tutor.DEFAULT_MODEL,
    val systemPrompt: String = "",
    /** Audio-analysis model (e.g. google/gemini-2.5-flash); blank means "not configured" — no Tutor fallback. */
    val audioModel: String = "",
    /** Cloud texture provider for fm1_texture_generate: none | sa3cpp | fal. */
    val sfxProvider: String = Sa3Defaults.PROVIDER_NONE,
    /** Base URL (sa3cpp default http://127.0.0.1:8006, fal default https://queue.fal.run). Empty = provider default. */
    val sfxBaseUrl: String = "",
    /** fal model path (default fal-ai/stable-audio-3/small/sfx/text-to-audio). */
    val sfxModel: String = "",
    /** fal API key (kept only on this phone, never logged or echoed; sa3cpp needs no key). */
    val sfxApiKey: String = "",
    val sfxTimeoutMs: Int = Sa3Defaults.TIMEOUT_MS,
) {
    /** Fills blanks with the app defaults so a half-configured panel still talks to RouterAI. */
    fun resolved(): AssistantSettings = copy(
        endpoint = endpoint.trim().ifBlank { Tutor.DEFAULT_ENDPOINT },
        apiKey = apiKey.trim(),
        model = model.trim().ifBlank { Tutor.DEFAULT_MODEL },
        systemPrompt = systemPrompt.trim(),
        audioModel = audioModel.trim(),
        sfxProvider = Sa3Defaults.normalizeProvider(sfxProvider),
        sfxBaseUrl = sfxBaseUrl.trim(),
        sfxModel = sfxModel.trim(),
        sfxApiKey = sfxApiKey.trim(),
        sfxTimeoutMs = sfxTimeoutMs.coerceIn(5_000, 600_000),
    )
}

object AssistantSession {
    /** First 48 characters of the first user message, or `New chat`. */
    fun titleFor(text: String): String = text.trim().replace(Regex("\\s+"), " ").take(48).ifBlank { "New chat" }

    /** Title rule: the first user message names the session; later messages never rename it. */
    fun titleOf(messages: List<ChatMessage>): String =
        messages.firstOrNull { it.role == "user" && it.content.isNotBlank() }?.let { titleFor(it.content) } ?: "New chat"
}