package fm1.core

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Stage 1 e2e against the real firmware code: [AssistantToolSet] (gated, with the bundled manuals)
 * driving the LOOM-8 host simulator (`loom_host_serve`, the firmware's own C sources compiled for
 * the host). Disabled unless FM1_HOST_EMU points to that binary; the report goes to
 * FM1_STAGE1_E2E_DIR (default build/stage1-e2e-run) as report.txt.
 *
 * Covers: manual outline/read/search + citation check, destructive LCP tool → «План → Подтвердить»
 * card → confirm → «Откатить» back to the snapshot, and the honest "FM-1 не найден" message.
 */
class Stage1HostE2eTest {
    private fun binary(): File? =
        System.getenv("FM1_HOST_EMU")?.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.isFile }

    private fun outDir(): File =
        File(System.getenv("FM1_STAGE1_E2E_DIR")?.takeIf { it.isNotBlank() } ?: "build/stage1-e2e-run").apply { mkdirs() }

    private fun report(name: String, text: String) {
        File(outDir(), "report.txt").appendText("=== $name ===\n$text\n\n")
        println("STAGE1-E2E [$name] $text")
    }

    private fun assets(): Map<String, String> =
        listOf("../app/src/main/assets/manuals", "app/src/main/assets/manuals").map(::File).first { it.isDirectory }
            .listFiles().orEmpty().filter { it.isFile && (it.name.endsWith(".md") || it.name == "index.json") }
            .associate { it.name to it.readText() }

    private fun library(): ManualLibrary = ManualLibrary(assets().filterKeys { it.endsWith(".md") }.values.map { ManualDoc.parse(it) })

    @Test
    fun manualToolsThenDestructiveConfirmAndRollbackOnRealFirmware() = runBlocking {
        val bin = binary() ?: return@runBlocking
        val dir = File(outDir(), "work-${System.currentTimeMillis()}").apply { mkdirs() }
        val dev = HostEmuAssistantDevice(bin, dir)
        val lib = library()
        val cache = ManualReadCache()
        try {
            val snap = dev.connect()
            assertTrue(snap.connected && snap.lcp, "host emulator connected over LCP: $snap")
            val set = AssistantToolSet(dev, manuals = lib, manualCache = cache, gated = true, maxOps = 300)

            // 1. Manual navigation (offline, bundled): outline → search → read → citation check.
            val outline = Json.parseToJsonElement(set.manualOutline.execute(Fm1ManualOutlineArgs("loom8"))).jsonObject
            assertTrue(outline["ok"]!!.jsonPrimitive.content.toBoolean())
            val search = Json.parseToJsonElement(set.manualSearch.execute(Fm1ManualSearchArgs("loom8", "tempo", 3))).jsonObject
            assertEquals("midi", search["hits"]!!.jsonArray.first().jsonObject["section_id"]!!.jsonPrimitive.content)
            val read = Json.parseToJsonElement(set.manualRead.execute(Fm1ManualReadArgs("loom8", "tempo", 0, 700))).jsonObject
            assertEquals("midi", read["section_id"]!!.jsonPrimitive.content)
            val text = read["text"]!!.jsonPrimitive.content
            val cite = read["citation"]!!.jsonPrimitive.content
            val quote = "KNOB 1"
            val answer = "Темп и длина паттерна: «$quote»… $cite"
            val citeOk = ManualCitations.check(answer, lib)
            val citeBad = ManualCitations.check("Рассказ «invented phrase, not in any manual» $cite", lib)
            assertTrue(citeOk.ok && citeOk.cited && citeBad.label == "no_basis")
            report("manual", "outline sections=${outline["sections"]!!.jsonArray.size}; search top=midi; read part 0 chars=${text.length} has_more=${read["has_more"]}; citation=`$cite` ok=${citeOk.ok}; fabricated -> ${citeBad.label}")

            // 2. Prepare a known state: scene 2, tempo 100, a pattern with steps on T1/P1.
            set.lcpSceneSelect.execute(Fm1LcpSceneSelectArgs(2, createIfEmpty = true))
            set.lcpTempo.execute(Fm1LcpTempoArgs(100.0))
            set.lcpDrumStepToggle.execute(Fm1LcpDrumStepToggleArgs(trk = 0, sound = 0, step = 0))
            set.lcpDrumStepToggle.execute(Fm1LcpDrumStepToggleArgs(trk = 0, sound = 0, step = 1))
            val before = dev.lcpState()
            val stepsBefore = set.lcpTrackSteps.execute(Fm1LcpTrackStepsArgs(trk = 0, page = 0))
            assertTrue(stepsBefore.contains('1') || stepsBefore.contains("1,"), "T1 has steps before clear: $stepsBefore")
            report("state-before", "scene=${before.scene?.active} tempo=${before.transport?.bpmX10} steps=${stepsBefore.take(120)}")

            // 3. Destructive call is held: card, targets, auto-snapshot; firmware state unchanged.
            val held = set.lcpPatternClear.execute(Fm1LcpPatternClearArgs(trk = 0, pat = 0))
            assertTrue(held.contains("\"confirm_required\":true"), "held: $held")
            val card = assertNotNull(set.pending, "pending card")
            assertTrue(card.targets.isNotEmpty() && card.snapshot != null)
            val stepsHeld = set.lcpTrackSteps.execute(Fm1LcpTrackStepsArgs(trk = 0, page = 0))
            assertEquals(stepsBefore.filter { !it.isWhitespace() }, stepsHeld.filter { !it.isWhitespace() }, "firmware not changed before confirm")
            report("held", "card=${card.tool} targets=${card.targets}; snapshot=${card.snapshot!!.summary()}")

            // 4. Confirm → firmware pattern is really cleared.
            val confirmed = set.confirmPending()
            assertTrue(confirmed.contains("pattern cleared") || confirmed.contains("PATTERN_CLEAR") || confirmed.contains("ок"), "confirmed: $confirmed")
            val stepsAfter = set.lcpTrackSteps.execute(Fm1LcpTrackStepsArgs(trk = 0, page = 0))
            assertTrue(stepsAfter.filter { !it.isWhitespace() } != stepsBefore.filter { !it.isWhitespace() }, "firmware pattern changed after confirm: $stepsAfter")
            report("confirmed", "result=${confirmed.take(200)}; steps=${stepsAfter.take(120)}")

            // 5. Rollback restores scene/tempo/pattern selection from the snapshot.
            val rolled = set.rollbackLast()
            assertTrue(rolled.contains("Откат выполнен"), "rollback: $rolled")
            val st = dev.lcpState()
            assertEquals(2, st.scene?.active, "scene restored")
            assertEquals(1000, st.transport?.bpmX10, "tempo restored")
            val stepsRestored = set.lcpTrackSteps.execute(Fm1LcpTrackStepsArgs(trk = 0, page = 0))
            // Honest limit of the snapshot: pattern STEP data is not rewritten by LCP rollback, and the
            // rollback result says so instead of pretending the pattern is back.
            assertTrue(rolled.contains("шаги паттернов"), "rollback states its limit: $rolled")
            assertEquals(stepsAfter.filter { !it.isWhitespace() }, stepsRestored.filter { !it.isWhitespace() }, "step data unchanged by rollback")
            report("rollback", "result=${rolled.replace('\n', ' ')}; steps=${stepsRestored.take(120)}")

            // 6. Device gone: honest «FM-1 не найден» instead of a fake "готово".
            dev.disconnect()
            val off = dev.snapshot()
            assertTrue(!off.connected)
            val msg = Reachability.check(off, Reachability.Need.LCP)
            assertNotNull(msg); assertTrue(msg.contains("FM-1 не найден"))
            val gen = set.lcpTempo.execute(Fm1LcpTempoArgs(120.0))
            report("offline", "check=`$msg`; tool after disconnect=«${gen.take(160)}»")
        } finally {
            runCatching { dev.disconnect() }
        }
    }
}