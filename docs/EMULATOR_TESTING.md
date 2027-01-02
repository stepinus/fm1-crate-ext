# Эмуляторный стенд: Cuttlefish arm64 + BLE-MIDI FM-1

Практический runbook для агента: как поднять, проверить и протестировать
`fm1-assistant` без реального FM-1. Стенд проверен 2027-01-02 на хосте
`spark-asus-gx10` (Omarchy/Arch-like, aarch64, KVM): **работает end-to-end** —
Cuttlefish arm64 Android 17 с Bluetooth через netsim/rootcanal, виртуальная
BLE-MIDI периферия `FM-1` (Bumble) и `fm1-live` с прошивкой LOOM-8 `loom-0.47`.

## 1. Что работает сейчас (факты стенда)

| Компонент | Состояние / путь |
|---|---|
| Эмулятор | Cuttlefish, образ `aosp-android-latest-release/aosp_cf_arm64_only_phone-userdebug`, сборка **17364428**, Android **17**, `arm64-v8a`, KVM/crosvm |
| Host tools | `cvd` **1.60.2** (`/usr/bin/cvd` → `/usr/lib/cuttlefish-common/bin/cvd`), образ и host tools в `/home/spark/Projects/cuttlefish/cfdata` (2.8 GB) |
| Bluetooth | `netsimd` **1.0.21** (aarch64) + встроенный **root-canal**; HCI порт **7300**, test **7500**, gRPC порт меняется при рестарте (см. `/tmp/netsim.ini`; в проверочном прогоне был **43073**, раньше **36783**) |
| ADB | serial **`127.0.0.1:6520`** (зафиксирован в инстансе) |
| Web UI | `https://localhost:8443` |
| MIDI в госте | включается вручную: `tools/emulator/cuttlefish/enable-midi.sh`; после этого `dumpsys midi` работает, приложение не падает на `MidiManager` |
| APK | `fm1-assistant`, debug-пакет **`com.toonvank.crate.debug`**, activity `com.toonvank.crate.MainActivity`; ставится из `app/build/outputs/apk/debug/app-debug.apk` (или `app/build/outputs/apk/debug/app-debug.apk` после `./gradlew :app:assembleDebug`) |
| BLE-MIDI периферия | Bumble-скрипт `tools/emulator/ble-midi/fm1_ble_peripheral.py`: рекламирует `FM-1`, адрес **`F1:5B:1D:00:00:01`**, сервис BLE-MIDI `03B80E5A-EDE8-4B33-A751-6CE34EC4C700`, характеристика `7772E5DB-3868-4112-A1A9-F2669D106BF3`; подключается к netsim как чип `fm1` |
| Прошивка в эмуляторе | `fm1-live` с `/home/spark/Projects/loom8-fw-build/app/build/loom-0.47.fwsc`, `--usb --midi none --remote 8137`, flash `/home/spark/Projects/cuttlefish-ble/loom-flash.bin` |
| Мост | `fm1_ble_peripheral.py` → `alsaseq_out.py` → ALSA-порт `LOOM-8 FM-1 (emu)` (`fm1-live`); обратно notify в GATT |
| Проверенный результат | UI: **`Connected · FM-1 · LOOM-8`**; LCP `HELLO` → `HELLO_REPLY`, `SR WHERE` → строки экрана; notify доходят до приложения |

Артефакты прошлого прогона на хосте (вне git):

- `/home/spark/Projects/cuttlefish/` — образ, `cvd.sh`, `enable-midi.sh`, логи, скриншоты
- `/home/spark/Projects/cuttlefish-ble/` — venv (`bumble`, `rtmidi`, `websockets`), логи `fm1-ble-debug.log`, `fm1-live-trace.log`, `fm1-ble-stdout.log`, `crate.xml`
- `/home/spark/Projects/cuttlefish-setup.log`, `/home/spark/Projects/cuttlefish-ble-fm1-setup.log`
- `/home/spark/Projects/fm1-cuttlefish-report.md`, `/home/spark/Projects/fm1-cuttlefish-ble-report.md`
- скриншоты `/home/spark/Projects/fm1-cuttlefish-connected.png`, `fm1-cuttlefish-scan.png`

В репозитории сохранены копии отчётов и скриптов — см. раздел «Ссылки».

## 2. Запуск стенда по шагам

Все команды ниже — для хоста `spark-asus-gx10`. Обёртки лежат в репозитории в
`tools/emulator/`; хостовые оригиналы — в `/home/spark/Projects/cuttlefish*`.
Секретов в репозитории нет: пароль для `sudo`/`cvd.sh` берётся из файла вне
git (`/home/spark/SUDO_PASS.txt`).

