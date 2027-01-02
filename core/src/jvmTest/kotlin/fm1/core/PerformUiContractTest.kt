package fm1.core

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Stage 8 (beta.15, experimental) source-level contract: the «Сцена» screen exists, is one tap
 * from My FM1 (and from the Assistant), stays dark and full-immersive with big tiles, keeps the
 * screen on, gives haptics, handles landscape, and the active session has a foreground service
 * with STOP/PANIC actions (only while the assist is on).
 */
class PerformUiContractTest {
    private val appDir = File("../app/src/main/kotlin/com/toonvank/crate")
    private fun source(name: String): String {
        val f = File(appDir, name)
        assertTrue(f.isFile, "expected app source ${f.path}")
        return f.readText()
    }

    @Test fun performScreenExistsWithBigTilesSegmentsAndControls() {
        val screen = source("PerformScreen.kt")
        assertTrue(screen.contains("fun PerformScreen(vm: CrateViewModel)"), "PerformScreen exists")
        assertTrue(screen.contains("PerformModel.view("), "the screen renders the pure PerformModel view")
        assertTrue(screen.contains("pv.segments.forEachIndexed"), "4 buffer segments are rendered")
        assertTrue(screen.contains("PerformTiles(pv.tiles, onAction)"), "tiles come from the model")
        assertTrue(screen.contains("heightIn(min = 68.dp)"), "tiles are at least 68 dp tall")
        for (call in listOf(
            "vm.assistant.startLiveAssist()", "vm.assistant.stopLiveAssist()", "vm.assistant.undoLiveAssistPhrases(",
            "vm.assistant.panicAll()", "vm.assistant.performFmPlay()", "vm.assistant.performFmStop()",
            "vm.assistant.playMidiLoopOnFm1()", "vm.assistant.stopMidiLoopOnFm1()",
        )) assertTrue(screen.contains(call), "Perform action $call is wired to the existing manager API")
        assertTrue(screen.contains("Статус") || screen.contains("pv.statusLine"), "status is shown")
        assertTrue(screen.contains("pv.transportLine") && screen.contains("pv.bufferLine"), "transport and buffer lines are shown")
        assertTrue(screen.contains("pv.linkNotice"), "link/heartbeat notices are shown honestly")
        assertTrue(screen.contains("StageBg") && screen.contains("0xFF080A0D"), "high-contrast dark background")
        assertTrue(screen.contains("ручной выбор модели"), "the screen says the model is manual only")
        assertFalse(screen.contains("autoSelectModel") || screen.contains("benchmark"), "no auto model choice or benchmarks")
    }

    @Test fun performHasOneTapEntryAndBackReturnsToMyFm1() {
        val unit = source("UnitScreens.kt")
        assertTrue(unit.contains("\"Сцена\"") && unit.contains("vm.openPerform()"), "My FM1 home has the Сцена tile")
        val assistant = source("AssistantScreen.kt")
        assertTrue(assistant.contains("vm.openPerform()"), "Assistant top bar has the Сцена entry")
        val vm = source("CrateViewModel.kt")
        assertTrue(vm.contains("data object Perform : Screen"), "Screen.Perform exists")
        assertTrue(vm.contains("fun openPerform()"), "openPerform exists")
        assertTrue(vm.contains("tab = Tab.MY_FM1") && vm.contains("open(Screen.Perform)"), "openPerform goes to My FM1 → Perform")
        val main = source("MainActivity.kt")
        assertTrue(main.contains("Screen.Perform -> PerformScreen(vm)"), "MainActivity renders PerformScreen")
        val screen = source("PerformScreen.kt")
        assertTrue(screen.contains("BackHandler { vm.back() }"), "Back leaves Perform via vm.back()")
        assertTrue(screen.contains("Выйти"), "an explicit exit button exists")
        // 4 bottom tabs are unchanged.
        assertTrue(Regex("""enum class Tab\([^)]*\)\s*\{[^}]*ASSISTANT[^}]*MY_FM1[^}]*FW_HUB[^}]*SETTINGS""").containsMatchIn(vm), "four tabs stay")
    }

    @Test fun performIsImmersiveKeepsScreenOnLandscapeAndHaptics() {
        val screen = source("PerformScreen.kt")
        assertTrue(screen.contains("hide(WindowInsetsCompat.Type.systemBars())"), "system bars are hidden")
        assertTrue(screen.contains("show(WindowInsetsCompat.Type.systemBars())"), "bars come back on exit")
        assertTrue(screen.contains("BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE"), "swipe reveals bars")
        assertTrue(screen.contains("view.keepScreenOn = pv.keepScreenOn"), "keep-screen-on follows the model")
        assertTrue(screen.contains("onDispose { view.keepScreenOn = false }"), "keep-screen-on is released on dispose")
        assertTrue(screen.contains("LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE"), "landscape is detected")
        assertTrue(screen.contains("if (landscape)") && screen.contains("Row("), "landscape uses two columns")
        assertTrue(screen.contains("tapHaptic(view)"), "every action gives haptic feedback")
        assertTrue(screen.contains("HapticFeedbackConstants.CONFIRM") && screen.contains("performHapticFeedback"), "haptics use stock feedback without permissions")
        assertTrue(screen.contains("vm.updatePerformKeepScreenOn("), "keep-screen pref toggles from the screen")
    }

