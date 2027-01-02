# AI v1 protocol (LOOM-8 stage 5/6, beta.12 / beta.13)

> **build 3 (beta.14) = AI v2 live-assist.** The same namespace now carries a second operation
> set for live assist (`ASSIST ON/OFF`, `FEED PHRASE`, `CLOCK/STATE`, `STOP`, `UNDO BATCH`) —
> see `docs/ai-protocol-v2.md` in this repo (and `loom8-fw-build`). `CAPS` answers
> `ops=0x03FF build=3`; the operations below (`APPEND PHRASE`, `UNDO LAST`, `TRACK INFO`,
> `GET PHRASE`, `CAPS`) are byte-for-byte the same, so build 1/2/3 all speak this file.

Minimal LOOM-8 fork protocol that lets the FM1 Assistant append a generated phrase to the
active track over **USB-MIDI** without rewriting the project. It is intentionally a separate
SysEx namespace, not an extension of the LCP (`7D 4C 50`) or the sample bank (`7D 46 4C`):

```
F0 7D 4C 41 <ver=01> <op> <req> [payload...] F7
   ^^ "LA" (LOOM-8 AI)
```

* `ver` is `01` for AI v1.
* `req` is chosen by the host (correlation byte, echoed in the reply).
* Every payload byte is 7-bit (`0..0x7F`).
* **USB only.** The assistant never sends AI frames over Bluetooth MIDI; the BLE path reports
  `BLE_AI_UNAVAILABLE`. Stock LOOM-8 ignores the prefix; the app treats a missing `CAPS` reply
  as "AI unavailable" and offers the template / raw-MIDI fallback.
* LCP advertises `LCP_CAP_AI = (1 << 9)` in its `CAPS` (`CTL_CAPS_SUP`); the LCP capability mask
  becomes `0x3FF`.

## Requests and replies

| Op | Request | Reply | Meaning |
|---|---|---|---|
| `0x01` | `CAPS` (no payload) | `0x41 CAPS` | Negotiate version, operations, firmware build and limits |
| `0x02` | `APPEND PHRASE` (chunked) | `0x42 APPEND` | Append N bars to the current pattern of a track |
| `0x03` | `UNDO LAST` (no payload) | `0x43 UNDO` | Remove the last AI-appended phrase |
| `0x04` | `TRACK INFO` `trk` | `0x44 TRACK_INFO` | Read-only status (length, phrases, active slot/track, AI build) |
| `0x05` | `GET PHRASE` `trk, start, max_ev` (chunked) | `0x45 PHRASE` | Read the current phrase: events, length, tempo, key/scale (stage 6 / beta.13) |
| `0x7F` | — (firmware) | `0x7F ERROR` `req, op, status` | Error with a code |

`trk` is `0..7` (`NTRK`), or `0x7F` for the currently selected track (`sel_trk()`).

### CAPS (`0x41`)

Reply payload (14 bytes):

```
req, ver(=1), ops_lo, ops_hi, fw_major, fw_minor, build,
ntrk, npatt, max_events_lo, max_events_hi, max_chunk, max_bars, max_undo
```

`ops` bits: `1 = CAPS`, `2 = APPEND PHRASE`, `4 = UNDO LAST`, `8 = TRACK INFO`,
`16 = GET PHRASE`. The stage 6 (beta.13) LOOM-8 0.47 fork answers:

```
ver=1 ops=0x001F fw=0.47 build=2 ntrk=8 npatt=8
max_events=128 max_chunk=16 max_bars=16 max_undo=8
```

A build-1 fork (beta.12) answered `ops=0x000F build=1`: a host must check the `GET PHRASE`
bit before using `0x05` and fall back honestly otherwise; unknown request opcodes must be
answered with `UNSUPPORTED` (and a client must tolerate that).

Example (request `req=1`): `F0 7D 4C 41 01 01 01 F7`
Reply (build 2): `F0 7D 4C 41 01 41 01 01 1F 00 00 2F 02 08 08 00 01 10 10 08 F7`

### APPEND PHRASE (`0x02`)

Request payload:

```
trk, flags, bars, len_lo, len_hi, total_ev_lo, total_ev_hi, chunk_idx, chunk_n,
events... (4 bytes each)
```

* `flags` bit 0: start the phrase at the next bar boundary (round the append point up,
  padding any gap with empty steps). Other bits must be zero.
