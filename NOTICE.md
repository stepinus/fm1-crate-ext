# Notices

FM-1 Crate is licensed under the GNU General Public License v3.0 only (`LICENSE`). It comes without any warranty.
It is not affiliated with M-VAVE, The Firmware Hub or any firmware maker.

- **FM-1 Conduit** (c) 2026 shatteredeagle, GPL-3.0, https://github.com/shatteredeagle/fm1-conduit, commit `9f5865e`.
  `core/` started from its update protocol, package parser, safety checks, catalogue reader, journal and simulated FM-1
  (with their tests), and `MidiTransport.kt` from its MIDI transport. Changed in December 2026: downloads come from the
  makers' releases, more catalogue fields, app texts. `Discover.kt` and `Library.kt` are new.
- **fm1-emu** (c) 2026 Joakim Eriksson, MIT, https://github.com/joakimeriksson/fm1-emu, commit `e8efd2a`.
  Compiled into the app for the previews (`third_party/MIT-fm1-emu.txt`).
- **FM-1 Flasher** (c) 2026 ekim.pl@gmail.com, MIT, https://github.com/ekim-pl/android-fm1-flasher, commit `8ce6bda` (`third_party/MIT-fm1-flasher.txt`).
  Ported for ROM-mode backup and restore: bulk-only SCSI USB ROM transport, M-Flasher RAM loader 1.5,
  the ROM mode switch and restart commands, verified double read, same-device restore plan, factory-area protection
  and atomic backup storage (`RomFlash.kt`, `RomBackup.kt`, `BackupStore.kt`, `UsbRom.kt`, `RomBackupManager.kt`).
- **M-Flasher** (c) 2026 Julius Vitkauskas, MIT, https://github.com/jvitkauskas/m-flasher (`third_party/MIT-m-flasher.txt`, `third_party/m-flasher-NOTICE.txt`).
  Its loader images `mflr-loader-a.bin`, `mflr-loader-b.bin` and JieLi CDB/CRC/scramble primitives are included;
  the `fm1-uboot-*.boot` images are bundled unchanged for future use.
- **Space Grotesk** (c) 2020 The Space Grotesk Project Authors, SIL OFL 1.1 (`third_party/OFL-SpaceGrotesk.txt`).
  The web and desktop versions contain its WebAssembly build and its `worklet.js`, unchanged.
- **Unbounded** (c) 2022 The Unbounded Project Authors, SIL OFL 1.1 (`app/src/main/assets/licenses/OFL-Unbounded.txt`).
  Display face of the Android app and the tutor overlay, bundled as a variable font (`app/src/main/res/font/unbounded.ttf`).
- **Onest** (c) 2021 The Onest Project Authors, SIL OFL 1.1 (`app/src/main/assets/licenses/OFL-Onest.txt`).
  Text face of the Android app and the tutor overlay, bundled as a variable font (`app/src/main/res/font/onest.ttf`).
- **marked** (c) 2011-2025 Christopher Jeffrey and MarkedJS contributors, MIT, https://github.com/markedjs/marked
  v15.0.12 (`third_party/MIT-marked.txt`, `app/src/main/assets/readme/marked.min.js`). Renders firmware READMEs as GFM
  in the app's README viewer.
- **DOMPurify** (c) Cure53 and other contributors, Apache-2.0 / MPL-2.0, https://github.com/cure53/DOMPurify
  v3.3.1 (`third_party/Apache-2.0-DOMPurify.txt`, `app/src/main/assets/readme/purify.min.js`). Sanitizes the HTML
  the README viewer builds.
- **ONNX Runtime** (c) Microsoft Corporation, MIT, https://github.com/microsoft/onnxruntime
  (`com.microsoft.onnxruntime:onnxruntime-android`). Runs tinygroove on the phone (`TinyGrooveEngine.kt`).
- **tinygroove** (c) 2026 totomanov, MIT, https://github.com/totomanov/tinygroove.
  Model files (`flow.onnx`, `decoder.onnx`, `meta.json`) are NOT in the APK: the user downloads them on demand
  from the project's GitHub demo/models into `filesDir/models/tinygroove`.
- **Magenta.js / @magenta/music** (c) 2018 Google LLC and contributors, Apache-2.0,
  https://github.com/magenta/magenta-js, v1.23.1 (`app/src/main/assets/magenta/magentamusic.js`,
  `app/src/main/assets/licenses/Apache-2.0-Magenta.txt`). Runs the MusicVAE drums model (`MagentaPatternEngine.kt`).
  The MusicVAE checkpoint `drums_2bar_lokl_small` (Google Magenta, Apache-2.0, ~18.5 MB, 8 files) is NOT in the APK:
  the user downloads it on demand from Google Cloud Storage
  (`storage.googleapis.com/magentadata/js/checkpoints/music_vae/drums_2bar_lokl_small/`) into `filesDir/models/magenta`.
  Kept as legacy (2021 model / 2018 checkpoint) below the Drums Edge panel in the Models tab.
