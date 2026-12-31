package fm1.core

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * The hand-written lessons (x0x and LOOM-8) are shipped in the APK as assets, but their source
 * of truth is the fork repository (`stepinus/fm1-crate-ext`): the app reads them remote-first so
 * a lesson can be corrected without rebuilding the APK.
 *
 * Order for every load: remote JSON from `raw.githubusercontent.com` over plain HTTP ->
 * validated (x0x firmware, non-empty steps), saved to `filesDir/tutor/<id>.json` -> returned.
 * On a network error or invalid JSON the disk cache is used, and when that is missing or broken
 * the bundled asset is used. A failed or invalid download never overwrites a good cache file.
 */
class TutorCourses(
    private val dir: File,
    private val fetch: (String) -> String = { url ->
        Http.getText(url, MAX_JSON_BYTES, connectTimeoutMs = CONNECT_TIMEOUT_MS, readTimeoutMs = READ_TIMEOUT_MS)
    },
    private val asset: (String) -> String? = { null },
    private val baseUrl: String = BASE_URL,
    private val log: (String) -> Unit = {},
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false; explicitNulls = false }

    init { dir.mkdirs() }

    private fun cacheFile(id: String) = File(dir, "$id.json")

    /** Remote URL of [id] on [branch]; the repository keeps the assets at the app's asset path. */
    fun url(branch: String, id: String): String = "$baseUrl/$branch/$ASSET_PATH/$id.json"

    /** Parses and validates a course JSON: x0x firmware, at least one usable step. */
    fun validate(raw: String, goal: TutorGoal): TutorCourse? {
        val parsed = runCatching { Tutor.parse(raw) }.getOrNull() ?: return null
        if (!Tutor.supportsFirmware(parsed.firmware)) return null
        if (parsed.steps.isEmpty()) return null
        val course = runCatching { Tutor.sanitize(parsed, System.currentTimeMillis(), goal = goal.id) }.getOrNull() ?: return null
        if (course.steps.isEmpty()) return null
        return course
    }

    /** The validated course saved on disk for [id], or null when it is missing or broken. */
    fun cached(id: String, goal: TutorGoal = goalFor(id)): TutorCourse? {
        val f = cacheFile(id)
        if (!f.isFile) return null
        val raw = runCatching { f.readText() }.getOrNull() ?: return null
        return validate(raw, goal)
    }

    /** The lesson shipped in the APK for [id], or null when that asset is missing or broken. */
    fun bundled(id: String, goal: TutorGoal = goalFor(id)): TutorCourse? {
        val raw = runCatching { asset(id) }.getOrNull() ?: return null
        return validate(raw, goal)
    }

    private fun saveCache(id: String, course: TutorCourse): Boolean = runCatching {
        dir.mkdirs()
        val f = cacheFile(id)
        val tmp = File(dir, f.name + ".tmp")
        tmp.writeText(json.encodeToString(course))
        if (!tmp.renameTo(f)) { f.writeText(tmp.readText()); tmp.delete() }
        true
    }.getOrDefault(false)

    /**
     * Tries the branches in order (`dev`, then `feat/loom8`, then `main`) while a branch answers
     * HTTP 404. Any other network error stops the chain at once so an offline open pays one short
     * timeout, not three. A good answer is saved to the cache; a malformed one is ignored and
     * leaves the cache untouched.
     */
    fun remote(id: String, goal: TutorGoal = goalFor(id)): TutorCourse? {
        for (branch in BRANCHES) {
            val raw = try {
                fetch(url(branch, id))
            } catch (e: Exception) {
                val msg = e.message.orEmpty()
                if ("HTTP 404" in msg) { log("tutor $id: 404 on $branch"); continue }
                log("tutor $id: remote failed on $branch: ${msg.take(120)}")
                return null
            }
            val course = validate(raw, goal)
            if (course == null) {
                log("tutor $id: invalid JSON from $branch ignored")
                return null
            }
            saveCache(id, course)
            log("tutor $id: loaded from $branch")
            return course
        }
        log("tutor $id: not found on ${BRANCHES.joinToString("/")}")
        return null
    }

    /** Remote first, then the disk cache, then the bundled asset. */
    fun load(id: String, goal: TutorGoal = goalFor(id)): TutorCourse? =
        remote(id, goal) ?: cached(id, goal) ?: bundled(id, goal)

    /** Best-effort warm-up of every bundled course, called at app start on a background thread. */
    fun prefetch(): List<String> {
        val saved = ArrayList<String>()
        for (id in COURSES) {
            val goal = goalFor(id)
            val course = runCatching { remote(id, goal) }.getOrNull() ?: continue
            if (course.steps.isNotEmpty() && cacheFile(id).isFile) saved += id
        }
        return saved
    }

    companion object {
        const val REPO = "stepinus/fm1-crate-ext"
        const val BASE_URL = "https://raw.githubusercontent.com/$REPO"
        const val ASSET_PATH = "app/src/main/assets/tutor"
        val BRANCHES: List<String> = listOf("dev", "feat/loom8", "main")
        val COURSES: List<String> = listOf(
            "x0x_live", "x0x_production", "x0x_tour",
            "loom8_live", "loom8_production", "loom8_tour",
        )

        /** Short timeouts: a stale course is never worth holding the tutor open. */
        const val CONNECT_TIMEOUT_MS = 4000
        const val READ_TIMEOUT_MS = 6000
        const val MAX_JSON_BYTES = 2_000_000L

        /** Course id (same as its asset/remote file name) for a learning goal and firmware. */
        fun assetFor(goal: TutorGoal, firmware: Fm1Firmware = Fm1Firmware.X0X): String {
            val prefix = if (firmware == Fm1Firmware.LOOM8) "loom8" else "x0x"
            return "${prefix}_${when (goal) {
                TutorGoal.LIVE -> "live"
                TutorGoal.PRODUCTION -> "production"
                TutorGoal.OTHER -> "tour"
            }}"
        }

        /** Learning goal of a course id (x0x or loom8). */
        fun goalFor(id: String): TutorGoal = when {
            id.endsWith("_production") -> TutorGoal.PRODUCTION
            id.endsWith("_tour") -> TutorGoal.OTHER
            else -> TutorGoal.LIVE
        }
    }
}