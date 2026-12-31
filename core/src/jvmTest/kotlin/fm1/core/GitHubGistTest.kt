package fm1.core

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.net.InetSocketAddress
import kotlin.test.*

class GitHubGistTest {
    private fun backup(lib: Library, at: Long = 100) = buildLibraryBackup(lib, mapOf("sort" to Cell("name", at)), "phone", at, createdAt = 1)

    private class Recorder {
        val calls = ArrayList<Triple<String, String, String?>>() // method path body
        val tokens = ArrayList<String?>()
        var handler: suspend (method: String, path: String, body: String?, token: String?) -> GistAnswer = { _, _, _, _ -> GistAnswer(500, "") }
        val ask = GistAsk { m, p, b, t -> calls += Triple(m, p, b); tokens += t; handler(m, p, b, t) }
    }

    private fun gist(handler: suspend (String, String, String?, String?) -> GistAnswer): Pair<GitHubGist, Recorder> {
        val r = Recorder(); r.handler = handler
        return GitHubGist(r.ask) to r
    }

    private fun jsonGist(id: String = "g1", desc: String = GitHubGist.DESCRIPTION, content: String? = null, truncated: Boolean = false, raw: String? = null): String {
        val body = content?.replace("\\", "\\\\")?.replace("\"", "\\\"")?.replace("\n", "\\n") ?: ""
        val rawPart = raw?.let { ",\"raw_url\":\"$it\"" } ?: ""
        return """{"id":"$id","description":"$desc","html_url":"https://gist.github.com/$id","files":{"${GitHubGist.FILE_NAME}":{"filename":"${GitHubGist.FILE_NAME}","content":"$body","truncated":$truncated$rawPart,"size":${content?.length ?: 0}}}}"""
    }

    private fun payloadText(body: String): String =
        kotlinx.serialization.json.Json.parseToJsonElement(body).jsonObject["files"]!!.jsonObject[GitHubGist.FILE_NAME]!!.jsonObject["content"]!!
            .let { (it as kotlinx.serialization.json.JsonPrimitive).content }

    

    @Test fun userIsReadFromToken() = runBlocking {
        val (g, r) = gist { _, _, _, t -> assertEquals("tok", t); GistAnswer(200, """{"login":"octocat","id":1}""") }
        assertEquals("octocat", g.user("tok"))
        assertEquals("GET", r.calls[0].first); assertEquals("/user", r.calls[0].second); assertNull(r.calls[0].third)
    }

    @Test fun findBackupPagesThroughGistsUntilOurDescriptionAndFileMatch() = runBlocking {
        val filler = (0 until 100).joinToString(",") { """{"id":"x$it","description":"other $it","files":{"a.txt":{"filename":"a.txt"}}}""" }
        val mine = jsonGist("found", content = backup(Library().flag("a", "fav", true, 1)).toJson())
        val parsedMine = kotlinx.serialization.json.Json.parseToJsonElement("[$mine]").jsonArray
        assertEquals(1, parsedMine.size)
        val (g, r) = gist { _, path, _, _ ->
            if (path.endsWith("page=1")) GistAnswer(200, "[$filler]") else GistAnswer(200, "[$mine]")
        }
        val found = g!!.findBackup("tok")
        assertEquals("found", found?.id)
        assertEquals(2, r.calls.size)
        assertTrue(r.calls[1].second.contains("page=2"))
        assertEquals("tok", r.tokens[1])
    }

    @Test fun pushMergesWithRemoteBeforeWriting() = runBlocking {
        val remote = backup(Library().set("a", "fav", "1", 10).set("a", "note", "remote-old", 10).set("b", "wish", "1", 10), at = 10)
        val local = backup(Library().set("a", "note", "local-new", 20).flag("b", "wish", true, 1).flag("b", "wish", false, 15), at = 20)
        var patched: String? = null
        val (g, r) = gist { method, path, body, _ ->
            when {
                method == "GET" && path == "/gists/g1" -> GistAnswer(200, jsonGist(content = remote.toJson()))
                method == "PATCH" && path == "/gists/g1" -> { patched = body; GistAnswer(200, jsonGist(content = null)) }
                else -> GistAnswer(500, "")
            }
        }
        val res = g!!.push("tok", local, "g1")
        assertEquals("g1", res.id); assertFalse(res.created)
        val merged = LibraryBackup.fromJson(payloadText(patched!!))
        // Local note is newer, so it wins; remote's favourite survived because local never touched it.
        assertEquals("local-new", merged.library.mark("a").note)
        assertTrue(merged.library.mark("a").fav)
        assertFalse(merged.library.mark("b").wish)
        assertEquals("name", merged.settings["sort"]?.v)
        assertEquals("local-new", res.backup.library.mark("a").note)
        assertTrue(patched!!.contains(GitHubGist.DESCRIPTION))
        assertFalse(patched!!.contains("tok"))
        assertTrue(r.calls.all { it.first != "POST" })
    }

    @Test fun pushCreatesGistWhenNoneExistsAndKeepsTokenOutOfBody() = runBlocking {
        val local = backup(Library().flag("a", "wish", true, 1), at = 100)
        var posted: String? = null
        val (g, r) = gist { method, path, body, _ ->
            when {
                method == "GET" && path.startsWith("/gists?") -> GistAnswer(200, "[]")
                method == "POST" && path == "/gists" -> { posted = body; GistAnswer(201, """{"id":"newid","description":"${GitHubGist.DESCRIPTION}","files":{}}""") }
                else -> GistAnswer(404, """{"message":"Not Found"}""")
            }
        }
        val res = g!!.push("secret-pat", local)
        assertEquals("newid", res.id); assertTrue(res.created)
        val sent = posted!!
        assertTrue(sent.contains("\"description\":\"${GitHubGist.DESCRIPTION}\""))
        assertTrue(sent.contains("\"public\":false"))
        assertTrue(sent.contains(GitHubGist.FILE_NAME))
        assertFalse(sent.contains("secret-pat"))
        assertEquals("secret-pat", r.tokens.last())
    }

