# LOOM-8 AI v2 — live assist protocol (build 3)

Status: implemented in `app/ai.c` (AI build 3, FW minor 47). Backwards compatible with AI v1
(`docs/ai-protocol-v1.md`): the frame envelope, CAPS, APPEND, UNDO, TRACK INFO and GET PHRASE are
unchanged, `AI_OPS` now has bits 5..9 as well (`0x03FF`), and `AI_BUILD` is 3.

## Envelope

```
F0  7D 4C 41 01  <op/msg>  <req>  [body ...]  F7
```

* `req` — correlation byte (1..126); the reply carries the same `req`.
* every body byte is 7-bit (0..127); 16-bit values are little-endian 7-bit pairs `lo, hi`.
* the device answers `F0 7D 4C 41 01 7F <req> <op> <status> F7` on errors
  (`status`: 0 OK, 1 BUSY, 2 NO_SPACE, 3 UNSUPPORTED, 4 RANGE, 5 FORMAT, 6 STATE, 7 NOTFOUND).
* an unknown `op` on a frame with a wrong version byte answers `UNSUPPORTED` (v1 behaviour kept).
* Some transports hand the handler a payload that still ends with the closing `F7`; the firmware
  accepts that trailing byte on v2 requests (it is stripped before the length checks).

AI v2 adds five operations (requests `0x06..0x0A`, replies `0x46..0x4A`). The idea: the phone keeps
the track's pattern alive while the FM-1 plays. The phone stages whole phrases **ahead** of the
transport (FEED PHRASE into one of 4 slots, each bound to a bar index); the FM-1 swaps the track's
pattern at the track's own bar boundary with no CPU cost on the device. If the phone goes away the
FM-1 simply keeps playing the phrase it already has — nothing is lost or hung.

## 0x06 ASSIST — on/off for one track (reply 0x46)

Request body: `trk (0..7, 0x7F = the selected track), on (0/1), [policy 0 REPLACE / 1 QUEUE], [bars 1..8]`

* `policy` — REPLACE (default): the phrase *is* the track's pattern (the old content is cleared);
  QUEUE: the phrase is appended after the pattern's own content (the pattern grows).
* `bars` — phrase length the phone intends to feed (default 2, 0 keeps the current value).
* Turning the assist **on** resets the slot ring and the miss counters; turning it off drops all
  staged phrases and leaves the track exactly as it is (the last applied phrase keeps playing).
* `on` on another track while one track is assisted answers `BUSY`.
* Reply body (12 bytes): `req, status, trk (0x7F none), on, policy, bars, staged, flags, bar_lo, bar_hi, len_lo, len_hi`
  * `staged` — number of armed slots (0..4);
  * `flags`: bit0 transport playing, bit1 assist on, bit2 starved (a bar boundary arrived with
    nothing staged — the phrase already playing stays), bit3 `missed > 0`, bit4 a FEED upload is in
    progress (`busy`/`feeding`);
  * `bar` — transport bar since start (see CLOCK), `len` — the track's current pattern length.

## 0x07 FEED PHRASE — stage a phrase for a future bar (reply 0x47)

One phrase is sent in chunks of at most `AI_MAX_CHUNK` (16) events, each chunk its own request.
`slot` 0..3 identifies the slot; a slot is (re)written from chunk 0 and only becomes armed after the
last chunk. One upload at a time (`ai_feed.active`); a second start answers `BUSY`.

