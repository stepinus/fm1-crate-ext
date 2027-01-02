# Changelog

## 0.8.0-beta.16-experimental (2 January 2027) — EXPERIMENTAL

Второй экспериментальный релиз: **сцены перформанса (Performance Scenes)** — 8 именованных
снимков состояния перформанса с JSON-хранилищем в `filesDir`, экспортом/импортом через SAF и
безопасным переключением при включённом assist. Старые 4 таба, тёмная тема и 94 инструмента
не менялись; новых протоколов/прошивки нет — только приложение и ядро.

- **Core `PerformanceScene`.** `core/src/jvmMain/kotlin/fm1/core/PerformanceScene.kt`:
  `@Serializable PerformanceScene` — имя, дорожка 1..8 (`trk` 0..7), модель (только ручной
  выбор `drumsedge` | `midimus-v2`, без автоподмены), такты 2..4 и длина, буфер вперёд 1..3,
  политика `REPLACE`/`QUEUE`, style/BPM/heat/fill/seed, режим `continuation`/`variation`,
  промпт MidiMus, ссылка на исходный луп/пару/библиотеку и параметры этого лупа
  (`SceneLoopParams`: bars/bpm/key/scale/style/prompt/heat/fill/seed). `toConfig()` 1:1
  превращает сцену в `LiveAssistConfig`, `validate()` честно отказывает на неизвестной модели
  и неверных полях. `PerformanceScenes` — 8 слотов, нормализация, `encode/decode` с мягкой
  миграцией пустых/старых/битых файлов (`SceneDecode.ok/error/slots/migrated/skipped`).
  `PerformanceSceneStore(file)` — `load/save/put/delete/importJson/exportJson`, атомарная
  запись (tmp → `Files.move(ATOMIC_MOVE)` с fallback), переживает перезапуск. `SceneApplyModel`
  — чистый план переключения: assist выкл → один шаг (параметры); assist вкл → обязательное
  подтверждение (`requiresConfirm`), шаги «мягкий STOP → новые параметры → перезапуск assist»,
  при отсутствии связи/модели/занятости — честный отказ, без молчаливых кликов.
- **Хранилище и SAF.** `AssistantManager`: `performanceSceneStore` =
  `filesDir/assistant/performance-scenes.json`; активный слот в prefs (`perform_scene_active`);
  `savePerformanceScene(slot, name)`, `deletePerformanceScene(slot)`,
  `requestApplyPerformanceScene(slot)` → (если assist вкл) `confirmApplyPerformanceScene()` /
  `cancelApplyPerformanceScene()`, `exportPerformanceScenesToUri(uri)` (JSON, SAF
  `CreateDocument("application/json")`), `importPerformanceScenesFromUri(uri)` (SAF
  `OpenDocument`, валидация до записи, импорт заменяет все 8 слотов). Применение при
  включённом assist: мягкий STOP (`liveAssist.stop()`, FM-1 держит последнюю фразу) → запись
  параметров в state+prefs → восстановление ссылки на луп/пару (если ещё есть, иначе честная
  строка) → `liveAssist.start(cfg)` с конфигом сцены; ошибки показываются, ничего не глотается.
- **UI.** На «Сцене» (`PerformScreen.kt`, ландшафт и портрет): панель «Сцены» — 8 крупных
  тайлов (≥60 dp, двухколоночная сетка) с номером, именем и короткой сводкой, метки
  «активна»/«изменена»/«= текущая» (`PerformanceScenes.matches`), кнопки ≥48 dp «Сохранить в
  слот…» (диалог: слот + имя), «Применить», «Удалить» (подтверждение), «Экспорт»/«Импорт»;
  при assist вкл карточка плана «Подтвердить/Отмена». В `MidiLoopsSection.kt` (Live-assist
  My FM1) — та же секция «Сцены перформанса (8 слотов, JSON)»: выбор слота, сохранение с
  именем, применение (план→подтверждение), удаление, экспорт/импорт. Haptic/keep-screen-on/
  immersion/ландшафт и тёмная тема сохранены; новых разрешений нет.
- **Тесты (+25 к 712 = 737).** `PerformanceSceneStoreTest` (8 слотов, перезапуск, битый/пустой/
  старый файл, экспорт/импорт, все поля, детерминизм, валидация модели),
  `PerformanceSceneApplyTest` (план/подтверждение/мягкий STOP/перезапуск/отказы),
  `PerformanceSceneUiContractTest` (4 теста: тайлы ≥48 dp, имя+сводка, активна/изменена,
  все кнопки, SAF, план→подтверждение, отсутствие автовыбора/бенчмарков, сохранность
  haptic/keepScreenOn), host-e2e
  `Stage7HostE2eTest.sceneSaveChangeApplyStopRestartAgainstHostFirmware` (реальная
  host-прошивка AI v2: сцена A → перезапуск стора → смена состояния → сцена B при включённом
  assist: план→подтверждение→мягкий STOP→перезапуск; проверены дорожка, такты, буфер вперёд,
  REPLACE/QUEUE, модель и применённые фразы; отчёт `report.txt`).
- **Осталось на физический FM-1/S23:** Cuttlefish-прогон UI-сценария выполнен (см. отчёт);
  на реальном устройстве — тактильность/immersion, FGS при kill процесса, поведение SAF-
  пикеров на прошивке телефона, BLE-реконнект с backoff (не в этом релизе).

## 0.8.0-beta.15-experimental (2 January 2027) — EXPERIMENTAL

Первый **экспериментальный** релиз после роадмапа: экран «Сцена» (Perform) и минимальная
устойчивость сцены. Старые 4 таба, тёмная тема и 94 инструмента не менялись; новых
протоколов/прошивки нет — только приложение и ядро.

- **Экран «Сцена» (Perform, экспериментально).** Полноэкранный высококонтрастный тёмный вид
  (`PerformScreen.kt`): текущая дорожка/модель крупно (`T2 · Drums Edge`), 4 сегмента буфера
  (в слоте / в очереди / играет / пусто), статус (подключение, транспорт, прошивка, такт,
  играет, «модель не успевает», пропущено), крупные тайлы ≥68 dp: `ASSIST ▶/■`, `STOP` (мягкий),
  `UNDO`, `ПАНИКА`, `FM-1 PLAY`, `FM-1 STOP`, «Играть луп / Стоп». Ландшафт — два столбца.
  System bars скрыты, свайп показывает их, `Выйти`/Back возвращают в My FM1. Каждое нажатие —
  haptic (`performHapticFeedback`, без разрешений). Экран не гаснет, пока открыт/assist/луп
  активны (`keepScreenOn`, переключатель сохраняется). Вход в один тап: тайл «Сцена» в
  My FM1 → «Разделы» и иконка театра в шапке Assistant.
- **Устойчивость сцены.** FGS `AssistService` (specialUse) с уведомлением
  «Live-assist: T2 · такт N · буфер K» и действиями `STOP` (мягкий STOP + CC 123/120 all notes
  off) и `ПАНИКА`; уведомление существует только пока assist реально включён, `close()`
  останавливает сервис. «Паника» (`panicAll`): мягкий STOP assist → отпускание нот лупа →
  CC 123/120 на все 16 каналов; последняя валидная фраза остаётся на FM-1. Heartbeat: если
  CLOCK не приходит 3 с — честная строка «нет CLOCK»; при обрыве связи — «FM-1 не подключён»
  и пояснение, что играет последняя фраза, без зависания UI. Опция «Автоподключение по USB»
  (по умолчанию выкл) — `ACTION_USB_DEVICE_ATTACHED` → `connectDevice()`.
- **Параметры live-assist в UI.** В панели live-assist: style (`DrumsEdge.STYLES`), режим
  continuation/variation, fill, BPM 60..200, heat 0.1..2.0, seed, промпт для MidiMus
  (`LiveAssistConfig.prompt`); всё сохраняется в prefs и прокидывается в конфиг. Модель —
  только вручную (`drumsedge` | `midimus-v2`), без автовыбора и бенчмарков.
- **Core.** `PerformModel.kt` (чистые сегменты/тайлы/статусы/keepScreenOn/heartbeat/формат
  уведомления/порядок паники), `PerformModelTest` (16 тестов), `PerformUiContractTest`
  (контракт исходников: экран, крупные тайлы, FGS/STOP/PANIC, параметры), host-e2e
  `Stage7HostE2eTest.performScreenCommandsWorkAgainstHostFirmware` (ASSIST план→подтверждение,
  применение фразы, ПАНИКА с CC 123/120, STOP, FM-1 PLAY/STOP).
- **Осталось на физический FM-1/S23:** реальный тактильный отклик и immersion на устройстве,
  поведение FGS при убийстве процесса, BLE-реконнект с backoff (сейчас только opt-in USB attach),
  пресеты сцен (ТОП-2 отчёта) — не в этом релизе.

## 0.8.0-beta.14 (2 January 2027)

- **Этап 7: Live AI-assist дорожек (LOOM-8 AI v2 build 3, USB-MIDI).** Тот же SysEx-неймспейс
  `F0 7D 4C 41 <ver=01> <op> <req> … F7`; AI v1 (`CAPS`/`APPEND`/`UNDO`/`TRACK INFO`/`GET PHRASE`)
  не изменён — `CAPS` теперь `ops=0x03FF build=3`, старые форки работают как раньше. Новые
  операции: `ASSIST ON/OFF` (`0x06` → `0x46`: `trk, on, policy, bars`; `REPLACE`/`QUEUE`),
  `FEED PHRASE` (`0x07` → `0x47`: заранее сгенерированная фраза на N баров вперёд — слот
  0..3, `at_bar`, политика, `bars`, события чанками по 16, 96 событий на фразу),
  `CLOCK/STATE` (`0x08` → `0x48`: флаги playing/assist/starved/missed, такт и позиция
  транспорта, BPM, `assist_trk`, `staged`, `missed`, `applied_slot`, `applied_bar`, лад,
  счётчик AI-фраз), `STOP` (`0x09` → `0x49`, мягко: слоты сбрасываются, паттерн остаётся) и
  `UNDO BATCH` (`0x0A` → `0x4A`: пачка 1..8 последних AI-фраз, `0` = все; откатывает и
  REPLACE-фразы по `replace` в UNDO-записи). На бар-границе (`ai_poll()` в `app_frame`)
  применяется ближайший готовый слот; слотов нет → `starved=1`, `missed++`, последняя
  валидная фраза продолжает играть — пропажа/таймаут телефона FM-1 не вешает. Исправлен
  двойной boundary после конца паттерна (`at_end`: граница на `pos==len-1` и fallback на
  `pos==0` больше не считаются двумя). Спецификация `docs/ai-protocol-v2.md` (оба репо).
