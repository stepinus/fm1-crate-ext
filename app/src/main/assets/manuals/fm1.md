---
id: fm1
title: FM-1 guide
short: FM-1
version: 1.0
tier: bundled
source: fm1-crate docs: README, SKILLS, DeviceProfile, hardware facts (authored in tools/manuals/build_manuals.py)
updated: 2027-01-02
note: Hardware and stock-firmware reference for the M-VAVE FM-1, authored in-repo from the app's own docs.
aliases:
  backup: backup-recovery
  ble: midi-usb
  ble-midi: midi-usb
  buttons: controls
  encoders: controls
  flashing: firmware-update
  hardware: overview
  keys: controls
  loom8-restore: backup-recovery
  restore: backup-recovery
  stock: stock-firmware
  transport: midi-usb
  update: firmware-update
  usb: midi-usb
  x0x: stock-firmware
---
# FM-1 guide

## FM-1 hardware overview {#overview}
Summary: What the M-VAVE FM-1 is: a pocket synth/groovebox, its keys, encoders, buttons and connections.

The M-VAVE FM-1 is a small digital synth and groovebox: 16 white keys in the bottom row, 11 black keys in the top row,
four knobs (K1..K4), the big MASTER pot, two value encoders (SELECT, PRESETS) and the big ALGORITHM encoder, plus the
face buttons (OCT−, OCT+, FX, SCL, ENV, LFO, EDIT, GLO, HOME, SAVE, ARP, SEQ, PLAY, REC).

Connections: USB-C (data: USB-MIDI class + firmware flashing in update mode), a 3.5 mm TRS MIDI **IN** jack (Type A),
a headphone/line output jack, and Bluetooth (firmware-dependent: BLE-MIDI and Bluetooth audio on LOOM-8).

The manual and the FM-1 screens name the keys like a piano: white keys 1..16 are the bottom row from the left, black
keys 1..11 the top row from the left. Firmware decides what the controls do: the stock firmware, LOOM-8, SHRUB or any
other third-party firmware each repaint the screen and the buttons.

USB identifiers: `lsusb` shows `4c4a:c755` in update mode. The flash chip is 1 MiB: Puya P25Q80 (JEDEC `0x856014`,
"old") or UC25HQ80 (`0xB36014`, "new"). Firmware matching in the app: `fm1.core.DeviceProfile` (firmware × transport).

## Hardware controls (keys, encoders, buttons) {#controls}
Summary: How the FM-1's keys, knobs, encoders and buttons are named and what they map to in the app protocols.

- **White keys 1..16** (bottom row): steps on step pages, notes on play pages, or values. The app addresses them as
  pads 0..15 or notes (F3..G5 keyboard). On the steps pages of LOOM-8 they are the 16 steps of the current bar.
- **Black keys 1..11** (top row): drum sounds (kick, snare, hat, open, clap, ltom, htom, conga, shaker, string, fm),
  presets shortcuts, or slices.
