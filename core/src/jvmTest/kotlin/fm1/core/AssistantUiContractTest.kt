package fm1.core

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Source-level contract for the Assistant UI and wiring, in the spirit of TutorUiContractTest:
 * the tab exists and is wired, the settings panel masks the key, the assistant talks only to an
 * OpenAI-compatible endpoint, and its tool surface stays FM-1-only (no flashing/install/library/
 * shell/file/network tools) and never logs the API key.
 */
class AssistantUiContractTest {
    private val appDir = File("../app/src/main/kotlin/com/toonvank/crate")
    private fun source(name: String): String {
        val f = File(appDir, name)
        assertTrue(f.isFile, "expected app source ${f.path}")
        return f.readText()
    }

    @Test fun assistantTabAndScreenAreWired() {
        val main = source("MainActivity.kt")
        assertTrue(main.contains("Tab.ASSISTANT"), "Tab.ASSISTANT is used in MainActivity")
        assertTrue(main.contains("AssistantScreen(vm)"), "AssistantScreen(vm) is shown for the tab")
        val vm = source("CrateViewModel.kt")
        assertTrue(Regex("""enum class Tab\([^)]*\)\s*\{[^}]*ASSISTANT\(\"Assistant\"\)""").containsMatchIn(vm), "Tab.ASSISTANT(\"Assistant\") exists")
        assertTrue(vm.contains("AssistantManager("), "the ViewModel owns the AssistantManager")
        assertTrue(vm.contains("assistant.close()"), "the manager is closed from onCleared")
        assertTrue(vm.contains("assistant.disconnectNow()"), "other link owners await the assistant link close before opening the port")
        assertFalse(vm.contains("assistant.disconnectDevice()"), "no fire-and-forget disconnect before opening the same port")
    }

    @Test fun settingsPanelMasksTheKeyAndIsShownInSettings() {
        val screen = source("AssistantScreen.kt")
        assertTrue(screen.contains("fun AssistantSettingsPanel("), "panel exists")
        assertTrue(screen.contains("PasswordVisualTransformation()"), "API key is a password field")
        assertTrue(screen.contains("Save assistant settings"), "panel has a save button")
        val unit = source("UnitScreens.kt")
        assertTrue(unit.contains("AssistantSettingsPanel(vm)"), "Settings shows the assistant panel")
        val vm = source("CrateViewModel.kt")
        assertTrue(vm.contains("assistant_url") && vm.contains("assistant_key") && vm.contains("assistant_model") && vm.contains("assistant_system_prompt"), "assistant prefs exist")
        assertTrue(vm.contains("assistant_audio_model"), "assistant audio model pref exists")
        assertTrue(vm.contains("putString(\"assistant_audio_model\""), "the audio model is persisted from the settings panel")
        assertTrue(screen.contains("Text(\"Аудио модель\")") && screen.contains("google/gemini-2.5-flash"), "the «Аудио модель» field with its placeholder is in the panel")
        assertFalse(screen.contains("Assistant audio model"), "the old English label is gone")
        assertTrue(screen.contains("supportingText") && screen.contains("review_audio") && screen.contains("fm1_audio_analyze"), "the audio model hint mentions both audio tools")
        assertTrue(screen.contains("saveAssistantSettings(url, key, model, prompt, audioModel)"), "the audio model is passed to saveAssistantSettings")
        val manager = source("AssistantManager.kt")
        assertTrue(manager.contains("assistant_audio_model"), "the manager reads the audio model pref")
        assertFalse(Regex("""audioModel[^\n]*tutor_(model|url)""").containsMatchIn(manager), "the audio model never falls back to Tutor")
        assertTrue(manager.contains("recordingsDir = recordingsDir"), "the manager passes the recordings directory to runTurn")
        assertTrue(manager.contains("reviewDir = reviewDir"), "the manager passes the review directory to runTurn")
        assertTrue(manager.contains("assistant/review-audio"), "the review folder lives under filesDir/assistant/review-audio")
        assertTrue(manager.contains("fun importReviewAudio(") && manager.contains("SampleImport.importToInbox(app, uri, reviewDir)"), "importReviewAudio imports WAV into the review folder via SampleImport")
        assertTrue(manager.contains("reviewMessage") && manager.contains("reviewError"), "review import state is surfaced in AssistantManager")
        assertTrue(screen.contains("importReviewAudio(") && screen.contains("ActivityResultContracts.OpenDocument()"), "the settings panel imports review WAV via SAF")
        assertTrue(screen.contains("Добавить WAV для review_audio"), "the review import button exists")
        assertTrue(screen.contains("source=recording") && screen.contains("НЕ передаёт"), "the panel explains Recordings previews and that the real FM-1 does not send audio over USB")
    }