### 2.1 После перезагрузки хоста: сетевые ресурсы

Без tap/bridge/dnsmasq/lock-файлов `cvd create/start` падает
(`Tap interface does not exist` / `Failed to open lock file`). Один раз после
каждого ребута хоста:

```bash
sudo sh /usr/lib/cuttlefish-common/cuttlefish-host-resources start
```

(в проверочном логе это запускалось от root через `sudo -S`; пароль не хранить в
репозитории/доках). Проверка: появились интерфейсы `cvd-ebr`, `cvd-wbr`,
`cvd-etap-*`, `cvd-wtap-*`, `cvd-mtap-*`, `cvd-wifiap-*`, процессы `dnsmasq` и
nftables-таблицы `ip cuttlefish_nat`, `bridge cuttlefish_bridge`.

### 2.2 Cuttlefish: create / start / stop / status

```bash
cd /home/spark/Projects/fm1-crate
S=127.0.0.1:6520

# Первый раз (инстанс ещё не создан):
tools/emulator/cuttlefish/cvd.sh create \
  --host_path=/home/spark/Projects/cuttlefish/cfdata \
  --product_path=/home/spark/Projects/cuttlefish/cfdata \
  --enable_host_bluetooth=true

# Если инстанс уже создан (обычный случай):
tools/emulator/cuttlefish/cvd.sh start
tools/emulator/cuttlefish/cvd.sh status
# tools/emulator/cuttlefish/cvd.sh stop
# tools/emulator/cuttlefish/cvd.sh logs
```

`cvd.sh` — это `sudo -u spark -g cvdnetwork cvd ...`: нужны группы
`kvm,cvdnetwork,render`, иначе `cvd` ругается на `cvd setup`/lock/tap.

Проверка готовности:

```bash
adb connect $S
adb -s $S shell getprop sys.boot_completed     # 1
adb -s $S shell getprop ro.product.cpu.abi     # arm64-v8a
adb -s $S shell getprop ro.build.fingerprint   # .../CP4A.261205.010/17364428:userdebug/test-keys
adb -s $S shell dumpsys bluetooth_manager | grep -E 'State:|Address:|Name:'
# State: ON ; Address: XX:XX:XX:XX:00:00 (маскирован); Name: Cuttlefish arm64 phone 64-bit only
adb -s $S shell settings get secure bluetooth_address   # 02:00:00:00:00:00
```

Флаги Bluetooth: `--enable_host_bluetooth=true` (для crosvm включён по
умолчанию); `--netsim_bt` — deprecated/no-op («radio is always connected to
netsim»); `--netsim`/`--netsim_modem`/`--netsim_nfc`/`--netsim_uwb` — для
остальных радио. `cvd` в `cvd-host_package.tar.gz` нет — он из deb
`cuttlefish-base 1.60.2` (apt-репозиторий Google), уже установлен в систему.

Порты netsim после старта/рестарта:

```bash
grep -a -E 'Netsim Version|gRPC port|Hci socket|Rootcanal test|AddChip' \
  /tmp/android-spark/netsimd/netsim_stderr.log | tail -20
cat /tmp/netsim.ini      # pid, hci.port=7300, tcp.port, grpc.port, test.port=7500
cat /tmp/android-spark/netsimd/netsim_session_stats.json   # LE tx/rx счётчики
```

### 2.3 MIDI-фича в госте и когда она теряется

В образе `aosp_cf_arm64_only_phone` нет `android.software.midi`: `SystemServer`
не поднимает MidiService, `dumpsys midi` отвечает `Can't find service: midi`,
а приложение падает на старте:

```
NullPointerException: null cannot be cast to non-null type android.media.midi.MidiManager
  at com.toonvank.crate.MidiTransport.<init>(MidiTransport.kt:19)
```

Обход живёт в overlayfs гостя (`/mnt/scratch/overlay`) и **переживает
`adb reboot` и `cvd stop/start`**, но **теряется при `cvd remove`, `cvd reset`
и новом `cvd create`**. Тогда повторить (на свежем инстансе сначала включается
overlayfs):

```bash
S=127.0.0.1:6520
# 1) только для свежего инстанса: активировать overlayfs (нужен reboot)
adb -s $S root
adb -s $S remount          # "Verity disabled; overlayfs enabled."
adb -s $S reboot
# дождаться загрузки (adb wait-for-device + sys.boot_completed=1), затем:
tools/emulator/cuttlefish/enable-midi.sh $S   # root, remount, запись XML
adb -s $S reboot           # чтобы overlayfs подхватил permission-файл
```