- **Прошивка `loom8-fw-build`** (`feat/ai-v1`, `app/ai.c`, `app/app.c`): `AI_BUILD 3`,
  `AI_OPS 0x03FF`, опкоды `0x06..0x0A`/`0x46..0x4A`, `AI_ASSIST_SLOTS 4`,
  `AI_ASSIST_EVENTS 96`; сборки `0.47-ai1` (FM-1, build `A4DEA9B1`, 723 732 Б, sha256
  `eab0dd75297b20db6f12bca27c0095f16e714efc01fa24821007973202c8e2f9`) и `0.47-ai1emu`
  (эмулятор, build `DFDB0FFF`, sha256 `4946f3ae001eb3954d71aebfa44c3f0e8770112f0757a1c14e45ca7c8fd0580e`).
- **Приложение: буфер вперёд и живой контекст (`LiveAssist.kt`).** Долгоживущий сервис
  (`LiveAssistService` в `AssistantManager`, scope `work`): слоты фраз («впереди»
  1..3, бары 1..4 → буфер 2..4 такта), очередь сгенерированных фраз, пополнение по `CLOCK`
  FM-1 (такт/позиция от устройства), фолбэк-фразы при сбое генерации (фраза-копия последней
  с тем же контекстом, `dropped`), устойчивость к джиттеру (повтор FEED в тот же слот, если
  устройство не подтвердило), live-контекст модели: последняя сыгранная фраза (ноты/лад/
  длина/seed/стиль) и `fingerprint`-окно последних N фраз «не повторяться», вызов
  continuation/вариации по кругу с переменным seed; модель — только вручную
  (`drumsedge` | `midimus-v2`), без автовыбора и бенчмарков. Честный флаг
  `lag`/`lag_count`/`missed` — «модель не успевает» (без цифр latency), мягкий `STOP`
  оставляет последнюю фразу, `UNDO` пачкой, `close()`/выключение приложения замораживают
  assist (дорожка остаётся с последней валидной фразой). `AiProtocol.kt`/`AiClient.kt`:
  v2-кодек, `AssistReply`/`FeedReply`/`ClockReply`/`StopReply`/`UndoBatchReply`,
  `assist/feed/clock/stop/undoBatch`, `AiCaps.hasAssist/hasFeed/hasClock/hasStop/hasUndoBatch/
  hasLiveAssist`; `MAX_UNDO_DEFAULT = 8` (глубина UNDO-стека и потолок одного UNDO BATCH).
- **Инструмент (реестр 93 → 94): `fm1_ai_assist`.** DESTRUCTIVE (`ToolSafety.wouldMutate`/
  `targets`): `action=start|model` требуют `confirm=true` — план без записи → карточка
  «Подтвердить» (`Трек · фраза на N такта · впереди K · буфер · политика · модель вручную`),
  `action=stop` и `action=undo` безопасны без подтверждения (STOP мягкий, UNDO — пачкой),
  `action=status` (READ-статус: caps/live_assist, буфер, очередь, lag). Сценарии чата:
  «включи live-assist на дорожке 2 Drums Edge», «выключи», «замени модель» — в
  `AssistantAgent.DEFAULT_SYSTEM` и `AssistantManual.PROMPT`; `AssistantToolSet/AssistantAgent`
  прокидывают `liveAssist`-сервис, чтобы сессия пережила ход. Существующие 93 инструмента не
  тронуты.
- **UI «Лупы (MIDI) → Live-assist»** (`Stage7LiveAssistPanel` в `MidiLoopsSection.kt`):
  на дорожку T1..T8 переключатель ON/OFF, ручной выбор модели, «впереди фраз» 1..3, длина
  фразы 1..4 такта, политика REPLACE/QUEUE, кнопка STOP, индикатор «модель не успевает»
  (lag/missed, без цифр), состояние буфера/очереди (`staged`/`queued`/`generated`/`applied`),
  UNDO пачкой, выбранный трек/модель сохраняются в состоянии приложения.
- **Безопасность и фолбэк.** Обрыв/убийство приложения → assist замирает, дорожка остаётся с
  последней валидной фразой (fm1 продолжает играть паттерн, `starved`/`missed` в `CLOCK`);
  `UNDO` убирает последние AI-фразы пачкой (1..8 или все 0); сохранение проекта/`.loom8` —
  через обычные `PROJECT SAVE`/автосейв (паттерн — обычные данные трека); без live-assist
  дорожка просто останавливается на последней фразе; BLE → `BLE_AI_UNAVAILABLE`, сток —
  фолбэк `fm1_ai_develop`/`fm1_midi_loop_play` без записи.
- **Тесты: 690 JVM-тестов** (`:core:cleanJvmTest :core:jvmTest :app:assembleDebug
  :core:compileKotlinJs` зелёные). Новый `Stage7LiveAssistTest` (9 тестов на фейковой
  прошивке v2: ASSIST/policy/bars, 4-слотовая очередь и boundary-swap, буфер 32 бара без
  переполнения, джиттер/повтор FEED, dropout → `starved` и последняя фраза играет, STOP
  мягкий, UNDO пачкой (8 и 1), смена модели на ходу, «модель не успевает», фолбэк
  генерации), `Stage7HostE2eTest` на хосте (`loom_host` с `app/ai.c` build 3: план →
  карточка → confirm → живой сервис → FEED PHRASE → применение на границе (длина 16→32,
  `phrases=1`) → STOP), `Stage6HostE2eTest` обновлён на build 3/`ops=0x3FF`,
  `AssistantToolsTest`/`AssistantAgentTest`/`AssistantManualTest`/`ToolSafetyTest` — новые
  ожидания реестра (94) и DESTRUCTIVE-инструмента.
- **E2E:** `fm1-live` (`0.47-ai1emu`): `ai-v1-smoke.py` PASS (регресс v1), `ai-v2-smoke.py`
  16 PASS (CAPS 0x3FF/build 3, ASSIST, FEED, CLOCK, применение на границе len 32, TRACK INFO,
  STOP, UNDO BATCH len 16), `ai-v2-live-e2e.py` — 16-барный прогон (8 фраз, `missed=0`,
  `staged` до 1), обрыв связи (следующая граница `starved`, `missed+1`, len 32 — играет
  последняя), STOP, UNDO BATCH (все/1), смена политики и модели на ходу; host-эмулятор
  `loom_host_serve_stage7` — Stage6 и Stage7 e2e. Нагрузочный отчёт (CPU/память эмулятора и
  хоста) — в `docs/` (не в UI). На физическом FM-1/S23 не проверялось (долг); MidiMus-GPT 2b
  и Ravel-адаптер — долги.

## 0.8.0-beta.13 (2 January 2027)

- **Этап 6: Continuation / развитие фраз (LOOM-8 AI v1 build 2, USB-MIDI).** Протокол AI v1
  расширен операцией `GET PHRASE` (`0x05` → ответ `0x45 PHRASE`, чанками по 1..9 событий):
  чтение активного паттерна трека целиком — плоские события `(pos, key, velocity)`, длина
  паттерна, счётчик AI-фраз, `tempo` (BPM) и `key_scale` (`brain_key<<4 | brain_scale`),
  `start → next`/`done` для чанков; шаг, не влезший в бюджет, перечитывается со `next`, так что
  события не теряются. `CAPS` теперь `ops=0x001F build=2` (бит 16 = GET PHRASE); старые
  build-1 форки продолжают работать: при отсутствии бита — честный фолбэк. `APPEND`, `UNDO`,
  `TRACK INFO`, `CAPS` и LCP не менялись (68 LCP-инструментов без регресса). Спецификация
  `docs/ai-protocol-v1.md` обновлена в обоих репозиториях (приложение и `loom8-fw-build`).
- **Прошивка:** `loom8-fw-build` (`feat/ai-v1`, `app/ai.c`): `ai_get_phrase()`, `AI_OP_PHRASE
  0x05`, `AI_MSG_PHRASE 0x45`, `AI_BUILD 2`, `AI_OPS 0x001F`, `AI_MAX_READ 9`. Сборки:
  `0.47-ai1` (FM-1, build `30DD647C`) и `0.47-ai1emu` (эмулятор, build `EC25E51F`), RAM
  свободно 19 304 Б. `fm1-live` отвечает на GET PHRASE; `tools/emulator/ai-v1-smoke.py`
  проверяет CAPS (`0x1F`/build 2) → APPEND → **GET PHRASE** → TRACK INFO → UNDO.
- **Приложение: 3 инструмента (реестр 90 → 93).** `fm1_ai_get_phrase` (READ: `GET PHRASE` с
  AI-форка, контекст — ноты/длина/BPM/лад/канал/seed; без форка — фолбэк на последний луп
  библиотеки/`.mid` с `fallback=true` и статусом `cap_unavailable`, без записи в трек),
  `fm1_ai_ab_diff` (READ: «покажи, что изменилось» по сохранённой паре: добавленные/снятые/
  сдвинутые ноты, длина, seed, режим, модель), `fm1_ai_develop` (DESTRUCTIVE: явный
  `mode=continuation|variation|new` и **явный** `model=drumsedge|midimus-v2` — автовыбора нет;
  план без `confirm` → карточка «Подтвердить» → `APPEND PHRASE`; `target=mid|library` не
  требует подтверждения и пишет `.mid`/библиотеку). `ToolSafety`: `fm1_ai_develop` в
  DESTRUCTIVE (`wouldMutate` только при `confirm=true` и `target=device`), `fm1_ai_get_phrase`
  и `fm1_ai_ab_diff` — READ, исключены из repeat-guard; «Откатить» после `fm1_ai_develop`
  шлёт `UNDO LAST`. BLE → `BLE_AI_UNAVAILABLE`, сток → фолбэк `.mid`/библиотека.
- **Continuation / variation (`LoopContinuation.kt`).** Контекст лупа (`LoopContext`): ноты на
  16-й сетке, BPM, лад/тональность, длина (такты/шаги), канал, стиль, seed, drums/kit-ключи
  1..11 (`kitPitch` — обратная к `drumKitKey`). `continuation` строит следующие 2..8 тактов в
  том же контексте (BPM/лад/длина/канал/seed/стиль), дописывая их после исходника;
  `variation` меняет саму фразу с той же длиной (добавления/сдвиги/замены детерминированы);
  `new` — новый луп в том же контексте. Одинаковый вход + seed → тот же результат
  (`effectiveSeed` = mix(seed, контекст)); continuation и variation различимы и в UI, и в
  генерации (тесты на одинаковом входе). Никаких авто-оценок/латентности — только ручной
  выбор модели и seed.
