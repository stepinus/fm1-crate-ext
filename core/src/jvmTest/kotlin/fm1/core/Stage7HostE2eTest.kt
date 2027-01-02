package fm1.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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

    /**
     * Stage 8 (beta.15, experimental): the Perform-screen command set driven through the same pure
     * [PerformModel] the UI renders — ASSIST (plan -> confirm), STOP, ПАНИКА (soft STOP + CC 123/120
     * all notes off, the last valid phrase stays), FM-1 PLAY/STOP — against the real host firmware.
     */
    @Test
    fun performScreenCommandsWorkAgainstHostFirmware() = runBlocking {
        val bin = binary() ?: return@runBlocking
        val dir = File(outDir(), "perform-${System.currentTimeMillis()}").apply { mkdirs() }
        val dev = HostEmuAssistantDevice(bin, dir)
        try {
            val snap = dev.connect()
            assertTrue(snap.connected && snap.lcp, "host emulator connected: $snap")
            val set = AssistantToolSet(dev, gated = true, maxOps = 400)

            val idle = LiveAssistStatus()
            val tiles0 = PerformModel.tiles(idle, connected = true, loopSending = false, hasLoop = false, busy = false)
            val assist = tiles0.first { it.action == PerformAction.ASSIST }
            assertEquals("ASSIST ▶", assist.label)
            assertTrue(assist.enabled, "ASSIST is enabled while the assist is off")
            assertFalse(tiles0.first { it.action == PerformAction.STOP }.enabled, "STOP is off while the assist is off")
            assertEquals("Играть луп", tiles0.first { it.action == PerformAction.LOOP_TOGGLE }.label)

            // FM-1 PLAY tile → dev.play(), then ASSIST tile → plan → confirm (the card the screen shows).
            assertTrue(dev.play(), "FM-1 PLAY works")
            val plan = obj(set.aiAssist.execute(Fm1AiAssistArgs(action = "start", trk = 1, model = "drumsedge", bars = 2, ahead = 2, confirm = false)))
            assertTrue(plan["plan"]!!.jsonPrimitive.boolean, plan.toString())
            val held = set.aiAssist.execute(Fm1AiAssistArgs(action = "start", trk = 1, model = "drumsedge", bars = 2, ahead = 2, confirm = true))
            assertTrue(held.contains("\"confirm_required\":true"), "ASSIST stays behind the confirm card: $held")
            val run = obj(set.confirmPending())
            val live0 = run["live_assist"]!!.jsonObject
            assertTrue(run["ok"]!!.jsonPrimitive.boolean && live0["on"]!!.jsonPrimitive.boolean, run.toString())
            assertEquals(1, live0["trk"]!!.jsonPrimitive.int, "Perform selected T2 (trk 1): $run")
            report("perform_start", live0.toString())

            // Let the firmware apply a phrase so STOP leaves a valid phrase on the track.
            var st: JsonObject = live0
            val deadline = System.currentTimeMillis() + 30_000
            while (System.currentTimeMillis() < deadline) {
                delay(500)
                st = obj(set.aiAssist.execute(Fm1AiAssistArgs(action = "status")))["live_assist"]!!.jsonObject
                if (st["applied"]!!.jsonPrimitive.int >= 1) break
            }
            assertTrue(st["applied"]!!.jsonPrimitive.int >= 1, "phrase applied before the panic/stop: $st")
            val onTiles = PerformModel.tiles(LiveAssistStatus(on = true, trk = 1, staged = 1), connected = true, loopSending = false, hasLoop = false, busy = false)
            assertEquals("ASSIST ■", onTiles.first { it.action == PerformAction.ASSIST }.label)
            assertTrue(onTiles.first { it.action == PerformAction.STOP }.enabled)
            assertTrue(onTiles.first { it.action == PerformAction.PANIC }.enabled && onTiles.first { it.action == PerformAction.PANIC }.danger)

            // ПАНИКА: soft STOP of the assist + all notes off on all channels (same CCs as panicAll).
            val stopped = obj(set.aiAssist.execute(Fm1AiAssistArgs(action = "stop")))
            assertFalse(stopped["live_assist"]!!.jsonObject["on"]!!.jsonPrimitive.boolean, stopped.toString())
            var ccOk = 0
            for (ch in PerformModel.panicChannels()) for (cc in PerformModel.panicCcs()) {
                val r = dev.midiCc(ch, cc, 0)
                if (r.ok) ccOk++
            }
            assertEquals(32, ccOk, "CC 123/120 sent on 16 channels")
            val info = obj(set.aiTrackInfo.execute(Fm1AiTrackInfoArgs(trk = 1)))
            assertTrue(info["ok"]!!.jsonPrimitive.boolean, info.toString())
            assertTrue(info["length"]!!.jsonPrimitive.int >= 32, "last valid phrase stays after panic: $info")
            val statusAfter = obj(set.aiAssist.execute(Fm1AiAssistArgs(action = "status")))["live_assist"]!!.jsonObject
            assertFalse(statusAfter["on"]!!.jsonPrimitive.boolean, statusAfter.toString())
            assertTrue(PerformModel.segments(statusAfterToVisual(trk = 1, on = false)).all { it == PerformSegment.EMPTY }, "segments go empty after stop")

            // FM-1 STOP tile → dev.stop(); the transport stops, nothing hangs.
            assertTrue(dev.stop(), "FM-1 STOP works")
            report("perform_panic", "cc=$ccOk length=${info["length"]} status=$statusAfter")
        } finally {
            runCatching { dev.stop() }
            runCatching { dev.disconnect() }
            runCatching { dev.closeAndLog() }
        }
    }

    private fun statusAfterToVisual(trk: Int, on: Boolean) = LiveAssistStatus(on = on, trk = trk)

    /**
     * Stage 9 (beta.16, experimental): save a scene (8-slot JSON), reopen the store (restart),
     * change the state, apply the saved scene while the assist is on — plan → confirm → soft STOP
     * → new parameters → restart — and check the device/status really got the scene's parameters
     * (track, bars, buffer ahead, policy, model) and the applied phrase.
     */
    @Test
    fun sceneSaveChangeApplyStopRestartAgainstHostFirmware() = runBlocking {
        val bin = binary() ?: return@runBlocking
        val dir = File(outDir(), "scene-${System.currentTimeMillis()}").apply { mkdirs() }
        val dev = HostEmuAssistantDevice(bin, dir)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val svc = LiveAssistService(dev, DefaultLiveAssistGenerator(), scope)
        try {
            val snap = dev.connect()
            assertTrue(snap.connected && snap.lcp, "host emulator connected: $snap")
            assertTrue(dev.play(), "transport started")
            val set = AssistantToolSet(dev, gated = true, maxOps = 400)

            // 1. Save scene «Сет A» into slot 2 of the JSON store.
            val storeFile = File(dir, "assistant/performance-scenes.json")
            val store = PerformanceSceneStore(storeFile)
            val sceneA = PerformanceScene(
                name = "Сет A", trk = 2, modelId = MidiLoopModels.DRUMS_EDGE, bars = 4, ahead = 3,
                policy = "queue", style = "funk", bpm = 96, heat = 1.2, fill = true, seed = 42L,
                mode = LoopMode.VARIATION.id, prompt = "", loopId = "loop-a", libraryRef = "loop-a-name",
            )
            store.put(1, sceneA)
            // 2. Restart: a new store instance reads the same file.
            val reopened = PerformanceSceneStore(storeFile).load()
            assertEquals(sceneA, reopened[1], "scene survives a restart: ${reopened[1]}")
            val cfgA = reopened[1]!!.toConfig()!!
            val planOff = SceneApplyModel.plan(1, reopened[1], assistOn = false)
            assertTrue(planOff.valid && !planOff.requiresConfirm, "assist off: apply is one step: $planOff")

            // 3. Apply scene A: start the assist with its config on the real firmware.
            val startA = svc.start(cfgA)
            assertTrue(startA.ok && startA.status.on, "assist started with scene A: $startA")
            assertEquals(2, startA.status.trk, "scene track T3: ${startA.status}")
            assertEquals(4, startA.status.bars, "scene bars: ${startA.status}")
            assertEquals(3, startA.status.ahead, "scene buffer ahead: ${startA.status}")
            assertEquals(AiProtocol.POLICY_QUEUE, startA.status.policy, "scene policy QUEUE: ${startA.status}")
            assertEquals(MidiLoopModels.DRUMS_EDGE, startA.status.modelId, "scene model: ${startA.status}")
            var stA = startA.status
            val deadlineA = System.currentTimeMillis() + 30_000
            while (System.currentTimeMillis() < deadlineA) {
                delay(400)
                stA = svc.status
                if (stA.applied >= 1 && stA.generated >= 1) break
            }
            assertTrue(stA.applied >= 1, "scene A phrase was applied on the firmware: $stA")
            val infoA = obj(set.aiTrackInfo.execute(Fm1AiTrackInfoArgs(trk = 2)))
            assertTrue(infoA["ok"]!!.jsonPrimitive.boolean, infoA.toString())
            assertTrue(infoA["phrases"]!!.jsonPrimitive.int >= 1, "AI phrase counter on T3: $infoA")
            assertTrue(infoA["length"]!!.jsonPrimitive.int > 16, "scene A phrase is really in the track: $infoA")
            report("scene_a", "status=$stA info=$infoA")

            // 4. User changes the state and saves another scene «Сет B» into slot 3.
            val sceneB = PerformanceScene(
                name = "Сет B", trk = 1, modelId = MidiLoopModels.DRUMS_EDGE, bars = 2, ahead = 2,
                policy = "replace", style = "rock", bpm = 130, heat = 0.8, fill = false, seed = 7L,
                mode = LoopMode.CONTINUATION.id, prompt = "",
            )
            store.put(2, sceneB)
            val reloadedB = PerformanceSceneStore(storeFile).load()[2]!!
            assertEquals(sceneB, reloadedB)

            // 5. Apply scene B while the assist is on: plan → confirm → soft STOP → params → restart.
            val planOn = SceneApplyModel.plan(2, reloadedB, assistOn = stA.on, connected = true)
            assertTrue(planOn.valid, "$planOn")
            assertTrue(planOn.requiresConfirm, "assist on: explicit confirmation is required")
            assertEquals(
                listOf(SceneApplyModel.STEP_ASSIST_STOP, SceneApplyModel.STEP_APPLY_PARAMS, SceneApplyModel.STEP_ASSIST_RESTART),
                planOn.steps,
            )
            assertTrue(planOn.willRestartAssist)
            // confirm → soft STOP (the FM-1 keeps the last valid phrase)
            val softStop = svc.stop()
            assertTrue(softStop.ok, "soft STOP: $softStop")
            assertFalse(svc.status.on, "assist is off after the soft STOP")
            val infoAfterStop = obj(set.aiTrackInfo.execute(Fm1AiTrackInfoArgs(trk = 2)))
            assertTrue(infoAfterStop["length"]!!.jsonPrimitive.int >= infoA["length"]!!.jsonPrimitive.int, "last valid phrase stays on T3: $infoAfterStop")
            // new parameters from scene B → restart the assist with scene B's config
            val cfgB = reloadedB.toConfig()!!
            assertEquals(1, cfgB.trk); assertEquals(2, cfgB.bars); assertEquals(2, cfgB.ahead)
            assertEquals(AiProtocol.POLICY_REPLACE, cfgB.policy); assertEquals(130, cfgB.bpm)
            assertEquals("rock", cfgB.style); assertEquals(7L, cfgB.seed)
            assertEquals(LoopMode.CONTINUATION, cfgB.mode)
            val startB = svc.start(cfgB)
            assertTrue(startB.ok && startB.status.on, "assist restarted with scene B: $startB")
            assertEquals(1, startB.status.trk, "scene B track T2: ${startB.status}")
            assertEquals(2, startB.status.bars, "scene B bars: ${startB.status}")
            assertEquals(2, startB.status.ahead, "scene B buffer ahead: ${startB.status}")
            assertEquals(AiProtocol.POLICY_REPLACE, startB.status.policy, "scene B policy REPLACE: ${startB.status}")
            assertEquals(MidiLoopModels.DRUMS_EDGE, startB.status.modelId, "scene B model: ${startB.status}")
            var stB = startB.status
            val deadlineB = System.currentTimeMillis() + 30_000
            while (System.currentTimeMillis() < deadlineB) {
                delay(400)
                stB = svc.status
                if (stB.applied >= 1) break
            }
            assertTrue(stB.applied >= 1, "scene B phrase applied on the firmware: $stB")
            val infoB = obj(set.aiTrackInfo.execute(Fm1AiTrackInfoArgs(trk = 1)))
            assertTrue(infoB["ok"]!!.jsonPrimitive.boolean, infoB.toString())
            assertTrue(infoB["phrases"]!!.jsonPrimitive.int >= 1, "AI phrase counter on T2: $infoB")
            assertTrue(infoB["length"]!!.jsonPrimitive.int >= 32, "scene B 2-bar phrase on T2: $infoB")
            report("scene_b", "status=$stB info=$infoB")

            // 6. Safe STOP at the end leaves the last phrase.
            val end = svc.stop()
            assertTrue(end.ok && !svc.status.on, "final soft STOP: $end")
            val infoEnd = obj(set.aiTrackInfo.execute(Fm1AiTrackInfoArgs(trk = 1)))
            assertTrue(infoEnd["length"]!!.jsonPrimitive.int >= 32, "last phrase stays after stop: $infoEnd")
        } finally {
            runCatching { svc.stop() }
            runCatching { scope.cancel() }
            runCatching { dev.stop() }
            runCatching { dev.disconnect() }
            runCatching { dev.closeAndLog() }
        }
    }
}
