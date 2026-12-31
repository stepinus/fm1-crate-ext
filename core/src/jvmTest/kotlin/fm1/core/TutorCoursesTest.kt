package fm1.core

import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Remote-first course loading: the repository is tried first (dev, then feat/tutor, then main),
 * a good answer is cached under `<dir>/<id>.json`, and any failure degrades to the disk cache and
 * then to the bundled asset without ever replacing a good cache with malformed JSON.
 */
class TutorCoursesTest {
    private fun tempDir(): File =
        Files.createTempDirectory(File("build").apply { mkdirs() }.toPath(), "tutor-courses-").toFile()

    private fun courseJson(id: String, body: String, goal: String = TutorCourses.goalFor(id).id) = """
        {"firmware":"X0X","goal":"$goal","title":"Remote $id","steps":[
          {"id":"$id-1","title":"Step $id","text":"$body","targets":["PLAY"],
           "actions":[{"op":"press","id":12,"label":"PLAY"}],"expect":"PLAY горит","autoCredit":true}
        ]}
    """.trimIndent()

    private fun bundledJson(id: String, body: String = "BUNDLED lesson for $id.") =
        courseJson(id, body, goal = TutorCourses.goalFor(id).id)

    @Test fun remoteSuccessBeatsBundledAndIsCached() {
        val dir = tempDir()
        try {
            val seen = ArrayList<String>()
            val net = courseJson("x0x_live", "REMOTE lesson from the repository.")
            val courses = TutorCourses(
                dir = dir,
                fetch = { url -> seen += url; net },
                asset = { id -> bundledJson(id) },
            )
            val course = courses.load("x0x_live", TutorGoal.LIVE)
            assertNotNull(course)
            assertEquals("Remote x0x_live", course.title)
            assertEquals("REMOTE lesson from the repository.", course.steps.single().text)
            // dev is the first branch tried, at the exact repository asset path.
            assertEquals(
                "https://raw.githubusercontent.com/stepinus/fm1-crate-ext/dev/app/src/main/assets/tutor/x0x_live.json",
                seen.first(),
            )
            // The validated course is saved to the disk cache.
            val file = File(dir, "x0x_live.json")
            assertTrue(file.isFile && file.length() > 0)
            assertEquals(course, courses.cached("x0x_live", TutorGoal.LIVE))
        } finally { dir.deleteRecursively() }
    }

    @Test fun dev404FallsBackToFeatLoom8ThenMain() {
        val dir = tempDir()
        try {
            val seen = ArrayList<String>()
            val courses = TutorCourses(
                dir = dir,
                fetch = { url ->
                    seen += url
                    if ("/dev/" in url) throw IllegalStateException("HTTP 404") else if ("/feat/loom8/" in url) throw IllegalStateException("HTTP 404") else courseJson("x0x_live", "REMOTE from main.")
                },
                asset = { id -> bundledJson(id) },
            )
            val course = courses.load("x0x_live", TutorGoal.LIVE)
            assertNotNull(course)
            assertEquals("REMOTE from main.", course.steps.single().text)
            assertEquals(3, seen.size)
            assertTrue("/dev/" in seen[0] && "/feat/loom8/" in seen[1] && "/main/" in seen[2], seen.toString())
            assertTrue(File(dir, "x0x_live.json").isFile)
        } finally { dir.deleteRecursively() }
    }