- **Knobs K1..K4**: the four values along the bottom of the screen; hold HOME while turning to reset a value.
- **SELECT**: pages within the current button group. **PRESETS**: steps through presets/kits/effects/patterns.
- **ALGORITHM**: chooses the track / value of a SEL row.
- **MASTER**: master output volume (0..4096 in the app's LC/LCP model; 4097 returns the knob to the physical pot).
- Buttons: **SEQ, EDIT, ENV, LFO, FX, ARP, HOME, GLO** open page groups; **SEL** opens the page's SEL list;
  **SAVE** saves; **PLAY/REC** run the transport/recorder; **OCT−/OCT+** shift octave/bar.
- In the app the low-level controls are `fm1_button`, `fm1_turn`, `fm1_note`, `fm1_master`, `fm1_play`, `fm1_stop`
  (LOOM-8 LC/SR remote) and LCP `fm1_lcp_param_set/delta`, `fm1_lcp_ui_nav`; plain notes/CC go through `fm1_midi_note`
  and `fm1_midi_cc`. Stock firmware accepts only LC/SR or notes/clock depending on version — there is no LCP.

## MIDI and USB {#midi-usb}
Summary: MIDI channels, USB-MIDI vs BLE-MIDI vs TRS-in, what each firmware accepts, and flashing/update mode.

- **USB**: USB-MIDI class. Every firmware (stock, LOOM-8, LOOM-8 Control, SHRUB) appears as a MIDI device. Bank, kits,
  `.loom8` restore and firmware backups are USB only. Firmware flashing uses the M-VAVE / m-bootloader update mode over
  USB (not MIDI): the app's flasher tools live outside the assistant tool surface.
- **Bluetooth**: BLE-MIDI, device name `FM-1 XXXX` (LOOM-8) — LOOM-8 Control supports LCP, notes and CC over BLE, but
  the sample bank (`F0 7D 46 4C`), `.loom8` restore (`F0 7D ... 41`) and the screen mirror do not survive BLE; the app
  refuses them honestly (`UsbOnlyGuard`). One BLE-MIDI connection at a time.
- **TRS jack**: MIDI IN only (Type A). Clock OUT exists over USB (and BLE on some firmwares); two FM-1s need a USB host
  between master and follower.
- **Channels**: each track usually owns a channel (LOOM-8: T1..T8 = 1..8, channels 12..16 play the selected track);
  a kit's 11 sounds are notes 36..46 (C2+). Program Change 0..31 on channel 11 selects scenes (LOOM-8).
- **Update/recovery**: hold the update button/keys at power-on to enter the loader; the app's "Make backup" reads a
  full 1 MiB image over raw USB (not MIDI).

## Stock firmware (M-VAVE) {#stock-firmware}
Summary: What the factory FM-1 firmware does and what it does not expose; primary sources for stock features.

The stock FM-1 firmware is M-VAVE's own: it exposes the normal synth/sequence behaviour with its own UI, notes and
MIDI start/stop. It does not answer the LOOM-8 screen reader (SR) or the LOOM Control Protocol (LCP), so in the app it
is recognised as `x0x`-class only for notes and Start/Stop (`DeviceProfile`: `FirmwareFamily.STOCK`).

For a richer assistant experience install LOOM-8 (v0.46/0.47, ideally LOOM-8 Control for LCP) or SHRUB (MIDI-only
control, wavetable synth). The app never flashes firmware from the assistant tools.

## Firmware update {#firmware-update}
Summary: How firmware is installed on the FM-1: update mode, m-bootloader, backup first, and what the app refuses to do.

1. Take a backup first: "My FM1 → Бэкапы → Make backup" reads the full 1 MiB flash over USB; keep the `.bin` and
   `backup.json`.
2. Use the FW Hub catalog to pick the firmware and install it (m-bootloader is needed for most custom firmwares; the
   official V15 installs M-VAVE's bootloader back, the app can skip it when m-bootloader is detected).
3. After a firmware change on a phone/tablet, forget `FM-1` in Bluetooth and pair again: each firmware has its own BLE
   identity.
The assistant has no tool for flashing, installing or changing the library; it can only explain the steps.

## Backup and recovery {#backup-recovery}
Summary: Backups (full image, LOOM-8 LM8B v2 backup), restoring a .loom8 project and what recovery looks like.

- **Full flash backup**: 1 MiB image + metadata (`BackupMeta`: fw name, sha256, flash id, chip key) via raw USB.
- **LOOM-8 backup** (LM8B v2, 24 objects: 1 settings, 2..8 slot 1, 9..15 slot 2, 16..22 slot 3, 23..24 users): a full
  backup has all three projects, presets, kits and samples; a single-project `.loom8` has only slot 1 and leaves the
  other slots/presets untouched. Restoring asks on the FM-1 (`RESTORE FROM USB?` — SEL yes, HOME no) and requires STOP.
- **Recovery**: if the unit will not start, enter update mode by powering on into the loader and reinstall firmware
  with the app or M-Flasher; the backup image restores the previous firmware.
- **SHRUB safeguards**: see the SHRUB guide appendix B (USB recovery mode, built-in safeguards).