`enable-midi.sh` пишет `/system/etc/permissions/android.software.midi.xml`:

```xml
<?xml version="1.0" encoding="utf-8"?>
<permissions>
    <feature name="android.software.midi" />
</permissions>
```

Проверка:

```bash
adb -s $S shell pm list features | grep android.software.midi
adb -s $S shell service list | grep -E 'midi'
adb -s $S shell dumpsys midi     # "MIDI Manager State: Devices: Clients:"
```

### 2.4 `fm1-live` (эмулятор прошивки LOOM-8)

Запускать **до** BLE-моста: мост находит ALSA-порт по имени при старте.

```bash
FM1_USB_TRACE=1 \
/home/spark/tools/fm1-emu-src/target/release/fm1-live \
  --fwsc /home/spark/Projects/loom8-fw-build/app/build/loom-0.47.fwsc \
  --headless --remote 8137 --usb --midi none \
  --flash /home/spark/Projects/cuttlefish-ble/loom-flash.bin \
  > /home/spark/Projects/cuttlefish-ble/fm1-live.log 2>&1 &
```

Даёт ALSA-порт `fm1-live:LOOM-8 FM-1 (emu)` (обычно `129:0` на запись и `128:0`
на чтение — id могут меняться после рестарта, мост ищет по имени) и WebSocket
JSON-RPC на `127.0.0.1:8137`. USB-trace (`FM1_USB_TRACE=1`) показывает обмен
SysEx с виртуальной прошивкой — по нему видно `SR`/`LCP`.

### 2.5 BLE-MIDI периферия FM-1 (Bumble на netsim) + мост

Порт gRPC у netsim **не константа** — берётся из `/tmp/netsim.ini` после
каждого рестарта `cvd`. Скрипт по умолчанию использует `43073`, но правильнее
передавать актуальный порт явно:

```bash
cd /home/spark/Projects/fm1-crate
GRPC_PORT=$(grep -ao 'grpc.port=[0-9]*' /tmp/netsim.ini | cut -d= -f2)
echo "netsim gRPC port: $GRPC_PORT"

nohup /home/spark/Projects/cuttlefish-ble/venv/bin/python \
  tools/emulator/ble-midi/fm1_ble_peripheral.py \
  --debug \
  --log /home/spark/Projects/cuttlefish-ble/fm1-ble-debug.log \
  --transport "android-netsim:127.0.0.1:${GRPC_PORT},name=fm1" \
  > /home/spark/Projects/cuttlefish-ble/fm1-ble-stdout.log 2>&1 &
```

Параметры по умолчанию: `--name FM-1`, `--address F1:5B:1D:00:00:01`,
`--ws ws://127.0.0.1:8137`, `--alsa-port "LOOM-8 FM-1 (emu)"`. Успех в логе:

```
netsim chip connected
controller powered on; public address ...
GATT service 03B80E5A-EDE8-4B33-A751-6CE34EC4C700 registered, char 7772E5DB-3868-4112-A1A9-F2669D106BF3
advertising as 'FM-1' with BLE-MIDI service
```

**После каждого рестарта `fm1-live` мост надо перезапустить**: он подключается
к ALSA-порту один раз при старте (`ALSA: MIDI OUT (seq) -> ...`), а новый
`fm1-live` создаёт новый ALSA-клиент/порт.

### 2.6 Установка APK, prefs и запуск приложения

```bash
S=127.0.0.1:6520
cd /home/spark/Projects/fm1-crate

# собрать debug APK (или взять готовый)
source /home/spark/Projects/fm1-env.sh
./gradlew :app:assembleDebug --console=plain
adb -s $S install -r app/build/outputs/apk/debug/app-debug.apk

# runtime-разрешения (без них BLE-скан не стартует)
adb -s $S shell pm grant com.toonvank.crate.debug android.permission.BLUETOOTH_SCAN
adb -s $S shell pm grant com.toonvank.crate.debug android.permission.BLUETOOTH_CONNECT
adb -s $S shell pm grant com.toonvank.crate.debug android.permission.POST_NOTIFICATIONS

# prefs для подключения к виртуальной периферии
# ВАЖНО: сначала остановить приложение, иначе SharedPreferences затрёт файл из кэша.
adb -s $S shell am force-stop com.toonvank.crate.debug
adb -s $S push /home/spark/Projects/cuttlefish-ble/crate.xml /data/local/tmp/crate.xml
adb -s $S shell "run-as com.toonvank.crate.debug sh -c 'mkdir -p shared_prefs && cp /data/local/tmp/crate.xml shared_prefs/crate.xml'"
```

