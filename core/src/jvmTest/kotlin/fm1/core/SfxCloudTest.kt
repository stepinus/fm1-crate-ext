package fm1.core

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Offline mock-HTTP tests for the cloud Stable Audio 3 backends: sa3.cpp job API and fal.ai queue
 * API. No real network: a scripted [SfxTransport] records requests and returns canned replies.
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

        // HTTP only for local hosts, https required elsewhere.
        assertTrue(Sa3CppBackend.validateSa3Base("http://192.168.1.5:8006")!!.contains("localhost"))
        assertEquals(null, Sa3CppBackend.validateSa3Base("https://sa3.example.com"))
        assertEquals(null, Sa3CppBackend.validateSa3Base("http://10.0.2.2:8006"))
        val badBase = Sa3CppBackend("http://192.168.1.5:8006", timeoutMs = 1_000, transport = ScriptedTransport { _, _, _, _ -> error("no network") }, pollIntervalMs = 0, retryDelayMs = 0)
            .generate(SfxRequest("x"))
        assertFalse(badBase.ok)
        assertEquals(0, 0)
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
}