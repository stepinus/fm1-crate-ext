# Cuttlefish arm64 с Bluetooth/netsim на хосте spark-asus-gx10 — отчёт

Дата: 2026-01-02. Хост: Omarchy (Arch-like), aarch64, kernel 7.3.8-26-omarchy, 20 ядер, 121 GiB RAM, /dev/kvm 0666, /home 52 GiB free (после установки).
Лог установки/вывода команд: `/home/spark/Projects/cuttlefish-setup.log`.

## Итог: РАБОТАЕТ

- Cuttlefish booted: build **17364428** (`aosp-android-latest-release/aosp_cf_arm64_only_phone-userdebug`), Android **17**, `ro.product.cpu.abi = arm64-v8a`, `sys.boot_completed = 1`, KVM/crosvm.
- Bluetooth: `dumpsys bluetooth_manager` → **State: ON**, Address **02:00:00:00:00:00**, Name `Cuttlefish arm64 phone 64-bit only`. Работает через **netsimd 1.0.21 (aarch64) + root-canal** (штатный стек из `cvd-host_package`), HCI порт 7300, gRPC 36783/43073, test 7500, чип `BLUETOOTH` у устройства `0.0.0.0:6520`, в netsim есть 2 дефолтных BLE-маячка (`gDevice-beacon-1/2`).
- BLE-скан из приложения: `BtScan.ScanManager startScan (LOW_LATENCY)` → HCI-команды → **`Le scan:enabled … results: 44`**, 24+ scan results от netsim-маячков; `netsim_session_stats.json`: LE tx/rx ненулевые. FM-1 в скане нет — ожидаемо.
- MIDI: `dumpsys midi` работает (`MIDI Manager State: Devices: Clients:`), после добавления `android.software.midi.xml` (см. «Блокер MIDI»). Приложение регистрирует MIDI-клиент (`Client: UID 10124 ... listener count: 1`).
- APK **fm1-assistant v0.8.0-beta.5**: `com.toonvank.crate.debug`, SHA256 совпал с опубликованным (`0bae8a75…1629c6`), установлен, **запускается**, UI работает («Assistant → Bluetooth MIDI → Найти FM-1 по Bluetooth»), процесс жив, крашей нет. Скриншоты: `fm1-app-screen1.png`, `fm1-app-ble-scan.png`.

## Что установлено (где лежит)

| Что | Путь |
|---|---|
| Образ + host tools (fetch) | `/home/spark/Projects/cuttlefish/cfdata` (2.8 GB) |
| Скачанные архивы (копия host pkg + .deb) | `/home/spark/Projects/cuttlefish/downloads` (855 MB) |
| Host-бинарники `cvd` 1.60.2 и др. (из официального deb `cuttlefish-base 1.60.2 arm64`) | `/usr/lib/cuttlefish-common/{bin,etc,lib64,usr}`, symlink `/usr/bin/cvd` |
| Данные/диски/логи инстанса | `/var/tmp/cvd/1000/1798859123092978/home/cuttlefish/{instances/cvd-1,assembly}` |
| Логи netsim/root-canal | `/tmp/android-spark/netsimd/netsim_{stdout,stderr}.log`, `/tmp/netsim.ini` |
| Скрипт-обёртка `cvd` (группы) | `/home/spark/Projects/cuttlefish/cvd.sh` |
| Скрипт включения MIDI | `/home/spark/Projects/cuttlefish/enable-midi.sh` |
| APK | `/home/spark/Projects/fm1-crate-v0.8.0-beta.5-debug.apk` |