    @Test fun assistantUsesOnlyAnOpenAiCompatibleEndpointAndNeverLogsTheKey() {
        val files = listOf("AssistantManager.kt", "AssistantScreen.kt", "AssistantDeviceController.kt").map { it to source(it) }
        val coreAgent = File("../core/src/jvmMain/kotlin/fm1/core/AssistantAgent.kt").readText()
        assertTrue(coreAgent.contains("TutorAgent.executor("), "the agent reuses the existing OpenAI-compatible client")
        assertTrue(coreAgent.contains("TutorAgent.model("), "the agent reuses the existing model descriptor")
        assertFalse(coreAgent.contains("localhost") || coreAgent.contains("127.0.0.1") || coreAgent.contains("ollama"), "no local LLM endpoint")
        assertFalse(coreAgent.contains("0.0.0.0"), "no local server")
        for ((name, text) in files) {
            assertFalse(text.contains("Log.d") && text.contains("apiKey"), "$name must not log the API key")
            assertFalse(text.contains("println("), "$name must not print debug output with settings")
            assertFalse(text.contains("ollama"), "$name must not reference local models")
        }
        val screen = source("AssistantScreen.kt")
        assertFalse(Regex("""Text\([^)]*apiKey""").containsMatchIn(screen), "the key is never rendered as plain text")
    }

