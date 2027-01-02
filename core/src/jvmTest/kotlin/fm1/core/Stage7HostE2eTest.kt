package fm1.core

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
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
 * Stage 7 (beta.14) end-to-end against the LOOM-8 AI v2 host firmware (`FM1B_COMPANION=1`,
 * `app/ai.c` build 3): the real `fm1_ai_assist` tool chain (plan -> card -> confirm -> running
 * live-assist service), a playing transport, the phrase actually staged by FEED PHRASE and
 * applied at a bar boundary by the firmware, then a soft STOP that leaves the track intact.
 * Disabled unless FM1_HOST_EMU points to the AI host binary; report: FM1_STAGE7_E2E_DIR or
 * build/stage7-e2e-run.
 */
class Stage7HostE2eTest {
    private fun binary(): File? =
        System.getenv("FM1_HOST_EMU")?.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.isFile }

    private fun outDir(): File =
        File(System.getenv("FM1_STAGE7_E2E_DIR")?.takeIf { it.isNotBlank() } ?: "build/stage7-e2e-run").apply { mkdirs() }

    private fun report(name: String, text: String) {
        File(outDir(), "report.txt").appendText("=== $name ===\n$text\n\n")
        println("STAGE7-E2E [$name] $text")
    }

    private fun obj(s: String) = Json.parseToJsonElement(s).jsonObject

    @Test
    fun liveAssistStagesFeedsAppliesAndStopsSafely() = runBlocking {
        val bin = binary() ?: return@runBlocking
        val dir = File(outDir(), "live-${System.currentTimeMillis()}").apply { mkdirs() }
        val dev = HostEmuAssistantDevice(bin, dir)
        try {
            val snap = dev.connect()
            assertTrue(snap.connected && snap.lcp, "host emulator connected: $snap")
            assertTrue(dev.play(), "transport started")
            val set = AssistantToolSet(dev, gated = true, maxOps = 400)

            // 1. plan without confirm: nothing touches the firmware
            val plan = obj(set.aiAssist.execute(Fm1AiAssistArgs(action = "start", trk = 0, model = "drumsedge", bars = 2, ahead = 2, confirm = false)))
            assertEquals(true, plan["plan"]!!.jsonPrimitive.boolean, plan.toString())
            val infoBefore = obj(set.aiTrackInfo.execute(Fm1AiTrackInfoArgs(trk = 0)))
            assertEquals(16, infoBefore["length"]!!.jsonPrimitive.int, "the plan wrote nothing: $infoBefore")

            // 2. confirm -> card -> the live-assist service runs on the real firmware
            val held = set.aiAssist.execute(Fm1AiAssistArgs(action = "start", trk = 0, model = "drumsedge", bars = 2, ahead = 2, confirm = true))
            assertTrue(held.contains("\"confirm_required\":true"), "start is gated behind the card: $held")
            val run = obj(set.confirmPending())
            report("confirm", run.toString())
            assertTrue(run["ok"]!!.jsonPrimitive.boolean, run.toString())
            val live0 = run["live_assist"]!!.jsonObject
            assertTrue(live0["on"]!!.jsonPrimitive.boolean, run.toString())
            assertEquals(0, live0["trk"]!!.jsonPrimitive.int, run.toString())
            assertEquals(2, live0["bars"]!!.jsonPrimitive.int, run.toString())
            report("start", live0.toString())

            // 3. wait for real bar boundaries: FEED PHRASE stages phrases, the firmware applies them
            var st: JsonObject = live0
            val deadline = System.currentTimeMillis() + 30_000
            while (System.currentTimeMillis() < deadline) {
                delay(500)
                val s = obj(set.aiAssist.execute(Fm1AiAssistArgs(action = "status")))
                st = s["live_assist"]!!.jsonObject
                if (st["applied"]!!.jsonPrimitive.int >= 1 && st["generated"]!!.jsonPrimitive.int >= 2) break
            }
            report("running", st.toString())
            assertTrue(st["on"]!!.jsonPrimitive.boolean, "assist still on: $st")
            assertTrue(st["generated"]!!.jsonPrimitive.int >= 2, "the model generated phrases: $st")
            assertTrue(st["applied"]!!.jsonPrimitive.int >= 1, "the firmware applied a phrase at a bar boundary: $st")
            assertTrue(st["queued"]!!.jsonPrimitive.int <= 2, "queue never exceeds the look-ahead: $st")
            assertFalse(st["lag"]!!.jsonPrimitive.boolean, "no lag while the model keeps up: $st")

            // 4. the firmware really has the phrase: the track is 2 bars now and the AI counter moved
            val info1 = obj(set.aiTrackInfo.execute(Fm1AiTrackInfoArgs(trk = 0)))
            assertTrue(info1["ok"]!!.jsonPrimitive.boolean, info1.toString())
            assertEquals(32, info1["length"]!!.jsonPrimitive.int, "applied 2-bar phrase: $info1")
            assertTrue(info1["phrases"]!!.jsonPrimitive.int >= 1, "AI phrase counter: $info1")
            report("track_after_apply", "length=${info1["length"]} phrases=${info1["phrases"]}")

            // 5. STOP is soft: the assist goes off, the last phrase stays in the track, no error reply
            val stop = obj(set.aiAssist.execute(Fm1AiAssistArgs(action = "stop")))
            assertTrue(stop["ok"]!!.jsonPrimitive.boolean, stop.toString())
            assertFalse(stop["live_assist"]!!.jsonObject["on"]!!.jsonPrimitive.boolean, stop.toString())
            val info2 = obj(set.aiTrackInfo.execute(Fm1AiTrackInfoArgs(trk = 0)))
            assertTrue(info2["length"]!!.jsonPrimitive.int >= 32, "the last phrase stays after STOP: $info2")
            val st2 = obj(set.aiAssist.execute(Fm1AiAssistArgs(action = "status")))
            val la2 = st2["live_assist"]!!.jsonObject
            assertFalse(la2["on"]!!.jsonPrimitive.boolean, "status is off after STOP: $st2")
            report("stop", "length=${info2["length"]} status=$st2")
        } finally {
            runCatching { dev.stop() }
            runCatching { dev.disconnect() }
            runCatching { dev.closeAndLog() }
        }
    }
}