    @Test fun loom8CoursesLoadRemoteFirstFromTheSameAssetPath() {
        val dir = tempDir()
        try {
            val seen = ArrayList<String>()
            val courses = TutorCourses(
                dir = dir,
                fetch = { url ->
                    seen += url
                    val id = TutorCourses.COURSES.firstOrNull { "/$it.json" in url } ?: error("unknown $url")
                    if (id.startsWith("loom8")) courseJson(id, "REMOTE $id.").replace("\"X0X\"", "\"LOOM-8\"") else courseJson(id, "REMOTE $id.")
                },
                asset = { id -> bundledJson(id) },
            )
            for ((id, goal) in listOf(
                "loom8_live" to TutorGoal.LIVE,
                "loom8_production" to TutorGoal.PRODUCTION,
                "loom8_tour" to TutorGoal.OTHER,
            )) {
                val course = courses.load(id, goal)
                assertNotNull(course)
                assertEquals("LOOM-8", course.firmware)
                assertEquals("REMOTE $id.", course.steps.single().text)
                assertTrue(File(dir, "$id.json").isFile)
            }
            assertTrue(seen.any { it == "https://raw.githubusercontent.com/stepinus/fm1-crate-ext/dev/app/src/main/assets/tutor/loom8_live.json" }, seen.toString())
            assertTrue(seen.any { it.endsWith("/dev/app/src/main/assets/tutor/loom8_production.json") })
            assertTrue(seen.any { it.endsWith("/dev/app/src/main/assets/tutor/loom8_tour.json") })
            assertEquals(TutorGoal.LIVE, TutorCourses.goalFor("loom8_live"))
            assertEquals(TutorGoal.PRODUCTION, TutorCourses.goalFor("loom8_production"))
            assertEquals(TutorGoal.OTHER, TutorCourses.goalFor("loom8_tour"))
            assertEquals("loom8_live", TutorCourses.assetFor(TutorGoal.LIVE, Fm1Firmware.LOOM8))
        } finally { dir.deleteRecursively() }
    }

    @Test fun networkFailureUsesCacheThenBundled() {
        val dir = tempDir()
        try {
            // No cache yet: offline open falls back to the bundled asset.
            val cold = TutorCourses(
                dir = dir,
                fetch = { throw IllegalStateException("timeout") },
                asset = { id -> bundledJson(id) },
            )
            val offlineBundled = cold.load("x0x_live", TutorGoal.LIVE)
            assertNotNull(offlineBundled)
            assertEquals("BUNDLED lesson for x0x_live.", offlineBundled.steps.single().text)
            assertFalse(File(dir, "x0x_live.json").exists())

            // Populate the cache from a good remote answer, then go offline again.
            val online = TutorCourses(
                dir = dir,
                fetch = { courseJson("x0x_live", "REMOTE cached lesson.") },
                asset = { id -> bundledJson(id) },
            )
            assertNotNull(online.load("x0x_live", TutorGoal.LIVE))

            val seen = ArrayList<String>()
            val offline = TutorCourses(
                dir = dir,
                fetch = { url -> seen += url; throw IllegalStateException("timeout") },
                asset = { id -> bundledJson(id) },
            )
            val cachedCourse = offline.load("x0x_live", TutorGoal.LIVE)
            assertNotNull(cachedCourse)
            assertEquals("REMOTE cached lesson.", cachedCourse.steps.single().text)
            // A network failure stops at the first branch instead of timing out on all three.
            assertEquals(1, seen.size)
        } finally { dir.deleteRecursively() }
    }

    @Test fun invalidJsonDoesNotOverwriteGoodCache() {
        val dir = tempDir()
        try {
            val good = TutorCourses(
                dir = dir,
                fetch = { courseJson("x0x_live", "GOOD remote lesson.") },
                asset = { id -> bundledJson(id) },
            )
            assertNotNull(good.load("x0x_live", TutorGoal.LIVE))
            val cache = File(dir, "x0x_live.json")
            val before = cache.readText()

            val invalidCases = listOf(
                courseJson("x0x_live", "wrong firmware").replace("\"X0X\"", "\"ELIXIR\""),
                """{"firmware":"X0X","title":"Empty","steps":[]}""",
                """{"firmware":"X0X","steps":[{"id":"x","title":"","text":""}]}""",
                "not json at all",
                """{"title":"No firmware","steps":[{"text":"Missing firmware field"}]}""",
            )
            for (bad in invalidCases) {
                val badLoader = TutorCourses(
                    dir = dir,
                    fetch = { bad },
                    asset = { id -> bundledJson(id) },
                )
                val course = badLoader.load("x0x_live", TutorGoal.LIVE)
                assertNotNull(course)
                assertEquals("GOOD remote lesson.", course.steps.single().text, "invalid remote JSON ($bad) must not win")
                assertEquals(before, cache.readText(), "invalid remote JSON must not overwrite the good cache")
                assertTrue(badLoader.validate(bad, TutorGoal.LIVE) == null, "validator rejects $bad")
            }
        } finally { dir.deleteRecursively() }
    }