Request body (10 bytes + 4 per event):
```
trk(0x7F=assist trk), slot(0..3), at_bar_lo, at_bar_hi, policy, bars,
total_ev_lo, total_ev_hi, chunk_idx, chunk_n, [pos_lo, pos_hi, key, vel] * chunk_n
```
* `at_bar` — the transport bar (same clock as CLOCK's `bar`) the phrase must become active at.
  A slot is applied on the first bar boundary at or after its `at_bar`; the earliest armed slot
  wins (a past-due phrase is applied at the next boundary).
* `pos` — phrase-relative sixteenth `0 .. bars*16-1`.
* `key` — drum tracks: kit sound index `1..11`; synth tracks: MIDI note `1..127`. `vel` 0..127
  (`vel 0` is rejected: `RANGE`).
* `total_ev` — 1..`AI_ASSIST_EVENTS` (96).
* the last chunk carries fewer than 16 events (or exactly 16 with `total_ev == 16*k`); the `done`
  flag in the reply tells the phone the slot is armed.
* Uploading to a slot that is already armed simply replaces it (useful for re-arming a phrase
  whose bar has not come yet).
* Reply body (9 bytes): `req, status, slot, done, at_bar_lo, at_bar_hi, staged, missed, chunk_idx`.

### When the bar boundary comes

While the assist is on, `ai_poll()` runs once per frame from `app_frame()`/`app_input_only()`
(no timer, no extra CPU) and watches the assisted track's playhead:

* when the playhead reaches the end of the track's pattern (`pos == len-1`) or wraps to 0, that is
  a bar boundary with `bar_at` = the bar now starting;
* the earliest armed slot with `at_bar <= bar_at` is applied: its events are written into the
  track's pattern (REPLACE clears the old range, QUEUE appends after the old end), the length is
  updated (`len_put`), the phrase counter and the undo stack are updated (`replace` flag marks
  REPLACE entries so UNDO knows to clear the whole pattern);
* if no slot is armed, the phrase already playing keeps playing and the `starved` flag is set
  with `missed++` (the `missed` counter saturates at 255). **This is the dropout rule**: a lost
  phone never stops, empties or corrupts the track — it just keeps the last valid phrase;
* a phrase whose `bars*16` would exceed `AI_MAX_STEPS` (256) is skipped with `missed++`.

The phone observes what happened through CLOCK (`applied_slot`, `applied_bar`, `phrases`, `missed`).

## 0x08 CLOCK / STATE — transport position + assist state (reply 0x48)

Request body: none. Reply body (22 bytes):
```
req, status, flags, playing, bar_lo, bar_hi, six, bar_six, bpm_lo, bpm_hi,
pos_lo, pos_hi, len_lo, len_hi, assist_trk(0x7F none), staged, missed,
applied_slot(0x7F none), applied_bar_lo, applied_bar_hi, key_scale, phrases
```
* `bar` — transport bar since start (0-based, `step_tick / six_per_bar`); `six` — current
  sixteenth inside the bar (0..15), `bar_six` — sixteenths per bar of the song meter (16 in 4/4);
* `bpm` — whole tempo; `pos`/`len` — the assisted track's playhead step and pattern length;
* `key_scale` — `key << 4 | scale` (scale index of the LOOM-8 brain);
* `applied_slot`/`applied_bar` — the last slot the FM-1 applied and at which bar (0x7F/0 before);
* `phrases` — AI phrase counter of the assisted track.

## 0x09 STOP — soft end of the live assist (reply 0x49)

Request body: `[trk]` (0x7F = the assisted track). Drops every staged phrase and turns the assist
off; the track's pattern is **not** touched — the last phrase keeps playing. Safe to call at any
time (also when the assist is off: answers `was_on = 0`).
Reply body (8 bytes): `req, status, trk(0x7F none), was_on, staged, phrases, len_lo, len_hi`.

## 0x0A UNDO BATCH — undo the last N AI phrases (reply 0x4A)

Request body: `[count]` (1..8; 0 or >8 = all, up to `AI_MAX_UNDO`). Pops undo entries in reverse
order (the same stack APPEND PHRASE pushes to). A REPLACE entry clears the whole range that the
phrase occupied (the original pre-assist content is not kept by the firmware — save the project
first). While a REPLACE phrase of the assisted track is undone, the assist stays on but its staged
phrases are dropped (they belong to the old phrase).
Reply body (8 bytes): `req, status, undone, trk, pat, len_lo, len_hi, phrases`
(`status = NOTFOUND` when the stack was empty).

## Length / limit summary (AI v2)

| limit | value |
|---|---|
| staged phrases (slots) | 4 (`AI_ASSIST_SLOTS`) |
| events per staged phrase | 96 (`AI_ASSIST_EVENTS`) |
| chunk | 16 events (`AI_MAX_CHUNK`) |
| phrase bars | 1..16 (`AI_MAX_BARS`), applied length capped at `AI_MAX_STEPS` = 256 steps |
| undo stack | 8 entries (`AI_MAX_UNDO`), shared with APPEND |
| undo batch | 1..8 per request |

## Robustness

* a FEED upload interrupted mid-way leaves the slot disarmed (the old phrase in that slot, if any,
  is dropped); the track is untouched;
* turning the transport off or pausing leaves the assist on; the next boundary after resuming
  applies a staged slot whose `at_bar` is already due;
* a phone crash/timeout: no further FEED arrives; the FM-1 keeps the last applied phrase and
  reports `starved`/`missed` through CLOCK/ASSIST. Nothing blocks the UI or the transport;
* the undo stack lives in RAM; the project (patterns, length, phrase counter) is saved with the
  project as usual (`mark_dirty()` on every apply/undo).
