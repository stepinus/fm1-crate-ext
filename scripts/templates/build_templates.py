#!/usr/bin/env python3
"""Build the bundled LOOM-8 template catalog.

Runs the offline LOOM-8 host simulator (loom_host) on the original .xy scenarios in
scripts/templates/xy, validates the 24-object LM8B v2 backups, converts each to a single-project
.loom8 (slot 1 objects 2..8 present, the other 19 objects marked left-out so a restore leaves
other slots and user presets alone), verifies the restore in the simulator and writes the files
plus templates.json into the Android assets folder (also visible to JVM tests via Gradle).

Usage: python3 scripts/templates/build_templates.py [--host PATH] [--check]
"""
import argparse
import json
import os
import shutil
import subprocess
import sys
import tempfile

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.abspath(os.path.join(HERE, "..", ".."))
sys.path.insert(0, HERE)
import loom8_backup_tool as BT

DEFAULT_HOST = "/home/spark/Projects/loom8-fw-build/app/build/host/loom_host"
ASSETS = os.path.join(REPO, "app", "src", "main", "assets", "templates")
XY = os.path.join(HERE, "xy")

TEMPLATES = [
    {
        "id": "microhouse-groove",
        "title": "Microhouse Groove",
        "description": "Оригинальный двухбарный грув в духе microhouse: 4-on-floor кик, оффбит-хэт и шейкер, "
                       "синкопированная бас-линия (knit), короткие аккордовые стабы (rayon) и редкий плюк (voile). "
                       "Две сцены: полный грув и вариация с паузой в плюке.",
        "bpm": 122,
        "tags": ["microhouse", "house", "minimal", "groove"],
    },
    {
        "id": "hypnotic-roller",
        "title": "Hypnotic Roller",
        "description": "Гипнотический техно-роллер: ровный 4-on-floor кик, пульсирующий хэт, конги и тамбурин, "
                       "двухнотное остинато баса (knit), долгие аккорды (rayon) и редкий колокольный плюк (voile). "
                       "Две сцены: вкат и разворот с вариацией баса.",
        "bpm": 126,
        "tags": ["hypnotic", "techno", "roller"],
    },
    {
        "id": "dub-minimal",
        "title": "Dub Minimal",
        "description": "Dub/minimal: разреженный кик, глубокий саб (knit), длинные аккорды с большим релизом (rayon), "
                       "редкие эхо-стабы (voile) и пауза в мелодии во второй сцене.",
        "bpm": 120,
        "tags": ["dub", "minimal", "techno"],
    },
    {
        "id": "romanian-minimal",
        "title": "Romanian Minimal",
        "description": "Romanian minimal: перекатывающаяся перкуссия (шейкер, конги, клэп), синкопы кика, "
                       "роллинговая бас-линия (knit), короткие стабы (rayon) и яркие плюки (voile). "
                       "Две сцены с разными бас-паттернами.",
        "bpm": 124,
        "tags": ["romanian", "minimal", "rolling"],
    },
    {
        "id": "va-starter",
        "title": "VA Starter",
        "description": "Базовый VA-стартер 4/4: кик, 16-е хэты, клэп, 8-е ноты баса (knit), аккордовые стабы (rayon) "
                       "и лид-линия (voile). Две сцены: основной грув и вариация лида для развития трека.",
        "bpm": 128,
        "tags": ["starter", "va", "house", "techno"],
    },
]