    @Test fun prefetchWarmsAllCoursesAndSurvivesFailures() {
        val dir = tempDir()
        try {
            val fetched = ArrayList<String>()
            val courses = TutorCourses(
                dir = dir,
                fetch = { url ->
                    fetched += url
                    val id = TutorCourses.COURSES.firstOrNull { "/$it.json" in url } ?: error("unknown $url")
                    if (id == "x0x_production") throw IllegalStateException("HTTP 404") else courseJson(id, "PREFETCHED $id.")
                },
                asset = { id -> bundledJson(id) },
            )
            val saved = courses.prefetch()
            // Prefetch keeps going past a missing course and stores each good one.
            assertEquals(listOf("x0x_live", "x0x_tour", "loom8_live", "loom8_production", "loom8_tour"), saved)
            assertTrue(File(dir, "x0x_live.json").isFile)
            assertTrue(File(dir, "x0x_tour.json").isFile)
            assertTrue(File(dir, "loom8_live.json").isFile)
            assertTrue(File(dir, "loom8_production.json").isFile)
            assertTrue(File(dir, "loom8_tour.json").isFile)
            assertFalse(File(dir, "x0x_production.json").exists())
            // production tried dev, feat/loom8 and main (404s); all other five hit dev first.
            assertEquals(3 + 5, fetched.size)
            val live = courses.cached("x0x_live", TutorGoal.LIVE)
            val tour = courses.cached("x0x_tour", TutorGoal.OTHER)
            val loom = courses.cached("loom8_live", TutorGoal.LIVE)
            assertNotNull(live)
            assertNotNull(tour)
            assertNotNull(loom)
            assertEquals("PREFETCHED x0x_live.", live.steps.single().text)
            assertEquals("PREFETCHED x0x_tour.", tour.steps.single().text)
            assertEquals("PREFETCHED loom8_live.", loom.steps.single().text)
            assertEquals(TutorGoal.PRODUCTION, TutorGoal.of("production"))
        } finally { dir.deleteRecursively() }
    }

    @Test fun realHttpFallbackToMainViaLocalServer() {
        val dir = tempDir()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val seen = ArrayList<String>()
        server.createContext("/") { ex ->
            val path = ex.requestURI.path
            seen += path
            val ok = path == "/main/${TutorCourses.ASSET_PATH}/x0x_live.json"
            val body = if (ok) courseJson("x0x_live", "LOCAL HTTP from main.") else "missing"
            val bytes = body.toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(if (ok) 200 else 404, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            // Default fetch uses the app's plain Http client with the short timeout.
            val courses = TutorCourses(
                dir = dir,
                asset = { id -> bundledJson(id) },
                baseUrl = base,
            )
            val course = courses.load("x0x_live", TutorGoal.LIVE)
            assertNotNull(course)
            assertEquals("LOCAL HTTP from main.", course.steps.single().text)
            assertEquals(
                listOf(
                    "/dev/${TutorCourses.ASSET_PATH}/x0x_live.json",
                    "/feat/loom8/${TutorCourses.ASSET_PATH}/x0x_live.json",
                    "/main/${TutorCourses.ASSET_PATH}/x0x_live.json",
                ),
                seen,
            )
            assertTrue(File(dir, "x0x_live.json").isFile)
        } finally { server.stop(0); dir.deleteRecursively() }
    }
}