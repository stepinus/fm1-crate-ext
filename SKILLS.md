---
name: fm1-crate
description: Work on FM-1 Crate, the native Android app that browses, previews and installs firmwares for the M-VAVE FM-1. Use it to change screens, filters, the collection or its sync, the install flow, the in-app preview, or to make a release.
---

# Working on FM-1 Crate

## Where things are

| Path | What |
|---|---|
| `core/` | Pure Kotlin for JVM and JavaScript (`commonMain`), files and HTTP in `jvmMain`. Everything that can be tested without a phone |
| `core/…/UpdateSession.kt`, `Switcher.kt` | Writing firmware: two steps per write, and custom → V15 → custom |
| `core/…/Preflight.kt` | What blocks an install and what only warns |
| `core/…/Catalog.kt` | The hub's list, and verified downloads |
| `core/…/Discover.kt` | Orders, filters, sharing. Add a `Sort` or `Trait` here and it shows up in the app |
| `core/…/Library.kt` | Wishlist, queue, ratings, notes, history, and merging two copies |
| `core/…/Manual.kt`, `ManualStore.kt`, `ManualTools.kt` | Manual wiki (LOOM-8/SHRUB/FM-1): parser, `manual_outline`/`manual_read`/`manual_search`, session read cache, prompt outline, citation check; remote-first loader (remote → disk cache → bundled APK) |
| `app/src/main/assets/manuals/` + `tools/manuals/build_manuals.py` | The manual markdown wiki (`index.json` + `<id>.md`) and the generator that rebuilds it from `tools/manuals/sources/` |
| `core/…/ToolSafety.kt` | Tool classes (read/reversible/destructive), «План → Подтвердить» card, `SafetySnapshot` + rollback, reachability/profile messages |
| `core/src/sim/` | A simulated FM-1, for tests and for debug builds on an Android emulator |
| `emu/` | Rust: fm1-emu behind a small JNI API |
| `app/…/CrateViewModel.kt` | All state |
| `app/…/Installer.kt` | The phone's side of an install: storage, wake lock, notification |
| `app/…/*Screen*.kt` | Compose screens, Material 3 Expressive |

| `core/…/Install.kt` | The whole install as states, for every platform. The app side is an `InstallHost` |
| `web/` | The web version: Kotlin with Compose HTML. `State.kt` has all state, `WebMidi.kt` the port |
| `desktop/` | Electron around the web version. `main.js` does what a page may not: GitHub, the hub's account, the sync file |
| `/home/spark/Projects/fm1-assistant-vision.md` | Внешний (не в git) документ: целевое видение fm1-assistant (LOOM-8/Ravel/SHRUB, ограничения) |
| `/home/spark/Projects/fm1-assistant-roadmap.md` | Внешний (не в git) документ: аджайл-роадмап по бета-этапам |

Отдельного `AGENTS.md` в репозитории нет: его запись заблокирована защитой
agent-instruction файлов; краткие правила — здесь и в README.

## Rules that protect someone's synth

- Never write a package whose SHA-256 does not match the list. "Back to official" accepts one pinned hash.
- Never go from custom to custom directly. Keep the V15 step.
- An install runs in `AppScope`, with a foreground service and a wake lock. Leaving a screen must not stop it.
- History records only what the unit itself reported after the write.
- Only one user of the MIDI port at a time. Do not probe while a write runs.
- A change to the protocol needs a test against `MockFm1`, and a note that it is untested on hardware until someone tried it.

## Rules from others

- The Firmware Hub: read `catalog.json` at most once a day, keep the credit with a working link, and download packages from the makers' releases, not from the hub.
- Respect `externalInstall` and `linkOnly`: open the maker's page instead.
- GitHub's API allows 60 requests an hour without an account. The release page comes first, the API is the fallback.
- GPL-3.0-only. New third-party parts go in `NOTICE.md`.

## Sync

Each field of each firmware is a value with a time. The newest wins, and a removal is an empty value, so it survives a merge.
Merging must give the same result in any order. A sync file that cannot be read is never overwritten.

## The hub account

`HubAccount.kt` uses the hub page's own `/api/`. It is not documented for apps and can change: fail softly, and never sign someone out on a server error.
Favourites are compared with what both sides held after the last sync. Hidden firmwares only come in: passing on one in Dig must not hide it on the website.
Never send ratings or notes without a press on Send. The hub removes ratings that are not given by people.

## Recording

`Recorder.kt` gets samples and pictures from the emulator's audio thread, which must never wait for it. Times are sample counts, not clocks.
If the phone's video encoder fails, the WAV is still kept. Leaving the preview or the app ends the recording.

## Preview

The audio thread owns the emulated machine and paces it. Input and the picture have their own locks, so the UI never waits for it.
`cd emu && cargo run --release --example bench -- file.fwsc 120` reports how much faster than real time a firmware runs.

## Assistant manuals and safe control