    @Test fun toolSurfaceIsFm1Only() {
        val tools = File("../core/src/jvmMain/kotlin/fm1/core/AssistantTools.kt").readText()
        for (name in listOf("fm1_connect", "fm1_disconnect", "fm1_status", "fm1_events", "fm1_button", "fm1_turn", "fm1_note", "fm1_play", "fm1_stop", "fm1_master", "fm1_release_all", "fm1_wait")) {
            assertTrue(tools.contains("\"$name\""), "tool $name is defined")
        }
        // No tools for flashing, installing, firmware/library changes, shell, files or the network.
        for (forbidden in listOf("\"fm1_flash", "\"fm1_install", "\"fm1_shell", "\"fm1_file", "\"fm1_http", "\"fm1_upload", "\"fm1_library")) {
            assertFalse(tools.contains(forbidden), "forbidden tool $forbidden")
        }
        val lcp = File("../core/src/jvmMain/kotlin/fm1/core/AssistantLcpTools.kt").readText() +
            File("../core/src/jvmMain/kotlin/fm1/core/AssistantLcpMenuTools.kt").readText()
        for (name in listOf(
            "fm1_lcp_status", "fm1_lcp_get_state", "fm1_lcp_menu", "fm1_lcp_menu_action", "fm1_lcp_confirm", "fm1_lcp_ui_nav",
            "fm1_lcp_param_set", "fm1_lcp_param_delta", "fm1_lcp_param_options", "fm1_lcp_select_track",
            "fm1_lcp_transport", "fm1_lcp_tempo", "fm1_lcp_preset_step", "fm1_lcp_record_set", "fm1_lcp_mute_set", "fm1_lcp_brain_key", "fm1_lcp_scene_select", "fm1_lcp_scene_create", "fm1_lcp_scene_clear", "fm1_lcp_scene_page",
            "fm1_lcp_pattern_select", "fm1_lcp_pattern_clear", "fm1_lcp_pattern_clone", "fm1_lcp_pattern_length", "fm1_lcp_clip_paste",
            "fm1_lcp_step_toggle", "fm1_lcp_track_steps", "fm1_lcp_drum_steps", "fm1_lcp_drum_step_toggle",
            "fm1_lcp_project_list", "fm1_lcp_project_save", "fm1_lcp_project_load",
            "fm1_lcp_song_play", "fm1_lcp_song_edit_slot", "fm1_lcp_song_action", "fm1_lcp_song_stop",
        )) {
            assertTrue(lcp.contains("\"$name\""), "LCP tool $name is defined")
        }
        val bank = File("../core/src/jvmMain/kotlin/fm1/core/AssistantBankTools.kt").readText()
        for (name in listOf(
            "fm1_bank_info", "fm1_bank_read", "fm1_bank_list_staged",
            "fm1_bank_plan_add_sample", "fm1_bank_plan_remove_sample", "fm1_bank_plan_replace_sample",
            "fm1_bank_commit", "fm1_bank_abort",
        )) {
            assertTrue(bank.contains("\"$name\""), "bank tool $name is defined")
        }
        // Bank writes are two-step: plan tools never send ERASE/BEGIN/WRITE/HDR/END; commit requires confirm + plan_id.
        assertTrue(bank.contains("confirm=false") && bank.contains("plan_id is required"), "commit refuses without confirm and plan_id")
        assertTrue(bank.contains("confirm=true") && bank.contains("спросите", ignoreCase = true), "plan output tells the model to ask the user before confirm")
        assertTrue(bank.contains("мог остаться невалидным"), "failed upload reports possible corruption")
        assertTrue(bank.contains("LOOM-8 SD"), "SD card writes are refused")
        // The firmware has no LCP preset/song-slot/song-state commands; the codec must not define them.
        val codec = File("../core/src/commonMain/kotlin/fm1/core/Lcp.kt").readText()
        for (absent in listOf("CMD_PRESET", "CMD_GET_PRESETS", "CMD_SONG_SLOT", "MSG_SONG_STATE", "MSG_PRESET_LIST")) {
            assertFalse(Regex("\\b" + absent + "\\b").containsMatchIn(codec), "unsupported LCP constant $absent must not exist")
        }
        // No flashing, installing, firmware/library changes, shell, files or network tools; no bank delete/project-delete tools.
        for (forbidden in listOf("\"fm1_lcp_sample", "\"fm1_sample", "\"fm1_project_delete", "\"fm1_lcp_project_delete", "\"fm1_bank_delete", "\"fm1_bank_erase")) {
            assertFalse(lcp.contains(forbidden) || bank.contains(forbidden), "forbidden tool $forbidden")
        }
        // Bank tools have no file picker / filesystem tool: only staged inbox file names.
        assertFalse(bank.contains("OpenDocument") || bank.contains("FilePicker"), "no file picker inside tools")
        assertTrue(tools.contains("Device operation limit reached"), "the per-turn budget message exists")
        assertTrue(tools.contains("DEFAULT_MAX_OPS = 250"), "the per-turn budget is 250 for all tools including LCP")
        assertFalse(tools.contains("DEFAULT_MAX_OPS = 16"), "the old 16-op budget must be gone")
        assertFalse(tools.contains("DEFAULT_MAX_OPS = 500"), "the intermediate 500-op budget must be gone")
        assertFalse(tools.contains("ProcessBuilder") || tools.contains("Runtime.getRuntime"), "no shell access")
        assertFalse(tools.contains("java.net.") || tools.contains("HttpClient"), "no network access from tools")
        // Audio analysis is its own file: the tool only talks through Http.postJson, never raw sockets/java.net clients.
        val audio = File("../core/src/jvmMain/kotlin/fm1/core/AssistantAudioTools.kt").readText()
        assertTrue(audio.contains("\"fm1_audio_analyze\""), "audio tool is defined")
        assertTrue(audio.contains("\"review_audio\""), "review_audio tool is defined")
        assertTrue(audio.contains("class Fm1ReviewAudioTool"), "review_audio tool class exists")
        assertTrue(audio.contains("Http.postJson"), "audio tool posts through the shared Http helper")
        assertFalse(audio.contains("java.net.") || audio.contains("HttpClient") || audio.contains("ProcessBuilder"), "no raw network/shell in the audio tool")
        assertFalse(audio.contains("Log.d") || audio.contains("println("), "audio tool never logs settings or audio")
        // Paid audio requests must stay under the repeat guard, not in REPEAT_EXEMPT.
        val exempt = tools.substringAfter("val REPEAT_EXEMPT").substringBefore("val json")
        assertFalse(exempt.contains("fm1_audio_analyze"), "audio analysis must not be repeat-exempt")
        assertFalse(exempt.contains("review_audio"), "review_audio must not be repeat-exempt")
        assertFalse(tools.contains("installer") || tools.contains("Installer"), "no installer access")
    }

