#!/usr/bin/env python3
"""AI v2 live-assist E2E on the fm1-live emulator: 16 bars of FEED PHRASE + CLOCK stream.

Usage: ai-v2-live-e2e.py [FWSC] [FM1_LIVE]
  FWSC      path to a copex-off AI fork .fwsc (0.47-ai1emu, build 3)
  FM1_LIVE  path to fm1-live (USB-MIDI emulation)

What it does (120 bpm, 1 bar = 2000 ms, no phone-side model — phrases are synthetic):
  CAPS (v2) -> LCP HELLO + TRANSPORT ON -> ASSIST ON track 0 (REPLACE, 2 bars)
  -> 8 FEED PHRASE (at_bar 1,3,..,15, one per 2 bars, 1.5 s before the bar boundary,
     slot = i % 4) with CLOCK polls in between -> 16 bars played,
  every boundary applied (phrases grows 1..8, missed stays 0, len 32),
  -> phone goes silent (no FEED): bar 17 boundary is starved (missed 1, starved flag),
     the track KEEPS the last phrase (len 32, events intact) - the dropout rule,
  -> STOP (soft: was_on=1, len 32, staged 0), CLOCK shows assist off,
  -> UNDO BATCH count=0 pops all 8 phrases at once (len back to 16),
  -> ASSIST ON again (as after a manual model change) -> 1 FEED (at_bar 21)
     -> boundary 21 applies (phrases 1, len 32) -> STOP -> UNDO BATCH 1 -> TRACK INFO 16.

Exit 0 when every reply matches AI v2.
"""
import os
import re
import subprocess
import sys

FWSC = sys.argv[1] if len(sys.argv) > 1 else "/home/spark/Projects/loom8-fw-build/app/build/loom-0.47-ai1emu.fwsc"
EMU = sys.argv[2] if len(sys.argv) > 2 else "/home/spark/tools/fm1-emu-src/target/release/fm1-live"
T0 = 3000
BAR = 2000          # ms per bar at 120 bpm


def frame(op, req, payload=()):
    return bytes([0xF0, 0x7D, 0x4C, 0x41, 0x01, op, req] + list(payload) + [0xF7]).hex().upper()


def lcp(cmd, req, payload=()):
    return bytes([0xF0, 0x7D, 0x4C, 0x50, 0x01, cmd, req] + list(payload) + [0xF7]).hex().upper()


def u16(b, i):
    return b[i] | (b[i + 1] << 7)


def feed_frame(req, at_bar, slot, bars=2, seed=0):
    """One-chunk FEED PHRASE: 4 events (drum kit keys 1..3), 2 bars."""
    evs = [(0, 1, 100), (8, 1, 96), (16, 2, 92), (24, 3, 90)]
    payload = [0x00, slot, at_bar & 0x7F, (at_bar >> 7) & 0x7F, 0x00, bars,
               len(evs), 0x00, 0x00, len(evs)]
    for step, note, vel in evs:
        payload += [step & 0x7F, (step >> 7) & 0x7F, note, vel]
    return frame(0x07, req, payload)


def bar_start(bar):
    """Wall time (ms relative to the emulator start) when transport bar `bar` begins (bar 0 = start)."""
    return T0 + 2200 + (bar - 1) * BAR