- Manuals are data, not code: edit the sources, run `python3 tools/manuals/build_manuals.py`, commit the generated `app/src/main/assets/manuals/` with the sources. Bump `version` in `index.json` and the file's front-matter whenever the text changes; the app only accepts a remote manual that is not older than the bundled one.
- `section_id`s are a public contract (`[LOOM-8 guide → MIDI]` links, `manual_read` calls). Renaming a heading needs an alias in the generated front-matter so old ids keep resolving; `ManualWikiTest` fails on duplicate ids or dangling aliases.
- Never put full manual sections into the system prompt: only the compact outline (`ManualPrompt`). Sections are fetched with the tools, and the offline citation check (`ManualCitations`) marks an answer «нет опоры в мануале» when a quoted phrase is not literally in the cited section.
- A new tool that changes FM-1 state must be declared `DESTRUCTIVE` (and handled in `ToolSafety.wouldMutate`/`targets`) or shown non-mutating: `ToolSafetyTest` requires the destructive set to equal the tools that are held behind the confirm card, so an unclassified mutating tool fails the tests. Read/reversible tools run immediately.
- On a destructive call the gate takes a `SafetySnapshot` (transport/tempo/scene/selection/patterns/params) before anything changes; rollback re-applies it and must say honestly what it cannot restore (pattern step data, the bank, `.loom8` slot contents). Do not claim a restore the protocol cannot do.
- Add new tool names to the registry expectations in `AssistantManualTest` (count) and `AssistantToolsTest`/`AssistantAgentTest` lists; add manual eval questions to `core/src/jvmTest/resources/manuals/eval.json` (they must cite an existing section and contain their keywords).
- Stand runbook: `docs/EMULATOR_TESTING.md` (Cuttlefish + BLE-MIDI bridge + `fm1-live`). Host-emulator e2e against the firmware's own C code: `FM1_HOST_EMU=/home/spark/Projects/fm1-host-scenarios/loom_host_serve ./gradlew :core:jvmTest --tests 'fm1.core.Stage1HostE2eTest'` (report in `build/stage1-e2e-run/report.txt`).

## LOOM-8 AI v1 fork (stage 5, beta.12; stage 6, beta.13)

- **Separate SysEx namespace:** `F0 7D 4C 41 <ver=01> <op> <req> [payload] F7` («LA»), never over BLE. Spec: `docs/ai-protocol-v1.md` (app repo and `loom8-fw-build`). LCP only gains `LCP_CAP_AI = 1<<9` (`LCP_CAP_ALL = 0x3FF`); LCP 68 tools untouched.
- **Firmware fork:** `/home/spark/Projects/loom8-fw-build`, branch `feat/ai-v1`, `app/ai.c` (included from `app/app.c` after `controller.c`; `app_sysex()` = `ctl_sysex() || ai_sysex() || smp_frame()`). Builds: `./build.sh --release 0.47-ai1` (FM-1, copex on) and `FM1B_OPEN_CFLAGS=-faddrsig ./build.sh --release 0.47-ai1emu` (emulator, copex off — do **not** pass `-DFM_COPEX=0`, `#if defined(FM_COPEX)` would still compile it in). Host companion build for e2e: `FM1B_COMPANION=1 ./build.sh --host`.
- **Ops:** `CAPS` 0x01 (ver, ops bits, fw 0.47, build 2 = stage 6, limits 128 events / 16 chunk / 16 bars / 8 undo), `APPEND PHRASE` 0x02 (chunked 16 events per 4-byte record `pos_lo, pos_hi, note_key, velocity`; `trk=0x7F` = active; `flags bit0` = next-bar align; drum `note_key` is the internal kit key 1..11, **not** a GM pitch), `UNDO LAST` 0x03 (in-RAM stack of 8, clears range + restores `len_put`), `TRACK INFO` 0x04 (read-only: len/phrases/active trk/slot/AI v1/build), `GET PHRASE` 0x05 (stage 6, build 2: payload `trk, start_lo, start_hi, max_ev`; reply 0x45 `req, status, trk, pat, drum, len_lo, len_hi, phrases, start_lo, start_hi, next_lo, next_hi, done, ev_count, tempo, key_scale` + `ev_count*4` events; `max_ev` 1..9; `key_scale = brain_key<<4 | brain_scale`). Errors `0x7F`: 0 OK, 1 BUSY, 2 NO_SPACE, 3 UNSUPPORTED, 4 RANGE, 5 FORMAT, 6 STATE, 7 NOTFOUND.
- **Stage 6 (beta.13) continuation:** `LoopContinuation.kt` (`LoopMode` continuation/variation/new, `LoopContext`, `LoopDiff`, `effectiveSeed`, `toLoop`, `LoopPair`, `savePair`/`pairs`/`pairLoops`, `lastLoopOrNull`), `kitPitch` (inverse of `drumKitKey`). Tools: `fm1_ai_get_phrase` (READ; GET PHRASE → context, else library/.mid fallback with `fallback:true`), `fm1_ai_ab_diff` (READ; saved pair → diff «что изменилось»), `fm1_ai_develop` (DESTRUCTIVE: explicit `mode` + explicit `model`; plan → card → APPEND; `target=mid|library` is non-mutating). Registry 90 → 93. UI: «Лупы (MIDI) → Развитие фразы» (mode/model/bars/seed/track, A/B buttons via `AudioTrack`, diff, «Записать в трек», pair list; `AssistantManager.developMidiLoop/playMidiDevAb/selectMidiDevPair/writeMidiDevToDevice`). Tests: `Stage6ContinuationTest`, `Stage6HostE2eTest` (`FM1_STAGE6_E2E_DIR`). Rebuild the host companion (`FM1B_COMPANION=1 ./build.sh --host`) before running the Stage 5/6 host e2e after any `app/ai.c` change.
- **Persistence:** appended steps are ordinary pattern data + `len_put`; `mark_dirty()` lets the 3 s autosave and `.loom8` backup carry them. Per-track AI phrase counter lives in unused `proj.name[3..10]` (`name[0..2] = 'A','I',1`).
- **App codec/client:** `AiProtocol.kt` (frames, `parseReply`), `AiClient.kt` (`CAPS` 350 ms, per-request 450 ms; `append` chunks; `undo`; `caps`), `AssistantDevice.aiRequest` (default `AI_UNAVAILABLE`; `UsbOnlyGuard` → `BLE_AI_UNAVAILABLE`). `AssistantDeviceController.aiRequest` returns `BLE_AI_UNAVAILABLE` over BLE and defers while bank session is active. Stock LOOM-8 never answers `CAPS` → tools return `AI_FALLBACK_HINT` (template/raw MIDI) without hanging.
- **Tools (3, registry 87 → 90; +3 stage 6 tools → 93 in beta.13):** `fm1_ai_track_info` (READ), `fm1_ai_append` (DESTRUCTIVE; plan without `confirm`, card with track/old→new length/source; `confirm=true` runs chunks; `SafetySnapshot(aiUndo=true)` makes «Откатить» send `UNDO LAST`), `fm1_ai_undo` (REVERSIBLE). `AiPhraseMapper.drumKitKey` maps GM pitches to kit keys 1..11; source is Drums Edge (`AiPhraseBuild`).
- **Fallback:** if `CAPS` times out/absent → explicit `fallback:true` with `AI_FALLBACK_HINT`; BLE → `BLE_AI_UNAVAILABLE`; x0x → `AI_UNAVAILABLE`. Never silently claim an append.
- **Emulator e2e:** `fm1-live --fwsc <0.47-ai1emu.fwsc> --usb --shot … --lcd-only` with `FM1_USB_SEND`; `tools/emulator/ai-v1-smoke.py` asserts CAPS/APPEND(16→32)/TRACK INFO/UNDO(16). Host e2e: `FM1_HOST_EMU=/home/spark/Projects/fm1-host-scenarios/loom_host_serve FM1_STAGE5_E2E_DIR=build/stage5-e2e-run ./gradlew :core:jvmTest --tests 'fm1.core.Stage5HostE2eTest'`. Host `--serve` needs `FM1B_COMPANION=1`; only `sx`/`run`/`quit` are accepted, extra commands use `HostEmuAssistantDevice.hostCommand`.
- **Still deferred:** MidiMus-GPT 2b; physical FM-1 + AI fork not tested; no BLE AI; emulator `--shot` does not flush `--flash` (project round-trip verified on host via `projsave/projnew/projpick`).