Содержимое `shared_prefs/crate.xml` (минимум, что нужно стенду):

```xml
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <string name="assistant_session_id">session_1798859639451_d33abca1</string>
    <string name="ble_midi_name">FM-1</string>
    <string name="tutor_physical_firmware">loom8</string>
    <string name="ble_midi_mac">F1:5B:1D:00:00:01</string>
</map>
```

Проверка и запуск:

```bash
adb -s $S shell run-as com.toonvank.crate.debug cat shared_prefs/crate.xml
adb -s $S shell am start -n com.toonvank.crate.debug/com.toonvank.crate.MainActivity
```

### 2.7 Проверка состояния (шпаргалка)

```bash
S=127.0.0.1:6520
tools/emulator/cuttlefish/cvd.sh status | grep -E 'status|adb_serial|instance_dir'
adb -s $S shell dumpsys bluetooth_manager | grep -E 'State:|Address:|Name:'
adb -s $S shell dumpsys midi
adb -s $S shell pm list features | grep android.software.midi
ps aux | grep -E 'fm1-live|fm1_ble_peripheral|netsimd' | grep -v grep
tail -50 /home/spark/Projects/cuttlefish-ble/fm1-ble-debug.log
grep -a -E 'usb |OUT |IN ' /home/spark/Projects/cuttlefish-ble/fm1-live-trace.log | tail -30
```

## 3. Как гонять тесты

### 3.1 JVM-тесты (обязательная проверка перед коммитом)

```bash
cd /home/spark/Projects/fm1-crate        # или worktree
source /home/spark/Projects/fm1-env.sh   # JDK 17, Android SDK, GRADLE_USER_HOME, TMPDIR
./gradlew :core:jvmTest --console=plain
```

Отчёты:

- HTML: `core/build/reports/tests/jvmTest/index.html`
- XML: `core/build/test-results/jvmTest/*.xml` (сумма `tests`/`failures`)
- Лог прогона при необходимости: `tee` в файл под `/home/spark/...` (не в `/tmp`)

На коммите `docs/emulator-testing` (поверх beta.6) прогон даёт **568 тестов,
0 failures, 0 errors, 0 skipped** (в beta.5 было 562; `TutorHiddenTest` добавил
ещё 6). Если `gradle` недоступен или нет `fm1-env.sh` — сообщить явно, не
выдумывать результат.

### 3.2 E2E на стенде: скан → connect → LCP/SR

Предусловия: Cuttlefish запущен, MIDI-фича активна, `fm1-live` и мост запущены
(мост — после `fm1-live`), APK установлен, prefs записаны, разрешения выданы.

1. Открыть приложение (`am start` выше), вкладка **Assistant** → карточка
   **Bluetooth MIDI** → нажать **«Найти FM-1 по Bluetooth»** (или
   **«Подключить снова FM-1»**).
2. В UI на ~12 секунд появляется **`Поиск FM-1…`**, затем устройство находится и
   подключается. Итог: **`Connected · FM-1 · LOOM-8`**, кнопка `Disconnect`.
3. Логи/доказательства:
   - app logcat: `MidiManager: openBluetoothDevice() ...` → `onDeviceOpened()`,
     `BluetoothMidiDevice: onCharacteristicWrite 0` раз в секунду;
   - `fm1-ble-debug.log`: `CCCD subscription from ... notify=True`, `GATT write
     (... bytes) ... 80 80 f0 7d 53 52 03 80 f7`, `BLE -> fm1-live: f0 7d 53 52
     03 f7`, `fm1-live -> BLE: f0 7d 53 52 10 ...`;
   - `fm1-live-trace.log`: `OUT [04, f0, 7d, 53, 07, 52, 03, f7]` (SR WHERE),
     `IN [04, f0, 7d, 4c, 04, 50, 01, 40, ...]` (LCP HELLO_REPLY от `loom-0.47`),
     `IN ... f0 7d 53 04 52 10 ...` (строки экрана `Steps, page 1 of 3...`).
4. Полезные команды наблюдения:

