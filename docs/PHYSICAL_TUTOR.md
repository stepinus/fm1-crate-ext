# Tutor on a physical FM-1 — protocol notes

What a real FM-1 running **x0x** (and x0x forks such as X0X-RMX) accepts over USB, verified in the
firmware source (`github.com/charlesvestal/fm1-x0x` / `mr-roboto/fm1-x0x-rmx`), not guessed:

| Interface | What it carries |
|---|---|
| USB | One class-compliant **USB-MIDI** interface (VID 0x1209 / PID 0x0001, strings `X0X` / `X0X FM-1`). CDC console and UAC input are compiled out (`X0X_CDC 0`). |
| MIDI IN (USB and TRS) | `engine.c: midi_in` handles only: real-time `0xF8` clock, `0xFA` start, `0xFB` continue, `0xFC` stop; `0x90/0x80` notes on each part's channel (909 = ch 10 GM drum notes, 808 = ch 11, 303A = ch 2, 303B = ch 3, BREAK = ch 4 slices 36..43). **No CC, no program change, no note/CC mapping to buttons or encoders.** |
| MIDI OUT | Clock and the sequencer's notes (`NOTES OUT`, per-part channels). No button/knob/state stream. |
| SysEx | Only the update loader (`M-UPGRADE`, `ota.c`) and `F0 22 24 35 7D F7` (enter UBOOT, `usb.c: sysex_byte`). X0X-RMX adds a project backup/restore SysEx dialogue that asks the user on screen (SEL/HOME). No navigation or state query. |

Consequences for Tutor on a physical unit:

- **Cannot** be driven to a menu, button press or knob turn over MIDI: there is no message the
  firmware listens to for them. `PhysicalFm1Transport` reports those ops as unsupported; it never
  invents a message.
- **Can** play the 27 keyboard keys as MIDI notes 53..79 (F3..G5) on the 303A channel (default
  channel 2), and toggle PLAY with MIDI Start/Stop (0xFA/0xFC).
- **No feedback channel** for the owner's own button/knob gestures, so manual steps are credited
  with Next rather than gesture matching.

## Menu guard in the engine

Every step in the JSON schema has `menu` (canonical x0x menu: HOME, SONG, EDIT, SEQ, ARP, LFO, FX,
GLO) and `enter` (route of control names from the HOME root). `TutorPipeline.prologue(step)` is
always emitted before the step's actions for "Выполнить за меня" (`TutorPipeline.autoOps`):

1. **Reset to HOME root from any state** — `HOME, SEQ, HOME`. `HOME` dismisses an open list,
   question or GLO settings; `SEQ` forces the step screen (always the same view, clearing any
   overlay); `HOME` then opens the pattern screen instead of toggling HOME -> SONG. This is exactly
   what `ui.c: button_tap` does, so the three presses are idempotent from every screen.
2. **Route to the target menu** — `[]` for HOME, `["HOME"]` for SONG, `["EDIT"]`, `["SEQ"]`,
   `["ARP"]`, `["LFO"]`, `["FX"]`, `["GLO"]` otherwise. If a non-toggling screen button
   (EDIT/SEQ/ARP/LFO/FX) is already the first such press in the step's actions, the prologue leaves
   it to the actions so the screen's page is not flipped twice.

`TutorMenuTracker` mirrors the same firmware rules (view, overlay, HOME<->SONG toggle, GLO back to
previous view) and is used in tests and by the UI to show the step's target menu. Because the
physical firmware has no MIDI navigation, the physical stage shows the prologue route as manual
instructions instead of pretending to execute it.