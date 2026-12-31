package fm1.core

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The real Koog OpenAI client and agent team, against a local OpenAI-compatible endpoint: the
 * planner asks for the manual with `readPage`, gets a plan; each section writer asks for the page
 * again (served from the shared cache, no second fetch) and returns its section. No network beyond
 * loopback and no model; what is tested is our wiring (endpoint path, tool schema, tool results
 * going back to the model, plan → section → [TutorCourse]).
 */
class TutorOpenAILoopTest {
    private fun toolCallReply(id: String) = """
        {"id":"chatcmpl-$id","object":"chat.completion","created":1,"model":"demo",
         "choices":[{"index":0,"message":{"role":"assistant","content":null,"tool_calls":[
           {"id":"call_$id","type":"function","function":{"name":"readPage","arguments":"{\"url\":\"https://example.com/manual/\"}"}}
         ]},"finish_reason":"tool_calls"}],
         "usage":{"prompt_tokens":10,"completion_tokens":5,"total_tokens":15}}
    """.trimIndent()

    private fun textReply(id: String, content: String) = """
        {"id":"chatcmpl-$id","object":"chat.completion","created":1,"model":"demo",
         "choices":[{"index":0,"message":{"role":"assistant","content":"$content"},"finish_reason":"stop"}],
         "usage":{"prompt_tokens":20,"completion_tokens":10,"total_tokens":30}}
    """.trimIndent()

    @Test fun plannerAndWritersTalkToAnOpenAICompatibleEndpointWithReadPage() {
        val bodies = ArrayList<String>()
        val paths = ArrayList<String>()
        val plan = """{\"title\":\"X0X basics\",\"sections\":[{\"title\":\"Start\",\"goal\":\"Make a sound\",\"sources\":[\"https://example.com/manual/\"]}]}"""
        val lesson = """{\"modules\":[{\"title\":\"Start\",\"steps\":[{\"text\":\"Press PLAY\",\"highlight\":\"PLAY\",\"source\":\"https://example.com/manual/\"}]}]}"""
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            paths += ex.requestURI.path
            val body = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            bodies += body
            val hasToolResult = "\"role\":\"tool\"" in body
            val reply = when {
                "planning the lesson" in body -> if (hasToolResult) textReply("plan", plan) else toolCallReply("p")
                else -> if (hasToolResult) textReply("write", lesson) else toolCallReply("w")
            }
            val bytes = reply.toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
        val base = "http://127.0.0.1:${server.address.port}"
        try {
            val read = ArrayList<String>()
            val course = TutorAgent.generate(
                entryName = "X0X",
                author = "Charles Vestal",
                version = "1.4",
                readme = "# X0X\n- **Read the manual**: <https://example.com/manual/>",
                links = listOf("https://example.com/manual/"),
                baseUrl = "$base/v1",
                apiKey = "test-key",
                model = "demo",
                readPage = { url -> read += url; "MANUAL PAGE: the 909 is eleven voices." },
            )

            assertEquals("X0X basics", course.title)
            assertEquals(listOf("Start"), course.modules.map { it.title })
            assertEquals(1, course.stepCount)
            assertEquals("https://example.com/manual/", course.modules[0].steps[0].source)
            // The page was fetched once for the whole team: the writer's second read came from the cache.
            assertEquals(listOf("https://example.com/manual/"), read)
            assertEquals(List(4) { "/v1/chat/completions" }, paths)
            // Each agent offers the readPage tool with a url argument; results go back on the next call.
            assertTrue("\"readPage\"" in bodies[0] && "\"url\"" in bodies[0])
            assertTrue("MANUAL PAGE: the 909 is eleven voices." in bodies[1], bodies[1].take(400))
            assertTrue("planning the lesson" in bodies[0] && "planning the lesson" !in bodies[2])
            assertTrue("You write ONE section" in bodies[2] && "You write ONE section" !in bodies[0])
            assertTrue("X0X basics" in bodies[2] && "Make a sound" in bodies[2])
            assertTrue("MANUAL PAGE: the 909 is eleven voices." in bodies[3], bodies[3].take(400))
        } finally {
            server.stop(0)
        }
    }
}