    @Test fun foregroundServiceShowsOnlyWhileAssistIsOnAndHasStopPanicActions() {
        val bg = source("Background.kt")
        assertTrue(bg.contains("class AssistService : Service()"), "AssistService exists")
        assertTrue(bg.contains("FOREGROUND_SERVICE_TYPE_SPECIAL_USE"), "specialUse FGS type is used like InstallService")
        assertTrue(bg.contains("ACTION_STOP") && bg.contains("ACTION_PANIC"), "STOP and PANIC actions exist")
        assertTrue(bg.contains("class AssistActionReceiver : BroadcastReceiver()"), "notification actions are handled")
        assertTrue(bg.contains("Notifications.ASSIST"), "a dedicated low-importance channel exists")
        assertTrue(bg.contains("@Volatile private var running = false"), "running flag is tracked")
        assertTrue(bg.contains("if (!running && lastKey == null) return"), "stop is safe when never started")
        val manager = source("AssistantManager.kt")
        assertTrue(manager.contains("if (st.on) AssistService.show(app, PerformModel.notificationTitle(st), PerformModel.notificationText(st))"), "notification appears only while the assist is on")
        assertTrue(manager.contains("else AssistService.stop(app)"), "notification stops when the assist is off")
        assertTrue(manager.contains("AssistRuntime.onStop") && manager.contains("AssistRuntime.onPanic"), "notification handlers are registered")
        assertTrue(manager.contains("fun panicAll()"), "panicAll exists")
        assertTrue(manager.contains("fun notificationStop()"), "notificationStop exists")
        assertTrue(manager.contains("midiCc(ch, cc, 0)"), "all-notes-off uses stock CC 123/120")
        assertTrue(manager.contains("AssistService.stop(app)"), "close stops the service")
        val manifest = File("../app/src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:name=\".AssistService\""), "AssistService is registered")
        assertTrue(manifest.contains("android:name=\".AssistActionReceiver\""), "receiver is registered")
        assertTrue(manifest.contains("android.permission.WAKE_LOCK"), "WAKE_LOCK remains declared")
    }

    @Test fun liveAssistParametersAreInUiAndPersistedManually() {
        val panel = source("MidiLoopsSection.kt")
        assertTrue(panel.contains("setLiveAssistStyle("), "style chips wired")
        assertTrue(panel.contains("setLiveAssistBpm("), "bpm slider wired")
        assertTrue(panel.contains("setLiveAssistHeat("), "heat slider wired")
        assertTrue(panel.contains("setLiveAssistFill("), "fill chip wired")
        assertTrue(panel.contains("setLiveAssistSeed("), "seed field wired")
        assertTrue(panel.contains("setLiveAssistMode("), "continuation/variation chips wired")
        assertTrue(panel.contains("setLiveAssistPrompt("), "MidiMus prompt field wired")
        assertTrue(panel.contains("DrumsEdge.STYLES"), "styles come from the core")
        val manager = source("AssistantManager.kt")
        assertTrue(manager.contains("\"live_assist_model\""), "manual model choice is persisted")
        assertTrue(manager.contains("fun setLiveAssistModel(") && manager.contains("if (id != MidiLoopModels.DRUMS_EDGE && id != MidiLoopModels.MIDIMUS_V2) return"), "only the two manual models are accepted")
        for (k in listOf("live_assist_style", "live_assist_bpm", "live_assist_heat", "live_assist_fill", "live_assist_seed", "live_assist_mode", "live_assist_prompt"))
            assertTrue(manager.contains("\"$k\""), "pref $k is read and written")
        assertTrue(manager.contains("prompt = s.liveAssistPrompt"), "prompt is passed to the config")
        assertTrue(manager.contains("seed = s.liveAssistSeed.coerceAtLeast(0L)"), "seed is passed to the config")
        val live = File("../core/src/jvmMain/kotlin/fm1/core/LiveAssist.kt").readText()
        assertTrue(live.contains("val prompt: String = \"\""), "LiveAssistConfig has an optional prompt")
        val vm = source("CrateViewModel.kt")
        assertTrue(vm.contains("fun updateAutoReconnectUsb(") && vm.contains("fun onUsbAttached()"), "opt-in USB auto-reconnect exists")
        assertTrue(vm.contains("if (autoReconnectUsb) runCatching { assistant.connectDevice() }"), "auto-reconnect only when opted in")
        val main = source("MainActivity.kt")
        assertTrue(main.contains("ACTION_USB_DEVICE_ATTACHED"), "USB attach intent is handled")
    }
}