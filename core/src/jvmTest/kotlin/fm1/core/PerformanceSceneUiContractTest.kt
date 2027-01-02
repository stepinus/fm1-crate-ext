package fm1.core

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Stage 9 (beta.16, experimental) source-level contract: on the Perform screen there is quick
 * access to the 8 scene slots with large tiles (≥48 dp), name + short summary, active/modified
 * marker, Save / Apply / Delete / Export / Import; the Live-assist panel in My FM1 has the same
 * scene controls; applying while the assist is on goes through a plan and an explicit confirm
 * (soft STOP → new parameters → restart); the store lives in filesDir and SAF is used for JSON
 * export/import; haptics/keep-screen-on/landscape are not broken; no automatic model selection.
 */
class PerformanceSceneUiContractTest {
    private val appDir = File("../app/src/main/kotlin/com/toonvank/crate")
    private fun source(name: String): String {
        val f = File(appDir, name)
        assertTrue(f.isFile, "expected app source ${f.path}")
        return f.readText()
    }

    @Test fun performScreenHasEightSceneTilesAndAllActions() {
        val screen = source("PerformScreen.kt")
        assertTrue(screen.contains("PerformScenesPanel("), "the Perform screen renders the scenes panel")
        assertTrue(screen.contains("PerformanceScenes.MAX_SLOTS"), "8 slots come from the core model")
        assertTrue(screen.contains("(0 until PerformanceScenes.MAX_SLOTS).chunked(2)"), "8 slots are shown as a 2-column grid")
        assertTrue(screen.contains("heightIn(min = 60.dp)"), "scene tiles are large touch targets (≥48 dp)")
        assertTrue(screen.contains("heightIn(min = 48.dp)"), "scene buttons are at least 48 dp tall")
        assertTrue(screen.contains("scene?.displayName(i)"), "tile shows the scene name")
        assertTrue(screen.contains("scene?.summary()"), "tile shows a short summary")
        assertTrue(screen.contains("\"активна\"") && screen.contains("\"изменена\""), "active/modified scene is shown")
        assertTrue(screen.contains("PerformanceScenes.matches(scene, current)"), "modified detection uses the pure model")
        assertTrue(screen.contains("Сохранить в слот…"), "save button exists")
        assertTrue(screen.contains("\"Применить\""), "apply button exists")
        assertTrue(screen.contains("\"Удалить\""), "delete button exists")
        assertTrue(screen.contains("\"Экспорт\"") && screen.contains("\"Импорт\""), "export/import buttons exist")
        assertTrue(screen.contains("vm.assistant.savePerformanceScene(slot, sceneName)"), "save is wired to the store")
        assertTrue(screen.contains("vm.assistant.requestApplyPerformanceScene(slot)"), "apply goes through the safe plan")
        assertTrue(screen.contains("vm.assistant.confirmApplyPerformanceScene()"), "explicit confirm exists")
        assertTrue(screen.contains("vm.assistant.cancelApplyPerformanceScene()"), "cancel exists")
        assertTrue(screen.contains("vm.assistant.deletePerformanceScene(slot)"), "delete is wired")
        assertTrue(screen.contains("ActivityResultContracts.CreateDocument(\"application/json\")"), "SAF export as JSON")
        assertTrue(screen.contains("ActivityResultContracts.OpenDocument()"), "SAF import")
        assertTrue(screen.contains("exportPerformanceScenesToUri(uri)") && screen.contains("importPerformanceScenesFromUri(uri)"), "SAF wired to manager")
        assertTrue(screen.contains("План применения сцены"), "plan card is shown while assist is on")
        assertTrue(screen.contains("\"Подтвердить\"") && screen.contains("\"Отмена\""), "plan needs explicit confirm/cancel")
        assertFalse(screen.contains("autoSelectModel") || screen.contains("benchmark"), "no auto model choice or benchmarks")
    }

    @Test fun performKeepsHapticsKeepScreenOnLandscapeAndDarkTheme() {
        val screen = source("PerformScreen.kt")
        assertTrue(screen.contains("tapHaptic(view)"), "haptics stay on taps")
        assertTrue(screen.contains("view.keepScreenOn = pv.keepScreenOn"), "keep-screen-on stays")
        assertTrue(screen.contains("hide(WindowInsetsCompat.Type.systemBars())"), "immersion stays")
        assertTrue(screen.contains("LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE"), "landscape stays")
        assertTrue(screen.contains("StageBg") && screen.contains("0xFF080A0D"), "dark high-contrast theme stays")
        assertTrue(screen.contains("if (landscape)"), "landscape branch stays")
        // scene panel rendered in both orientations (portrait column and landscape left column)
        assertTrue(Regex("""scenes\(\)""").findAll(screen).count() >= 2, "scenes panel shown in both layouts")
    }

