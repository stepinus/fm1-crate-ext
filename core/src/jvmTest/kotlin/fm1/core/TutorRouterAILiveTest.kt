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
            # X0X
            A groovebox: 909 and 808 drums, two 303s, a breakbeat player. Press PLAY to start the sequencer.
            White keys 1-16 are the steps; black keys choose the drum sound. Turn ALGO to switch engines.
            Press HOME to show patterns and mute parts. Press REC to record knob moves.
        """.trimIndent()
        val manual = """
            # X0X manual
            Controls: PLAY starts and stops the pattern, REC records knob moves, HOME shows patterns and mutes parts.
            ALGO switches between 909, 808, 303A, 303B and BREAK. White keys 1-16 are the 16 steps; OCT+ shows steps 17-32.
            EDIT with K1 is filter cutoff and K2 resonance; ENV with a step accents it; SEQ sets pattern length.
            Practice: kick on steps 1, 5, 9, 13, clap on 5 and 13, open hat on 3, 7, 11, 15, then press PLAY.
        """.trimIndent()
        val course = TutorAgent.generate(
            entryName = "X0X",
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