```bash
S=127.0.0.1:6520
adb -s $S logcat -d | grep -E 'BtScan|MidiManager|BluetoothMidiDevice|MidiTransport' | tail -50
adb -s $S logcat -c && adb -s $S logcat | grep -E 'BtScan|MidiManager|BluetoothMidiDevice'
tail -f /home/spark/Projects/cuttlefish-ble/fm1-ble-debug.log
tail -f /home/spark/Projects/cuttlefish-ble/fm1-live-trace.log
adb -s $S shell dumpsys bluetooth_manager | grep -E 'State:|Le scan|Address'
```

Ожидаемые SysEx-маркеры (после снятия BLE-MIDI таймстемпов):

- app → emulator: `f0 7d 4c 50 01 01 01 1d 01 7f f7` (LCP HELLO),
  `f0 7d 53 52 03 f7` (SR WHERE, раз в секунду);
- emulator → app: `f0 7d 4c 50 01 40 ... f7` (HELLO_REPLY: ver=1, fw=loom 0.47
  `0x2f`, caps `0x1ff`, NTRK=8, NSCENE=32), далее LCP PARAM_DESC `0x45`,
  MSG_CHUNK и `SR 0x10` строки экрана.

Ограничение e2e: это ручной/полуручной smoke через UI. Автотеста, который
поднимает весь стенд и жмёт кнопки, в репозитории нет.

## 4. Исправленные грабли (не наступать снова)

1. **ALSA SysEx через ctypes, не через `python-rtmidi` MidiOut.** MidiOutAlsa
   кодирует SysEx через `snd_midi_event_encode` и получает `SND_SEQ_EVENT_NONE`
   (`incomplete message`) — SysEx теряется. В `alsaseq_out.py` используется
   `SND_SEQ_EVENT_SYSEX` (`snd_seq_ev_ext{len;ptr}`) напрямую через libasound.
2. **`snd_midi_event_encode` пишет в mutable-буфер.** Нельзя передавать
   `byref(ev)`/`bytes(ev)` как копию: короткие сообщения уходили нулевыми.
   Нужен `evbuf = (ctypes.c_uint8*28)()`, затем `bytearray(bytes(evbuf))`.
   Layout события 28 байт: type@0, flags@1, tag@2, queue@3, time@4, source@12,
   dest@14, data/ext@16.
3. **BLE-MIDI timestamp внутри SysEx.** Android вставляет байты с битом 7
   (например `80`) внутрь SysEx, в том числе перед `f7`. Прошивка
   (`base/bsp/chip/usb.c: sysex_byte`) любой байт с битом 7, кроме F0/F7,
   считает новым статусом и **абортит SysEx-кадр** — LCP/SR не доходили.
   `BleMidiParser._clean_sysex` вырезает такие байты. Любой другой BLE-MIDI
   источник с вложенными таймстемпами требует того же.
4. **Адрес периферии.** Приложение хранит MAC `F1:5B:1D:00:00:01` в
   `ble_midi_mac`; мост должен запускаться с этим адресом (дефолт `--address`).
   Адрес в `netsim`/Bumble и prefs должны совпадать.
5. **Prefs `tutor_physical_firmware=loom8`.** Если стоит `x0x`, UI/ассистент
   используют только ноты/Start-Stop и не видят LCP-возможности LOOM-8.
   Менять при остановленном приложении (см. §2.6).
6. **Перезапуск моста после `fm1-live`.** Мост ищет ALSA-порт по имени только
   при старте; после рестарта `fm1-live` старый порт исчезает. Порядок:
   `fm1-live` → мост.
7. **Порт gRPC netsim меняется.** После `cvd stop/start` или рестарта
   `netsimd` дефолтный `43073` может не совпасть. Брать `grpc.port` из
   `/tmp/netsim.ini` и передавать `--transport`.
8. **`dumpsys midi` пустой, приложение падает на `MidiManager`.** Это не баг
   приложения, а отсутствие `android.software.midi` в образе — выполнить §2.3.
9. **Вкладка Screen — отдельное соединение.** Она показывает `Not connected`,
   даже когда Assistant уже `Connected · FM-1 · LOOM-8`: Screen создаёт свой
   экземпляр `BluetoothMidiDevice`/`MidiManager` и не переиспользует соединение
   Assistant. Для проверки экрана нужно нажать Connect и там (либо смотреть
   `SR` через Assistant/логи).
10. **AI-часть требует ключ RouterAI.** Чат/инструменты AI в Assistant требуют
    OpenAI-совместимый endpoint (по умолчанию RouterAI) и API key, который
    вводится в настройках приложения. **Ключ нельзя хранить в репозитории,
    документации, логах и коммитах.** Без ключа AI-кнопки не проверяются;
    LCP/экран/скан работают без него.
