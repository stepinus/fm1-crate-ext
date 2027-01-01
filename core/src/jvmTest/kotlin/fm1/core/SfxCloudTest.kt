package fm1.core

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Offline tests for the cloud Stable Audio 3 backends: sa3.cpp job API and fal.ai queue API.
 *
 * Two layers:
 * - scripted [SfxTransport] for protocol logic (request bodies, headers, retries, statuses);
 * - a real `com.sun.net.httpserver.HttpServer` on 127.0.0.1 driving [DefaultSfxTransport] for
 *   real HTTP: POST /generate + poll_status, base64 WAV, 401/403/429/500, timeout/abort/refused,
 *   byte limits and manual redirect following (307 keep-method, 302 -> GET, Authorization dropped
 *   on a different origin, hop limit, blocked target).
 */
class SfxCloudTest {
    private val wavBytes: ByteArray = SampleWav.wav16(IntArray(4410) { if (it % 2 == 0) 8000 else -8000 }, 22050)

    private class ScriptedTransport(val handler: (String, String, Map<String, String>, String?) -> SfxHttpReply) : SfxTransport {
        data class Call(val method: String, val url: String, val headers: Map<String, String>, val body: String?)
        val calls = ArrayList<Call>()
        override suspend fun request(method: String, url: String, headers: Map<String, String>, body: String?, maxBytes: Long, timeoutMs: Int): SfxHttpReply {
            calls += Call(method, url, headers, body)
            return handler(method, url, headers, body)
        }
    }

    private fun json(code: Int, body: String) = SfxHttpReply(code, body.toByteArray())

    // ---------- sa3cpp ----------

    @Test fun sa3cppQueuedGeneratingCompletedSendsDurationInSecondsAndNegativeSeedRandom() = runBlocking {
        val b64 = java.util.Base64.getEncoder().encodeToString(wavBytes)
        var polls = 0
        val t = ScriptedTransport { method, url, _, _ ->
            when {
                method == "POST" && url.endsWith("/generate") -> json(200, """{"success":true,"session_id":"sess-1"}""")
                url.contains("/poll_status/sess-1?consume=1") -> {
                    polls++
                    when (polls) {
                        1 -> json(200, """{"status":"queued"}""")
                        2 -> json(200, """{"status":"generating"}""")
                        else -> json(200, """{"status":"completed","audio_data":"$b64","meta":{"seed":42,"duration":0.75}}""")
                    }
                }
                else -> error("unexpected $method $url")
            }
        }
        val backend = Sa3CppBackend("http://127.0.0.1:8006", timeoutMs = 5_000, transport = t, pollIntervalMs = 0, retryDelayMs = 0)
        val res = backend.generate(SfxRequest(prompt = "door slam", durationSec = 0.75f, seed = -5))
        assertTrue(res.ok, res.error)
        assertEquals("sa3cpp", res.provider)
        assertEquals(42L, res.seed)
        assertTrue(res.wav!!.contentEquals(wavBytes))
        assertEquals(3, polls)
        val post = t.calls.first()
        assertEquals("POST", post.method)
        assertEquals("http://127.0.0.1:8006/generate", post.url)
        val body = Json.parseToJsonElement(post.body!!).jsonObject
        assertEquals("door slam", body["prompt"]!!.jsonPrimitive.content)
        assertEquals(0.75, body["duration"]!!.jsonPrimitive.double, 1e-6)
        assertFalse(body.containsKey("seconds"), "duration must be in SECONDS under key 'duration', not 'seconds'")
        assertEquals(-1L, body["seed"]!!.jsonPrimitive.content.toLong(), "negative seed -> -1 (random)")
        assertEquals(8, body["steps"]!!.jsonPrimitive.int)
        assertEquals(1.0, body["cfg_scale"]!!.jsonPrimitive.double, 1e-9)
        assertEquals("auto", body["sampler"]!!.jsonPrimitive.content)
        assertTrue(t.calls.drop(1).all { it.method == "GET" && it.url.endsWith("/poll_status/sess-1?consume=1") })
    }

