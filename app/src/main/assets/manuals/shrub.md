---
id: shrub
title: SHRUB guide
short: SHRUB
version: 2.95
tier: upstream
source: https://shrub.audio/guide
updated: 2027-01-02
note: Upstream SHRUB Operation Guide (shrub.audio/guide, guide 1.2, firmware V2.95, December 2026; the roadmap named V2.94).
aliases:
  bass: how-it-sounds
  cc: appendix-c-cc-map
  cc-map: appendix-c-cc-map
  chaos: lfo
  clock: midi-usb
  filter: edit-osc
  matrix: lfo
  midi-cc: appendix-c-cc-map
  nrpn: midi-usb
  oscillators: edit-osc
  program-change: midi-usb
  recovery: appendix-b-recovery
  shortcuts: appendix-a-shortcuts
  usb: midi-usb
  wavetable: wavetables
---
# SHRUB guide

## Welcome {#welcome}
Summary: What SHRUB is: a wavetable synth for the FM-1/SMK-37, free, based on Serum 1.

SHRUB turns the M-VAVE FM-1 into a wavetable synth based on Serum: Serum wavetables and warps,
filters, envelopes and LFOs, a 16-slot mod matrix, the Serum 1 effects rack, an arp, a motion sequencer, a 12-voice
drum machine, a dedicated bass monosynth, and 100 factory presets.

SHRUB is free. This guide covers every control on the FM-1, the web editor, and moving presets and wavetables
between them.

### What's included

- The firmware runs on the FM-1. Everything in Part 1 is about playing it on the device.

- The editor runs in your browser at shrub.audio/editor .
It plays SHRUB right there with no FM-1 needed, and when an FM-1 is plugged in it edits it live, every knob at
once. It's also where you import Serum 1 presets, export to Serum 2, load your own wavetables and build banks.
Part 2 covers it.

### The quick start

- Plug your FM-1 into your computer with USB and turn it on.

- Open shrub.audio/editor/install in Chrome or Edge, press
Use the SHRUB on this site , then Install . It takes about two
minutes. (Details in Getting SHRUB on your device .)

- When it restarts, play. Turn PRESETS to browse sounds. Press EDIT ,
ENV , LFO or FX to dig in.

- To edit all parameters at once, open shrub.audio/editor and press
Connect FM-1 .

- Plug your SMK-37 Pro or Elite into your computer over USB-C and turn it on.

- Open shrub.audio/editor/installSMK in Chrome or Edge, choose
Elite or Pro , press Use the build on this site , then
Install . (Details in Getting SHRUB on your device .)

- When it restarts, play. Turn K5 (PRESETS) to browse sounds. Press PARA (EDIT),
CHORD (ENV), NOTE REPEAT (LFO) or FX to dig in.

- To edit all parameters at once, open shrub.audio/editor and press
Connect .

The printed labels on the SMK-37 belong to M-VAVE's original firmware. With
SMK-37 Pro / Elite selected in the bar above, every SHRUB control in this guide shows its printed
SMK-37 label right beside it (for example, EDIT PARA or
SAVE BT ).

If you already use Serum, see SHRUB vs Serum for the main
differences, especially the shared filter.

Part 1

## SHRUB on the FM-1 and SMK-37 {#install}
Summary: What SHRUB is for the FM-1 and how to get it (shrub.audio).

Pages, controls, and button shortcuts.

## Installing SHRUB / going back to M-VAVE firmware {#install-steps}
Summary: Installing SHRUB, going back to M-VAVE firmware and what to do if something goes wrong.

SHRUB installs directly from a web page over USB using Web MIDI in Chrome or Edge on a computer (Safari and
Firefox do not support Web MIDI).

- Connect the FM-1 to your computer with a USB cable and turn it on.

- Close the SHRUB editor, M-VAVE's updater and any music software that's using the FM-1.

- Open shrub.audio/editor/install .

- Press Use the SHRUB on this site for the latest version, or
Choose package (.fwsc)… if you have a file.

- Press Install and allow MIDI when the browser asks.

- Leave the cable alone until both progress bars finish (firmware + factory presets, about two minutes). The FM-1
shows SHRUB UPDATE while it's working.

The FM-1 restarts into SHRUB, shows the splash screen, and opens on the HOME page.

The installer

- Back up the keyboard's whole flash first if you want a full restore image.

- Connect the SMK-37 Pro or Elite to your computer over USB-C and turn it on.

- Close the SHRUB editor, M-VAVE's updater and any music software that's using the keyboard.

- Open shrub.audio/editor/installSMK (the FM-1 installer
refuses SMK-37 packages, and vice versa).

- Choose Elite or Pro , then press Use the build on this site
(or Choose package (.fwsc)… ).

- Press Install and allow MIDI when the browser asks. Leave the USB cable connected
until both the Firmware and Factory presets bars finish.

Factory key calibration and the chip key are left untouched, and your presets survive updates. MIDI OUT goes over
both USB MIDI and the TRS MIDI OUT jack (the SMK-37 has no TRS MIDI IN jack).

Updating to a newer version follows the same steps. User presets and wavetables are preserved.

### If something goes wrong

- It stopped part way. The FM-1 stays in update mode, even after turning it off and on.
Run the installer again to resume. If nothing had been written yet, it returns to its previous firmware
automatically after a minute.

- The installer can't find the FM-1. Close anything else that might be using it (on Windows, only
one program at a time can use its MIDI port). Try another cable or USB port.

- It's running some other firmware. The installer knows M-VAVE's own firmware and SHRUB. If yours
runs something else and the installer doesn't see it, put M-VAVE's firmware back first, then install SHRUB.

- Nothing works and the screen is dark. Use USB recovery mode: hold OCT− and
OCT+ while you turn the FM-1 on, with the cable connected. See
Recovery and troubleshooting .

### Going back to M-VAVE's firmware

Any time you like. Get the official firmware package from M-VAVE and run their updater as you normally would. The
FM-1's boot code is never touched by SHRUB's installer, so the way back always works.

