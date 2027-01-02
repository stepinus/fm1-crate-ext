# FM-1 (BLE-MIDI) на Cuttlefish netsim ↔ fm1-live — отчёт

Дата: 2027-01-02, хост: Linux 7.3.8 (spark)
Итог: **работает end-to-end**: виртуальная BLE-MIDI периферия `FM-1` поднята на netsim Cuttlefish; `fm1-assistant` (com.toonvank.crate.debug, v0.8.0-beta.5) находит её сканом, подключается по GATT, UI показывает **`Connected · FM-1 · LOOM-8`**, выполнен LCP-хендшейк (`LCP HELLO` → `LCP HELLO_REPLY` от прошивки `loom-0.47`) и идёт двусторонний обмен: экранный текст (`SR WHERE` → строки экрана) и LCP-состояние доходят до приложения через GATT notify.

Артефакты:
- `/home/spark/Projects/cuttlefish-ble/` — скрипты/venv/логи (`fm1_ble_peripheral.py`, `alsaseq_out.py`, `fm1-ble-debug.log`, `fm1-live-trace.log`, `probe_*.py`).
- `/home/spark/Projects/cuttlefish-ble-fm1-setup.log` — собранный лог запуска/доказательств.
- `/home/spark/Projects/fm1-cuttlefish-connected.png` — скриншот UI `Connected · FM-1 · LOOM-8`.
- `/home/spark/Projects/fm1-cuttlefish-scan.png` — скриншот UI в момент скана (`Поиск FM-1…`).

## 1. Что ищет fm1-assistant по BLE (из fm1-crate + BluetoothMidiService APK)

- Сервис: `03B80E5A-EDE8-4B33-A751-6CE34EC4C700` (BLE-MIDI), характеристика: `7772E5DB-3868-4112-A1A9-F2669D106BF3` (id 16, handle `0x0201`), CCCD `00002902-0000-1000-8000-00805f9b34fb` (handle `0x0200`).
- Сканер: Android `BluetoothLeScanner` (BtScan.ScanManager, LOW_LATENCY) по сервису BLE-MIDI; имя устройства `FM-1` и сохранённый MAC `F1:5B:1D:00:00:01` из `shared_prefs/crate.xml` (`ble_midi_name=FM-1`, `ble_midi_mac=F1:5B:1D:00:00:01`, `tutor_physical_firmware=loom8`).
- После connect (`BluetoothMidiDevice`): discoverServices → readCharacteristic → setCharacteristicNotification + writeDescriptor (CCCD notify) → requestConnectionPriority(HIGH) → requestMtu(517) → запись/чтение пакетов BLE-MIDI через характеристику; `packetSize = min(mtu-5, 512)`.
- Наш мост рекламирует legacy-AD с 128-бит UUID BLE-MIDI и полным именем `FM-1`:
  `02 01 06 11 07 5a 0e b8 03 e8 ed 33 4b a7 51 6c e3 4e c4 c7 00 05 09 46 4d 2d 31`
  и использует адрес `F1:5B:1D:00:00:01` (`--address`, default).
- BLE-MIDI фрейминг: Android шлёт заголовок `0x80` + timestamp `0x80`, а **внутри SysEx вставляет timestamps-байты с битом 7** (например `80 80 f0 7d 4c 50 01 01 01 1d 01 7f 80 f7` — `0x80` перед завершающим `f7`).

## 2. Как это устроено

```
fm1-assistant (Cuttlefish)                host                                        fm1-live (LOOM-8 emu)
  BLE-MIDI GATT write  ─────► netsim gRPC ─► bumble android-netsim:127.0.0.1:43073
        ▲                                        │ fm1_ble_peripheral.py (GATT server, peripheral)
        │                                        ├─ BleMidiParser: BLE-MIDI → MIDI 1.0 (снимает header/timestamp)
        │                                        ├─ AlsaSeqOut (ctypes libasound, SND_SEQ_EVENT_SYSEX) ─► ALSA 129:0
        │                                        │          fm1-live virtual USB MIDI OUT → USB 1209:0001
        │                                        │          → прошивка (base/bsp/chip/usb.c sysex_byte → ctl_sysex LCP / SR)
        │                                        └─ rtmidi MidiIn <─ ALSA 128:0 ← fm1-live MIDI OUT (USB IN)
        │                                               → GATT notify (BLE-MIDI пакеты с timestamp) 
```

