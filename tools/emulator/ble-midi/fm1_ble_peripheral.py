#!/usr/bin/env python3
"""
FM-1 BLE-MIDI peripheral on Android's Cuttlefish netsim (Bumble), bridged to fm1-live.

- Bumble connects to the netsim gRPC packet streamer as an extra Bluetooth chip
  (transport spec: android-netsim:<host>:<port>,name=fm1).
- Advertises name "FM-1" and the standard BLE-MIDI service UUID
  03B80E5A-EDE8-4B33-A751-6CE34EC4C700, with characteristic
  7772E5DB-3868-4112-A1A9-F2669D106BF3 (write / write-without-response / notify).
- GATT writes (BLE-MIDI packets from the Android app) are decoded and injected into
  fm1-live through its ALSA sequencer virtual input port ("LOOM-8 FM-1 (emu)")
  (falling back to the remote JSON-RPC method FM1.sendMidi over WebSocket).
- MIDI bytes coming out of fm1-live (ALSA virtual output port, USB MIDI OUT of the
  emulated FM-1) are packed as BLE-MIDI and sent to the subscribed GATT client.

Usage:
  fm1_ble_peripheral.py [--netsim HOST:PORT] [--chip-name fm1] [--name FM-1]
                        [--ws ws://127.0.0.1:8137] [--alsa-port "LOOM-8 FM-1 (emu)"]
                        [--log FILE]
"""
from __future__ import annotations

import argparse
import asyncio
import json
import logging
import os
import sys
import time
import uuid
from pathlib import Path

import rtmidi
import websockets
from bumble.core import AdvertisingData, UUID
from bumble.device import Device, DeviceConfiguration
from bumble.gatt import Characteristic, Service
from bumble.hci import Address
from bumble.transport import open_transport

BLE_MIDI_SERVICE = "03B80E5A-EDE8-4B33-A751-6CE34EC4C700"
BLE_MIDI_CHAR = "7772E5DB-3868-4112-A1A9-F2669D106BF3"

log = logging.getLogger("fm1-ble")


# ----------------------------------------------------------------------------------
# BLE-MIDI codec (MIDI 1.0 over BLE, as in the BLE-MIDI spec / Android's parser)
# ----------------------------------------------------------------------------------
class BleMidiParser:
    """Feed BLE-MIDI characteristic writes, get MIDI 1.0 messages (bytes) back.

    BLE-MIDI packets may carry timestamp bytes (bit 7 set) *anywhere*, including inside a
    SysEx stream (Android's BluetoothPacketEncoder puts one right before the trailing F7).
    They are framing, not MIDI data: strip them or the firmware's SysEx assembler aborts on
    the 0x80 and the frame never reaches the LCP parser.
    """

    @staticmethod
    def _clean_sysex(chunk: bytes) -> bytes:
        return bytes(b for b in chunk if (b & 0x80) == 0 or b == 0xF7 or b == 0xF0)

    def __init__(self) -> None:
        self.sysex: bytearray | None = None
        self.running: int | None = None

    def feed(self, data: bytes) -> list[bytes]:
        out: list[bytes] = []
        n = len(data)
        if n == 0:
            return out
        if n < 2 or not (data[0] & 0x80):
            # Not a BLE-MIDI packet (no header) - pass through as raw MIDI.
            out.append(bytes(data))
            return out
        i = 1  # after header (timestampHigh + flags)
        while i < n:
            i += 1  # timestampLow byte before each message
            if i >= n:
                break
            if self.sysex is not None:
                j = data.find(0xF7, i)
                if j < 0:
                    self.sysex.extend(self._clean_sysex(data[i:]))
                    i = n
                    break
                self.sysex.extend(self._clean_sysex(data[i : j + 1]))
                out.append(bytes(self.sysex))
                self.sysex = None
                i = j + 1
                continue
            b = data[i]
            if b == 0xF0:
                j = data.find(0xF7, i + 1)
                if j < 0:
                    self.sysex = bytearray(self._clean_sysex(data[i:]))
                    i = n
                    break
                out.append(self._clean_sysex(data[i : j + 1]))
                i = j + 1
                self.running = None
                continue
            if b >= 0xF8:  # realtime
                out.append(bytes([b]))
                i += 1
                continue
            if b >= 0x80:  # channel status
                ln = 1 if (b >> 4) in (0xC, 0xD) else 2
                if i + 1 + ln > n:
                    break
                out.append(bytes(data[i : i + 1 + ln]))
                i += 1 + ln
                self.running = b
                continue
            # data byte at message start -> running status
            if self.running is None:
                i += 1
                continue
            ln = 1 if (self.running >> 4) in (0xC, 0xD) else 2
            if i + ln > n:
                break
            out.append(bytes([self.running]) + bytes(data[i : i + ln]))
            i += ln
        return out