* `bars`: `1..16`; one bar is 16 steps. `len` in the request is `bars * 16` (must match).
* `total_ev`: number of 4-byte events in the whole phrase (`1..128`).
* `chunk_n`: number of chunks (`1..16`); `chunk_idx` is `0..chunk_n-1`.
* Each event is `pos_lo, pos_hi, note_key, velocity`; `pos` is a 14-bit step offset inside the
  phrase (`0..bars*16-1`), `note_key` is `1..11` for drum tracks (the internal kit keys, not GM
  pitches) or a MIDI note for melodic tracks, `velocity` is `1..127`.
* Every chunk except the last carries `max_chunk` events (16); the last carries the remainder.
  A chunk with a wrong index or inconsistent header is `FORMAT`; a chunk that overruns the
  event/step limits is `NO_SPACE`/`RANGE`. On any error the pending append is rolled back.

Reply payload (7 bytes):

```
req, status, chunk_idx, done, len_lo, len_hi, phrases
```

`status=0` is OK; `done=1` only on the final chunk. `len` is the new pattern length after the
append; `phrases` is the number of AI phrases recorded on the track. The first chunk of a
multi-chunk phrase returns `done=0` and the same `len` (the planned new length).

APPEND writes after the existing pattern steps: it never removes existing steps. The new
pattern length and data are ordinary project data, so the project save / `.loom8` backup and
the 3-second autosave carry the phrase across a reboot.

### UNDO LAST (`0x03`)

No payload. Removes the most recent AI-appended phrase on its track (clears the appended range
and restores the previous pattern length). The undo stack is **in RAM** (8 phrases).

Reply payload (7 bytes):

```
req, status, trk, pat, old_len_lo, old_len_hi, phrases
```

Empty stack or a removed pattern answers `NOTFOUND`/`STATE` with a non-zero status (never a
fake success). While a multi-chunk append is in flight it answers `BUSY`.

### TRACK INFO (`0x04`)

Request payload: `trk` (`0..7` or `0x7F`). Reply payload (14 bytes):

```
req, status, trk, pat, phrases, len_lo, len_hi, active_trk, active_slot,
ai_version, build, fw_major, fw_minor
```

`len` is the current pattern length in steps, `phrases` the AI phrase counter, `active_trk`
the selected track, `active_slot` the open project slot (`0x7F` if none), `ai_version=1`,
`build=2` for this fork (stage 6).

### GET PHRASE (`0x05`, build 2+)

Reads the current pattern of a track as flat 4-byte events, in chunks. Request payload
(4 bytes):

```
trk, start_lo, start_hi, max_ev
```

* `trk`: `0..7` or `0x7F` (selected track).
* `start`: 14-bit first step to read (`0..len`); start with `0`, then pass `next` from the
  previous reply until `done=1`.
* `max_ev`: `1..9` events per reply (9 events + 16-byte header = 52 payload bytes, the
  largest body that fits one frame). Values outside `1..9` answer `RANGE`; `max_ev` above 9
  is **not** clamped.
* A step yields one event per kit sound on drum tracks (`note_key` `1..11`) or one event per
  note on melodic tracks (MIDI note). `velocity` is the step's velocity (`100` if unset).
* If a step's events do not fit the remaining `max_ev` budget the firmware stops **before**
  that step and returns `next` equal to that step; the next request re-reads it, so no event
  is ever lost. An empty reply with `done=1` means the pattern is empty or `start >= len`.
* `GET PHRASE` is a read-only request: it never changes the pattern, phrases, tempo, key or
  the undo stack. While a chunked `APPEND` is in flight it answers `BUSY`.

Reply payload: `16 bytes + ev_count * 4`:

```
req, status(=0), trk, pat, drum, len_lo, len_hi, phrases,
start_lo, start_hi, next_lo, next_hi, done, ev_count, tempo, key_scale,
events... (ev_count * 4: pos_lo, pos_hi, note_key, velocity)
```

* `trk` is the resolved track, `pat` the current pattern slot, `drum=1` for drum tracks,
  `len` the pattern length in steps, `phrases` the AI phrase counter, `done=1` when
  `next >= len`.