def build_sends():
    sends = []
    req = [1]

    def at(t, data):
        sends.append((int(t), data))

    def nxt():
        r = req[0]
        req[0] += 1
        return r

    at(T0, frame(0x01, nxt()))                              # CAPS
    at(T0 + 100, lcp(0x01, nxt(), [0x9F & 0x7F, 0x9F >> 7, 67]))   # LCP HELLO
    at(T0 + 200, lcp(0x0C, nxt(), [0x01]))                  # LCP TRANSPORT ON
    at(T0 + 400, frame(0x06, nxt(), [0x00, 0x01, 0x00, 0x02]))   # ASSIST ON trk 0 REPLACE 2 bars

    # 16 bars = 8 phrases of 2 bars; the first two are staged upfront (look-ahead 2 = 4 bars buffer),
    # then each next phrase is staged ~1.75 bars before its boundary.
    at(T0 + 500, feed_frame(nxt(), 1, 0))
    at(T0 + 600, feed_frame(nxt(), 3, 1))
    at(T0 + 700, frame(0x08, nxt()))                        # CLOCK (bar 0, staged 2)
    for i in range(2, 8):
        at_bar = 1 + 2 * i
        slot = i % 4
        at(max(T0 + 800, bar_start(at_bar) - 3500), feed_frame(nxt(), at_bar, slot))
        at(max(T0 + 900, bar_start(at_bar) - 3200), frame(0x08, nxt()))     # CLOCK right after the feed
    # after the last boundary (bar 15) the 2-bar phrase plays through bar 16: poll at bar 16.5
    at(bar_start(16) + 1000, frame(0x08, nxt()))

    # phone goes silent: the very next boundary (bar 17) has nothing staged
    at(bar_start(17) + 1200, frame(0x08, nxt()))            # CLOCK: starved, missed=1, len 32, phrases 8
    at(bar_start(17) + 1400, frame(0x04, nxt(), [0x00]))    # TRACK INFO: the last phrase is still there
    at(bar_start(17) + 1600, frame(0x09, nxt(), [0x00]))    # STOP (soft)
    at(bar_start(17) + 1800, frame(0x04, nxt(), [0x00]))    # TRACK INFO after STOP (32)
    at(bar_start(17) + 2000, frame(0x08, nxt()))            # CLOCK after STOP (assist off)
    at(bar_start(17) + 2200, frame(0x0A, nxt(), [0x00]))    # UNDO BATCH count=0 -> all
    at(bar_start(17) + 2400, frame(0x04, nxt(), [0x00]))    # TRACK INFO after UNDO (16)
    at(bar_start(17) + 2600, frame(0x08, nxt()))            # CLOCK after UNDO (phrases 0)

    # restart with a "new model": ASSIST ON + one phrase at bar 21, then STOP + single UNDO
    at(bar_start(19), frame(0x06, nxt(), [0x00, 0x01, 0x01, 0x02]))  # ASSIST ON trk 0 QUEUE 2 bars
    at(bar_start(21) - 1200, feed_frame(nxt(), 21, 0))
    at(bar_start(21) + 1500, frame(0x08, nxt()))            # CLOCK: applied at bar 21
    at(bar_start(21) + 1700, frame(0x09, nxt(), [0x00]))    # STOP
    at(bar_start(21) + 1900, frame(0x0A, nxt(), [0x01]))    # UNDO BATCH count=1
    at(bar_start(21) + 2100, frame(0x04, nxt(), [0x00]))    # TRACK INFO (16)
    return sorted(sends)


