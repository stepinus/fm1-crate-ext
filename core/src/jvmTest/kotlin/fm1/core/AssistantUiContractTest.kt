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

    @Test fun samplesTabBankEditorAndPlanCommitAreWired() {
        val main = source("MainActivity.kt")
        val vm = source("CrateViewModel.kt")
        val screen = source("SamplesScreen.kt")
        val manager = source("AssistantManager.kt")
        val assistant = source("AssistantScreen.kt")

        // Redesign v0.8.0-beta.7: Samples is a section of My FM1 (not a bottom tab); the old Screen.Pack entry is gone.
        val unit = source("UnitScreens.kt")
        assertFalse(Regex("""enum class Tab\([^)]*\)\s*\{[^}]*SAMPLES\("Samples"\)""").containsMatchIn(vm), "Tab.SAMPLES is gone")
        assertTrue(main.contains("Tab.MY_FM1 -> MyFm1Screen(vm)"), "MyFm1Screen(vm) is rendered for the My FM1 tab")
        assertTrue(unit.contains("SamplesScreen(vm, embedded = true)"), "SamplesScreen is embedded in My FM1 → Сэмплы")
        assertTrue(unit.contains("ModelsScreen(vm, embedded = true)"), "ModelsScreen (лаборатория) is embedded in My FM1 → Сэмплы")
        assertFalse(vm.contains("data object Pack : Screen"), "Screen.Pack is gone")
        assertFalse(main.contains("DrumPackScreen(vm)"), "DrumPackScreen is no longer rendered")
        assertFalse(assistant.contains("vm.open(Screen.Pack)"), "Assistant no longer opens the pack generator")
        assertFalse(assistant.contains("Открыть генератор драм-пака"), "Assistant settings has no pack-generator button")
        assertFalse(File(appDir, "DrumPackScreen.kt").isFile, "DrumPackScreen.kt is removed (components moved into SamplesScreen)")

        // «Прочитать банк»: read through BankDraftEditor.load in a bank session; honest status for not connected / USB only.
        assertTrue(screen.contains("\"Прочитать банк\""), "read-bank button exists")
        assertTrue(screen.contains("vm.assistant.readBank()"), "button calls readBank")
        assertTrue(manager.contains("fun readBank("), "manager readBank exists")
        assertTrue(manager.contains("BankDraftEditor(session).load()"), "readBank loads the draft via BankDraftEditor.load")
        assertTrue(manager.contains("withBankSession { BankDraftEditor(session).load() }"), "load runs inside a bank session")
        assertTrue(manager.contains("FM-1 не подключён: подключи его по USB"), "not-connected error is honest")
        assertTrue(manager.contains("недоступен по Bluetooth MIDI — подключи FM-1 по USB"), "USB-only error is honest")
        assertTrue(manager.contains("TransportKind.BLE_MIDI"), "USB-only guard checks the link kind")
        assertTrue(manager.contains("controller.kind == TransportKind.BLE_MIDI"), "ble guard compares the link kind")

        // 32 user slots + factory/wavetable: labels user N / factory / table U N, name max 11, facts s/kHz/KB/BPM.
        assertTrue(screen.contains("BankDraftUi.slotLabel("), "slot labels come from the shared helper (user N / factory / table U N)")
        assertTrue(manager.contains("BankDraftUi") || screen.contains("BankDraftUi.summaryLine("), "summary line helper is used")
        assertTrue(screen.contains("slotFactsLine("), "slot facts row exists")
        assertTrue(screen.contains("кГц") && screen.contains("КБ") && screen.contains("BPM"), "facts show kHz / KB / BPM")
        assertTrue(screen.contains("BankDraftUi.slotFacts("), "slot facts come from the core helper (current draft slot, src duration, final resampled size)")
        val modelsScreen = source("ModelsScreen.kt")
        assertTrue(modelsScreen.contains("valueRange = 0.1f..2f") && modelsScreen.contains("0.1..2.0"), "Drums Edge heat slider is 0.1..2.0 like the core/manual")
        assertTrue(modelsScreen.contains("velocity/lateness не применяются") || modelsScreen.contains("только шаги"), "Models screen says velocity/lateness are not applied to the FM-1")
        assertTrue(manager.contains("Банк записан, но readback не удался") && manager.contains("План удалён") && manager.contains("Прочитать банк"), "readback failure after a successful write is reported honestly (plan is consumed)")
        assertTrue(screen.contains("Bank.NAME_MAX"), "name field respects the 11-char limit")
        assertTrue(screen.contains("if (it.length <= Bank.NAME_MAX) eName = it"), "name input is limited to 11 chars")
        for (act in listOf("vm.assistant.playDraftSlot(", "vm.assistant.draftMove(", "vm.assistant.draftRemove(", "vm.assistant.draftPatch(")) {
            assertTrue(screen.contains(act), "slot action $act exists")
        }
        assertTrue(screen.contains("Icons.Rounded.PlayArrow") && screen.contains("Icons.Rounded.Stop"), "Play/Stop buttons exist")
        assertTrue(screen.contains("Icons.Rounded.ArrowUpward") && screen.contains("Icons.Rounded.ArrowDownward"), "move up/down buttons exist")
        assertTrue(screen.contains("Icons.Rounded.Delete"), "Remove button exists")
        assertTrue(screen.contains("\"Replace\""), "Replace dialog exists")
        assertTrue(screen.contains("ActivityResultContracts.OpenDocument()"), "Replace can pick a WAV via SAF OpenDocument")
        assertTrue(screen.contains("draftReplaceFromUri("), "SAF picker feeds draftReplaceFromUri")
        assertTrue(manager.contains("SampleImport.importToInbox(app, uri, samplesInbox)"), "SAF import goes through SampleImport into the samples inbox")
        assertTrue(screen.contains("draftReplaceFile("), "Replace from the generated pack exists")
        assertTrue(screen.contains("draftToggleMark("), "checkbox marking for REPLACE_SELECTED exists")
        // Expandable fields: Root / Quality(rate auto/32/22/16/11k) / Loop / bars / slices cuts.
        for (lbl in listOf("\"Root (0..127)\"", "\"Quality (rate)\"", "\"Loop / bars\"", "Slices / cuts")) {
            assertTrue(screen.contains(lbl), "editor field $lbl exists")
        }
        for (r in listOf("\"auto\"", "\"32k\"", "\"22k\"", "\"16k\"", "\"11k\"")) assertTrue(screen.contains(r), "rate option $r exists")
        // Global quality default for NEW slots (official select Auto / 32000 / 22050 / 16000 / 11025) + waveform editor.
        assertTrue(screen.contains("Качество новых слотов:") && screen.contains("draftSetDefaultRate("), "global NEW-slot quality select exists")
        for (r in listOf("0 to \"Auto\"", "32000 to \"32000 Гц\"", "22050 to \"22050 Гц\"", "16000 to \"16000 Гц\"", "11025 to \"11025 Гц\""))
            assertTrue(screen.contains(r), "global quality option $r exists")
        assertTrue(manager.contains("fun draftSetDefaultRate(") && manager.contains("ed.setDefaultRate("), "global default rate entry point exists")
        assertTrue(screen.contains("Canvas(") && screen.contains("Waveform.cutToX(") && screen.contains("Waveform.frameToX("), "waveform Canvas with loop/cut markers")
        assertTrue(screen.contains("awaitEachGesture") && screen.contains("hitType"), "waveform markers are draggable / tappable")
        assertTrue(manager.contains("fun draftMoveLoopEdge(") && manager.contains("fun draftAddCut(") && manager.contains("fun draftMoveCut(") && manager.contains("fun draftRemoveCut("), "waveform loop/cut editing entry points exist")
        assertTrue(screen.contains("vm.assistant.draftAddCut(") && screen.contains("vm.assistant.draftRemoveCut("), "waveform editor has Add/Remove slice buttons")
        assertTrue(screen.contains("vm.assistant.loadDraftWave(") && manager.contains("fun loadDraftWave("), "waveform peaks are loaded from the core helper")
        // Discard re-reads the bank from the FM-1 instead of restoring the old snapshot blindly.
        assertTrue(screen.contains("Сбросить изменения"), "discard button exists")
        assertTrue(screen.contains("перечитать с FM-1") && manager.contains("session.withBankSession { BankDraftEditor(session).load() }"), "discard re-reads the bank with a fresh readBank")
        assertTrue(manager.contains("Перечитать банк нельзя") && manager.contains("fallback"), "discard is honest when the device is unavailable (fallback to snapshot)")
        assertTrue(manager.contains("Изменения сброшены: банк перечитан с FM-1"), "discard confirms the fresh re-read")
        assertTrue(manager.contains("fun draftEvenCuts(") && manager.contains("Waveform.cutFrames("), "even slices use the slot's rate-aware cut frames")
        assertTrue(screen.contains("draftPatch("), "field apply calls draftPatch")
        assertTrue(manager.contains("fun draftPatch("), "manager draftPatch exists")
        assertTrue(manager.contains("ed.patchSlot("), "draftPatch delegates to BankDraftEditor.patchSlot")

        // Summary line + tooLong warning + activity button enabled only when changed and not tooLong.
        assertTrue(screen.contains("BankDraftUi.summaryLine(sum)"), "summary line is rendered")
        assertTrue(screen.contains("sum.tooLong != null"), "tooLong warning is surfaced")
        assertTrue(screen.contains("val canWrite = caps.canWriteBank && draft != null && sum != null && sum.changed && sum.tooLong == null"), "write button requires USB LOOM-8 (caps.canWriteBank), changed and not tooLong")
        assertTrue(screen.contains("\"Записать на FM-1\""), "write button exists")
        assertTrue(screen.contains("vm.assistant.prepareDraftPlan()"), "write builds a one-time plan first")
        assertTrue(screen.contains("vm.assistant.confirmDraftPlan()"), "confirmation commits the plan")
        assertTrue(screen.contains("vm.assistant.cancelDraftPlan()"), "plan can be cancelled")
        assertTrue(screen.contains("Подтвердить запись"), "plan card has explicit confirm")
        assertTrue(screen.contains("ничего не записано"), "plan card says nothing was written")
        assertTrue(manager.contains("fun prepareDraftPlan(") && manager.contains("fun confirmDraftPlan(") && manager.contains("fun cancelDraftPlan("), "plan/commit/cancel entry points exist")
        assertTrue(manager.contains("BankDraftEditor(session).planFromDraft(draft)"), "prepareDraftPlan builds the plan via planFromDraft")
        assertTrue(manager.contains("session.commit(plan.planId, confirm = true)"), "confirmDraftPlan commits through BankSession.commit")
        assertTrue(manager.contains("fun draftMove(") && manager.contains("ed.moveSlot("), "draftMove delegates to moveSlot")
        assertTrue(manager.contains("fun draftRemove(") && manager.contains("ed.removeSlot("), "draftRemove delegates to removeSlot")
        assertTrue(manager.contains("fun draftReplaceFile(") && manager.contains("ed.replaceSlot("), "draftReplaceFile delegates to replaceSlot")
    }

    @Test fun samplesPackGeneratorAccumulatesAndPackPoliciesAreWired() {
        val screen = source("SamplesScreen.kt")
        val manager = source("AssistantManager.kt")
        val vm = source("CrateViewModel.kt")
        val engine = source("TinyGrooveEngine.kt")
        val packCore = File("../core/src/jvmMain/kotlin/fm1/core/TinyGroovePack.kt").readText()

        // 4x4 grid of the 16 tinygroove pads, controls and generate buttons moved from DrumPackScreen.
        for (c in TinyGrooveCatalog.CATEGORIES) assertTrue(screen.contains("\"$c\""), "pad category $c present")
        assertTrue(screen.contains("PACK_LAYOUT") && screen.contains("chunked(4)"), "4x4 grid layout")
        assertTrue(screen.contains("playPackPad("), "per-pad Play/Stop calls playPackPad")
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
        assertTrue(screen.contains("Модель tinygroove не скачана"), "missing-model status")
        assertTrue(screen.contains("vm.assistant.downloadModel()"), "download button when model missing")

        // Accumulating pack: a new generation appends to packPads and never clears previous files/pads.
        assertTrue(screen.contains("ДОПИСЫВАЕТ 16 пэдов"), "UI explains that a new generation accumulates")
        assertTrue(manager.contains("packPads = it.packPads + ui"), "new 16-pad generation appends to the pack list")
        assertFalse(manager.contains("packPads = mapped"), "generation must not replace the pack list with just the new pack")
        val genBlock = manager.substringAfter("fun generatePack(").substringBefore("fun movePackPad(")
        assertTrue(genBlock.contains("packPads = it.packPads + ui"), "append happens on a full 16-pad generation")
        assertFalse(genBlock.contains("packPads = emptyList"), "generation never clears previous pack pads")
        assertFalse(genBlock.contains("delete()"), "generation never deletes previous pack_*.wav files")
        assertTrue(manager.contains("list.indexOfLast { it.category == ui.category }"), "regenerating one pad replaces its entry in the list")
        assertTrue(screen.contains("vm.assistant.movePackPad("), "pack entries can be reordered")
        assertTrue(screen.contains("vm.assistant.removePackPad("), "pack entries can be removed")
        assertTrue(screen.contains("vm.assistant.clearPack()"), "the pack can be cleared")
        assertTrue(screen.contains("vm.assistant.playPackFile("), "pack entries can be previewed")
        assertTrue(manager.contains("fun movePackPad(") && manager.contains("fun removePackPad(") && manager.contains("fun clearPack(") && manager.contains("fun playPackFile("), "manager pack list mutations exist")
        assertTrue(manager.contains("GenerationQueue("), "manager generates through the persistent Stage3 queue")
        val stage3 = File("../core/src/jvmMain/kotlin/fm1/core/Stage3Pipeline.kt").readText()
        assertTrue(stage3.contains("sampleGenerator ?: throw"), "queue generates via the tinygroove SampleGenerator")
        assertTrue(manager.contains("sampleGenerator = tinyGroove"), "manager hands the tinygroove engine to the queue")
        assertTrue(manager.contains("runCatching { File(samplesInbox, f).delete() }"), "only explicitly removed pack files are deleted")
        assertTrue(manager.contains("tinyGroove.close()"), "engine sessions are closed")
        assertTrue(screen.contains("okPads.size > Bank.BANK_N"), "32-own-limit overrun in the pack is flagged")
        assertTrue(manager.contains("BankPackPolicy.apply(ed, draft, files, st.packPolicy, st.draftMarked)"), "pack is applied through the pure policy helper")

        // Three policies with literal labels and a confirm/preview for the destructive one.
        for (lbl in listOf("\"Дописать в конец\"", "\"Заменить выбранные ячейки\"", "\"Заменить весь банк этим паком\"")) {
            assertTrue(screen.contains(lbl), "policy label $lbl exists")
        }
        assertTrue(screen.contains("PackPolicy.entries"), "all policies are listed")
        assertTrue(screen.contains("vm.assistant.setPackPolicy("), "policy choice is stored in the manager")
        assertTrue(screen.contains("vm.assistant.applyPackToDraft()"), "apply button calls applyPackToDraft")
        assertTrue(screen.contains("Заменить весь банк этим паком?"), "REPLACE_ALL asks for confirmation")
        assertTrue(screen.contains("Банк перезаписывается целиком"), "REPLACE_ALL warns that the whole bank is overwritten")
        assertTrue(screen.contains("user-слоты получат новые номера"), "REPLACE_ALL warns that reordering renumbers slots")
        assertTrue(screen.contains("factory-слот: замена безвозвратно теряет factory-сэмпл"), "factory replacement warns")
        assertTrue(screen.contains("перестановка/удаление перенумерует"), "plan card warns that renumbering changes slot numbers")
        
        assertTrue(manager.contains("fun applyPackToDraft(") && manager.contains("fun setPackPolicy("), "manager policy API exists")

        // Core helper + engine high-pass still in place.
        assertTrue(packCore.contains("object TinyGroovePack"), "TinyGroovePack core helper exists")
        assertTrue(packCore.contains("pack_") && packCore.contains("noSuffixOnFirst = true"), "pack_<seed>_<cat>.wav naming")
        assertTrue(packCore.contains("SampleWav.postProcess"), "reuses shared WAV post-processing")
        assertTrue(engine.contains("cleanSub("), "4th-order 25 Hz high-pass before normalization")
        assertTrue(engine.contains("Butterworth"), "high-pass is a Butterworth filter")
        assertTrue(engine.contains("fun close()"), "engine close() exists")
    }

    @Test fun temporaryModelsLabTabIsWired() {
        val main = source("MainActivity.kt")
        val vm = source("CrateViewModel.kt")
        val screen = source("ModelsScreen.kt")
        val manager = source("AssistantManager.kt")

        // Redesign v0.8.0-beta.7: the temporary Models tab is gone; the generator tools live in My FM1 → Сэмплы → Генерация.
        val unit = source("UnitScreens.kt")
        assertFalse(Regex("""enum class Tab\([^)]*\)\s*\{[^}]*MODELS\("Models"\)""").containsMatchIn(vm), "Tab.MODELS is gone")
        assertFalse(main.contains("Tab.MODELS"), "no temporary Models tab in the bottom bar")
        assertTrue(unit.contains("ModelsScreen(vm, embedded = true)"), "ModelsScreen is embedded in My FM1 → Сэмплы → Генерация")
        assertTrue(screen.contains("Лаборатория моделей"), "Models screen keeps its laboratory title")
        assertTrue(unit.contains("\"lab\" to \"Генерация\""), "Генерация segment exists in Сэмплы")

        // Magenta 1 is legacy (2021): the panel says so and explains that RealTime 3 is an audio model, not a MIDI generator.
        assertTrue(screen.contains("Magenta 1 — legacy (2021), временно только для проверки"), "Magenta panel is labelled legacy")
        assertTrue(screen.contains("drums_2bar_lokl_small (2018)") && screen.contains("старше 2 лет"), "legacy reason is explained")
        assertTrue(screen.contains("google/magenta-realtime-3") && screen.contains("48 кГц стерео, 2.3B"), "RealTime 3 facts are stated")
        assertTrue(screen.contains("не MIDI-генератор") && screen.contains("на S22") && screen.contains("не запускается"), "RealTime 3 is noted as not runnable on the phone")
        // Magenta controls: 5 styles, bars 1/2, seed + random, generate button, 9x16 masks grid, apply to track 0..7.
        for (st in MagentaPattern.STYLES.keys) assertTrue(screen.contains("MagentaPattern.STYLES.keys") || screen.contains("$st"), "style $st is reachable")
        assertTrue(screen.contains("MagentaPattern.STYLES.keys"), "styles come from the core map")
        assertTrue(screen.contains("1..MagentaPattern.GENERATED_BARS"), "bars chips 1..2")
        assertTrue(screen.contains("Случайный"), "random seed button")
        assertTrue(screen.contains("Сгенерировать паттерн"), "generate pattern button")
        assertTrue(screen.contains("vm.assistant.generateMagentaPattern("), "generate calls the manager")
        assertTrue(screen.contains("для (c in MagentaPattern.CLASSES)" ) || screen.contains("for (c in MagentaPattern.CLASSES)"), "masks grid iterates the 9 classes")
        assertTrue(screen.contains("0 until MagentaPattern.STEPS_PER_BAR"), "grid has 16 step columns")
        assertTrue(screen.contains("9 классов × 16 шагов"), "grid is described as 9x16")
        assertTrue(screen.contains("for (t in 0..7)"), "track selector covers 0..7")
        assertTrue(screen.contains("vm.assistant.setPatternTrack("), "track choice is stored in the manager")
        assertTrue(screen.contains("vm.assistant.applyMagentaPattern("), "apply calls the manager")
        assertTrue(screen.contains("Применить к треку T"), "apply button names the track")
        assertTrue(screen.contains("\"План\""), "plan-only (confirm=false) button exists")
        assertTrue(screen.contains("Применить паттерн к треку T"), "apply confirm dialog exists")
        assertTrue(screen.contains("Перечитает") || screen.contains("перечитает шаги"), "confirm dialog mentions the readback")

        // Manager: uses the existing MagentaPatternEngine + GeneratedPatternStore + fm1_template_apply path.
        assertTrue(manager.contains("fun generateMagentaPattern("), "manager generateMagentaPattern exists")
        assertTrue(manager.contains("magentaEngine.generate(PatternGenerateRequest("), "engine is called directly")
        assertTrue(manager.contains("patternStore.newId()") && manager.contains("patternStore.save(pattern)"), "pattern is saved in the generated pattern store")
        assertTrue(manager.contains("fun applyMagentaPattern("), "manager applyMagentaPattern exists")
        assertTrue(manager.contains("AssistantModelLab.applyPattern(set, template = p.id, confirm = confirm, trk = track)"), "apply reuses the existing fm1_template_apply tool via the core lab helper")
        val lab = File("../core/src/jvmMain/kotlin/fm1/core/AssistantModelLab.kt").readText()
        assertTrue(lab.contains("Fm1TemplateApplyTool(set).execute(Fm1TemplateApplyArgs(template = template, confirm = confirm, trk = trk))"), "lab calls the real fm1_template_apply tool")
        assertTrue(lab.contains("Fm1TextureGenerateTool(set).execute("), "lab calls the real fm1_texture_generate tool")
        assertTrue(manager.contains("AssistantToolSet(deviceFacade, templates = templates, patternStore = patternStore)"), "tool set shares the pattern store")
        assertTrue(manager.contains("Модель Magenta drums не скачана"), "missing model error points to the download")
        assertTrue(manager.contains("Settings → Assistant → Генеративные модели"), "missing model error points to settings")
        assertTrue(manager.contains("patternStore = patternStore"), "pattern store is shared with the assistant tools")
        assertTrue(manager.contains("patternBusy") && manager.contains("magentaPattern") && manager.contains("patternApplyPlan") && manager.contains("patternApplyError"), "pattern state is in the manager state (survives tab switches)")

        // TinyAudio-MF / Stable Audio 3: prompt / durationMs / seed / engine auto|local|cloud → WAV + Play.
        assertTrue(screen.contains("TinyAudio-MF / Stable Audio 3"), "texture section exists")
        assertTrue(screen.contains("Prompt (звук/текстура)"), "prompt field exists")
        assertTrue(screen.contains("durationMs (200..2000)"), "durationMs field exists")
        assertTrue(screen.contains("Seed (0 = по умолч.)"), "seed field exists")
        for (e in listOf("\"auto\"", "\"local (TinyAudio-MF)\"", "\"cloud (SA3)\"")) assertTrue(screen.contains(e), "engine option $e exists")
        assertTrue(screen.contains("Сгенерировать WAV"), "generate WAV button exists")
        assertTrue(screen.contains("vm.assistant.generateTexture("), "generate calls the manager")
        assertTrue(screen.contains("vm.assistant.playModelsFile("), "generated WAV can be played")
        assertTrue(screen.contains("st.texturePath"), "result path is shown")
        assertTrue(screen.contains("st.modelsPlaying"), "Play/Stop state is shown")
        assertTrue(screen.contains("vm.openSettings(SettingsSection.ASSISTANT)"), "settings link exists for missing model / cloud provider (Settings → Ассистент и модели)")
        assertTrue(manager.contains("fun generateTexture("), "manager generateTexture exists")
        assertTrue(manager.contains("AssistantModelLab.generateTexture("), "generateTexture reuses the existing fm1_texture_generate tool")
        assertTrue(manager.contains("prompt = p, durationMs = durationMs.coerceIn(200, 2000), seed = seed, engine = eng"), "args mirror the tool contract")
        assertTrue(manager.contains("textureLocalReady = localReady"), "local model readiness is passed to the tool")
        assertTrue(manager.contains("sfxBackend = buildSfxBackend(settings)"), "cloud backend is built from settings")
        assertTrue(manager.contains("textureBusy") && manager.contains("textureFile") && manager.contains("textureError") && manager.contains("textureMessage"), "texture state is in the manager state")
        assertTrue(screen.contains("vm.assistant.downloadMagentaModel()") && screen.contains("vm.assistant.downloadTinyAudioModel()"), "missing models can be downloaded from the lab")
    }

    @Test fun bankPlanFixUsesTheSharedPlanStoreAcrossManagerSessions() {
        val manager = source("AssistantManager.kt")
        // The manager is a singleton per app: each UI action builds a fresh BankSession(controller, samplesInbox)
        // which falls back to BankPlanStore.shared, so prepare (plan) and confirm (commit) find the same plan.
        assertTrue(manager.contains("private fun draftSession() = BankSession(controller, samplesInbox)"), "draftSession builds a fresh session on the shared default store")
        assertTrue(Regex("""BankSession\([^)]*samplesInbox\)""").containsMatchIn(manager), "sessions are created with the samples inbox")
        assertFalse(Regex("""BankSession\([^)]*,\s*BankPlanStore\(\)""").containsMatchIn(manager), "no UI path creates a private plan store")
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

        // Redesign v0.8.0-beta.7: the BLE connection UI moved to My FM1 → Режимы (UnitScreens.kt).
        val screen = source("UnitScreens.kt")
        assertTrue(screen.contains("\"Bluetooth MIDI\""), "BLE section in My FM1 modes UI")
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

    @Test fun drumsEdgeIsTheDefaultPatternGeneratorAndMagentaIsLegacy() {
        val screen = source("ModelsScreen.kt")
        val manager = source("AssistantManager.kt")
        val core = File("../core/src/jvmMain/kotlin/fm1/core/DrumsEdge.kt").readText()
        val store = File("../core/src/jvmMain/kotlin/fm1/core/MagentaPatterns.kt").readText()
        val lab = File("../core/src/jvmMain/kotlin/fm1/core/AssistantModelLab.kt").readText()

        // Drums Edge (2026) is the default, on-device panel and sits ABOVE the legacy Magenta panel.
        val deIdx = screen.indexOf("Drums Edge (2026, on-device)")
        val mgIdx = screen.indexOf("Magenta 1 — legacy (2021)")
        assertTrue(deIdx >= 0, "Drums Edge panel exists")
        assertTrue(mgIdx > deIdx, "Drums Edge panel is rendered before (above) the legacy Magenta panel")
        assertTrue(screen.contains("Apache-2.0") && screen.contains("453 КБ") && screen.contains("GRU 192"), "model facts and licence are on the panel")
        assertTrue(screen.contains("PCG64"), "the UI explains the deterministic numpy PCG64 seed")
        assertTrue(screen.contains("DrumsEdge.STYLES"), "style chips come from DrumsEdge.STYLES")
        for (s in DrumsEdge.STYLES) assertTrue(screen.contains("\"$s\"") || screen.contains(s), "style $s reachable in UI")
        assertTrue(screen.contains("valueRange = 60f..200f"), "bpm slider 60..200")
        assertTrue(screen.contains("valueRange = 0.1f..2f"), "heat slider 0.1..2.0 like the core/manual")
        assertTrue(screen.contains("Fill (сбивка)") && screen.contains("без филла"), "fill toggle present")
        assertTrue(screen.contains("1..DrumsEdge.GENERATED_BARS"), "bar chips 1..2")
        assertTrue(screen.contains("Seed (PCG64)") && screen.contains("Случайный"), "seed field and random button")
        assertTrue(screen.contains("Сгенерировать"), "generate button")
        assertTrue(screen.contains("vm.assistant.generateDrumsEdgePattern("), "generate calls the manager")
        assertTrue(screen.contains("for (c in DrumsEdge.CLASSES)"), "9x16 grid iterates DrumsEdge.CLASSES")
        assertTrue(screen.contains("0 until DrumsEdge.STEPS_PER_BAR"), "grid has 16 step columns")
        assertTrue(screen.contains("Маски 9 классов × 16 шагов"), "grid is described as 9x16")
        assertTrue(screen.contains("for (t in 0..7)"), "track selector covers T1..T8")
        assertTrue(screen.contains("vm.assistant.setDrumsEdgeTrack("), "track choice goes to the manager")
        assertTrue(screen.contains("vm.assistant.applyDrumsEdgePattern("), "plan/apply calls the manager")
        assertTrue(screen.contains("Применить к треку T"), "apply button names the track")
        assertTrue(screen.contains("Применить паттерн Drums Edge к треку T"), "apply confirm dialog exists")
        assertTrue(screen.contains("перечитает шаги"), "confirm dialog mentions the readback")
        // TinyAudio/SA3 sections untouched.
        assertTrue(screen.contains("TinyAudio-MF / Stable Audio 3") && screen.contains("Сгенерировать WAV"), "texture panel intact")
        assertTrue(screen.contains("drums_2bar_lokl_small (2018)") && screen.contains("не MIDI-генератор"), "Magenta legacy note intact")

        // Manager wiring: pure on-device generation + store (drumsedge-<uuid>) + existing fm1_template_apply path.
        assertTrue(manager.contains("fun generateDrumsEdgePattern("), "manager generateDrumsEdgePattern exists")
        assertTrue(manager.contains("AssistantModelLab.generateDrumsEdgePattern("), "manager calls the core lab generator")
        assertTrue(manager.contains("fun setDrumsEdgeTrack("), "manager setDrumsEdgeTrack exists")
        assertTrue(manager.contains("fun applyDrumsEdgePattern("), "manager applyDrumsEdgePattern exists")
        assertTrue(manager.contains("AssistantModelLab.applyPattern(set, template = p.id, confirm = confirm, trk = track)"), "apply reuses fm1_template_apply via the core lab helper")
        assertTrue(manager.contains("drumsEdgePattern") && manager.contains("drumsEdgeBusy") && manager.contains("drumsEdgeApplyPlan") && manager.contains("drumsEdgeError"), "Drums Edge state is in the manager state")
        assertTrue(manager.contains("patternStore.load(id)"), "generated Drums Edge pattern is read back from the store")
        assertTrue(manager.contains("DrumsEdge.BPM_MIN") && manager.contains("DrumsEdge.HEAT_MIN"), "manager enforces the core limits")
        assertTrue(lab.contains("DrumsEdge.generate("), "lab calls the on-device generator")
        val genTools = File("../core/src/jvmMain/kotlin/fm1/core/AssistantPatternGenTools.kt").readText()
        assertTrue(lab.contains("DrumsEdgePatterns.save(") && genTools.contains("set.patternStore.newDrumsEdgeId()"), "patterns are stored with the drumsedge-<uuid> prefix")
        assertTrue(lab.contains("DrumsEdgePatterns.save(") && genTools.contains("put(\"engine\", \"drumsedge\")"), "stored JSON marks the engine")
        assertTrue(lab.contains("DrumsEdgePatterns.save(") && genTools.contains("putJsonObject(\"velocities\")") && genTools.contains("putJsonObject(\"lateness\")") && genTools.contains("putJsonObject(\"masks32\")"), "JSON carries velocity, microtiming and 32-step masks")

        // Core port: no network/WebView, bundled model in jvmMain resources, PCG64 + SeedSequence port.
        assertTrue(core.contains("class DrumsEdgeRng"), "RNG port exists")
        assertTrue(core.contains("seedSequence") && core.contains("PCG64"), "numpy SeedSequence + PCG64 port")
        assertTrue(core.contains("fun generate(") && core.contains("fun play("), "generate/play API exists")
        assertTrue(core.contains("RESOURCE_PATH = \"drums_edge/drums.bin\""), "model loaded from classpath resource")
        val coreCode = core.lines().filterNot { it.trimStart().startsWith("*") || it.trimStart().startsWith("//") }.joinToString("\n")
        assertFalse(coreCode.contains("java.net.") || coreCode.contains("HttpClient") || coreCode.contains("WebView") || coreCode.contains("Socket"), "Drums Edge is offline and has no WebView")
        val model = File("../core/src/jvmMain/resources/drums_edge/drums.bin")
        assertTrue(model.isFile && model.length() == 453_380L, "drums.bin (453 380 bytes) is bundled as a core resource (inside the APK)")
        assertTrue(store.contains("(magenta|drumsedge)-"), "GeneratedPatternStore accepts drumsedge- ids")
        assertTrue(store.contains("newDrumsEdgeId"), "store has a drumsedge id factory")

        // NOTICE: OptimAI Drums Edge Apache-2.0 + Groove MIDI Dataset CC BY 4.0 attribution; Magenta stays.
        val notice = File("../NOTICE.md").readText()
        assertTrue(notice.contains("OptimAI Drums Edge"), "NOTICE names OptimAI Drums Edge")
        assertTrue(notice.contains("Apache-2.0") && notice.contains("huggingface.co/optimainetwork/OptimAI-Drums-Edge"), "NOTICE has licence and source")
        assertTrue(notice.contains("453 380") && notice.contains("4f1a18679d81de5937037cdf87c0526f29490fdd1a418a1bda40075880f11ac3"), "NOTICE has size and SHA-256")
        assertTrue(notice.contains("Groove MIDI Dataset") && notice.contains("CC BY 4.0"), "NOTICE credits the Groove MIDI Dataset (CC BY 4.0)")
        assertTrue(notice.contains("Magenta.js") && notice.contains("drums_2bar_lokl_small"), "Magenta stays in NOTICE as legacy")
        assertTrue(File("../app/src/main/assets/licenses/Apache-2.0-OptimAI-Drums-Edge.txt").isFile, "Apache-2.0 licence text for Drums Edge is bundled")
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