    @Test fun onDemandTinyGrooveModelUiAndWiring() {
        val screen = source("AssistantScreen.kt")
        assertTrue(screen.contains("Генеративные модели"), "settings has the generative models section")
        assertTrue(screen.contains("Скачать tinygroove"), "download button exists")
        assertTrue(screen.contains("vm.assistant.downloadModel()"), "button triggers downloadModel")
        assertTrue(screen.contains("cancelModelDownload()"), "in-flight download can be cancelled")
        assertTrue(screen.contains("Готово: модель tinygroove скачана"), "ready status is shown in Russian")
        assertTrue(screen.contains("Не скачано"), "not-downloaded status is shown")
        assertTrue(screen.contains("st.modelError") && screen.contains("st.modelMessage"), "download error/progress are surfaced")
        val manager = source("AssistantManager.kt")
        assertTrue(manager.contains("TinyGrooveManifest.DIR"), "model dir lives under filesDir/models/tinygroove")
        assertTrue(manager.contains("TinyGrooveModelStore(modelDir)"), "manager owns the on-demand model store")
        assertTrue(manager.contains("TinyGrooveEngine(modelDir)"), "manager owns the ONNX engine")
        assertTrue(manager.contains("sampleGenerator = tinyGroove"), "engine is injected into AssistantAgent.runTurn")
        assertTrue(manager.contains("fun downloadModel(") && manager.contains("fun cancelModelDownload("), "download entry points exist")
        assertTrue(manager.contains("modelBusy") && manager.contains("modelError") && manager.contains("modelMessage") && manager.contains("modelReady"), "model states are in AssistantUiState")
        val engine = source("TinyGrooveEngine.kt")
        assertTrue(engine.contains("SampleGenerator"), "engine implements the core SampleGenerator interface")
        assertTrue(engine.contains("ai.onnxruntime"), "engine uses ONNX Runtime Android")
        assertTrue(engine.contains("Скачай модель в настройках"), "missing model error hints to download it in settings")
        assertFalse(engine.contains("apiKey") || engine.contains("Http"), "engine is offline and keyless")
        val gradle = File("../app/build.gradle.kts").readText()
        assertTrue(gradle.contains("com.microsoft.onnxruntime:onnxruntime-android:1.32.0"), "ORT Android dependency exists")
        assertTrue(File("../app/proguard-rules.pro").readText().contains("-keep class ai.onnxruntime.**"), "ORT keep rule exists for minified release")
        val assets = File("../app/src/main/assets")
        assertFalse(assets.walkTopDown().any { it.isFile && it.name.endsWith(".onnx") }, "no .onnx model is bundled in the APK assets")
    }