- **A/B и библиотека пар.** В «Лупы (MIDI)» добавлена панель «Развитие фразы»: режим
  (продолжить/вариация/новый луп), ручной выбор модели (Drums Edge / MidiMus-GPT v2),
  длина 2..8, seed, трек-источник T1..T8; «Развить» → `GET PHRASE` (или библиотека/`.mid`) →
  генерация → пара «исходник + развитие» сохраняется в библиотеку лупов (теги `pair-…`/роль,
  переживает перезапуск) → переключатель **A/B** (A — исходник, B — развитие), прослушивание
  ▶ A / ▶ B локальным синтезом (`AudioTrack`), отчёт «что изменилось» (режим, модель, длина,
  seed, +/−/↔ ноты по шагам), «Записать в трек (APPEND PHRASE)» (только AI-форк build 2+,
  USB), список сохранённых пар (клик — открыть A/B и diff). Фолбэк без форка: источник из
  библиотеки, запись — `.mid` (IMPORT/SHRUB) или библиотека.
- **Чат.** Системный промпт дополнен сценариями «развей фразу трека 1 на 4 такта», «сделай
  вариацию с тем же seed», «покажи, что изменилось»; подтверждение перед `APPEND` — штатной
  карточкой «План → Подтвердить»; `GET PHRASE`/track read — безопасный READ; профиль/транспорт
  проверяются (USB-only для AI).
- **Тесты:** новый `Stage6ContinuationTest` (17 тестов: кодек/roundtrip `GET PHRASE` и
  `PhraseChunk`, чанки и защита от зацикленного курсора, `LoopContext` из фразы/лупа, детерминизм
  continuation и variation на одинаковом входе, различие continuation/variation/new, A/B diff,
  библиотека пар после «перезапуска», `.mid` для IMPORT, инструменты на фейковом AI-устройстве
  — план/confirm/APPEND, фолбэк без форка, `ToolSafety`), `Stage6HostE2eTest` на хосте
  (`loom_host` с `app/ai.c`): CAPS build 2 → GET PHRASE → continuation план → confirm →
  APPEND 48→80 → TRACK INFO/GET PHRASE → A/B diff → UNDO. Всего **680 JVM-тестов**
  (`:core:cleanJvmTest :core:jvmTest :app:assembleDebug :core:compileKotlinJs` зелёные).
- **E2E:** `fm1-live` (`0.47-ai1emu`) — `ai-v1-smoke.py` PASS (включая GET PHRASE);
  host-эмулятор (`FM1_HOST_EMU=…/loom_host_serve`) — Stage5 и Stage6 e2e; Cuttlefish — установка
  и запуск APK. На физическом FM-1 с AI-форком не проверялось (долг). MidiMus-GPT 2b
  (`model=midimus-v2`) остаётся долгом.

## 0.8.0-beta.12 (2 January 2027)

- **Этап 5: минимальный форк LOOM-8 с AI-протоколом `AI v1` (USB-MIDI).** Отдельный
  SysEx-неймспейс `F0 7D 4C 41 <ver=01> <op> <req> … F7` («LA»), не ломающий LCP (`7D 4C 50`)
  и банк (`7D 46 4C`); LCP получил только флаг `LCP_CAP_AI = 1 << 9` (`LCP_CAP_ALL = 0x3FF`).
  Операции: `CAPS` (версия/операции/лимиты/сборка), `APPEND PHRASE` (1..16 тактов по 16 шагов,
  `trk=0x7F` — активный трек, опция `flags bit0` — выровнять начало на следующий бар),
  `UNDO LAST` (стек на 8 фраз в RAM), `TRACK INFO` (длина, число AI-фраз, активный трек/слот,
  `AI v1`/build); ошибки с кодом `BUSY`/`NO SPACE`/`UNSUPPORTED`/`RANGE`/`FORMAT`/`STATE`/`NOTFOUND`.
  Фраза дописывается в конец паттерна (существующие шаги не трогаются), является обычными
  данными проекта и сохраняется в `.loom8`/autosave; счётчик фраз — в `proj.name[3..10]`.
- **Спецификация:** `docs/ai-protocol-v1.md` (в репозитории приложения и в исходниках
  прошивки). Сборка форка: `./build.sh --release 0.47-ai1` (FM-1) и
  `FM1B_OPEN_CFLAGS=-faddrsig ./build.sh --release 0.47-ai1emu` (эмулятор); заливка — через
  существующий менеджер прошивок (кастомный `.fwsc`), механика APK не меняется.
- **Приложение: 3 инструмента (реестр 87 → 90).** `fm1_ai_append` (DESTRUCTIVE: план без
  `confirm`, карточка «План → Подтвердить» с треком/длиной/фразой/источником; BLE — честный
  `BLE_AI_UNAVAILABLE`, стоковая прошивка — фолбэк на шаблон/raw MIDI с сообщением, без
  зависания), `fm1_ai_track_info` (READ: CAPS + длина/фразы/слот/`AI v1`), `fm1_ai_undo`
  (REVERSIBLE: `UNDO LAST`, кнопка «Откатить» в карточке). Сценарий чата «добавь Drums Edge
  фразу в трек 1»: генератор Drums Edge (2/4/8 тактов) → kit-ключи 1..11 → чанки по 16
  событий → `APPEND PHRASE`. Таймауты 350 мс на `CAPS` и 450 мс на запрос, без блокировки UI.
- **Эмулятор:** `fm1-live` с AI-сборкой (`0.47-ai1emu`) отвечает по USB-MIDI; `ai-v1-smoke.py`
  проверяет CAPS → APPEND (16→32 шага) → TRACK INFO → UNDO (16) в CI/локально.
- **Тесты:** новый `AiProtocolTest` (10 тестов: кодек, чанки, fallback, ошибки, Drums Edge →
  kit-ключи), `Stage5HostE2eTest` на `loom_host` (CAPS → карточка → confirm → APPEND →
  TRACK INFO → UNDO → projsave/projnew/projpick → повторный UNDO/offline). Всего 661 JVM-тест.
- **Остаётся долгом:** MidiMus-GPT 2b (`model=midimus-v2`) не реализован; физический FM-1 с
  AI-форком не проверялся (испытано на `loom_host` и `fm1-live`), BLE-мост AI не поддерживает
  (только USB); `GET PHRASE` зарезервирован под этап 6.

## 0.8.0-beta.11 (2 January 2027)

- **Этап 4: SHRUB MIDI-профиль — интеграция только через MIDI-каналы, без форка SHRUB.**
- **Профиль SHRUB как данные.** `ShrubProfile` (core, commonMain): карта Appendix C (70 CC: 5 GLIDE,
  7 LEVEL, 8 PLAY/STOP, 9 REC, 12/13 BASS LVL/GLD, 14 SEQ select, 15 DRUM pattern, 16–19 MACRO,
  20–31 OSC/filter, 70–87 ENV/LFO, 89 BASS WAVE, 90 HYPER MIX, 91–95 FX, 102–110, 111–112 EQ,
  113–119 ARP/BASS, 64/120/121/123), NRPN (411 параметров, 14 бит, generic-помощник по номеру),
  Program Change 1..128, clock/транспорт, GM-карта DRUM CH (kick 36/35, snare 38/40, clap 39,
  toms 41–48/50, hats 42/44/46, ride 51/53/59…), каналы IN CH=1, DRUM CH=10, BASS CH=2, OUT CH=1
  и лимиты (пресет 1 КБ, нет сэмпл-плеера, нет пользовательского SysEx). Никаких SysEx и форка —
  только документированные MIDI-входы.
- **Явный выбор профиля.** SHRUB определяется портом с именем SHRUB (`FirmwareDetect`,
  `FirmwareFamily.SHRUB`, `canUseShrub`) или выбирается вручную в «My FM1 → Режимы →
  Подключение → MIDI-профиль устройства» («Профиль SHRUB» / «Вернуть LOOM-8»). LOOM-8 на SHRUB
  сам не переключается; на LOOM-8/x0x инструменты `shrub_*` отвечают `wrong_profile`, не шлют ни
  одного CC-байта и не меняют состояние (тест на реестре). SHRUB работает как raw MIDI (как x0x):
  play/stop через 0xFA/0xFC, x0x-транспорт создаётся для `fw != LOOM8`.
- **10 инструментов ассистента (реестр 77 → 87):** `shrub_cc`, `shrub_nrpn`, `shrub_program`,
  `shrub_transport` (CC 8/9), `shrub_seq_select` (CC 14), `shrub_drum_pattern` (CC 15),
  `shrub_macro` (CC 16–19), `shrub_clock` (follow/leader; `SYNC DELAY` — только напоминание),
  `shrub_listen` (пресет/SEQ/DRUM/BPM по PROGRAM/CC на MIDI IN) и `shrub_arrangement`
  (build/play/record/export). ToolSafety: `shrub_listen` — READ, CC/PC/clock/макросы — REVERSIBLE,
  `shrub_arrangement` — DESTRUCTIVE и требует `confirm:true` только на записи (`action=record`).
- **Раскладка генерации под SHRUB.** Единый `ShrubArrangement`: Drums Edge → DRUM CH с GM-картой,
  бас-модель → BASS CH (перекрытие нот = слайд, velocity > 100 = акцент), аккорды в нужном ладу →
  IN CH (SCALE-снап на устройстве), проверка конфликтов каналов (DRUM CH ≠ BASS CH ≠ IN CH),
  фраза всегда кратна тактам; `fromLoop` перекладывает готовый луп на каналы SHRUB; детерминизм по
  seed. В пустом чате при активном профиле SHRUB — кнопки «Собрать 4-барный луп для SHRUB» и «Что
  сейчас на SHRUB».
- **«Записать в SHRUB».** `shrub_arrangement action=record confirm=true`: REC (CC 9) → партии нотами в
  выбранную дорожку → REC off; подсказка «REC NOTES = ON» на устройстве; офлайн-альтернатива —
  `action=export` пишет `.mid` для `IMPORT SEQ`; темп — clock-follow или clock-leader.
- **Виртуальный SHRUB-бридж** (`VirtualShrubBridge`, core/jvmMain): эмулятор SHRUB по тому же
  `AssistantDevice` — ведёт состояние (CC-карта, NRPN 411, PC, REC/PLAY, clock, GM-карта DRUM CH),
  логирует SysEx как ошибку; пригоден для тестов и e2e без железа.
