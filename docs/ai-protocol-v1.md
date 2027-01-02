# AI v1 protocol (LOOM-8 stage 5, beta.12)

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
| `0x7F` | — (firmware) | `0x7F ERROR` `req, op, status` | Error with a code |

`trk` is `0..7` (`NTRK`), or `0x7F` for the currently selected track (`sel_trk()`).

### CAPS (`0x41`)

Reply payload (14 bytes):

```
req, ver(=1), ops_lo, ops_hi, fw_major, fw_minor, build,
ntrk, npatt, max_events_lo, max_events_hi, max_chunk, max_bars, max_undo
```

`ops` bits: `1 = CAPS`, `2 = APPEND PHRASE`, `4 = UNDO LAST`, `8 = TRACK INFO`
(`16 = GET PHRASE`, reserved for stage 6). The stock LOOM-8 0.47 fork answers:

```
ver=1 ops=0x000F fw=0.47 build=1 ntrk=8 npatt=8
max_events=128 max_chunk=16 max_bars=16 max_undo=8
```

Example (request `req=1`): `F0 7D 4C 41 01 01 01 F7`
Reply: `F0 7D 4C 41 01 41 01 01 0F 00 00 2F 01 08 08 00 01 10 10 08 F7`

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
`build=1` for this fork.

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

## Flow

1. Host sends `CAPS`; waits ~350 ms. No valid `CAPS` = stock firmware → fallback (template / raw
   MIDI) with an explicit message; never hang.
2. Host sends `TRACK INFO` to show the current pattern length/phrases.
3. Host sends `APPEND PHRASE` in chunks (16 events per frame), waits for each `done`.
4. Host re-reads `TRACK INFO` and shows the new length/phrases.
5. "Rollback" sends `UNDO LAST`; the reply confirms the old length and remaining phrase count.

## Firmware implementation

* `app/ai.c` (this fork) is the whole protocol; `app/app.c` dispatches `app_sysex()` as
  `ctl_sysex() || ai_sysex() || smp_frame()` (LCP first).
* `LCP_CAP_AI` lives in `app/controller.h` / `CTL_CAPS_SUP` in `app/controller.c`.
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

with `FM1_USB_SEND='3000:<CAPS hex>;3200:<INFO hex>;3400:<APPEND hex>'`. The `usb in:` lines are
the AI replies. This is the CI/e2e path for AI v1 without a physical FM-1.