    @Test fun onDemandMagentaDrumsModelAndWebViewEngineAreWired() {
        val screen = source("AssistantScreen.kt")
        assertTrue(screen.contains("Скачать Magenta drums"), "Magenta download button exists")
        assertTrue(screen.contains("MagentaManifest.SIZE_LABEL"), "button shows the checkpoint size")
        assertTrue(screen.contains("vm.assistant.downloadMagentaModel()"), "button triggers downloadMagentaModel")
        assertTrue(screen.contains("cancelMagentaModelDownload()"), "in-flight Magenta download can be cancelled")
        assertTrue(screen.contains("vm.assistant.checkMagentaModel()"), "ready model can be re-checked")
        assertTrue(screen.contains("st.magentaModelError") && screen.contains("st.magentaModelMessage"), "Magenta download error/progress are surfaced")
        assertTrue(screen.contains("Готово: модель Magenta drums скачана"), "Magenta ready status is shown in Russian")
        assertTrue(screen.contains("Не скачано"), "not-downloaded status is shown")

        val manager = source("AssistantManager.kt")
        assertTrue(manager.contains("MagentaManifest.DIR"), "model dir lives under filesDir/models/magenta")
        assertTrue(manager.contains("MagentaModelStore(magentaModelDir)"), "manager owns the on-demand Magenta store")
        assertTrue(manager.contains("MagentaPatternEngine(app, magentaModelDir)"), "manager owns the WebView pattern engine")
        assertTrue(manager.contains("patternGenerator = magentaEngine"), "engine is injected into AssistantAgent.runTurn")
        assertTrue(manager.contains("patternStore = patternStore"), "generated pattern store is injected into AssistantAgent.runTurn")
        assertTrue(manager.contains("fun downloadMagentaModel(") && manager.contains("fun cancelMagentaModelDownload(") && manager.contains("fun checkMagentaModel("), "Magenta download entry points exist")
        assertTrue(manager.contains("magentaModelBusy") && manager.contains("magentaModelError") && manager.contains("magentaModelMessage") && manager.contains("magentaModelReady"), "Magenta states are in AssistantUiState")
        assertTrue(manager.contains("GeneratedPatternStore("), "generated patterns are persisted for fm1_template_apply")
        assertTrue(manager.contains("magentaEngine.close()") && manager.contains("magentaModelJob?.cancel()"), "close cancels download and destroys the WebView")

        val engine = source("MagentaPatternEngine.kt")
        assertTrue(engine.contains("PatternGenerator"), "engine implements the core PatternGenerator interface")
        assertTrue(engine.contains("shouldInterceptRequest"), "checkpoint is served from filesDir via shouldInterceptRequest")
        assertTrue(engine.contains("Magentamusic") || engine.contains("magentamusic.js"), "local JS bundle from assets is loaded")
        assertTrue(engine.contains("addJavascriptInterface") && engine.contains("MagentaAndroid"), "JS callbacks come back through the bridge")
        assertTrue(engine.contains("@JavascriptInterface"), "bridge methods are annotated")
        assertTrue(engine.contains("withTimeout"), "generation has a timeout")
        assertTrue(engine.contains("WebView"), "engine uses an offscreen WebView")
        assertTrue(engine.contains("Скачай модель в настройках"), "missing model error hints to download it in settings")
        assertFalse(engine.contains("apiKey") || engine.contains("Http") || engine.contains("http://"), "engine is offline and keyless")
        assertTrue(engine.contains("\"magenta.local\""), "requests go to the fake local host only")
        assertTrue(engine.contains("WebResourceResponse(\"application/octet-stream\""), "checkpoint files are served as octet-stream from the model dir")

        val assets = File("../app/src/main/assets")
        assertTrue(File(assets, "magenta/index.html").isFile, "local Magenta page is bundled")
        assertTrue(File(assets, "magenta/magentamusic.js").isFile, "Apache-2.0 Magenta.js bundle is bundled")
        assertTrue(File(assets, "licenses/Apache-2.0-Magenta.txt").isFile, "Apache-2.0 license text is bundled")
        assertTrue(File(assets, "magenta/index.html").readText().contains("magentamusic.js"), "page loads the local JS bundle")
        assertTrue(File(assets, "magenta/index.html").readText().contains("MusicVAE"), "page uses MusicVAE")
        assertTrue(File(assets, "magenta/index.html").readText().contains("DrumsConverter"), "page converts the generated sequence with DrumsConverter")
        assertFalse(assets.walkTopDown().any { it.isFile && (it.name.contains("group1-shard") || it.name == "weights_manifest.json" || it.name == "model.ckpt.index" || it.name == "converter.json") }, "no Magenta checkpoint files are bundled in the APK assets")
        val notice = File("../NOTICE.md").readText()
        assertTrue(notice.contains("Magenta.js") && notice.contains("Apache-2.0"), "NOTICE names Magenta.js Apache-2.0")
        assertTrue(notice.contains("drums_2bar_lokl_small") && notice.contains("NOT in the APK"), "NOTICE says the checkpoint is not in the APK")
    }