## LOOM-8 AI v2 live-assist (stage 7, beta.14)

- **AI v2 = same namespace, build 3:** `CAPS ops=0x03FF build=3`; new ops `0x06 ASSIST` (`trk, on, policy, bars`), `0x07 FEED` (`trk, slot, at_bar_lo/hi, policy, bars, total_lo/hi, chunk_idx, chunk_n, events…`, 16 events per chunk, 96 per phrase), `0x08 CLOCK` (22-byte state: flags, playing, bar, six, bar_six, bpm, pos, len, assist_trk, staged, missed, applied_slot, applied_bar, key_scale, phrases), `0x09 STOP` (soft), `0x0A UNDO_BATCH` (1..8, `0` = all). Replies `0x46..0x4A`. Spec: `docs/ai-protocol-v2.md` (both repos); `docs/ai-protocol-v1.md` stays valid for build 1/2. v1 ops must not change — `ai-v1-smoke.py` is the regression gate.
- **Firmware facts (`app/ai.c`):** `ai_poll()` is called at the end of `app_frame()` and `app_input_only()`; the boundary fires on the track pattern wrap (`pos == len-1` → `bar_at = bar + 1`, or the `pos == 0` fallback if the last step was missed). Both branches can fire for one wrap: guard with `ai_ast.at_end` (set on `pos == len-1`, cleared when `0 < pos < len-1`, reset on assist off/stop) — without it every wrap yields a spurious second boundary (`missed` explodes, queued phrases apply one bar early). Slots: 4 (`AI_ASSIST_SLOTS`), `at_bar <= bar_at` picks the nearest ready one; empty → `starved = 1, missed++`, the pattern stays (phone dropout = the last valid phrase keeps playing). `ai_ast.last_pos`/`have_pos` are the boundary memory; `ai_bar_now()` uses `step_tick - 1`.
- **Firmware builds:** `AC79_SDK=/home/spark/tools/ac79-sdk ./build.sh --release 0.47-ai1` (stays copex on), `AC79_SDK=… FM1B_OPEN_CFLAGS=-faddrsig ./build.sh --release 0.47-ai1emu` (copex off), host companion `FM1B_COMPANION=1 ./build.sh --host` → `app/build/host/loom_host` (copy to `/home/spark/Projects/fm1-host-scenarios/loom_host_serve_stage7`). Always `git checkout firmware.json` after building. `.fwsc` names/checksums go into CHANGELOG/roadmap.
- **App engine (`core/src/jvmMain/kotlin/fm1/core/LiveAssist.kt`):** `LiveAssistConfig(trk, modelId, mode, bars, ahead, policy)`, `LiveAssistStatus` (`on, staged, queued, generated, applied, dropped, lag, lag_count, missed, bar, next_bar, applied_slot/bar`), `LiveAssistService` (scope `work` in `AssistantManager`; `start/stop/setModel/undoBatch/close/pump`). Pump on every `CLOCK`: drop staged `atBar <= appliedBar`, generate while `staged < ahead` (`atBar = last + bars`), feed by chunks, on generator failure reuse the last phrase and count `dropped`. `lag` = CLOCK `starved` (honest, no latency numbers); `starved=false; lag=false` after a confirmed FEED. `stop()` is soft (slots dropped, pattern intact). `undoBatch(0..8)`: `UNDO_BATCH` if `caps.hasUndoBatch`, else loop `undo()`.
- **Tools/UI:** `fm1_ai_assist` (registry 93 → 94; DESTRUCTIVE; `start`/`model` need `confirm=true` → plan → card; `stop`/`undo` safe; `status` is READ-like) — `ToolSafety.wouldMutate` only for `action.start/model && confirm`, `targets` names the track/model/buffer; prompt scenarios: «включи live-assist на дорожке 2 Drums Edge», «выключи», «замени модель». `AssistantToolSet(…, liveAssist = service)` passes the long-lived service; `Stage7LiveAssistPanel` in `MidiLoopsSection.kt` + `AssistantUiState.liveAssist*` / `AssistantManager.startLiveAssist/stopLiveAssist/setLiveAssistModel/undoLiveAssistPhrases`.
- **Pitfall (Kotlin JSON):** `putJsonObject("live_assist") { statusJson(x) }` silently produces `{}` — `statusJson` is a standalone builder, so use `put("live_assist", statusJson(x))`. A unit test that only checks `ok` will not catch it; assert on nested fields.
- **Tests:** `Stage7LiveAssistTest` (fake v2 firmware: boundary-swap, 4-slot ring, starved/missed, STOP, UNDO batch, model change, lag, generator fallback — 9 tests), `Stage7HostE2eTest` (host binary: plan → card → confirm → live service → FEED → apply 16→32 → STOP), `Stage6HostE2eTest` expects build 3 / `ops=0x3FF`. Registry count 94 in `AssistantManualTest`, tool lists in `AssistantToolsTest`/`AssistantAgentTest`, `ToolSafetyTest.mutatingArgs` must list `fm1_ai_assist`. `AssistantManualTest.promptStaysCompact` (< 23000 chars total) fails if the prompt text grows without trimming elsewhere.
- **Emulator e2e:** `tools/emulator/ai-v2-smoke.py` (CAPS→ASSIST→FEED→CLOCK→apply len 32→TRACK INFO→STOP→UNDO BATCH, 16 PASS), `ai-v2-live-e2e.py` (16 bars: 8 phrases applied, `missed=0`, dropout `starved`, STOP, UNDO BATCH all/1, policy+model change; ~50 s real time), `ai-v2-load-report.py` (CPU/RSS report), `ai-v2-live-dump.py` (debug clock table). Host e2e env: `FM1_HOST_EMU=…/loom_host_serve_stage7 FM1_STAGE7_E2E_DIR=build/stage7-e2e-run`.
- **Timing facts for the emulator script:** `bar_start(b) = T0 + 1300 + (b-1)*2000` ms at 120 BPM with `T0=3000` (play sent at `T0+200`); with 1.5–3.5 s look-ahead the CLOCK `bar` reads `bar+1` relative to `bar_start`; a plan of phrases every 2 bars (`atBar = 1, 3, …, 15`) lands on applied bars `1, 4, 6, …, 16`.
- **Still deferred:** physical FM-1/S23 verification (Cuttlefish check of the new APK), MidiMus-GPT 2b loop repetition in assist, Ravel adapter, BLE AI (USB-only).