- **OptimAI Drums Edge** (c) 2026 OptimAI, Apache-2.0, https://huggingface.co/optimainetwork/OptimAI-Drums-Edge
  (HuggingFace, 2026-12-24). Model file `drums.bin` (453 380 bytes, SHA-256
  `4f1a18679d81de5937037cdf87c0526f29490fdd1a418a1bda40075880f11ac3`) IS bundled unchanged in the APK
  (`core/src/jvmMain/resources/drums_edge/drums.bin`) and runs fully on-device through the Kotlin port
  `DrumsEdge.kt` (no download, no network, no WebView). It learned from the **Groove MIDI Dataset** by Google
  Magenta (https://magenta.tensorflow.org/datasets/groove), licensed under CC BY 4.0
  (https://creativecommons.org/licenses/by/4.0/); no recording or MIDI file from the dataset is in this repository
  or the APK. Credit: Jon Gillick, Adam Roberts, Jesse Engel, Douglas Eck, and David Bamman,
  "Learning to Groove with Inverse Sequence Transformations", International Conference on Machine Learning (ICML), 2019.
  Licence text: `app/src/main/assets/licenses/Apache-2.0-OptimAI-Drums-Edge.txt`.
- **TinyAudio-MF (2 s int8 ONNX community export)** (c) 2026 junxiliu / TinyAudio (MIT), community export
  `emojiiii98/magekit-tinyaudio-mf-2s-webgpu-onnx` (MIT), https://huggingface.co/emojiiii98/magekit-tinyaudio-mf-2s-webgpu-onnx.
  Runs experimental on-device text-to-sound (`TinyAudioEngine.kt`, `TinyAudio.kt`, Ettin BPE tokenizer port from `tokenizer.json`, MIT).
  The three ONNX graphs, `tokenizer.json`, `tokenizer_config.json`, `special_tokens_map.json` and `pipeline.json` (~128.1 MB total)
  are NOT in the APK: the user downloads them on demand from Hugging Face into `filesDir/models/tinyaudio-mf2s`.
- **Stable Audio 3** weights (c) Stability AI, Stability AI Community License, https://huggingface.co/stabilityai/stable-audio-3.
  Used only through an external service (`sa3cpp` self-hosted server on the user's LAN/localhost, or the fal.ai hosted API).
  No Stability AI weights are shipped in the APK. A fal.ai API key, if entered by the user, is stored only in the device's
  private SharedPreferences, is masked in the UI, and is never written to the APK, logs or tool JSON.
- **LOOM-8 sample bank assets and sample tools** (c) 2026 Charles Vestal and LOOM-8 contributors,
  https://github.com/charlesvestal/loom8-fw-build. LOOM-8 is MPL-2.0 file by file (its acid engine and 909 kit
  models are GPL-3.0-only; the firmware as a whole is GPL-3.0-only; MPL-2.0 §3.3 permits this combination with
  GPL-3.0 code). FM-1 Crate's sample bank format, IMA ADPCM, WAV handling, resampler and wavetable generator are
  Kotlin ports written against its `app/web/samples/loom_samples.js`, `app/web/samples/kit.js` and
  `tools/sampleio.py` (MPL-2.0). The «Make a kit» editor (`KitImage.kt`, `KitClient.kt`, `KitMaker.kt`) is a Kotlin port
  of `app/web/samples/kit.js` (key layout, 343-byte kit images, KIT_NAMES/KIT_GET/KIT_PUT) and the kit part of
  `app/web/presets/presets.js`. Bundled unchanged: `app/src/main/assets/samples/kitdata.json` (14 123 B, SHA-256
  `d942d3b190e017b2562e40b7d81b379d689f6680b16b797c4d3f226c9196767f`, LOOM-8's `app/web/samples/kitdata.json`,
  MPL-2.0) — the kit layout/format constants, 30 drum models, 17 factory sample names and the 11 factory kit images
  (Loom, Nylon, Elastane, Wire, Burlap, Sequin, Frayed, Denim, Linen, Velvet, Twill) written from the firmware's
  `kitdata` command; the kits play the same factory set/breaks samples credited below.
  Bundled unchanged as bank images: `app/src/main/assets/bank/factory_bank.bin` (134 022 B, LOOM-8's
  «Drums and instruments», 13 factory entries: kick/snare/hat/clap from 9W9 — renders under MPL-2.0 with
  athousanddetails's permission, credited to **athousanddetails**; the closed hat and 909 cymbals from
  **ER-99** by Matthew Cieplak, GPL-3.0; piano/upright/strings/brass/flute/orch hit from **VSCO 2 CE**, CC0 1.0;
  `bowl` from hollandm's "Singing Bowl, long without reverb", freesound.org/s/573805, CC0 1.0; `sweep`/`vinyl`
  procedural from LOOM-8's `gen_samples.py`) and `app/src/main/assets/bank/breaks.bin` (90 548 B, 4 breaks:
  «The Classic», «Heat», «Choke», «Ecstasy» by **u/FCTRYBEATS**, shared on Reddit with full permission for
  commercial or personal use, https://www.reddit.com/r/Drumkits/comments/ovkpgs/comment/h7db0wl/).
  Licence texts and attribution: `app/src/main/assets/licenses/LOOM-8-NOTICE.txt`,
  `app/src/main/assets/licenses/MPL-2.0-LOOM-8.txt`.
- **Libraries:** AndroidX, Material 3, Kotlin, kotlinx, Compose (JetBrains), Coil and OkHttp, Apache-2.0. The jni crate, MIT / Apache-2.0.
  The desktop version contains Electron (MIT) and Chromium (BSD and others, see `LICENSES.chromium.html` next to the program).

Read while the app runs, not part of it:

- **Firmware list: The Firmware Hub – https://thefirmwarehub.com**, CC BY 4.0. Filtered and sorted by this app, read at most once a day.
- Card texts and pictures belong to the makers of the firmwares. The screenshots in `docs/` show some of them.
- Firmware packages come from their makers' releases, each under its own licence. A browser may not download those, so the web version reads
  the copies The Firmware Hub keeps for web pages. The official V15 is (c) M-VAVE, Apache-2.0,
  from https://github.com/m-vave/fm1_open.
