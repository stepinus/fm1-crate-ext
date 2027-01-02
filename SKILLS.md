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