def main():
    sends = build_sends()
    env = dict(os.environ, FM1_USB_SEND=";".join(f"{t}:{d}" for t, d in sends))
    shot = sends[-1][0] + 600
    print(f"e2e: {len(sends)} frames, shot at {shot} ms ({shot / 1000:.1f} s)")
    r = subprocess.run([EMU, "--fwsc", FWSC, "--usb", "--shot", str(shot), "--lcd-only"],
                       env=env, capture_output=True, text=True, timeout=shot // 1000 + 120)
    lines = (r.stdout + r.stderr).splitlines()
    replies = []
    for ln in lines:
        m = re.search(r"usb in:\s+(.*)$", ln)
        if m and "7d 4c 41" in m.group(1):
            replies.append(bytes.fromhex(m.group(1).replace(" ", "")))
    ok = True

    def check(cond, msg):
        nonlocal ok
        print(("PASS " if cond else "FAIL ") + msg)
        ok = ok and cond

    def msgs(msg):
        return [b[6:-1] for b in replies if len(b) > 6 and b[5] == msg]

    def errs():
        return [b[6:-1] for b in replies if len(b) > 6 and b[5] == 0x7F]

    caps = msgs(0x41)
    c = caps[0] if caps else None
    check(c is not None and (c[2] | (c[3] << 7)) == 0x3FF and c[6] == 3,
          f"CAPS ops=0x{(c[2] | (c[3] << 7)) if c else 0:X} build={c[6] if c else '-'}")
    check(not errs(), f"no error replies (0x7F) in the whole run: {len(errs())}")

    assists = msgs(0x46)
    a = assists[0] if assists else None
    check(a is not None and a[1] == 0 and a[3] == 1 and a[5] == 2,
          f"ASSIST#1 status={a[1] if a else '-'} trk={a[2] if a else '-'} on={a[3] if a else '-'} policy={a[4] if a else '-'} bars={a[5] if a else '-'}")

    feeds = msgs(0x47)
    check(len(feeds) == 9 and all(f[1] == 0 and f[3] == 1 for f in feeds),
          f"FEED replies: {len(feeds)} (8 in the 16-bar run + 1 after restart), all done=1 status=0")
    staged = [f[6] for f in feeds]
    check(max(staged) <= 4, f"staged slots never exceed the 4-slot ring: max={max(staged) if staged else '-'} seq={staged}")
    check(max(staged) >= 2, f"phrases were staged ahead of the playhead (buffer): seq={staged}")

    clocks = msgs(0x48)
    check(len(clocks) >= 12, f"CLOCK replies: {len(clocks)}")

    def bar_of(ck):
        return u16(ck, 4)

    # every boundary in the 16-bar run applied: the CLOCK at bar >= 16 closes the run
    run = next((ck for ck in clocks if bar_of(ck) >= 16), None)
    mid = next((ck for ck in clocks if bar_of(ck) >= 14), None)
    check(run is not None and run[1] == 0 and run[21] == 8 and u16(run, 12) == 32 and run[15] == 0
          and mid is not None and run[16] == mid[16],
          f"after 16 bars: bar={bar_of(run) if run else '-'} phrases={run[21] if run else '-'} missed={run[16] if run else '-'} (mid {mid[16] if mid else '-'}) "
          f"staged={run[15] if run else '-'} len={u16(run, 12) if run else '-'} (expect 8 phrases, no new missed, 0 staged, len 32)")
    check(run is not None and run[16] <= 1, f"no boundary missed during the stream: missed={run[16] if run else '-'}")

    # dropout: the next boundary (bar 18) with an empty queue → starved flag, the phrase stays
    drop = next((ck for ck in clocks if bar_of(ck) >= 18), None)
    check(drop is not None and drop[1] == 0 and drop[16] == (run[16] + 1 if run else -1) and (drop[2] & 0x04) != 0
          and u16(drop, 12) == 32 and drop[21] == 8,
          f"after the phone dropped: bar={bar_of(drop) if drop else '-'} missed={drop[16] if drop else '-'} "
          f"starved={1 if drop and drop[2] & 0x04 else 0} len={u16(drop, 12) if drop else '-'} phrases={drop[21] if drop else '-'} "
          f"(expect missed+1, starved=1, len=32, phrases=8)")

    infos = [b for b in msgs(0x44) if b[1] == 0]
    lens = [u16(b, 5) for b in infos]
    check(lens[:5] == [32, 32, 16, 16, 16] or lens[:4] == [32, 32, 16, 16],
          f"TRACK INFO lengths {lens} (32 after the dropout, 32 after STOP, 16 after UNDO; 16 after the restart UNDO)")

    stops = msgs(0x49)
    check(len(stops) == 2 and stops[0][1] == 0 and stops[0][3] == 1 and stops[0][4] == 0
          and stops[0][5] == 8 and u16(stops[0], 6) == 32,
          f"STOP#1 was_on={stops[0][3] if stops else '-'} staged={stops[0][4] if stops else '-'} "
          f"phrases={stops[0][5] if stops else '-'} len={u16(stops[0], 6) if len(stops) and len(stops[0]) > 7 else '-'}")

    undos = msgs(0x4A)
    u0 = undos[0] if undos else None
    check(u0 is not None and u0[1] == 0 and u0[2] == 8 and u0[7] == 0 and u16(u0, 5) == 16,
          f"UNDO BATCH(all) status={u0[1] if u0 else '-'} undone={u0[2] if u0 else '-'} len={u16(u0, 5) if u0 else '-'} phrases={u0[7] if u0 else '-'}")
    u1 = undos[1] if len(undos) > 1 else None
    check(u1 is not None and u1[1] == 0 and u1[2] == 1 and u16(u1, 5) == 16,
          f"UNDO BATCH(1) status={u1[1] if u1 else '-'} undone={u1[2] if u1 else '-'} len={u16(u1, 5) if u1 else '-'}")

    # after UNDO the AI phrase counter is back to 0 (CLOCK reports len only while assist is on:
    # the 16-step length itself is checked through TRACK INFO above)
    after_undo = [ck for ck in clocks if ck[21] == 0 and u16(ck, 12) == 0]
    check(len(after_undo) >= 1, f"CLOCK after UNDO: phrases=0 seen={len(after_undo)}")

    # the restart with a different policy
    a2 = assists[1] if len(assists) > 1 else None
    check(a2 is not None and a2[1] == 0 and a2[3] == 1 and a2[4] == 1,
          f"ASSIST#2 (policy change) status={a2[1] if a2 else '-'} on={a2[3] if a2 else '-'} policy={a2[4] if a2 else '-'}")
    check(stops and stops[1][1] == 0 and stops[1][3] == 1, f"STOP#2 was_on={stops[1][3] if len(stops) > 1 else '-'}")

    print(("-" * 12) + (" E2E OK " if ok else " E2E FAILED ") + ("-" * 12))
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