- netsim Chip: `bumble android-netsim:127.0.0.1:43073,name=fm1` (gRPC порт 43073, hci 7300, test 7500).
- Отправка в emulator: **не через python-rtmidi MidiOut** (он кодирует SysEx через `snd_midi_event_encode` и получает `SND_SEQ_EVENT_NONE` → `incomplete message`, SysEx теряется), а через собственный `AlsaSeqOut` на `ctypes`/`libasound`: `snd_seq_open(OUTPUT)` + порт `CAP_WRITE|SUBS_WRITE` + `snd_seq_connect_to` к порту `fm1-live` (находится по имени через `find_port`, ALSA client/port query), `SND_SEQ_EVENT_SYSEX` (variable length, `snd_seq_ev_ext{len;ptr}`), а короткие MIDI-сообщения — `snd_midi_event_encode` в **mutable** `c_uint8*28`. Проверено: `event` layout 28 байт (offsets: type 0, time 4, source 12, dest 14, data 16, ext.len 16, ext.ptr 20).
- Приём ответов emulator: rtmidi `MidiIn` на `LOOM-8 FM-1 (emu) 128:0` (`ignore_types(False,True,True)` — Sysex не игнорировать), callback → `fm1_live_to_gatt` → BLE-MIDI пакет → notify подписчику CCCD.

## 3. Найденные и исправленные причины «тишины» в обратную сторону

1. **python-rtmidi ALSA MidiOut не отправляет SysEx** — `snd_midi_event_encode` возвращает NONE (`incomplete message`). Теперь все SysEx идут через `AlsaSeqOut`.
2. **`snd_midi_event_encode` писал в временную копию `bytes(ev)`** (ctypes `c_char_p(bytes(ev))` создаёт копию) — события типа `NOTEON`/`CONTROL` уходили нулевыми. Исправлено: `evbuf = (ctypes.c_uint8*28)()`, затем копия в `bytearray`. Проверено в trace: `OUT [09, 90, 00, 64]`.
3. **BLE-MIDI timestamp `0x80` внутри SysEx** (`... 7f 80 f7`): прошивка (`base/bsp/chip/usb.c: sysex_byte`) любой байт с битом 7 (кроме F0/F7) считает началом нового статуса и **абортит SysEx-кадр** — LCP/SR не доходили до `app_sysex`. `BleMidiParser` теперь вырезает эти байты (`_clean_sysex`). После фикса: app→`f0 7d 4c 50 01 01 01 1d 01 7f f7` (LCP HELLO), emulator→`f0 7d 4c 50 01 40 01 01 00 2f ... f7` (LCP HELLO_REPLY).
4. **Адрес периферии**: приложение хранит MAC `F1:5B:1D:00:00:01`; мост должен запускаться с ним (default в `--address`).
5. **Префс приложения**: `tutor_physical_firmware` был `x0x` → заменён на `loom8` (через `run-as`), иначе UI/ассистент используют только ноты/Start-Stop.

## 4. Как запускать

1) fm1-live (уже запущен):
```
FM1_USB_TRACE=1 /home/spark/tools/fm1-emu-src/target/release/fm1-live \
  --fwsc /home/spark/Projects/loom8-fw-build/app/build/loom-0.47.fwsc \
  --headless --remote 8137 --usb --midi none \
  --flash /home/spark/Projects/cuttlefish-ble/loom-flash.bin
```
2) BLE-периферия + мост (из `/home/spark/Projects/cuttlefish-ble`, venv):
```
nohup ./venv/bin/python fm1_ble_peripheral.py --debug --log fm1-ble-debug.log > fm1-ble-stdout.log 2>&1 &
```
(параметры по умолчанию: `--netsim android-netsim:127.0.0.1:43073,name=fm1 --chip-name fm1 --name FM-1 --address F1:5B:1D:00:00:01 --ws ws://127.0.0.1:8137 --alsa-port "LOOM-8 FM-1 (emu)"`; после старта fm1-live перезапуск моста требуется, чтобы переподключиться к новым ALSA-портам).
3) Cuttlefish: `adb -s 127.0.0.1:6520`; app `com.toonvank.crate.debug` → вкладка Assistant → «Найти FM-1 по Bluetooth» / «Подключить снова FM-1».