- **Тесты:** новый `ShrubStage4Test` (14 тестов: карта Appendix C, каналы и конфликты, GM-карта,
  4-барная раскладка, fromLoop, все 10 инструментов против бриджа, REC вкл/выкл, экспорт `.mid`,
  изоляция от LOOM-8, ToolSafety, отсутствие SysEx/форка) + починен флейк beta.10
  `SourcesTest.repositoryCachesEachSourceSeparatelyAndSurvivesFailures` (счётчик вызовов —
  `ConcurrentHashMap.merge`: источники грузятся параллельно; добавлены тесты параллельной загрузки
  и конкурентных `load`). Всего 650 JVM-тестов.
- **Wire-e2e (e2e без железа, но по настоящим байтам).** `scripts/shrub_midi_bridge.py` —
  виртуальный SHRUB на MIDI-шине (ALSA `Midi Through` + hex-строчный TCP-мост) с состоянием и
  трейсом; `ShrubWireE2eTest` прогоняет инструменты по шине: PC 42, CC 14/15/16, REC вкл/выкл,
  2-тактная запись drums (DRUM CH gl10, GM-карта) + bass (BASS CH) + chords (IN CH), clock-leader
  48 тиков, 0 SysEx. Запуск: `shrub_midi_bridge.py --state … --tcp-port 47130` +
  `SHRUB_WIRE=1 SHRUB_WIRE_TCP=47130 SHRUB_WIRE_STATE=… ./gradlew :core:jvmTest --tests 'fm1.core.ShrubWireE2eTest'`
  (без переменных тест пропускается). На Cuttlefish поставлен и запущен APK beta.11
  (`versionCode 21`), в «My FM1 → Режимы → Подключение» видна панель «MIDI-профиль устройства» с
  кнопками «Профиль SHRUB» / «Вернуть LOOM-8» и лимитами SHRUB; полный прогон чата на устройстве
  (нужен LLM-ключ и реальный/виртуальный SHRUB на USB-MIDI) не выполнялся.
- **Долг этапа:** MidiMus-GPT 2b (`fm1_midi_loop_generate model=midimus-v2`) остаётся отложенным —
  в beta.11 не входит; на физическом FM-1/SHRUB не проверялось (проверка на Cuttlefish + виртуальном
  бридже).

## 0.8.0-beta.10 (2 January 2027)

- **Этап 3: on-device сэмплы и киты в LOOM-8 — пайплайн «сгенерировать → отредактировать → залить».**
- **«Сгенерировать кит» (11 клавиш).** В «Сэмплы» → «Кит» — кнопка «Сгенерировать кит (11 падов)» и поле
  seed: 11 tinygroove-падов (kick, snare, hat_closed, hat_open, clap, tom, conga, shaker, rim, cowbell,
  crash; seed+i) идут через общую очередь, применяются к драфту как пак (текущая политика), 11 клавиш
  назначаются на эти user-сэмплы (недостающие — factory) и кит сохраняется в K1..K8 (банк → KIT_PUT →
  KIT_GET). Ручного переноса по одному больше нет; factory-сэмплы по-прежнему доступны в ключах.
- **Пак до 32 слотов и текстуры.** Полная генерация дописывается к текущему паку (16+16 = 32),
  `generateTexturePack` (TinyAudio-MF, prompt, seed) кладёт текстуры в тот же пак и библиотеку;
  перед «Применить пак к драфту» показывается diff по выбранной политике (APPEND / REPLACE_SELECTED /
  REPLACE_ALL) и отчёт «Готово: N из M».
- **Долгая генерация как норма.** Генерация идёт через `GenerationQueue` (core): один слот за раз, пауза /
  продолжить / отмена, состояние в `filesDir/generated/queue.json`, после перезапуска приложения
  RUNNING-слот возвращается в очередь и генерация продолжается (или ждёт «Продолжить», если была на паузе).
  Foreground-сервис `PackService` с системным уведомлением «Генерация пака: N из M». PCM в памяти не
  хранится (один слот) — безопасно на 8 ГБ.
- **Редактирование сгенерированного пада.** У каждого пада пака с библиотечной записью — кнопка
  «Loop/slices»: loop start/end (поля + «Loop 1/2», «Loop 1/4», «Без loop»), slices 4/8/16 явными
  кнопками, аудишн каждого слайса отдельно («▶ слайс N»), «Перегенерировать с тем же seed». Все
  контролы — явные кнопки/поля с текстом (не только жесты).
- **Локальная библиотека.** `GeneratedLibrary` (core): `filesDir/generated/library/library.json` + копии
  WAV в `pads/`; хранит имя, теги, модель, seed, loop, slices, дату у падов и имя/слот/ключи/пады/seed у
  китов; переживает перезапуск и чистку inbox. В UI — «Библиотека: N падов, M китов» и кнопка «В пак из
  библиотеки (последние 16)» для повторной заливки без генерации.
- **Чат-инструменты (реестр 74 → 77):** `fm1_sample_pack_generate` (1..32 слота, model, prompt,
  categories, seed, tags; `applyToBank` — план банка, запись только через `fm1_bank_commit`),
  `fm1_kit_build` (кит из 11 падов в слот K1..K8; DESTRUCTIVE: `confirm=true` → банк + KIT_PUT + KIT_GET),
  `fm1_generated_library` (READ: библиотека падов и китов). `ToolSafety`: `fm1_kit_build` — DESTRUCTIVE с
  подтверждением, `fm1_generated_library` — READ. `review_audio` расширен на пакет сэмплов (`pack`,
  `limit`). Мануал ассистента — раздел 15 «Пак и кит».
- **Enablers:** `VirtualFm1Bridge` (core) — in-process LOOM-8, отвечающий банк-протоколом (`F0 7D 46 4C`:
  INFO/SINFO/READ/ERASE/BEGIN/WRITE/HDR/END) и китовым (KIT_NAMES/KIT_GET/KIT_PUT), для прогона пайплайна
  без FM-1; тест памяти 16+16 падов; 10 новых JVM-тестов (635 всего).
- **Ограничения.** На физическом FM-1 и в Cuttlefish с реальным BLE-мостом прогон не выполнялся — только
  host-тесты с `VirtualFm1Bridge` и сборка APK. MIDI-GPT `yellow_small` по-прежнему не включён.

## 0.8.0-beta.9.1 (2 January 2027)

- **Фикс: модель MidiMus-GPT v2 снова скачивается.** В beta.9 она качалась с release-ассета
  форка `models-v1` (`https://github.com/stepinus/fm1-crate-ext/releases/download/models-v1/midimus_v2_kv.onnx`),
  но этот ассет не был создан (fail closed на remote-write), и URL отдавал **404** — карточка
  MidiMus в «Лупы (MIDI)» не могла скачать модель, а значит и сгенерировать луп.
- **ONNX-файл теперь лежит в репозитории форка: `models/midimus_v2_kv.onnx`** (48 093 959 Б, sha256
  `57b38f6accac5be3ee287ce8952214f6e624e12a0dce5d4bbe353bb3b8655124`, Apache-2.0,
  `RedCatTeam/MidiMus-GPT-v2`), в `.gitattributes` добавлено `*.onnx binary`. В APK файла нет
  (он не в `assets/`), по-прежнему качается по требованию в `filesDir/models/midimus-v2`.
- **URL модели:** primary — raw в репо
  `https://raw.githubusercontent.com/stepinus/fm1-crate-ext/dev/models/midimus_v2_kv.onnx`
  (`MidiLoopCatalog.MODELS_RAW_BASE` / `MIDIMUS_ONNX_URL`); старый release-URL оставлен
  fallback-ом (`MIDIMUS_ONNX_FALLBACK_URL`), который `MidiMusModelStore` пробует один раз, если
  primary-загрузка не удалась (отмена не ретраится). Размер и SHA-256 не менялись, проверка
  размера + SHA-256 перед `ready()` та же.
- **Тесты.** `MidiLoopStage2Test`: проверка новых URL модели, `MidiMusModelStore` тянет raw-URL
  первым и падает на release-URL только вторым, отмена не приводит к fallback.
- MIDI-GPT `yellow_small` по-прежнему не включён (перенесён дальше).

## 0.8.0-beta.9 (2 January 2027)

- **Этап 2: on-device MIDI-лупы (Drums Edge + MidiMus-GPT v2), ручной выбор модели.** Новый раздел
  «Лупы (MIDI)» в My FM1 → Генерация (ModelsScreen): карточки моделей с описанием, размером и
  статусом загрузки; **выбор модели только вручную** — нет автовыбора, бенчмарков и замеров
  latency в UI (проверено тестом `catalogIsManualOnlyNoAutoSelection`). Параметры показываются
  только те, что модель понимает: такты 2/4/8 (валидные для модели), BPM, тональность/лад,
  стиль (Drums Edge), промпт/инструмент/число нот (MidiMus), seed; кнопки «Сгенерировать»,
  «Отмена» (фоново, с прогрессом) и «Повторить с тем же seed».
- **Единый интерфейс `MidiLoopModel` + реестр `MidiLoopCatalog` (`core/jvmMain`).**
  `MidiLoopCapabilities` (bars/nativeBars/tiles, channels, supportsPrompt/Key/Scale/Style/Bpm/Seed,
  styles, sizeBytes, sha256, url, inApk, requiresDownload, license) и валидация запроса.
  `DrumsEdgeLoopModel` — драм-луп (453 КБ в APK, Kotlin-порт: 2 такта × 16 шагов → GM-барабаны,
  для 4/8 тактов паттерн повторяется). `MidiMusGenerator` — мелодия+бас по промпту через ONNX.
- **MidiMus-GPT v2 on-device (ONNX Runtime, модель НЕ в APK).** Артефакт `midimus_v2_kv.onnx`
  (48 093 959 Б, fp32 single-graph KV-cache, Apache-2.0, `RedCatTeam/MidiMus-GPT-v2`, sha256
  `57b38f6a…8655124`) скачивается по требованию в `filesDir/models/midimus-v2` с проверкой
  размера + SHA-256 (`MidiMusModelStore`, требует ≥2× свободного места, отменяемо) из
  release-ассета форка `models-v1` (`https://github.com/stepinus/fm1-crate-ext/releases/download/models-v1/midimus_v2_kv.onnx`)
  — в beta.9.1 заменено на raw `models/` в репо, т.к. ассет `models-v1` не был создан и URL отдавал 404
  (см. 0.8.0-beta.9.1).
  Токенизатор портирован в Kotlin по Python-референсу (`text_vocab.json`, 1262 токена: BOS/SEP/EOS,
  SHIFT_0..49, TRK_0/1, P_0..127, D_1..96, `w:<слово>`; цифры в промпте посимвольно). ONNX-граф:
  `idx [1,T]`, `past_k/past_v [6,1,6,L,64]`, `start` → `logits [1,1262]`, `present_k/v`.
  Сэмплирование с seed (temperature 1.0), декод в SMF-события, срез до `bars`. **Один и тот же
  seed + параметры → идентичный MIDI** (тест на реальном ONNX через JVM ORT, opt-in
  `FM1_MIDIMUS_ONNX=…`), сессия закрывается сразу после генерации (одна модель в памяти).
