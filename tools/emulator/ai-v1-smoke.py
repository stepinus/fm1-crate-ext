#!/usr/bin/env python3
"""AI v1 smoke test against the fm1-live emulator (USB-MIDI).

Usage: ai-v1-smoke.py [FWSC] [FM1_LIVE]
  FWSC     path to a copex-off AI fork .fwsc (0.47-ai1emu)
  FM1_LIVE path to fm1-live

Checks CAPS, TRACK INFO (16), APPEND PHRASE (2 bars = 32 events? 2 events), TRACK INFO (32),
UNDO LAST (16), TRACK INFO (16). Exit 0 when every reply matches AI v1.
"""
import os
import re
import subprocess
import sys

FWSC = sys.argv[1] if len(sys.argv) > 1 else "/home/spark/Projects/loom8-fw-build/app/build/loom-0.47-ai1emu.fwsc"
EMU = sys.argv[2] if len(sys.argv) > 2 else "/home/spark/tools/fm1-emu-src/target/release/fm1-live"
T0 = 3000


def frame(op, req, payload):
    return bytes([0xF0, 0x7D, 0x4C, 0x41, 0x01, op, req] + payload + [0xF7]).hex().upper()


def main():
    caps = frame(0x01, 1, [])
    info_req = [0x7F, 0x00]
    app = frame(0x02, 2, [0, 0, 1, 16, 0, 2, 0, 0, 2, 0, 0, 1, 100, 4, 0, 2, 100])
    sends = ";".join([
        f"{T0}:{caps}", f"{T0 + 200}:{frame(0x04, 1, info_req)}",
        f"{T0 + 400}:{app}", f"{T0 + 600}:{frame(0x04, 3, [0, 0])}",
        f"{T0 + 800}:{frame(0x03, 4, [])}", f"{T0 + 1000}:{frame(0x04, 5, [0, 0])}",
    ])
    env = dict(os.environ, FM1_USB_SEND=sends)
    r = subprocess.run([EMU, "--fwsc", FWSC, "--usb", "--shot", str(T0 + 1400), "--lcd-only"],
                       env=env, capture_output=True, text=True, timeout=90)
    lines = (r.stdout + r.stderr).splitlines()
    replies = []
    for l in lines:
        m = re.search(r"usb in:\s+(.*)$", l)
        if m and "7d 4c 41" in m.group(1):
            b = bytes.fromhex(m.group(1).replace(" ", ""))
            replies.append(b)
    ok = True
    def check(cond, msg):
        nonlocal ok
        print(("PASS " if cond else "FAIL ") + msg)
        ok = ok and cond
    caps_r = [b for b in replies if len(b) > 6 and b[5] == 0x41]
    check(len(caps_r) == 1 and caps_r[0][7] == 1 and caps_r[0][8] == 0x0F and caps_r[0][9] == 0x00,
          f"CAPS {caps_r[0].hex() if caps_r else 'missing'}")
    infos = [b for b in replies if len(b) > 13 and b[5] == 0x44]
    lens = [(b[11] | (b[12] << 7)) for b in infos]
    check(len(infos) == 3 and lens == [16, 32, 16], f"TRACK INFO lengths {lens}")
    apps = [b for b in replies if len(b) > 12 and b[5] == 0x42]
    check(len(apps) == 1 and apps[0][7] == 0 and apps[0][9] == 1 and (apps[0][10] | (apps[0][11] << 7)) == 32,
          f"APPEND {apps[0].hex() if apps else 'missing'} (status/done/len)")
    undos = [b for b in replies if len(b) > 6 and b[5] == 0x43]
    check(len(undos) == 1 and undos[0][7] == 0 and (undos[0][10] | (undos[0][11] << 7)) == 16,
          f"UNDO {undos[0].hex() if undos else 'missing'} (status/old_len)")
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