## 5. Доказательства (проверено на работающем Cuttlefish)

- UI после подключения: `Connected · FM-1 · LOOM-8`, кнопка `Disconnect`; app logcat: `MidiManager: openBluetoothDevice() XX:XX:XX:XX:00:01` → `onDeviceOpened()`, `BluetoothMidiDevice: onCharacteristicWrite 0` каждую секунду.
- GATT: `GATT service 03B80E5A-... registered, char 7772E5DB-...`; `CCCD subscription from 43:86:E8:BA:29:7B: notify=True indicate=False`; `ATT_WRITE_COMMAND` handle `0x0201`.
- Запросы app → emulator (после фикса парсера): `f0 7d 4c 50 01 01 01 1d 01 7f f7` (LCP HELLO), `f0 7d 53 52 03 f7` (SR WHERE, раз в секунду); в USB-trace: `usb 245168: OUT [04, f0, 7d, 4c, ...]`, `usb 265329: OUT [04, f0, 7d, 53, 07, 52, 03, f7]`.
- Ответы emulator → app: `usb 245081: IN [...]` → `LCP HELLO_REPLY`: `7d 4c 50 01 40 01 01 00 2f 1f 03 08 20 24 01 00 00` (ver=1, fw=loom 0.47 `0x2f`, caps `0x1ff`, NTRK=8, NSCENE=32, kit0=0x24) → далее `LCP PARAM_DESC (0x45)`, `LCP MSG_CHUNK`, `SR 0x10` строки экрана (`Steps, page 1 of 3. T1 kit, P1, S1: PATTERN ...`, `white keys: steps. PLAY: play. hold a button ...`).
- В логе моста: 41+ строк `fm1-live -> BLE: f0 7d 53 52 10 ...` (notify в GATT) — приложение получает их (UI обновляется и остаётся Connected).
- Сканирование: тап «Найти FM-1 по Bluetooth» → UI `Поиск FM-1…` → `BtScan.ScanController: registerAndStartScan ... stopScan` (устройство найдено за ~12 с; до этого устройство уже находилось в списке скана и подключалось с адресом `F1:5B:1D:00:00:01`).

## 6. Что осталось / ограничения

- **Полный MIDI-функционал через UI ассистента** (ноты, CC, переключение паттернов) не интерактивно проверен: канал двунаправленный и протокол LCP работает (snapshot/PARAM_DESC доходят), но кнопки AI-части требуют API key; проверка «отправить ноту/энкодер из приложения → экран/звук emulator» — следующий шаг (можно через `FM1.getLeds`/`FM1.lcdRevision` перед/после действий).
- **Вкладка Screen** в приложении показывает «Not connected» — это отдельное подключение экрана (свой экземпляр BluetoothMidiDevice/MidiManager), не переиспользует соединение Assistant; при необходимости её нужно подключать отдельно (Connect в той вкладке).
- `dumpsys midi` в guest на момент проверки показывает `Clients: UID 10124 PID 4093 listener count: 1` без списка устройств (приложение использует legacy `BluetoothMidiDevice` API + `MidiManager.openBluetoothDevice()`); на работу это не влияет.
- Прошивка (`base/bsp/chip/usb.c`) абортит USB SysEx на любом байте с битом 7 внутри кадра — мост обязан вырезать BLE-MIDI timestamp-байты (сделано). Любой другой источник BLE-MIDI с вложенными timestamp-байтами потребует того же.
- После рестарта `fm1-live` ALSA-клиент меняет id: мост ищет порт по имени (`fm1-live` + `LOOM-8`) и переподключается только при старте, поэтому перезапускать мост после рестарта эмулятора.
- `python-rtmidi` MidiOut в мосте остался как fallback для коротких (не-SysEx) сообщений, если `AlsaSeqOut` недоступен; основной путь — `AlsaSeqOut`.