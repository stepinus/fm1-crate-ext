#!/usr/bin/env python3
"""AI v2 live-assist smoke test against the fm1-live emulator (USB-MIDI).

Usage: ai-v2-smoke.py [FWSC] [FM1_LIVE]
  FWSC      path to a copex-off AI fork .fwsc (0.47-ai1emu, build 3)
  FM1_LIVE  path to fm1-live

Drives a 2-bar live phrase onto track 0 over ~1.5 bars of transport:
  CAPS (v2: build 3, ops 0x3FF) -> LCP HELLO + TRANSPORT ON -> ASSIST ON ->
  FEED PHRASE (staged for bar 1) -> CLOCK/STATE -> boundary apply -> TRACK INFO (len 32) ->
  STOP (soft, phrase stays, len 32) -> UNDO BATCH (undone, len back to 16) -> TRACK INFO (16).
Exit 0 when every reply matches AI v2.
"""
import os
import re
import subprocess
import sys

FWSC = sys.argv[1] if len(sys.argv) > 1 else "/home/spark/Projects/loom8-fw-build/app/build/loom-0.47-ai1emu.fwsc"
EMU = sys.argv[2] if len(sys.argv) > 2 else "/home/spark/tools/fm1-emu-src/target/release/fm1-live"
T0 = 3000


def frame(op, req, payload=()):
    return bytes([0xF0, 0x7D, 0x4C, 0x41, 0x01, op, req] + list(payload) + [0xF7]).hex().upper()


def lcp(cmd, req, payload=()):
    return bytes([0xF0, 0x7D, 0x4C, 0x50, 0x01, cmd, req] + list(payload) + [0xF7]).hex().upper()


def u16(b, i):
    return b[i] | (b[i + 1] << 7)