    @Test fun sa3cppFailedAndTimeoutAndHttpErrorsAreHonest() = runBlocking {
        val failedT = ScriptedTransport { m, url, _, _ ->
            if (m == "POST") json(200, """{"session_id":"s2"}""") else json(200, """{"status":"failed","error":"CUDA OOM"}""")
        }
        val failed = Sa3CppBackend("http://127.0.0.1:8006", timeoutMs = 2_000, transport = failedT, pollIntervalMs = 0, retryDelayMs = 0)
            .generate(SfxRequest("x"))
        assertFalse(failed.ok)
        assertTrue(failed.error!!.contains("CUDA OOM"), failed.error)

        var tNow = 0L
        val timeoutT = ScriptedTransport { m, _, _, _ ->
            if (m == "POST") json(200, """{"session_id":"s3"}""") else json(200, """{"status":"generating"}""")
        }
        val timed = Sa3CppBackend("http://127.0.0.1:8006", timeoutMs = 30_000, transport = timeoutT, pollIntervalMs = 0, retryDelayMs = 0, now = { tNow += 10_000; tNow })
            .generate(SfxRequest("x"))
        assertFalse(timed.ok)
        assertTrue(timed.error!!.contains("таймаут"), timed.error)

        val httpT = ScriptedTransport { _, _, _, _ -> json(500, """{"detail":"boom"}""") }
        val http = Sa3CppBackend("http://127.0.0.1:8006", timeoutMs = 2_000, transport = httpT, pollIntervalMs = 0, retryDelayMs = 0)
            .generate(SfxRequest("x"))
        assertFalse(http.ok)
        assertTrue(http.error!!.contains("HTTP 500"), http.error)

        // 429 is retried once (then succeeds).
        var attempts = 0
        val retryT = ScriptedTransport { m, _, _, _ ->
            attempts++
            if (attempts == 1) json(429, "slow down") else if (m == "POST") json(200, """{"session_id":"s4"}""") else json(200, """{"status":"completed","audio_data":"${java.util.Base64.getEncoder().encodeToString(wavBytes)}"}""")
        }
        val retried = Sa3CppBackend("http://127.0.0.1:8006", timeoutMs = 2_000, transport = retryT, pollIntervalMs = 0, retryDelayMs = 0)
            .generate(SfxRequest("x"))
        assertTrue(retried.ok, retried.error)
        assertEquals(3, attempts, "POST 429 retried, then poll")

        // HTTP only for localhost and the private LAN (RFC1918), https required elsewhere.
        assertEquals(null, Sa3CppBackend.validateSa3Base("https://sa3.example.com"))
        assertEquals(null, Sa3CppBackend.validateSa3Base("http://localhost:8006"))
        assertEquals(null, Sa3CppBackend.validateSa3Base("http://127.0.0.1:8006"))
        assertEquals(null, Sa3CppBackend.validateSa3Base("http://10.0.2.2:8006"))
        assertEquals(null, Sa3CppBackend.validateSa3Base("http://192.168.1.5:8006"))
        assertEquals(null, Sa3CppBackend.validateSa3Base("http://10.1.2.3:8006"))
        assertEquals(null, Sa3CppBackend.validateSa3Base("http://172.16.0.9:8006"))
        assertEquals(null, Sa3CppBackend.validateSa3Base("http://172.31.255.1:8006"))
        assertTrue(Sa3CppBackend.validateSa3Base("http://172.32.0.1:8006")!!.contains("приватной сети"))
        assertTrue(Sa3CppBackend.validateSa3Base("http://8.8.8.8:8006")!!.contains("приватной сети"))
        assertTrue(Sa3CppBackend.validateSa3Base("http://sa3.example.com")!!.contains("приватной сети"))
        val badBase = Sa3CppBackend("http://sa3.example.com", timeoutMs = 1_000, transport = ScriptedTransport { _, _, _, _ -> error("no network") }, pollIntervalMs = 0, retryDelayMs = 0)
            .generate(SfxRequest("x"))
        assertFalse(badBase.ok)
        assertTrue(badBase.error!!.contains("приватной сети"), badBase.error)
    }

    // ---------- fal ----------