    @Test fun drumPackGeneratorScreenAndUploadAreWired() {
        val screen = source("DrumPackScreen.kt")
        val main = source("MainActivity.kt")
        val vm = source("CrateViewModel.kt")
        val assistant = source("AssistantScreen.kt")
        val manager = source("AssistantManager.kt")
        val engine = source("TinyGrooveEngine.kt")
        val packCore = File("../core/src/jvmMain/kotlin/fm1/core/TinyGroovePack.kt").readText()

        // Navigation: Screen.Pack renders DrumPackScreen and is reachable from Assistant and Settings.
        assertTrue(vm.contains("data object Pack : Screen"), "Screen.Pack exists")
        assertTrue(main.contains("Screen.Pack -> DrumPackScreen(vm)"), "DrumPackScreen is rendered for Screen.Pack")
        assertTrue(assistant.contains("vm.open(Screen.Pack)"), "Assistant top bar opens the pack generator")
        assertTrue(assistant.contains("Открыть генератор драм-пака"), "Settings has an open-pack-generator button")
        assertTrue(screen.contains("fun DrumPackScreen("), "screen composable exists")
        // 4x4 grid with all 16 categories and per-pad Play/Stop + status.
        for (c in TinyGrooveCatalog.CATEGORIES) assertTrue(screen.contains("\"$c\""), "pad category $c present")
        assertTrue(screen.contains("PACK_LAYOUT") && screen.contains("chunked(4)"), "4x4 grid layout")
        assertTrue(screen.contains("playPackPad("), "per-pad Play/Stop calls playPackPad")
        assertTrue(screen.contains("Icons.Rounded.PlayArrow") && screen.contains("Icons.Rounded.Stop"), "Play/Stop buttons exist")
        // Controls: genre/source pickers, prompt/tags field, seed + randomize, 3 sliders + reset, generate.
        assertTrue(screen.contains("Жанр (genre)") && screen.contains("Источник (source / machine)"), "genre/source pickers")
        assertTrue(screen.contains("genre:") && screen.contains("source:"), "tags are built from meta prefixes")
        assertTrue(screen.contains("Теги / описание"), "prompt/tags field")
        assertTrue(screen.contains("Случайный seed"), "random seed button")
        assertTrue(screen.contains("Decay (length)") && screen.contains("Brightness (tone)") && screen.contains("Pitch"), "three knob sliders")
        assertTrue(screen.contains("valueRange = 0f..1f"), "sliders are 0..1")
        assertTrue(screen.contains("Сбросить контролы"), "reset to defaults")
        assertTrue(screen.contains("Сгенерировать пак"), "generate pack button")
        assertTrue(screen.contains("Перегенерировать пэд"), "single-pad regeneration")
        assertTrue(screen.contains("generatePack("), "generate calls the manager")
        // Model state: status + download when missing.
        assertTrue(screen.contains("Модель tinygroove не скачана"), "missing-model status")
        assertTrue(screen.contains("vm.assistant.downloadModel()"), "download button when model missing")
        assertTrue(assistant.contains("Проверить модель") && assistant.contains("vm.assistant.checkModel()"), "re-download label replaced by check model")
        assertFalse(assistant.contains("Скачать tinygroove заново"), "misleading re-download label is gone")
        // Upload to FM-1 through the existing bank pipeline, with plan preview + honest errors.
        assertTrue(screen.contains("Загрузить пак на FM-1"), "upload button")
        assertTrue(screen.contains("vm.assistant.preparePackUpload()"), "builds a bank plan first")
        assertTrue(screen.contains("vm.assistant.confirmPackUpload()"), "confirms and commits the plan")
        assertTrue(screen.contains("Будет перезаписан весь банк"), "plan preview explains what is replaced")
        assertTrue(screen.contains("план банка", ignoreCase = true) || screen.contains("План банка"), "plan preview block")
        assertTrue(manager.contains("fun generatePack("), "manager generatePack exists")
        assertTrue(manager.contains("fun playPackPad(") && manager.contains("fun stopPackPad("), "manager preview playback exists")
        assertTrue(manager.contains("fun preparePackUpload(") && manager.contains("fun confirmPackUpload("), "manager upload plan/commit exists")
        assertTrue(manager.contains("TinyGroovePack.generatePack("), "manager uses the core pack helper")
        assertTrue(manager.contains("planAddPack(files)"), "manager uses BankSession.planAddPack")
        assertTrue(manager.contains("session.commit(plan.planId, confirm = true)"), "manager commits through the existing bank pipeline")
        assertTrue(manager.contains("FM-1 не подключён"), "honest not-connected error")
        assertTrue(manager.contains("Пак не помещается в банк FM-1"), "honest too-big error")
        assertTrue(manager.contains("tinyGroove.close()"), "engine sessions are closed")
        // Core helper + engine high-pass.
        assertTrue(packCore.contains("object TinyGroovePack"), "TinyGroovePack core helper exists")
        assertTrue(packCore.contains("pack_") && packCore.contains("noSuffixOnFirst = true"), "pack_<seed>_<cat>.wav naming")
        assertTrue(packCore.contains("SampleWav.postProcess"), "reuses shared WAV post-processing")
        assertTrue(engine.contains("cleanSub("), "4th-order 25 Hz high-pass before normalization")
        assertTrue(engine.contains("Butterworth"), "high-pass is a Butterworth filter")
        assertTrue(engine.contains("fun close()"), "engine close() exists")
    }

    @Test fun assistantHasNoProactiveGuideLoop() {
        // v1 is reactive: the manager starts LLM turns only from send(); events are read on demand.
        val manager = source("AssistantManager.kt")
        assertTrue(manager.contains("fun send("), "turns start from send()")
        assertFalse(manager.contains("drainEvents()") && manager.contains("runTurn("), "no proactive turn driven by events")
        val screen = source("AssistantScreen.kt")
        assertTrue(screen.contains("ChatHistorySheet") && screen.contains("New chat"), "history and new chat are in the UI")
        assertTrue(screen.contains("ModalBottomSheet"), "history opens as a bottom sheet")
    }

