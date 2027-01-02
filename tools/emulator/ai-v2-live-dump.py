#!/usr/bin/env python3
"""Dump CLOCK replies with timestamps from a live e2e emulator run (boundary/bar alignment probe)."""
import os, re, subprocess, sys

HERE = os.path.dirname(os.path.abspath(__file__))
src = open(os.path.join(HERE, "ai-v2-live-e2e.py")).read().replace('if __name__ == "__main__":\n    sys.exit(main())', '')
ns = {}
exec(compile(src, "e2e", "exec"), ns)
sends = ns["build_sends"]()
env = dict(os.environ, FM1_USB_SEND=";".join(f"{t}:{d}" for t, d in sends))
shot = sends[-1][0] + 600
r = subprocess.run([ns["EMU"], "--fwsc", ns["FWSC"], "--usb", "--shot", str(shot), "--lcd-only"], env=env, capture_output=True, text=True, timeout=shot // 1000 + 120)
lines = (r.stdout + r.stderr).splitlines()
u16 = lambda b, i: b[i] | (b[i + 1] << 7)
for ln in lines:
    m = re.search(r"\[\s*(\d+) ms\] usb in:\s+(.*)$", ln)
    if not m:
        continue
    t = int(m.group(1))
    hexs = m.group(2).strip()
    if "7d 4c 41" not in hexs:
        continue
    b = bytes.fromhex(hexs.replace(" ", ""))
    body = b[6:-1]
    op = b[5]
    if op == 0x48 and len(body) >= 22:
        print(f"t={t:6d} CLK  bar={u16(body, 4):<3} flags=0x{body[2]:02x} staged={body[15]} missed={body[16]:<2} "
              f"applied_slot={body[17] if body[17] != 0x7F else -1} applied_bar={u16(body, 18)} len={u16(body, 12)} phrases={body[21]} six={body[6]}")
    elif op == 0x47:
        print(f"t={t:6d} FEED slot={body[2]} done={body[3]} at_bar={body[4] | (body[5] << 7)} staged={body[6]} missed={body[7]}")
    elif op == 0x46:
        print(f"t={t:6d} ASSIST on={body[3]} policy={body[4]} bars={body[5]} staged={body[6]} flags=0x{body[7]:02x} bar={u16(body, 8)} len={u16(body, 10)}")
    elif op == 0x49:
        print(f"t={t:6d} STOP {list(body)}")
    elif op == 0x4A:
        print(f"t={t:6d} UNDOB {list(body)}")