    private fun falTransport(apiKey: String = "fal-secret-123", statusSequence: List<SfxHttpReply> = emptyList(), postReply: SfxHttpReply = json(200, """{"request_id":"r1","status_url":"https://queue.fal.run/status/r1","response_url":"https://queue.fal.run/response/r1"}""")): ScriptedTransport {
        var idx = 0
        return ScriptedTransport { method, url, headers, _ ->
            when {
                method == "POST" -> postReply
                url == "https://queue.fal.run/status/r1" -> statusSequence.getOrElse(idx++) { json(200, """{"status":"COMPLETED"}""") }
                url == "https://queue.fal.run/response/r1" -> json(200, """{"audio":{"url":"https://cdn.fal.media/out.wav","content_type":"audio/wav","file_size":${wavBytes.size}},"seed":777}""")
                url == "https://cdn.fal.media/out.wav" -> SfxHttpReply(200, wavBytes)
                else -> error("unexpected $method $url")
            }
        }
    }

    @Test fun falQueueFlowSendsRequiredFieldsAndDownloadsAudio() = runBlocking {
        val t = falTransport()
        val backend = FalBackend("https://queue.fal.run", "fal-ai/stable-audio-3/small/sfx/text-to-audio", "fal-secret-123", timeoutMs = 5_000, transport = t, pollIntervalMs = 0, retryDelayMs = 0)
        val res = backend.generate(SfxRequest(prompt = "glass breaks", durationSec = 1.5f, seed = 99))
        assertTrue(res.ok, res.error)
        assertEquals("fal", res.provider)
        assertEquals(wavBytes.size, res.wav!!.size)
        assertEquals(777L, res.seed)
        val post = t.calls.first()
        assertEquals("https://queue.fal.run/fal-ai/stable-audio-3/small/sfx/text-to-audio", post.url)
        assertEquals("Key fal-secret-123", post.headers["Authorization"])
        val body = Json.parseToJsonElement(post.body!!).jsonObject
        assertEquals("glass breaks", body["prompt"]!!.jsonPrimitive.content)
        assertEquals(1.5, body["duration"]!!.jsonPrimitive.double, 1e-6)
        assertEquals(8, body["num_inference_steps"]!!.jsonPrimitive.int)
        assertEquals(99L, body["seed"]!!.jsonPrimitive.content.toLong())
        assertEquals("wav", body["output_format"]!!.jsonPrimitive.content)
        assertEquals("", body["negative_prompt"]!!.jsonPrimitive.content)
        assertEquals(1.0, body["guidance_scale"]!!.jsonPrimitive.double, 1e-9)
        assertEquals("192k", body["bitrate"]!!.jsonPrimitive.content)
        assertEquals(true, body["enable_safety_checker"]!!.jsonPrimitive.boolean)
        assertEquals(false, body["enable_prompt_expansion"]!!.jsonPrimitive.boolean)
        assertEquals(false, body["sync_mode"]!!.jsonPrimitive.boolean)
        // duration clamped to 1..10
        val t2 = falTransport()
        val res2 = FalBackend("https://queue.fal.run", "m", "k", timeoutMs = 5_000, transport = t2, pollIntervalMs = 0, retryDelayMs = 0).generate(SfxRequest("x", durationSec = 0.1f))
        assertTrue(res2.ok, res2.error)
        assertEquals(1.0, Json.parseToJsonElement(t2.calls.first().body!!).jsonObject["duration"]!!.jsonPrimitive.double, 1e-9)
        // Missing key is honest, before any network call.
        val noKeyT = falTransport()
        val noKey = FalBackend("https://queue.fal.run", "m", "", timeoutMs = 5_000, transport = noKeyT, pollIntervalMs = 0, retryDelayMs = 0).generate(SfxRequest("x"))
        assertFalse(noKey.ok)
        assertTrue(noKey.error!!.contains("API-ключ"), noKey.error)
        assertTrue(noKeyT.calls.isEmpty())
        // fal base must be https.
        assertNotNull(FalBackend.validateFalBase("http://queue.fal.run"))
        assertEquals(null, FalBackend.validateFalBase("https://queue.fal.run"))
    }

