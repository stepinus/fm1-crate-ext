# BLE-MIDI периферия FM-1 на netsim Cuttlefish

Скопировано из `/home/spark/Projects/cuttlefish-ble/` (рабочий стенд).
Здесь нет секретов; Python-зависимости (`bumble`, `rtmidi`, `websockets`)
живут в хостовом venv `/home/spark/Projects/cuttlefish-ble/venv`.

- `fm1_ble_peripheral.py` — Bumble-периферия: подключается к netsim как
  дополнительный чип (`android-netsim:127.0.0.1:<gRPC>,name=fm1`), рекламирует
  `FM-1` с BLE-MIDI UUID `03B80E5A-EDE8-4B33-A751-6CE34EC4C700` /
  характеристикой `7772E5DB-3868-4112-A1A9-F2669D106BF3`, принимает GATT-write,
  снимает BLE-MIDI заголовки/таймстемпы (в т.ч. внутри SysEx), льёт MIDI в
  `fm1-live` через ALSA sequencer и рассылает notify с ответами `fm1-live`.
- `alsaseq_out.py` — минимальный ALSA seq output на ctypes: отправляет SysEx
  через `SND_SEQ_EVENT_SYSEX`, потому что `python-rtmidi` MidiOutAlsa не умеет
  кодировать SysEx (`snd_midi_event_encode` возвращает NONE). Также содержит
  `find_port()` для поиска порта `fm1-live` по имени.

Запуск (после `fm1-live`, из этого каталога или с абсолютным путём — скрипт
сам подхватывает `alsaseq_out.py` из своей директории):

```bash
cd /home/spark/Projects/fm1-crate
GRPC_PORT=$(grep -ao 'grpc.port=[0-9]*' /tmp/netsim.ini | cut -d= -f2)
nohup /home/spark/Projects/cuttlefish-ble/venv/bin/python \
  tools/emulator/ble-midi/fm1_ble_peripheral.py \
  --debug --log /home/spark/Projects/cuttlefish-ble/fm1-ble-debug.log \
  --transport "android-netsim:127.0.0.1:${GRPC_PORT},name=fm1" \
  > /home/spark/Projects/cuttlefish-ble/fm1-ble-stdout.log 2>&1 &
```

Параметры по умолчанию: `--name FM-1`, `--address F1:5B:1D:00:00:01`,
`--ws ws://127.0.0.1:8137`, `--alsa-port "LOOM-8 FM-1 (emu)"`. Порт gRPC у
netsim меняется после перезапуска `cvd`/`netsimd`, поэтому его нужно брать из
`/tmp/netsim.ini` (или `grep 'gRPC port' /tmp/android-spark/netsimd/netsim_stderr.log`).
После перезапуска `fm1-live` мост тоже надо перезапускать.

Полный runbook: [`docs/EMULATOR_TESTING.md`](../../../docs/EMULATOR_TESTING.md).