- **Превью, библиотека, `.mid`.** Piano-roll/step-grid (Compose Canvas) + локальное
  воспроизведение: простой Kotlin-синтезатор `MidiLoopSynth` (44.1 кГц mono PCM, бас/мелодия/
  барабаны, детерминированный) через `AudioTrack`, тумблер loop. Локальная библиотека
  `MidiLoopLibrary` (`filesDir/assistant/midi-loops`: JSON + `.mid`, переживает перезапуск):
  имя, seed, модель, параметры, теги; сохранение/редактирование имени и тегов, удаление,
  экспорт `.mid` (SAF + папка `files/exports`), импорт `.mid` (SAF + папка
  `Android/data/com.toonvank.crate/files/import`), импорт создаёт запись в библиотеке.
- **«Играть на FM-1».** Ноты лупа отправляются по raw MIDI в темпе лупа (канал 13 для LOOM-8
  трека / 9 для барабанов / 1), цикл до «Стоп FM-1»; при остановке/отмене всегда отправляется
  note-off (`MidiLoopSequencer`, NonCancellable). FM-1 не подключён — честная ошибка; в UI
  сказано, что LOOM-8 Control должен слушать MIDI-вход (USB-MIDI/BLE) и что драм-луп также
  применяется существующим путём `fm1_template_apply` (destructive confirm). Drums Edge паттерн
  применяется к треку как раньше.
- **Чат-инструменты (`fm1_midi_loop_generate`, `fm1_midi_loop_play`, `fm1_midi_loop_stop`).**
  «Сгенерируй 4-барный бит Drums Edge, 124 BPM, seed 42» / «сгенерируй мелодию/бас MidiMus…» /
  «сыграй это на FM-1» / «останови». `model` — только явный (`drumsedge` | `midimus-v2`), иначе
  ошибка «loop model must be drumsedge/midimus-v2 (manual choice only)»; MidiMus без скачанной
  ONNX — честная ошибка. В `ToolSafety`: `REVERSIBLE` (FM-1 данные не меняются); добавлены в
  реестр, мануал (раздел 14) и тесты. Реестр инструментов: 71 → 74.
- **Тесты.** `MidiLoopStage2Test` (MIDI encode/decode, срез тактов, библиотека/импорт-экспорт,
  Drums Edge детерминизм, реестр/ручной выбор, токенизатор, сэмплер, промпт-билдер, генератор
  с фейковым рантаймом, чат-инструменты, note-off при отмене, классы безопасности, синтез),
  `MidiMusOnnxTest` (реальный ONNX-инференс, детерминизм seed, закрытие сессии), обновлены
  `AssistantManualTest`/`AssistantAgentTest`/`AssistantToolsTest`/`ToolSafetyTest`.
- **MIDI-GPT yellow_small (82.5 МБ, gated, CC-BY-NC-4.0)** в beta.9 не включён: ONNX-экспорт +
  токенизатор-грамматика вынесены в beta.9.1 (подэтап 2b); в UI модель не предлагается.

## 0.8.0-beta.8 (2 January 2027)

- **Мануалы в репозитории (вики-структура, markdown): LOOM-8 v0.46, SHRUB v2.95, FM-1 v1.0.**
  `app/src/main/assets/manuals/` — `loom8.md` (30 разделов, из `charlesvestal/fm1-loom`
  `docs/MANUAL.md`), `shrub.md` (33 раздела, из `shrub.audio/guide`, включая Appendix C —
  factory MIDI CC map, MIDI/USB, drums, shortcuts), `fm1.md` (6 авторских разделов: управление,
  прошивка, LCP, MIDI/USB/BLE, бэкап LM8B v2) и `index.json` (schema 1: id, title, short, version,
  tier, file, sections, bytes). Формат раздела: `## Заголовок {#section_id}` + `Summary:` в
  1–2 строки + тело; front-matter с `version`, `tier`, `updated`, `source` и `aliases`
  (редиректы: `tempo → midi`, `kit → bank-kit`, `lcp-v1 → lcp`, `samples → slices`, …).
  Сборка — `python3 tools/manuals/build_manuals.py` (источники в `tools/manuals/sources/`,
  скрипт детерминированно пишет `.md` + `index.json`).
- **Remote-first загрузчик `fm1.core.ManualStore` (jvmMain).** `index.json` + `<id>.md`
  тянутся с `raw.githubusercontent.com/stepinus/fm1-crate-ext/dev/app/src/main/assets/manuals/`
  → валидация (парсится, id совпадает, версия не старше встроенной, без дублей section_id и
  висячих алиасов) → атомарная запись в дисковый кэш (`Files.move(ATOMIC_MOVE)`-стиль, `.tmp-`
  не остаётся) → offline/ошибка сети/битая загрузка → последний валидный кэш → bundled из APK.
  Строка статуса в UI: `LOOM-8 v0.46 (с сервера) · SHRUB v2.95 (встроен в APK) · FM-1 v1.0
  (встроен в APK)`; при отказе от remote — заметка, почему. **Обновление мануала не требует
  пересборки APK** (достаточно положить новую версию в `manuals/` в ветке `dev`).
- **Слой мануалов для ассистента.** Инструменты `fm1_manual_outline(manual_id)` (компактное
  оглавление: section_id + 1–2 строки, без полного текста), `fm1_manual_read(manual_id,
  section_id, part, max_chars)` (постранично, `has_more`, лимит 400..8000 символов, возвращает
  `citation` вида `[LOOM-8 guide → MIDI]`), `fm1_manual_search(manual_id, query, limit)`
  (keyword/подстрочный поиск, все слова, сниппеты + section_id, без эмбеддингов). Алиасы и
  заголовки резолвятся на чтение (`tempo` → `midi`). Прочитанные разделы кэшируются в сессии
  (`ManualReadCache`: LRU по числу и символам, вытеснение устаревших, повторный `manual_read`
  отдаёт `cached:true`). В системный промпт кладётся только компактное оглавление
  (`ManualPrompt`, бюджет символов) + инструкция брать раздел инструментом и ссылаться
  `[LOOM-8 guide → MIDI]`; полные тексты в промпт не попадают.
- **Офлайн-проверка цитат (`ManualCitations`).** Каждая ссылка `[мануал → раздел]` в ответе
  проверяется: раздел существует, а кавычечная цитата (если есть) дословно находится в тексте
  этого раздела (нормализация пробелов/пунктуации). Несуществующий раздел, цитата не из
  раздела или цитата «из головы» → `no_basis`: в UI ответ помечается «нет опоры в мануале»,
  рядом показываются источники ответа и счётчик найденных цитат.
- **Безопасное управление (классы инструментов).** `fm1.core.ToolSafety`: `READ` /
  `REVERSIBLE` / `DESTRUCTIVE` для всего реестра (71 инструмент). Read и reversible (кнопки,
  энкодеры, транспорт, навигация, LCP-чтение, мануалы) идут сразу. Destructive
  (`fm1_template_apply` с confirm, `fm1_bank_commit`, `fm1_lcp_pattern_clear`,
  `fm1_lcp_pattern_clone` с overwrite, `fm1_lcp_clip_paste`, `fm1_lcp_scene_clear`,
  `fm1_lcp_scene_create`, `fm1_lcp_project_save` с allowReplace, `fm1_lcp_project_load` с
  allowDiscard, `fm1_lcp_song_edit_slot`, `fm1_lcp_song_action`, `fm1_lcp_preset_step`,
  `fm1_lcp_menu_action`, `fm1_lcp_confirm`, `fm1_midi_record_steps`) НЕ исполняются: gate в
  `AssistantToolSet.track()` (включён всегда в `AssistantAgent.runTurn`) снимает автоснимок
  (`SafetySnapshot`: транспорт/темп/сцена/выбор трека/паттерны/параметры) и возвращает карточку
  `DestructiveCard` (`confirm_required`, `card_id`, `tool`, `args`, `targets` — список
  затронутых слотов/паттернов/song-слотов, `snapshot`, сообщение «Ничего не изменено…»).
  В UI — карточка «План → Подтвердить» с кнопками **Подтвердить** / **Отменить** и кнопка
  **Откатить** после подтверждённого изменения. «Откатить» переприменяет снимок по LCP и честно
  пишет, что снимок не перезаписывает (шаги паттернов, банк, содержимое `.loom8`).
- **Проверка достижимости и профиля (честные отказы).** `fm1.core.Reachability`:
  `FM-1 не найден…`, `не тот профиль прошивки…` (x0x — нет LCP/SR; LOOM-8 без LCP — «нужна
  LOOM-8 Control 0.47»; «причина: no hello reply»), `нужен USB…` (банк/`.loom8`/бэкап по BLE
  недоступны), строка профиля `LOOM-8 0.47 · USB · LCP v1 · банк/restore: доступны` /
  `… · BLE · без LCP · банк/restore: только USB`; офлайн-подготовка всегда. Инструмент после
  пропажи устройства отвечает «not connected», а не «готово».
- **Eval-набор по мануалу: 38 вопросов** (`core/src/jvmTest/resources/manuals/eval.json`:
  команды меню, энкодеры, bank/kit, slices, LCP-эквиваленты, темп/длина паттерна, сцены, MIDI,
  SHRUB CC-карта, drums, USB/MIDI, восстановление) + тест `ManualWikiTest`: раздел существует,
  все ключевые слова есть в тексте раздела, ответ с дословной цитатой проходит проверку цитат, а
  выдуманная цитата с той же ссылкой — нет.
- **E2E на реальном коде прошивки (`Stage1HostE2eTest`)** против `loom_host_serve` (C-исходники
  LOOM-8 на хосте): outline → search → read → citation ok / fabricated → no_basis; destructive
  `fm1_lcp_pattern_clear` удержан карточкой (состояние FM-1 не меняется) → Подтвердить (паттерн
  очищен) → Откатить (сцена/темп/выбранный трек/параметры возвращены; шаги паттернов — честное
  ограничение снимка) → после disconnect «FM-1 не найден». Отчёт: `build/stage1-e2e-run/report.txt`
  (запуск с `FM1_HOST_EMU=…/loom_host_serve`).