    @Test fun falPollsQueueAndHandlesErrorsRetryTimeoutWithoutLeakingKey() = runBlocking {
        val queued = listOf(
            SfxHttpReply(202, """{"status":"IN_QUEUE","queue_position":1}""".toByteArray()),
            SfxHttpReply(200, """{"status":"IN_PROGRESS"}""".toByteArray()),
            json(200, """{"status":"COMPLETED"}"""),
        )
        val tq = falTransport(statusSequence = queued)
        val qRes = FalBackend("https://queue.fal.run", "m", "k", timeoutMs = 5_000, transport = tq, pollIntervalMs = 0, retryDelayMs = 0).generate(SfxRequest("x"))
        assertTrue(qRes.ok, qRes.error)
        assertEquals(3, tq.calls.count { it.url == "https://queue.fal.run/status/r1" })

        // 401/403 -> clear key message, key never echoed even if server echoes it.
        for (code in listOf(401, 403, 500)) {
            val secret = "fal-secret-123"
            val t = ScriptedTransport { _, _, _, _ -> json(code, """{"detail":"bad key $secret"}""") }
            val r = FalBackend("https://queue.fal.run", "m", secret, timeoutMs = 2_000, transport = t, pollIntervalMs = 0, retryDelayMs = 0).generate(SfxRequest("x"))
            assertFalse(r.ok)
            assertFalse(r.error!!.contains(secret), "key leaked in error: ${r.error}")
            if (code == 401 || code == 403) assertTrue(r.error!!.contains("API-ключ"), r.error)
            if (code == 500) assertTrue(r.error!!.contains("HTTP 500"), r.error)
        }

        // 429 retried then completes.
        var calls = 0
        val t429 = ScriptedTransport { method, url, _, _ ->
            calls++
            if (calls == 1) json(429, "rate limited")
            else if (method == "POST") json(200, """{"request_id":"r1","status_url":"https://queue.fal.run/status/r1","response_url":"https://queue.fal.run/response/r1"}""")
            else if (url.contains("/status/")) json(200, """{"status":"COMPLETED"}""")
            else if (url.contains("/response/")) json(200, """{"audio":{"url":"https://cdn.fal.media/out.wav"},"seed":5}""")
            else SfxHttpReply(200, wavBytes)
        }
        val r429 = FalBackend("https://queue.fal.run", "m", "k", timeoutMs = 2_000, transport = t429, pollIntervalMs = 0, retryDelayMs = 0).generate(SfxRequest("x"))
        assertTrue(r429.ok, r429.error)

        // Timeout while IN_PROGRESS.
        var now = 0L
        val tTimeout = ScriptedTransport { method, _, _, _ ->
            if (method == "POST") json(200, """{"status_url":"https://queue.fal.run/status/r1","response_url":"https://queue.fal.run/response/r1"}""")
            else json(202, """{"status":"IN_PROGRESS"}""")
        }
        val rt = FalBackend("https://queue.fal.run", "m", "k", timeoutMs = 25_000, transport = tTimeout, pollIntervalMs = 0, retryDelayMs = 0, now = { now += 10_000; now }).generate(SfxRequest("x"))
        assertFalse(rt.ok)
        assertTrue(rt.error!!.contains("таймаут"), rt.error)
    }

    // ---------- real HttpServer + DefaultSfxTransport ----------

    private data class RecordedRequest(
        val method: String,
        val path: String,
        val query: String?,
        val headers: Map<String, String>,
        val body: String,
    )

    /** Real loopback HTTP server on 127.0.0.1 with an ephemeral port; records every request. */
    private class RealSfxServer(
        private val handler: (RealSfxServer, HttpExchange, RecordedRequest) -> Unit,
    ) : AutoCloseable {
        val recorded = java.util.Collections.synchronizedList(ArrayList<RecordedRequest>())
        private val pool = Executors.newCachedThreadPool { r -> Thread(r, "sfx-http-test").apply { isDaemon = true } }
        private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)

        val port: Int get() = server.address.port
        val base: String get() = "http://127.0.0.1:$port"

        init {
            server.executor = pool
            server.createContext("/") { ex ->
                val bytes = ex.requestBody.use { it.readBytes() }
                val headers = ex.requestHeaders.entries.associate { e -> e.key.lowercase() to e.value.joinToString(",") }
                val rec = RecordedRequest(
                    ex.requestMethod,
                    ex.requestURI.path,
                    ex.requestURI.rawQuery,
                    headers,
                    bytes.toString(Charsets.UTF_8),
                )
                recorded += rec
                try {
                    handler(this, ex, rec)
                } catch (e: Throwable) {
                    runCatching { ex.close() }
                }
            }
            server.start()
        }

