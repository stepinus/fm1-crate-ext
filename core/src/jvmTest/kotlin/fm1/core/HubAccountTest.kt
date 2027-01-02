package fm1.core

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import kotlin.test.*

class HubAccountTest {
    private fun user(favs: String = "[]") = """{"ok":true,"user":{"email":"a@b.c","vibe":false,"notify":null,"favs":$favs,"hidden":["x"],"ratings":{"skiff":4},"notes":[]},"ratings":{"skiff":[4.5,12]}}"""

    /** A stand-in for the hub: answers per path and keeps what it was asked. */
    private fun hub(answers: Map<String, Pair<Int, String>>, block: suspend (String, List<String>) -> Unit) {
        val seen = ArrayList<String>()
        val s = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        s.createContext("/api/") { ex ->
            val path = ex.requestURI.path.removePrefix("/api/")
            seen += "${ex.requestMethod} $path ${ex.requestHeaders.getFirst("Cookie") ?: "-"} ${ex.requestHeaders.getFirst("X-Hub") ?: "-"} ${ex.requestBody.readBytes().toString(Charsets.UTF_8)}".trim()
            if (path == "code") ex.responseHeaders.add("Set-Cookie", "hub_s=secret; path=/; Max-Age=31536000; HttpOnly; Secure")
            if (path == "logout") ex.responseHeaders.add("Set-Cookie", "hub_s=deleted; Max-Age=0; path=/")
            val (status, body) = answers[path] ?: (200 to user())
            ex.sendResponseHeaders(status, body.toByteArray().size.toLong()); ex.responseBody.use { it.write(body.toByteArray()) }
        }
        s.start()
        try { kotlinx.coroutines.runBlocking { block("http://127.0.0.1:${s.address.port}", seen) } } finally { s.stop(0) }
    }

    @Test fun signInKeepsTheSessionAndSignOutForgetsIt() = hub(mapOf("login" to (200 to """{"ok":true}"""))) { url, seen ->
        var kept: String? = null
        val api = HubApi(url, null) { kept = it }
        api.requestCode("a@b.c", false)
        assertEquals("""POST login - 1 {"email":"a@b.c","website":"","vibe":false,"notify":false}""", seen[0])
        assertEquals("a@b.c", api.signIn("a@b.c", "123456").user?.email); assertEquals("secret", kept)
        val r = api.me()
        assertTrue(seen.last().startsWith("GET me hub_s=secret -")); assertEquals(HubScore(4.5, 12), r.scores["skiff"]); assertEquals(4, r.user?.ratings?.get("skiff"))
        api.signOut(); assertNull(kept)
    }

    @Test fun theHubsOwnWordsReachTheUser() = hub(mapOf("code" to (400 to """{"ok":false,"error":"That code is wrong."}"""), "me" to (502 to "<html>"))) { url, _ ->
        val api = HubApi(url, "old") {}
        assertEquals("That code is wrong.", assertFailsWith<HubException> { api.signIn("a@b.c", "1") }.message)
        assertFailsWith<HubException> { api.me() }; assertEquals("old", api.session)      // a broken server does not sign anyone out
    }

    @Test fun aLowRatingNeedsAReasonAndTheLineGoesWithIt() = hub(emptyMap()) { url, seen ->
        val api = HubApi(url, "s") {}
        assertFails { api.rate("skiff", 1, "bad", false) }; assertTrue(seen.isEmpty())
        api.rate("skiff", 2, "It hangs on save", true)
        assertTrue(seen.single().endsWith("""{"fw":"skiff","stars":2,"note":"It hangs on save","pub":true}"""))
        api.rate("skiff", 5, "", false); assertEquals(2, seen.size)
        api.rate("skiff", 5, "Love it", false); assertTrue(seen.last().startsWith("POST note"))
    }

    @Test fun readsPhpsListsAsObjects() {
        val j = kotlinx.serialization.json.Json.parseToJsonElement(user("""{"0":"a","2":"b"}""").replace("""{"skiff":4}""", "[]")) as kotlinx.serialization.json.JsonObject
        val r = HubApi.reply(j); assertEquals(setOf("a", "b"), r.user?.favs); assertEquals(emptyMap(), r.user?.ratings)
    }

