package fm1.core

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The real RouterAI endpoint and the real tutor agents, on the exact model Hermes itself runs on:
 * `~deepseek/deepseek-v4-flash-latest` (the leading `~` is part of the id; RouterAI resolves it to
 * DeepSeek Flash). Network-bound and needs a key, so it runs only when the key is given by path
 * (never in the repo):
 *
 *   FM1_LIVE_TESTS=1 FM1_ROUTERAI_KEY_FILE="/home/spark/routerai key" ./gradlew :core:jvmTest --tests 'fm1.core.TutorRouterAILiveTest'
 *
 * The key is read from the file, used in memory and never printed.
 */
class TutorRouterAILiveTest {
    private val key: String
        get() = File(System.getenv("FM1_ROUTERAI_KEY_FILE") ?: "").let { f ->
            check(f.isFile) { "Set FM1_ROUTERAI_KEY_FILE to the file holding the RouterAI key" }
            f.readText().trim()
        }

    private val endpoint = Tutor.DEFAULT_ENDPOINT
    private val model = Tutor.DEFAULT_MODEL

    /** The real planner + section writer agents on the default model, with readPage injected (no web fetch). */
    @Test fun plannerAndWriterRunOnDeepseekFlash() {
        if (System.getenv("FM1_LIVE_TESTS") != "1") return
        val readme = """
            # FM-1 Blip
            A tiny pocket synth firmware. Press PLAY to start the sequencer. Turn K1 to change the tempo.
            Press REC to arm recording, then play the keyboard (F3 to G5). Press HOME to get back to the first screen.
        """.trimIndent()
        val manual = """
            # FM-1 Blip manual
            Controls: PLAY starts and stops the pattern, REC arms recording, HOME returns to the main screen.
            K1 is tempo; SELECT and PRESET move between patterns. The keyboard runs from F3 to G5 and plays notes while the sequencer runs.
            Practice: press PLAY, turn K1 twice, then play a C4 on the keyboard.
        """.trimIndent()
        val course = TutorAgent.generate(
            entryName = "FM-1 Blip",
            author = "Test Maker",
            version = "1.0",
            readme = readme,
            links = listOf("https://example.com/manual/"),
            baseUrl = endpoint,
            apiKey = key,
            model = model,
            maxSections = 2,
            readPage = { manual },
        )
        println("RouterAI tutor model=$model -> ${course.title}: ${course.modules.size} modules, ${course.stepCount} steps")
        assertTrue(course.modules.isNotEmpty(), "the tutor returned no modules")
        val steps = course.modules.flatMap { it.steps }
        assertTrue(steps.any { it.highlight != null || it.demo.isNotEmpty() }, "no step points at a control")
        assertTrue(steps.all { it.text.isNotBlank() })
        // Every demo action the model wrote is one the pipeline can actually play on the emulator.
        val ops = steps.flatMap { TutorPipeline.ops(it) }
        println("RouterAI tutor pipeline ops=${TutorPipeline.describe(ops)}")
        assertTrue(ops.isNotEmpty(), "no pipeline actions for any step")
    }

    @Test fun endpointAndModelNamesArePinned() {
        assertEquals("https://routerai.ru/api/v1", endpoint)
        assertEquals("~deepseek/deepseek-v4-flash-latest", model)
    }
}