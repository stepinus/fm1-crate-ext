# FM-1 Tutor — Roadmap

Developer notes for the future evolution of Tutor mode in this fork. Nothing here
is committed to a release; the horizons describe relative ordering, not dates.

## Horizons

- **Next** — the immediate next area of work.
- **Near-next / mid-term** — follows Next, after the live-device path is proven.
- **Long-term / future** — exploratory, depends on the two earlier horizons.

---

## Next: Tutor for a physical FM-1 (not the emulator)

Tutor mode running against a **real FM-1 device** instead of the built-in emulator.

- Connect to the physical unit over USB/MIDI.
- Guide the user step by step through the lesson.
- Observe and take into account the **actual actions performed on the device**
  (state, control changes, pattern edits) and adapt the guidance accordingly.
- Prompt / suggest the next step based on what the hardware actually did.

## Near-next / mid-term: Guide mode — live co-pilot ("live advisor")

A real-time advisor while the user plays the physical FM-1 themselves.

- Connect to a **fast model**.
- The user plays freely on the physical FM-1.
- The agent polls/takes MIDI data at short intervals (device state, actions,
  patterns) and gives real-time advice and concrete suggestions, e.g.:
  - switch the loop to a kick;
  - add a filter;
  - and similar mix/pattern moves — aimed at a **live set**.

## Long-term / future: Paired mode

- A **human plays on a physical FM-1** while the **agent plays on the emulator**
  or drives a **separate, linked FM-1**.
- Both sides stay synchronized for a collaborative / duet performance.

## Experimental: сцены перформанса (v0.8.0-beta.16-experimental, 2 января 2027)

Второй экспериментальный релиз — приложение/ядро, без прошивки и протокола: 8 именованных
сцен (`PerformanceScene`), JSON-хранилище в `filesDir` с атомарной записью и миграцией,
экспорт/импорт JSON через SAF, безопасное переключение (план → подтверждение → мягкий STOP →
новые параметры → перезапуск assist), панель сцен на «Сцене» и в Live-assist. Остаток: BLE
auto-reconnect с backoff, «Поймать фразу» (#6), физический FM-1/S23.

## Experimental: экран «Сцена» (v0.8.0-beta.15-experimental, 2 января 2027)

Первый экспериментальный релиз после роадмапа — приложение/ядро, без прошивки и протокола:
`PerformScreen` (крупные тайлы, 4 сегмента буфера, статус, ландшафт, immersion, haptics,
keep-screen-on), FGS `AssistService` с уведомлением и STOP/ПАНИКА (только при активном
live-assist), паника (мягкий STOP + CC 123/120, последняя валидная фраза остаётся), честный
статус при обрыве/«нет CLOCK», opt-in USB auto-reconnect, параметры live-assist в UI
(style/heat/fill/BPM/seed/режим/промпт). Не входит: пресеты сцен (ТОП-2 отчёта), BLE-backoff,
проверка на физическом FM-1/S23.