def ble_midi_packets(messages: list[bytes], mtu_payload: int = 18) -> list[bytes]:
    """Pack MIDI 1.0 messages into BLE-MIDI packets (header + tsLow before each message)."""
    ts = int(time.monotonic() * 1000) & 0x1FFF
    out: list[bytes] = []
    cur = bytearray([0x80 | (ts >> 7)])
    first_in_packet = True

    def ts_low() -> int:
        return 0x80 | (ts & 0x7F)

    for msg in messages:
        rest = bytes(msg)
        while rest:
            room = mtu_payload - len(cur) - (1 if first_in_packet else 1)
            if room <= 2 and len(cur) > 1:
                out.append(bytes(cur))
                cur = bytearray([0x80 | (ts >> 7)])
                first_in_packet = True
                continue
            take = max(1, min(len(rest), mtu_payload - len(cur) - 1))
            cur.append(ts_low())
            cur.extend(rest[:take])
            rest = rest[take:]
            first_in_packet = False
            if rest:
                out.append(bytes(cur))
                cur = bytearray([0x80 | (ts >> 7)])
                first_in_packet = True
    if len(cur) > 1:
        out.append(bytes(cur))
    return out


def hexs(b: bytes) -> str:
    return " ".join(f"{x:02x}" for x in b)


# ----------------------------------------------------------------------------------
# fm1-live remote JSON-RPC (fallback path into the emulator)
# ----------------------------------------------------------------------------------
class LiveRpc:
    def __init__(self, url: str) -> None:
        self.url = url
        self.ws = None
        self.next_id = 1
        self.pending: dict[int, asyncio.Future] = {}
        self.connected = asyncio.Event()

    async def run(self) -> None:
        while True:
            try:
                async with websockets.connect(
                    self.url,
                    open_timeout=5,
                    ping_interval=None,
                    max_size=None,
                    compression=None,
                ) as ws:
                    self.ws = ws
                    self.connected.set()
                    log.info("fm1-live WS connected: %s", self.url)
                    try:
                        async for raw in ws:
                            try:
                                msg = json.loads(raw)
                            except Exception:
                                continue
                            fut = self.pending.pop(msg.get("id"), None)
                            if fut and not fut.done():
                                fut.set_result(msg)
                    finally:
                        self.ws = None
                        self.connected.clear()
                        for fut in self.pending.values():
                            if not fut.done():
                                fut.set_exception(ConnectionError("fm1-live WS closed"))
                        self.pending.clear()
                        log.warning("fm1-live WS disconnected")
            except Exception as exc:  # noqa: BLE001
                self.connected.clear()
                log.debug("fm1-live WS connect failed: %s", exc)
            await asyncio.sleep(2)

    async def call(self, method: str, **params):
        ws = self.ws
        if ws is None:
            return None
        rid = self.next_id
        self.next_id += 1
        fut = asyncio.get_running_loop().create_future()
        self.pending[rid] = fut
        try:
            await ws.send(json.dumps({"jsonrpc": "2.0", "id": rid, "method": method, "params": params}))
            return await asyncio.wait_for(fut, timeout=3)
        except Exception as exc:  # noqa: BLE001
            self.pending.pop(rid, None)
            log.warning("fm1-live RPC %s failed: %s", method, exc)
            return None