    @Test fun liveAssistPanelHasSceneControls() {
        val panel = source("MidiLoopsSection.kt")
        assertTrue(panel.contains("Stage9ScenesPanel(vm)"), "Live-assist panel includes the scenes section")
        assertTrue(panel.contains("Сцены перформанса (8 слотов, JSON)"), "visible section title")
        assertTrue(panel.contains("mgr.savePerformanceScene(") && panel.contains("mgr.deletePerformanceScene("), "save/delete wired")
        assertTrue(panel.contains("mgr.requestApplyPerformanceScene(") && panel.contains("mgr.confirmApplyPerformanceScene()"), "apply plan/confirm wired")
        assertTrue(panel.contains("exportPerformanceScenesToUri") && panel.contains("importPerformanceScenesFromUri"), "SAF export/import wired")
        assertTrue(panel.contains("ActivityResultContracts.CreateDocument(\"application/json\")"), "JSON export through SAF")
        assertTrue(panel.contains("heightIn(min = 48.dp)"), "buttons are large touch targets")
        assertTrue(panel.contains("изменена") && panel.contains("активна"), "saved/modified state is shown")
        assertTrue(panel.contains("PerformanceScenes.matches(scene, current)"), "modified detection uses the pure model")
        // existing parameters panel stays intact
        for (call in listOf("setLiveAssistStyle(", "setLiveAssistBpm(", "setLiveAssistHeat(", "setLiveAssistFill(", "setLiveAssistSeed(", "setLiveAssistMode(", "setLiveAssistPrompt(")) {
            assertTrue(panel.contains(call), "existing parameter control $call still wired")
        }
    }

    @Test fun managerStoresScenesInFilesDirAndAppliesSafelyWithSoftStopRestart() {
        val m = source("AssistantManager.kt")
        assertTrue(m.contains("val performanceSceneStore = PerformanceSceneStore(File(app.filesDir, \"assistant/\${PerformanceScenes.FILE_NAME}\"))"), "JSON store lives in filesDir")
        assertTrue(m.contains("fun savePerformanceScene(") && m.contains("fun deletePerformanceScene("), "save/delete exist")
        assertTrue(m.contains("fun requestApplyPerformanceScene(") && m.contains("fun confirmApplyPerformanceScene()") && m.contains("fun cancelApplyPerformanceScene()"), "safe apply flow exists")
        assertTrue(m.contains("fun exportPerformanceScenesToUri(uri: Uri)") && m.contains("fun importPerformanceScenesFromUri(uri: Uri)"), "SAF export/import exist")
        assertTrue(m.contains("openOutputStream(uri, \"wt\")") && m.contains("openInputStream(uri)"), "SAF streams used")
        assertTrue(m.contains("SceneApplyModel.plan("), "preconditions come from the pure apply model")
        assertTrue(m.contains("if (plan.requiresConfirm)"), "assist on requires explicit confirm")
        assertTrue(m.contains("plan.steps.contains(SceneApplyModel.STEP_ASSIST_STOP)"), "soft STOP is part of the plan")
        assertTrue(m.contains("liveAssist.stop()"), "soft STOP is executed")
        assertTrue(m.contains("plan.steps.contains(SceneApplyModel.STEP_ASSIST_RESTART)"), "restart is part of the plan")
        assertTrue(m.contains("liveAssist.start(cfg)"), "restart uses the scene config")
        assertTrue(m.contains("\"perform_scene_active\""), "active slot is persisted")
        assertTrue(m.contains("\"live_assist_trk\"") && m.contains("\"live_assist_model\"") && m.contains("\"live_assist_mode\""), "all scene fields are written back to prefs")
        val core = File("../core/src/jvmMain/kotlin/fm1/core/PerformanceScene.kt").readText()
        assertTrue(core.contains("class PerformanceSceneStore(val file: File)"), "core store exists")
        assertTrue(core.contains("const val MAX_SLOTS: Int = 8"), "8 slots")
        assertTrue(core.contains("\"неизвестная модель '\$modelId' — выбери Drums Edge или MidiMus-GPT v2 вручную\""), "unknown model refused, no substitution")
        assertTrue(core.contains("object SceneApplyModel"), "pure apply plan exists")
    }
}