## Сцены перформанса (beta.16-experimental)

- **Экспериментальный релиз** (2 января 2027): только `app`/`core`, прошивка и AI-протокол не менялись. 4 таба, тёмная тема, 94 инструмента — без изменений. `versionCode 26`, `versionName 0.8.0-beta.16-experimental`.
- **Core:** `core/src/jvmMain/kotlin/fm1/core/PerformanceScene.kt` — `@Serializable PerformanceScene(name, trk 0..7, modelId, bars 2..4, ahead 1..3, policy replace|queue, style, bpm, heat, fill, seed, mode continuation|variation|new, prompt, loopId, pairId, libraryRef, loopParams: SceneLoopParams?)`, `validate(): String?` (неизвестная модель — честный отказ, без автоподмены), `toConfig(): LiveAssistConfig?`, `summary()/displayName(slot)`. `PerformanceScenes`: `MAX_SLOTS = 8`, `FILE_NAME = "performance-scenes.json"`, `emptySlots()`, `normalize()`, `matches(scene, current)`, `encode()`, `decode()` → `SceneDecode(ok, error, slots, migrated, skipped)` (битый/пустой/старый файл не роняет приложение). `PerformanceSceneStore(file)`: `load/save/put(slot, scene?)/delete(slot)/importJson(text)/exportJson()`, атомарная запись tmp → `Files.move(ATOMIC_MOVE)` с fallback; `SceneApplyModel.plan(slot, scene, assistOn, modelReady=true, connected=true, busy=false)` → `SceneApplyPlan(valid, error, requiresConfirm, steps, summary, notice, wasAssistOn, willRestartAssist, slot, name)`; шаги `STEP_ASSIST_STOP`/`STEP_APPLY_PARAMS`/`STEP_ASSIST_RESTART`; assist выкл → 1 шаг без подтверждения, assist вкл → `requiresConfirm=true` (мягкий STOP → параметры → перезапуск).
- **App:** `AssistantManager` — `performanceSceneStore = PerformanceSceneStore(File(app.filesDir, "assistant/performance-scenes.json"))`, поля состояния `performanceScenes/performanceSceneActive/performanceScenePending/performanceSceneMessage/performanceSceneError`, преф `perform_scene_active`; `currentPerformanceScene(name)`, `savePerformanceScene(slot, name?)`, `deletePerformanceScene(slot)`, `requestApplyPerformanceScene(slot)`, `confirmApplyPerformanceScene()`, `cancelApplyPerformanceScene()`; `exportPerformanceScenesToUri(uri)` (SAF `CreateDocument("application/json")`, `openOutputStream(uri, "wt")`), `importPerformanceScenesFromUri(uri)` (SAF `OpenDocument`, валидация до записи, заменяет все 8 слотов). Выполнение плана: мягкий STOP (`liveAssist.stop()`), запись всех live_assist_* параметров в state+prefs, восстановление `midiLoopCurrent`/пары (`selectMidiDevPair`) если ещё есть (иначе честная ошибка), `liveAssist.start(cfg)` с конфигом сцены; `midiMusModelReady` и связь проверяются до старта.
- **UI:** `PerformScreen.kt` — `PerformScenesPanel`: сетка 2×4 крупных тайлов (`heightIn(min = 60.dp)`), номер + имя + `summary()`, метки «активна» (StageOk) / «изменена» (StageWarn) / «= текущая»; `StageSmallButton` (`heightIn(min = 48.dp)`) «Сохранить в слот…» (AlertDialog: слот 1..8 + имя, пусто → «Сцена N»), «Применить», «Удалить» (подтверждение), «Экспорт»/«Импорт»; карточка плана при assist вкл («Подтвердить»/«Отмена»). Панель в портрете под тайлами и в ландшафте в левой колонке. `MidiLoopsSection.kt` — `Stage9ScenesPanel(vm)` внутри `Stage7LiveAssistPanel`: та же модель/план/SAF, кнопки ≥48 dp, метки «активна»/«изменена». Haptic/keepScreenOn/immersion/ландшафт не тронуты.
- **Тесты (+25 → 737):** `PerformanceSceneStoreTest` (8 слотов, перезапуск, битый/пустой/старый JSON, экспорт/импорт, все поля, детерминизм, валидация), `PerformanceSceneApplyTest` (план/подтверждение/мягкий STOP/перезапуск/отказы), `PerformanceSceneUiContractTest` (4 теста), host-e2e `Stage7HostE2eTest.sceneSaveChangeApplyStopRestartAgainstHostFirmware`.
- **Не сделано/остаток:** BLE auto-reconnect с backoff, «Поймать фразу» (#6), физический FM-1/S23 (тактильность, immersion, FGS при kill, SAF-пикеры на устройстве).

## Экран «Сцена» (Perform) + устойчивость сцены (beta.15-experimental)

- **Экспериментальный релиз после роадмапа** (2 января 2027): только `app`/`core`, прошивка и AI-протокол не менялись. 4 таба, тёмная тема, 94 инструмента — без изменений. `versionCode 25`, `versionName 0.8.0-beta.15-experimental`.
- **Core:** `core/src/jvmMain/kotlin/fm1/core/PerformModel.kt` — чистая модель: `PerformSegment` (`EMPTY/STAGED/QUEUED/PLAYING`), `PerformAction` (ASSIST/STOP/UNDO/PANIC/FM_PLAY/FM_STOP/LOOP_TOGGLE), `PerformTile`, `segments/segmentsOf/bufferCount`, `tiles`, `keepScreenOn`, `heartbeatLost` (3 с без CLOCK), `linkNotice`, `statusLine/transportLine/bufferLine`, `notificationTitle/notificationText`, `panicSteps/panicChannels/panicCcs`, `manualModels` (только `drumsedge`/`midimus-v2`), `view(...)` = всё, что показывает экран.
- **App UI:** `PerformScreen.kt` — полноэкранный тёмный (`StageBg #080A0D`), immersion (`WindowInsetsControllerCompat.hide(systemBars)` + transient bars by swipe, восстановление в `onDispose`), `BackHandler { vm.back() }`/«Выйти» → My FM1, ландшафт в 2 колонки (`LocalConfiguration`), тайлы ≥68 dp, 4 сегмента буфера, статус, `performHapticFeedback` (CONFIRM/VIRTUAL_KEY, без разрешений), `view.keepScreenOn = pv.keepScreenOn` (экран/assist/луп + преф). Вход: `My FM1 → Разделы → Сцена` (`vm.openPerform()`, `Screen.Perform` в `CrateViewModel.stack`, переключение на `Tab.MY_FM1` + `MyFm1Section.HOME`) и иконка в шапке `AssistantScreen`.
- **FGS/паника:** `Background.kt` — канал `assist` (`Notifications.ASSIST`), `AssistService` (specialUse, ID 9, `START_NOT_STICKY`), `ACTION_STOP`/`ACTION_PANIC`, `AssistActionReceiver`, `AssistRuntime.onStop/onPanic`. `AssistantManager` вызывает `AssistService.show` только при `st.on` в `svc.onUpdate`, иначе `stop`; `notificationStop()` = мягкий STOP + CC 123/120; `panicAll()` = мягкий STOP → отпускание нот лупа → CC 123/120 на 16 каналов (`performMessage`), последняя валидная фраза остаётся; `performFmPlay/performFmStop`; `close()` снимает колбэки и останавливает сервис. `liveAssistClockAt` обновляется при каждом пуше (heartbeat).
- **Параметры live-assist:** `AssistantUiState.liveAssistStyle/Bpm/Heat/Fill/Seed/Mode/Prompt`, сеттеры `setLiveAssist*` пишут prefs (`live_assist_*`, модель — `live_assist_model`), `liveAssistConfig()` прокидывает всё в `LiveAssistConfig`; `LiveAssistConfig.prompt` (дефолт `""`) доходит до `LoopContinuation.generate` и обоих `LoopContext`. UI — в `Stage7LiveAssistPanel` (`MidiLoopsSection.kt`): style-чипы `DrumsEdge.STYLES`, continuation/variation, fill, BPM/heat слайдеры, seed, промпт MidiMus.
- **Автоподключение:** `CrateViewModel.autoReconnectUsb` (преф `perform_auto_reconnect_usb`, по умолчанию выкл), `updateAutoReconnectUsb`, `onUsbAttached()`; `MainActivity.shared` ловит `UsbManager.ACTION_USB_DEVICE_ATTACHED`; переключатель в `MyFm1Modes`. BLE-реконнект с backoff — не сделан (остаток).
- **Тесты:** `PerformModelTest` 16, `PerformUiContractTest` 6 (строки исходников), `Stage7HostE2eTest.performScreenCommandsWorkAgainstHostFirmware` (ASSIST план→карточка→confirm, применение фразы, ПАНИКА CC 123/120 ×32, STOP, FM-1 PLAY/STOP; отчёт `core/build/stage7-e2e-run/report.txt`). Итого 712 `:core:jvmTest`. Команда: `FM1_HOST_EMU=/home/spark/Projects/fm1-host-scenarios/loom_host_serve_stage7 FM1_STAGE7_E2E_DIR=build/stage7-e2e-run ./gradlew :core:jvmTest --tests 'fm1.core.Stage7HostE2eTest'`.
- **Не сделано/остаток:** пресеты сцен (`PerformanceScene`, ТОП-2 отчёта), BLE auto-reconnect с backoff, проверка на физическом FM-1/S23 (реальная тактильность, immersion, FGS при kill процесса, Cuttlefish-прогон — см. `docs/e2e-stage7-beta14.md` как образец).

## SHRUB MIDI profile (stage 4, beta.11)

- Profile data lives in `core/src/commonMain/kotlin/fm1/core/ShrubProfile.kt`: `ShrubProfile.CC_MAP` (Appendix C, 70 rows, `cc(number)`, `find(name)`), `nrpn(param,value,channel)` (4 frames: CC 99/98 + CC 6/38; 411 params, 14-bit), `seqValue`/`seqOfValue` (CC 14: 0 OFF, 5..95), `drumValue`/`drumOfValue` (CC 15: 0 OFF, 10..80), `PRESET_MIN/MAX` 1..128, `GM_NOTES`/`DRUMS_EDGE_GM` (GM drum map of DRUM CH), `ShrubChannels` (in 1, drum 10, bass 2, out 1) and `LIMITS` (1 KB preset, no sample player, no user SysEx). `ShrubScale` is the scale snap helper.
- **MIDI only, no SHRUB fork, no user SysEx.** Never add SysEx or firmware-side hooks for SHRUB: everything goes over notes/CC/NRPN/PC/clock. `VirtualShrubBridge` (`core/src/jvmMain/.../VirtualShrubBridge.kt`) implements `AssistantDevice` as a stateful SHRUB and records any SysEx in `sysexLog` — tests assert it stays empty.
- **Profile gating.** `DeviceSnapshot.isShrub` / `ShrubProfile.isShrub` is true only when the snapshot firmware is `shrub` (`Fm1Firmware.SHRUB`, matched by USB name `shrub` in `FirmwareDetect`/`DeviceMatcher`, or set explicitly from UI «My FM1 → Режимы → Подключение → MIDI-профиль устройства»). Every `shrub_*` tool starts with `if (!ShrubProfile.isShrub(snap)) return ShrubProfile.wrongProfile(snap)` — on LOOM-8/x0x they answer `{ok:false,status:"wrong_profile",sent:false}` and send nothing (`ShrubStage4Test.shrubToolsAreRegisteredButInactiveOnLoom8AndSendNothing`).
- **Arrangement** in `ShrubArrangement.kt`: `ShrubArrangementBuilder.build(bars,bpm,key,scale,style,seed,channels)` → drums (Drums Edge → GM notes on DRUM CH), bass (BASS CH, overlap = slide, velocity > `BASS_ACCENT_VELOCITY` 100 = accent), chords (IN CH, in key). `ShrubArrangement.conflicts()`/`validate()` report channel conflicts; `fromLoop` remaps a `MidiLoop`; `events()`/`toLoop()` feed the player and `.mid` export.
- **Tools (10, registry 87 since beta.11):** `shrub_cc`, `shrub_nrpn`, `shrub_program`, `shrub_transport`, `shrub_seq_select`, `shrub_drum_pattern`, `shrub_macro`, `shrub_clock`, `shrub_listen`, `shrub_arrangement`. Safety: `shrub_listen` READ; CC/NRPN/PC/transport/seq/drum/macro/clock REVERSIBLE; `shrub_arrangement` DESTRUCTIVE with `wouldMutate` only for `action=record && confirm=true` (build/play/export are plans). `shrub_clock` only *reminds* about `SYNC DELAY` — never measure or set it.
- **Record into SHRUB:** `shrub_arrangement action=record confirm=true` → REC via CC 9 → play parts → REC off; remind «REC NOTES = ON» on the device; offline alternative `action=export` writes `.mid` for `IMPORT SEQ` (into `shrubDir` / temp). Phrases are bar-aligned.
- **UI:** empty assistant chat shows «Собрать 4-барный луп для SHRUB» and «Что сейчас на SHRUB…» when the SHRUB profile is active; the profile panel in «Режимы → Подключение» states the SHRUB limits.
- **Manual:** `AssistantManual.PROMPT` section 16 covers the SHRUB tools; keep `AssistantManual.PROMPT.length <= 19000` (the prompt budget is tight — trim other sections when adding text).
- **Tests:** `ShrubStage4Test` (14 tests). `DeviceProfileTest` expects `FirmwareFamily.SHRUB` + `canUseShrub` for a `SHRUB-1` port and `canUseShrub == false` for LOOM-8/x0x.
- **Still deferred:** MidiMus-GPT 2b; nothing above was verified on a physical FM-1/SHRUB (use `docs/EMULATOR_TESTING.md` + `VirtualShrubBridge`).

## Samples and kits pipeline (stage 3, beta.10)

- Core pieces live in `core/src/jvmMain/kotlin/fm1/core/Stage3Pipeline.kt`: `GeneratedPad`/`GeneratedKit` (model, seed, tags, loop, slices), `GeneratedLibrary` (`filesDir/generated/library/library.json` + `pads/*.wav`, atomic writes), `SampleEdits` (loop, slices 4/8/16, `slicePcm` audition, `regenerate` with the same seed), `PackPlanner.diff` (APPEND / REPLACE_SELECTED / REPLACE_ALL) and `GenerationQueue` (`filesDir/generated/queue.json`, one slot at a time, pause/resume/cancel, a RUNNING item is re-queued on load, no PCM kept in memory).
- App side (`AssistantManager.generatePack` / `generateTexturePack` / `generateKit` / `pausePack` / `resumePack` / `cancelPack`): every generated pad goes to the Samples inbox **and** the library; `PackService` (foreground, `specialUse`, channel `pack`) shows «Генерация пака: N из M»; `applyPackToDraft` shows the `PackPlanner` diff above the button. The pad editor is `PackPadEditor.kt` (loop fields + buttons, explicit 4/8/16 slice buttons, «▶ слайс N» audition, «Перегенерировать с тем же seed»); never make these gesture-only.
- «Сгенерировать кит» = queue 11 tinygroove pads (kick, snare, hat_closed, hat_open, clap, tom, conga, shaker, rim, cowbell, crash) → `applyPackToDraft()` → assign the 11 keys with `KitKeyChoice.user(slot)` (factory fills gaps) → `kitSave()` (bank commit → KIT_PUT → KIT_GET). The saved kit is recorded in the library.
- Chat tools: `fm1_sample_pack_generate` (1..32 slots, `applyToBank` only builds a bank plan — writing still needs `fm1_bank_commit(confirm=true)`), `fm1_kit_build` (DESTRUCTIVE, requires `confirm=true`, KIT_PUT + KIT_GET), `fm1_generated_library` (READ). Registry count in `AssistantManualTest` must match (90 since beta.12: +10 SHRUB, +3 AI v1 tools). `review_audio` takes `pack` + `limit` to review a whole pack via `reviewOne`.
- Tests without an FM-1: `VirtualFm1Bridge` (`core/src/jvmMain/.../VirtualFm1Bridge.kt`) implements `AssistantDevice` and answers the bank protocol (`F0 7D 46 4C`: INFO/SINFO/READ/ERASE/BEGIN/WRITE/HDR/END) and KIT_NAMES/KIT_GET/KIT_PUT in-process; `Stage3PipelineTest` covers the pipeline, queue persistence/pause/cancel, pack diff, loop/slices, slice audition, seed regeneration, library, chat tools and the 16+16 pad memory case.
- Manual section 15 stays short: `AssistantManual.PROMPT.length <= 19000` is enforced by `AssistantManualTest`.

## MIDI loops (stage 2, beta.9)

- One interface for loop models: `MidiLoopModel` (+ `MidiLoopCapabilities`) and the manual catalog `MidiLoopCatalog` in `core/src/jvmMain/kotlin/fm1/core/MidiLoopModels.kt`. Drums Edge = `DrumsEdgeLoopModel` (in APK, 2 bars tiled to 4/8); MidiMus-GPT v2 = `MidiMusGenerator` (ONNX KV-cache graph via `MidiMusRuntimeFactory`; Android implementation `MidiMusOnnxEngine.kt` in `app`).
- **Manual choice only**: never infer a model from the prompt, never add auto-selection, benchmarks or latency numbers to the UI (`catalogIsManualOnlyNoAutoSelection` guards the catalog). Chat tool `fm1_midi_loop_generate` requires `model` explicitly (`drumsedge` | `midimus-v2`).
- Model weights are not in the APK (they live in the repo, not in `assets/`): `MidiLoopCatalog.MIDIMUS_ONNX_URL` is the raw file in the fork repo `models/midimus_v2_kv.onnx` on `dev` (`https://raw.githubusercontent.com/stepinus/fm1-crate-ext/dev/models/midimus_v2_kv.onnx`; `48 093 959 B`, sha256 `57b38f6accac5be3ee287ce8952214f6e624e12a0dce5d4bbe353bb3b8655124`), and `MidiMusModelStore` verifies size + SHA-256 before `ready()`. The old release asset `models-v1` was never uploaded (404) and stays only as `MIDIMUS_ONNX_FALLBACK_URL`, tried once after a failed primary download (cancellation is not retried). If the artifact changes, bump bytes, sha256 and URL together; never trust a download without the hash.
- One MIDI model in memory: the generator opens the runtime per generation and closes it in `finally`; the Android manager allows one loop generation at a time (`midiLoopBusy`) with progress + cancel. `MidiMusOnnxTest` (opt-in `FM1_MIDIMUS_ONNX=/path/midimus_v2_kv.onnx`) checks real inference, seed determinism and that the session is closed.
- Loop codec/library: `MidiLoop` + `MidiLoopOps` (SMF type 1, PPQ 480) and `MidiLoopLibrary` (`filesDir/assistant/midi-loops`, JSON + `.mid` per loop). Preview synth is `MidiLoopSynth` (44.1 kHz mono PCM, `AudioTrack` in `AssistantManager`). FM-1 playback is `MidiLoopSequencer` (note-off always sent in `NonCancellable`); UI entry points: `MidiLoopsSection.kt` in `ModelsScreen` (manual cards, params, piano roll, preview, library, `.mid` export via SAF or `files/exports`, import via SAF or `Android/data/<pkg>/files/import`, «Играть на FM-1» on channel 13/9/1). Drums Edge template apply still goes through `fm1_template_apply` (destructive confirm).
- Tests: `MidiLoopStage2Test` covers tokenizer/MIDI codec/seed determinism/capabilities/library persistence/import-export/chat tools/safety/no auto-selection/synth plus the model URLs and `MidiMusModelStore` raw→release fallback. Run the real-ONNX check locally with `FM1_MIDIMUS_ONNX=/home/spark/Projects/fm1-midi-models-research/outputs/midimus_v2_kv.onnx ./gradlew :core:jvmTest --tests 'fm1.core.MidiMusOnnxTest'`.
- MIDI-GPT `yellow_small` is still deferred (2b): needs its own ONNX export + tokenizer/grammar; do not list it in the UI until then.
- Chat tools/manual/tool-registry counts: 74 tools; `AssistantManualTest`, `AssistantToolsTest`, `AssistantAgentTest` pin them.

## Check a change

```sh
./gradlew :core:jvmTest :core:jsNodeTest
FM1_TEST_CATALOG=/path/to/catalog.json ./gradlew :core:jvmTest   # also against the real list
./gradlew :app:assembleDebug                                  # then try it on an emulator
```

## Release

1. Raise `versionCode` and `versionName` in `app/build.gradle.kts`, and add to `CHANGELOG.md`.
2. `./build-emu.sh && ./gradlew :core:jvmTest :app:assembleRelease`. The signing key is outside the repository, named in `signing.properties`.
3. Start the release APK once: it is minified, the debug build is not.
4. Tag `vX.Y.Z`, push it, and attach the APK and its `SHA256SUMS` to the GitHub release.
5. Say what was tested on a real FM-1 and what was not.

## Our F-Droid repository

After a release: `scripts/fdroid-repo.sh` builds the repository in a temporary folder, `scripts/fdroid-repo.sh --push` also puts it on `gh-pages`.
Its key is in `~/.config/fm1-crate/fdroid` and is another one than the APK's. Never commit either.

## The web and desktop versions

`./build-web-emu.sh` once, then `scripts/web.sh` builds, and `scripts/web.sh --push` puts it online. `cd desktop && npm ci && npm run dist` makes the desktop files.

- In Kotlin/JS, never read a field straight from a suspend call that returns `dynamic`: it does not wait. Give it a type first.
- Closing a MIDI port takes time. `WebMidi` waits for it before it opens one again.
- Test an install with a port of your own that answers like an FM-1. Playwright's `grantPermissions` for MIDI makes Chromium close the page: allow it in the profile.
- A page cannot reach GitHub's downloads or the hub's accounts, so it uses the hub's copies and has no sign-in.

The Desktop workflow builds for Windows, Linux and macOS and starts each once. Run it by hand to only try. On a tag `vX.Y.Z` it also adds the files and
`SHA256SUMS-desktop` to that GitHub release, or to a new draft when there is none. The version in `desktop/package.json` and `app/build.gradle.kts` must be the tag's.
The APK is not made there: its key stays on the maker's computer.

### SHRUB wire-level e2e (host, real MIDI bytes)

`scripts/shrub_midi_bridge.py` is a virtual SHRUB on an ALSA loopback (`Midi Through`) with a
hex-line TCP bridge; `core/src/jvmTest/kotlin/fm1/core/ShrubWireE2eTest.kt` drives the tools over it
(PC, CC 14/15/16, REC on/off, a 2-bar drums+bass+chords record pass on ch 10/2/1, clock-leader
48 ticks, asserts zero SysEx). Without `SHRUB_WIRE=1` the test skips. JDK 17 on Linux has no
javax.sound.midi ALSA provider, so the wire is a TCP socket to the Python bridge (which talks to the
real ALSA port); the bridge state file (`--state`) is the assertion surface.