    @Test fun publicRatingsAndReviewsNeedNoSignIn() {
        val seen = ArrayList<String>()
        val s = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        s.createContext("/api/") { ex ->
            val path = ex.requestURI.path.removePrefix("/api/")
            val query = ex.requestURI.query ?: ""
            seen += "${ex.requestMethod} $path?$query cookie=${ex.requestHeaders.getFirst("Cookie") ?: "-"}"
            val body = when {
                path == "ratings" && query == "fw=x0x" -> """{"ok":true,"fw":"x0x","dist":{"1":2,"2":1,"3":5,"4":12,"5":46},"lines":[{"stars":5,"note":"90s Vibes!","day":"2026-12-23"},{"stars":4,"note":"  ","day":"2026-12-01"},{"stars":5,"note":"great","day":""}]}"""
                path == "ratings" -> """{"ok":true,"ratings":{"x0x":[4.5,66],"skiff":[4.54,124]}}"""
                else -> """{"ok":false,"error":"not found"}"""
            }
            ex.sendResponseHeaders(200, body.toByteArray().size.toLong()); ex.responseBody.use { it.write(body.toByteArray()) }
        }
        s.start()
        try {
            kotlinx.coroutines.runBlocking {
                val api = HubApi("http://127.0.0.1:${s.address.port}", null) {}
                val all = api.allRatings()
                assertEquals(HubScore(4.5, 66), all["x0x"]); assertEquals(HubScore(4.54, 124), all["skiff"])
                assertTrue(seen.last().startsWith("GET ratings? cookie=-"), "no session or X-Hub is needed for public ratings")
                val r = api.reviews("x0x")
                assertEquals(mapOf(1 to 2, 2 to 1, 3 to 5, 4 to 12, 5 to 46), r.distribution)
                assertEquals(66, r.votes)
                assertEquals(listOf(HubReview(5, "90s Vibes!", "2026-12-23"), HubReview(5, "great", "")), r.lines)
                assertTrue(seen.last().startsWith("GET ratings?fw=x0x cookie=-"))
            }
        } finally { s.stop(0) }
    }

    @Test fun reviewsReaderToleratesMissingPartsAndBadIds() {
        val j = kotlinx.serialization.json.Json.parseToJsonElement("""{"ok":true,"fw":"a b","dist":{"5":3,"9":4},"lines":[{"stars":2,"note":"x"}]}""") as kotlinx.serialization.json.JsonObject
        val r = HubApi.parseReviews(j)
        assertEquals(mapOf(5 to 3), r.distribution)
        assertEquals(0.0, HubReviews().recommendShare)
        assertEquals(1.0, r.recommendShare)
        assertEquals(HubReview(2, "x", ""), r.lines.single())
        assertEquals("a%20b%2Fc", HubApi.enc("a b/c"))
        assertEquals("loom-8", HubApi.enc("loom-8"))
    }

    @Test fun bothSidesKeepTheirChanges() {
        val first = HubPlan.favs(emptySet(), setOf("a", "b"), setOf("b", "c"))
        assertEquals(HubPlan(setOf("a"), emptySet(), setOf("c"), emptySet()), first)          // the first time nothing is removed
        val later = HubPlan.favs(setOf("a", "b", "c"), setOf("b", "c", "d"), setOf("a", "b", "e"))
        assertEquals(HubPlan(setOf("d"), setOf("a"), setOf("e"), setOf("c")), later)
        assertEquals(HubPlan(emptySet(), emptySet(), emptySet(), emptySet()), HubPlan.favs(setOf("a"), setOf("a"), setOf("a")))
    }

    @Test fun theHubFillsInButDoesNotOverwrite() {
        val l = Library().set("a", "rating", "2", 1).flag("c", "fav", true, 1)
        val r = l.fromHub(HubPlan(emptySet(), emptySet(), setOf("b"), setOf("c")), setOf("h"), mapOf("a" to 5, "b" to 4, "smk37:x" to 3), 9)
        assertEquals(2, r.mark("a").rating); assertEquals(4, r.mark("b").rating)
        assertTrue(r.mark("b").fav && !r.mark("c").fav && r.mark("h").skipped); assertFalse("smk37:x" in r.cells)
        assertEquals(setOf("a"), setOf("a", "smk37:x").fm1Ids())
    }
}
