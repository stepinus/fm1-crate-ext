package fm1.core

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The tutor engine is data-driven: the hand-written x0x lessons in `app/src/main/assets/tutor`
 * are the main path (no network / no LLM). This test parses those files with the same schema the
 * engine uses, walks every step through [TutorPipeline] and checks the real MIDI calls and
 * annotations the app will show and send to the emulator.
 */
class TutorBundledLessonsTest {
    private fun assetFile(name: String): File {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            val f = File(dir, "app/src/main/assets/tutor/$name")
            if (f.isFile) return f
            dir = dir.parentFile
        }
        error("bundled tutor asset $name not found from ${System.getProperty("user.dir")}")
    }

    private fun load(name: String, goal: TutorGoal): TutorCourse {
        val raw = assetFile(name).readText()
        val parsed = Tutor.parse(raw)
        assertEquals(goal.id, parsed.goal, "$name declares its learning goal")
        assertEquals("X0X", parsed.firmware, "$name is an x0x lesson")
        assertTrue(Tutor.supportsFirmware(parsed.firmware))
        val course = Tutor.sanitize(parsed, goal = goal.id)
        assertEquals(goal.id, course.goal)
        assertTrue(course.steps.size >= 12, "$name needs a full lesson, got ${course.steps.size}")
        return course
    }

    @Test fun bundledLessonsParseAndEveryStepYieldsValidEmulatorCalls() {
        val lessons = listOf(
            "x0x_live.json" to TutorGoal.LIVE,
            "x0x_production.json" to TutorGoal.PRODUCTION,
            "x0x_tour.json" to TutorGoal.OTHER,
        )
        for ((name, goal) in lessons) {
            val course = load(name, goal)
            assertEquals(course.steps.size, course.steps.map { it.id }.distinct().size, "$name step ids are unique")
            var actionSteps = 0
            var autoSteps = 0
            for (step in course.steps) {
                assertTrue(step.id.isNotBlank() && step.title.isNotBlank(), "$name: step needs id/title")
                assertTrue(step.text.length in 40..Tutor.MAX_TEXT, "$name/${step.id}: annotation text")
                assertTrue(step.targets.isNotEmpty(), "$name/${step.id}: targets")
                for (t in step.targets) assertTrue(t in Tutor.CONTROLS, "$name/${step.id}: bad target $t")
                assertNotNull(step.highlight, "$name/${step.id}: main highlight")
                assertTrue(step.highlight in Tutor.CONTROLS, "$name/${step.id}: bad highlight")
                assertTrue(step.highlight in step.targets, "$name/${step.id}: highlight is one of targets")
                assertTrue(step.expect.isNullOrBlank().not(), "$name/${step.id}: expect hint")
                assertTrue(step.source?.startsWith("https://charlesvestal.github.io/fm1-x0x/") == true, "$name/${step.id}: source")
                assertTrue(step.actions.size <= Tutor.MAX_ACTIONS, "$name/${step.id}: too many actions")

                val ops = TutorPipeline.ops(step)
                // The annotation text never shows raw emulator commands or a bare URL.
                for (copy in listOf(step.title, step.text, step.expect.orEmpty(), step.humanHint.orEmpty())) {
                    assertFalse(copy.contains("play "), "$name/${step.id}: raw 'play' command in copy: $copy")
                    assertFalse(copy.contains("http"), "$name/${step.id}: bare URL in copy: $copy")
                }
                val narr = TutorPipeline.narrate(ops)
                assertFalse(narr.contains("play "), "$name/${step.id}: raw 'play' in narration: $narr")
                assertFalse(narr.contains("http"), "$name/${step.id}: bare URL in narration: $narr")
                if (step.actions.isNotEmpty()) {
                    actionSteps++
                    assertTrue(ops.isNotEmpty(), "$name/${step.id}: actions must produce ops")
                    // Canonical actions all survive normalization and keep their meaning.
                    for (a in step.actions) {
                        assertEquals(a, Tutor.normalizeAction(a), "$name/${step.id}: canonical action round-trips")
                    }
                }
                for (op in ops) {
                    when (op) {
                        is TutorOp.Press -> {
                            assertTrue(op.id in 0..40, "$name/${step.id}: press id ${op.id}")
                            assertTrue(op.label.isNotBlank(), "$name/${step.id}: press label")
                            assertTrue(op.holdMs in 20..2000, "$name/${step.id}: holdMs")
                            assertTrue(op.gapMs in 0..2000, "$name/${step.id}: gapMs")
                            if (op.id in 0..13) assertNotNull(TutorPipeline.buttonLabel(op.id), "button ${op.id} has a face label")
                            if (op.id in 14..40) assertNotNull(TutorNote.nameFor(op.id), "key ${op.id} is on the keyboard")
                        }
                        is TutorOp.Turn -> {
                            assertTrue(op.encoder in 0..6, "$name/${step.id}: encoder ${op.encoder}")
                            assertTrue(op.label in listOf("SELECT", "PRESET", "ALGO", "K1", "K2", "K3", "K4"), "turn label ${op.label}")
                            assertTrue(op.clicks in -8..8 && op.clicks != 0, "$name/${step.id}: clicks ${op.clicks}")
                            assertTrue(op.gapMs in 0..2000)
                        }
                    }
                }
                // The engine's step matcher credits the same ops when the owner performs them by hand.
                if (ops.isNotEmpty()) {
                    val m = TutorMatcher(ops)
                    for (op in ops) when (op) {
                        is TutorOp.Press -> assertTrue(m.onPress(op.id) || !m.done, "$name/${step.id}: press matched")
                        is TutorOp.Turn -> assertTrue(m.onTurn(op.encoder, op.clicks) || !m.done, "$name/${step.id}: turn matched")
                    }
                    assertTrue(m.done, "$name/${step.id}: all ops matched in order")
                    if (step.autoCredit) autoSteps++
                } else {
                    assertFalse(step.autoCredit, "$name/${step.id}: a reading step must not auto-credit")
                }
            }
            assertTrue(actionSteps >= 10, "$name needs real doing steps, got $actionSteps")
            assertTrue(autoSteps >= 6, "$name needs auto-credit steps, got $autoSteps")
        }
    }

    @Test fun liveAndProductionCoverTheX0xFunctionsTheirGoalsPromise() {
        val live = load("x0x_live.json", TutorGoal.LIVE)
        val liveText = live.steps.joinToString("\n") { it.text + " " + it.title }
        assertTrue("126 BPM" in liveText && "124–130" in liveText, "LIVE is built around house/techno tempos")
        assertTrue("4-on-the-floor" in liveText || "4-on-floor" in liveText)
        assertTrue("303A" in liveText && "303B" in liveText && "808" in liveText && "BREAK" in liveText, "LIVE touches every x0x part")
        assertTrue("фильтр" in liveText.lowercase() && "акцент" in liveText.lowercase() && "слайд" !in liveText, "LIVE covers filter and accents")

        val liveOps = live.steps.map { TutorPipeline.ops(it) }
        val livePresses = liveOps.flatten().filterIsInstance<TutorOp.Press>().map { it.label }.toSet()
        val liveTurns = liveOps.flatten().filterIsInstance<TutorOp.Turn>().map { it.label to it.clicks }.toSet()
        // transport, patterns, parts, filter, FX, mixer, recording, song — the live rig in actions.
        assertTrue("PLAY" in livePresses && "REC" in livePresses && "SAVE" in livePresses)
        assertTrue("HOME" in livePresses && "ARP" in livePresses && "EDIT" in livePresses)
        assertTrue("LFO" in livePresses && "FX" in livePresses && "OCT+" in livePresses)
        assertTrue(("ALGO" to 2) in liveTurns && ("K1" to 3) in liveTurns && ("K2" to 2) in liveTurns)
        assertTrue(("K3" to 2) in liveTurns && ("K4" to 2) in liveTurns, "mixer sends are turned")
        assertTrue(("SELECT" to 2) in liveTurns, "tempo is set with SELECT")
        // the 4-on-floor kick + offbeat open hat are placed as real keyboard key presses
        val kick4 = live.steps.first { it.id == "live-03" }
        val kickOps = TutorPipeline.ops(kick4).filterIsInstance<TutorOp.Press>().map { it.id }
        assertEquals(listOf(15, 14, 21, 28, 35), kickOps, "black 1 then white 1/5/9/13")
        val openHat = live.steps.first { it.id == "live-05" }
        assertEquals(listOf(34, 18, 25, 32, 38), TutorPipeline.ops(openHat).filterIsInstance<TutorOp.Press>().map { it.id })

        val prod = load("x0x_production.json", TutorGoal.PRODUCTION)
        val prodText = prod.steps.map { it.title + " " + it.text }.joinToString("\n").lowercase()
        for (word in listOf("саунд-дизайн", "тембр", "бас", "аккорд", "аранжировка", "микс", "автоматизац")) {
            assertTrue(word in prodText, "PRODUCTION workflow must mention $word")
        }
        val prodOps = prod.steps.flatMap { TutorPipeline.ops(it) }
        val prodLabels = prodOps.filterIsInstance<TutorOp.Press>().map { it.label }.toSet()
        assertTrue("EDIT" in prodLabels && "ARP" in prodLabels && "SEQ" in prodLabels && "FX" in prodLabels && "SAVE" in prodLabels)
        assertTrue(prodOps.filterIsInstance<TutorOp.Turn>().any { it.label == "K1" && it.clicks == 3 }, "sound design turns a knob")
        assertTrue("prefix" !in prodText && "снейр" in prodText && "брейк" in prodText)

        val tour = load("x0x_tour.json", TutorGoal.OTHER)
        val tourText = tour.steps.joinToString("\n") { it.title + " " + it.text }.lowercase()
        assertTrue("обзор" in tour.title.lowercase() || "обзор" in tourText, "OTHER is a tour")
        assertTrue("PLAY" in tour.steps.flatMap { TutorPipeline.ops(it) }.filterIsInstance<TutorOp.Press>().map { it.label })
    }

    @Test fun courseJsonRoundTripsAndUsesTheFlatStepsSchema() {
        val course = load("x0x_live.json", TutorGoal.LIVE)
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = false; explicitNulls = false }
        val encoded = json.encodeToString(course)
        assertTrue("\"firmware\":\"X0X\"" in encoded, "schema has firmware")
        assertTrue("\"goal\":\"live\"" in encoded, "schema has goal")
        assertTrue("\"steps\":[" in encoded, "schema is a flat steps array")
        assertTrue("\"modules\"" !in encoded, "the canonical schema has no modules key")
        assertTrue("\"actions\":[" in encoded && "\"op\":\"" in encoded, "steps carry ordered actions")
        val decoded = json.decodeFromString<TutorCourse>(encoded)
        assertEquals(course, decoded, "TutorCourse is fully JSON-serializable")
        // The legacy modules view is derived from the steps and stays consistent.
        assertEquals(course.steps.size, course.modules.sumOf { it.steps.size })
    }

    @Test fun canonicalJsonAcceptsPressTurnNoteAndKeyOps() {
        val raw = """
        {
          "firmware":"X0X","goal":"other","title":"Schemas",
          "steps":[{
            "id":"op-1","title":"Все четыре op","text":"Нажми PLAY, крути K1, сыграй C4 и чёрную клавишу 1.",
            "targets":["PLAY","K1","KEY"],
            "actions":[
              {"op":"press","id":12,"label":"PLAY","holdMs":90,"gapMs":150},
              {"op":"turn","knob":4,"clicks":2,"label":"K1","gapMs":240},
              {"op":"note","note":"C4","holdMs":180,"gapMs":220},
              {"op":"key","id":15,"label":"BLACK 1","holdMs":70,"gapMs":200}
            ],
            "expect":"PLAY горит","autoCredit":true,"humanHint":"K1 — первая ручка K"
          }]
        }
        """.trimIndent()
        val parsed = Tutor.sanitize(Tutor.parse(raw), goal = "other")
        assertEquals("x0x", "x0x".lowercase())
        val step = parsed.steps.single()
        assertEquals("op-1", step.id)
        assertEquals(listOf("PLAY", "K1", "KEY"), step.targets)
        assertEquals("PLAY", step.highlight)
        assertEquals("K1 — первая ручка K", step.humanHint)
        assertTrue(step.autoCredit)
        assertEquals(
            listOf(
                TutorOp.Press(id = 12, label = "PLAY", holdMs = 90, gapMs = 150),
                TutorOp.Turn(encoder = 2, label = "K1", clicks = 2, gapMs = 240),
                TutorOp.Press(id = 21, label = "C4", holdMs = 180, gapMs = 220, note = "C4"),
                TutorOp.Press(id = 15, label = "BLACK 1", holdMs = 70, gapMs = 200, note = "F#3"),
            ),
            TutorPipeline.ops(step),
        )
    }

    @Test fun olderModulesLessonsStillParseIntoSteps() {
        val legacy = """
        {"title":"Old","firmware":"X0X","modules":[{"title":"M1","steps":[{"text":"Press play","highlight":"PLAY","demo":[{"key":"PLAY","down":true}]}]}]}
        """.trimIndent()
        val course = Tutor.sanitize(Tutor.parse(legacy))
        assertEquals(1, course.steps.size)
        assertEquals("M1", course.modules.single().title)
        assertEquals(TutorOp.Press(12, "PLAY"), TutorPipeline.ops(course.steps.single()).single())
    }
}