`cfdata/bin/netsimd` и `cfdata/bin/root-canal` — **нативные aarch64** (в host-пакете теперь есть). `cvd` в `cvd-host_package.tar.gz` **нет** (launch_cvd exec'ит `cvd`); взят из офиц. apt-репозитория Google `https://us-apt.pkg.dev/projects/android-cuttlefish-artifacts` (`cuttlefish-base_1.60.2_arm64*.deb`, ~110 MB), распакован в систему вручную (на Arch нет dpkg). AUR-пакеты `cuttlefish-base-git/user-git` — 2024, не использованы.

## Что пришлось сделать на Arch-хосте (аналог Debian postinst)

Выполнено под sudo (пароль из `/home/spark/SUDO_PASS.txt`, в лог не пишется):
1. `pacman -S dnsmasq` (нужен для host-resources и DHCP гостевых tap/bridge).
2. Группа `cvdnetwork`, `usermod -aG kvm,cvdnetwork,render spark`.
3. `modprobe vhci-hcd vhost_net vhost_vsock`; `/etc/modules-load.d/cuttlefish-common.conf`; udev `/etc/udev/rules.d/88-cuttlefish-base.rules` (cdc_ncm → cvd-ebr), `/etc/NetworkManager/conf.d/99-cuttlefish.conf` (unmanaged cvd-*), `/etc/sysctl.d/90-cuttlefish-ip-forward.conf` (ip_forward=1), `/etc/security/limits.d/1_cuttlefish.conf`.
4. `mkdir /var/empty`; `setcap cap_net_admin,cap_net_bind_service,cap_net_raw=+ep /usr/lib/cuttlefish-common/bin/cvdalloc`; `setcap cap_setgid=+ep …/cvd_refresh_groups`.
5. Lock-файлы `cuttlefish-host-resources`: `/var/tmp/cvd` 1777 root, `/var/tmp/cvd/lock` 0755 root, `local-instance-1..63.lock` root:root 0666 (без них `cvd create` падает «Failed to open lock file … ensure cuttlefish-host-resources service is running»).
6. Скрипт `/usr/lib/cuttlefish-common/cuttlefish-host-resources start` (из deb; в `/etc/default/cuttlefish-host-resources` оставлено `allocate_static_resources=1`) — создаёт `cvd-ebr`, `cvd-wbr`, tap-устройства `cvd-etap-*`, `cvd-wtap-*`, `cvd-mtap-*`, `cvd-wifiap-*`, dnsmasq и nftables. Без этого `cvd create` падает `ValidateTapDevices: Tap interface does not exist`. Для Arch понадобился stub `/lib/lsb/init-functions` (log_daemon_msg/log_end_msg). **После перезагрузки хоста этот start надо повторить** (или поставить юнит systemd из `debroot/data/lib/systemd/system/cuttlefish-host-resources.service`).

## Точные команды запуска (с Bluetooth)

```bash
cd /home/spark/Projects/cuttlefish

# 0) (один раз после ребута хоста) сетевые ресурсы:
cat /home/spark/SUDO_PASS.txt | sudo -S sh /usr/lib/cuttlefish-common/cuttlefish-host-resources start

# 1) старт (первый раз — create, дальше stop/start):
./cvd.sh create --host_path=/home/spark/Projects/cuttlefish/cfdata \
                --product_path=/home/spark/Projects/cuttlefish/cfdata \
                --enable_host_bluetooth=true
# либо, если инстанс уже создан:
./cvd.sh start        # ./cvd.sh stop — остановить; ./cvd.sh status; ./cvd.sh logs
# ./cvd.sh == sudo -u spark -g cvdnetwork cvd ... (нужны группы kvm,cvdnetwork,render)

# 2) adb (serial 127.0.0.1:6520):
adb connect 127.0.0.1:6520
adb -s 127.0.0.1:6520 shell getprop ro.product.cpu.abi     # arm64-v8a
adb -s 127.0.0.1:6520 shell dumpsys bluetooth_manager | head
adb -s 127.0.0.1:6520 shell dumpsys midi
```

Флаги Bluetooth (актуальный `cvd create --help`):
- `--enable_host_bluetooth=true` — включён по умолчанию для crosvm («Always on except with qemu»); передан явно.
- `--netsim_bt` — **deprecated / no-op**: «Bluetooth radio is always connected to netsim».
- `--netsim=true|--netsim_modem --netsim_nfc --netsim_uwb` — experimental, подключает другие радио к netsim.
- `--rootcanal_args=…`, `--rootcanal_instance_num=N` — доп. аргументы/шаринг rootcanal (по умолчанию rootcanal встроен в netsimd, `start_rootcanal=False`).
- Web UI: `https://localhost:8443` (в `cvd status` также `web_access` https://localhost:1443/devices/cvd_1-1-1/files/client.html).

## APK fm1-assistant beta.5 — что делал

```bash
adb -s 127.0.0.1:6520 install -r /home/spark/Projects/fm1-crate-v0.8.0-beta.5-debug.apk   # Success
# runtime-разрешения (иначе BLE-скан не стартует):
adb -s 127.0.0.1:6520 shell pm grant com.toonvank.crate.debug android.permission.BLUETOOTH_SCAN
adb -s 127.0.0.1:6520 shell pm grant com.toonvank.crate.debug android.permission.BLUETOOTH_CONNECT
adb -s 127.0.0.1:6520 shell pm grant com.toonvank.crate.debug android.permission.POST_NOTIFICATIONS
adb -s 127.0.0.1:6520 shell am start -n com.toonvank.crate.debug/com.toonvank.crate.MainActivity
```
Проверено: экраны Discover/Library/Samples/Models/Assistant/My FM-1 открываются; кнопка «Найти FM-1 по Bluetooth» запускает BLE-скан, UI «Поиск FM-1…», через ~12 с возвращается в «Найти FM-1 по Bluetooth» (FM-1 не найден — ожидаемо), лог скана в logcat/dumpsys.

## Блокеры / что важно знать

1. **В образе нет MIDI (android.software.midi) — приложение падало на старте**:
   `NullPointerException: null cannot be cast to non-null type android.media.midi.MidiManager` в `MidiTransport.<init>` (`getSystemService(MIDI_SERVICE)` = null, т.к. в `aosp_cf_arm64_only_phone` нет feature `android.software.midi` и сервиса `midi`).
   **Обход (рабочий, проверен):** `adb root; adb remount` → `adb reboot` (активировать overlayfs) → `adb root; adb remount` → записать `/system/etc/permissions/android.software.midi.xml` (`<feature name="android.software.midi" />`) → `adb reboot`. После этого `pm list features` показывает `android.software.midi`, `service list` — `midi: [android.media.midi.IMidiManager]`, `dumpsys midi` работает, приложение запускается и держит MIDI-клиент. Скрипт: `enable-midi.sh`.
   Это изменение живёт в overlayfs гостя (`/mnt/scratch/overlay`), **переживает `adb reboot` и `cvd stop/start`**, но теряется при `cvd remove`/`cvd reset`/новом `cvd create` — тогда повторить `enable-midi.sh` + reboot. (`/vendor` ro erofs, но файл кладётся в `/system/etc/permissions` — достаточно.)
   Альтернатива «по-белому» — собрать/взять образ с включённым MIDI (product makefile / devices config), в готовом CI-образе этого нет.
2. **`cvd` CLI отсутствует в `cvd-host_package.tar.gz`** — взят из официального deb `cuttlefish-base 1.60.2` (apt-репозиторий Google). Хост-пакет и образ — один билд 17364428, `cvd` 1.60.2 с ним совместим (verified boot/status/create).
3. **`cvd create` без групп** падает на `cvd setup`/lock/tap — см. раздел выше; скрипт `cvd.sh` решает (sudo -u spark -g cvdnetwork).
4. **После ребута хоста** нужно заново запустить `cuttlefish-host-resources start` (tap/bridge/dnsmasq/lock-файлы) либо поставить systemd-юнит (файл есть в `debroot/data/lib/systemd/system/cuttlefish-host-resources.service`; init-скрипт рассчитан на `/etc/init.d`).
5. `dumpsys bluetooth_manager` в userdebug маскирует адрес как `XX:XX:XX:XX:00:00`; реальный адрес `02:00:00:00:00:00` виден в `settings get secure bluetooth_address` / rootcanal-логах.
6. В AUR нет годного aarch64-стека Cuttlefish (только `cuttlefish-base-git/user-git` 2024 г.); установка сделана из upstream-артефактов Google, как и планировалось.

## Как проверять состояние (шпаргалка)

```bash
./cvd.sh status | grep -E 'status|adb_serial|instance_dir'
adb -s 127.0.0.1:6520 shell dumpsys bluetooth_manager | grep -E 'State:|Address:|Name:'
adb -s 127.0.0.1:6520 shell dumpsys midi
grep -a -E 'Netsim Version|Hci socket|gRPC port|AddChip' /tmp/android-spark/netsimd/netsim_stderr.log
cat /tmp/android-spark/netsimd/netsim_session_stats.json   # tx/rx LE counters
```