- **Тесты:** 607 (`:core:jvmTest`), 0 fail — было 587; добавлены `ManualWikiTest`,
  `ManualStoreTest`, `ToolSafetyTest`, `Stage1HostE2eTest`; реестр инструментов 68 → 71
  (мануалы) в контрактных тестах. APK: versionCode **17**, versionName `0.8.0-beta.8`.

- **Эмуляторный стенд задокументирован: `docs/EMULATOR_TESTING.md`.** Русский
  runbook для агента: что работает сейчас (Cuttlefish arm64 Android 17, сборка
  17364428, Bluetooth через netsim/rootcanal, BLE-MIDI периферия FM-1 через
  Bumble, `fm1-live` + прошивка `loom-0.47`, APK `com.toonvank.crate.debug`,
  serial `127.0.0.1:6520`, web 8443), пошаговый запуск (host-resources после
  ребута, `cvd.sh`, `enable-midi.sh` и потеря MIDI-overlay, `fm1-live`, мост,
  ADB install/prefs/запуск, проверки `dumpsys bluetooth_manager`/`dumpsys midi`),
  JVM-тесты и e2e сценарий скан→connect→LCP/SR, исправленные грабли (SysEx через
  ALSA ctypes, BLE-MIDI таймстемпы внутри SysEx, перезапуск моста после
  `fm1-live`, адрес `F1:5B:1D:00:00:01`, prefs `tutor_physical_firmware=loom8`,
  отдельное подключение Screen, RouterAI key не хранится в репозитории) и
  ограничения (USB passthrough/реальное железо).
- **Рабочие скрипты стенда добавлены в репозиторий:** `tools/emulator/cuttlefish/`
  (`cvd.sh`, `enable-midi.sh` + README) и `tools/emulator/ble-midi/`
  (`fm1_ble_peripheral.py`, `alsaseq_out.py` + README). Секретов нет; пути к
  образам/бинарникам/venv остаются хостовыми. Отчёты стенда скопированы в
  `docs/emulator/`.
- **README:** ссылка на `docs/EMULATOR_TESTING.md` в разделе сборки/эмулятора.
- **Проверено:** `./gradlew :core:jvmTest --console=plain` — 568 тестов, 0 fail
  (на beta.6; в beta.5 было 562).

## 0.8.0-beta.7 (2 January 2027)

- **Редизайн интерфейса: ровно 4 таба — Assistant · My FM1 · FW Hub · Settings.** Плоская
  7-табовая панель (Discover/Library/Screen/Samples/Models/Assistant/My FM-1) убрана; вложенность
  через под-разделы и сегменты. Шестерёнка настроек убрана из топбара Assistant и из Discover;
  `Screen.Settings` удалён. Выбранный таб и под-раздел сохраняются в prefs; Back закрывает
  подраздел → главный таб My FM1.
- **My FM1 (V1).** Карточка устройства только с LOOM-8 (без переключения прошивок/профилей),
  статус подключения и транспорт; плитки-разделы: **Сэмплы** (SamplesScreen + staged SamplesPanel
  из Assistant + лаборатория генерации ModelsScreen под сегментом «Генерация»), **Режимы
  взаимодействия** (USB/BLE подключение, зеркало экрана `ScreenScreen`, ассистент), **Бэкапы**
  (Make backup / My backups с восстановлением / BackupPanel GitHub Gist и локальный JSON).
  Временная вкладка Models убрана. Tutor-панели остаются под `TUTOR_ENABLED = false`.
- **FW Hub (V1).** Под-разделы Каталог (Discover: поиск, фильтры, полки, сортировки) /
  Сохранённые (Library) / Аккаунт (HubPanel). Публичные рейтинги и отзывы The Firmware Hub без
  входа: `HubApi.allRatings()` (`GET /api/ratings`) и `HubApi.reviews(id)` (`GET /api/ratings?fw=<id>`),
  с кэшем на диске (сутки/неделя), fail-soft (ошибки тихо скрываются) и подписью
  `thefirmwarehub.com`; не путаются с GitHub stars. Парсер отзывов терпим к неполным данным.
- **Локальный файл прошивки в коллекции.** Для записей, которые хаб не даёт скачать/установить
  (`linkOnly`, `externalInstall`, нет pkg): «Прикрепить файл» (SAF, `.fwsc`) → проверка
  `FirmwarePackage.parse` и лимита размера → `LocalFirmwareStore` (`filesDir/local-fw`, index.json)
  → статус с размером/sha256 → «Установить из файла» обычным install flow, «Заменить файл»,
  «Убрать», «Проверить» (эмулятор). Обычные записи работают как раньше.
- **Матчинг прошивки и гейтинг функций (`fm1.core.DeviceProfile`).** Чистые `FirmwareObservation` →
  `FirmwareProfile` (LOOM-8 / Stock / другая / не распознана, версия) и `DeviceCapabilities` с
  учётом **прошивка × транспорт**: offline-подготовка (генерация сэмплов, черновик банка/кита,
  пресеты) доступна всегда; LCP/ассистент/паттерны — подключённый LOOM-8 по USB или BLE;
  запись банка/кита, `.loom8` restore, прошивка и зеркало экрана — только USB
  («Нужно USB-подключение»). Кнопки записи в Samples/Models/My FM1/Бэкапах дизейблятся с
  понятной причиной; карточка FM-1 показывает прошивку и транспорт (`Подключён · USB · LOOM-8 v0.46`).
  **Реальное определение на физическом FM-1 (USB и BLE) не проверялось** — покрыты только
  unit-тестами правил (firmware × transport).
- **Settings (V1).** Сгруппированный список → подэкраны: Устройство (чип, m-flasher, V15-шаг),
  Ассистент и модели (RouterAI, аудио-модель, tinygroove/Magenta/TinyAudio-MF, Stable Audio 3),
  Внешний вид (Тема: Тёмная по умолчанию / Светлая / Системная; Material You — опция, по
  умолчанию выкл), Хранилище, Синхронизация, Источники, О приложении (кредиты).
- **Тёмная тема по умолчанию.** Pref `theme_mode` = dark; `CrateTheme(mode, materialYou)`;
  динамические цвета Android больше не перебивают тёмную палитру (Material You опционален и
  выключен по умолчанию).
- **Тесты:** +9 `DeviceProfileTest` (LOOM-8+USB, LOOM-8+BLE, unknown/stock/other на USB/BLE,
  offline), +2 в `HubAccountTest` (публичные рейтинги/отзывы без сессии, терпимый парсер),
  новый `LocalFirmwareStoreTest`, новый `RedesignContractTest` (4 таба, гейтинг, тема, локальные
  файлы, рейтинги); контрактные тесты обновлены под новую навигацию. Итого 587 тестов.
- **Проверено:** `./gradlew :core:cleanJvmTest :core:jvmTest :app:assembleDebug :core:compileKotlinJs`.

## 0.8.0-beta.6 (2 January 2027)

- **Tutor скрыт из интерфейса и отложен на неопределённый срок (в самый конец бэклога).**
  Добавлен флаг `TUTOR_ENABLED = false` (`app/.../Common.kt`); через условный рендер убраны
  все UI-входы: кнопка «Tutor» в карточке прошивки (`DetailScreen.kt`), панель
  `TutorHardwarePanel` в «My FM-1» и `TutorSettingsPanel` в Settings (`UnitScreens.kt`),
  маршрут `Screen.Tutor` (`MainActivity.kt`); `CrateViewModel.openTutor`/`startPhysicalTutor`
  сразу выходят при выключенном флаге. Код, уроки (bundled JSON) и сохранённые данные
  оставлены — включение обратно = `TUTOR_ENABLED = true`. Убраны упоминания настроек Tutor
  из подсказок Assistant. README обновлён.
- **Ссылки на внешние доки в `SKILLS.md`** — добавлены vision (`fm1-assistant-vision.md`) и
  roadmap (`fm1-assistant-roadmap.md`) в раздел «Where things are». Отдельный `AGENTS.md`
  в этом релизе не создан (запись защищённого файла заблокирована).
- **Тесты:** новый `TutorHiddenTest` — контракт исходников: флаг `TUTOR_ENABLED = false`,
  все UI-входы Tutor под условием флага, `Screen.Tutor` и `openTutor` не открываются, в
  UI-строках Assistant нет упоминаний настроек Tutor. Итого 568 тестов (`:core:jvmTest`).
- **Проверено:** `./gradlew :core:cleanJvmTest :core:jvmTest :app:assembleDebug :core:compileKotlinJs` — 568 тестов, 0 fail.

## 0.8.0-beta.5 (2 January 2027)

- **Renamed the app to `fm1-assistant`.** The launcher label (`@string/app_name` in
  `res/values/strings.xml`), Discover header, About/settings screens, notification channels and
  ongoing install notification, video overlay caption, error texts and the assistant/tutor system
  prompts now say `fm1-assistant`. `applicationId` and the backup `app` format field stay
  `com.toonvank.crate` / `.debug` and `fm1-crate` so updates and existing backups keep working.
- **New adaptive icon** (`drawable/ic_launcher_background.xml`, `ic_launcher_foreground.xml`,
  `ic_launcher_monochrome.xml`; `mipmap-anydpi-v26/ic_launcher{,_round}.xml`): a neon FM-synthesis
  wave (cyan→lime→yellow gradient ribbon over a magenta sideband) with sparkles on an indigo/violet
  gradient, plus a monochrome layer for Android 13+ themed icons. The notification icon
  (`drawable/ic_stat.xml`) matches the waveform.
- README title/description, web `<title>`/manifest, and Fastlane title updated to match.
- **Samples-таб: глобальный дефолт качества, waveform-редактор, discard re-read.** Закрыты оставшиеся пункты списка «упрощено / отличия от сайта» Samples-таба; то, что уже было сделано
(Make a kit, даже срезы, root→53, факты после ресэмплинга), из списка отличий убрано.

