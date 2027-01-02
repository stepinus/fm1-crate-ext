# Cuttlefish helpers (копия рабочих скриптов стенда)

Скопировано из `/home/spark/Projects/cuttlefish/` для версионирования вместе с
документацией. Пути к образу и системным бинарникам остаются хостовыми — это
обёртки для конкретной машины `spark-asus-gx10` (Omarchy/aarch64, KVM).

- `cvd.sh` — запуск `cvd` от пользователя `spark` с группами `cvdnetwork` и
  `kvm`/`render` (иначе `cvd setup`/lock/tap падают). Пароль для `sudo -S`
  читается из файла вне репозитория:
  `/home/spark/SUDO_PASS.txt` (переопределяется `FM1_CVD_SUDO_PASS_FILE`).
  В репозитории секретов нет.
- `enable-midi.sh` — добавляет `android.software.midi` в overlayfs гостя
  (`/system/etc/permissions/android.software.midi.xml`) и печатает напоминание
  перезагрузить устройство. Нужен после `cvd create`/`cvd remove`/`cvd reset`,
  потому что в образе `aosp_cf_arm64_only_phone` нет `FEATURE_MIDI`.

Полный runbook: [`docs/EMULATOR_TESTING.md`](../../../docs/EMULATOR_TESTING.md).

Быстро:

```bash
# после ребута хоста
sudo sh /usr/lib/cuttlefish-common/cuttlefish-host-resources start
# создать/запустить инстанс
tools/emulator/cuttlefish/cvd.sh status
tools/emulator/cuttlefish/cvd.sh start
# MIDI-фича на свежем инстансе
tools/emulator/cuttlefish/enable-midi.sh 127.0.0.1:6520
adb -s 127.0.0.1:6520 reboot
```