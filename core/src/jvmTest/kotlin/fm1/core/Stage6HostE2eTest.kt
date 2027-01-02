package fm1.core

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Stage 6 (beta.13) end-to-end against the LOOM-8 AI fork compiled for the host (`FM1B_COMPANION=1`,
 * app/ai.c): GET PHRASE -> continuation (plan, card) -> confirm -> APPEND PHRASE -> TRACK INFO ->
 * GET PHRASE again -> A/B diff -> library pair -> UNDO. Disabled unless FM1_HOST_EMU points to the AI
 * host binary (loom_host_serve built with companion). Report: FM1_STAGE6_E2E_DIR or build/stage6-e2e-run.
 */
class Stage6HostE2eTest {
    private fun binary(): File? =
        System.getenv("FM1_HOST_EMU")?.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.isFile }

    private fun outDir(): File =
        File(System.getenv("FM1_STAGE6_E2E_DIR")?.takeIf { it.isNotBlank() } ?: "build/stage6-e2e-run").apply { mkdirs() }

    private fun report(name: String, text: String) {
        File(outDir(), "report.txt").appendText("=== $name ===\n$text\n\n")
        println("STAGE6-E2E [$name] $text")
    }

    private fun obj(s: String) = Json.parseToJsonElement(s).jsonObject

    @Test
    fun getPhraseContinuationConfirmAppendDiffAndUndoOnFirmware() = runBlocking {
        val bin = binary() ?: return@runBlocking
        val dir = File(outDir(), "work-${System.currentTimeMillis()}").apply { mkdirs() }
        val lib = MidiLoopLibrary(File(dir, "loops"))
        val dev = HostEmuAssistantDevice(bin, dir)
        try {
            val snap = dev.connect()
            assertTrue(snap.connected && snap.lcp, "host emulator connected: $snap")
            val set = AssistantToolSet(dev, gated = true, maxOps = 400, loopLibrary = lib)

            // 1. CAPS: build 3 with the live-assist bits (ops 0x3FF, v1 bits kept).
            val info0 = obj(set.aiTrackInfo.execute(Fm1AiTrackInfoArgs(trk = 0)))
            assertTrue(info0["ok"]!!.jsonPrimitive.boolean, info0.toString())
            val caps = info0["caps"]!!.jsonObject
            assertEquals(3, caps["build"]!!.jsonPrimitive.int, info0.toString())
            assertEquals(0x3FF, caps["ops"]!!.jsonPrimitive.int, info0.toString())
            assertEquals(16, info0["length"]!!.jsonPrimitive.int)
            report("caps", "build=${caps["build"]}, ops=${caps["ops"]}, length=${info0["length"]}, phrases=${info0["phrases"]}")

            // 2. GET PHRASE is a plain READ: empty fresh track, correct header (len 16, tempo, drum).
            val p0 = obj(set.aiGetPhrase.execute(Fm1AiGetPhraseArgs(trk = 0)))
            assertTrue(p0["ok"]!!.jsonPrimitive.boolean, p0.toString())
            assertEquals("device", p0["source"]!!.jsonPrimitive.content, p0.toString())
            assertFalse(p0["fallback"]!!.jsonPrimitive.boolean)
            assertEquals(16, p0["length"]!!.jsonPrimitive.int, p0.toString())
            assertTrue(p0["drums"]!!.jsonPrimitive.boolean, p0.toString())
            assertTrue(p0["bpm"]!!.jsonPrimitive.int in 1..255, p0.toString())
            report("get_phrase_empty", "source=device len=${p0["length"]} notes=${p0["notes"]} bpm=${p0["bpm"]} key=${p0["key"]}/${p0["scale"]}")

            // Put a 2-bar Drums Edge phrase into the track through the beta.12 path (APPEND + card).
            val held1 = set.aiAppend.execute(Fm1AiAppendArgs(trk = 0, model = "drumsedge", bars = 2, bpm = 124, style = "rock", seed = 11, confirm = true))
            assertTrue(held1.contains("\"confirm_required\":true"), "beta.12 append held: $held1")
            val c1 = obj(set.confirmPending())
            assertTrue(c1["ok"]!!.jsonPrimitive.boolean, c1.toString())
            assertEquals(48, c1["new_length"]!!.jsonPrimitive.int, c1.toString())
            val p1 = obj(set.aiGetPhrase.execute(Fm1AiGetPhraseArgs(trk = 0)))
            assertTrue(p1["ok"]!!.jsonPrimitive.boolean, p1.toString())
            assertEquals(48, p1["length"]!!.jsonPrimitive.int, p1.toString())
            val notes1 = p1["notes"]!!.jsonPrimitive.int
            assertTrue(notes1 > 0, "GET PHRASE sees the appended notes: $p1")
            assertEquals(3, p1["bars"]!!.jsonPrimitive.int, p1.toString())
            report("get_phrase_after_append", "len=${p1["length"]} bars=${p1["bars"]} notes=$notes1 events=${p1["events"]!!.jsonArray.size} bpm=${p1["bpm"]}")

            // 3. Continuation plan (confirm=false, nothing written) from the device phrase.
            val planOut = set.aiDevelop.execute(
                Fm1AiDevelopArgs(trk = 0, mode = "continuation", model = MidiLoopModels.DRUMS_EDGE, bars = 2, seed = 12, confirm = false),
            )
            val plan = obj(planOut)
            assertTrue(plan["ok"]!!.jsonPrimitive.boolean, planOut)
            assertTrue(plan["plan"]!!.jsonPrimitive.boolean, planOut)
            assertEquals(48, plan["old_length"]!!.jsonPrimitive.int, planOut)
            assertEquals(80, plan["new_length"]!!.jsonPrimitive.int, planOut)
            assertEquals(48, plan["diff"]!!.jsonObject["source_length"]!!.jsonPrimitive.int, planOut)
            assertEquals(80, plan["diff"]!!.jsonObject["new_length"]!!.jsonPrimitive.int, planOut)
            assertTrue(plan["diff"]!!.jsonObject["added"]!!.jsonPrimitive.int > 0, planOut)
            val pairId = plan["ab"]!!.jsonObject["pair_id"]!!.jsonPrimitive.content
            assertEquals(1, lib.pairs().size, "source + result saved as a library pair")
            val infoHeld = obj(set.aiTrackInfo.execute(Fm1AiTrackInfoArgs(trk = 0)))
            assertEquals(48, infoHeld["length"]!!.jsonPrimitive.int, "plan wrote nothing to the firmware")
            report("plan", "pair=$pairId old=${plan["old_length"]}→new=${plan["new_length"]} diff=${plan["diff"]}")

            // 4. Confirm -> APPEND PHRASE on the firmware (held behind the card first).
            val held2 = set.aiDevelop.execute(
                Fm1AiDevelopArgs(trk = 0, mode = "continuation", model = MidiLoopModels.DRUMS_EDGE, bars = 2, seed = 12, confirm = true),
            )
            assertTrue(held2.contains("\"confirm_required\":true"), "develop confirm is gated: $held2")
            assertTrue(set.pending != null, "plan card created for fm1_ai_develop")
            val run = obj(set.confirmPending())
            assertTrue(run["ok"]!!.jsonPrimitive.boolean, run.toString())
            assertEquals("device", run["written"]!!.jsonPrimitive.content, run.toString())
            assertEquals(80, run["new_length"]!!.jsonPrimitive.int, run.toString())
            assertEquals(80, run["diff"]!!.jsonObject["new_length"]!!.jsonPrimitive.int, run.toString())
            report("append", "written=${run["written"]} new_length=${run["new_length"]} events=${run["events"]} chunks=${run["chunks"]} phrases=${run["phrases"]}")

            // 5. TRACK INFO + GET PHRASE confirm the new bars are really in the track.
            val info1 = obj(set.aiTrackInfo.execute(Fm1AiTrackInfoArgs(trk = 0)))
            assertEquals(80, info1["length"]!!.jsonPrimitive.int, info1.toString())
            val p2 = obj(set.aiGetPhrase.execute(Fm1AiGetPhraseArgs(trk = 0)))
            assertTrue(p2["ok"]!!.jsonPrimitive.boolean, p2.toString())
            assertEquals(80, p2["length"]!!.jsonPrimitive.int, p2.toString())
            assertTrue(p2["notes"]!!.jsonPrimitive.int > notes1, "GB PHRASE shows the continuation bars: $p2")
            report("readback", "len=${p2["length"]} notes=${p2["notes"]} phrases=${info1["phrases"]}")

            // 6. «Покажи, что изменилось»: the saved pair rebuilds the same diff.
            val d = obj(set.aiAbDiff.execute(Fm1AiAbDiffArgs(pairId = pairId)))
            assertTrue(d["ok"]!!.jsonPrimitive.boolean, d.toString())
            assertEquals(48, d["diff"]!!.jsonObject["source_length"]!!.jsonPrimitive.int, d.toString())
            assertEquals(80, d["diff"]!!.jsonObject["new_length"]!!.jsonPrimitive.int, d.toString())
            assertEquals("continuation", d["diff"]!!.jsonObject["mode"]!!.jsonPrimitive.content, d.toString())
            report("ab_diff", d["diff"].toString())

            // 7. UNDO LAST removes the continuation bars; length back to 48.
            val undo = obj(set.aiUndo.execute(Fm1AiUndoArgs()))
            assertTrue(undo["ok"]!!.jsonPrimitive.boolean, undo.toString())
            val info2 = obj(set.aiTrackInfo.execute(Fm1AiTrackInfoArgs(trk = 0)))
            assertEquals(48, info2["length"]!!.jsonPrimitive.int, info2.toString())
            report("undo", undo.toString())
        } finally {
            runCatching { dev.disconnect() }
            runCatching { dev.closeAndLog() }
        }
    }
}