- **Глобальный дефолт качества для NEW-слотов** (как селект на официальной странице Samples):
  `BankDraft.defaultRate` + `BankDraftSummary.defaultRate`; селект в шапке черновика «Качество новых слотов»
  — `Auto / 32000 / 22050 / 16000 / 11025 Гц` (`AssistantManager.draftSetDefaultRate` →
  `BankDraftEditor.setDefaultRate`). Дефолт применяется ко всем NEW-слотам, у которых нет
  per-slot override: импортированные файлы, пэды tinygroove/паков (`BankPackPolicy.apply` сохраняет дефолт
  для APPEND/REPLACE_SELECTED/REPLACE_ALL), добавленные после выбора дефолта. Смена дефолта разом
  переключает весь пак (сбрасывает per-slot `rate` у NEW-слотов), `Auto (0)` возвращает лестницу
  `22050→16000→11025`. `buildCandidate` форсирует выбранный rate для NEW-слотов (`Bank.build(items, forced)`);
  при нехватке места `tooLong` честно называет этот rate; KEPT/RAW не затрагиваются. Per-slot «Quality (rate)»
  в редакторе слота остаётся и переопределяет дефолт. Summary: «… · новые: дефолт 16000 Гц» / «дефолт auto»;
  `slotFacts` и предупреждение об источнике учитывают выбранный дефолт.
- **Визуальный waveform-редактор** в редакторе слота (`Canvas`): пики сэмпла (`Waveform.peaks` — по колонкам
  как `wave()` на сайте, `Waveform.peaksOfDouble` для NEW WAV — нормализация как `picOf`; PCM из банка/ADPCM
  декодируется в core-хелпере `Waveform.pcmOf`/`forSlot`, с ресэмплингом через `Bank.atRateKept`), маркеры
  loop start/end и точек cuts (evenCuts 4/8/16 остаются). Интерактив: перетаскивание краёв loop
  (`Waveform.moveLoop` + `draftMoveLoopEdge`, валидация `patchSlot` против длины после ресэмплинга), перетаскивание
  маркеров cuts (`Waveform.moveCut`/`cutRange` — точный порт `loom_samples.js`, остановка у соседей по `CUT_MIN`),
  тап по волне = добавить точку (`Waveform.addCut`), кнопки «Добавить срез» (середина после последнего) и
  «Удалить срез» (`Waveform.removeCut`); подсказки/статус, честные ошибки при невозможности точки. Кнопка
  Play по-прежнему играет слот целиком (посрезанное воспроизведение — оставшееся отличие).
  `Waveform` также даёт `cutFrames` (длина для валидации срезов с учётом per-slot/default/Auto rate, как `cutLen`)
  и `loopFrames`; `draftEvenCuts` использует их. Валидация срезов в `patchSlot` теперь учитывает длину после
  ресэмплинга KEPT/RAW.
- **«Сбросить изменения» перечитывает банк с FM-1**: `AssistantManager.draftDiscard` делает свежий `readBank`
  в новой `BankSession` (`BankDraftEditor(session).load()`) и пересобирает черновик из фактического состояния
  устройства (глобальный дефолт при этом сохраняется); при недоступном устройстве (не подключено / BLE / ошибка
  чтения) — честное сообщение «Не удалось перечитать банк с FM-1…», fallback к последнему прочитанному снимку
  без записи на FM-1 (и явное сообщение для BLE/не подключено). Кнопка подписана «Сбросить изменения
  (перечитать с FM-1)».
- **README/CHANGELOG**: устаревшие пункты отличий убраны (kit maker сделан в beta.4, waveform-редактор и
  глобальный дефолт качества сделаны здесь, сброс больше не «снимок без чтения»); оставлен короткий список
  реальных отличий от официальной страницы Samples.
- **Тесты**: `WaveformTest` (9) — пики/нормализация, координаты, loop drag/валидация, addCut/cutRange/moveCut/
  removeCut, PCM/ADPCM+ресэмплинг, NEW WAV из inbox, валидация срезов после ресэмплинга;
  `SamplesDefaultRateTest` (5) — глобальный дефолт на импорт/паки, смена дефолта и сброс override, Auto,
  `tooLong` на форсированном rate, summary/facts, свежий `load()` после смены банка, `reset` сохраняет дефолт;
  `AssistantUiContractTest` — контракт новых UI/Manager-точек. `SamplesParityTest` обновлён под ранний отказ
  невалидных срезов в `patchSlot`. Итого 562 теста (`:core:jvmTest`).
- **Проверено**: `./gradlew :core:jvmTest :core:compileKotlinJs :app:assembleDebug` — 562 теста, 0 fail.

## 0.8.0-beta.4 (1 January 2027)

- **Samples parity with the official LOOM-8 samples page.**
  - **RAW slots** in the bank draft: `BankDraftSlot.Kind.RAW` carries a ready `BankItem` (adpcm/ckb/n/flags/rate/
    root/bars/loop/cuts) kept byte-for-byte on build; the 13-item factory set and 4 breaks are stored as-is.
  - **«Добавить сэмплы»**: SAF multi-file pick (`OpenMultipleDocuments`) → `SampleImport` → `BankDraftEditor.addFiles`,
    list/queue of staged files in the Samples tab; batch adds what fits the 32-slot limit and returns per-file
    errors (`addFilesFitting`/`addWavetablesFitting`) instead of silently dropping files. New **AIFF/AIFC decoder**
    (`SampleFormats.kt`): PCM 8/16/24/32, mono/stereo, `sowt` little-endian (incl. 24/32-bit, exact 8000→8000) → 16-bit WAV.
  - **Factory set «Drums and instruments»**: bundled `factory_bank.bin` (134 022 B) parsed via `Bank.factoryItems`
    into E_FACTORY RAW slots; toggle button; 13 factory + 32 own limits (factory not counted as own).
  - **Breaks**: bundled `breaks.bin` (90 548 B) — `classic` (bars 1), `heat` (1), `choke` (2), `ecstasy` (1),
    root 53, 16 kHz, user slots; toggle button; byte-for-byte.
  - **Wavetable generator**: `Bank.wavetableOf` (WAV → 63 harmonics → 16×128 int8, E_WT, 22050 Hz, root 60),
    golden-tested against `tools/sampleio.py`; «Добавить wavetables» (SAF, one or several `.wav`); RAW wt slot
    occupies a user slot, only rename/move/remove allowed (replace/patch refused).
  - **Quality for kept slots** is now real resampling (IMA decode → PCM → sinc resample → IMA encode via
    `Bank.atRateKept`), not a header-only rate edit; NEW slots keep duration scaling; slot facts
    (`BankDraftUi.slotFacts`) and "без loop" (`IntArray(0)`) follow the resampled result.
  - **QoL**: «Сбросить изменения» (`BankDraftEditor.reset`), wavetable counter in summary, root→53 automatically
    only for a NEW slot with bars>0 when root was not set explicitly (KEPT/RAW keep their root; bars→0 restores
    the name-derived root), even-slices 4/8/16 buttons in the slice editor.
  - **Licensing**: NOTICE.md + `assets/licenses/LOOM-8-NOTICE.txt` + MPL-2.0 text; attribution for 9W9/
    athousanddetails, ER-99, VSCO 2 CE, hollandm, u/FCTRYBEATS.