    @Test fun bleMidiTransportPermissionsAndUiAreWired() {
        val manifest = File("../app/src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android.permission.BLUETOOTH_SCAN"), "BLUETOOTH_SCAN declared")
        assertTrue(manifest.contains("android:usesPermissionFlags=\"neverForLocation\""), "SCAN neverForLocation flag")
        assertTrue(manifest.contains("android.permission.BLUETOOTH_CONNECT"), "BLUETOOTH_CONNECT declared")
        assertTrue(manifest.contains("android.permission.BLUETOOTH\"") && manifest.contains("android:maxSdkVersion=\"30\""), "legacy BLUETOOTH capped to API 30")
        assertTrue(manifest.contains("android.permission.BLUETOOTH_ADMIN"), "legacy BLUETOOTH_ADMIN declared")
        assertTrue(manifest.contains("android.permission.ACCESS_FINE_LOCATION"), "legacy location permission for API 26-30 scan")
        assertTrue(manifest.contains("android.hardware.bluetooth_le\" android:required=\"false\""), "BLE feature optional")

        val ble = source("BleMidiTransport.kt")
        assertTrue(ble.contains("03B80E5A-EDE8-4B33-A751-6CE34EC4C700"), "standard BLE-MIDI service UUID")
        assertTrue(ble.contains("7772E5DB-3868-4112-A1A9-F2669D106BF3"), "standard BLE-MIDI characteristic UUID")
        assertTrue(ble.contains("openBluetoothDevice("), "uses stock MidiManager.openBluetoothDevice")
        assertTrue(ble.contains("getRemoteDevice("), "resolves BluetoothDevice by MAC")
        assertTrue(ble.contains("SCAN_MODE_LOW_LATENCY"), "low-latency scan mode")
        assertTrue(ble.contains("SCAN_TIMEOUT_MS"), "scan timeout")
        assertTrue(ble.contains("BluetoothLeScanner") || ble.contains("bluetoothLeScanner"), "uses BluetoothLeScanner")
        assertTrue(ble.contains("onScanResult"), "scan callback collects results")
        assertTrue(ble.contains("KEY_MAC") && ble.contains("KEY_NAME") && ble.contains("prefs"), "remembers last FM-1 MAC/name in prefs")
        assertTrue(ble.contains("TransportKind.BLE_MIDI"), "BLE transport reports its kind")
        assertTrue(ble.contains("BLUETOOTH_SCAN") && ble.contains("BLUETOOTH_CONNECT") && ble.contains("ACCESS_FINE_LOCATION"), "runtime permission requests cover API 31+ and 26-30")
        assertTrue(ble.contains("Bluetooth выключен"), "adapter-off error is readable, not a crash")
        assertTrue(ble.contains("MidiLink("), "reuses MidiLink over the opened MidiDevice")
        assertTrue(ble.contains("scanToken") && ble.contains("token != scanToken"), "late scan callbacks ignored after stop/timeout")
        assertTrue(ble.contains("!_scanState.value.scanning"), "onFound cannot revive scanning after stop")
        assertTrue(ble.contains("describeMissing") && ble.contains("BLUETOOTH_CONNECT"), "partial grant names the missing permission")

        val screen = source("AssistantScreen.kt")
        assertTrue(screen.contains("\"Bluetooth MIDI\""), "BLE section in Assistant UI")
        assertTrue(screen.contains("Найти FM-1 по Bluetooth"), "scan button")
        assertTrue(screen.contains("RequestMultiplePermissions"), "runtime permission launcher")
        assertTrue(screen.contains("onBlePermissionsResult(grants)"), "permission launcher handles partial grants")
        assertFalse(screen.contains("grants.values.all"), "partial grant must not be silently ignored")
        assertTrue(screen.contains("startBleScan()"), "scan starts from UI")
        assertTrue(screen.contains("connectBle("), "device can be connected from the scan list")
        assertTrue(screen.contains("stopBleScan()") && screen.contains("DisposableEffect"), "scan stops when leaving the screen")
        assertTrue(screen.contains("только по USB"), "UI states that restore/samples/firmware are USB-only")
        assertTrue(screen.contains("По BLE"), "UI states what works over BLE")
        assertTrue(screen.contains("st.bleError") && screen.contains("st.bleMessage"), "BLE status/error surfaced")