One thing to know: M-VAVE's V15 keeps a settings record that SHRUB's installer up to V1.39 erased, and V15 without
it can play one note at a time (its own updater doesn't put it back). From V1.40 the installer leaves it alone. If
your FM-1 ran an earlier SHRUB and V15 plays one note at a time after going back, tell us.

## The lay of the land {#controls}
Summary: DAW mode, the knobs, buttons, keys and the screen.

The FM-1 has seven endless encoders, a MASTER volume knob, fourteen buttons, 27 keys, and a screen.

The SMK-37 Pro / Elite has 8 endless encoders (K1–K8), 4 faders (F1–F4), 16 velocity/aftertouch pads,
18 panel buttons, pitch & mod wheels, a sustain pedal jack, 37 velocity-sensitive keys, and the same SHRUB display.

SMK-37 Pro / Elite panel: green = SHRUB guide name, grey = label printed on the keyboard. Tip: GLOBAL → KEYS also lets you switch K1–K8 to FM-1 knob order (K1=MASTER, K2=PRESETS, K3=SELECT, K4=ALGO, K5–K8=KNOB 1–4).

| SHRUB Guide Name | Printed on SMK-37 | Function |
| EDIT · ENV · LFO · FX | PARA · CHORD · NOTE REPEAT · FX | Sound engine, envelopes, LFOs/matrix, FX rack |
| GLO · SEL · HOME · SAVE | GLOBE · SCALE · PATCH · BT | Voicing/Global, scales/DRUMS shift, Home/macros, Save |
| PLAY · REC · OCT−/OCT+ | SEQ PLAY · SEQ REC · OCTAVE −/+ | Transport, recording, octave shift (±3) / latch |
| KNOB 1–4 · PRESETS · ALGO · SELECT · MASTER | K1–K4 · K5 · K6 · K7 · K8 | Default SMK layout (or FM-1 layout in GLOBAL → KEYS → KNOBS ); PRESET CTL chooses KNOB (default, turn pages) or ( step presets, FADER BANK + or hold and turn the algorithm knob to step categories, and the preset knob becomes TEMPO ) |
| Faders F1–F4 | F1–F4 (+ FADER BANK) | Tap FADER BANK to toggle Bank A (CUTOFF, RES, A POS, B POS) and Bank B (MACRO 1–4) |
| Pads 1–16 | 1–16 (+ KNOB BANK ) | KEYS / HIGH / BASS (303) / DRUM (1–12) modes (persisted, also in GLOBAL → KEYS); on DRUMS, KNOB BANK + toggles X0X STEPS ↔ LIVE PADS |
| Shift / DAW | KNOB BANK · | KNOB BANK + K1–K8 : direct FX mix/Glide/Fat (with screen popup); (0.4 s): DAW MIDI controller & Ableton Live mode |

### DAW Mode & Ableton Live Remote Script

Hold < and > together for ~0.4 s to enter or leave DAW Mode . While in DAW Mode, the SMK-37 stops playing SHRUB’s synth/sequencer and acts as a dedicated USB/TRS MIDI controller for your DAW (keys, velocity/aftertouch pads, 4 faders, 8 knobs, wheels, sustain pedal, and CC buttons).

For Ableton Live , install the optional SMK37-Shrub MIDI Remote Script from shrub.audio/editor/liveSMK.html (also linked on the SMK-37 installer page). When Live connects in DAW Mode, the SMK-37 screen displays the selected track, active device, pad mode, transport state, and tempo, and maps:

- Pads 1–16: RGB 4×4 Session clip launcher (2×2 block per track across 4 tracks × 4 scenes). Press GLOBE to switch pads between CLIP launching and PADS note/aftertouch play (automatically arming the selected track). Switch to Pad Bank 2 ( KNOB BANK + FADER BANK ) for per-track Arm (1–4), Mute (5–8), Stop Clips (9–12), and Solo (13–16).

- Knobs & Faders: K1–K8 control the selected device’s first 8 parameters; F1–F4 control mixer volume for the 4 tracks in the Session box.

- Transport, Navigation & Views: SEQ PLAY (green LED follows Live transport), SEQ REC , < / > (select track), OCT− / OCT+ (shift Session scenes), CHORD (arm track), ARP (metronome), SCALE (loop), NOTE REPEAT (stop all clips), BT (undo), PATCH (Session / Arrangement), PARA (Clip / Device detail), FX (Device view), and SEQ (Session view).

### The knobs

| Control | What it does |
| MASTER | Volume. The caret on the meter in the top corner of every page shows its level. |
| PRESETS | Browse presets, from any page. The name shows straight away and the sound loads once you stop turning (so you can spin past twenty presets without loading them all). It always takes you to HOME. |
| SELECT | Turns the pages of the part you're on (the dots in the header show which page). On SAVE it moves the cursor, on SEQ it picks the lane. |
| ALGORITHM | The part's "type" knob: the wavetable on an oscillator, the filter type, an LFO's mode, an effect's mode, the arp's pattern. On HOME it jumps between preset categories. |
| KNOB 1–4 | The four knobs drawn along the bottom of the screen. They change with every page. |

The knobs speed up when you spin them. Turn slowly for fine moves (1% a click), flick for big
ones. Values glide smoothly between clicks, like a real pot.

### The buttons

Each section button opens its section. Press it again to step to the next part of that section.
Pills across the top of the screen show that section's parts, with the one you're on lit: always on ENV and LFO,
for a moment after each press on EDIT and GLO. You can also hold EDIT, ENV, LFO or FX and turn SELECT to move through
the parts either way.

| Button | Opens | Press again for |
| EDIT | OSC A | OSC B → SUB/NOISE → FILTER; hold SEQ and press EDIT for the bass knobs (SUB/NOISE page 3) |
| ENV | ENV 1 | ENV 2 → ENV 3 → MATRIX |
| LFO | LFO 1 | LFO 2 → LFO 3 → LFO 4 → CHAOS → MATRIX; hold it and press OCT+ / OCT− to add or delete a drawn point (see LFO ) |
| FX | FX RACK | each effect that's in the rack, in rack order; hold SEQ and press FX to mute or unmute the selected lane or drum track |
| GLO | VOICING | GLOBAL; hold SEQ and press GLO to make the selected note lane a BASS lane, or a plain note lane again (see SEQ ) |
| SEL | SCALE | —; on the SEQ page, hold SEQ and press it to transpose the sequence (see SEQ ); on DRUMS, press it to switch the knobs between SOUND and STEP EDIT, or hold it for step accents, track mutes, and mix controls (see DRUMS ) |
| HOME | the preset's home page, in the view you used last | switches between HOME's own knobs and the MACROS; hold it to make the preset a favorite; hold SEQ and press HOME for DRUMS |
| ARP | the arp | turns the arp on and off |
| SEQ | the sequencer's lanes | Hold again for the shortcut sheet: FX to mute, SEL to transpose, ENV for MONO/POLY, EDIT for bass knobs, GLO for a BASS lane, HOME for DRUMS , ARP for SONG. A key selects a sequence or drum pattern; OCT− / OCT+ delete (see SEQ ). |
| SAVE | the save page | saves |
| PLAY | Starts and stops the transport (arp, lanes, click). Its light blinks with the beat: green while it plays, red while it records. |
| REC | Records knob moves and notes into the sequencer's lanes, from the next bar. From stop it counts in a bar first. |
| OCT− / OCT+ | Shift the keys an octave down or up, three octaves each way. OCT− stays lit while you're below the middle octave, OCT+ while you're above it. |
| OCT− and OCT+ together | The latch: notes you let go keep sounding, as with a sustain pedal held down, and both buttons light. Press a latched note's key again to let just that note go, so you can hold a few low notes and play others over them. Press both buttons again and all the notes fade out as they would on letting go. A latched note's light stays on its own key as you change octave, and goes dark while that key is off the end of the keyboard. A sustain pedal on MIDI lights the two buttons too. |

### The keys and their lights

The 27 keys play at a fixed velocity of 100 (they don't sense how hard you hit them). Their lights show the notes
that are sounding, wherever they come from: your fingers, MIDI, or the arp. On the SCALE page they light up the
scale instead; set KEYS LIT on its second page to ALWAYS and the scale's keys glow softly on every
page. If you play in the dark, KEY LIGHT on GLOBAL's KEYS page makes the unlit keys glow
faintly.

### The screen

Every page is laid out the same way:

- The header: the part's name in its Serum colour, dots for its pages, and the output meter
(green to yellow to red, with MASTER's caret on it).

- The display: the part's picture: wavetables in 3D, envelope and LFO shapes with the playing
position, the filter curve, and the active effect display.

- The deck: four Serum knobs for KNOB 1–4. A modulated knob shows a blue ring indicating
its modulation range. GLOBAL hides the deck and uses the full display for the list while the knobs still edit
the selected row.

When you change a stepped value (a wavetable, a filter type, a mode) its name shows up big over the display
for a moment.

OSC A: header, display, deck

## HOME and presets {#home-presets}
Summary: Presets, MACROS, favorites and EDITED state on the HOME page.

HOME is where SHRUB starts and where PRESETS always brings you. It shows the preset's number and its name big,
its category as the title (in the category's colour), both oscillators with their wavetables' names, and the
effects that are on.

Its four knobs are the ones you'll reach for most: CUTOFF , RES ,
and both oscillators' wavetable positions, A POS and B POS . The preset's
LEVEL is on the GLOBAL page.

Press HOME again while you're on HOME and the knobs become the four macros (see below).

HOME

### The presets

There are 128 preset slots. Slots 1 to 100 hold the factory presets, sorted into seven categories:
BASS , LEAD , MISC , PAD , PLUCK ,
SEQ and SYNTH . Slots 101 to 128 start out as INIT, ready for yours. You can save
over any slot (including slots 1 to 100), and restore the factory presets any time from the Web Editor.

- PRESETS steps through every slot.

- ALGORITHM on HOME jumps to the first preset of the next (or previous) category.

- A MIDI program change picks the slot with that number. PROGRAM on MIDI IN can turn that off.

When a preset loads, SHRUB fades out active notes (about 3 ms) and clears effect tails and filter state before
starting the new sound.

### MACROS: HOME's other view

Four macro knobs, MACRO 1–4 . Macros are matrix sources: route one in the matrix (or drag it onto
knobs in the editor) to control multiple parameters at once. Factory MIDI CCs 16–19 control them too.

- Press HOME on HOME to put the macros on knobs 1–4; press it again for CUTOFF, RES, A POS and
B POS. The chips under the title show which view is active.

- The view stays. Going to HOME from another page, changing presets, or restarting the FM-1 keeps
the selected view. Set it to MACROS so every preset opens with its macros on knobs 1–4.

- Where a macro goes: turn one and, for a moment, the oscillators make way for its targets:
M1: CUTOFF , or M2: A WT POS, RES . A macro that goes nowhere shows M3: - .

### Favorites

Hold HOME for a moment (about a second) to make the preset a favorite. Its title gets a
star (PAD *). Hold it again to take it off. Once you have favorites, ALGORITHM on HOME also steps through a
FAVORITES group, and PRESETS stays among them while you're in it.

### "EDITED, TURN AGAIN"

If you've changed the sound and then bump PRESETS, SHRUB doesn't throw your edits away. It says
EDITED / TURN AGAIN . Pause a moment and turn again to move on (and lose the edits), or press SAVE to
keep them.

### Power off, pick up where you left off

SHRUB automatically stores the working sound and its lanes a couple of seconds after you stop editing, so turning
the FM-1 off and back on restores your state. Use SAVE to store the sound permanently in a preset slot.

## Saving your sounds {#saving}
Summary: How SHRUB saves presets and what is stored on the FM-1.

Press SAVE . The save page shows the slot it will save into, the name, and what's in that slot
now ( REPLACES … ).

| Knobs | SLOT 1–128 | CURSOR or SELECT | LETTER or ALGORITHM | CATEGORY 7 of them |

Pick a slot, spell the name (up to 16 characters: letters, numbers, space and -+./#&![] ),
pick a category, then press SAVE again . It says SAVED .

Pressing any other section button leaves without saving.

SAVE

When saving an edited factory preset, SAVE defaults to the first free INIT slot so you do not
overwrite the original by accident. Saving a user preset defaults to its current slot.

If the sound has sequencer lanes, the page says SAVE AGAIN: SOUND + LANES , and they are saved
into the same 1 KB slot as the sound. Many sequences (or very busy ones) may not fit; watch for
SAVED, NO LANES below. Messages you may see after saving:

| Message | What it means |
| SAVED | Saved normally. |
| SAVED, THINNED | The lanes were too detailed to fit, so SHRUB smoothed them a little. |
| SAVED, NO LANES | The lanes didn't fit at all. The sound is saved without them. |
| SAVED, AUX CUT / LFOS CUT / NO LFO 4 | A very big patch had to lose a little to fit its slot (an aux modulation, or an LFO's drawn shape). |
| NOT SAVED: STORAGE FULL | The FM-1's preset memory is full. Free some room in the editor's LIBRARY (or save over an old slot). |

## EDIT: the oscillators, sub, noise and filter {#edit-osc}
Summary: OSC A/B, sub, noise, bass and the filter on the EDIT page.

Press EDIT for OSC A, and keep pressing for OSC B, SUB/NOISE and FILTER. SELECT turns each part's pages.

### OSC A and OSC B

Two wavetable oscillators, just like Serum's. ALGORITHM picks the wavetable : 72 built in (Serum
2's, a pack from Serum 1, the tables its factory presets use, a few rule-based ones, and eight read off The
Shrub itself), the user tables you
load from the editor, and ADDITIVE , a table you build from harmonics.

OSC A

| Page | Knob 1 | Knob 2 | Knob 3 | Knob 4 |
| 1 | WT POS which frame plays | WARP the warp mode | AMOUNT how much warp | LEVEL |
| 2 | VOICES unison, 1–8 | DETUNE | BLEND center vs. detuned | WIDTH stereo spread |
| 3 | OCT | SEMI | FINE | RANGE unison detune range |
| 4 | PAN | PHASE where notes start; MEM at the top | RAND random start phase | SNAP WT POS: whole frames only |

ALGORITHM: the wavetable. With ADDITIVE chosen, three more pages appear for its harmonics
(pick a harmonic and set its level and phase; gain, mode, warp, start, end, curve and frames).

The warp modes are Serum's own: OFF, SYNC, SYNC WIN, SYNC 1/2 WIN, BEND+, BEND−, BEND+/−, PWM, ASYM+, ASYM−,
ASYM+/−, FLIP, MIRROR, the REMAPs, QUANTIZE, PD (B), FM (B), FM (NOISE),
FM (SUB), AM (B), AM (NOISE), AM (SUB), RM (B), RM (NOISE), RM (SUB). On OSC B, the "(B)" ones read "(A)".

**The REMAPs**

Serum's Remap warp reads the wave along a curve: horizontal is the oscillator's position in its cycle, vertical is
the readout position in the wave. A straight diagonal leaves the wave unchanged, and AMOUNT pulls it
toward the curve. SHRUB includes 26 built-in curves. Their graphs at AMOUNT 100%:

8SQR 16 steps, low and high

16SQR 32 steps, low and high

FLAT flat at the middle

BLACK low, then high

2SAW the wave twice: an octave up

3SAW 3 times: an octave and a fifth

4SAW 4 times: 2 octaves

8SAW 8 times: 3 octaves

12SAW 12 times

16SAW 16 times: 4 octaves

4TRI forward and back, 4 times

8TRI 8 times

12TRI 12 times

16TRI 16 times

KNEE most of the wave in the first half

PEAK forward and back

PEAK2 in half the cycle

PEAK4 in a quarter

PEAK8 in an eighth

1SIN FM by a sine at the pitch

2SIN at twice the pitch

3SIN at 3 times the pitch

4DOWN backwards, 4 times

HOLD the middle held

CHIRP faster and faster

RAND 16 steps in no order

To use a REMAP curve in Serum 2, export the sound and the curve is
written to Remap 1 automatically. To draw one by hand, set the oscillator's warp to Remap 1, open its graph and
place the points as pictured, with the grid snapped to the count (8 across for 8SAW, 16 for 8SQR).

On the FM-1 the new ones follow FM (B) at the end of the WARP knob. In the editor they are all under REMAP in the
warp menu.

### SUB, NOISE and BASS

| Page | Knob 1 | Knob 2 | Knob 3 | Knob 4 |
| 1 | SHAPE | OCT −4 to +4 | SUB BUS FX A ← DRY → AUX | SUB its level |
| 2 | COLOR | PITCH | | NOISE its level |
| 3 | BASS CUT cutoff | BASS RES resonance | BASS ENV env depth | BASS DCY decay |
| 4 | BASS LVL 0–100% | BASS GLD slide time | BASS BUS FX A ← DRY → AUX | BASS ACC accent depth |

ALGORITHM: the sub's shape: SINE, TRIANGLE, SQUARE, SAW, ROUND RECT or PULSE.

SUB BUS is a bipolar FX bus blend ( FX A ← DRY → AUX ). Filtering is
controlled independently by the voice filter's S switch across all SUB BUS positions: when
S is on, the sub passes through the voice filter first; turn S off for a
completely unfiltered sub. Full left ( FX A , the default) sends the sub into FX Slot 1. Center
( DRY ) bypasses the entire FX rack and joins clean at the output (with S off,
this matches Serum 1's Direct Out). Full right ( AUX ) sends the sub into AUX
INPUT in the FX rack (or clean post-FX when AUX INPUT is absent). Intermediate positions blend dry
low-end punch alongside FX A or AUX — see Bussing, Blending & Parallel FX Routing .

The noise comes in seven colours: WHITE, PINK, BROWN, BLUE, CRUSH, RADIO and SID. RADIO reads the FM-1's own Bluetooth radio
set-up data with a head that the data itself throws about (self-FM), faster for higher notes, and jumps somewhere
new in bursts and lulls: it comes round only after minutes. Every note starts it at the same place, so a note
plays the same each time; for RADIO, PITCH above 50% chooses that place instead of raising the pitch. SID
is a clocked 6581-style digital noise generator that tracks keyboard pitch plus PITCH across ~19
octaves — from slow mechanical clicks and ocean waves to pitched metallic snares, hats, cymbals and chiptune crunch.
PITCH at 50% is the noise as it is. Turn it down and it rumbles, turn it up (to +1 octave) and it hisses brighter.

BASS (pages 3 and 4; hold SEQ and press EDIT from anywhere to
jump straight to page 3) is a bass monosynth that runs alongside the synth without using any of
the 16 voices or the shared filter. It runs a sawtooth into its own soft-clipped 4-pole ladder filter with a
decaying envelope and pitch glide on overlapping notes. By default BASS OUT is AUX ,
which shares the sub's direct bus: put AUX INPUT in the FX rack to process BASS through the
effects after that slot (such as DISTORTION , COMPRESSOR or PUMP )
while earlier effects stay on the main synth. With no AUX INPUT in the rack, or with
BASS OUT set to MAIN , BASS mixes in dry after the effects. Any note lane set to
BASS plays this voice (see SEQ ).

- BASS CUT (page 3, Knob 1): base cutoff of the 4-pole ladder filter.

- BASS RES (page 3, Knob 2): filter resonance, up to self-oscillating acid squelch.

- BASS ENV (page 3, Knob 3): how far each non-legato note's envelope sweeps the cutoff above
BASS CUT . Turning it up also pulls the cutoff floor lower (up to 1¼ octaves) so
wide sweeps still close down deep.

- BASS DCY (page 3, Knob 4): decay time of the filter and amplitude envelopes.

- BASS LVL (page 4, Knob 1): output level of the BASS voice (0–100%, default 84%, saved with the preset; BASS KEEP holds it across a preset that has no bass of its own).

- BASS GLD (page 4, Knob 2): slide time on overlapping notes, from the classic 16 ms per octave
at 0% up to 512 ms per octave. Overlapping a short note over a held note slides up to the new note and slides
back down when the short note ends.

- BASS BUS (page 4, Knob 3): bipolar bus blend ( FX A ← DRY → AUX ; default
AUX ). Full left sends BASS into FX Slot 1 ( FX A ); center ( DRY )
bypasses all FX; full right ( AUX ) enters at AUX INPUT . Values in between blend
dry acid bass alongside FX A or AUX.

- BASS ACC (page 4, Knob 4): accent depth (0–100%, triggered by notes with
velocity > 100).

### FILTER

Serum's filters, 76 types of them: the SVFs (LP, HP, BP, PEAK, NOTCH in 6, 12 and 24 dB), Serum 1's MG LOWs,
the ladders (MG LADDER, MG DIRTY, ACID LADDER), FRENCH LP, BANDREJECT, ALLPASSES, REVERB, all 32 combs, flangers
and phasers, and the dual-filter combos (L+H, L/B/H and friends).

FILTER

| Page | Knob 1 | Knob 2 | Knob 3 | Knob 4 |
| 1 | CUTOFF | RES | DRIVE | MIX dry vs. filtered |
| 2 | FAT the type's extra knob | KEY TRK | ENV 2 ENV 2 into cutoff | STEREO cutoff spread L/R |
| 3 | A OSC A through it | B OSC B | N noise | S sub |

ALGORITHM: the filter type. FAT is whatever the type's second knob is in Serum (Smooth, Pain,
Width, Damp, Boeuf, and so on).

One filter for all the voices. SHRUB uses a single paraphonic filter shared by
all notes. Single notes behave like Serum; chords share the filter and its envelope, and resonance responds to the
combined signal. See The one filter .

## ENV: the envelopes {#env}
Summary: Amp, filter and modulation envelopes.

Three Serum envelopes. ENV 1 is each note's volume. ENV 2 is wired to the
filter's ENV 2 knob and the matrix, ENV 3 to the matrix only.

| Page | Knob 1 | Knob 2 | Knob 3 | Knob 4 |
| 1 | ATTACK | DECAY | SUSTAIN | RELEASE |
| 2 | HOLD | A CURVE | D CURVE | R CURVE |

ENV 1

The display draws the envelope with Serum's curves and a dot riding along it for the newest note.

ENV 1 is per note. ENV 2 and ENV 3 are shared across all notes: each new note restarts them from
their current level, and they release when the last key is up.

## LFO: the LFOs, chaos and the matrix {#lfo}
Summary: LFO 1-4, drawing shapes, CHAOS and the 16-slot MATRIX.

### LFO 1–4

Four LFOs, drawn as Serum draws them, with the playing position moving along the shape. They're shared by all
the notes.

LFO 2

| Page | Knob 1 | Knob 2 | Knob 3 | Knob 4 |
| 1 | RATE Hz, or a note length with BPM on | SKEW where the peak sits | DEST where it goes | AMOUNT how much |
| 2 | BPM tempo sync | MODE | PHASE | BIPOLAR |
| 3 | START level at the start | PEAK level at the peak | END level at the end | RANDOM OFF, S&H, SMOOTH |
| 4 | POINT X | POINT Y an extra point | SMOOTH | DEPTH |
| 5 | POINT which point (DRAW) | X where in the cycle | Y its level | CURVE the bend to the next point |

ALGORITHM: the mode: FREE (keeps running), RETRIG (restarts with
each note) or ENVELOPE (runs once per note, like an envelope).

DEST and AMOUNT are a shortcut into the matrix: they edit the first matrix slot this LFO feeds. Turn
DEST on an LFO that goes nowhere yet and SHRUB grabs a free slot for it. With BPM on, RATE steps through 43 note
lengths (straight, dotted and triplet).

The default shape is a skewed triangle set by START, PEAK (at SKEW), END, and the optional extra
POINT. Put PEAK at the start for a saw or at the end for a ramp, or draw a custom shape on the FM-1 or in the
editor.

**Drawing a shape**

Page 5, DRAW , draws the shape freely, as the editor does: up to 17 points, with a curve between
each two. POINT picks a point (it lights up on the picture), X moves it along the
cycle (between its neighbours; the first and last stay at the cycle's start and end), Y sets its
level, and CURVE bends the line to the next point.

- Add a point: hold LFO and press OCT+ . It lands halfway along the line after the
selected point, right on the shape, so nothing changes until you move it.

- Delete a point: hold LFO and press OCT− . The selected point goes (the two ends
stay).

The first edit turns the four-point shape into the same shape drawn, so it sounds just as it did. Turning SKEW,
START, PEAK, END, POINT X or POINT Y on a drawn LFO goes back to the four-point shape (the drawing is gone, so save
first if you like it).

Drawn points take room in the saved sound. A sound that's already very big (lots of lanes and matrix slots) with
several LFOs drawn in full may say SAVED, LFOS CUT when saved: one drawing didn't fit (see
saving ).

### CHAOS

Two strange attractors from Serum 1: CHAOS 1 (Lorenz) and CHAOS 2 (Rössler).
Each provides two continuous, non-repeating modulation sources (X and Y) for slow, evolving movement.

| Knobs | RATE chaos 1 | BPM chaos 1 sync | RATE chaos 2 | BPM chaos 2 sync |

### MATRIX

Sixteen slots, Serum's layout. Each slot takes a source to a destination by an
amount . KNOB 1 picks the slot on every page; the other knobs edit it.

The matrix comes last when you press ENV again and again, and last on
LFO too, since both are buttons for modulation sources. It's the same matrix from either one.

| Page | Knob 1 | Knob 2 | Knob 3 | Knob 4 |
| 1 | SLOT 1–16 | SOURCE | DEST | AMOUNT |
| 2 | SLOT | BIPOLAR | CURVE | |
| 3 | SLOT | AUX a second source scaling it | MODE aux in or inverted | AUX CURVE |

The sources:

LFO 1 LFO 2 LFO 3 LFO 4 ENV 1 ENV 2 ENV 3 CHAOS 1X CHAOS 1Y CHAOS 2X CHAOS 2Y NOTE RAND VELOCITY MOD WHEEL AFTERTOUCH BEND MACRO 1 MACRO 2 MACRO 3 MACRO 4 CC2 BREATH CC5 GLIDE FIXED VOICE MOD

FIXED outputs a constant maximum value, adding the slot's amount directly to the destination.
The editor's lane mutes use it. VOICE MOD outputs the current step's MOD value from
VOICING page 4 (−64 to +64); when routed to A COARSE , B COARSE , or
MAST TUNE at +100% bipolar, 1 step equals 1 semitone.

In the editor, the matrix's ASSIGN menu makes common assignments in the free slots:
Velo > Amp (VELOCITY to AMP, bipolar), Vibrato via CC1 (a free LFO to MAST TUNE, a semitone either way, scaled by the mod
wheel) and Macros to Note Lane Mutes (MACRO 1 to 4 each muting one of the sequencer's note lanes).

Continuous parameters across SHRUB can be modulated: pitches, levels, WT POS, warp, unison, the filter, envelope
times, LFO rates and shapes, every effect's main knobs, the macros' targets, and GLIDE (its time,
read as each note starts gliding).

Wind controllers: most send breath on CC 2 and their glide sensor on CC 5, and
those are sources here: CC2 BREATH to CUTOFF and AMP for breath control, CC5 GLIDE to GLIDE. MOD
WHEEL, AFTERTOUCH, CC 2 and CC 5 are smoothed over a few milliseconds so breath-controlled filter sweeps stay smooth
on every filter type. (CC 5 also still sets the GLIDE knob through the factory CC map.)

## FX: the effects rack {#fx}
Summary: The Serum 1 effects rack, bussing and parallel routing.

Serum 1's effects, in a rack of seven slots . The FX RACK page lists the slots; press FX again to
step through the effects that are in the rack, in order.

| Knobs | SLOT 1–7 | MODULE what's in it | MOVE up or down the rack | ON on or off |

The modules: HYPER/DIM, DISTORTION, FLANGER, PHASER, CHORUS, DELAY, COMPRESSOR, REVERB, EQ, FX FILTER, PUMP,
AUX INPUT and BUS MERGE. On an effect's own page the rack runs across the top as chips, lit when they're on.

FX RACK

| Effect | Knob 1 | Knob 2 | Knob 3 | Knob 4 |
| HYPER/DIM | UNISON | RATE | DETUNE | MIX |
| page 2 | DIM SIZE | DIM MIX | | |
| DISTORTION | DRIVE | MIX | LEVEL | FILTER OFF, PRE, POST |
| page 2 | FREQ | Q | LP/HP | |
| FLANGER | RATE | DEPTH | FEEDBACK | MIX |
| page 2 | BPM | WIDTH | | |
| PHASER | RATE | FREQ | DEPTH | FEEDBACK |
| page 2 | BPM | WIDTH | POLES | MIX |
| CHORUS | RATE | DEPTH | FEEDBACK | MIX |
| page 2 | DELAY 1 | DELAY 2 | LPF | |
| DELAY | TIME L | TIME R | FEEDBACK | MIX |
| page 2 | BPM | LINK | FREQ | BW |
| COMPRESSOR | DEPTH RATIO in single band | THRESH | UPWARD ATTACK in single band | TIME RELEASE in single band |
| page 2 | GAIN | MIX | OTT multiband on/off | |
| REVERB | SIZE | DECAY | WIDTH | MIX |
| page 2 | LOW CUT | HIGH CUT | SPIN | |
| EQ | FREQ 1 | Q 1 | GAIN 1 | TYPE 1 |
| page 2 | FREQ 2 | Q 2 | GAIN 2 | TYPE 2 |
| FX FILTER | CUTOFF | RES | DRIVE | MIX |
| page 2 | FAT | STEREO | | |
| PUMP | RATE bar … 1/16, dotted, triplets | DEPTH | RELEASE | CURVE |
| AUX INPUT | SYN BUS FX A ← DRY → AUX | SUB BUS FX A ← DRY → AUX | DRUM BUS FX A ← DRY → AUX | BASS BUS FX A ← DRY → AUX |
| page 2 | MODE OFF, THRU, SPLIT | IN GAIN −∞ to +12 dB | DRUM LVL 0–100% | BASS LVL 0–100% |
| BUS MERGE | Rejoins SPLIT Chain A + Chain B mid-rack so downstream FX act as a shared Master Glue bus (same knobs as AUX INPUT). |

ALGORITHM on an effect's page is its mode, or just on and off. The EQ's bands are LO SHELF, PEAK or HP, and HI SHELF, PEAK or LP.

- DISTORTION: TUBE, SOFT CLIP, HARD CLIP, DIODE 1, DIODE 2, LINEAR FOLD, SINE FOLD, ZERO-SQUARE,
DOWNSAMPLE, ASYM, RECTIFY, SINE SHAPER, STOMP BOX, TAPE SAT., SOFT SAT.

- DELAY: NORMAL, PING-PONG, TAP. REVERB: PLATE, HALL.

- COMPRESSOR: on and off. With OTT on it runs as a three-band upward and
downward compressor; with OTT off it runs as a single-band compressor. The display shows each band's level against
its thresholds.

- FX FILTER: every voice filter type, after the voices and effects that come before it.

- PUMP: on and off. Tempo-synced volume ducking: on every note length of
RATE the sound ducks by DEPTH and swells back up over RELEASE
(how much of the length it takes). CURVE shapes the swell: 0% a straight line, 50% (the default) a
curve that stays down a little longer, 100% steeper still. It follows the transport, so with a MIDI clock coming in
it ducks on the clock's beats; stopped, it keeps pumping at TEMPO. The picture shows one length of the duck with
the playhead. In slot 1 it pumps the voices before every other effect; later in the rack, the effects ahead of
it pump too.

- AUX INPUT & BUS MERGE: split SHRUB's single 7-slot FX rack into up to three parallel paths
( FX A , AUX , and clean DRY ) with optional mid-rack Master Glue.
IN GAIN trims the incoming Chain A signal ahead of AUX INPUT (−∞ to +12 dB).
MODE chooses how Chain A and the AUX bus combine:

- OFF: bypasses AUX INPUT; anything sent to the AUX bus mixes in clean after the rack.

- THRU: sums the AUX bus into the chain at that slot. Effects before AUX INPUT stay on Chain A;
effects after it process Chain A and AUX together.

- SPLIT: parks Chain A (everything before AUX INPUT, trimmed by IN GAIN) and runs the slots
after AUX INPUT on the AUX bus only. Without BUS MERGE , Chain A rejoins at the
end of the rack.

- BUS MERGE (MERGE): place in any slot after AUX INPUT (in SPLIT
mode) to sum Chain A and Chain B back together right there — any slots placed after MERGE
(such as COMPRESSOR / OTT , PUMP , or EQ ) become a shared
Master Glue bus, while DRY stems still bypass everything cleanly.

Adding AUX INPUT automatically switches SUB BUS from FX A to AUX (if untouched); removing it restores FX A if it
was auto-switched. In Serum 2 exports, effects before AUX INPUT go on Bus 1 and effects after it on Main.

### Bussing, Blending & Parallel FX Routing

SHRUB has four independent audio stems — SYN (OSC A, OSC B and NOISE after the voice filter),
SUB (the polyphonic sub oscillator), DRUMS (12-voice DrumSynth), and
BASS (the bass monosynth) — and three destinations around the 7-slot FX rack:

- FX A (Chain A): enters the FX rack at Slot 1.

- AUX (Chain B): enters the FX rack at the AUX INPUT slot (or mixes in dry
post-FX if AUX INPUT is not placed or set to OFF).

- DRY (Post-FX): bypasses the entire FX rack — including post-MERGE Master Glue — and sums cleanly
at the main output, phase-aligned to the exact same sample as FX A and AUX.

**How the bipolar BUS blend works (FX A ← DRY → AUX)**

On AUX INPUT Page 1 (and in the Web Editor's AUX INPUT panel), each stem has a single continuous
bipolar knob — SYN BUS , SUB BUS , DRUM BUS , and
BASS BUS — ranging from −100% (FX A) through 0% (DRY) to
+100% (AUX) . Every stem's BUS knob can also be automated by a sequencer lane or MIDI NRPN:

- Full left (FX A): 100% into Slot 1, 0% dry.

- Left half (A 1%–50%): keeps the stem at 100% full dry while smoothly bringing
up a parallel send into FX A (0% → 100%). Past A 50% (A 51%–99%), the dry body
pulls back to 0% while FX A stays at 100%.

- Center (DRY): 100% clean post-FX bypass.

- Right half (AUX 1–50): keeps the stem at 100% full dry while smoothly bringing
up a parallel send into AUX (0% → 100%) — just like a console aux send. Past AUX 50
(AUX 51–99), the dry body pulls back to 0% while AUX stays at 100%.

- Full right (AUX): 100% into AUX INPUT, 0% dry.

Per-drum individual routing (TRK OUT): on the DRUMS page, hold SEL
and turn Knob 3 (TRK OUT) — or click the route pill beside any drum in the Web Editor — to override
any of the 12 drums individually: KIT (follows the kit's DRUM BUS blend), DRY
(always clean post-FX), FX A (always Slot 1), or AUX (always AUX INPUT). That lets
you keep a punchy KICK completely dry while sending snare, clap, hats or ride into reverb, delay or
distortion.

**Routing recipes**

- Bass → Distortion + Delay, Drums → Reverb (with dry Kick & dry Synth):

- FX Rack slots: 1 DISTORTION → 2 DELAY → 3 AUX INPUT
(MODE: SPLIT) → 4 REVERB (set Reverb MIX to 100% for a pure send, or ~35–50% if
sending drums 100% wet).

- Bus knobs: BASS BUS = FX A (the bass drives Distortion and Delay in Slots
1–2); DRUM BUS = AUX 35 (drums keep 100% dry punch while sending 70% into Slot 4's Reverb — or
set DRUM BUS = AUX with Reverb MIX at 35%); SYN BUS = DRY (or A 30%
to share a subtle send into Distortion/Delay); SUB BUS = DRY .

- Per-drum polish: select KICK on DRUMS, hold SEL and set
TRK OUT = DRY so the kick never muddies the reverb while snare, clap, hats and ride bloom in
Slot 4.

- Split-then-Glue Master Bus (Synth → Chorus + Delay ∥ Bass → Distortion → Shared OTT + PUMP):

- FX Rack slots: 1 CHORUS → 2 DELAY → 3 AUX INPUT
(MODE: SPLIT) → 4 DISTORTION → 5 BUS MERGE → 6 COMPRESSOR
(OTT) → 7 PUMP .

- Bus knobs: SYN BUS = FX A (Chorus + Delay), BASS BUS = AUX
(Distortion only). At Slot 5 ( MERGE ), Synth and distorted Bass rejoin and hit OTT
and PUMP together. Set SUB BUS = DRY and DRUM BUS = DRY (or
set only KICK = DRY ) so your kick and sub stay completely untouched by the pump and glue.

- Parallel "New York" Drums & Shared Send Reverb:

- FX Rack slots: 1 COMPRESSOR (OTT) or DISTORTION → 2
AUX INPUT (MODE: SPLIT) → 3 REVERB (MIX 100%) .

- Bus knobs: set DRUM BUS = A 30% (100% clean dry kit blended in parallel with
a crushed OTT/Distortion copy on FX A — zero phase lag), SYN BUS = AUX 40 (100% dry synth plus
a clean send into Reverb), and override CLAP or RIDE to
TRK OUT = AUX for lush, splashy percussion tails.

Distortion

Chorus

Delay

Compressor

## GLO: voicing and global settings {#glo}
Summary: VOICING and GLOBAL settings.

### VOICING

| Page | Knob 1 | Knob 2 | Knob 3 | Knob 4 |
| 1 | MONO | LEGATO | GLIDE portamento time | ALWAYS glide even when detached |
| 2 | RAND CUT | RAND TUN | RAND PAN | RAND VOL |
| 3 | VOICES OFF, 1–8 | STEP | PAN | TUNE |
| 4 | VOICES OFF, 1–8 | STEP | MOD −64 to +64 | |

SHRUB plays up to eight notes at once, each with up to eight unison voices per oscillator, from a pool of 16
voices. A thick unison patch plays fewer notes; one note always plays. The page shows how many fit, as
POLY, 7 NOTES : what the pool and the CPU leave the patch, measured as you play.
MONO keeps the keys you're holding (let go of the top one and it goes back to the one still held).
LEGATO doesn't restart the envelopes on a note played over another, and works in poly too.

Page 2 is per-note random : each new note receives a small random offset to cutoff, tuning, pan,
and volume.

Pages 3 and 4 are Serum 2's voice control : up to 8 steps, advancing by one step on each new note and
wrapping around. Page 3 sets each step's PAN and TUNE ; page 4 sets each step's
MOD value (−64 to +64), which is available in the modulation matrix as the per-voice source
VOICE MOD (at +100% bipolar into A COARSE , B COARSE , or
MAST TUNE , 1 step equals 1 semitone).

SHRUB monitors CPU load as it plays. When the budget is full, it smoothly steals an active voice
(without clicking) to avoid audio dropouts. Demanding patches play with reduced polyphony.

### GLOBAL

GLOBAL is a list, and the page names itself at the top. SELECT moves a page and stops at the ends. ALGORITHM
moves the marked row. Any of the four knobs edits that row. A value you turn fills from the left, its name in the
middle, so you can see how far along it is. A short choice is one bar split into its words, the one that's on
filled. The knob deck stays hidden; the knobs still work. SEL opens the list for IN CH and OUT CH.

| Page | Rows |
| PLAY | TEMPO , LEVEL , CLICK (OFF, ON, REC), ARP+SCALE (PRESET, GLOBAL), SEQ KEEP |
| MIDI IN | CHANNEL (OMNI, 1–16, MPE), BASS CH (OFF, 1–16), DRUM CH (OFF, 1–16), NOTES , CC , PROGRAM , MIDI OCT (−4 to +4) |
| MIDI OUT | CHANNEL (1–16), NOTES (NONE, KEYS, SEQ, KEYS+SEQ), CC , PROGRAM , BT OUT (SYNC, ALL) |
| KEYS | BEND RANGE , OCTs (BOTH, MW BEND, SHIFT ONLY), OCT BEND , OCT MW , KEY LIGHT (OFF, PNO1–5, ALL1–5) |
| PORTS | LOCAL , USB MODE (DEVICE, HOST), USB LEVEL , BLUETOOTH (OFF, ON, LEAD), LINK , SYNC DELAY (−50 to +200 ms) |
| SYSTEM | TUNING (A4, 415–466 Hz), QUALITY (NORMAL, DRAFT), CPU MHZ (360, 320) |
| INIT | INIT PRESET , INIT BASS , INIT DRUMS , INIT ALL |
| INFO | the version and date, the notes sounding, the battery, and the last CC sent while CC OUT is on |

- BASS CH (MIDI IN, default OFF ): optional dedicated MIDI channel ( OFF or 1–16 ) for the BASS monosynth—overlapping notes glide, velocity > 100 triggers its accent, and notes record into a BASS lane when recording.

- DRUM CH (MIDI IN, default 10 ): the MIDI channel that triggers SHRUB's 12 drum
voices with velocity using the General MIDI drum note map (see DRUMS ). Set it to
OFF when you want every MIDI channel (including channel 10 under OMNI) to play the synth
instead.

- REC NOTES : ON (the default) records the keys and MIDI. Choose
NOTES or POLY on each SEQ lane.
OFF records no notes, only knob moves, so you
can play along (or drive the FM-1 from a keyboard or DAW) while you record tweaks.

- REC QUANT : ON (the default) snaps recorded notes to the nearest 1/16.
OFF keeps each note where it was played. The arp still records on its own grid. Drum hits stay on 1/16 steps.

- MIDI OCT moves the notes coming in over MIDI up or down by octaves, handy for layering the
FM-1 under another synth. The FM-1's own keys keep their OCT buttons.

- BLUETOOTH is Bluetooth MIDI, with no cable. ON makes the FM-1 visible as
SHRUB-XXXX (GLOBAL's status shows its name): connect to it from a Mac (Audio MIDI Setup,
Bluetooth), a phone or tablet app, a MOOD, or another SHRUB set to LEAD. It plays the notes it gets on its MIDI
channel and follows their clock, start, stop and song position as it does over USB, and sends what it plays.
LEAD finds another SHRUB (or a MOOD) set to ON, connects to the one it hears best, and sends it
clock, start, stop and song position (with BT OUT on MIDI OUT set to SYNC ), or
also notes, CC and program changes when BT OUT is ALL . Turning Bluetooth on the first time restarts
the FM-1 once (the radio starts only as it starts up); while it's OFF, the radio stays off and costs nothing.
LINK shows VISIBLE, CONNECTED, SEARCHING or LEADS and the other unit's last four characters.
Bluetooth MIDI arrives in bursts, so the FM-1 plays each message a fixed time after its sender sent it (about
19 ms from a Mac), which keeps the notes as evenly spaced as they were played. While linked, GLOBAL's status
shows the link's interval and how many messages came too late for that (LATE 5/3712): a lot means a weak link
(distance, walls, a busy 2.4 GHz band).
GLOBAL's status says which calibration the radio runs on: OWN CAL (the unit's, which M-VAVE's
firmware stored) or GENERIC CAL (a shared one, when the unit's own isn't there; it works, maybe
with a little less range). If a unit on OWN CAL doesn't find the others, turn LINK to the right
(GENERIC CAL AT RESTART) and switch it off and on: the status then says GENERIC SET. Turning LINK left takes the
unit's own again. While nothing is linked, HEARD on that line counts the phones and computers that have
answered the FM-1, and the line beginning RF under it says how the radio started: OK counts
the channels (81 is all of them) it tuned. If nothing can see your FM-1, a photo of those two lines helps us.

- A4 TUNING (SYSTEM) tunes the whole FM-1: A4 at 440 Hz to start, or anywhere from 415 to
466 Hz in 1 Hz steps (442 to play with an orchestra, 432, 415 for baroque pitch). Every note follows it; the
filter's cutoff doesn't.

- QUALITY (SYSTEM) is NORMAL to start. DRAFT plays more notes at once from a poly sound: its
oscillators are read a little more coarsely, which a filtered sound hides. Try it when a big chord drops notes;
a mono sound is the same either way.

- CPU MHZ (SYSTEM) is the FM-1's clock: 360 to start. 320 is for an FM-1 that keeps telling
you its second core misread (CORE 2 FROZE): it plays about a tenth fewer notes, and takes when the FM-1 next
starts. If INFO shows a speed under the version, that is the speed it is really running at, and it isn't the
one set here: turn the FM-1 off and on.

- BEND RANGE , OCT BEND , OCT MW and OCTs (KEYS):
BEND RANGE is stored per preset (default 2 semitones, up to 24). OCT BEND sets the
pitch-bend sweep time when pressing OCT+ while holding a key (15 ms to 2.5 s, or OFF, default 150 ms).
OCT MW sets the mod-wheel sweep time when pressing OCT− while holding a key (15 ms to 8.0 s, or
OFF, default 130 ms); each eases back when released. OCTs selects how the OCT− and OCT+ buttons
behave: BOTH (the default) shifts octaves when no keys are held and sweeps mod wheel / pitch bend
while a key is held; MW BEND always sweeps mod wheel (OCT−) and pitch bend (OCT+) whether or not a
key is held (on pages where OCT−/OCT+ don't have a page action, hold HOME and press
OCT− / OCT+ to shift octaves); SHIFT ONLY always shifts octaves.

- CLICK is the metronome: OFF, ON (while the transport plays) or REC (only while you record; the
default).

- USB MODE (PORTS, always starts on DEVICE): DEVICE connects to a computer or
the web editor; HOST lets you plug in a class-compliant USB MIDI keyboard or controller (with a
powered hub or self-powered controller).

- USB LEVEL : MASTER (USB audio follows the MASTER knob), FIXED
(USB audio at full level, MASTER only turns down the jack and speaker), or SPK OFF (USB audio
follows MASTER and the speaker and jack go quiet, so you don't hear it twice when monitoring from the
computer).

- ARP+SCALE : PRESET (each preset brings its own arp, key, scale and chord) or
GLOBAL (they stay as you set them while you change presets, so an arp or a scale you're playing
keeps going). Changing them then doesn't count as editing the preset. A preset you save keeps what's set
either way.

- SEQ KEEP (PLAY): with ON , loading a preset that has no sequence of its own
leaves the running sequence playing so you can audition sounds under it. With OFF , switching to a
preset without a sequence stops and clears the old one.

- KEY LIGHT (KEYS, default ALL 2 on a fresh install): OFF leaves
idle keys dark; PNO 1–5 softly glows the piano keys; ALL 1–5 glows the buttons
and keys together.

- INIT : four reset actions on the FM-1. INIT PRESET resets the synth sound to
INIT, INIT BASS resets the BASS knobs and clears BASS lanes in the current sequence,
INIT DRUMS resets the kit, drum level and bus, and clears all 8 drum patterns, and
INIT ALL does all three together. Turn any knob right once to arm, and right again within a couple
of seconds to confirm; turn left to cancel.

- SYNC DELAY (PORTS, and in the web editor; 0 to start, −50 to +200 ms, kept on the FM-1): when the FM-1 follows a
MIDI clock (a DAW's, or another unit's over Bluetooth), how much later than the clock it plays. A DAW's own sound reaches you late by its audio buffer, so the FM-1 can
sound early next to it: turn SYNC DELAY up until the two land together (often +10 to +25 ms, +200 at most). Below 0 (down to −50 ms) it plays
ahead of the clock—handy when compensating for Bluetooth MIDI's jitter buffer between two synced FM-1s. The FM-1 locks to the clock's timing between its pulses, so the arp, the sequencer and the
click stay steady even when the clock wobbles.

- IN CH, OUT CH, the MIDI in and out switches, USB LEVEL, KEY LIGHT, BEND RANGE, ARP+SCALE, CLICK, REC NOTES,
MIDI OCT, BLUETOOTH, SYNC DELAY, A4 TUNING, QUALITY, CPU MHZ, and SCALE's OUT OF KEY and KEYS LIT are device
settings and stay unchanged when switching presets.

- TEMPO is kept on the FM-1 too: it is where you left it when you switch on again. A sound
with a sequence still brings its own tempo.

GLOBAL's INFO page shows SHRUB's version and its date, the notes sounding of the most that fit, the battery
( BATTERY nn% ) and its Bluetooth name. Anything else there is something for you to know: the
second core off, a restart by the watchdog, the clock at 320 MHz. The figures behind it (the CPU load, USB, the
radio: what this guide calls GLOBAL's status lines) are the diagnostics : on PORTS turn
LINK one click to the left for them, and again for the status.

Hold GLOBAL for a moment (about a second) for the shrub: the splash's tree, a new one each
time, its leaves lighting up with the sound. Play the keys, or start a sequence, and watch it. While it's up, the
four knobs reshape it as you turn them: knob 1 how many times it branches, knob 2 how tall it grows, knob 3 the lit
leaves' colors (six sets), and knob 4 how far its branches spread, from a tight column to a wild tangle.
Turn SELECT for a new sound and a new shrub. The tree shows RANDOM (left) or
HYBRID (right) for about two seconds after each turn. A random sound stays in tune, plays
polyphonically, sounds as soon as you press a key, and takes its effects from a preset. Play a note and raise the
mod wheel: each random roll assigns it—usually to LFO vibrato, or to bipolar filter cutoff, LFO filter sweep (mod
wheel as aux), or LFO volume tremolo (mod wheel as aux). Once you've rolled a random sound, turning the four shrub
knobs re-rolls it deterministically from the shrub's seed and the four knob values, and turning any knob back
returns to the exact sound you had before.
A hybrid combines six presets: one gives the LFOs and the rest, and OSC A, OSC B, the filter with ENV 2, ENV 1
and the effects each come from another, with the matrix's routings into them. Once you've rolled a hybrid, turning the four shrub knobs also
permutes those same six presets by region— knob 1 steps through oscillator pairs (OSC A & B),
knob 2 swaps the filter and ENV 2, knob 3 swaps ENV 1 and the LFOs/base, and
knob 4 swaps only the FX rack—and turning any knob back returns to the exact combination you had
before. Each rolled sound gets a made-up six-letter name and plays as an edited sound,
so SAVE keeps one you like. Press FX while the shrub is up to enter
Performance Mode (live beat repeats, jumps, pitch effects, and macros). Press any other button
(except PLAY, REC and the octave buttons) or turn PRESETS or ALGORITHM to go back.

The four macros are on HOME now: press HOME on HOME (see MACROS ).

## SEL: scales {#sel-scales}
Summary: Scales and how they constrain notes.

| 1 | KEY -- (off), C to B | SCALE | CHORD OFF, chord, SHIFT | RETRIG OFF, FOLLOW, RETRIG |
| 2 | OUT OF KEY CORRECT, MUTE, THRU | KEYS LIT SCALE PAGE, ALWAYS | ARP+SCALE PRESET, GLOBAL | |

Pick a key and one of Serum 2's 51 scales, and every note snaps into it: the keys, MIDI, the sequencer and the
arp. ALGORITHM turns the scale too, and SELECT goes to page 2. While you're on this page the keys light up the
scale. The scale is saved with the preset.

Page 2 holds device-level scale settings:

- OUT OF KEY : what a note outside the scale does. CORRECT moves it to a note
in the scale (the way it's always worked), MUTE makes it silent, and THRU
plays it as you played it, so the scale is only a guide.

- KEYS LIT : ALWAYS keeps the scale's keys softly lit on every page, with the
notes you play lighting up fully over them. SCALE PAGE lights the scale only here.

- ARP+SCALE : the same setting as on the GLOBAL page. GLOBAL keeps your key,
scale, chord and arp as they are when you change presets.

The scales include Major, Minor, the modes (Dorian, Phrygian, Lydian, Mixolydian, Locrian), harmonic and melodic
minors, pentatonics, blues, Hirajoshi, Iwato, Klezmer, Persian, Bebop, Whole Tone, Hexatonic, and Chromatic.

CHORD turns the keyboard into a chord player in two styles:

- Diatonic mode (ROOT through OCTAVE): the white keys play the scale's steps, with C playing
the key's root, and each plays a chord built from the scale's own notes. The black keys pick the chord, from the
lowest F♯: ROOT (single notes), 3RD, TRIAD, 7TH, 9TH, SUS2, SUS4, 6TH, POWER, OPEN and OCTAVE. Every key glows,
the white keys brighter than the black, and the keys you hold and the active chord's black key light up fully.
With KEY off the chords are in C.

- SHIFT mode (one step past OCTAVE): splits the keyboard into a live left-hand chord modifier
zone on the bottom 7 keys ( F3–B3 ) and a normal chromatic piano on the upper keys
( C4–G5 , bypassing scale snap so borrowed chords work cleanly):

- Black shift keys (triad quality): F♯3 = DIM, G♯3 = MIN,
A♯3 = MAJ. Hold two together for G♯3+A♯3 = SUS4,
F♯3+G♯3 = SUS2, or F♯3+A♯3 = AUG.

- White shift keys (stackable extensions, up to 5 notes): F3 = 6,
G3 = m7, A3 = M7, B3 = 9. Holding any white extension key
without a black triad key defaults to a major triad, giving one-finger 6, dom7, maj7, and add9 chords.

- No shift key held: upper keys play normal single chromatic notes.

- LEDs: the 7 shift keys glow dim at rest and light full-bright while held; upper keys
C4–G5 show dim scale-guide LEDs (when a key is set and KEYS LIT is ALWAYS or on the SCALE page) and light
full-bright on every sounding chord tone.

- RETRIG (Knob 4 on page 1, device setting): controls what happens to already-held chord keys
when you change chord or shift keys (in either diatonic or SHIFT mode): OFF keeps held chords as
triggered; FOLLOW smoothly adds new tones and releases removed ones without dropping shared
notes or resetting the arpeggiator; RETRIG releases the old chord and re-attacks the full new
chord.

The arp, the sequencer and MIDI out get the chord's notes, and CHORD is saved with the preset.

SCALE

Set KEY to -- to turn the scale off.

## ARP: the arpeggiator {#arp}
Summary: The arpeggiator settings.

Serum 2's algorithmic arp. Press ARP to open it and press ARP again to turn it on
or off (its light shows which). Hold some notes and go.

| Page | Knob 1 | Knob 2 | Knob 3 | Knob 4 |
| 1 | RATE | GATE 1–200% | OCTAVES 1–4 | CHANCE |
| 2 | OFFSET | REPEATS | RETRIG | LATCH |
| 3 | SWING 50–75% | | | |

ARP

ALGORITHM: the pattern: UP, DOWN, UP/DOWN, DOWN/UP, UP+DOWN, DOWN+UP, THUMB UP, THUMB UD, PINKY UP,
PINKY UD, CONVERGE, DIVERGE, CON+DIVERGE, PLAYED, CHORD, RANDOM, RAND NO DUP, RAND DRIFT, RAND ONCE.

- RATE runs from a bar down to 1/64, with dotted and triplet values in between.

- GATE over 100% overlaps the notes, which slides them together in LEGATO.

- OCTAVES plays the pattern again an octave higher each time round; the patterns that start
down (DOWN, DOWN/UP, DOWN+UP) start at the top octave and work down.

- CHANCE lets some steps skip. RETRIG restarts the pattern every note, beat, bar or
few bars.

- LATCH keeps the arp going after you let go. (This is where the old HOLD went.)

- SWING pushes every second step later in 0.5% steps: 50.0% is straight, 66.5% is a triplet feel,
75.0% is the maximum. It swings the sequencer's note lanes and drum patterns too (their off-beat 1/16s), and it is
saved with the preset. You can also adjust it on the SEQ page while holding SEQ (knob 1), or on the DRUMS page while
holding SEQ (knob 2 when PATCHAIN is OFF).

## SEQ: the motion sequencer {#seq}
Summary: The motion sequencer: recording, step input, editing.

Eight lanes of motion. Record a knob moving and it plays back on a loop. Record notes and it plays those too.

**Recording**

- Press REC . While the sequence plays, recording starts on the next bar (REC blinks until
then). From stop you get a bar's count-in first: four clicks, the page counting IN 4 to
IN 1 , then recording from bar 1. A note you play a hair early still lands on the bar.

- Turn a knob. Its moves go into a lane, looping with the lane's length. Stop turning for a moment and that
take is done. Of the GLOBAL section, only LEVEL, GLIDE and the macros record; the tables, the voicing's
switches, per-note random and the device's settings don't.

- To record chords, select a note lane or an empty lane and press SEQ + ENV to make it
POLY . Play the keys, use chord mode or send MIDI. Each note stays in that lane with its
own length and velocity. For knob moves alone, turn off REC NOTES in GLOBAL.

- Press REC again (or PLAY to stop) when you're done.

**Step input**

To put notes in one at a time, out of time: stop the transport, hold SEQ and press REC . REC
blinks and the page shows STEP and the cursor.

- Each key puts a note at the cursor, in the lane REC would use, and the cursor moves on a step when you let
go. On a POLY lane, hold keys together to put a chord on one step. The cursor advances
when you release the last key.

- The knobs are CURSOR (turn it forward for a rest, back to go back; a new note on a step
replaces the one there, in POLY only at the same pitch), STEP (1/32 to a bar), GATE (how long each note
is, 10–100% of a step) and TEMPO.

- REC again, PLAY, or leaving the SEQ page ends it. Set the lane's length first: the cursor goes round the
lane's loop.

SEQ

**Editing on the SEQ page**

| Knobs | POINT 1–N, or ALL | VALUE NOTE or VELO on notes | TIME or CHANCE on notes | TEMPO LENGTH on a note lane |

- SELECT picks the lane (1–8). ALGORITHM halves or doubles its length: 1, 2, 4 …
up to 128 bars. Hold SEQ and turn ALGORITHM to move it a 1/16 at a time, which is how you set
anything else (3 bars, 3 bars 5/16, 12/16). Each lane loops at its own length, so a 7/8 phrase over the 4/4 click drifts against it and comes
back round (the click, the count-in and REC's wait for the bar stay in 4/4). Longer repeats what's there; shorter
drops what's past the end.

- Hold SEQ to delete; the top of the screen shows what the OCT buttons clear while you hold it
( OC− PT , OC+ LANE , BOTH ALL ).
OCT− deletes the point (or note) POINT is on, OCT+ clears the lane, and
both together, held for a moment, clear every lane (the screen asks
CLEAR ALL? KEEP HOLDING ; let go and nothing is cleared). The octave doesn't change while SEQ
is held.

- Sequences and drum patterns on the keys. Hold SEQ and press one of the lower 19
keys ( F3–B4 ) to pick synth sequences SEQ 1–19 (keys with sequences light steadily).
The top 8 keys ( C5–G5 , flickering) are the 8 drum patterns, always in the same spot so you can
switch synth and drum patterns together from either screen. Stopped, a pick changes at once. Playing, it waits for
the next bar (turn knob 4, SWITCH , while holding SEQ for BEAT or
1/16 ). Tap the active sequence's own key while holding SEQ to mute or unmute the synth sequence
(the transport keeps running). For one-handed jamming, press SEQ twice quickly : the screen
says SEQ KEYS , SEQ blinks, and the keys pick patterns without holding SEQ. The lit shortcuts
work with one tap too: FX mutes the selected lane or drum track, GLO switches
a synth note lane between synth and BASS, ENV switches it between NOTES and POLY, and
ARP opens or closes SONG. HOME (DRUMS), SEL (TRANSPOSE SEQ)
and EDIT (the bass knobs) open theirs and end the latch, so the keys play there (on DRUMS and on a BASS lane SEL keeps its own
job). While SONG is
open its lane-mute keys take over; closing SONG brings the pattern keys back. Press SEQ twice again or tap either
OCT button to exit the latch without clearing anything. (All 27 synth sequences are accessible in the editor.)

- Copy a sequence: with SEQ held (or the keys latched), hold the key of the sequence you're
on and press the key of an empty one. The copy is now on the page and plays on without a gap; the original
stays on its own key.

- Direct lane mutes (SEQ + FX): select any lane on the SEQ page, hold SEQ and
press FX to mute or unmute it without using a matrix slot. Muted lanes draw grey with an
M at the start, keep running silently in time, and save with the preset.

- Note lane types: hold SEQ and turn knob 2 on a note lane or an empty lane.
SEQ + ENV switches directly between NOTES and POLY. Already on the lanes page? Hold
SEQ for a quarter second to see the shortcuts. The ENV row shows the selected lane’s
mode (MONO for NOTES, or POLY). Release SEQ to return to the roll.

- NOTES (default): a new note takes over from the one sounding. If you play several notes
at the same step, the last one wins.

- POLY (formerly OVERLAP): notes can start together or ring over one another.
Up to eight can play together, subject to the patch’s voice limit. A mono patch still plays one at a time.
Switching back to NOTES plays only the first stored note at each start but keeps the others for POLY.

- BASS: hold SEQ and press GLO to toggle the selected note
lane between BASS and a plain note lane. A BASS lane (shown in orange) plays the
BASS monosynth instead of the main synth (see SUB, NOISE
and BASS ). Overlapping notes slide at the rate set by BASS GLD without retriggering the
filter envelope (overlapping a short note over a held note slides up and slides back down when you let go);
detached notes retrigger the envelope. While you are on the SEQ page with a BASS lane selected, the FM-1's keys
and incoming MIDI notes play and record the BASS voice directly; on any other page (such as HOME), playing keys
records into a synth note lane instead of overwriting the BASS lane. Clearing a POLY or BASS lane with
SEQ + OCT+ keeps its mode so you can record a new take straight into it (clearing all lanes
with SEQ + OCT− + OCT+ resets modes to NOTES). You can sequence BASS CUT ,
BASS RES , BASS ENV , BASS DCY , BASS LVL ,
and BASS GLD in other lanes (for example, a stepped BASS ENV lane for
per-step accents).

- RND BASS: on a BASS lane, hold SEL and turn ALGORITHM
right to roll a musical acid bassline following your current KEY ,
SCALE , and pattern length (with slides, accents, rests, and octave jumps). Turn
ALGORITHM left (or knob 2) to choose a style ( CLASSIC ,
CHICAGO , TECHNO , HYPNOTIC , FUNK ,
MINIMAL ), and turn knob 1 for DENSITY (25–100%). Tapping SEL
without turning still opens the SCALE page. Also available as RND BASS in the Web Editor's
SEQ toolbar.

- SWING: hold SEQ and turn knob 1 (0.5% steps, shared with the ARP and DRUMS). The note lanes'
off-beat 1/16s fall later; keys you play swung while recording land on the grid.

- PARAMS: STAY or RETURN. Hold SEQ and turn knob 3. With STAY , knobs are left
wherever a sequence's lanes put them. With RETURN , each knob a lane moved goes back to where
it was before the sequence started as soon as you switch to another sequence or stop, so a sequence can be
a momentary variation.

- Transpose a sequence from the keys. Hold SEQ and press SEL :
both light, and the screen shows the FM-1's keys under TRANSPOSE SEQ , the middle F marked
< > . Now the keys don't play notes: each one moves the sequence's note lanes up or
down by its distance from the middle F, from 12 semitones down (the lowest key) to 14 up (the highest), and
the middle F puts it back. It takes hold at each lane's next note, so you can play a chord progression under a
running pattern with one finger.

- Live transpose leaves the recorded notes intact. Press SEQ or
SEL to go back to the lanes and the sequence keeps playing transposed; hold SEQ and
press SEL again to resume where you left it.

- Turn ALGORITHM to commit (the screen says ALGO TO COMMIT where the
knobs would be): the notes themselves are moved, and the transpose is back at none. A note pushed past
the top or bottom of MIDI's range stays at the end.

- Switch to another sequence and the one you left is back at its own pitch when you return to it. The
live transpose isn't saved with the preset; commit it if you want to keep it.

- Transpose applies to note lanes only. While SEQ is held the keys still pick sequences.

- From MIDI too: while the TRANSPOSE SEQ screen shows, incoming MIDI notes over USB, TRS, or Bluetooth
transpose the sequence, middle C (note 60) for none, up to 48 semitones either way.

- All 27 sequences and 8 drum patterns share one memory and are saved together in the preset. A user preset slot is
1 KB for the sound plus its sequences and drum patterns. When a preset with sequences needs room to
fit in 1 KB, saving first strips inaudible patch data (settings of FX modules that are off or not in the rack, and
LFOs no active matrix slot uses) and thins dense automation curves as needed. If the sequences still exceed the room
left in the 1 KB preset slot, the FM-1 stores the full sequence bank in a dedicated 1 KB working-sequence slot so
the active sequences remain intact across power cycles, and displays SAVED, NO LANES to indicate
that the preset slot itself stored only the sound. A .shrub file on disk has no 1 KB limit and stores
all 27 sequences and 8 drum patterns in full. If the screen says NO ROOM while editing, clear or
shorten a lane first.

- Lanes are saved with your preset when you save. Loading a preset that has lanes replaces the ones playing;
loading one without lanes leaves yours running when SEQ KEEP (GLOBAL → PLAY) is ON, or clears
them when it is OFF.

- A preset with a lane that isn't 1, 2, 4 … 128 whole bars loads no lanes on SHRUB from before custom lengths:
update the FM-1 before sending it such presets.

- Between points a smooth knob glides; a stepped one (a type, a mode) jumps.

- Switch lanes on and off from the matrix. The matrix has a destination for each lane,
LANE 1 to LANE 8 . With a positive amount the lane plays only while the source
is above half (a macro turned up, the mod wheel pushed, an LFO in its upper half); with a negative amount it's
the other way round, the source above half mutes it. How large the amount is doesn't matter. A muted lane
keeps running silently, so it comes back in time, and is drawn grey on the SEQ page.

- M mutes a note lane in the editor's SEQ tab. It is a matrix slot, FIXED to that lane at
-100 %, so it is saved with the preset; M again empties the slot. Give the slot another source (a macro) and
it is yours: M leaves it alone.

- The wavetable choice (TABLE) can't go in a lane; switching tables takes too long to do on the beat.

The SEQ button's light is on whenever there are lanes or drum patterns in the sound. If something's
moving and you don't know why, look there.

## DRUMS: the 12-voice drum machine {#drums}
Summary: 12 drum voices, X0X and LIVE PADS modes, patterns, kits.

Hold SEQ and press HOME to open the DRUMS page. SHRUB includes a
12-voice synthesized drum machine and 8-pattern X0X step sequencer that run in parallel with the synth and
BASS voice without using any of the 16 synth voices.

### The 12 drum voices

The grid shows all 12 drums from RIDE at the top down to BD 1 at the bottom
(matching the web editor, plug-in, and DAW piano rolls), with the selected row highlighted across the screen. Turn
SELECT clockwise to step up through the 12 drums from BD 1 to RIDE
(matching the black keys left to right). Each drum has four synthesis parameters on Knobs 1–4:

| Drum | Knob 1 | Knob 2 | Knob 3 | Knob 4 | GM MIDI Note(s) |
| RIDE | SIZE | POS | ALLOY | DECAY | 51, 53, 59 |
| OP HAT | TUNE | METAL | TONE | DECAY | 46 (A♯2) |
| FM PERC | PITCH | RATIO | MOD | DECAY | 37, 49, 52, 55, 57 |
| COWBELL | PITCH | RATIO | MOD | DECAY | 56 (G♯3) |
| HI TOM | TUNE | BEND | SHELL | DECAY | 47, 48, 50 |
| CL HAT | TUNE | METAL | TONE | DECAY | 42, 44 |
| LO TOM | TUNE | BEND | SHELL | DECAY | 41, 43, 45 |
| SNARE 2 | TUNE | SNAP | FM/RING | DECAY | 40 (E2) |
| CLAP | SPREAD | TONE | CRISP | DECAY | 39 (D♯2) |
| SNARE 1 | TUNE | SNAP | FM/RING | DECAY | 38 (D2) |
| KICK 2 | TRANS | PITCH | BEND | DECAY | 35 (B1) |
| KICK 1 | TRANS | PITCH | BEND | DECAY | 36 (C2) |

Triggering CL HAT chokes an active OP HAT .

### X0X and LIVE PADS modes

Press SEQ + HOME again while on the DRUMS page to toggle the keyboard between X0X
and LIVE PADS :

- X0X mode (default): the 16 white keys toggle steps 1–16 of the current bar for the selected drum
(lit for active steps, brighter for accented steps, with a running white playhead while the transport plays). The 11
black keys select drums 1–11 silently so you can switch rows while a pattern plays; tap the already-selected black
key again to audition that drum. Populated drums glow dimly between hits, flash bright on every hit, and blink dimly
when muted so you can always see which tracks have steps. Turn SELECT to reach all 12 drums
(including RIDE ).

- LIVE PADS mode: the middle octave ( C4–B4 , keys 7–18) plays the 12 drums live.
While REC is active and the transport is running, playing those keys records hits into the pattern
quantized to the nearest 1/16 step.

### Pattern length and bars

- ALGORITHM sets the pattern length from 1 to 64 steps (up to 4 bars of 1/16
notes; defaults to 16 steps). Extending a 16-step pattern to 32 or 64 steps copies the existing bar into the new
bars as a starting point.

- OCT− and OCT+ step the view and the 16 white keys between bars 1–4 when the pattern is longer
than 16 steps. Four bar indicators at the top-right of the grid show the pattern's bars, which bar is currently
displayed, and which bar is playing. Press OCT− and OCT+ together on the DRUMS page to toggle
BAR FOLLOW (the view follows the playing bar automatically until you manually select a bar).

### SOUND and STEP EDIT knob modes

Tap SEL on the DRUMS page to switch Knobs 1–4 between SOUND (the selected drum's
four synthesis parameters above) and STEP EDIT :

| STEP EDIT | STEP 1–len, ALL | VELO OFF, 1–127 | CHANCE 100%–5%, 1:2–8:8 | NUDGE OFF, −23–+23 |

- STEP selects the step under the cursor (1 to the pattern length), or turn one click past the last
step to ALL .

- VELO sets the selected step's velocity from OFF (0) to 1–127
(100 normal, 101–127 boosted up to accent; turning right from OFF jumps to 100). When STEP is
ALL , turning VELO activates, adjusts, or clears every step in the selected drum's row.

- CHANCE sets the step's trigger probability ( 100% down to 5% in
5% steps) or loop conditional ( 1:2 through 8:8 , firing on pass A of every
B loops of the pattern). When STEP is ALL , turning CHANCE
applies that probability or conditional to every active step in the selected drum's row.

- NUDGE moves the selected hit off the 1/16 grid, from −23 ticks early to
+23 ticks late (a 1/16 is 24 ticks). OFF is on the grid. A negative nudge
sounds the hit before its step. Up to three drums on one step can be nudged.

### Parameter locks, accents, mutes and mix

- Parameter locks (P-Locks): in X0X mode, hold any white step key and turn Knobs
1–4 to lock that drum's synthesis parameters for that step only, or turn SELECT while
holding the step key to set that step's CHANCE / loop conditional. Locked steps are marked on the
grid. While holding the step key, press OCT− to clear its locks. Up to 64 parameter/probability
locks can be stored across the drum bank.

- Accents: hold SEL and press a white step key to toggle an accent (+45% velocity
boost) on that step.

- Track mutes: hold SEQ and press FX to mute or unmute the
selected drum track, or hold SEL and press a black key (drums 1–11). Hold SEL and
press OCT− and OCT+ together to clear all drum mutes.

- Shift a drum's steps: hold SEL and press OCT− or
OCT+ to move the selected drum's whole row one step left or right. Steps that go off one end come
back at the other, with their locks and accents.

- Drum levels, per-drum routing and pattern chain (hold SEL + Knobs 1–4):

| Hold SEL | TRK LVL 0–100% | DRUM LVL 0–100% | TRK OUT KIT, DRY, FX A, AUX | PATCHAIN chain mode |

TRK LVL sets the selected drum's level; DRUM LVL sets the overall drum machine
level; TRK OUT overrides the selected drum's bus individually — KIT (follows
the kit's DRUM BUS blend), DRY (always post-FX), FX A (Slot 1),
or AUX (enters at AUX INPUT ).

### 8 drum patterns, PATCHAIN, factory kits and randomize

- 8 drum patterns (DRUM 1–8): each preset stores up to 8 drum patterns. On the DRUMS page, turn
PRESETS to select patterns 1–8, or hold SEQ and press the top 8 keys
( C5–G5 , lit green). While holding SEQ :

- Press one of the top 8 keys to switch to that pattern (immediately when stopped, or at the next bar/beat/16th
when playing).

- Hold the active pattern's key and press another pattern key to copy the current pattern to
that slot.

- Press the active pattern's own key again to mute or unmute the drum sequencer cleanly.

- Press OCT+ (or OCT− ) to clear the selected drum's row, or hold
OCT− and OCT+ together to clear the current drum pattern. The other seven patterns stay.

- PATCHAIN (hold SEQ + Knobs 1–4 on DRUMS):

| Hold SEQ | PATCHAIN chain mode | CHAIN N / SWING 2–8 patterns or swing | DRUM LVL 0–100% | DRUM BUS FX A ← DRY → AUX |

PATCHAIN automatically chains the first N patterns (set by Knob 2, CHAIN N
2–8, when PATCHAIN is active; when PATCHAIN is OFF , Knob 2 adjusts SWING ):

- OFF: stays on the selected pattern.

- ABCD: advances 1 → 2 → … → N , one bar per pattern.

- AABB: plays each pattern for 2 bars before advancing.

- 4X EACH: plays each pattern for 4 bars before advancing.

- PINGPONG: steps 1 → 2 → … → N and back down.

- ABAC: alternates pattern 1 with patterns 2… N in turn.

- AAAB: plays pattern 1 for 3 bars, then cycles through patterns 2… N on every 4th bar.

- FILL 8: plays pattern 1 for 7 bars, then cycles through patterns 2… N on every 8th bar.

- VERSE 4: plays 3 bars of pattern 1, 1 bar of pattern 2, then 3 bars of pattern 3 and 1 bar of pattern 4.

- VERSE 8: plays 7 bars of pattern 1, 1 bar of pattern 2, then 7 bars of pattern 3 and 1 bar of pattern 4.

- BREAK 8: plays 4 bars of pattern 1, 2 bars of pattern 2, 1 bar of pattern 3, and 1 bar of pattern 4.

- RANDOM: picks a random pattern from 1… N each bar without repeating the same pattern twice in a row.

- 6 factory drum kits: hold SEL (or SEQ ) on the DRUMS page and
turn PRESETS to load one of the 6 kits— CLASSIC , 808 ,
909 , ELECTRO , LO-FI , or TECHNO —into the 12 drum
voices without altering your pattern steps.

- Randomize drum or kit: hold SEL on the DRUMS page and turn
SELECT right to randomize the selected drum's 4 parameters, or turn SELECT left to
randomize all 12 drums within musical ranges for each model. Hold SEL and turn ALGORITHM
to roll a fresh procedural drum beat ( RND BEAT ) matching your current pattern length.

## Performance Mode (SHRUB + FX) {#performance}
Summary: Performance mode: panel buttons and the FX page.

Press GLOBAL and FX together, or hold GLOBAL for one second and then press FX , to turn
the entire panel and 27-key keyboard into a live punch-in performance deck—beat repeats, pattern jumps, pitch bends,
octave shifts, triplet clock, beat-4 tapestop, velocity swells, and instant macros—while keeping the shrub still on
screen for uninterrupted audio.

FM-1 Performance Mode ( SHRUB + FX or GLO + FX ): color-coded keys and panel buttons. Black keys C#4–F#5 repeat ALL tracks together in powers of two from 1 bar down to 1/128 ; hold OCT+ and press F#4–F#5 for momentary pattern jumps ( −1B .. +1B ). While playing, a green 8-bar counter blip glides across the top edge of the screen for the absolute 8-bar position, with a second red blip whenever a pattern jump offsets playback. Active keys and buttons light up; tap FX (or hold FX + key) for Live Mutes , press SEQ + FX for latched TRACKS 1–7 repeats, press OCT− + OCT+ together to latch hands-free, tap OCT+ alone to reset effects, or press GLO to exit.

### Panel buttons in Performance Mode

| Button | Effect | What it does |
| HOME | Beat Pitch Dive | Dives synth pitch smoothly from 0 to −12 semitones across every beat (1/4 note), snapping back to 0 on each downbeat. |
| SAVE | 8-Bar Pitch Down | Ramps synth pitch smoothly from 0 to −24 semitones over 8 bars from the press (the mirror of the A#3 8-bar riser) and returns to 0 on release. |
| ARP | Beat-4 Tapestop | Does nothing on beats 1–3; on beat 4 , smoothly drops synth pitch one octave ( −12 st ) across the first 1/8th, then plays no additional notes or drum hits on the final 1/8th of the bar while beat 4's note tails out into the beat-1 drop. |
| SEL | Beat Vel Swell | Steps every triggered note's velocity down across each beat's four 16ths ( 100% → 75% → 50% → 25% ) across synth, 303 bass, and drums. |
| ENV | Dotted Repeats | Switches any held or latched beat-repeat keys to dotted divisions ( ×3/2 : 1B. down to 1/128.). Pressed on its own, repeats all tracks at dotted 1/8 (72 ticks). |
| LFO | Triplet Repeats | Switches any held or latched beat-repeat keys to triplet divisions ( ×2/3 : 1BT down to 1/128T). Pressed on its own, repeats all tracks at triplet 1/8 (32 ticks). |
| EDIT | Triplet Clock | Turns each beat's four 16ths into a 3-step triplet: step 1 stays on the beat, step 2 plays 33% late (1/3 beat), step 3 plays 66% late (2/3 beat), and step 4 is skipped —keeping every downbeat locked to the master clock. |
| OCT− · OCT+ | Gate · Jump / Reset · Latch | Hold OCT− for a momentary 1/8 stutter gate; hold OCT+ and press F#4–F#5 for momentary pattern jumps ( −1 bar , −1/2 , −1/4 , +1/4 , +1/2 , +1 bar ), or tap OCT+ alone to reset all active effects and jumps immediately; press OCT− + OCT+ together to toggle Performance Latch (latches held keys and panel perf buttons hands-free). |
| FX | Live Mutes | Tap FX to toggle the MUTES layer (blinking FX LED), or hold FX + keys as a momentary Shift: F3–C4 toggle Sequence Lanes 1–8, C#4–G4 is a dark gap, and G#4–G5 toggle Drum Voices 1–12. Full bright = active, dim glow = muted, off = empty. |
| SEQ + FX | Tracks 1–7 Repeats | Press SEQ + FX (in either order) to latch per-lane beat repeats for Sequence Lanes 1–7 (blinking SEQ LED): 4 white-key quads repeat Lanes 1–4 ( 1/4..1/32 ), and the 11 black keys repeat Lanes 5–7 ( 1/4..1/32 , Lane 7 1/4..1/16 ). Present lanes glow dim, active/latched repeats light bright, empty lanes stay dark. Press SEQ or FX again to return to SYN/DRM/BAS . |
| SEQ · PRESETS · GLO | Patterns · Presets · Exit | Hold SEQ + keys to switch sequences ( 1–19 ) or drum patterns ( D1–D8 ); turn PRESETS to change presets without leaving Performance Mode; turn KNOB 1–4 for MACRO 1–4 ; press GLO to exit Performance Mode. |

SMK-37 & DAW MIDI ( PERF CH ): On the 37-key SMK-37 (or over MIDI on PERF CH , default Ch 16 in the plug-in), the outer keys add 5 rhythmic half-gates on C3–E3 (2 bars down to 1/8), momentary full MACRO 1–4 punch-ins on G#5–B5 , Reset on C6 , Latch on C#6 (or sustain pedal), the 7 panel performance buttons on D6–G#6 (MIDI 86–92), per-track Lanes 1–7 beat repeats on A6–B8 (MIDI 93–119), and the 6 pattern jumps on C9–F9 (MIDI 120–125).

## MIDI and USB {#midi-usb}
Summary: MIDI channels, CC, NRPN, program change, clock and USB.

SHRUB listens on USB MIDI and the TRS MIDI IN jack, both the same way, on IN CH
(OMNI, 1–16 or MPE), and triggers its 12 drum voices with velocity on DRUM CH (default channel 10,
or OFF; see DRUMS ). It sends on OUT CH (1–16). A unit saved before the two were split keeps
sending on the channel it was already using. It understands:

- Notes (with velocity), pitch bend (BEND RANGE sets how far), mod wheel, aftertouch (channel or polyphonic: the hardest-pressed key held) and sustain (CC 64). While the SEQ page's TRANSPOSE SEQ screen is open, incoming notes transpose the sequence; while on the SEQ page with a BASS lane selected, incoming notes play the BASS voice (see SEQ ).

- CCs: the factory map below, and you can change it in the editor (right-click a knob, PLAY or REC for MIDI Learn).
CC 8 is PLAY / STOP and CC 9 is REC: a press toggles, a release is ignored.
CC 14 selects the synth sequence ( 0 is SEQ OFF; every 5 steps picks the next
sequence, 5 = SEQ 1 through 95 = SEQ 19). CC 15 selects the drum
pattern ( 0 is DRUMS OFF; every 10 steps picks the next pattern, 10 = 1 through
80 = 8). Changes land on the SWITCH boundary while playing (immediately when stopped), and with
CC OUT on, the FM-1 sends its own picks back out on CC 14 and CC 15. If your controller has a
knob on CC 14 or 15, MIDI Learn it to a parameter: that CC then sets the parameter and stops picking sequences.

- NRPNs: every automatable parameter has its own, 411 of them. That's how a DAW reaches everything.

- Program change: picks the preset slot.

- MIDI clock: start, stop, continue, song position and clock in move SHRUB's transport, so the sequencer's lanes
stay in step with your DAW wherever it starts playing. TEMPO follows the clock too, so synced LFOs, delays, the
arp's notes and the other synced rates run at your DAW's tempo. Press PLAY on the FM-1 to take the lead back.

- CC 120 and 123 (all notes off) as a panic. CC 121 resets the controllers.

MPE (the last IN CH choice) is for controllers that bend each note on its own, like a Linnstrument,
Seaboard or Osmose. Set the controller to MPE's lower zone. Each note's pitch bend bends just that note (±48 semitones,
the MPE default). The filter and effects are shared by all the voices, so CC 74 leaves the cutoff alone in MPE.
Other controller messages follow the newest note.

In MPE, the matrix has two more sources: MPE Z , each note's pressure, and MPE Y , its CC 74 (the
Osmose's push into the key, a Seaboard's slide). Into A WT POS, B WT POS or AMP they move each note on its own;
into anything else they follow the note pressed hardest. A preset with no MPE slots gets three when it loads:
MPE Z to AMP (bipolar, so no pressure is silent and full pressure is a little louder) and MPE Y to both WT POS.
Change their amounts, or route them elsewhere, and save the preset to keep your own. With IN CH not on MPE the
MPE sources aren't offered, and a slot using one shows - and does nothing until MPE is back.

What it sends is on MIDI OUT, all of it on OUT CH. NOTES is KEYS to start (the keys and the
arp), or NONE, SEQ (the sequencer's note lanes, velocity 100) or KEYS+SEQ. MIDI clock, with start and stop, still
goes out while its own transport leads, whichever NOTES is. CC (off to start) also sends the
knobs in Appendix C as you turn them, and a sequencer lane as it plays them, so another
synth can follow. While it is on, INFO shows the last control it sent, and the value. It doesn't send a control
that just came in, and it holds one back when the notes need the room. PROGRAM (off to start)
sends a program change when a preset is loaded here, without echoing incoming program changes. BT OUT
(SYNC to start) chooses whether Bluetooth LEAD sends only clock and transport (SYNC) or also notes, CC and program
changes (ALL). Each stays as you left it
when you switch off. On MIDI IN, NOTES, CC and PROGRAM (each on to start) drop their own; all notes off and reset
still clear stuck notes. USB also carries SHRUB's audio to your computer (see USB LEVEL on PORTS).

FM-1 Big Screen. SHRUB works with Patrick Kellogg's
FM-1 Big Screen , which shows the FM-1's screen large on
your computer over USB and can press its buttons and turn its knobs from there. SHRUB sends the screen only while
the app is asking for it. A preset you've edited still answers PRESETS with EDITED / TURN AGAIN, from the app as
from the panel. MASTER set from the app holds until you turn the FM-1's own knob.

The factory CC map is in Appendix C .

## M-VAVE SMK-37 {#smk37}
Summary: SHRUB on the SMK-37 keyboard.

SHRUB also runs on the M-VAVE SMK-37 Elite (and Pro): the same chip and screen inside a 37-key
keyboard with 16 pads, 8 knobs, 4 faders, pitch and mod wheels, and a sustain pedal.

Install from shrub.audio/editor/installSMK (the FM-1 installer
refuses SMK-37 packages, and vice versa). Factory calibration and the chip key are never touched, and your presets
stay intact across updates. MIDI OUT goes out over both USB MIDI and the TRS MIDI OUT jack (there is no TRS MIDI IN
jack on the SMK-37).

### Controls

- Keys: all 37 keys send real velocity (and pass that velocity to MIDI out). Scale, chord, arp,
octave shift and the sequencer work across the full keyboard.

- Knobs (K1–K8): K1–K4 are KNOB 1–4 , K5 is PRESETS , K6 is
ALGORITHM , K7 is SELECT , and K8 is MASTER . Hold
KNOB BANK and K1–K8 become direct mix/amount controls for Reverb, Delay, Chorus, Distortion,
Phaser, Flanger, Glide and Fat.

- Faders (F1–F4): Bank A controls HOME's four knobs (CUTOFF, RES, A POS, B POS); Bank B controls
MACRO 1–4 (the FADER BANK light stays on in Bank B, and moving a macro shows its
targets on screen). Faders are ignored while a pad is held.

- Page buttons ( < / > ): tap to step through the current screen's
pages (same as SELECT). Hold KNOB BANK with < or > to switch pad
modes.

- Pads (1–16): four modes (persisted across reboots and also selectable under GLOBAL → KEYS → PADS ): KEYS (F3–G♯4), HIGH (E4–G5),
BASS (plays the 303 Bassline independently on F2–G♯3, sounding F1–G♯2 without stealing synth keys, plus optional MIDI out on BASS CH ), and DRUM (pads 1–12 trigger SHRUB's 12 drum voices and GM notes on channel 10, matching LIVE PADS). The hardest held pad sends channel aftertouch. On the DRUMS screen, KNOB BANK + < / > toggles between X0X STEPS (pads 1–16 toggle the bar's 16 steps; hold SCALE + tap to accent) and LIVE PADS . Pad LEDs respond to pad hits and DRUMS views only (they do not mirror keyboard notes), and KEY LIGHT sets idle pad glow.

- Buttons: PARA = EDIT, CHORD = ENV,
NOTE REPEAT = LFO, PATCH = HOME, BT = SAVE,
GLOBE = GLO, plus FX, SCALE, ARP, SEQ, SEQ PLAY, SEQ REC and OCTAVE − / +. Pressing
ARP opens the arp and toggles it on/off right away (hold KNOB BANK + ARP for the
FM-1's two-press behavior). OCTAVE − / + only shift octaves (±3); pitch bend and mod are on the
wheels.

- Wheels and pedal: pitch bend, mod wheel (CC 1), and sustain pedal (CC 64). Use
WHEEL CAL on GLOBAL → KEYS to calibrate your unit's pitch center and travel ends
(let the pitch wheel rest, turn to confirm, sweep both wheels to both ends within six seconds, and let pitch rest
again before it finishes).

### DAW controller mode

Hold < and > together for half a second to switch between SHRUB and
pure MIDI controller mode. While DAW mode is on, the synth and sequencer stop and the panel sends MIDI only (keys on
OUT CH, OCT− and OCT+ still shift them, pads on channel 10 notes 36–51 / 52–67 with pad pressure as aftertouch,
knobs CC 21–28 / 31–38, faders CC 7, 11, 91, 93 / 71, 74, 72, 73,
wheels and pedal). USB MIDI in does not play SHRUB while this mode is on. Hold < and > again to return to SHRUB.
For Ableton Live, the optional Live Remote Script page on the SMK-37 installer offers SMK37-Shrub.zip : unzip it into Live’s Remote Scripts folder and choose Control Surface SMK37-Shrub .

## Appendix A: Button shortcuts and combos {#appendix-a-shortcuts}
Summary: Button shortcuts and combos.

Hold, double-press, and power-on actions.

| Do this | Where | And this happens |
| Press a section button again | any section | Steps to the section's next part (OSC A → OSC B → SUB → FILTER, and so on). |
| Press FX again | FX | Steps through the effects in the rack, in their order. |
| Press HOME again | HOME | Switches the knobs between HOME's own and the macros; HOME keeps the view. |
| Hold HOME (1 second) | anywhere | Makes the preset a favorite, or not. |
| GLOBAL + FX | anywhere | Performance Mode, from any page. Hold GLOBAL for one second for the shrub alone; KNOB 1–4 shape it, and FX then enters Performance Mode. |
| HOME / SAVE / ARP / SEL / ENV / LFO / EDIT | Performance Mode | Beat pitch dive (HOME), 8-bar pitch down (SAVE), beat-4 tapestop (ARP), beat velocity swell (SEL), dotted repeats (ENV), triplet repeats (LFO), triplet clock (EDIT). C#4–F#5 = ALL repeats (1 bar..1/128), FX = Live Mutes (tap or hold), SEQ + FX = latched Tracks 1–7 repeats (SEQ or FX exits), OCT− = 1/8 gate, OCT+ = tap reset / hold + F#4–F#5 jump, OCT−+OCT+ = latch, GLO = exit. |
| Turn SELECT | the shrub | A new shrub and a new sound: left a random one, right a hybrid of six presets. |
| Turn KNOB 1–4 | the shrub (after hybrid) | Permutes the hybrid's six presets by region: K1 oscillators (A & B), K2 filter & ENV 2, K3 ENV 1 & LFOs, K4 FX rack. |
| ALGORITHM | HOME | Jumps to the next or previous category (and FAVORITES). |
| Turn PRESETS twice | an edited sound | The first turn says EDITED / TURN AGAIN. Pause, then turn again to leave it. |
| Press ARP again | ARP | Turns the arp on or off. |
| Press SAVE again | SAVE | Saves. Any other section button leaves without saving. |
| Hold SEQ, press HOME | anywhere | Opens the DRUMS page; on DRUMS, switches the keys between X0X and LIVE PADS. |
| Hold SEQ, press EDIT | anywhere | Opens EDIT on SUB/NOISE page 3: BASS CUT, BASS RES, BASS ENV and BASS DCY (page 4 is BASS LVL, BASS GLD and BASS OUT). |
| Hold SEQ, press GLO | not on DRUMS | Toggles the selected note lane between BASS and a plain note lane (parameter lanes are left alone). |
| Hold SEQ, press FX | SEQ / DRUMS | Mutes or unmutes the selected sequence lane (without using a matrix slot) or the selected drum track. |
| Hold SEQ, press a key | SEQ | Lower 19 keys (F3–B4): synth sequences 1–19 (tap the active key to mute/unmute). Top 8 keys (C5–G5): drum patterns 1–8. |
| Hold SEQ, hold this sequence's key, press an empty key | SEQ | Copies the sequence to that key and moves to the copy. |
| Hold SEQ, turn knob 1 / knob 2 | SEQ | SWING (50.0–75.0% in 0.5% steps) / Lane type: NOTES, POLY or BASS. |
| Hold SEQ, press ENV | SEQ | Toggle NOTES / POLY on the selected synth note lane or an empty lane. |
| Hold SEQ, turn knob 3 / knob 4 | SEQ | PARAMS (STAY or RETURN on leaving a sequence) / SWITCH (BAR, BEAT, 1/16). |
| Hold SEQ, press SEL | SEQ | TRANSPOSE SEQ: the keys (and MIDI notes) transpose the sequence's note lanes, the middle F for none. SEQ or SEL goes back, the transpose still on. |
| Turn ALGORITHM | TRANSPOSE SEQ | Commits: the transpose is written into the notes. |
| SEQ twice quickly | SEQ | The keys pick sequences until you press SEQ twice again or an OCT button. |
| Hold SEQ, press OCT− / OCT+ | SEQ | OCT− deletes the point POINT shows, OCT+ clears the lane (keeping POLY/BASS mode), both held clear all. |
| ALGORITHM | SEQ | Halves or doubles the lane's length (hold SEQ and turn ALGORITHM for 1/16 steps). |
| Press SEL | DRUMS | Switches Knobs 1–4 between SOUND (drum parameters) and STEP EDIT (STEP/ALL, VELO, CHANCE, NUDGE). |
| Hold white step key, turn K1–K4 / SELECT | DRUMS (X0X) | Locks drum parameters (K1–K4) or step probability/conditional (SELECT) on that step; OCT− clears the step's locks. |
| Hold SEL, press white / black key | DRUMS (X0X) | White key toggles step accent; black key mutes/unmutes that drum track (SEL + OCT− + OCT+ clears all mutes). |
| Hold SEL, press OCT− / OCT+ | DRUMS | Moves the selected drum's steps one to the left or right, around the pattern's length. |
| Hold SEL, turn PRESETS / SELECT / ALGORITHM | DRUMS | PRESETS loads one of the 6 factory drum kits; SELECT right randomizes the current drum, left randomizes the kit; ALGORITHM generates a random musical beat (RND BEAT). |
| Hold SEL, turn ALGORITHM / K1 / K2 | SEQ (BASS lane) | ALGORITHM right rolls a random acid bassline (RND BASS) in the current KEY, SCALE, and length; ALGORITHM left (or K2) picks the style; K1 sets density (25–100%). Tap SEL to open SCALE. |
| Hold SEQ, press top 8 keys (C5–G5) | DRUMS | Selects drum pattern 1–8, copies when holding the current pattern key, or mutes/unmutes drums when pressing the current key. |
| Hold LFO, press OCT+ / OCT− | LFO 1–4 | Adds a point to the drawn shape after the one POINT shows, or deletes that point (the ends stay). Shows the DRAW page. |
| DEST on an LFO page | LFO 1–4 | Routes the LFO in the matrix, grabbing a free slot if it needs one. |
| REC | anywhere | Starts recording on the next bar; from stop, after a bar's count-in. |
| Any key, button or knob | the splash | Skips the splash. |
| OCT− and OCT+ together | anywhere | Latch on or off (sends sustain, CC 64, on the keys' channel). |
| Hold OCT− and OCT+ while turning on | power-on | USB recovery mode (keep holding a second). |
| Hold GLO while turning on | power-on | Turns SHRUB's second processor core off (or back on) for troubleshooting. |
| Hold HOME while turning on | power-on | Child lock on, or off again: while it's on only the keys, OCT−, OCT+, PRESETS and the volume work, and it stays on when you turn the FM-1 off. Set the volume first: where it is as the lock goes on becomes the loudest it goes. Save an edited sound first: PRESETS leaves it at the first turn. |
| Hold KNOB BANK, turn K1–K8 | anywhere (SMK-37) | Direct mix/amount controls for Reverb, Delay, Chorus, Distortion, Phaser, Flanger, Glide and Fat. |
| Hold KNOB BANK, press | anywhere (SMK-37) | Switches pad mode: KEYS, HIGH, BASS (303), or DRUM (persisted; also in GLOBAL → KEYS). On the DRUMS screen, toggles X0X STEPS ↔ LIVE PADS directly. |
| Hold KNOB BANK, press ARP | anywhere (SMK-37) | Opens the ARP page without toggling the arpeggiator on or off. |
| Press FADER BANK | anywhere (SMK-37) | Toggles F1–F4 between Bank A (HOME knobs) and Bank B (MACRO 1–4; FADER BANK LED lights in Bank B). |
| Hold , turn the algorithm knob | HOME, PRESET CTL = | Jumps to the first preset of the next or previous category. Letting the button go does not also step a preset. FADER BANK + does the same jump. |
| Hold Pad 1–16, turn K1–K4 / K7 | DRUMS (SMK-37) | Locks drum parameters (K1–K4) or step probability/conditional (K7) on that step; OCTAVE − clears locks. |
| Hold SCALE, tap Pad 1–16 | DRUMS (SMK-37) | Toggles step accent on that step. |
| Hold together (0.5 s) | anywhere (SMK-37) | Toggles DAW MIDI controller mode on or off (in DAW mode, KNOB BANK / FADER BANK / both switch knob, fader, and pad banks). |

## Appendix B: Recovery and troubleshooting {#appendix-b-recovery}
Summary: Recovery mode, safeguards, common issues.

### USB recovery mode

If the FM-1 won't start properly, it can always be rescued. Connect the USB cable, then hold OCT− and
OCT+ while you turn it on. It says KEEP HOLDING OCT- AND OCT+ FOR USB RECOVERY ; keep
holding until it says USB RECOVERY . Now the FM-1's own recovery mode is waiting for the recovery
tools (or run the installer again).

### Built-in safeguards

- Repeated startup failures: if SHRUB fails shortly after power-on, it steps through three
recovery levels. The first time it skips user presets; the second it does a SAFE START without
reading saved data; the third it enters USB recovery automatically.

- A hang: a watchdog restarts SHRUB after about 8 seconds. The GLOBAL INFO page then shows
WATCHDOG RESET , which is useful to include in a bug report.

- A red screen with a pattern on it is a crash report. It restarts automatically after about 10
seconds. If you can, take a photo and send it to us.

### Common issues

- BAT LOW in the title bar means the battery is under 30%. It goes away above 33%. The GLOBAL page
shows the percentage.

- Notes stuck? Send all notes off (CC 120 or 123), or use the editor's panic button.

- No sound? Check MASTER, the preset's LEVEL on the GLOBAL page, and USB LEVEL (SPK OFF silences the
speaker on purpose).

- Presets jump unexpectedly when a DAW loops or an external sequencer changes patterns? With
PROGRAM (PROG IN) set to ON on GLOBAL > MIDI IN and
IN CH on its default OMNI , any incoming MIDI Program Change on any channel
loads a preset. In Cubase , if a MIDI track has a Program number set in the Track Inspector (or a
Program Change event earlier on the timeline or inside an imported .mid clip), Cubase's
Chase Events ( Preferences > MIDI > Chase Events > Program Change , enabled by
default) re-sends that Program Change every time the transport cycles back to the left locator. On an
Elektron Digitakt , when Settings > MIDI Config > Sync > PROG CH SEND is enabled
(or any MIDI track has a PROG value active on its SRC page), Digitakt sends a Program Change whenever
a pattern starts, loops or switches. Turn PROGRAM (PROG IN) to OFF on
GLOBAL > MIDI IN (or set IN CH to a dedicated channel) if you don't want
external loop or pattern changes switching SHRUB presets.

- The editor says the firmware and editor don't match? One of them is newer. Update the firmware
from the installer page, or reload the editor.

### Why iOS devices can stop seeing SHRUB over Bluetooth

First check GLOBAL (page 4) on the FM-1 and read the BLUETOOTH and
LINK fields:

- Another device already holds the connection (LINK says CONNECTED or LINKED instead of VISIBLE):
SHRUB supports one Bluetooth LE connection at a time and stops advertising as soon as anything connects. A Mac,
another iPhone or iPad nearby, or a second FM-1 set to LEAD can auto-reconnect silently in the
background. Turn Bluetooth off on other devices (or power-cycle the FM-1) and check that LINK
reads VISIBLE .

- Stale pairing bond (common when switching between several devices): SHRUB stores only one
pairing bond in flash. Pairing a Mac, Windows PC or another iOS device overwrites the previous bond, which can
leave previously paired iPhones and iPads unable to reconnect. On each iOS device, open Settings >
Bluetooth , tap the (i) icon beside any SHRUB-XXXX entry, choose
Forget This Device , then toggle Bluetooth off and back on.

- Wrong Bluetooth mode: only BLUETOOTH = ON advertises as
SHRUB-XXXX . OFF disables the radio, and LEAD scans for other
SHRUBs instead of advertising.

- Pairing in the wrong place or missing Bluetooth permission: iOS does not list Bluetooth MIDI
devices for initial pairing in Settings > Bluetooth . Connect from a Bluetooth MIDI picker inside a
music app (Shrub's Bluetooth button, AUM, GarageBand, MIDI Wrench, etc.). Also check
Settings > Privacy & Security > Bluetooth on iOS to make sure the app still has Bluetooth
permission (an iOS update or reinstall can clear it).

- LINK says VISIBLE, yet no iOS device sees it in any Bluetooth MIDI picker: check the Bluetooth
status lines on GLOBAL ( BT SHRUB-XXXX … HEARD … and
RF … OK … IRQ … ). Turning LINK right switches to GENERIC SET
(takes effect after a restart) if the unit's RF calibration was corrupted. If IRQ does not climb or
OK is below 81 , take a photo of the GLOBAL screen for a bug report.

## Appendix C: The factory MIDI CC map {#appendix-c-cc-map}
Summary: The factory MIDI CC map (MIDI implementation chart).

Out of the box, these CCs turn these knobs. Change it in the editor (MIDI Learn, or File > Load MIDI Map) and the
FM-1 remembers your map.

| CC | Knob |
| 5 | GLIDE |
| 7 | LEVEL (the preset's) |
| 8 | PLAY / STOP (a press toggles) |
| 9 | REC (a press toggles) |
| 12 / 13 | BASS LVL / BASS GLD |
| 14 | SEQ select (0 = OFF, 5–95 = SEQ 1–19) |
| 15 | DRUM pattern (0 = OFF, 10–80 = DRUM 1–8) |
| 16–19 | MACRO 1–4 |
| 20 / 21 | WT POS, OSC A / B |
| 22 / 23 | warp AMOUNT, A / B |
| 24 / 25 | LEVEL, A / B |
| 26 | SUB level |
| 27 | NOISE level |
| 28 / 29 | DETUNE, A / B |
| 30 | BLEND, A |
| 31 | filter MIX |
| 70 | filter DRIVE |
| 71 | RES |
| 72 | ENV 1 RELEASE |
| 73 | ENV 1 ATTACK |
| 74 | CUTOFF |
| 75 | ENV 1 DECAY |
| 76 / 77 | LFO 1 / LFO 2 RATE |
| 78 | ENV 1 SUSTAIN |
| 79 | FAT |
| 80 | ENV 2 to cutoff |

| CC | Knob |
| 81 / 82 | ENV 2 ATTACK / DECAY |
| 83 / 85 | ENV 2 SUSTAIN / RELEASE |
| 86 / 87 | LFO 3 / LFO 4 RATE |
| 89 | BASS WAVE (SAW / SQUARE) |
| 90 | HYPER MIX |
| 91 | REVERB MIX |
| 92 | DISTORTION MIX |
| 93 | CHORUS MIX |
| 94 | DELAY MIX |
| 95 | PHASER MIX |
| 102 | FLANGER MIX |
| 103 | COMPRESSOR MIX |
| 104 | DISTORTION DRIVE |
| 105 | DELAY FEEDBACK |
| 106 / 107 | REVERB SIZE / DECAY |
| 108 / 109 | FX FILTER CUTOFF / RES |
| 110 | FX FILTER MIX |
| 111 / 112 | EQ GAIN 1 / GAIN 2 |
| 113 / 114 | ARP RATE / GATE |
| 115 / 116 | BASS CUT / BASS RES |
| 117 / 118 | BASS ENV / BASS DCY |
| 119 | BASS ACC (accent depth) |
| 120, 123 | all notes off |
| 121 | reset controllers |
| 64 | sustain |

Part 2

## The editor {#editor}
Summary: The browser editor: header, File menu, tabs, connecting to the FM-1.

How SHRUB works as a synth, what's different from Serum, and how to get sounds, wavetables and banks in and out.

Every SHRUB parameter on one screen, laid out like Serum 1. It plays SHRUB in your browser and edits
your FM-1 live over USB.

Open shrub.audio/editor : in Chrome or Edge if you want to connect an FM-1
(they have Web MIDI), in any modern browser to just play.

The OSC tab

### The header

- The tabs: OSC, FX, MATRIX, GLOBAL, SEQ, DRUMS and LIBRARY.

- The preset's name (click it for the list of all presets), with ◀ and ▶ for the previous and next preset.

- File: preset, import/export, wavetable, and MIDI map actions (next page).

- ⚠ Panic: all notes off, here and on the FM-1.

- Browser sound: plays SHRUB in your browser. It turns off automatically when an FM-1 is
connected, so you hear the hardware directly.

- MIDI in: pick the MIDI keyboard or controller on your computer that plays SHRUB (or all of them).
It plays the browser's sound just as the FM-1 plays MIDI: on IN CH, with velocity, the sustain pedal,
the mod wheel, bend, aftertouch, MPE and the CC map. With an FM-1 connected it goes on to the FM-1. The editor
remembers your pick. The browser asks once whether the page may use MIDI, and plays only after you've clicked
somewhere on the page.

- MIDI out: pick a MIDI output on your computer, and other gear plays along. While an FM-1 is
connected, what it sends over USB goes on to that output, on OUT CH: the keys and the arp when NOTES is KEYS or
KEYS+SEQ, the sequencer's notes when it is SEQ or KEYS+SEQ, latch (the sustain pedal), its clock with start and
stop while it leads, a program change when PROGRAM is on, and, with CC on, the Appendix C knobs. The notes you play on this page's keyboard go there too, with or
without an FM-1. What comes in on MIDI in is not passed on. The editor remembers your pick.

- Feedback: opens an email pre-filled with the version, preset, and browser details.

- Connect FM-1: connect over USB (more in Connecting to your FM-1 ).

### The File menu

File

| Undo / Redo | ⌘/Ctrl-Z and ⌘/Ctrl-Shift-Z, 100 steps, the sound and its lanes together. |
| Init Preset / Bass / Drums / All | Reset the synth sound (Serum's init saw), the BASS voice and BASS lanes, the drum kit and patterns, or all three together. |
| TTS Preset… | Type English text to synthesize a talking preset using FORMANT I , 4 synchronized LFOs, and Macros 1–4. |
| Open Patch | A .shrub patch, or Serum 1, Synth1, Vital, Virus A/B/C or DX7/TX81Z presets. Pick several and ◀ ▶ step through them. |
| Open Serum 1 Folder as a Bank | Every .fxp in a folder, to step through. |
| Browse Serum 1 Factory Presets | Serum 1's factory presets, ready to play (no Serum needed). |
| Save to FM-1 User Presets | Into a slot on the FM-1 (when it's connected). |
| Save Patch to Disk | The sound as a .shrub file, lanes and all. |
| Export to Serum2 | The sound as a Serum 2 .SerumPreset . |
| Share This Preset | Makes a link to the sound. Whoever opens it gets the sound in the editor, with its lanes, drums, and any custom wavetables it uses. On iPhone and iPad, the same link can open Shrub Editor with the preset loaded when the app is installed. Links aren't permanent: one should work for months. |
| Render a Note to Audio | Play a note and get it as a WAV file (24-bit stereo): from the note until the sound has died away after you let go, 10 seconds after at most. Made on your computer, nothing is sent anywhere. |
| User Wavetables | Import WAVs and send them to the FM-1. |
| MIDI Map | Load, save or reset which CC turns which knob. |
| Update FM-1 Firmware | Opens the installer. |
| About SHRUB | The splash, the credits, and System Info… (browser, device and audio details as text to copy into a bug report). |

### The tabs

- OSC: the sound. SUB and NOISE, OSC A and OSC B, the FILTER, MASTER and VOICING across the top;
the macros, ENV 1–3, LFO 1–4 and CHAOS below.

- FX: the effects rack.

- MATRIX: all 16 modulation slots.

- GLOBAL: voice control, per-note random, the BASS voice panel, tempo and level,
MIDI in and MIDI out, the FM-1's settings, the ARP and the SCALE.

- SEQ: the motion sequencer's lanes, drawn and edited by hand (in the browser).

- DRUMS: the 12-voice drum machine and 8-pattern X0X step sequencer.

- LIBRARY: your FM-1's 128 slots, banks, and Serum 1's factory presets to drag in.

Along the bottom: a keyboard to play (your computer keys play it too, with Z and X for octaves) and the performance
sources, NOTE, VELO, RAND, WHEEL, AT and BEND, ready to drag onto knobs.

## Connecting to your FM-1 {#editor-connect}
Summary: How the browser editor connects to the FM-1.

- Plug the FM-1 in with USB. It has to be running SHRUB.

- In Chrome or Edge, press Connect FM-1 and allow MIDI when the browser asks.

- The editor finds the FM-1, says hello, and pulls in the sound it's playing, its lanes, its presets and its MIDI
map.

From then on it all goes both ways. Turn a knob in the editor and the FM-1 follows; turn one on the FM-1 and the
editor follows. Change presets on either. Browser sound turns off so you're hearing the FM-1 itself, and the editor's
keyboard plays it over USB.

### The FM-1's screen in the editor

While the FM-1 is connected, its screen shows in the editor's corner, drawn by SHRUB's own drawing code so it looks
just as it does on the FM-1. Click it to see it 2, 3 or 4 times as large. Drag its bar to move it, and use – to fold
it away.

The corners button on its bar is full screen : the display alone, as large as your window or your
phone takes it, and the phone stays awake while it shows. Turn a phone on its side and the knobs move beside the
picture, so everything gets larger still. Tap the display (or press Esc) to come back.

Under the screen is what a screen reader hears: the page as you go to it, and each knob's value as you turn it.
Press Voice and your browser reads it out. If you use a screen reader on your computer,
it reads the same text. SHRUB also works with the FM-1 Screen
Reader page.

Only one program at a time can talk to the FM-1 on Windows. Close the other editor tabs and your DAW's
hold on the FM-1's MIDI port if it won't connect. If the editor says the firmware doesn't match, update one or the
other so they're the same version.

## How SHRUB makes sound {#how-it-sounds}
Summary: Oscillators, wavetables, the filter, envelopes, LFOs, matrix, FX and voices.

The signal path from oscillators to output:

Two wavetable oscillators (A and B), a sub and noise go into
the filter , then ENV 1 shapes each note's volume, then everything goes through the
effects rack and out. LFOs, envelopes, chaos, macros and your hands move the knobs along the way,
through the matrix .

### Oscillators and wavetables

A wavetable is a stack of single-cycle waves (frames). WT POS slides through them, crossfading from one
to the next, which is why moving it sounds like a sweep. Turn SNAP on and it plays one whole frame at
a time, as Serum does: velocity or an LFO on WT POS then picks waves instead of blending them. Imported Serum 1 presets
turn it on for tables Serum plays without interpolation. The OSC tab draws each table in 3D with the playing frame
lit up. Then warp bends the wave on the fly (sync, bend, PWM, FM from the other oscillator or the sub,
and so on, all Serum's), and unison stacks up to 8 detuned copies, spread by WIDTH and BLEND.

The ADDITIVE table builds a wavetable from 24 harmonics you set by hand, and the RULE tables (RULE 30, RULE 90 and
friends) grow frames from cellular automata. Both are tiny, so they save with the preset. SHRUBBY is The Shrub's
own picture read as sound: the lower half of a tall shrub, scanned row by row. It's drawn when you pick it, so
there's a brief silence first.

### The one filter

SHRUB has one filter, shared by all notes. Sharing one paraphonic filter leaves CPU headroom for
polyphony and effects: voices are mixed together before filtering.

- Single notes behave like Serum. ENV 1 sits after the filter, so filter resonance follows the
note's amplitude envelope.

- Chords share one filter, one cutoff, and one ENV 2 sweep. KEY TRK follows the newest note, and
resonance responds to the combined signal.

- When the last note ends the filter is reset, so nothing rings on into the next note.

- The A / B / N / S switches pick what goes through the filter. Anything switched off skips it and
joins after, still with ENV 1. Keep the sub out of a resonant filter and your low end stays solid.

Sharing the filter allows SHRUB to run Serum 2's heavier filter models: the ladders, MG DIRTY,
FRENCH LP, ALLPASSES, combs, and phasers.

### Envelopes, LFOs and chaos

ENV 1 is each note's volume envelope. ENV 2 and ENV 3 are shared:
a new note restarts them from their current level and they release when the last key is up. The four LFOs
and the two chaos sources are shared too, similar to global LFOs in Serum.

LFOs in the editor are drawn like Serum's:

- Drag the points. Hold Alt to snap them to the grid.

- Double-click the line to add a point, or a point to take it away. Add a fifth point and it
becomes a free-drawn shape, up to 17 points.

- Drag the small handle in the middle of a segment to curve it (double-click it to straighten it). For a segment
too small for a handle, Alt-drag it.

- Shift-drag paints flat steps, one grid column at a time (Serum's pencil).

- The pencil button beside DEPTH opens a big version of the LFO to draw on.

- Shape ▾ in the top-right corner of the graph picks standard shapes (Init Triangle, Sine, Saw Down, Saw Up, Square, Exp Down) or Random S&H / Random Smooth , and lets you Copy / Paste Shape across LFOs or presets and Load / Save Shape… as reusable .shrublfo files. Picking a shape or clicking the graph leaves Random mode so the curve is editable again.

The same shapes can be drawn on the FM-1 itself, on each LFO's DRAW page (see LFO ). A shape
drawn in one place shows and edits in the other.

### The matrix and modulation

Sixteen slots. To assign modulation, drag a source onto a knob . Grab an ENV, LFO, CHAOS or macro tab (or
NOTE, VELO, RAND, WHEEL, AT or BEND along the bottom) and drop it on any knob that lights up. It takes the next free
slot at +25%. A modulated knob shows a blue ring for its range.

- Alt-drag a modulated knob to change how much the selected source moves it.

- Shift-drag an amount in the matrix for fine steps: tenths of a percent, or eighths of a
semitone when the slot goes to MAST TUNE (its amount reads in st).

- Click a source to see everything it modulates.

- The MATRIX tab has the full rows: source, amount, destination, bipolar, curve, aux source, invert, aux curve.

The macros (MACRO 1–4) are knobs that only exist to modulate. Drag one onto a few knobs and it moves
them all. Its label shows what it's routed to.

### Effects

Seven slots, Serum 1's modules: Hyper/Dimension, Distortion, Flanger, Phaser, Chorus, Delay, Compressor (OTT or
single band), Reverb (Plate, Hall), EQ, FX Filter, Pump and AUX Input. Move a module up or down the rack with ▲ and ▼,
or load a starting point from the rack presets (sorted by effect). The effects use Serum's DSP algorithms.

The FX tab

### Voices, voice control and random

Up to eight notes, each with up to 8 unison voices per oscillator, from a pool of 16. Mono, legato and glide work like
Serum's. On the FM-1, Serum 2's voice control (each new note steps to its own pan, tune and MOD) is
VOICING's third and fourth pages, the steps drawn as bars. The editor's GLOBAL tab has it too, with
per-note random (a little random cutoff, tune, pan and volume per note).

The GLOBAL tab

### Arp, scale, lanes and drums

The arp (19 patterns, Serum 2's) and the scale (51 scales) are on the GLOBAL tab. The
SEQ tab shows the eight lanes the FM-1 records: draw automation and notes, set each lane's length,
and export a note lane as a MIDI file (EXPORT MIDI on its head). The length menu has the whole powers of two,
− 1/16 and + 1/16 , and OTHER LENGTH… to type one
( 7 for 7 bars, 12/16 , 3 5/16 ). Below those, STRETCH TO DOUBLE
plays what the lane has at half the speed, over twice the length (half-time), and SQUEEZE TO HALF at
twice the speed, in half the length (double-time). Choose POLY on the
lane's head or press Shift+N to switch between NOTES and POLY. In POLY, draw or record chords
on a single lane. Each note has its own length, velocity and chance.
BASS routes the note lane to the BASS monosynth (whose CUTOFF ,
RESO , ENV MOD , GLIDE , DECAY ,
LEVEL , and BASS OUT controls are on the GLOBAL tab and under BASS
in the lane parameter menu).
SWING (50.0–75.0% in 0.5% steps) is with the arp on the GLOBAL tab. Press Space on
any tab to start or stop the transport.

EXPORT SEQ and IMPORT SEQ , at the right of the SEQ tab's top row, save all the
lanes as one MIDI file and read one back, so a sequence can go into another preset or into a DAW. Each lane is a
track: a note lane's notes, and for a parameter's lane the CC it has in the factory MIDI map, or its NRPN when it
has none. IMPORT SEQ replaces the lanes you have (Undo brings them back) and takes the file's tempo. It reads a
DAW's MIDI files too: notes become a note lane, and each CC or NRPN that belongs to a parameter becomes its lane.
A curve comes back as close as MIDI allows, which is 127 steps for a CC. A track with chords comes in as one
POLY lane on current firmware. A track that ends on a bar line comes in at exactly that many bars (a 3-bar clip loops at 3); one that ends
with its last note is rounded up to 1, 2, 4 … bars.

All 27 sequences are in the editor, as on the FM-1. While the SEQ tab is open, the keys at the
bottom are the sequences (dark, SEQ 1 on the lowest F to SEQ 27 ): a dot above a key
means it has lanes, and the lit key is the one playing. Click a key to play that sequence and see it; while playing it
waits for the next bar (or BEAT or 1/16, the SWITCH setting) and pulses until then.
Alt-click an empty key, or hold the lit key and click an empty one, to copy the sequence there;
right-click a key for PLAY, SHOW HERE, COPY and CLEAR. Above the lanes, the CLIPS
strip has a picture of each sequence that has lanes (two rows when there are more than 12; click CLIPS to fold it).
Click a picture to see and edit that sequence without changing what plays, or its ▶ to play it.
PARAMS is STAY or RETURN, as on the FM-1, and the strip says how many points are free: the 27
sequences share the FM-1's room, so the editor never holds more than the FM-1 can. Connected, the editor reads all 27
from the FM-1 and sends each edit to its sequence; one sequence can be at most 1024 bytes on its way over (an FM-1
with an older SHRUB says to update it). Undo takes back a copy or a clear, and a
.shrub file or a LIBRARY slot keeps all 27.

On a phone or tablet, tap the roll to add a note (or double-tap an empty lane or
row to start a note lane), drag a note to move it and its right end to
lengthen it; drag the empty roll to scroll, pinch to zoom. SELECT, DUPLICATE, DELETE and UNDO are on
the lane's head, and the strip under the roll shows the whole loop and which part is on screen. Notes from other
lanes show dim in the roll (tap one to go to its lane). To record chords, select a POLY lane
and leave REC NOTES on.

The SEQ tab

The DRUMS tab shows all 12 drum voices and the 16-step grid for the selected bar (bars 1–4):

- Click or click-and-drag across a drum row's steps to turn steps on or off across that row in one
motion (matching the first step clicked). Shift-click or Shift-drag across a row toggles step
accents.

- Alt-click or right-click a step to open the STEP P-LOCK & CHANCE strip
below the grid, where you can lock any of that drum's 4 synthesis parameters or set step probability (100%–5%) and
loop conditionals (1:2–8:8) for that step. Locked steps display a dot indicator.

- SHIFT ◀ ▶ , or the Left and Right arrow keys once you've clicked a
step or a drum's name, move the selected drum's steps one to the left or right, around the pattern's length. With
Shift , all twelve drums move.

- Click a step, then press 1 to 9 to repeat it every 1 to 9 steps along its row, with its P-locks,
velocity, chance and accent. It stops at the next hit already there. Press another number to try a different
spacing.

- Click a drum's name to select it and play it. While REC is on, it's also recorded into the
pattern, on the nearest step. Toggle its M button to mute the track, or drag
its level slider. The selected drum's 4 synthesis knobs, per-drum RAND DRUM button, and track level
appear in the bottom strip alongside the 6 factory KIT presets, RAND KIT ,
DRUM LEVEL , and DRUM OUT ( MAIN post-FX, or AUX
into AUX INPUT ).

- The top bar selects patterns 1–8 (click the active pattern again to mute/unmute all drums, or
Alt-click another pattern button to copy the current pattern there), sets pattern
LENGTH (1–64 steps), selects the displayed BAR (1–4), configures
PATCHAIN and its pattern count (2–8), opens the BEATS menu to drop ready-made
drum grooves straight into the current pattern, imports drum loops from audio ( AUDIO LOOP ) or
MIDI ( IMPORT MIDI ), and opens EXPORT DRUMS ▾ to export the kit and pattern as a
GM MIDI file (or MIDI to clipboard) or as a Sonic Charge Microtonic preset ( .mtpreset
file or clipboard). You can also drag and drop .mid , .mtpreset , or audio drum loops onto
the grid. When an FM-1 is connected over USB, all drum edits sync both ways in real time.

The DRUMS tab

## SHRUB vs Serum {#shrub-vs-serum}
Summary: What SHRUB shares with Serum and what it does not include.

SHRUB brings Serum's core synthesis engine to the FM-1 hardware, with adjustments for the embedded
processor.

### The same

- The wavetable oscillators, WT POS, the warp modes, unison detune and spread, PAN, PHASE and RAND.

- Serum's filter types (all of Serum 1's and many of Serum 2's), with Serum's cutoff, resonance and drive.

- The envelopes with Serum's curves, LFO shapes and modes, chaos, the matrix with aux and curves, the macros.

- Serum 1's effects, with Serum's algorithms.

- Serum 2's arp patterns, scales and voice control.

### Different

- One shared filter across all notes (paraphonic; see The one filter ).

- Shared modulation: ENV 2, ENV 3, the LFOs, and chaos are global across all voices.

- Eight notes at a time (Serum: 32), unison up to 8 (Serum: 16), in a 16-voice pool.

- Seven effect slots.

- Noise has no keyboard tracking (its PITCH is fixed), and it's a little quieter than Serum's.

### Not included

- Serum's LFO rise and delay knobs, LFOs 5–8, the porta curve, custom distortion curves.

- Sample and multisample oscillators, granular, spectral oscillators, Serum 2's clips and pattern arp.

- MIDI out of the TRS jack.

### New in SHRUB

- Additive and rule-based wavetables, a 12-voice synthesized drum machine with 8 patterns and parameter locks, a
dedicated BASS monosynth, note lanes and the motion sequencer, per-note random, the voice governor that keeps
it from glitching, favorites, and an FM-1 that remembers what you were doing.

- An editor that is the same synth as the FM-1, sample for sample.

- Export to Serum 2.

## Bringing in Serum 1 presets {#serum1-import}
Summary: Importing Serum 1 presets and its caveats.

SHRUB reads Serum 1 presets ( .fxp ) and translates them as closely as it can.

- One preset or a few: File > Open Patch. Choose several to step through them
with ◀ ▶.

- A whole folder: File > Open Serum 1 Folder as a Bank.

- Serum 1's factory presets: File > Browse Serum 1 Factory Presets. No Serum install needed; the
LIBRARY tab has them too, to drag into slots.

### What comes across

- The oscillators, wavetables (by name, from SHRUB's own; a table embedded in the preset comes along as a user
table), warps, unison, the sub and noise, the filter (Serum 1's types map one to one), the envelopes, LFOs (drawn
shapes too, up to 16 points with their curves), chaos, the matrix with aux and curves, and the first seven effects.

- LFOs 5–8 and chaos S&H are rebuilt on free LFOs when there's room. A one-shot noise hit becomes ENV 3 on the
noise level.

After an import, the editor lists anything it could not carry over (such as a filter type, a table,
or an aux source). Larger differences (noise samples, Hall with a comb filter, polyphony) are covered in
Serum 1 Import Caveats .

Imported sounds play in the browser right away. To keep one, save it: to the FM-1 (File > Save to FM-1
User Presets), into a LIBRARY slot, or to disk as a .shrub . Its wavetables go along with it.

## Serum 1 Import Caveats {#serum-1-import-caveats}
Summary: Most Serum 1 presets translate closely.

Most Serum 1 presets translate closely. A few engine and hardware differences can affect the result:

### Hall reverb and the comb-family filters share one delay

On the FM-1, the FX reverb and a group of delay-based filter types share one delay memory. The FX reverb allocates
its memory first. Hall uses almost all of it, so when Hall is active these filter types bypass and
pass the sound dry (Hall still plays normally):

- ALLPASSES through FLANGE HL6− (that's ALLPASSES, the REVERB filter, every
COMB ± and FLANGE ± shape in between)

- FLG PHS + and FLG PHS −

- On the FX FILTER , FRENCH LP too

The phasers don't need that memory; they keep working with Hall. Plate leaves room for both, so a
comb filter next to Plate still runs, just with shorter delay range than with the reverb off. If an import has Hall
plus one of these filters and the filter seems missing, try Plate, turn the reverb off, or pick a different filter
type.

### Noise samples

Serum 1's noise oscillator supports audio samples (factory noises, vinyl, hits, one-shots).
SHRUB's noise provides seven colours (WHITE, PINK, BROWN, BLUE, CRUSH, RADIO, SID). A factory sample maps to the nearest
colour by spectral tilt, and a one-shot becomes ENV 3 into NOISE LEVEL when a slot is free. Transient clicks or
textured samples will sound different; check COLOR and PITCH, or shape the hit with ENV 3.

### Polyphony and quality

The FM-1 has tighter CPU and memory limits than a desktop computer:

- Eight notes at once (Serum: 32), unison up to 8 (Serum: 16), from a pool of 16
voices. Presets with large chords or heavy unison will voice-steal sooner to avoid dropouts.

- One filter for every note, and ENV 2, ENV 3, the LFOs and chaos are shared too. Single notes
match Serum closely; chords through a resonant filter or per-voice LFOs behave globally. See
The one filter and SHRUB vs Serum .

- The effects rack keeps the first seven active modules. Hall caps at Serum's 50% size. Delay lines
are 16-bit, and distortion uses lighter oversampling to fit the hardware budget.

### Why an import can still sound "off"

Even when all parameters translate, a few engine differences affect how a preset sounds:

- Wavetables found by name play SHRUB's copy; an embedded table comes along, and a missing name falls back to a
factory frame.

- Noise has no keyboard tracking the way Serum's does, and it's a little quieter.

- LFOs 5–8 and chaos S&H only rebuild when free LFOs are left; rise and delay become an envelope LFO when they
can.

- Unsupported aux sources and matrix routings are listed after import and left unassigned.

Check the import notes and audition the sound. When a preset sounds off, the usual adjustments are the noise
settings, the filter type alongside Hall reverb, or reducing unison voices.

## Exporting to Serum 2 {#export-serum2}
Summary: Exporting SHRUB sounds to Serum 2.

File > Export to Serum2 (.SerumPreset) saves the current patch as a Serum 2 preset, matching
SHRUB as closely as Serum 2 allows. A wavetable that came from Serum 2's own library is named
in the preset, so Serum 2 loads its own copy (it needs its factory tables installed, as they are by default);
any other table, and your own, go inside the preset with the frames SHRUB plays.

- Load or make the sound (connect the FM-1 to grab the one it's playing).

- File > Export to Serum2. Save the file.

- In Serum 2, open it from the preset browser (or drop it in your presets folder).

The arp, scale, and per-note random do not export (the editor lists them on export). Because Serum 2
filters per voice, chords through a resonant filter will sound fuller there; some drive, comb filter, and noise/sub
warp settings also differ slightly.

SHRUB imports Serum 1 ( .fxp ) presets and exports to Serum 2
( .SerumPreset ).

## Your own wavetables {#wavetables}
Summary: Adding your own wavetables.

File > User Wavetables opens the tables dialog. Drop in WAV files and they become wavetables you can
pick on either oscillator.

- WAV files , made the way Serum makes them: Serum's own exports (they say their frame size), or
anything with 2048 samples per frame .

- Up to 64 frames a table. A longer one is thinned to 64 evenly spaced frames.

- Three banks of 16 tables on the FM-1. The dialog shows how much room is left.

- Send them to the FM-1 from the dialog, or with the LIBRARY's Send to FM-1. A preset that uses a user table needs
that table on the FM-1, so they travel together.

Not every table needs 64 frames. A table with 8 or 16 frames sounds the same if that's all its sweep
needs, and saves a lot of room. When space gets tight, LIBRARY's Tidy Wavetables cleans out tables nothing uses.

## The LIBRARY and banks {#library}
Summary: The LIBRARY and banks of presets.

The LIBRARY tab is a map of your FM-1's 128 preset slots, eight rows of sixteen, coloured by category.

The LIBRARY tab

- Get from FM-1 pulls in all its slots, user wavetables and MIDI map. Send to FM-1 writes
back only what changed.

- Drag slots to reorder them; Alt-drag to copy. Drag presets in from the SHRUB
factory list, the Serum 1 factory list, or straight from your desktop ( .fxp and .shrub ).

- For each slot: rename it, set its category, clear it to INIT, or put the factory preset back.

- The meters show how many slots you've used and how much preset and wavetable memory is left.

- The same macros everywhere: set up MACRO 1–4 on one sound (their knobs and what they reach in
the MATRIX, as a source or as an aux), then Bank > Apply the Editor's Macros to Every Preset .
It tells you how many presets it will change and asks first; each preset's own macro routings are replaced, the
rest of its matrix stays. Right-click a selection to do it for just those slots. Undo takes it back.

### Banks

A bank is all 128 slots plus their wavetables, drum patterns and the MIDI map in one .shrubbank file.
The Bank menu loads the Default Shrub bank and the other factory banks, loads and saves your own
( Save Bank overwrites the opened .shrubbank file in-place; Save Bank As… saves a new copy), wipes to INIT,
tidies the wavetables, sorts slots by category, and generates full banks from scratch
( Create Random Bank , Create Hybrid Bank , and
Create Hybrid (by Category) ).

Bank > Factory > Factory Rejects holds the retired Default Shrub presets, unchanged and
sorted by category.

Acid 303/909 (Bank > Factory) is 64 acid, electro, dub and split-FX presets
complete with BASS riffs, variations, automations, and 8 chained 909 drum patterns: a quick way to hear SPLIT-bus
AUX INPUT routing and the drum/bass sequencers together.

Juneau (Bank > Factory) is 80 sounds in the style of the early-80s four-voice
polysynths: one oscillator and its sub, a four-pole filter, one envelope, an LFO locked to the tempo and the
three-mode chorus ensemble. Its first 64 follow a modern chord synth's presets from published measurements of them,
in their order; the last 16 add basses, swung arps, stabs, an organ and more pads. The rest of its slots are INIT,
for yours.

- Start from the Default Shrub bank, or Get from FM-1.

- Drag in the sounds you want, rename and categorize them.

- Save the bank to disk, and Send to FM-1.

A .shrubbank file includes all presets and user wavetables, making it easy to back
up or share a bank.

## Colorhack: custom screen themes {#colorhack}
Summary: Custom screen themes.

Recolor SHRUB's hardware screen right in your browser at
shrub.audio/colorhack .

Pick colours for the panels, text, section headers, preset categories, effects, curves, playheads and the boot
splash, and preview every screen live. Click Use the firmware on this site (or drop your
own FM-1 or SMK-37 .fwsc file), then press Download recolored firmware and
install it from the installer page. The file is patched locally in your browser and never uploaded. Only the colour
words change, so your presets, sequences and wavetables stay right where they are.

Press Save colours to keep a theme as a .json file (drop it back in to
reload), or Share this theme to copy a link anyone can open.

## Files, at a glance {#files}
Summary: What files SHRUB stores and where.

| File | What it is | Where |
| .shrub | One SHRUB sound, with its lanes (all 27 sequences and 8 drum patterns) and any custom wavetables it uses | File > Save Patch to Disk / Open Patch |
| .shrubbank | All 128 slots, their wavetables, drum patterns and the MIDI map | LIBRARY > Bank |
| .shrubmidimap | Which CC turns which knob | File > Load / Save MIDI Map |
| .fxp | A Serum 1 preset (import only) | File > Open, LIBRARY |
| .SerumPreset | A Serum 2 preset (export only) | File > Export to Serum2 |
| .wav | A wavetable (import) | File > User Wavetables |
| .wav | A note as audio (export) | File > Render a Note to Audio |
| .mid | A note lane as a MIDI file (export) | SEQ tab, a note lane's EXPORT MIDI |
| .mid | All the lanes as a MIDI file (export and import) | SEQ tab, EXPORT SEQ and IMPORT SEQ |
| .mtpreset | A Sonic Charge Microtonic drum kit & pattern (import and export) | DRUMS tab, drag-and-drop / EXPORT DRUMS ▾ |
| .json | A Colorhack colour theme | shrub.audio/colorhack |
| .fwsc | A firmware package (FM-1 or SMK-37) | The installer |

### MIDI mapping

Right-click any knob for MIDI Learn, then move a MIDI controller. The footer PLAY and REC
buttons learn the same way. Out of the box, CC 8 is PLAY / STOP and CC 9 is REC: a press (64 or more) toggles,
and the release is ignored, so a pad or a switch works. File > Save MIDI Map keeps
your map as a file, and Reset MIDI Map restores the factory map ( Appendix C ). When
connected, the map is stored on the FM-1.

## Appendix D: Editor shortcuts {#appendix-d-shortcuts}
Summary: Editor keyboard shortcuts.

| Do this | And |
| Space | Start or stop the transport (on any tab) |
| ⌘/Ctrl-Z, ⌘/Ctrl-Shift-Z | Undo, redo (the sound and its lanes) |
| Computer keys A, W, S, E, D… | Play notes (Z and X shift the octave) |
| Drag a source onto a knob | Modulate it (next free matrix slot, +25%) |
| Alt-drag a modulated knob | Change the depth from the selected source |
| Shift-drag a matrix amount | Fine: tenths of a percent, or eighths of a semitone into MAST TUNE |
| Right-click a knob, PLAY or REC | MIDI Learn |
| Alt-drag an LFO point | Snap it to the grid |
| Double-click an LFO line / point | Add / remove a point |
| Double-click a curve handle | Straighten the segment |
| Shift-drag in an LFO | Paint flat steps (pencil) |
| Click-and-drag / Shift-drag in DRUMS | Paint steps on or off / paint accents across a drum row |
| Click a DRUMS step, then 1 to 9 | Repeat it every 1 to 9 steps, up to the next hit |
| Click a DRUMS step or name, then Left / Right | Move that drum's steps one to the left or right (Shift: all twelve drums) |
| Alt-click or right-click a DRUMS step | Edit that step's parameter locks and trigger probability / conditional |
| Alt-drag a LIBRARY slot | Copy it |

— Steve Duda and the SHRUB contributors
