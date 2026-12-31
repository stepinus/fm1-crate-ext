package fm1.core

import kotlinx.serialization.json.*

/** Calls an OpenAI-compatible chat-completions endpoint to generate a lesson. */
object TutorApi {
    fun chatUrl(baseUrl: String): String {
        val b = baseUrl.trim().trimEnd('/')
        return if (b.endsWith("/chat/completions")) b else "$b/chat/completions"
    }

    fun complete(baseUrl: String, apiKey: String, model: String, system: String, user: String): String {
        require(baseUrl.startsWith("https://") || baseUrl.startsWith("http://")) { "The endpoint must start with https:// or http://" }
        val url = chatUrl(baseUrl)
        val headers: Map<String, String> = if (apiKey.isBlank()) emptyMap() else mapOf("Authorization" to ("Bearer " + apiKey.trim()))
        fun body(withFormat: Boolean): String = buildJsonObject {
            put("model", model.trim().ifEmpty { "gpt-4o-mini" })
            put("temperature", 0.3)
            putJsonArray("messages") {
                addJsonObject { put("role", "system"); put("content", system) }
                addJsonObject { put("role", "user"); put("content", user) }
            }
            if (withFormat) putJsonObject("response_format") { put("type", "json_object") }
        }.toString()
        val raw = try {
            Http.postJson(url, body(true), headers)
        } catch (e: Exception) {
            val m = e.message ?: ""
            // Many compatible servers do not know response_format; ask again without it.
            if (m.contains("HTTP 400") || m.contains("HTTP 422") || m.contains("response_format", true)) Http.postJson(url, body(false), headers) else throw e
        }
        val root = runCatching { Json.parseToJsonElement(raw) }.getOrNull() ?: throw IllegalStateException("The endpoint did not return JSON")
        val error = root.jsonObject["error"]?.takeIf { it !is JsonNull }
        if (error != null) {
            val msg = (error as? JsonObject)?.get("message")?.jsonPrimitive?.contentOrNull ?: error.toString()
            throw IllegalStateException("The model endpoint refused: ${msg.take(300)}")
        }
        val content = root.jsonObject["choices"]?.jsonArray?.firstOrNull()?.jsonObject?.get("message")?.jsonObject?.get("content")
        val text = when (content) {
            is JsonPrimitive -> content.contentOrNull
            is JsonArray -> content.joinToString("") { (it as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull ?: "" }
            else -> null
        }
        return text?.takeIf { it.isNotBlank() } ?: throw IllegalStateException("The model returned an empty answer")
    }

    fun generate(entryName: String, author: String, version: String?, readme: String, manual: String, links: List<String>, baseUrl: String, apiKey: String, model: String): TutorCourse {
        val user = TutorPrompt.user(entryName, author, version, readme, manual, links)
        val raw = complete(baseUrl, apiKey, model, TutorPrompt.DEFAULT_SYSTEM, user)
        return Tutor.sanitize(Tutor.parse(raw), System.currentTimeMillis())
    }
}