- **Make a kit / свои киты K1..K8 (паритет с kit.js официальной страницы Samples).**
  - Bundled `app/src/main/assets/samples/kitdata.json` (14 123 B, SHA-256 `d942d3b1…`, MPL-2.0, NOTICE.md): kit
    layout (format 21, kit_len 343, name_len 12, keys_at 51, dp_n 20, x_at 271, dpx_n 4, sample_model 10, nfact 17,
    nuser 32), 11 key names, 30 drum models, 17 factory sample names, 11 factory kit images.
  - `KitImage.kt` (commonMain): exact 343-byte kit parse/encode — name/engine header, 11 key blocks (model, k1..k4,
    x-block), `withName`/`withKeyModel`/`withKeySample` golden-tested against `app/web/samples/kit.js`.
  - Protocol: `Bank.CMD_KIT_PUT = 31`, `CMD_KIT_GET = 33`, `CMD_KIT_NAMES = 34`; `KitClient.kitNames()` (retry 3×2000 ms),
    `kitGet(slot)` (retry 3×3000 ms; null for empty/old <18/wrong size/bad name), `kitPut(slot, image)` (single
    5000 ms, fmt 21 packed as `[21, 0]`, returns LOOM-8's rc, 99 on malformed reply).
  - «Make a kit» UI in SamplesScreen (state in AssistantManager, not `remember`): start-from factory (f0..f10) or
    user kit (u0..u7 via KIT_GET), name ≤11 printable ASCII, 11 black keys (model / 17 factory names / user sample
    from the current draft, matched by stable slot identity across patch/rename, number = nfact 17 + own
    non-wavetable index), K1..K8 slot, «Сохранить кит». `KitSaver` builds and validates the kit image first; if
    the bank draft changed it is then committed (plan + `BankSession.commit`; numbers follow the new order), then
    KIT_PUT sends the image, then KIT_GET readback and KIT_NAMES refresh; progress/errors/readback shown. A kit
    validation error never writes the bank.
- **New tests** `KitProtocolTest` (12): kitdata parse, factory kits roundtrip, setModel/setSample/setName golden,
  pack7/fmt framing, KIT_NAMES/GET/PUT over fake device, retries/timeouts/rc, old-format refusal, nfact+own sample
  mapping (factory/breaks/user/wavetables excluded), kitImage renumbering, validate-before-commit-bank then
  commit-before-KIT_PUT order + readback, end-to-end bank commit renumbering + stale user-slot identity after
  patch; `KitUiContractTest` (1) source contract.
- **New tests** `SamplesParityTest` (17): RAW roundtrip, factory byte-for-byte, breaks metadata, wavetable golden,
  KEPT resample, AIFF PCM 8/16/24/32 mono/stereo + sowt 24/32 exact, add multiple + batch fitting errors, discard,
  summary wavetable count, NEW auto-root→53 vs KEPT root kept, loop clearing after resampling, even slices.
- **Test suite**: 549 tests passing (`:core:jvmTest`).

## 0.8.0-beta.3 (1 January 2027)

- **Fixed "банк с таким айди не найден".** Bank plans now live in a process-wide shared `BankPlanStore`
  (survives across sessions, tool calls and assistant turns) and record the base bank count/CRC/data length.
  Commit re-reads the current bank identity first and refuses with an honest error, without `BEGIN`/`ERASE`,
  if the FM-1 bank changed underneath the plan; a failed upload keeps the plan for retry.
- **Separate Samples tab.** A dedicated **Samples** tab replaces the old pack screen: «Прочитать банк» loads
  the 32-slot user bank plus factory/wavetable entries (name ≤ 11 chars, facts: rate, kB, BPM), with a cell
  editor (move ↑↓ / remove / replace from a SAF file or pack entry, Root/Quality/Loop/Bars/Slices, cell
  checkboxes, summary line and `tooLong` warnings) and «Записать на FM-1» enabled only when the draft changed
  and fits (plan → confirm → commit through the shared `BankPlanStore`).
- **Pack overwrite policies.** Applying a pack to the bank offers three policies: append to the end,
  replace selected cells (`REPLACE_SELECTED`), or replace the whole bank with the pack (`REPLACE_ALL`), with
  a diff preview and overwrite/renumber warnings. tinygroove generation moved into the Samples tab: 4×4 pads,
  genre/source/tags/seed/decay/brightness/pitch, the pack accumulates up to 32 entries (16+16), a regenerated
  pad replaces its entry, and Play/Stop decode via `PackAudio`.
- **Temporary Models tab** («Лаборатория моделей (временно)») collects the generative models: Magenta 1 is
  marked legacy (2021 MusicVAE `drums_2bar_lokl_small`, with a note on Magenta RealTime 3), while Drums Edge
  is the default; TinyAudio-MF / Stable Audio 3 texture generation lives here too.
- **Drums Edge (2026, on-device) is the default drum-pattern generator.** OptimAI Drums Edge
  (HuggingFace `optimainetwork/OptimAI-Drums-Edge`, 2026-12-24, Apache-2.0) is ported to pure Kotlin (`DrumsEdge.kt`,
  no WebView/network/keys): 2-layer GRU-192 over 32 sixteenths, 9 drums, 22 styles in the header (8 recommended:
  rock, funk, jazz, latin, hiphop, soul, afrocuban, neworleans), bpm 60..200, heat 0.1..2.0, fill, bar 1|2, and
  velocity + microtiming. The 453,380-byte `drums.bin` is bundled in the APK as a core resource
  (`core/src/jvmMain/resources/drums_edge/drums.bin`). The numpy `default_rng` seed (SeedSequence + PCG64) is
  reproduced bit-exactly, so a seed deterministically fixes the groove; golden tests compare 10 style/seed/bar cases
  stroke-for-stroke with `example.py`. Generated patterns are stored as `drumsedge-<uuid>` in `GeneratedPatternStore`
  (mapping is the same 9 classes -> 11 FM-1 kit sounds) and applied through `fm1_template_apply` (plan, then confirm).
- **`fm1_pattern_generate` now supports Drums Edge.** The assistant tool drives Drums Edge (default) and can
  fall back to Magenta 1 legacy; generated Drums Edge patterns are stored and applied through templates.
- **Magenta 1 stays as legacy.** The 2021 Magenta.js MusicVAE `drums_2bar_lokl_small` generator is kept below the
  Drums Edge panel in the Models tab (and in the assistant tool) as fallback/legacy; no checkpoint is shipped.
- **Docs and notices.** NOTICE.md lists OptimAI Drums Edge (Apache-2.0, size + SHA-256) and credits the Groove MIDI
  Dataset (CC BY 4.0, Google Magenta); the Apache-2.0 licence text and manual §12 / README / CHANGELOG are updated.
- **Tests:** 515 jvmTest, 0 failures/errors/skipped.

## 0.8.0-beta.2 (1 January 2027)

Reliability fixes for the Assistant against a real LOOM-8, plus an opt-in host-emulator test suite.

- **Sample bank commit readback (USB-MIDI).** `fm1_bank_commit` no longer compares the unused tail of the 2 KiB bank header: the firmware writes only the header up to its sample entries (`ENT0 + count*ENT`), the bytes after them are `0xFF`/old flash and are never read, so a byte-for-byte compare of the whole header could reject a valid bank. The header up to the end of the entries and the whole data region are still compared exactly.
- **Template apply readback freshness.** `fm1_template_apply` now waits for a fresh `DRUM_STEPS` reply by a counter (`LcpState.drumSeq`) instead of the wall-clock `lastUpdate`, which could be the same millisecond as the cached page on a fast link.
- **Host-emulator assistant scenarios.** New tests (`HostEmuScenariosTest` with `HostEmuAssistantDevice`) drive the Assistant tools against the host emulator; they are opt-in (no-op unless `FM1_HOST_EMU` is set) and the `core` test task forwards `FM1_HOST_EMU`, `FM1_HOST_EMU_DIR`, `FM1_LIVE_AGENT`, `FM1_ROUTERAI_KEY_FILE` only when present, so a normal run is unchanged.
- **Tests:** 475 jvmTest, 0 failures/errors/skipped.

## 0.8.0-beta.1 (1 January 2027)

The Assistant grows from device control into a generative music workshop, and gets a
Bluetooth MIDI option. The APK is ~122–127 MB because ONNX Runtime is now bundled;
model weights are not shipped and are downloaded on demand.

- **68 Assistant tools** covering device control, LCP v1, the sample bank, audio review, LOOM-8 templates, raw MIDI, and sample/pattern/texture generation.
- **Audio review.** The assistant can analyse a rendered/recorded audio file and review its own output (`review_audio`), using the new «Аудио модель» setting in Assistant.
- **Original LOOM-8 templates.** Five `.loom8` single-project templates (`microhouse-groove`, `hypnotic-roller`, `dub-minimal`, `romanian-minimal`, `va-starter`) ship in the app; the assistant can plan and restore one to slot 1 over USB-MIDI (slots 2–3, user presets and kits are left untouched).
- **Raw MIDI.** New transport channel for non-SysEx messages and tools for notes, chords, CC, step recording and listening (`fm1_midi_note`, `fm1_midi_cc`, `fm1_midi_record_steps`, `fm1_midi_listen`).
- **tinygroove sample generation.** On-device drum/one-shot synthesis with an ONNX Runtime engine (`fm1_sample_generate`, 16 categories, WAV into the Samples inbox), plus a pack generator UI and upload of a generated pack to a connected FM-1. The tinygroove model (~13.6 MB) downloads on demand from GitHub with size/SHA-256 verification; it is not in the APK.
- **Magenta.js patterns.** On-device `drums_2bar_lokl_small` MusicVAE pattern generation (`fm1_pattern_generate`) that can be applied as a template. The checkpoint (~18.5 MB) downloads on demand; only the Apache-2.0 Magenta.js bundle is bundled.
- **TinyAudio-MF textures (experimental).** On-device text-to-sound textures via a 128 MB int8 ONNX community export (`fm1_texture_generate`, local/cloud/auto); model files download on demand from Hugging Face.
- **Stable Audio 3 cloud textures.** Optional cloud generation through a self-hosted `sa3cpp` server (LAN/localhost) or the `fal.ai` queue API. No Stability AI weights are shipped; an API key stays in private preferences and is scrubbed from logs/tool JSON.
- **BLE MIDI MVP.** Scan and connect an FM-1 over Bluetooth MIDI (Android `MidiManager`) with a reduced LCP profile. LCP control, notes/CC and pattern tools work over BLE; **restore `.loom8` and the sample bank remain USB-only** because the firmware does not carry those frames over BLE.
- **Limits and reliability fixes.** Agent iteration budget raised to 250 (503 Koog iterations for up to 250 tool operations per turn); stale LCP readback rejected; Magenta WebView network loads blocked; redirect following and LAN `sa3cpp` handling fixed; real `HttpServer` SFX transport tests.
- **Licences and models.** NOTICE updated for ONNX Runtime (MIT), tinygroove (MIT), Magenta.js (Apache-2.0), TinyAudio-MF (MIT) and Stable Audio 3 (external only). Generative models are downloaded on demand into app-private storage; the APK contains ONNX Runtime but no `.onnx` weights.
- **Tests:** 468 jvmTest, 0 failures/errors/skipped.

## 0.7.0-beta.2 (31 December 2026)

Assistant reliability and LOOM-8 guidance:

- The LOOM-8 manual (wiki-derived control reference) is now embedded in the assistant system prompt, so the model knows the device layout, button/encoder/menu behaviour and LCP capabilities instead of guessing.
- The agent step budget is raised from 8 to 36 iterations; long multi-step tasks no longer die with `AIAgentMaxNumberOfIterationsReachedException`.
- LCP diagnostics: when a device answers but LCP is unavailable, the tool returns a structured reason (late HELLO, float32/int32/fw mismatch, stock firmware without LCP) plus `lcp:true/false`, and the client LCP timeout is 1200 ms. On a stock LOOM-8 v0.47 the answer is "LCP unavailable" because stock firmware does not implement LCP; the client parser is fine. Full control needs the LOOM-8 Control 0.47 firmware (fork release `stepinus/fm1-loom-control`, tag `lc-0.47-mirror-ble.1`).
- Assistant tool prompts and LCP tool guidance updated: stock-stock recipe is exactly 16 operations with `fm1_status` + `fm1_lcp_status`, toggle is a flip that reads the mask first, read-only LCP polls are exempt from the repeat guard, track map corrected (Conductor=8, AUX_PUNCH=9, AUX_FX1=10, AUX_FX2=11), `smpl` tool exposed, JSON args covered by tests.
- LOOM-8 sample bank unchanged (no audio samples bundled or attached).
- Tests: 367 jvmTest, 0 failures/errors/skipped.

## 0.7.0-beta.1 (31 December 2026)

The Assistant tab: chat with an OpenAI-compatible model (RouterAI by default) that can drive a
connected FM-1. It speaks the LOOM Control Protocol (LCP v1) for buttons, keys, encoders, MASTER
and menu navigation, reads the device state, keeps chat history and connects through the same
USB-MIDI transport as Tutor.

Samples for LOOM-8: a sample-bank client and a Samples inbox in Assistant. WAV files (or other
audio, converted to WAV on import) are staged on the phone, then written to the LOOM-8 sample bank
over the bank protocol. The sample-bank feature is included in the APK; no audio sample files are
bundled in this repository or attached to the release.

## 0.2.0 (23 December 2026)

A web version and a desktop version for Windows, Mac and Linux. They look the same and do what the Android app does: discover, preview, record, keep a
collection, and install over USB. The rules that keep an FM-1 safe are the same code on all of them.

An install that goes through the official V15 now tries again when the FM-1 is slow to answer after its restart.

Sign in to The Firmware Hub with a code by mail. Favourites are then the same in Crate and on the website, firmwares hidden there stay out
of Dig, and you can send a rating to the hub. Ratings, notes and the wishlist are never sent by themselves.

Record a preview: a video with the firmware's screen and sound, and the sound alone as WAV. Taken from the emulator itself, so no microphone.

## 0.1.0 (23 December 2026)

First release: discover with pictures, filters and orders, previews that run the firmware, wishlist, queue, collection with sync,
and installing over USB. Installing is tested against a simulated FM-1 only.