* `tempo` = current BPM (`seq_tempo(&seq)`, `1..255`), `key_scale` =
  `(brain_key 0..11) << 4 | brain_scale 0..9` (see `BS_*` in `app/seq/seq.h`: 0 major,
  1 minor, 2 dorian, 3 mixo, 4 lydian, 5 phrygian, 6 harm_minor, 7 penta, 8 penta_min,
  9 chromatic).

Example (16-step drum track, `req=20`): `F0 7D 4C 41 01 05 20 7F 00 00 09 F7`
Reply head: `F0 7D 4C 41 01 45 20 00 7F 00 00 10 00 01 00 08 00 50 01 01 ... F7`
(`req=20, status=0, trk=7F→resolved, pat, drum=1, len=16, phrases=0/1, start=0, next=16,
done=1, ev_count=5, tempo=120, key_scale=0x00`, then 5 events).

### Errors (`0x7F`)

Reply payload: `req, op, status` (3 bytes). `op` is the request opcode.

| Code | Name | When |
|---|---|---|
| 0 | `OK` | — |
| 1 | `BUSY` | a chunked append is in flight, or recording/playback forbids the operation |
| 2 | `NO_SPACE` | event count / chunk count over the limit, or the track has no room |
| 3 | `UNSUPPORTED` | unknown opcode, unknown version, flag/bars outside the limits |
| 4 | `RANGE` | note key/step/velocity outside the allowed range |
| 5 | `FORMAT` | bad frame layout, wrong chunk index, inconsistent chunk header |
| 6 | `STATE` | wrong state (no track/pattern, undo target missing) |
| 7 | `NOTFOUND` | `UNDO LAST` with an empty stack |

## Limits (AI v1 fork build 1)

| Limit | Value |
|---|---|
| Bars per phrase | 1..16 |
| Steps per pattern | 1..256 |
| Events per phrase | 1..128 |
| Chunks per phrase | 1..16, 16 events per chunk |
| Undo depth | 8 phrases (RAM; lost on reboot) |
| GET PHRASE events per reply | 1..9 (build 2) |

## Flow

1. Host sends `CAPS`; waits ~350 ms. No valid `CAPS` = stock firmware → fallback (template / raw
   MIDI) with an explicit message; never hang.
2. Host sends `TRACK INFO` to show the current pattern length/phrases.
3. Stage 6: host sends `GET PHRASE` from `start=0` with `max_ev=9` and repeats with `next`
   until `done=1` (events + length + tempo + key/scale = the loop context for continuation).
4. Host sends `APPEND PHRASE` in chunks (16 events per frame), waits for each `done`.
5. Host re-reads `TRACK INFO` and shows the new length/phrases (and `GET PHRASE` again to
   verify the appended bars).
6. "Rollback" sends `UNDO LAST`; the reply confirms the old length and remaining phrase count.

## Firmware implementation

* `app/ai.c` (this fork) is the whole protocol; `app/app.c` dispatches `app_sysex()` as
  `ctl_sysex() || ai_sysex() || smp_frame()` (LCP first).
* `LCP_CAP_AI` lives in `app/controller.h` / `CTL_CAPS_SUP` in `app/controller.c`.
* `AI_BUILD` is `2` and `AI_OPS` is `0x001F` (stage 6 added `GET PHRASE`: opcode `0x05`,
  reply `0x45`, at most `AI_MAX_READ = 9` events per reply).
* The phrase counter uses the previously unused bytes `proj.name[3..10]` with magic
  `'A','I',1` in `proj.name[0..2]`; project save/load carries it untouched.
* Custom firmware builds: `./build.sh --release 0.47-ai1` (FM-1, copex on) and
  `FM1B_OPEN_CFLAGS=-faddrsig ./build.sh --release 0.47-ai1emu` (emulator, copex off).
  Flash via the existing firmware manager ("Custom firmware"), the APK mechanics do not change.

## Emulator

`fm1-live` runs the AI firmware directly and exposes it on USB-MIDI:

```
fm1-live --fwsc loom-0.47-ai1emu.fwsc --usb --shot 5000 --lcd-only
```

with `FM1_USB_SEND='3000:<CAPS hex>;3200:<INFO hex>;3400:<APPEND hex>;3600:<GET PHRASE hex>'`.
The `usb in:` lines are the AI replies. `tools/emulator/ai-v1-smoke.py` checks CAPS
(`ops=0x001F build=2`), TRACK INFO, APPEND, GET PHRASE and UNDO. This is the CI/e2e path for
AI v1 without a physical FM-1.
