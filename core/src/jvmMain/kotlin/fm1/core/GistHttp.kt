package fm1.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/** What GitHub answered, with [status] and the raw [text] body. No transport details leak to the caller. */
data class GistAnswer(val status: Int, val text: String)

/** One request to the GitHub REST API. [token] travels only in the Authorization header of [GistHttp]. */
fun interface GistAsk {
    suspend fun ask(method: String, path: String, body: String?, token: String?): GistAnswer
}

/**
 * Gist over the JVM's own HTTP. Blocks a worker thread (call it from a coroutine on IO).
 * The token is only ever placed in the Authorization header: never in the URL, the body or an error.
 */
class GistHttp(private val base: String = DEFAULT_BASE) {
    fun asGistAsk(): GistAsk = GistAsk { method, path, body, token -> ask(method, path, body, token) }

    suspend fun ask(method: String, path: String, body: String?, token: String?): GistAnswer = withContext(Dispatchers.IO) {
        val url = if (path.startsWith("https://")) path else "$base${if (path.startsWith("/")) path else "/$path"}"
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15_000; c.readTimeout = 20_000
            c.instanceFollowRedirects = false // the token goes to GitHub and nowhere else
            c.requestMethod = method
            c.setRequestProperty("User-Agent", "FM-1-Crate (+https://github.com/toonvank/fm1-crate)")
            c.setRequestProperty("Accept", "application/vnd.github+json")
            c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            if (!token.isNullOrEmpty()) c.setRequestProperty("Authorization", "Bearer $token")
            if (body != null && method != "GET" && method != "HEAD") {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val status = c.responseCode
            val text = (if (status < 400) c.inputStream else c.errorStream)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
            GistAnswer(status, text)
        } finally { c.disconnect() }
    }

    companion object {
        const val DEFAULT_BASE = "https://api.github.com"
    }
}