        fun respondBytes(ex: HttpExchange, code: Int, bytes: ByteArray = ByteArray(0), contentType: String = "application/json") {
            ex.responseHeaders.set("Content-Type", contentType)
            ex.sendResponseHeaders(code, if (bytes.isEmpty()) -1L else bytes.size.toLong())
            if (bytes.isNotEmpty()) ex.responseBody.use { it.write(bytes) } else ex.close()
        }

        fun respond(ex: HttpExchange, code: Int, body: String = "", contentType: String = "application/json") =
            respondBytes(ex, code, body.toByteArray(Charsets.UTF_8), contentType)

        fun redirect(ex: HttpExchange, code: Int, location: String) {
            ex.responseHeaders.set("Location", location)
            ex.sendResponseHeaders(code, -1L)
            ex.close()
        }

        override fun close() {
            runCatching { server.stop(0) }
            pool.shutdownNow()
        }
    }

    @Test fun sa3cppOverRealHttpServerPostsPollsDecodesBase64WavAndSendsDuration() = runBlocking {
        val b64 = java.util.Base64.getEncoder().encodeToString(wavBytes)
        var polls = 0
        RealSfxServer { srv, ex, _ ->
            when {
                ex.requestMethod == "POST" && ex.requestURI.path == "/generate" ->
                    srv.respond(ex, 200, """{"success":true,"session_id":"sess-1"}""")
                ex.requestMethod == "GET" && ex.requestURI.path == "/poll_status/sess-1" && ex.requestURI.rawQuery == "consume=1" -> {
                    polls++
                    when (polls) {
                        1 -> srv.respond(ex, 200, """{"status":"queued"}""")
                        2 -> srv.respond(ex, 200, """{"status":"generating"}""")
                        else -> srv.respond(ex, 200, """{"status":"completed","audio_data":"$b64","meta":{"seed":42,"duration":0.75}}""")
                    }
                }
                else -> srv.respond(ex, 404, """{"detail":"not found"}""")
            }
        }.use { srv ->
            val backend = Sa3CppBackend(srv.base, timeoutMs = 5_000, pollIntervalMs = 0, retryDelayMs = 0)
            val res = backend.generate(SfxRequest(prompt = "door slam", durationSec = 0.75f, seed = -5))
            assertTrue(res.ok, res.error)
            assertEquals("sa3cpp", res.provider)
            assertEquals(42L, res.seed)
            assertTrue(res.wav!!.contentEquals(wavBytes))
            assertEquals(3, polls)
            val post = srv.recorded.first { it.path == "/generate" }
            assertEquals("POST", post.method)
            assertTrue(post.headers["content-type"]!!.contains("application/json"))
            val body = Json.parseToJsonElement(post.body).jsonObject
            assertEquals("door slam", body["prompt"]!!.jsonPrimitive.content)
            assertEquals(0.75, body["duration"]!!.jsonPrimitive.double, 1e-6)
            assertFalse(body.containsKey("seconds"), "duration must be in SECONDS under key 'duration', not 'seconds'")
            assertEquals(-1L, body["seed"]!!.jsonPrimitive.content.toLong(), "negative seed -> -1 (random)")
            assertTrue(srv.recorded.drop(1).all { it.method == "GET" && it.path == "/poll_status/sess-1" && it.query == "consume=1" })
        }
    }

    @Test fun sa3cppOverRealHttpServerReportsFailedAndHttpErrors() = runBlocking {
        // failed status
        RealSfxServer { srv, ex, _ ->
            if (ex.requestURI.path == "/generate") srv.respond(ex, 200, """{"session_id":"s2"}""")
            else srv.respond(ex, 200, """{"status":"failed","error":"CUDA OOM"}""")
        }.use { srv ->
            val r = Sa3CppBackend(srv.base, timeoutMs = 2_000, pollIntervalMs = 0, retryDelayMs = 0).generate(SfxRequest("x"))
            assertFalse(r.ok)
            assertTrue(r.error!!.contains("CUDA OOM"), r.error)
        }
        // 401/403/500 on POST: no retry, readable error
        for ((code, needle) in listOf(401 to "HTTP 401", 403 to "HTTP 403", 500 to "HTTP 500")) {
            RealSfxServer { srv, ex, _ -> srv.respond(ex, code, """{"detail":"nope $code"}""") }.use { srv ->
                val r = Sa3CppBackend(srv.base, timeoutMs = 2_000, pollIntervalMs = 0, retryDelayMs = 0).generate(SfxRequest("x"))
                assertFalse(r.ok)
                assertTrue(r.error!!.contains(needle), r.error)
                if (code == 401 || code == 403) assertTrue(r.error!!.contains("API-ключ"), r.error)
                if (code == 500) assertTrue(r.error!!.contains("nope 500"), r.error)
                assertEquals(1, srv.recorded.size, "HTTP $code is not retried")
            }
        }
        // 429 exhausts the bounded retry (POST + 2 retries = 3 attempts) and reports honestly
        RealSfxServer { srv, ex, _ -> srv.respond(ex, 429, "slow down") }.use { srv ->
            val r = Sa3CppBackend(srv.base, timeoutMs = 2_000, pollIntervalMs = 0, retryDelayMs = 0).generate(SfxRequest("x"))
            assertFalse(r.ok)
            assertTrue(r.error!!.contains("HTTP 429"), r.error)
            assertEquals(3, srv.recorded.size)
        }
    }

    @Test fun defaultTransportTimeoutAbortRefusedAndByteLimitAreHonest() = runBlocking {
        // Read timeout: server stalls longer than the client timeout.
        RealSfxServer { srv, ex, _ ->
            Thread.sleep(1_200)
            runCatching { srv.respond(ex, 200, """{"session_id":"late"}""") }
        }.use { srv ->
            val t0 = System.nanoTime()
            val r = Sa3CppBackend(srv.base, timeoutMs = 200, pollIntervalMs = 0, retryDelayMs = 0).generate(SfxRequest("x"))
            val ms = (System.nanoTime() - t0) / 1_000_000
            assertFalse(r.ok)
            assertTrue(r.error!!.startsWith("sa3cpp:"), r.error)
            assertTrue(ms < 1_100, "timeout returned in ${ms}ms")
        }
        // Abrupt close ("обрыв"): server drops the connection without any response.
        RealSfxServer { _, ex, _ -> ex.close() }.use { srv ->
            val r = Sa3CppBackend(srv.base, timeoutMs = 1_500, pollIntervalMs = 0, retryDelayMs = 0).generate(SfxRequest("x"))
            assertFalse(r.ok)
            assertTrue(r.error!!.startsWith("sa3cpp:"), r.error)
        }
        // Connection refused: the port is closed before the request.
        val deadPort = RealSfxServer { srv, ex, _ -> srv.respond(ex, 200, "{}") }.use { it.port }
        val refused = Sa3CppBackend("http://127.0.0.1:$deadPort", timeoutMs = 1_000, pollIntervalMs = 0, retryDelayMs = 0).generate(SfxRequest("x"))
        assertFalse(refused.ok)
        assertTrue(refused.error!!.startsWith("sa3cpp:"), refused.error)
        // Byte limit: DefaultSfxTransport stops reading at maxBytes.
        RealSfxServer { srv, ex, _ -> srv.respond(ex, 200, "x".repeat(4096), "application/octet-stream") }.use { srv ->
            val reply = DefaultSfxTransport.request("GET", "${srv.base}/big", emptyMap(), null, maxBytes = 64, timeoutMs = 2_000)
            assertEquals(200, reply.code)
            assertEquals(64, reply.body.size)
            assertEquals("x".repeat(64), reply.text())
        }
    }

    @Test fun sa3cppOverRealHttpServerFollows307Redirects() = runBlocking {
        val b64 = java.util.Base64.getEncoder().encodeToString(wavBytes)
        RealSfxServer { srv, ex, _ ->
            when {
                ex.requestMethod == "POST" && ex.requestURI.path == "/generate" -> srv.redirect(ex, 307, "/generate-v2")
                ex.requestMethod == "POST" && ex.requestURI.path == "/generate-v2" -> srv.respond(ex, 200, """{"session_id":"s9"}""")
                ex.requestMethod == "GET" && ex.requestURI.path == "/poll_status/s9" -> srv.redirect(ex, 307, "/poll-v2?consume=1")
                ex.requestURI.path == "/poll-v2" -> srv.respond(ex, 200, """{"status":"completed","audio_data":"$b64","meta":{"seed":7}}""")
                else -> srv.respond(ex, 404, "")
            }
        }.use { srv ->
            val res = Sa3CppBackend(srv.base, timeoutMs = 2_000, pollIntervalMs = 0, retryDelayMs = 0).generate(SfxRequest("x"))
            assertTrue(res.ok, res.error)
            assertTrue(res.wav!!.contentEquals(wavBytes))
            assertEquals(7L, res.seed)
            assertEquals("POST", srv.recorded[0].method)
            assertEquals("POST", srv.recorded[1].method)
            assertEquals("/generate-v2", srv.recorded[1].path)
            assertEquals("GET", srv.recorded[2].method)
            assertEquals("/poll-v2", srv.recorded[3].path)
            assertEquals("consume=1", srv.recorded[3].query)
        }
    }

    @Test fun defaultTransportFollowsRedirectsSafelyAndDropsAuthorizationAcrossOrigins() = runBlocking {
        // 307 keeps method/body/headers on the same origin; 302 switches POST to GET.
        RealSfxServer { srv, ex, _ ->
            when (ex.requestURI.path) {
                "/a" -> srv.redirect(ex, 307, "/b")
                "/b" -> srv.respond(ex, 200, "OK-B")
                "/a302" -> srv.redirect(ex, 302, "/b302")
                "/b302" -> srv.respond(ex, 200, "OK-302")
                else -> srv.respond(ex, 404, "")
            }
        }.use { srv ->
            val auth = mapOf("Authorization" to "Key secret", "Content-Type" to "application/json")
            val r307 = DefaultSfxTransport.request("POST", "${srv.base}/a", auth, """{"p":1}""", 1000, 2_000)
            assertEquals(200, r307.code)
            assertEquals("OK-B", r307.text())
            val after307 = srv.recorded.last()
            assertEquals("/b", after307.path)
            assertEquals("POST", after307.method)
            assertEquals("""{"p":1}""", after307.body)
            assertEquals("Key secret", after307.headers["authorization"])

            val r302 = DefaultSfxTransport.request("POST", "${srv.base}/a302", auth, """{"p":2}""", 1000, 2_000)
            assertEquals(200, r302.code)
            assertEquals("OK-302", r302.text())
            val after302 = srv.recorded.last()
            assertEquals("GET", after302.method)
            assertEquals("", after302.body)
            assertEquals("Key secret", after302.headers["authorization"], "same origin keeps Authorization")
        }

        // Cross-origin 307 (127.0.0.1 -> localhost, different port): Authorization must be dropped.
        RealSfxServer { srv, ex, _ -> srv.respond(ex, 200, "TARGET-OK") }.use { target ->
            RealSfxServer { srv, ex, _ -> srv.redirect(ex, 307, "http://localhost:${target.port}/target") }.use { origin ->
                val r = DefaultSfxTransport.request("GET", "${origin.base}/go", mapOf("Authorization" to "Key secret"), null, 1000, 2_000)
                assertEquals(200, r.code)
                assertEquals("TARGET-OK", r.text())
                assertEquals(1, target.recorded.size)
                val hit = target.recorded.first()
                assertEquals("/target", hit.path)
                assertNull(hit.headers["authorization"], "Authorization must not follow a redirect to another origin")
            }
        }

        // More than MAX_REDIRECTS hops: refused honestly instead of looping.
        RealSfxServer { srv, ex, _ -> srv.redirect(ex, 302, "/loop") }.use { srv ->
            val e = assertFailsWith<IllegalStateException> {
                DefaultSfxTransport.request("GET", "${srv.base}/loop", emptyMap(), null, 1000, 2_000)
            }
            assertTrue(e.message!!.contains("редиректов"), e.message)
            assertEquals(DefaultSfxTransport.MAX_REDIRECTS + 1, srv.recorded.size)
        }

        // Redirect to a host outside the URL policy is blocked.
        RealSfxServer { srv, ex, _ -> srv.redirect(ex, 302, "http://example.com/x") }.use { srv ->
            val e = assertFailsWith<IllegalStateException> {
                DefaultSfxTransport.request("GET", "${srv.base}/evil", emptyMap(), null, 1000, 2_000)
            }
            assertTrue(e.message!!.contains("политикой URL"), e.message)
            assertEquals(1, srv.recorded.size, "blocked redirect must not be fetched")
        }
    }
}