# ----------------------------------------------------------------------------------
# Bridge
# ----------------------------------------------------------------------------------
class Bridge:
    def __init__(self, args) -> None:
        self.args = args
        self.rpc = LiveRpc(args.ws)
        self.parser = BleMidiParser()
        self.midi_out: rtmidi.MidiOut | None = None  # -> fm1-live virtual input
        self.midi_in: rtmidi.MidiIn | None = None  # <- fm1-live virtual output
        self.seq_out = None  # AlsaSeqOut -> fm1-live virtual input (SysEx-capable)
        self.loop: asyncio.AbstractEventLoop | None = None
        self.device: Device | None = None
        self.characteristic: Characteristic | None = None
        self.subscribers = 0
        self.tx_count = 0
        self.rx_count = 0

    # ---- ALSA (fm1-live virtual MIDI ports) ----
    def open_alsa(self) -> None:
        name = self.args.alsa_port
        try:
            mo = rtmidi.MidiOut()
            ports = mo.get_ports()
            idx = next((i for i, p in enumerate(ports) if name in p and "Midi Through" not in p), None)
            if idx is None:
                log.warning("ALSA: destination %r not found (have %s)", name, ports)
                mo.delete()
            else:
                mo.open_port(idx)
                self.midi_out = mo
                log.info("ALSA: MIDI OUT -> %s", ports[idx])
        except Exception as exc:  # noqa: BLE001
            log.warning("ALSA MidiOut failed: %s", exc)
        try:
            mi = rtmidi.MidiIn()
            ports = mi.get_ports()
            idx = next((i for i, p in enumerate(ports) if name in p and "Midi Through" not in p), None)
            if idx is None:
                log.warning("ALSA: source %r not found (have %s)", name, ports)
                mi.delete()
            else:
                mi.ignore_types(False, True, True)
                mi.open_port(idx)
                mi.set_callback(self._alsa_in_cb)
                self.midi_in = mi
                log.info("ALSA: MIDI IN <- %s", ports[idx])
        except Exception as exc:  # noqa: BLE001
            log.warning("ALSA MidiIn failed: %s", exc)
        # Sending: python-rtmidi's ALSA backend cannot encode SysEx (snd_midi_event_encode returns
        # NONE -> "incomplete message"), so send through the ALSA seq API directly via ctypes.
        try:
            from alsaseq_out import AlsaSeqOut, find_port

            dest = find_port("fm1-live", name, writable=True)
            if dest is not None:
                self.seq_out = AlsaSeqOut(dest[0], dest[1])
                log.info("ALSA: MIDI OUT (seq) -> %d:%d '%s'", dest[0], dest[1], name)
            else:
                log.warning("ALSA: writable fm1-live port %r not found", name)
        except Exception as exc:  # noqa: BLE001
            log.warning("ALSA seq out failed: %s", exc)

    def _alsa_in_cb(self, event, _data=None) -> None:
        msg, _delta = event
        if self.loop is not None:
            self.loop.call_soon_threadsafe(asyncio.ensure_future, self.fm1_live_to_gatt(bytes(msg)))

    # ---- fm1-live -> BLE notify ----
    async def fm1_live_to_gatt(self, midi: bytes) -> None:
        if self.device is None or self.characteristic is None:
            return
        log.info("fm1-live -> BLE: %s", hexs(midi))
        for pkt in ble_midi_packets([midi]):
            try:
                await self.device.notify_subscribers(self.characteristic, pkt)
                self.tx_count += 1
            except Exception as exc:  # noqa: BLE001
                log.warning("notify failed: %s", exc)
                return

    # ---- BLE -> fm1-live ----
    def on_gatt_write(self, connection, value: bytes) -> None:
        log.info("GATT write (%d bytes) from %s: %s", len(value), connection.peer_address, hexs(value))
        for msg in self.parser.feed(bytes(value)):
            asyncio.ensure_future(self.gatt_to_fm1_live(msg))

    async def gatt_to_fm1_live(self, midi: bytes) -> None:
        self.rx_count += 1
        log.info("BLE -> fm1-live: %s", hexs(midi))
        if self.seq_out is not None:
            try:
                self.seq_out.send(midi)
                return
            except Exception as exc:  # noqa: BLE001
                log.warning("ALSA seq send failed: %s", exc)
        if self.midi_out is not None and not midi.startswith(b"\xf0"):
            try:
                self.midi_out.send_message(list(midi))
                return
            except Exception as exc:  # noqa: BLE001
                log.warning("ALSA send failed: %s", exc)
        res = await self.rpc.call("FM1.sendMidi", data=list(midi))
        if res is not None:
            log.debug("FM1.sendMidi -> %s", res)

    # ---- Bumble ----
    async def run(self) -> None:
        self.loop = asyncio.get_running_loop()
        self.open_alsa()
        asyncio.create_task(self.rpc.run())

        transport_spec = self.args.transport
        log.info("opening Bumble transport: %s", transport_spec)
        async with await open_transport(transport_spec) as (hci_source, hci_sink):
            log.info("netsim chip connected")
            config = DeviceConfiguration(
                name=self.args.name,
                address=Address(self.args.address),
                advertising_interval_min=100.0,
                advertising_interval_max=150.0,
                gap_service_enabled=True,
                gatt_service_enabled=True,
            )
            device = Device.from_config_with_hci(config, hci_source, hci_sink)
            self.device = device
            await device.power_on()
            log.info("controller powered on; public address %s", device.public_address)

            char = Characteristic(
                BLE_MIDI_CHAR,
                Characteristic.Properties.READ
                | Characteristic.Properties.WRITE
                | Characteristic.Properties.WRITE_WITHOUT_RESPONSE
                | Characteristic.Properties.NOTIFY,
                Characteristic.Permissions.READABLE | Characteristic.Permissions.WRITEABLE,
                value=bytes(1),
            )
            self.characteristic = char
            char.on(Characteristic.EVENT_WRITE, self.on_gatt_write)

            def on_subscription(connection, notify_enabled, indicate_enabled):
                log.info(
                    "CCCD subscription from %s: notify=%s indicate=%s",
                    getattr(connection, "peer_address", connection),
                    notify_enabled,
                    indicate_enabled,
                )

            char.on(Characteristic.EVENT_SUBSCRIPTION, on_subscription)

            service = Service(BLE_MIDI_SERVICE, [char])
            device.add_service(service)
            log.info("GATT service %s registered, char %s", BLE_MIDI_SERVICE, BLE_MIDI_CHAR)

            # Advertise: flags + 128-bit BLE-MIDI service UUID + complete name "FM-1"
            adv = bytes(
                AdvertisingData(
                    [
                        (0x01, bytes([0x06])),
                        (0x07, uuid.UUID(BLE_MIDI_SERVICE).bytes_le),
                        (0x09, self.args.name.encode()),
                    ]
                )
            )
            sr = bytes(AdvertisingData([(0x09, self.args.name.encode())]))
            log.info("advertising data: %s", hexs(adv))

            def on_connection(connection):
                log.info("BLE connected: %s", connection.peer_address)
                connection.on("disconnection", lambda reason: log.info("BLE disconnected: %s", reason))

            device.on(Device.EVENT_CONNECTION, on_connection)

            await device.start_advertising(
                advertising_data=adv,
                scan_response_data=sr,
                auto_restart=True,
                advertising_interval_min=100.0,
                advertising_interval_max=150.0,
            )
            log.info("advertising as %r with BLE-MIDI service", self.args.name)

            # keep running forever
            while True:
                await asyncio.sleep(1)


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument(
        "--transport",
        default=os.environ.get("FM1_NETSIM_TRANSPORT", "android-netsim:127.0.0.1:43073,name=fm1"),
        help="Bumble transport spec (default: android-netsim:<host>:<port>,name=fm1)",
    )
    ap.add_argument("--name", default="FM-1")
    ap.add_argument("--address", default="F1:5B:1D:00:00:01")
    ap.add_argument("--ws", default="ws://127.0.0.1:8137")
    ap.add_argument("--alsa-port", default="LOOM-8 FM-1 (emu)")
    ap.add_argument("--log", default=None)
    ap.add_argument("--debug", action="store_true")
    args = ap.parse_args()

    handlers: list[logging.Handler] = [logging.StreamHandler(sys.stdout)]
    if args.log:
        handlers.append(logging.FileHandler(args.log))
    logging.basicConfig(
        level=logging.DEBUG if args.debug else logging.INFO,
        format="%(asctime)s %(levelname)s %(name)s: %(message)s",
        handlers=handlers,
    )
    logging.getLogger("bumble").setLevel(logging.DEBUG if args.debug else logging.INFO)
    if not args.debug:
        logging.getLogger("grpc").setLevel(logging.WARNING)

    bridge = Bridge(args)
    try:
        asyncio.run(bridge.run())
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
