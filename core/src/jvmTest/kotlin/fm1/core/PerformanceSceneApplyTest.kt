package fm1.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Stage 9 (beta.16, experimental): safe scene switching — plan → confirm → soft STOP → new
 * parameters → restart. Pure rules, no device and no Android: the app executes exactly these
 * steps, and while the assist is on nothing is clicked without explicit confirmation.
 */
class PerformanceSceneApplyTest {

    private fun scene(trk: Int = 1, model: String = MidiLoopModels.DRUMS_EDGE, bars: Int = 2, ahead: Int = 2) =
        PerformanceScene(
            name = "Сет B", trk = trk, modelId = model, bars = bars, ahead = ahead,
            policy = "queue", style = "funk", bpm = 96, heat = 1.2, fill = true, seed = 9L,
            mode = LoopMode.VARIATION.id, prompt = "bassline",
        )

    @Test fun applyWhenAssistIsOffIsOneStepWithoutConfirm() {
        val p = SceneApplyModel.plan(slot = 2, scene = scene(), assistOn = false)
        assertTrue(p.valid)
        assertFalse(p.requiresConfirm, "assist off: no destructive step, no confirm card")
        assertEquals(listOf(SceneApplyModel.STEP_APPLY_PARAMS), p.steps)
        assertFalse(p.wasAssistOn)
        assertFalse(p.willRestartAssist)
        assertTrue(p.summary.contains("Сет B"), p.summary)
    }

    @Test fun applyWhileAssistIsOnRequiresConfirmAndRestartsWithNewParameters() {
        val p = SceneApplyModel.plan(slot = 0, scene = scene(), assistOn = true, connected = true)
        assertTrue(p.valid)
        assertTrue(p.requiresConfirm, "active assist: plan must be confirmed")
        assertEquals(
            listOf(SceneApplyModel.STEP_ASSIST_STOP, SceneApplyModel.STEP_APPLY_PARAMS, SceneApplyModel.STEP_ASSIST_RESTART),
            p.steps,
        )
        assertTrue(p.wasAssistOn)
        assertTrue(p.willRestartAssist)
        assertTrue(p.summary.contains("STOP") && p.summary.contains("повторный старт"), p.summary)
        assertNull(p.notice)
    }

    @Test fun applyWhileAssistIsOnButDisconnectedStopsAndSaysItCannotRestart() {
        val p = SceneApplyModel.plan(slot = 0, scene = scene(), assistOn = true, connected = false)
        assertTrue(p.valid)
        assertTrue(p.requiresConfirm)
        assertEquals(listOf(SceneApplyModel.STEP_ASSIST_STOP, SceneApplyModel.STEP_APPLY_PARAMS), p.steps)
        assertFalse(p.willRestartAssist)
        assertNotNull(p.notice)
        assertTrue(p.notice!!.contains("не подключён"), p.notice)
    }

    @Test fun emptySlotIsRefusedWithClearMessage() {
        val p = SceneApplyModel.plan(slot = 5, scene = null, assistOn = false)
        assertFalse(p.valid)
        assertNotNull(p.error)
        assertTrue(p.error!!.contains("слот 6"), p.error)
        assertTrue(p.steps.isEmpty())
    }

    @Test fun invalidSceneAndUnreadyModelAreRefusedNoSubstitution() {
        val unknown = scene().copy(modelId = "midi-gpt-9000")
        val p1 = SceneApplyModel.plan(slot = 0, scene = unknown, assistOn = false)
        assertFalse(p1.valid)
        assertTrue(p1.error!!.contains("неизвестная модель"), p1.error)
        assertTrue(p1.steps.isEmpty())
        val notReady = SceneApplyModel.plan(slot = 0, scene = scene(model = MidiLoopModels.MIDIMUS_V2), assistOn = true, modelReady = false)
        assertFalse(notReady.valid)
        assertTrue(notReady.error!!.contains("MidiMus-GPT v2 не скачана"), notReady.error)
        assertFalse(notReady.requiresConfirm)
        val busy = SceneApplyModel.plan(slot = 0, scene = scene(), assistOn = true, busy = true)
        assertFalse(busy.valid)
        assertTrue(busy.error!!.contains("занят"), busy.error)
    }

    @Test fun sceneConfigIsWhatTheRestartedAssistUses() {
        val s = scene()
        val cfg = assertNotNull(s.toConfig())
        assertEquals(1, cfg.trk)
        assertEquals(MidiLoopModels.DRUMS_EDGE, cfg.modelId)
        assertEquals(LoopMode.VARIATION, cfg.mode)
        assertEquals(2, cfg.bars)
        assertEquals(AiProtocol.POLICY_QUEUE, cfg.policy)
        assertEquals(2, cfg.ahead)
        assertEquals(96, cfg.bpm)
        assertEquals("funk", cfg.style)
        assertEquals(1.2, cfg.heat)
        assertTrue(cfg.fill)
        assertEquals(9L, cfg.seed)
        assertEquals("bassline", cfg.prompt)
        assertEquals(4, cfg.bufferBars)
    }
}