        val manager = source("AssistantManager.kt")
        assertTrue(manager.contains("BleMidiTransport") && manager.contains("MidiTransportHub"), "manager owns BLE transport + hub")
        assertTrue(manager.contains("fun startBleScan(") && manager.contains("fun stopBleScan(") && manager.contains("fun connectBle("), "manager scan/connect API")
        assertTrue(manager.contains("hub.selectUsb()") && manager.contains("hub.selectBle()"), "USB and BLE modes are selected explicitly")
        assertTrue(manager.contains("BleMidiPermissions.missing(app)"), "manager re-checks runtime permissions")
        assertTrue(manager.contains("UsbOnlyGuard(controller)"), "tools get the USB-only guard")
        assertTrue(manager.contains("bleScanning") && manager.contains("bleDevices"), "BLE scan state in UI state")
        assertTrue(manager.contains("fun onBlePermissionsResult("), "manager reports partial permission grants")

        val vm = source("CrateViewModel.kt")
        assertTrue(vm.contains("BleMidiTransport(app, prefs)"), "ViewModel creates the BLE transport")
        assertTrue(vm.contains("MidiTransportHub(midi, ble)"), "ViewModel routes USB/BLE through the hub")
        assertTrue(vm.contains("hub = midiHub") && vm.contains("ble = ble"), "manager receives hub and BLE transport")

        val ctrl = source("AssistantDeviceController.kt")
        assertTrue(ctrl.contains("override val kind: TransportKind"), "controller exposes its link kind")
        assertTrue(ctrl.contains("TransportLcpProfile.lcpCaps(kind)"), "HELLO caps depend on TransportKind")
        assertTrue(ctrl.contains("TransportLcpProfile.lcpMeterMs(kind)"), "HELLO meter interval depends on TransportKind")
        assertTrue(ctrl.contains("TransportLcpProfile.pollIntervalMs(kind)"), "read loop poll depends on TransportKind")
        assertTrue(ctrl.contains("TransportLcpProfile.mirrorAllowed(kind)"), "mirror stream disabled over BLE")
        assertTrue(ctrl.contains("BLE_RESTORE_UNAVAILABLE") && ctrl.contains("BLE_BANK_UNAVAILABLE"), "USB-only operations gated on BLE")
    }

    @Test fun onDemandTinyAudioModelAndCloudSfxSettingsAreWired() {
        val screen = source("AssistantScreen.kt")
        assertTrue(screen.contains("Скачать TinyAudio-MF (эксперим.,"), "TinyAudio-MF download button exists with size label")
        assertTrue(screen.contains("TinyAudioManifest.SIZE_LABEL"), "button shows the model size")
        assertFalse(screen.contains("123 МБ"), "no stale 123 МБ label in UI")
        assertEquals("128 МБ", TinyAudioManifest.SIZE_LABEL)
        assertTrue(screen.contains("vm.assistant.downloadTinyAudioModel()"), "button triggers downloadTinyAudioModel")
        assertTrue(screen.contains("cancelTinyAudioModelDownload()"), "TinyAudio-MF download can be cancelled")
        assertTrue(screen.contains("vm.assistant.checkTinyAudioModel()"), "TinyAudio-MF model can be re-checked")
        assertTrue(screen.contains("st.tinyAudioModelError") && screen.contains("st.tinyAudioModelMessage"), "download error/progress are surfaced")
        assertTrue(screen.contains("Stable Audio 3 (облако)"), "cloud section exists")
        assertTrue(screen.contains("API-ключ fal"), "fal key field exists")
        assertTrue(screen.contains("PasswordVisualTransformation"), "key field is masked")
        assertTrue(screen.contains("vm.saveAssistantSfxSettings("), "cloud settings are saved")
        assertTrue(screen.contains("Sa3Defaults.PROVIDER_FAL"), "provider choices use Sa3Defaults")

        val manager = source("AssistantManager.kt")
        assertTrue(manager.contains("TinyAudioManifest.DIR"), "TinyAudio-MF dir lives under filesDir/models/tinyaudio-mf2s")
        assertTrue(manager.contains("Sa3CppBackend(") && manager.contains("FalBackend("), "cloud backends are constructed")
        assertTrue(manager.contains("ASSISTANT_SFX_API_KEY"), "fal key is stored in prefs")
        val vm = source("CrateViewModel.kt")
        assertTrue(vm.contains("fun saveAssistantSfxSettings("), "ViewModel persists cloud settings")
        assertTrue(vm.contains("assistant_sfx_api_key"), "settings key matches manager prefs")
        // No key or model weights hard-coded in the app source.
        assertFalse(screen.contains("fal-secret") || manager.contains("fal-secret"), "no hard-coded API key")
    }
}