11. **`dumpsys midi` неполный.** В госте может показывать только
    `Clients: UID 10124 PID ... listener count: 1` без списка устройств — это
    нормально для legacy `BluetoothMidiDevice` + `MidiManager.openBluetoothDevice()`;
    на работу не влияет.
12. **`cvd` и группы.** `cvd` из `cvd-host_package.tar.gz` отсутствует; без
    групп `kvm,cvdnetwork,render` падает `cvd setup`/lock/tap; использовать
    `tools/emulator/cuttlefish/cvd.sh`. После ребута хоста повторить
    `cuttlefish-host-resources start` (§2.1).
13. **`enable-midi.sh` на свежем инстансе.** overlayfs включается только после
    первого `adb root; adb remount; adb reboot`; затем скрипт и ещё один reboot.
    После `cvd stop/start` overlay сохраняется — повторять не нужно.

## 5. Ограничения: что не тестируется на этом стенде

- **USB passthrough / USB-MIDI.** В текущем запуске crosvm идёт с `--no-usb`;
  в QEMU на хосте нет `usb-midi` и `usb-host`, нет `dummy_hcd`/UDC. Реальный
  USB-транспорт FM-1 (установка прошивки, `.loom8` restore, банк сэмплов)
  через этот стенд **не проверить** — для них нужен реальный телефон + FM-1.
  По BLE прошивка отдаёт только урезанный LCP (control, notes/CC, паттерны);
  `.loom8` и bank-операции требуют USB.
- **Реальное железо FM-1.** Скан находит только виртуальную периферию `FM-1`
  из `fm1_ble_peripheral.py`; реальные BLE-устройства и поведение прошивки на
  железе не проверяются.
- **Полный интерактивный MIDI-функционал через UI.** Проверены скан, connect,
  LCP handshake, SR-строки и notify; отправка нот/CC/энкодеров кнопками UI и
  влияние на звук/экран — следующий шаг (можно через `FM1.getLeds`/`lcdRevision`
  до/после действия).
- **AI-функции Assistant** — требуют RouterAI key в настройках приложения
  (ключ не хранится в репозитории/доках).
- **Экран (Screen tab)** — отдельное подключение, не делит сессию Assistant.
- **Автотесты на устройстве** — в репозитории нет instrumentation/e2e-раннера
  для этого стенда; `:core:jvmTest` покрывает протокол/логику на JVM.

## 6. Ссылки

В репозитории:

- [cuttlefish-report.md](emulator/cuttlefish-report.md) — отчёт по установке
  Cuttlefish arm64, Bluetooth/netsim/rootcanal, MIDI-overlay, APK
- [cuttlefish-ble-report.md](emulator/cuttlefish-ble-report.md) — отчёт по
  BLE-MIDI периферии FM-1 и мосту к `fm1-live` (архитектура, доказательства)
- [tools/emulator/cuttlefish/README.md](../tools/emulator/cuttlefish/README.md),
  [cvd.sh](../tools/emulator/cuttlefish/cvd.sh),
  [enable-midi.sh](../tools/emulator/cuttlefish/enable-midi.sh)
- [tools/emulator/ble-midi/README.md](../tools/emulator/ble-midi/README.md),
  [fm1_ble_peripheral.py](../tools/emulator/ble-midi/fm1_ble_peripheral.py),
  [alsaseq_out.py](../tools/emulator/ble-midi/alsaseq_out.py)
- [PHYSICAL_TUTOR.md](PHYSICAL_TUTOR.md) — протокол USB/MIDI реального FM-1
- [SKILLS.md](../SKILLS.md) — правила работы с репозиторием; [README.md](../README.md)

Внешние материалы на хосте (не в git):

- `/home/spark/Projects/cuttlefish-setup.log`,
  `/home/spark/Projects/cuttlefish-ble-fm1-setup.log` — полные логи запуска
- `/home/spark/Projects/fm1-midi-emulator-research.md`,
  `/home/spark/Projects/fm1-emulator-bt-build-research.md`,
  `/home/spark/Projects/fm1-waydroid-bt-research.md`,
  `/home/spark/Projects/fm1-android-emulators-arch.md` — исследование
  альтернатив (почему выбран Cuttlefish, а не Waydroid/пересборка эмулятора)
- `/home/spark/Projects/cuttlefish/`, `/home/spark/Projects/cuttlefish-ble/` —
  рабочие каталоги стенда (образ, venv, логи, скриншоты)