# fm1-assistant — FM-1 Crate Ext fork with backup, m-flasher, library and assistant

> **Renamed to `fm1-assistant`.** The fork has moved far enough from the original to get its own
> identity: the launcher label, header, About screen, notifications, assistant prompts and icon are
> now `fm1-assistant`. The Android `applicationId` (`com.toonvank.crate` / `.debug`) is **kept
> unchanged**, so builds install cleanly as an update over earlier releases. The new icon is an
> adaptive icon (API 26+) with a separate monochrome layer for themed icons on Android 13+.
>
> **This is a fork of [toonvank/fm1-crate](https://github.com/toonvank/fm1-crate).**
> The original is a great app; this fork adds the features I missed, mostly borrowed in spirit from
> [android-fm1-flasher](https://github.com/ekim-pl/android-fm1-flasher) and tuned for a unit used as a firmware library.

## What is different in this fork

- **USB backups on *My FM-1*.** *Make backup* reads the current firmware off a connected FM-1 into a `.fwsc` image on the phone. *My backups* lists the saved images (name, date, size, no cover — to save space) and writes a chosen one back.
- **m-flasher (m-bootloader) management.** *Write / Update m-flasher* reads the bootloader version from the unit and offers the newest `jvitkauskas/m-bootloader` release when the installed one is older (never downgrades).
- **Optional V15 step.** Going custom → custom can go directly once m-bootloader is present; the app remembers it was installed and skips the official V15 hop (a switch in Settings forces the old two-step route, and returning to stock V15 clears the flag).
- **Several catalog sources.** Besides The Firmware Hub, catalogs from Awesome FM-1, Mutant Cloud, Awesome third-party and user-added GitHub repositories can be enabled in *Sources*. Any newer version from another source is offered on the firmware card and in updates.
- **Discover stays clean.** Discover and Dig show only Firmware Hub cards that have a description, so extra sources never inject bare entries there.
- **Library instead of Queue.** The old *Queue* tab is a real **Library**: identical-size list or full-height cover cards, your own tags (`good 303`, `live`, `watch_later`, …) with filtering, and a confirmation dialog before removing a firmware. **Installing a firmware no longer removes it from the library** — it stays on the phone, with its tags, for as many times as you flash it.
- **Duplicate firmwares are merged.** Names with diacritics/spacing/case differences (e.g. `Anemoïa` vs `anemoia`) and identical SHA-256 are deduplicated; the Firmware Hub stays the canonical card, other spellings/sources become offers.
- **Small non-blocking loaders.** Inline progress lines and chips while checking updates, refreshing a source or updating a library item.
- **Full GitHub README viewer.** The README button opens a full-screen WebView with a bundled offline GFM renderer (marked + DOMPurify, no CDN): tables, `details`, task lists, HTML, inline and relative images, GitHub `user-attachments` videos and YouTube/Vimeo embeds with fullscreen playback. READMEs are fetched and cached when a firmware is downloaded, so the text opens offline.
- **Auto-updates and prefetch** for library items, with a background check, plus all the upstream fixes up to the fork point.
- **Tutor (скрыт из интерфейса, отложен на неопределённый срок).** Функция выключена в UI флагом `TUTOR_ENABLED = false` (кнопка в карточке прошивки, панели в «My FM-1» и Settings, маршрут `Screen.Tutor`); код, уроки и данные сохранены. Bundled step-by-step Russian lessons for x0x and official LOOM-8 v0.46 (LIVE, PRODUCTION, tour), loaded remote-first from `stepinus/fm1-crate-ext` with a disk cache and bundled fallback. On a physical FM-1 the firmware is selectable (x0x or LOOM-8): LOOM-8 uses the platform USB-MIDI `LC` remote for buttons/keys/encoders/MASTER and the `SR` screen-reader text, so menu-guard and "Выполнить за меня" really press the device's buttons.
- **Redesigned 4-tab shell (v0.8.0-beta.7).** Assistant · My FM1 · FW Hub · Settings. My FM1 shows the device card (LOOM-8 only, with firmware and USB/BLE transport) and sections Сэмплы (bank editor + stage-inbox + generator lab), Режимы (USB/BLE connect, screen mirror, assistant) and Бэкапы (flash backups, GitHub Gist, local JSON). FW Hub has Каталог / Сохранённые (library) / Аккаунт, shows public The Firmware Hub ratings and reviews (`/api/ratings`, `/api/ratings?fw=<id>`, cached, fail-soft, separate from GitHub stars) and lets records the hub cannot download (`linkOnly`, `externalInstall`, no package) get a locally picked `.fwsc` attached (`LocalFirmwareStore`) so they can be installed through the normal flow. Settings is a grouped list of sub-screens; dark theme is the default, Material You is optional. Device-dependent actions are gated by firmware × transport (`fm1.core.DeviceProfile`): offline preparation always works; bank/kit writes, `.loom8` restore, flashing and screen mirror need USB + LOOM-8; LCP/assistant/patterns also work over BLE. The match over USB/BLE on a physical FM-1 has not been verified on hardware yet — only the pure rules are unit-tested.
- **Manual-grounded assistant and safe control (v0.8.0-beta.8).** Manuals for LOOM-8 v0.46 (`charlesvestal/fm1-loom` `docs/MANUAL.md`), SHRUB v2.95 (`shrub.audio/guide`, including the Appendix C factory MIDI CC map) and FM-1 ship in the repository as a markdown wiki (`app/src/main/assets/manuals/`, `index.json` + `## Title {#section_id}` + `Summary:` + front-matter `version`/`tier`/`aliases`), generated by `python3 tools/manuals/build_manuals.py`. `fm1.core.ManualStore` loads them remote-first (raw `index.json` + `<id>.md` from the fork's `dev` branch) → validated (parses, id matches, version never older than bundled) → atomic disk cache → bundled APK fallback, so **updating a manual needs no APK rebuild** and section ids/`[LOOM-8 guide → MIDI]` links stay stable via aliases. The assistant gets only a compact outline in the system prompt and fetches sections with `fm1_manual_outline` / `fm1_manual_read` (paged, `has_more`, session LRU cache with a character budget) / `fm1_manual_search` (keyword/substring with snippets, no embeddings). Every `[manual → section]` citation is checked offline: a quoted phrase must literally occur in that section, otherwise the answer is marked «нет опоры в мануале» and the UI shows the sources it could verify. Tool calls are classified `READ` / `REVERSIBLE` / `DESTRUCTIVE` (`fm1.core.ToolSafety`): destructive ones (template apply with confirm, `fm1_bank_commit`, pattern clear/clone-overwrite/paste, scene clear/create, project save/load with overwrite, song edits, preset step, menu actions, `fm1_lcp_confirm`, midi record) never run directly — the assistant returns a «План → Подтвердить» card listing affected targets and the auto-snapshot taken first; after confirmation a «Откатить» button re-applies the snapshot over LCP (and says honestly what the snapshot cannot restore: pattern step data, the bank, `.loom8` slot contents). Reachability/profile refusals are honest: no device → «FM-1 не найден…», wrong firmware → profile message, BLE → bank/`.loom8` need USB. An eval set of 38 manual questions (`core/src/jvmTest/resources/manuals/eval.json`) checks section grounding and citation checking; an e2e scenario (`Stage1HostE2eTest`) runs the same path against the LOOM-8 host simulator (`loom_host_serve`). 607 JVM tests.
- **On-device MIDI loops with manual model choice (v0.8.0-beta.9).** New «Лупы (MIDI)» section in My FM1 → Генерация: the user picks a model by hand (cards with description, size, download status — **no auto-selection, no benchmark or latency numbers in the UI**), sets bars 2/4/8, BPM, key/scale, style or prompt, instrument/note count and seed, generates in the background with progress and cancel, and listens to a piano-roll preview (simple Kotlin synth + `AudioTrack`, loop toggle). **Drums Edge** stays the drum model (453 KB in APK, 2-bar pattern tiled to 4/8 bars, GM drums); **MidiMus-GPT v2** (melody + bass from a text prompt, Apache-2.0) runs on-device through an ONNX Runtime single-graph KV-cache export (`midimus_v2_kv.onnx`, 48 093 959 B, sha256 `57b38f6a…8655124`) that is **not in the APK** — it is downloaded on demand after the manual model choice into `filesDir/models/midimus-v2` with size + SHA-256 verification (needs ≥2× free space, cancelable) from the repo's `models/midimus_v2_kv.onnx` served raw (fork `dev` branch) — the beta.9 release asset `models-v1` was never created, see the beta.9.1 bullet; the Kotlin tokenizer mirrors the Python reference (`text_vocab.json`, 1262 tokens) and same seed + params reproduce identical MIDI. One model is in memory at a time: the ONNX session is closed right after generation. Loops live in a local library (JSON + `.mid`, survives restarts: name, seed, model, tags), export/import `.mid` (SAF or the app's export/import folders). **«Играть на FM-1»** sends the loop's notes over raw MIDI in tempo on channel 13 (LOOM-8 selected track), 9 (drums) or 1, looping until stopped, and always sends note-off on stop/cancel; it says honestly when the FM-1 isn't connected and that LOOM-8 Control must listen to MIDI input (USB-MIDI/BLE). Drums Edge is also applied through the existing `fm1_template_apply` path (destructive confirm). Chat tools `fm1_midi_loop_generate` / `fm1_midi_loop_play` / `fm1_midi_loop_stop` cover «сгенерируй 4-барный бит Drums Edge, 124 BPM, seed 42», «сгенерируй мелодию/бас MidiMus…», «сыграй это на FM-1», «останови»; `model` is required explicitly (`drumsedge` | `midimus-v2`), MidiMus without the downloaded model is an honest error. MIDI-GPT `yellow_small` (82.5 MB, gated, CC-BY-NC-4.0) is deferred to beta.9.1 (ONNX export + tokenizer grammar) and is not offered in the UI. 625 JVM tests.
- **MidiMus model hosted in the repo (v0.8.0-beta.9.1).** beta.9 pointed MidiMus-GPT v2 at the fork release asset `models-v1`, which was never created, so the download URL returned 404 and the model could not be fetched. The ONNX file is now committed to the fork as `models/midimus_v2_kv.onnx` (48 093 959 B, sha256 `57b38f6accac5be3ee287ce8952214f6e624e12a0dce5d4bbe353bb3b8655124`, `.gitattributes` marks `*.onnx binary`; **not** in the APK assets) and downloaded from **`https://raw.githubusercontent.com/stepinus/fm1-crate-ext/dev/models/midimus_v2_kv.onnx`** (`MidiLoopCatalog.MODELS_RAW_BASE` / `MIDIMUS_ONNX_URL`). The old release URL stays only as a one-shot fallback (`MIDIMUS_ONNX_FALLBACK_URL`, never retried on cancel). Size and SHA-256 checks are unchanged. MIDI-GPT `yellow_small` is deferred further. 625 JVM tests.
- **On-device samples and kits pipeline (v0.8.0-beta.10).** Stage 3 finishes the on-device sample/kit loop: **«Сгенерировать кит»** in Сэмплы → Кит makes 11 tinygroove pads (kick…crash, seed+i) through the shared queue, applies them to the draft with the current pack policy, assigns the 11 keys to those user samples (factory samples fill any gap) and saves the kit to K1..K8 (bank → KIT_PUT → KIT_GET). A pack holds up to 32 slots (16+16 appended; TinyAudio-MF textures via `generateTexturePack` join the same pack), every generated pad is stored in a local library (`filesDir/generated/library`: JSON + WAV copies; name, tags, model, seed, loop, slices; kits too) that survives restarts and can be re-filled with «В пак из библиотеки». Long generation is the norm: `GenerationQueue` in core runs one slot at a time, supports pause/resume/cancel, persists its state in `generated/queue.json`, re-queues an interrupted slot after an app restart and keeps the process alive with a `PackService` foreground notification («Генерация пака: N из M»); PCM is never held in memory. Before filling, a generated pad can be edited: loop start/end (fields + Loop 1/2, 1/4, Без loop), slices 4/8/16 as explicit buttons, per-slice audition («▶ слайс N») and «Перегенерировать с тем же seed». `PackPlanner` computes the diff before commit for APPEND / REPLACE_SELECTED / REPLACE_ALL (shown above «Применить пак к драфту») and reports «Готово: N из M». Chat tools `fm1_sample_pack_generate`, `fm1_kit_build` (DESTRUCTIVE, `confirm=true`, KIT_PUT + KIT_GET) and `fm1_generated_library` join the registry (74 → 77); `review_audio` reviews a whole pack (`pack`, `limit`). `VirtualFm1Bridge` in core speaks the bank protocol (`F0 7D 46 4C`) and KIT_NAMES/KIT_GET/KIT_PUT in-process so the pipeline is tested without an FM-1. 635 JVM tests. Not verified on a physical FM-1; MIDI-GPT `yellow_small` stays deferred.
- **LOOM-8 AI v1 protocol fork (v0.8.0-beta.12).** Stage 5 adds a minimal LOOM-8 firmware fork (branch `feat/ai-v1` in `/home/spark/Projects/loom8-fw-build`, custom `.fwsc` built with `./build.sh --release 0.47-ai1` / `0.47-ai1emu`) speaking a separate SysEx namespace `F0 7D 4C 41 <ver=01> <op> <req> … F7`: `CAPS` (version/ops/limits/`AI v1` build), chunked `APPEND PHRASE` (1..16 bars into the end of the active track, `trk=0x7F`, `flags bit0` = next-bar align, 16 events per frame), `UNDO LAST` (8-phrase RAM stack) and read-only `TRACK INFO`; errors carry codes (`BUSY`, `NO SPACE`, `UNSUPPORTED`, `RANGE`, `FORMAT`, `STATE`, `NOTFOUND`). Appended steps become ordinary project data (`.loom8`/autosave keep them; phrase counter in `proj.name[3..10]`). Spec: `docs/ai-protocol-v1.md` (both repos). Three new chat tools (registry 87 → 90): `fm1_ai_append` (DESTRUCTIVE, plan → «Подтвердить» card with track/old→new length/source; BLE answers `BLE_AI_UNAVAILABLE`; stock firmware falls back to template/raw MIDI with a message), `fm1_ai_track_info` (READ) and `fm1_ai_undo` (REVERSIBLE, UNDO LAST). USB-MIDI only. `fm1-live` runs the AI fork over USB (`tools/emulator/ai-v1-smoke.py`); 661 JVM tests (`AiProtocolTest`, `Stage5HostE2eTest`). Deferred: MidiMus-GPT 2b (`model=midimus-v2`); not verified on a physical FM-1; no BLE AI.
- **Continuation / развитие фраз (v0.8.0-beta.13).** Stage 6 extends the AI v1 fork with `GET PHRASE` (`0x05` → `0x45 PHRASE`, chunks of 1..9 flat events with length/counter, `tempo`, `key_scale`, `start→next`/`done`; `CAPS` is now `ops=0x001F build=2`, build-1 forks fall back honestly). App: `LoopContext` (notes on a 16th grid, BPM, key/scale, bars, channel, style, seed, kit keys 1..11), deterministic continuation (next 2..8 bars in the same context) vs variation (same length, edited notes) vs new loop — same input+seed → same result, explicit mode and explicit model (`drumsedge` | `midimus-v2`, no auto-selection, no benchmark/latency). Three new chat tools (registry 90 → 93): `fm1_ai_get_phrase` (READ; falls back to the last library loop/`.mid` with `fallback=true`), `fm1_ai_ab_diff` (READ: «что изменилось» — added/removed/shifted notes, length, seed) and `fm1_ai_develop` (DESTRUCTIVE: plan without `confirm` → card → `APPEND PHRASE`; `target=mid|library` writes `.mid` for IMPORT/SEQ or the library without touching the device). «Лупы (MIDI)» gains «Развитие фразы»: mode/model/bars/seed/track, A/B toggle with ▶ A / ▶ B local `AudioTrack` preview, piano-roll of the selected side, diff report, «Записать в трек (APPEND PHRASE)», saved pairs «исходник + развитие» in the loop library (survive restarts, click opens A/B + diff). 680 JVM tests (`Stage6ContinuationTest`, `Stage6HostE2eTest` on `loom_host`), `ai-v1-smoke.py` PASS incl. GET PHRASE, `fm1-live`/Cuttlefish e2e; physical FM-1 + AI fork still a debt; MidiMus-GPT 2b still deferred.
- **Live AI-assist дорожек (v0.8.0-beta.14).** Stage 7 adds the AI v2 live protocol to the LOOM-8 fork (`app/ai.c` build 3, `ops=0x03FF`, spec `docs/ai-protocol-v2.md`; v1 is unchanged): `ASSIST ON/OFF` (`0x06`→`0x46`: `trk, on, policy REPLACE|QUEUE, bars`), `FEED PHRASE` (`0x07`→`0x47`: a pre-generated phrase N bars ahead — slot 0..3, `at_bar`, policy, `bars`, events in chunks of 16, 96 events per phrase), `CLOCK/STATE` (`0x08`→`0x48`: flags playing/assist/starved/missed, transport bar and position, BPM, `assist_trk`, `staged`, `missed`, `applied_slot`, `applied_bar`, key/scale, AI phrase counter), `STOP` (`0x09`→`0x49`, soft: staged slots dropped, the track keeps its pattern) and `UNDO BATCH` (`0x0A`→`0x4A`: 1..8 last AI phrases, `0` = all). On a bar boundary (`ai_poll()` in `app_frame`) the firmware applies the nearest ready slot; with nothing staged `starved=1`, `missed++` and **the last valid phrase keeps playing** — a phone dropout or timeout never hangs the FM-1. Firmware builds `0.47-ai1` build `A4DEA9B1` (sha256 `eab0dd75…`) and `0.47-ai1emu` build `DFDB0FFF` (sha256 `4946f3ae…`). App: `LiveAssist.kt` — a long-lived `LiveAssistService` (look-ahead 1..3 phrases × 1..4 bars = 2..4 bar buffer), a phrase queue refilled from the FM-1 clock, fallback phrases on generator failure, retry of an unconfirmed FEED (jitter), live context for the model (last played phrase, key, style, a no-repeat window of the last N fingerprints, continuation/variation in a loop with a varying seed) and **manual** model choice (`drumsedge` | `midimus-v2`, no auto-selection/benchmarks); honest `lag`/`missed` («модель не успевает», no latency numbers), soft STOP keeps the last phrase, batched UNDO, app kill freezes the assist and the track keeps the last valid phrase, project/`.loom8` saving is ordinary project data. New chat tool `fm1_ai_assist` (registry 93 → 94, DESTRUCTIVE: `start`/`model` need `confirm=true` → plan → card; `stop`/`undo` safe; `status` reports buffer/queue/lag; BLE → `BLE_AI_UNAVAILABLE`), chat scenarios «включи live-assist на дорожке 2 Drums Edge», «выключи», «замени модель»; «Лупы (MIDI) → Live-assist» panel: per-track ON/OFF, manual model, phrases ahead, bars, policy, STOP, lag indicator, buffer/queue state, UNDO batch. 690 JVM tests (`Stage7LiveAssistTest` 9, `Stage7HostE2eTest` on `loom_host` build 3), `ai-v2-smoke.py` 16 PASS, `ai-v2-live-e2e.py` 16-bar run PASS, `ai-v1-smoke.py` no regression; physical FM-1/S23, MidiMus-GPT 2b and the Ravel adapter remain debts.
- **SHRUB MIDI profile (v0.8.0-beta.11).** Stage 4 adds the SHRUB profile as data, integrated over MIDI channels only (no SHRUB fork, no user SysEx): `ShrubProfile` holds the Appendix C factory CC map (70 CC), NRPN (411 parameters, 14-bit, generic by number), Program Change 1..128, clock/transport, the GM drum map of DRUM CH (kick 36/35, snare 38/40, clap 39, toms 41–48/50, hats 42/44/46, ride 51/53/59…), the channel setup (IN CH 1 / DRUM CH 10 / BASS CH 2 / OUT CH 1) and the documented limits (1 KB preset, no sample player). SHRUB is detected by a port that names itself SHRUB or picked explicitly in **My FM1 → Режимы → Подключение → MIDI-профиль устройства**; a LOOM-8 is never switched to SHRUB automatically and on LOOM-8/x0x the `shrub_*` tools answer `wrong_profile` without sending a single CC byte. Ten new chat tools (registry 77 → 87): `shrub_cc`, `shrub_nrpn`, `shrub_program`, `shrub_transport` (CC 8/9), `shrub_seq_select` (CC 14), `shrub_drum_pattern` (CC 15), `shrub_macro` (CC 16–19), `shrub_clock` (follow/leader; `SYNC DELAY` is only reminded), `shrub_listen` and `shrub_arrangement` (build/play/record/export): one `ShrubArrangement` maps Drums Edge → DRUM CH (GM map), the bass model → BASS CH (overlap = slide, velocity > 100 = accent) and chords in key → IN CH, checks channel conflicts and keeps phrases bar-aligned. Recording into SHRUB toggles REC (CC 9) while playing the parts into the selected track (REC NOTES = ON on the device) with `confirm=true`, or exports a `.mid` for `IMPORT SEQ` offline. `VirtualShrubBridge` emulates a SHRUB over `AssistantDevice` for tests and e2e. 650 JVM tests (new `ShrubStage4Test`, 14 tests; `ShrubWireE2eTest` wire-level e2e skipped without `SHRUB_WIRE=1`); the beta.10 `SourcesTest` flake is fixed (thread-safe parallel counter + two concurrency tests). Deferred: MidiMus-GPT 2b (`model=midimus-v2`). Not verified on a physical FM-1/SHRUB.
- **Assistant.** A chat tab backed by an OpenAI-compatible endpoint (RouterAI by default) that can control a connected FM-1 over the LOOM Control Protocol (LCP v1): buttons, keys, encoders, MASTER, PLAY/STOP, menu navigation and screen text, with chat history kept on the phone.
- **Samples tab and LOOM-8 sample bank.** A dedicated Samples tab reads the 32-slot bank and factory/wavetable entries, edits cells (move, remove, replace, Root/Quality/Loop/Bars/Slices) and writes the changed draft to a connected FM-1 over the bank protocol (plan → confirm → commit, guarded by the shared bank plan store). Pack application offers append, replace selected (`REPLACE_SELECTED`) or replace whole bank (`REPLACE_ALL`) policies with a diff preview. Quality: per-slot `Quality (rate)` in the slot editor plus a **global default for NEW slots** (Auto / 32000 / 22050 / 16000 / 11025, applied to imported files and generated pads, one switch for the whole pack; per-slot override still wins). The slot editor shows a **waveform canvas** with draggable loop start/end and slice-point markers (tap to add a point, Add/Remove slice buttons, even 4/8/16 slices; PCM is decoded from the bank's ADPCM/resampled in core `Waveform`), keeping the textual fields too. **«Сбросить изменения»** re-reads the bank from the FM-1 and rebuilds the draft from the fresh read; if the device is unavailable it says so honestly and falls back to the last read snapshot. Sample audio is bundled only as LOOM-8's official bank images (`assets/bank/factory_bank.bin` «Drums and instruments» and `breaks.bin`); user samples are not in the repository (see `NOTICE.md`). **Make a kit**: the Samples tab builds a drum kit of your own from LOOM-8's official `kitdata.json` (30 models, 17 factory sample names, 11 factory kits Loom…Twill): pick a start-from kit (factory or KIT_GET from the FM-1), name it (≤11 ASCII), set each of the 11 black keys to a drum model, a factory sample or a sample from the current bank (user number = 17 + own non-wavetable index), choose K1…K8, and «Сохранить кит» — the kit image is validated first, the changed bank is then committed (numbers follow the new order), then KIT_PUT writes the 343-byte kit image and KIT_GET reads it back (KIT_NAMES refreshes the K1…K8 names).
  - **Remaining differences from the official Samples web page** (everything else — packs, factory set, breaks, wavetables, global quality default, waveform loop/slice editor, discard re-read, Make a kit — is implemented): the Play button auditions the whole slot, not individual slices; the waveform editor is touch-first without keyboard/ARIA slice controls (the text slices field is still editable); even-slice buttons are 4/8/16 (32 points remain possible via the field); audio import goes through Android SAF + MediaCodec/AIFF decoding instead of browser drag-and-drop/OfflineAudioContext; the UI is Russian-only.
- **Audio review.** The assistant can analyse audio and review its own rendered output (`review_audio`), with an «Аудио модель» setting in Assistant.
- **LOOM-8 templates.** Five original `.loom8` single-project templates (`microhouse-groove`, `hypnotic-roller`, `dub-minimal`, `romanian-minimal`, `va-starter`) ship in the app; the assistant can restore one into slot 1 over USB-MIDI, leaving slots 2–3, presets and kits untouched.
- **Raw MIDI.** Notes, chords, CC, step recording and MIDI listening through a separate non-SysEx transport channel (`fm1_midi_note`, `fm1_midi_cc`, `fm1_midi_record_steps`, `fm1_midi_listen`); 74 assistant tools in total (68 + manual outline/read/search + `fm1_midi_loop_generate/play/stop`).
- **tinygroove sample generator and pack upload.** On-device ONNX drum/one-shot generation with 4×4 pads in the Samples tab; the pack accumulates up to 32 entries (16+16) and uploads to a connected FM-1 under the chosen pack policy.
- **Drums Edge (2026, on-device) — default pattern generator.** OptimAI Drums Edge (Apache-2.0) is ported to pure Kotlin (`DrumsEdge.kt`); its 453 KB `drums.bin` is bundled in the APK and generates 2 bars × 9 drums with velocity and microtiming, 8 styles (plus 14 more in the header), bpm/heat/fill/seed/bar. Deterministic numpy PCG64 seeds reproduce `example.py` bit-exactly. The Models tab shows Drums Edge first; patterns are stored as `drumsedge-<uuid>` and applied through `fm1_template_apply`.
- **Magenta.js patterns (legacy).** On-device MusicVAE `drums_2bar_lokl_small` pattern generation that can be applied as a template; kept below Drums Edge in the Models tab as legacy.
- **TinyAudio-MF textures (experimental) and Stable Audio 3 cloud.** Text-to-sound textures either on the phone (TinyAudio-MF ONNX) or via an external `sa3cpp` LAN/localhost server / `fal.ai` API.
- **Bluetooth MIDI (MVP).** Scan and connect an FM-1 over BLE MIDI with a reduced LCP profile. LCP control, notes/CC and pattern tools work over BLE; **`.loom8` restore and sample-bank operations require USB** (the firmware does not carry those frames over BLE).

APKs are built by GitHub Actions on every tag and attached to
[the Releases page](https://github.com/stepinus/fm1-crate-ext/releases). The APK is a debug-signed build with application id
`com.toonvank.crate.debug` (it installs alongside the original app).

The APK is roughly 122–127 MB because ONNX Runtime is bundled for on-device generation.
Generative models (tinygroove ~13.6 MB, Magenta MusicVAE checkpoint ~18.5 MB, TinyAudio-MF
~128 MB, MidiMus-GPT v2 ONNX ~48 MB) are **not** in the APK: they are downloaded on demand from their project pages into
app-private storage, and Stable Audio 3 is used only through an external service. The Drums Edge
drummer model (453 KB, Apache-2.0) IS bundled in the APK and works offline without any download.
Licences and model sources are listed in `NOTICE.md`.

## Upstream FM-1 Crate

<p>
<a href="https://github.com/stepinus/fm1-crate-ext/releases/latest"><img src="docs/badges/apk.png" height="56" alt="Download the APK"></a>
</p>

An app for finding, trying and installing community firmwares on the **M-VAVE FM-1**, and for keeping track of the ones you like.

<p>
<img src="docs/screenshots/discover.webp" width="24%" alt="Discover: trending and new firmwares with their pictures">
<img src="docs/screenshots/detail.webp" width="24%" alt="A firmware's page with Install, Try it, Wishlist and Queue">
<img src="docs/screenshots/preview.webp" width="24%" alt="A firmware running in the app, with its screen, knobs and keys">
<img src="docs/screenshots/queue.webp" width="24%" alt="The queue of firmwares to try next">
</p>
<p>
<img src="docs/screenshots/dig.webp" width="24%" alt="Dig: flipping through firmwares">
<img src="docs/screenshots/filters.webp" width="24%" alt="Filters and orders">
<img src="docs/screenshots/collection.webp" width="24%" alt="The wishlist">
</p>

Android 8 or newer, 64-bit. [Obtainium](https://github.com/ImranR98/Obtainium) and [ObtainX](https://github.com/bikram-agarwal/ObtainX) install Crate
from this page and tell you when there is a new version. Tap their button at the top on your phone, with the app installed. Both buttons use the same link.
For F-Droid, Crate has [its own repository](https://toonvank.github.io/fm1-crate/); it is not in the official one.

> **Early version.** Installing has been tested against a simulated FM-1, not yet on a real one. The install code comes from
> [FM-1 Conduit](https://github.com/shatteredeagle/fm1-conduit), whose author did test it on hardware. Back up your FM-1 first, and
> [tell us](https://github.com/toonvank/fm1-crate/issues) how it went.

## On Android, on a computer, or in the browser

| | Android | [Windows, Mac and Linux](https://github.com/toonvank/fm1-crate/releases/latest) | [Web](https://toonvank.github.io/fm1-crate/app/) |
|---|---|---|---|
| Discover, filters, Dig, wishlist, queue, ratings, notes | yes | yes | yes |
| Try a firmware, record it | yes | yes, also with the computer's keys | yes, also with the computer's keys |
| Install over USB | yes | yes | in Chrome, Edge or Firefox on a computer |
| Same collection on all devices | one file, by itself | the same file, by itself | save and open it yourself |
| Your account on The Firmware Hub | yes | yes | no, the hub does not allow it from other pages |

## What it does

- **Pictures everywhere.** Every firmware in the list has its card.
- **Try it before you install it.** *Try it* runs the real firmware on your phone, with its screen, sound, knobs and keys. No FM-1 needed.
- **Record it.** Press *Record* in a preview and play. You get a video of the firmware's screen with clean sound, and a WAV, ready to share. Up to 10 minutes.
- **Find something new.** Trending, recently updated, new on the hub, hot this week, hidden gems, busy makers. Filter by kind, editor, video,
  ambient, generative, not tried yet and more, and save your own combinations.
- **Dig.** Flip through firmwares you have not judged yet, like records in a crate.
- **Wishlist.** Hold any firmware to keep it. Share your list as text. Share a hub link or someone's list *to* Crate and it lands on yours.
- **Queue.** Line up what to try next and drag it into order. Queued firmwares download right away, so you can install them offline.
- **Collection.** Ratings, notes, favourites and a history of everything you installed. New versions of your favourites give a notification.
- **Sync without an account.** Your collection is one file in a place you choose. Changes from several devices are merged.

## Install a firmware

1. Connect the FM-1 to your phone with a USB **data** cable, and switch it on.
2. Pick a firmware and press **Install**. Crate shows what to watch out for before anything is written.
3. Leave the cable in until it says it is done.

Going from one custom firmware to another passes through the official V15 first. That takes two writes, and avoids the direct switch that has left units stuck.
**My FM-1 › Back to the official V15** takes you back at any time. If an install is cut off, leave the FM-1 on, reconnect, and press **Finish the install**.
If nothing finds your FM-1 any more, see the hub's [rescue guide](https://thefirmwarehub.com/tools/rescue/).

**Newer FM-1s:** units sold since autumn 2026 have another flash chip, and some firmwares do not save on it. Tell Crate which one you have
in Settings, and it refuses the ones that do not fit.

Some firmwares are installed from their maker's own page. Crate opens that page for you.

## Sync between devices

In **Settings**, choose *Create the file* and save it in a folder that syncs, such as Drive, Nextcloud or Syncthing. On the next device choose
*Open it* and pick the same file. Each change is merged by time, so a wish you add on one device and a note you write on another both stay.

## Your account on The Firmware Hub

Optional. In **Settings**, type your email address and then the code the hub mails you. From then on your **favourites** are the same in Crate and on
[thefirmwarehub.com](https://thefirmwarehub.com). Firmwares you hid there stay out of Dig. A rating goes to the hub only when you press *Send*.
The wishlist, queue and notes stay in Crate: the hub has no place for them.

## Privacy

No account needed, no analytics, no server of ours. If you sign in to the hub, your address goes to the hub and its session is kept on your phone only. The app connects to The Firmware Hub for the list and small pictures, and to GitHub for pictures and firmwares.

## Build it

You need JDK 17, the Android SDK (platform 36) with an NDK, and Rust.

```sh
./build-emu.sh                  # the emulator library, once
./gradlew :core:jvmTest         # protocol, safety rules, collection and sync
./gradlew :app:assembleDebug
```

On an Android emulator the debug build connects to a simulated FM-1, so you can go through a whole install without one.
For the full **Cuttlefish arm64 + BLE-MIDI FM-1** emulator rig (virtual BLE-MIDI peripheral
over netsim, `fm1-live` with LOOM-8, `enable-midi.sh`, ADB/APK/prefs steps and e2e checks),
see [docs/EMULATOR_TESTING.md](docs/EMULATOR_TESTING.md) (in Russian).
[SKILLS.md](SKILLS.md) explains the code for contributors and AI assistants.

The web and desktop versions:

```sh
./build-web-emu.sh && scripts/web.sh      # the web version, in web/build/dist/js/productionExecutable
cd desktop && npm ci && npm run dist      # the desktop version, in desktop/dist
```

## Credits

- Firmware list: [The Firmware Hub](https://thefirmwarehub.com) by zvenson, [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/), filtered and sorted by this app
- Install protocol: [FM-1 Conduit](https://github.com/shatteredeagle/fm1-conduit) by shatteredeagle, GPL-3.0
- Previews: [fm1-emu](https://github.com/joakimeriksson/fm1-emu) by Joakim Eriksson, MIT
- And everyone who makes firmwares for this little synth. Texts and pictures are theirs.

[GPL-3.0](LICENSE) · [Notices](NOTICE.md) · Not affiliated with M-VAVE. You install firmware at your own risk.