def main():
    caps = frame(0x01, 1)
    hello = lcp(0x01, 1, [0x9F & 0x7F, 0x9F >> 7, 67])
    play = lcp(0x0C, 2, [0x01])                       # LCP TRANSPORT_SET: playing
    assist = frame(0x06, 3, [0x00, 0x01, 0x00, 0x02])  # trk 0, on, REPLACE, 2 bars
    # FEED PHRASE: trk 0 (drum kit keys 1..11), slot 0, at_bar 1, REPLACE, 2 bars, 4 events: (0,1,100) (8,1,100) (16,2,90) (24,2,90)
    feed = frame(0x07, 4, [0x00, 0x00, 0x01, 0x00, 0x00, 0x02, 0x04, 0x00, 0x00, 0x04,
                           0x00, 0x00, 0x01, 100, 0x08, 0x00, 0x01, 100,
                           0x10, 0x00, 0x02, 90, 0x18, 0x00, 0x02, 90])
    sends = ";".join([
        f"{T0}:{caps}",
        f"{T0 + 100}:{hello}",
        f"{T0 + 200}:{play}",
        f"{T0 + 300}:{assist}",
        f"{T0 + 400}:{frame(0x08, 5)}",           # CLOCK (bar 0)
        f"{T0 + 500}:{feed}",                      # stage for bar 1
        f"{T0 + 600}:{frame(0x08, 6)}",           # CLOCK (bar 0, staged 1)
        # 1 bar at 120 bpm = 2000 ms; the boundary at the start of bar 1 (= T0+2200) applies the phrase
        f"{T0 + 3000}:{frame(0x08, 7)}",          # CLOCK (bar 1, len 32, applied_slot 0, applied_bar 1)
        f"{T0 + 3100}:{frame(0x04, 8, [0x00])}",  # TRACK INFO after apply (32)
        f"{T0 + 3200}:{frame(0x09, 9, [0x00])}",  # STOP (soft)
        f"{T0 + 3300}:{frame(0x04, 10, [0x00])}",  # TRACK INFO after STOP (32)
        f"{T0 + 3400}:{frame(0x08, 11)}",         # CLOCK after STOP (assist off)
        f"{T0 + 3500}:{frame(0x0A, 12, [0x00])}",  # UNDO BATCH all
        f"{T0 + 3600}:{frame(0x04, 13, [0x00])}",  # TRACK INFO after UNDO (16)
        f"{T0 + 3700}:{frame(0x08, 14)}",         # CLOCK final
    ])
    env = dict(os.environ, FM1_USB_SEND=sends)
    r = subprocess.run([EMU, "--fwsc", FWSC, "--usb", "--shot", str(T0 + 4200), "--lcd-only"],
                       env=env, capture_output=True, text=True, timeout=120)
    lines = (r.stdout + r.stderr).splitlines()
    replies = []
    for l in lines:
        m = re.search(r"usb in:\s+(.*)$", l)
        if m and "7d 4c 41" in m.group(1):
            replies.append(bytes.fromhex(m.group(1).replace(" ", "")))
    ok = True

    def check(cond, msg):
        nonlocal ok
        print(("PASS " if cond else "FAIL ") + msg)
        ok = ok and cond

    def by_msg(msg):
        return [b[6:-1] for b in replies if len(b) > 6 and b[5] == msg]

    caps_r = by_msg(0x41)
    c = caps_r[0] if caps_r else None
    check(c is not None and c[1] == 1 and (c[2] | (c[3] << 7)) == 0x3FF and c[6] == 3,
          f"CAPS ver={c[1] if c else '-'} ops=0x{(c[2] | (c[3] << 7)) if c else 0:X} build={c[6] if c else '-'} (expect 1/0x3FF/3)")

    ast = by_msg(0x46)
    a = ast[0] if ast else None
    check(a is not None and a[1] == 0 and a[2] == 0 and a[3] == 1 and a[4] == 0 and a[5] == 2,
          f"ASSIST status={a[1] if a else '-'} trk={a[2] if a else '-'} on={a[3] if a else '-'} policy={a[4] if a else '-'} bars={a[5] if a else '-'}")

    feeds = by_msg(0x47)
    f = feeds[0] if feeds else None
    check(f is not None and f[1] == 0 and f[2] == 0 and f[3] == 1 and u16(f, 4) == 1 and f[6] == 1,
          f"FEED status={f[1] if f else '-'} slot={f[2] if f else '-'} done={f[3] if f else '-'} at_bar={u16(f, 4) if f else '-'} staged={f[6] if f else '-'}")

    clocks = by_msg(0x48)
    ck = clocks[1] if len(clocks) > 1 else None
    check(ck is not None and ck[1] == 0 and ck[3] == 1 and u16(ck, 4) == 0 and ck[15] == 1,
          f"CLOCK playing={ck[3] if ck else '-'} bar={u16(ck, 4) if ck else '-'} staged={ck[15] if ck else '-'} (expect 1/0/1)")
    ck2 = clocks[2] if len(clocks) > 2 else None
    check(ck2 is not None and u16(ck2, 12) == 32 and ck2[17] == 0 and u16(ck2, 18) == 1 and ck2[21] == 1,
          f"CLOCK after boundary bar={u16(ck2, 4) if ck2 else '-'} len={u16(ck2, 12) if ck2 else '-'} applied_slot={ck2[17] if ck2 else '-'} applied_bar={u16(ck2, 18) if ck2 else '-'} phrases={ck2[21] if ck2 else '-'} (expect 32/0/1/1)")

    infos = [b for b in by_msg(0x44) if b[1] == 0]
    lens = [u16(b, 5) for b in infos]
    check(lens[:2] == [32, 32], f"TRACK INFO lengths {lens} (32 after apply, 32 after STOP)")

    stops = by_msg(0x49)
    s = stops[0] if stops else None
    check(s is not None and s[1] == 0 and s[3] == 1 and s[4] == 0 and s[5] == 1 and u16(s, 6) == 32,
          f"STOP was_on={s[3] if s else '-'} staged={s[4] if s else '-'} phrases={s[5] if s else '-'} len={u16(s, 6) if s else '-'} (expect 1/0/1/32)")

    ck3 = clocks[3] if len(clocks) > 3 else None
    check(ck3 is not None and (ck3[2] & 0x02) == 0, f"CLOCK assist off after STOP flags=0x{ck3[2] if ck3 else 0:02x}")

    undos = by_msg(0x4A)
    u = undos[0] if undos else None
    check(u is not None and u[1] == 0 and u[2] >= 1 and u[7] == 0 and u16(u, 5) == 16,
          f"UNDO BATCH status={u[1] if u else '-'} undone={u[2] if u else '-'} len={u16(u, 5) if u else '-'} (expect 0/>=1/16)")

    check(len(infos) >= 3 and lens[2] == 16, f"TRACK INFO after UNDO len={lens[2] if len(lens) > 2 else 'missing'} (16)")
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