    @Test fun unauthorizedForbiddenAndNotFoundBecomeClearErrors() = runBlocking {
        val token = "ghp_super_secret"
        val (g401, _) = gist { _, _, _, _ -> GistAnswer(401, """{"message":"Bad credentials ($token)"}""") }
        val e401 = assertFailsWith<GistException> { g401!!.user(token) }
        assertEquals(401, e401.status)
        assertFalse(e401.message!!.contains(token))
        assertTrue(e401.message!!.contains("401"))

        val (g403, _) = gist { _, _, _, _ -> GistAnswer(403, """{"message":"Resource not accessible ($token)"}""") }
        val e403 = assertFailsWith<GistException> { g403!!.findBackup(token) }
        assertEquals(403, e403.status)
        assertFalse(e403.message!!.contains(token))

        val (g404, _) = gist { _, _, _, _ -> GistAnswer(404, """{"message":"Not Found $token"}""") }
        val e404 = assertFailsWith<GistException> { g404!!.pullBackup(token, "missing") }
        assertEquals(404, e404.status)
        assertFalse(e404.message!!.contains(token))
        assertTrue(e404.message!!.contains("404"))
    }

    @Test fun truncatedFileIsFetchedFromRawUrlAndFailsClearlyWhenThatIsNotPossible() = runBlocking {
        val content = backup(Library().flag("a", "fav", true, 1)).toJson()
        val (g, r) = gist { method, path, _, _ ->
            when {
                method == "GET" && path == "/gists/trunc" -> GistAnswer(200, jsonGist("trunc", content = null, truncated = true, raw = "https://gist.githubusercontent.com/raw/trunc"))
                method == "GET" && path == "https://gist.githubusercontent.com/raw/trunc" -> GistAnswer(200, content)
                else -> GistAnswer(404, "{}")
            }
        }
        val b = g!!.pullBackup("tok", "trunc")
        assertTrue(b.library.mark("a").fav)
        assertEquals("https://gist.githubusercontent.com/raw/trunc", r.calls[1].second)

        val (g2, _) = gist { _, _, _, _ -> GistAnswer(200, jsonGist("trunc", content = null, truncated = true, raw = null)) }
        val e = assertFailsWith<GistException> { g2!!.pullBackup("tok", "trunc") }
        assertTrue(e.message!!.lowercase().contains("truncated"))
    }

    @Test fun restoreMergesOrOverwritesLocallyWithoutWriting() = runBlocking {
        val remote = backup(Library().set("a", "note", "remote", 10).flag("a", "fav", true, 10), at = 50)
        val local = backup(Library().set("a", "note", "local", 30).flag("b", "wish", true, 30), at = 40)
        val (g, r) = gist { method, path, _, _ ->
            if (method == "GET" && path == "/gists/g1") GistAnswer(200, jsonGist(content = remote.toJson())) else GistAnswer(500, "")
        }
        val merged = g!!.restore("tok", "g1", local, overwrite = false)
        assertEquals("local", merged.library.mark("a").note)
        assertTrue(merged.library.mark("a").fav)
        assertTrue(merged.library.mark("b").wish)
        val over = g.restore("tok", "g1", local, overwrite = true)
        assertEquals(remote.library, over.library)
        assertFalse(over.library.mark("b").wish && !remote.library.mark("b").wish && "b" in remote.library.cells)
        assertTrue(r.calls.none { it.first == "PATCH" || it.first == "POST" })
    }

    @Test fun httpSendsTokenOnlyInAuthorizationHeader() = runBlocking {
        val seen = ArrayList<String>()
        val s = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        s.createContext("/") { ex ->
            val body = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            seen += "${ex.requestMethod} ${ex.requestURI} auth=${ex.requestHeaders.getFirst("Authorization")} body=$body ua=${ex.requestHeaders.getFirst("User-Agent")}"
            val token = "ghp_secret_http"
            val auth = ex.requestHeaders.getFirst("Authorization") ?: ""
            val (status, out) = if (ex.requestURI.path == "/user" && auth == "Bearer ghp_secret_http") 200 to """{"login":"octocat"}"""
                else 401 to """{"message":"bad $auth"}"""
            ex.sendResponseHeaders(status, out.toByteArray().size.toLong()); ex.responseBody.use { it.write(out.toByteArray()) }
        }
        s.start()
        try {
            val g = GitHubGist(GistHttp("http://127.0.0.1:${s.address.port}").asGistAsk())
            val token = "ghp_secret_http"
            assertEquals("octocat", g.user(token))
            val e = assertFailsWith<GistException> { g.user("wrong") }
            assertFalse(e.message!!.contains("wrong"))
            val line = seen[0]
            assertTrue(line.startsWith("GET /user auth=Bearer $token body="), line)
            assertFalse(line.substringBefore("auth=").contains(token))
            assertTrue(line.contains("FM-1-Crate"))
            assertFalse(seen[1].substringBefore("auth=").contains("wrong"))
        } finally { s.stop(0) }
    }
}