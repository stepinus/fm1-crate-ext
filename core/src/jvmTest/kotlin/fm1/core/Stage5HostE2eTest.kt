package fm1.core

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Stage 5 (beta.12) end-to-end against the LOOM-8 AI fork compiled for the host (`FM1B_COMPANION=1`,
 * app/ai.c): CAPS -> chunked APPEND PHRASE -> TRACK INFO -> UNDO LAST -> append + save + reload.
 * Disabled unless FM1_HOST_EMU points to the AI host binary (loom_host_serve built with companion).
 * Report: FM1_STAGE5_E2E_DIR (default build/stage5-e2e-run) as report.txt.
 */
class Stage5HostE2eTest {
    private fun binary(): File? =
        System.getenv("FM1_HOST_EMU")?.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.isFile }

    private fun outDir(): File =
        File(System.getenv("FM1_STAGE5_E2E_DIR")?.takeIf { it.isNotBlank() } ?: "build/stage5-e2e-run").apply { mkdirs() }

    private fun report(name: String, text: String) {
        File(outDir(), "report.txt").appendText("=== $name ===\n$text\n\n")
        println("STAGE5-E2E [$name] $text")
    }

    private fun obj(s: String) = Json.parseToJsonElement(s).jsonObject

    @Test
    fun capsAppendTrackInfoUndoAndSaveReloadOnFirmware() = runBlocking {
        val bin = binary() ?: return@runBlocking
        val dir = File(outDir(), "work-${System.currentTimeMillis()}").apply { mkdirs() }
        val dev = HostEmuAssistantDevice(bin, dir)
        try {
            val snap = dev.connect()
            assertTrue(snap.connected && snap.lcp, "host emulator connected over LCP: $snap")
            val set = AssistantToolSet(dev, gated = true, maxOps = 300)

            // 1. CAPS + TRACK INFO (READ, never gated).
            val info0 = set.aiTrackInfo.execute(Fm1AiTrackInfoArgs(trk = 0))
            val i0 = obj(info0)
            assertTrue(i0["ok"]!!.jsonPrimitive.boolean, info0)
            assertEquals(1, i0["caps"]!!.jsonObject["ai_version"]!!.jsonPrimitive.int, info0)
            assertEquals(2, i0["caps"]!!.jsonObject["build"]!!.jsonPrimitive.int, info0)
            assertEquals("AI v1 / build 2 (LOOM-8 0.47)", i0["caps"]!!.jsonObject["label"]!!.jsonPrimitive.content)
            val len0 = i0["length"]!!.jsonPrimitive.int
            assertEquals(16, len0, "a fresh drum track is 16 steps: $info0")
            report("info0", "caps=${i0["caps"]}; trk=0 pat=${i0["pat"]} length=$len0 phrases=${i0["phrases"]}")

            // 2. APPEND PHRASE (Drums Edge 2 bars = 32 steps) is held by the safety card first.
            val plan = set.aiAppend.execute(Fm1AiAppendArgs(trk = 0, model = "drumsedge", bars = 2, bpm = 120, style = "rock", seed = 11, confirm = true))
            assertTrue(plan.contains("\"confirm_required\":true"), "held by the card: $plan")
            val card = set.pending
            assertTrue(card != null && card.targets.isNotEmpty() && card.snapshot != null, "card targets/snapshot: $card")
            val infoHeld = obj(set.aiTrackInfo.execute(Fm1AiTrackInfoArgs(trk = 0)))
            assertEquals(len0, infoHeld["length"]!!.jsonPrimitive.int, "firmware unchanged before confirm")
            report("held", "targets=${card!!.targets}; length still $len0")

            // 3. Confirm -> real APPEND PHRASE (possibly several chunks) on the firmware.
            val confirmed = set.confirmPending()
            val cj = runCatching { obj(confirmed) }.getOrNull()
            assertTrue(cj != null && cj["ok"]!!.jsonPrimitive.boolean, "confirmed: $confirmed")
            val len1 = cj!!["new_length"]!!.jsonPrimitive.int
            assertEquals(len0 + 32, len1, confirmed)
            val chunks = cj["chunks"]?.jsonPrimitive?.int ?: 0
            assertTrue(chunks >= 1, "chunks reported: $confirmed")
            report("append", "confirmed=$confirmed")

            // 4. TRACK INFO reads the real pattern: length/phrases changed.
            val info1 = obj(set.aiTrackInfo.execute(Fm1AiTrackInfoArgs(trk = 0)))
            assertTrue(info1["ok"]!!.jsonPrimitive.boolean, info1.toString())
            assertEquals(len1, info1["length"]!!.jsonPrimitive.int, "firmware pattern grew: $info1")
            assertEquals(1, info1["phrases"]!!.jsonPrimitive.int, "one AI phrase recorded: $info1")
            report("info1", "length=${info1["length"]} phrases=${info1["phrases"]}")

            // 5. UNDO LAST restores the previous length and clears the phrase.
            val undo = set.aiUndo.execute(Fm1AiUndoArgs())
            val uj = obj(undo)
            assertTrue(uj["ok"]!!.jsonPrimitive.boolean, undo)
            assertEquals(len0, uj["old_length"]!!.jsonPrimitive.int, undo)
            val info2 = obj(set.aiTrackInfo.execute(Fm1AiTrackInfoArgs(trk = 0)))
            assertEquals(len0, info2["length"]!!.jsonPrimitive.int, "undo restored the length: $info2")
            assertEquals(0, info2["phrases"]!!.jsonPrimitive.int, "undo cleared the phrase counter: $info2")
            report("undo", "undo=$undo; info length=${info2["length"]} phrases=${info2["phrases"]}")

            // 6. Append again, save the project to slot 1, start a new one, load slot 1 back:
            //    the phrase must survive the project round-trip (`.loom8`/store keeps pattern data).
            val plan2 = set.aiAppend.execute(Fm1AiAppendArgs(trk = 0, model = "drumsedge", bars = 2, bpm = 120, style = "funk", seed = 5, confirm = true))
            assertTrue(plan2.contains("\"confirm_required\":true"), plan2)
            val confirmed2 = set.confirmPending()
            assertTrue(confirmed2.contains("\"ok\":true"), confirmed2)
            dev.hostCommand("projsave 1")
            dev.hostCommand("projnew")
            dev.hostCommand("projpick 1")
            val info3 = obj(set.aiTrackInfo.execute(Fm1AiTrackInfoArgs(trk = 0)))
            assertTrue(info3["ok"]!!.jsonPrimitive.boolean, info3.toString())
            assertEquals(len0 + 32, info3["length"]!!.jsonPrimitive.int, "phrase survived save/new/load: $info3")
            assertEquals(1, info3["phrases"]!!.jsonPrimitive.int, "phrase counter survived too: $info3")
            report("persist", "after projsave/projnew/projpick: length=${info3["length"]} phrases=${info3["phrases"]}")

            // 7. UNDO with an empty stack answers NOTFOUND (not a fake success).
            val undoSecond = obj(set.aiUndo.execute(Fm1AiUndoArgs()))
            assertTrue(undoSecond["ok"]!!.jsonPrimitive.boolean, undoSecond.toString())
            val freshSet = AssistantToolSet(dev, gated = true, maxOps = 300)
            val undoEmpty = obj(freshSet.aiUndo.execute(Fm1AiUndoArgs()))
            assertFalse(undoEmpty["ok"]!!.jsonPrimitive.boolean, undoEmpty.toString())
            report("undo-empty", undoEmpty.toString())

            dev.disconnect()
            val off = obj(set.aiTrackInfo.execute(Fm1AiTrackInfoArgs()))
            assertFalse(off["ok"]!!.jsonPrimitive.boolean, off.toString())
            assertTrue(off["fallback"]!!.jsonPrimitive.boolean, off.toString())
            report("offline", off.toString())
        } finally {
            runCatching { dev.disconnect() }
        }
    }
}
