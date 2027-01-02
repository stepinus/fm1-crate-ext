#!/usr/bin/env python3
"""Load report for AI v2 live-assist (CPU/RAM of the emulator during a 16-bar run).

Runs tools/emulator/ai-v2-live-e2e.py (real-time fm1-live, 16 bars of FEED PHRASE + CLOCK,
dropout, STOP, UNDO BATCH) and measures the child process tree:
  * wall time of the whole run
  * user+sys CPU time of the emulator (rusage of reaped children, includes grandchildren)
  * max RSS of the largest child (the emulator)
Prints a markdown table; used for the load report (docs/, not the in-app UI).

Usage: ai-v2-load-report.py [FWSC] [FM1_LIVE]
"""
import os
import resource
import subprocess
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
E2E = os.path.join(HERE, "ai-v2-live-e2e.py")


def fmt(sec):
    return f"{sec:.2f}"


def main():
    args = [sys.executable, E2E] + sys.argv[1:]
    t0 = time.monotonic()
    r = subprocess.run(args, capture_output=True, text=True)
    wall = time.monotonic() - t0
    ru = resource.getrusage(resource.RUSAGE_CHILDREN)
    cpu = ru.ru_utime + ru.ru_stime
    maxrss_mb = ru.ru_maxrss / 1024.0
    pct = (cpu / wall * 100.0) if wall > 0 else 0.0
    print("| metric | value |")
    print("|--------|-------|")
    print(f"| e2e exit code | {r.returncode} |")
    print(f"| wall time (16 bars + dropout/STOP/UNDO) | {fmt(wall)} s |")
    print(f"| CPU time (user+sys, emulator tree) | {fmt(cpu)} s |")
    print(f"| CPU load of one core | {pct:.1f} % |")
    print(f"| max RSS (emulator) | {maxrss_mb:.1f} MB |")
    tail = [ln for ln in r.stdout.splitlines() if ln.startswith(("PASS", "FAIL"))]
    ok = sum(1 for ln in tail if ln.startswith("PASS"))
    print(f"| e2e checks | {ok}/{len(tail)} PASS |")
    if r.returncode != 0:
        print(r.stdout[-3000:])
        print(r.stderr[-2000:])
    return 0 if r.returncode == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
