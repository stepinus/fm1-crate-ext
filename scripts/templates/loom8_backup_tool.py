#!/usr/bin/env python3
"""Inspect, validate and convert LOOM-8 LM8B v2 backups between full and single-project form.

Usage:
  python3 loom8_backup_tool.py info FILE
  python3 loom8_backup_tool.py validate FILE
  python3 loom8_backup_tool.py single FILE [OUT]    # keep slot 1 (ids 2..8), left-out ids 1,9..24
  python3 loom8_backup_tool.py verify-single FILE
"""
import struct
import sys
import zlib

MAGIC = b"LM8B"
VERSION = 2
COUNT = 24
HEAD = 16
REC = 8
LEFT = 0xFFFF
IDS = list(range(1, COUNT + 1))  # 1..24
SLOT1 = set(range(2, 9))  # objects 2..8 = slot 1 (settings + 6 streams)


def parse(image):
    if len(image) < HEAD + 4:
        raise ValueError("too short for a backup")
    magic, ver, n, flags, hcrc = struct.unpack_from("<4sHHII", image)
    if magic != MAGIC:
        raise ValueError(f"not LM8B: {magic!r}")
    if hcrc != zlib.crc32(image[:12]):
        raise ValueError("header CRC-32 mismatch")
    if ver != VERSION:
        raise ValueError(f"version {ver} != {VERSION}")
    if n != COUNT:
        raise ValueError(f"count {n} != {COUNT}")
    if len(image) < HEAD + n * REC + 4:
        raise ValueError("cut short")
    objs, pos = [], HEAD
    for i in range(n):
        obj, ln, crc = struct.unpack_from("<HHI", image, pos)
        pos += REC
        if obj != IDS[i]:
            raise ValueError(f"record {i}: id {obj} != {IDS[i]}")
        if ln == LEFT:
            if crc != 0:
                raise ValueError(f"object {obj}: left-out with crc {crc}")
            objs.append((obj, None))
            continue
        if pos + ln + 4 > len(image):
            raise ValueError(f"object {obj}: cut short")
        data = image[pos:pos + ln]
        if zlib.crc32(data) != crc:
            raise ValueError(f"object {obj}: CRC-32 mismatch")
        objs.append((obj, bytes(data)))
        pos += ln
    if pos + 4 != len(image):
        raise ValueError("trailing bytes or cut short at tail")
    tail = struct.unpack_from("<I", image, pos)[0]
    if tail != zlib.crc32(image[:pos]):
        raise ValueError("tail CRC-32 mismatch")
    return flags, objs


def build(flags, objs):
    head = MAGIC + struct.pack("<HHI", VERSION, COUNT, flags)
    out = bytearray(head + struct.pack("<I", zlib.crc32(head)))
    for obj, data in objs:
        if data is None:
            out += struct.pack("<HHI", obj, LEFT, 0)
        else:
            out += struct.pack("<HHI", obj, len(data), zlib.crc32(data)) + data
    out += struct.pack("<I", zlib.crc32(out))
    return bytes(out)


def single(image):
    flags, objs = parse(image)
    out = [(o, d if o in SLOT1 else None) for o, d in objs]
    if any(d is None for o, d in out if o in SLOT1):
        raise ValueError("slot 1 object missing in source backup")
    return build(flags, out)


def main(argv):
    if len(argv) < 3:
        print(__doc__, file=sys.stderr)
        return 2
    cmd, path = argv[1], argv[2]
    img = open(path, "rb").read()
    if cmd == "info":
        flags, objs = parse(img)
        print(f"{path}: LM8B v2 count={len(objs)} bytes={len(img)} flags={flags}")
        for o, d in objs:
            print(f"  id {o:2d}: " + ("left out" if d is None else f"{len(d)} bytes"))
        return 0
    if cmd == "validate":
        flags, objs = parse(img)
        present = sum(1 for _, d in objs if d is not None)
        print(f"OK {path}: LM8B v2 count={len(objs)} bytes={len(img)} present={present}")
        return 0
    if cmd == "verify-single":
        flags, objs = parse(img)
        for o, d in objs:
            if o in SLOT1 and d is None:
                raise ValueError(f"slot 1 object {o} is left out")
            if o not in SLOT1 and d is not None:
                raise ValueError(f"non-slot-1 object {o} is present ({len(d)} bytes)")
        print(f"OK single-project {path}: slot 1 objects 2..8 present, {len(objs)-len(SLOT1)} objects left out")
        return 0
    if cmd == "single":
        data = single(img)
        out = argv[3] if len(argv) > 3 else path
        open(out, "wb").write(data)
        print(f"wrote {out}: {len(data)} bytes (slot 1 only, other 19 objects left out)")
        return 0
    print(f"unknown command {cmd}", file=sys.stderr)
    return 2


if __name__ == "__main__":
    try:
        sys.exit(main(sys.argv))
    except Exception as e:
        print(f"error: {e}", file=sys.stderr)
        sys.exit(1)