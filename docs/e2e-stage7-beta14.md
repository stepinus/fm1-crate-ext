# Stage 7 (beta.14) live-assist — e2e report

Дата: 2 января 2027. Версия: `0.8.0-beta.14` (versionCode 24).
Прошивка-форк: `loom8-fw-build` `feat/ai-v1` (AI v2, build 3) — `app/ai.c`, `app/app.c`.

## Что реально пройдено

### 1. Эмулятор `fm1-live` (`0.47-ai1emu.fwsc`, build `DFDB0FFF`, sha256 `4946f3ae…`)

- `python3 tools/emulator/ai-v1-smoke.py` — **exit 0**: регресс AI v1 не сломан
  (CAPS `ops=0x3FF build=3`, APPEND 16→32, UNDO 16, TRACK INFO, GET PHRASE).
- `python3 tools/emulator/ai-v2-smoke.py` — **exit 0, 16 PASS**: CAPS (`0x3FF`/build 3),
  `ASSIST ON` (`REPLACE`), `FEED PHRASE` (16 событий, слот 0), `CLOCK` (bar/pos/len/staged),
  применение на границе такта (len 16→32), `TRACK INFO`, `STOP` (was_on=1, len 32), `UNDO BATCH`
  (all → len 16).
- `python3 tools/emulator/ai-v2-live-e2e.py` — **exit 0, 17/17 PASS**, реальный 16-барный
  прогон (120 BPM, ~57 с музыкального времени, 8 фраз по 2 такта):
  - 8 × `FEED PHRASE` (слоты 0..3, `at_bar` 1,3,…,15; буфер до 2 фраз), `CLOCK` после каждой;
  - после 16 тактов: `phrases=8`, `len=32`, `staged=0`, `missed=0` (ни одной пропущенной
    границы за прогон);
  - **обрыв связи**: следующая граница без слота → `missed=1`, флаг `starved`, `len=32`,
    `phrases=8` — **играет последняя валидная фраза** (FM-1 не завис);
  - `STOP` мягкий: `was_on=1`, `staged=0`, `len=32` (паттерн на месте);
  - `UNDO BATCH` (count=0 → все 8): `undone=8`, `len=16`, `phrases=0`; затем `UNDO BATCH`
    (count=1) → `undone=1`, `len=16`;
  - смена политики на ходу (`ASSIST ON` с `QUEUE`) → `FEED` → применение на границе →
    `STOP` → `UNDO BATCH 1` → `len=16`.
- Нагрузка (`tools/emulator/ai-v2-load-report.py`): 9.57 с wall, 9.58 с CPU (100 % одного
  ядра), max RSS 142.9 MB, ~6× real-time. Полный отчёт — `docs/ai-v2-live-assist-load-report.md`.

### 2. Host-эмулятор (та же прошивка `app/ai.c`, `FM1B_COMPANION=1`, бинарь `loom_host_serve_stage7`)

- `Stage6HostE2eTest` — PASS: CAPS `ops=0x3FF build=3` → GET PHRASE → continuation →
  APPEND → TRACK INFO/GET PHRASE → A/B diff → UNDO (регресс этапа 6 на новой прошивке).
- `Stage7HostE2eTest` — PASS (0.54 с): `fm1_ai_assist action=start` без confirm → план без
  записи (len 16) → `confirm=true` → карточка «Подтвердить» → confirm → живой
  `LiveAssistService` на реальной прошивке: `play()` → генерация Drums Edge → `FEED PHRASE`
  (staged=2) → применение на границе (`applied=1`, `phrases=1`, len 16→32) → `STOP` (on=false,
  len 32 остаётся) → статус `caps.label = "AI v1 / build 3 (LOOM-8 0.47)"`.

### 3. Cuttlefish (Android 17, arm64, `127.0.0.1:6520`)

- `adb install -r app-debug.apk` (125 MB) — **Success** (на /data было 787 MB свободно;
  временные `tg_*.onnx` в `/data/local/tmp` оставлены, не мешают).
- Запуск `MainActivity` — без крашей (`pidof` живой, `topResumedActivity` — приложение,
  logcat без FATAL).
- UI «Сэмплы → Генерация → Лупы (MIDI) → Live-assist» отрисован и управляется:
  T1..T7 (T2 выбирается тапом — кнопка меняется на «▶ Включить live-assist T2»),
  модель вручную `Drums Edge` / `MidiMus-GPT v2 (не скачана)`, «Фраз впереди (буфер)»
  1×2 / 2×2 / 3×2 такта, «Длина фразы и политика» 2/3/4 такта + REPLACE/QUEUE (QUEUE
  переключается тапом), кнопки «▶ Включить live-assist TN», «UNDO AI-фраз», пояснение про
  STOP/UNDO/выключение.
- Тап «▶ Включить live-assist T2` без подключённого FM-1 → честная ошибка
  `not connected; call fm1_connect first` под кнопкой (без записи, без зависания).
- Скриншоты: `build/cf/05-live-error.png`, `06-queue-tap.png`, `07-live-tap.png` (не коммитятся).

### 4. JVM-тесты и сборки

- `./gradlew :core:cleanJvmTest :core:jvmTest :app:assembleDebug :core:compileKotlinJs` —
  **BUILD SUCCESSFUL**, **690 тестов**, 0 failures, 0 skipped (`Stage7LiveAssistTest` 9,
  `Stage7HostE2eTest` 1 — без `FM1_HOST_EMU` ранний выход, `AiProtocolTest` 10).
- Прошивка: `AC79_SDK=/home/spark/tools/ac79-sdk ./build.sh --release 0.47-ai1` →
  build `A4DEA9B1`, 723 732 Б, sha256 `eab0dd75…`; `FM1B_OPEN_CFLAGS=-faddrsig … 0.47-ai1emu`
  → build `DFDB0FFF`, sha256 `4946f3ae…`; `FM1B_COMPANION=1 ./build.sh --host` → EXIT 0.

## Что осталось на физический FM-1 / S23

- Прошивка `dist-ai-v2-fwsc-copex-on.fwsc` (build `A4DEA9B1`) на реальный FM-1: загрузка,
  звук/тайминг assist 16–32 такта, отсутствие аудио-глюков при `memcpy` слота на границе.
- Реальный USB-MIDI джиттер/таймауты с телефоном (S23): `FEED` в 16-событийных чанках,
  поведение при отвале кабеля/экране, батарея (замеры — в отчёте, не в UI).
- Приёмка DoD «CPU FM-1 не растёт от assist» на живом железе (косвенно — эмулятор/код).
- `UNDO BATCH` + `PROJECT SAVE`/`.loom8` на живом проекте (на хосте/эмуляторе проверено
  через `TRACK INFO`/`UNDO`/`FEED`; сохранение — существующий путь проекта).
- MidiMus-GPT v2 (`model=midimus-v2`) в live-assist (модель скачивается отдельно) — не
  проверялось; Ravel-адаптер — отдельный этап.