def run_host(host, scenario, outdir):
    os.makedirs(outdir, exist_ok=True)
    cmd = [host, scenario, outdir]
    host_root = os.path.abspath(os.path.join(os.path.dirname(host), "..", "..", ".."))
    r = subprocess.run(cmd, cwd=host_root,
                       stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    if r.returncode != 0 or "FAIL" in r.stdout:
        raise SystemExit(f"loom_host failed for {scenario}:\n{r.stdout}")
    return r.stdout


def check_hits(scenario):
    for line in open(scenario, encoding="utf-8"):
        if line.startswith("hits "):
            parts = line.split()
            for s in parts[4:]:
                if len(s) != 32:
                    raise SystemExit(f"{scenario}: hits string {s!r} has {len(s)} steps, want 32")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--host", default=DEFAULT_HOST)
    ap.add_argument("--check", action="store_true", help="verify existing catalog without rewriting")
    a = ap.parse_args()
    os.makedirs(ASSETS, exist_ok=True)
    result = []
    with tempfile.TemporaryDirectory(prefix="loom-tpl-") as tmp:
        for t in TEMPLATES:
            xy = os.path.join(XY, t["id"] + ".xy")
            if not os.path.isfile(xy):
                raise SystemExit(f"missing scenario {xy}")
            check_hits(xy)
            out = os.path.join(tmp, t["id"])
            # 1. generate the full backup from the scenario
            run_host(a.host, xy, out)
            full = os.path.join(out, t["id"] + ".full.loom8")
            if not os.path.isfile(full):
                raise SystemExit(f"backup not produced: {full}")
            flags, objs = BT.parse(open(full, "rb").read())
            if any(d is None for o, d in objs if o in BT.SLOT1):
                raise SystemExit(f"{t['id']}: slot 1 object missing in full backup")
            # 2. convert to single-project (left-out for the other 19 objects)
            single = BT.single(open(full, "rb").read())
            BT.parse(single)
            for o, d in BT.parse(single)[1]:
                if o in BT.SLOT1 and d is None:
                    raise SystemExit(f"{t['id']}: slot 1 object {o} left out")
                if o not in BT.SLOT1 and d is not None:
                    raise SystemExit(f"{t['id']}: non-slot-1 object {o} present")
            # 3. verify the restore in the simulator (change tempo first, restore, reboot, check tempo)
            name = t["id"] + ".loom8"
            open(os.path.join(out, name), "wb").write(single)
            restore_xy = os.path.join(out, "verify_restore.xy")
            with open(restore_xy, "w", encoding="utf-8") as f:
                f.write("wait 300\nbpm 101\nprojsave 1 Old_Tempo\n"
                        f"restore out:{name}\nexpect restore_rc 0\nwait 200\n"
                        f"expect tempo {t['bpm']}\nreboot\nwait 300\n"
                        f"expect tempo {t['bpm']}\n")
            run_host(a.host, restore_xy, out)
            # 4. write into assets
            if not a.check:
                with open(os.path.join(ASSETS, name), "wb") as f:
                    f.write(single)
            result.append({
                "id": t["id"],
                "title": t["title"],
                "description": t["description"],
                "bpm": t["bpm"],
                "tags": t["tags"],
                "kind": "loom8",
                "slot": 1,
                "source": {
                    "author": "FM1 Crate original",
                    "license": "CC0-1.0",
                    "origin": "Generated offline with loom_host (LOOM-8 Control 0.47, PROJ_FORMAT=40) from "
                              "original scenarios scripts/templates/xy/*.xy",
                },
                "file": name,
                "version": 2,
                "projFormat": 40,
                "magic": "LM8B",
                "objects": len(objs),
                "slotObjects": sorted(BT.SLOT1),
                "bytes": len(single),
            })
            print(f"ok {t['id']}: {len(single)} bytes, slot1 objects present, restore verified")
    catalog = {
        "schema": 1,
        "note": "Original FM-1 Crate templates for LOOM-8 Control 0.47: single-project .loom8 backups "
                "(slot 1 only; other slots/user presets/kits left out and untouched by restore).",
        "templates": result,
    }
    manifest = os.path.join(ASSETS, "templates.json")
    if a.check:
        cur = json.load(open(manifest, encoding="utf-8"))
        if cur != catalog:
            raise SystemExit("templates.json is stale; rebuild it")
        print("catalog matches templates.json")
    else:
        with open(manifest, "w", encoding="utf-8") as f:
            json.dump(catalog, f, ensure_ascii=False, indent=2)
            f.write("\n")
        print(f"wrote {manifest} with {len(result)} templates")


if __name__ == "__main__":
    main()