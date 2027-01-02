#!/usr/bin/env python3
"""Build the assistant wiki manuals (app/src/main/assets/manuals/*.md + index.json).

Sources (fetched by this script, snapshots kept in tools/manuals/sources/):
  - LOOM-8: https://raw.githubusercontent.com/charlesvestal/fm1-loom/main/docs/MANUAL.md
  - SHRUB:  https://shrub.audio/guide (HTML, converted to plain text)
  - FM-1:   authored here from the repo's own docs/hardware facts (stock FM-1, no firmware)

Manual format (parsed by fm1.core.ManualDoc):
  ---
  id: loom8
  title: LOOM-8 guide
  short: LOOM-8
  version: 0.46
  tier: upstream
  source: <url>
  updated: 2027-01-02
  aliases:
    tempo: midi
  ---
  # LOOM-8 guide

  ## MIDI {#midi}
  Summary: One or two lines describing the section.
  <markdown body>

Run:  python3 tools/manuals/build_manuals.py [--src-dir DIR]
"""
import argparse
import html
import json
import os
import re
import sys
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.dirname(os.path.dirname(HERE))
OUT = os.path.join(REPO, "app", "src", "main", "assets", "manuals")
SRC = os.path.join(HERE, "sources")
UA = "Mozilla/5.0 (fm1-assistant manual builder)"
URLS = {
    "loom-manual.md": "https://raw.githubusercontent.com/charlesvestal/fm1-loom/main/docs/MANUAL.md",
    "shrub-guide.html": "https://shrub.audio/guide",
}
UPDATED = "2027-01-02"


def fetch(name, src_dir=None):
    path = os.path.join(src_dir or SRC, name)
    if os.path.isfile(path) and os.path.getsize(path) > 1000:
        return open(path, encoding="utf-8", errors="ignore").read()
    req = urllib.request.Request(URLS[name], headers={"User-Agent": UA})
    data = urllib.request.urlopen(req, timeout=30).read().decode("utf-8", "ignore")
    os.makedirs(SRC, exist_ok=True)
    open(os.path.join(SRC, name), "w", encoding="utf-8").write(data)
    return data


def slug(text):
    s = re.sub(r"[^a-z0-9]+", "-", text.lower()).strip("-")
    return s or "section"


def strip_md(text):
    t = text
    t = re.sub(r"(?m)^!\[[^\]]*\]\([^)]*\)\s*$", "", t)
    t = re.sub(r"<img[^>]*>", "", t)
    t = re.sub(r"```[a-z]*\n(.*?)```", lambda m: " ".join(m.group(1).split()), t, flags=re.S)
    t = re.sub(r"[*_`#>\-]+", " ", t)
    t = re.sub(r"\[([^\]]+)\]\([^)]*\)", r"\1", t)
    t = re.sub(r"\s+", " ", t).strip()
    return t


def summary_of(body, limit=150):
    """First real sentence of a section body (skips images, fences, tables, ASCII art)."""
    lines = []
    in_fence = False
    for raw in body.splitlines():
        line = raw.strip()
        if line.startswith("```"):
            in_fence = not in_fence
            continue
        if in_fence or not line:
            continue
        if line.startswith("<img") or line.startswith("![") or line.startswith("|") or line.startswith("#"):
            continue
        if line.startswith("- "):
            line = line[2:]
        lines.append(line)
        if len(" ".join(lines)) > limit:
            break
    text = strip_md(" ".join(lines))
    m = re.match(r"(.{20,%d}?[.!?])(?:\s|$)" % limit, text)
    out = m.group(1) if m else text
    if len(out) > limit:
        out = out[: limit - 1].rstrip() + "…"
    return out


class Manual:
    def __init__(self, mid, title, short, version, tier, source, aliases=None, note=""):
        self.id = mid
        self.title = title
        self.short = short
        self.version = version
        self.tier = tier
        self.source = source
        self.aliases = aliases or {}
        self.note = note
        self.sections = []  # (id, title, summary, body)

    def add(self, sid, title, summary, body):
        body = body.strip()
        assert sid not in [s[0] for s in self.sections], "duplicate section id " + sid
        assert body, "empty body for " + sid
        self.sections.append((sid, title, summary, body))

    def render(self):
        out = ["---", "id: " + self.id, "title: " + self.title, "short: " + self.short,
               "version: " + self.version, "tier: " + self.tier, "source: " + self.source,
               "updated: " + UPDATED]
        if self.note:
            out.append("note: " + self.note)
        if self.aliases:
            out.append("aliases:")
            for a, t in sorted(self.aliases.items()):
                out.append("  %s: %s" % (a, t))
        out.append("---")
        out.append("# " + self.title)
        out.append("")
        for sid, title, summary, body in self.sections:
            out.append("## %s {#%s}" % (title, sid))
            out.append("Summary: " + summary)
            out.append("")
            out.append(body)
            out.append("")
        return "\n".join(out).rstrip() + "\n"


# ---------------------------------------------------------------- LOOM-8

LOOM_IDS = {
    "Quick start": "quick-start",
    "The basics": "the-basics",
    "Steps": "steps",
    "Recording": "recording",
    "Sounds": "sounds",
    "The synth engines": "synth-engines",
    "Drums": "drums",
    "Samples": "samples",
    "Effects": "effects",
    "Players": "players",
    "The conductor": "conductor",
    "Weave": "weave",
    "Throws": "throws",
    "Scenes and the song": "scenes-song",
    "The MOD track": "mod-track",
    "Mix and master": "mix-master",
    "Saving": "saving",
    "Export a song": "export-song",
    "Connect other gear": "connect-gear",
    "LOOM-8 SD": "loom8-sd",
    "Cheat sheet": "cheat-sheet",
    "Troubleshooting": "troubleshooting",
    "Screen reader": "screen-reader",
    "Credits": "credits",
}

LOOM_MIDI = """\
**Tempo (BPM).** On the **HOME → Arrange** page **KNOB 1** sets the project tempo. Hold **HOME** while you turn it for
tenths (124.0, 124.1, ...). From any other page, hold **HOME** and turn **SELECT**. Tempo range is 40..220 BPM
(step 0.1 in the app/LCP). The top line of the screen shows the tempo next to the scene.
Over LCP v1: `fm1_lcp_tempo({"bpm":128.0})` (CMD_TEMPO_SET); read it from `fm1_lcp_get_state`.

**Pattern length.** Each track has eight patterns P1..P8 of up to 256 steps (WEAVE: 1..64). On **SEQ** the 16 white keys
are one bar of 16 steps; **OCT+** / **OCT−** move to the next/previous bar. A pattern is as long as its content: writing
past the end grows it (`fm1_lcp_pattern_length({"trk":0,"len":16})`, CMD_PATTERN_LEN, 1..256). Steps are written by
holding **SEQ** and playing the note, then pressing the white keys of the steps; black keys pick the drum sound.
Over LCP: `fm1_lcp_drum_steps` / `fm1_lcp_drum_step_toggle` (drums, trk 0..7), `fm1_lcp_track_steps` /
`fm1_lcp_step_toggle` (synth tracks), `fm1_lcp_pattern_select` (P1..P8), `fm1_lcp_pattern_clear`, `fm1_lcp_pattern_clone`.

**Clock and sync.** LOOM-8 sends MIDI over USB and Bluetooth only (the 3.5 mm TRS jack is MIDI IN). MIDI clock comes out
over USB/Bluetooth when the clock setting under GLO → SEL → SETTINGS is enabled; the jack can receive clock from an
external device. Set each track's output channel with MIDI CHANNEL on the **SEL** list under **EDIT** (T1..T8 default to
channels 1..8; channels 12..16 play the currently selected track).

**MIDI tracks.** Choose the `midi` engine to drive an external instrument: the eight knobs send CCs, the LFO can move a CC
or pitch bend (TARGET), and a kit's eleven sounds are notes 36..46 (change FIRST NOTE on the kit SEL list). Program
Change 0..31 on channel 11 selects scenes.

**Transport.** **PLAY** plays the current scene, **HOME** twice opens Song where **PLAY** starts the song from the chosen
slot. Hold **SEL** + **PLAY** silences all notes (panic). In the app: `fm1_lcp_transport({"mode":"play"})`,
`fm1_lcp_song_play`, `fm1_stop`.
"""

LOOM_ENCODERS = """\
The FM-1 has four knobs, one bigger encoder and two value encoders. In LOOM-8:

| Control | What it does |
| --- | --- |
| **ALGORITHM** | Chooses the track you are editing on almost any page (T1..T8, then COND, THROW, WEAVE, MOD). On a SEL row with a value it chooses the value. Hold **HOME** while turning it on a SEL list to reset that row to its default. |
| **SELECT** | Turns through the pages of the button group you are in; the dots on the right of the screen show the page. On Mix it moves between Mix / FX 1 / FX 2 / Master EQ / Master FX / Master Filter / Master Out / LFO. |
| **PRESETS** | Steps through whatever the page is about: presets of a sound, kits (EDIT on a drum kit), effects, patterns. The message line names it (e.g. "KIT 2/11 Nylon", "BASS 3/11"). On a filter page it switches the filter on. |
| **KNOB 1..KNOB 4** (K1..K4) | Change the four values along the bottom of the screen. Hold **HOME** and turn a knob to return it to its default. Knob 1 also appears as MASTER-independent controls on some pages (engine knobs are K1..K4). |
| **MASTER** | The big master volume knob (not a page knob). In the app: `fm1_master` / LCP `pid 0`. |
| **OCT− / OCT+** | Move the keys an octave; on Steps they move to the previous/next bar; on custom Slices they join/split a slice with a key held. |

Buttons: SEQ, EDIT, ENV, LFO, FX, ARP, HOME, GLO each open a group of pages; press again for the first page (HOME always
opens Arrange). **SEL** opens the page's SEL list; **PLAY/REC/SAVE** as described in the basics. In the app:
`fm1_turn({"knob":"ALGORITHM","clicks":1})`, `fm1_turn({"knob":"K1","clicks":3})` (knob names SELECT, PRESET, ALGO, K1..K4),
`fm1_button({"button":"EDIT"})`; over LCP: `fm1_lcp_param_set` / `fm1_lcp_param_delta` (pid 4..7 = K1..K4, 1 SELECT,
2 PRESETS, 3 ALGORITHM) and `fm1_lcp_ui_nav`.
"""

LOOM_MENU = """\
Every page has a SEL list: press **SEL** for a list of everything else you can do there. Turn **SELECT** to choose a row.

- Rows with ↵ do something: press **SEL** to do it. If the row shows a value, turn **ALGORITHM** first.
- Rows with ◂▸ are settings with other values: turn **ALGORITHM** to change, **HOME** when done.
- Rows with a small switch are on/off: **SEL** or **ALGORITHM** toggles.
- Rows with → open another list: **SEL** enters, **HOME** goes back.

If a row is dim it cannot be used right now and says why. The list opens on the row you used last. Messages that end in a
question are answered with **SEL** = yes, **HOME** = no. Hold **HOME** and turn **ALGORITHM** on a row to reset it.

Common SEL rows: on a sound page PRESET / ENGINE / SAVE AS PRESET / COPY SOUND / PASTE SOUND / RANDOMIZE SOUND /
RESET SOUND / FOLLOWS COND; on a drum kit KIT / PLAY MODE / COPY SOUND / PASTE SOUND / FIRST NOTE; on GLO PROJECTS /
SAVE TO / SETTINGS (BLUETOOTH, MIDI, PLAYING, AUTOSAVE).

In the app the SEL list is driven by `fm1_lcp_menu` (read rows), `fm1_lcp_menu_action({"rowName":"...","delta":0,"opt":-1})`
(delta 0 = SEL press, opt = chosen value) and `fm1_lcp_confirm({"yes":true})` for an ASK; without LCP use
`fm1_button({"button":"HOME"})` + `fm1_turn`.
"""

LOOM_BANK_KIT = """\
**Sample bank.** LOOM-8 ships 13 sounds (piano, strings, flute, vinyl loop, four breaks...) and has room for 32 user
samples; on LOOM-8 SD samples come from a card. Load your own over USB with the samples page in Chrome/Edge (WAV, AIFF,
MP3, FLAC, M4A, OGG), set the root note and bars of loops, then Send. Samples are named user 1, user 2... On the FM-1 a
drum key with the `sample` model or a track with the `sample`, `slice` or `tulle` engine plays them. Space depends on
quality: at 22 kHz 7.8 s fit with LOOM-8's sounds, 17.3 s without them; at 16 kHz 10.7 / 23.9 s; at 11 kHz 15.5 /
34.6 s; at 32 kHz 5.3 / 11.9 s. Leave out LOOM-8's sounds or the breaks to make room.

In the app the bank is written over USB-MIDI only (never over Bluetooth): `fm1_bank_info`, `fm1_bank_read`,
`fm1_bank_list_staged`, `fm1_bank_plan_add_sample`/`remove_sample`/`replace_sample` → explicit confirmation →
`fm1_bank_commit(plan_id, confirm=true)` (the whole bank is rebuilt; the Samples tab edits the same draft).

**Kits.** A kit has 11 sounds played with the black keys: kick, snare, hat, open, clap, ltom, htom, conga, shaker,
string, fm (the same places in every factory kit). A project uses up to three kits. Press **EDIT** on a drum track and turn
**PRESETS** to go through kits (factory first, then yours) or use the KIT row in the SEL list with **ALGORITHM** and keep it
with **SEL**. Factory kits include Loom, Nylon, Elastane, Wire, Burlap, Sequin, Frayed and Denim (909 samples). Eight user
kits K1..K8 can be built with "Make a kit" on the samples page or the Samples tab in the app (KIT_NAMES / KIT_GET /
KIT_PUT); a kit is data, not audio, so it is written over USB.

**Breaks.** Four breaks for the slice engine: classic, heat, choke (two bars), ecstasy. The installer puts them on the
FM-1 when it holds no user samples; otherwise "Add the breaks" on the samples page then Send.
"""

LOOM_SLICES = """\
The slice engine cuts a sample into slices and maps one slice to each key so a break can be re-ordered.

- SLICES sets the number of pieces: 4, 8, 16, 32 or custom. PITCH tunes the break, LENGTH shortens each slice.
- A slice always plays to its end even if the key is released early; set PLAY MODE to `gated` on the SEL list to stop it
  with the key. Choosing the slice engine makes the track stop following the conductor (a new chord would move slices).
- For an 8-slice factory break the keys are: white 1, 3, 5, 7, 8; black 2, 4, 6. Writing them on every other step plays
  the break as recorded; classic/heat/ecstasy are one bar long, choke is two bars (eight slices on every fourth step).
- **Cut it yourself:** set SLICES to custom, then press **SELECT** once for the Slices page. Press a key to hear and select
  a slice; KNOB 2 moves its start, KNOB 3 moves it in tiny steps, KNOB 4 zooms. Hold the slice's key and press **OCT+** to
  split it in two, or **OCT−** to join it to the one before. Add/remove slices before writing the pattern (later slices get
  new numbers). Cuts belong to the track and are saved with the project; the samples page's "Edit slices" sets default cuts
  for every track using that sample.
- In the app the waveform editor (Samples tab) edits loop and slices (`draftAddCut`, `draftEvenCuts`, 4/8/16 cuts) and
  writes them with the bank; the assistant tools for the same data are the bank plan/commit family.
"""

LOOM_LCP = """\
LOOM-8 Control (v0.46/0.47) adds the LOOM Control Protocol (LCP v1) over USB and Bluetooth MIDI: SysEx frames
`F0 7D 4C 50 <req> <cmd> <args...> F7` answered with an ACK (ok/fail) plus state replies (GET_STATE, DRUM_STEPS,
TRACK_STEPS, MENU, PROJECT_LIST). Stock LOOM-8 answers SR/LC only; the app checks with `fm1_lcp_status`.

| LCP command | Assistant tool | Manual section |
| --- | --- | --- |
| HELLO / GET_STATE | `fm1_lcp_status`, `fm1_lcp_get_state` | midi, the-basics |
| SELECT_TRACK (0x03) | `fm1_lcp_select_track` | the-basics |
| TRANSPORT_SET (0x0C) | `fm1_lcp_transport` | midi |
| TEMPO_SET (0x0F) | `fm1_lcp_tempo` | midi |
| PATTERN_SELECT (0x11), PATTERN_LEN (0x1E) | `fm1_lcp_pattern_select`, `fm1_lcp_pattern_length` | steps, midi |
| PATTERN_CLEAR (0x17), PATTERN_CLONE (0x19) | `fm1_lcp_pattern_clear`, `fm1_lcp_pattern_clone` | steps |
| DRUM_STEPS_GET (0x14), DRUM_STEP_TOGGLE (0x15) | `fm1_lcp_drum_steps`, `fm1_lcp_drum_step_toggle` | steps, drums |
| TRACK_STEPS_GET (0x1A), STEP_PAD (0x1B) | `fm1_lcp_track_steps`, `fm1_lcp_step_toggle` | steps |
| CLIP_PASTE (0x1D) | `fm1_lcp_clip_paste` | steps |
| PRESET_STEP (0x04) | `fm1_lcp_preset_step` | sounds |
| PARAM_SET (0x08), PARAM_DELTA (0x07), PARAM_OPTIONS | `fm1_lcp_param_set`, `fm1_lcp_param_delta`, `fm1_lcp_param_options` | encoders |
| SCENE_SELECT (0x09), SCENE_CREATE (0x0A), SCENE_CLEAR (0x16), SCENE_PAGE (0x0B) | `fm1_lcp_scene_select`, `fm1_lcp_scene_create`, `fm1_lcp_scene_clear`, `fm1_lcp_scene_page` | scenes-song |
| MUTE_SET (0x10), RECORD_SET (0x0D), BRAIN_KEY (0x1C) | `fm1_lcp_mute_set`, `fm1_lcp_record_set`, `fm1_lcp_brain_key` | recording, mix-master, conductor |
| MENU_ROW (0x1F), MENU_ACTION, CONFIRM | `fm1_lcp_menu`, `fm1_lcp_menu_action`, `fm1_lcp_confirm` | menu |
| UI_NAV (0x18) | `fm1_lcp_ui_nav` | encoders |
| SONG_* / PROJECT_* | `fm1_lcp_song_play/edit_slot/action/stop`, `fm1_lcp_project_list/save/load` | scenes-song, saving |

There is no LCP command for: SONG_STATE, preset list/load, song slot 0x12, deleting a project. Those are done from the
SEL list with buttons or left alone. PID model for params: 0 MASTER, 1 SELECT, 2 PRESETS, 3 ALGORITHM, 4..7 K1..K4,
8 ENGINE. Drum track sounds 0..10 = kick..fm (see bank-kit). Tracks 0..7 = T1..T8; 8 COND, 9 THROW, 10 FX1, 11 FX2,
12 WEAVE, 13 MOD.
"""


def build_loom(src_dir=None):
    text = fetch("loom-manual.md", src_dir)
    m = Manual("loom8", "LOOM-8 guide", "LOOM-8", "0.46", "upstream",
               URLS["loom-manual.md"],
               aliases={
                   "tempo": "midi", "bpm": "midi", "pattern-length": "midi", "midi-tracks": "midi",
                   "knobs": "encoders", "encoders": "encoders", "sel-list": "menu", "sel": "menu",
                   "bank": "bank-kit", "kit": "bank-kit", "kits": "bank-kit", "samples-bank": "bank-kit",
                   "slice-engine": "slices", "slice": "slices", "slices-page": "slices",
                   "lcp-v1": "lcp", "loom-control": "lcp", "lcp-equivalents": "lcp",
                   "scenes": "scenes-song", "song": "scenes-song", "song-page": "scenes-song",
                   "undo": "the-basics", "buttons": "encoders", "screen": "the-basics",
                   "connect": "connect-gear", "usb-midi": "connect-gear", "bluetooth-midi": "connect-gear",
                   "clock": "midi", "projects": "saving", "backup": "saving", "presets": "sounds",
                   "drum-models": "drums", "breaks": "samples", "tulle": "samples",
               },
               note="Upstream LOOM-8 manual (charlesvestal/fm1-loom docs/MANUAL.md) plus curated MIDI/encoders/menu/bank-kit/slices/LCP sections for the assistant.")

    # Split upstream markdown into "## " sections.
    parts = re.split(r"(?m)^## (.+?)\s*$", text)
    assert len(parts) >= 3 and parts[0].strip().startswith("# LOOM-8"), "unexpected LOOM manual header"
    raw = []
    for i in range(1, len(parts), 2):
        title = parts[i].strip()
        body = parts[i + 1].strip()
        raw.append((title, body))

    # Curated sections first (cheap to find with manual_outline).
    curated = [
        ("midi", "MIDI, tempo and pattern length", "How to set BPM and pattern length in LOOM-8, MIDI clock/USB/BLE and the LCP equivalents.", LOOM_MIDI),
        ("encoders", "Encoders and buttons", "ALGORITHM, SELECT, PRESETS, K1..K4, MASTER, OCT−/+ and what each button group opens.", LOOM_ENCODERS),
        ("menu", "The SEL list (menu)", "How the SEL list works: rows, arrows, switches, sub-lists, confirmations and common rows.", LOOM_MENU),
        ("bank-kit", "Sample bank and kits", "How the 32-slot sample bank and the eleven-sound kits work, how to change a kit and load samples.", LOOM_BANK_KIT),
        ("slices", "Slices (slice engine)", "The slice engine: SLICES 4/8/16/32/custom, key layout, custom cuts, split/join and saving cuts.", LOOM_SLICES),
        ("lcp", "LOOM-8 Control: LCP v1 equivalents", "LCP v1 commands mapped to the assistant tools and manual sections (USB and BLE MIDI).", LOOM_LCP),
    ]
    for sid, title, summary, body in curated:
        m.add(sid, title, summary, body)

    for title, body in raw:
        sid = LOOM_IDS.get(title)
        if sid is None:
            m.add(slug(title), title, summary_of(body), body)
            continue
        m.add(sid, title, summary_of(body), body)
    return m


# ---------------------------------------------------------------- SHRUB

SHRUB_H1 = {
    "Welcome": ("welcome", "What SHRUB is: a wavetable synth for the FM-1/SMK-37, free, based on Serum 1."),
    "On the FM-1On the SMK-37": ("install", "What SHRUB is for the FM-1 and how to get it (shrub.audio)."),
    "Getting SHRUB on your FM-1SMK-37": ("install-steps", "Installing SHRUB, going back to M-VAVE firmware and what to do if something goes wrong."),
    "The lay of the land": ("controls", "DAW mode, the knobs, buttons, keys and the screen."),
    "HOME and presets": ("home-presets", "Presets, MACROS, favorites and EDITED state on the HOME page."),
    "Saving your sounds": ("saving", "How SHRUB saves presets and what is stored on the FM-1."),
    "EDIT: the oscillators, sub, noise and filter": ("edit-osc", "OSC A/B, sub, noise, bass and the filter on the EDIT page."),
    "ENV: the envelopes": ("env", "Amp, filter and modulation envelopes."),
    "LFO: the LFOs, chaos and the matrix": ("lfo", "LFO 1-4, drawing shapes, CHAOS and the 16-slot MATRIX."),
    "FX: the effects rack": ("fx", "The Serum 1 effects rack, bussing and parallel routing."),
    "GLO: voicing and global settings": ("glo", "VOICING and GLOBAL settings."),
    "SEL: scales": ("sel-scales", "Scales and how they constrain notes."),
    "ARP: the arpeggiator": ("arp", "The arpeggiator settings."),
    "SEQ: the motion sequencer": ("seq", "The motion sequencer: recording, step input, editing."),
    "DRUMS: the 12-voice drum machine": ("drums", "12 drum voices, X0X and LIVE PADS modes, patterns, kits."),
    "Performance Mode (SHRUB + FX)": ("performance", "Performance mode: panel buttons and the FX page."),
    "MIDI and USB": ("midi-usb", "MIDI channels, CC, NRPN, program change, clock and USB."),
    "M-VAVE SMK-37": ("smk37", "SHRUB on the SMK-37 keyboard."),
    "Appendix A: Button shortcuts and combos": ("appendix-a-shortcuts", "Button shortcuts and combos."),
    "Appendix B: Recovery and troubleshooting": ("appendix-b-recovery", "Recovery mode, safeguards, common issues."),
    "Appendix C: The factory MIDI CC map": ("appendix-c-cc-map", "The factory MIDI CC map (MIDI implementation chart)."),
    "The editor": ("editor", "The browser editor: header, File menu, tabs, connecting to the FM-1."),
    "Connecting to your FM-1": ("editor-connect", "How the browser editor connects to the FM-1."),
    "How SHRUB makes sound": ("how-it-sounds", "Oscillators, wavetables, the filter, envelopes, LFOs, matrix, FX and voices."),
    "SHRUB vs Serum": ("shrub-vs-serum", "What SHRUB shares with Serum and what it does not include."),
    "Bringing in Serum 1 presets": ("serum1-import", "Importing Serum 1 presets and its caveats."),
    "Exporting to Serum 2": ("export-serum2", "Exporting SHRUB sounds to Serum 2."),
    "Your own wavetables": ("wavetables", "Adding your own wavetables."),
    "The LIBRARY and banks": ("library", "The LIBRARY and banks of presets."),
    "Colorhack: custom screen themes": ("colorhack", "Custom screen themes."),
    "Files, at a glance": ("files", "What files SHRUB stores and where."),
    "Appendix D: Editor shortcuts": ("appendix-d-shortcuts", "Editor keyboard shortcuts."),
}


def html_to_sections(source):
    """Split the SHRUB guide HTML into (h1 title, text) blocks, converted to light markdown."""
    # Drop non-content elements.
    s = re.sub(r"(?is)<(script|style|noscript|svg|nav|header|footer|template)\b[^>]*>.*?</\1\s*>", "", source)
    # Keep tables as pipe rows.
    def table_to_text(m):
        tbl = m.group(0)
        rows = re.findall(r"(?is)<tr[^>]*>(.*?)</tr>", tbl)
        out = []
        for r in rows:
            cells = re.findall(r"(?is)<t[hd][^>]*>(.*?)</t[hd]>", r)
            cells = [re.sub(r"\s+", " ", html.unescape(re.sub(r"<[^>]+>", " ", c))).strip() for c in cells]
            if any(cells):
                out.append("| " + " | ".join(cells) + " |")
        return "\n\n" + "\n".join(out) + "\n\n"
    s = re.sub(r"(?is)<table\b.*?</table>", table_to_text, s)
    # Headings markers.
    def mark(m):
        level = int(m.group(1))
        inner = re.sub(r"<[^>]+>", "", m.group(2))
        title = re.sub(r"\s+", " ", html.unescape(inner)).strip()
        if level == 1:
            return "\n\n@@H1 %s@@\n\n" % title
        if level == 2:
            return "\n\n### %s\n\n" % title
        return "\n\n**%s**\n\n" % title
    s = re.sub(r"(?is)<h([1-6])[^>]*>(.*?)</h\1>", mark, s)
    s = re.sub(r"(?i)<br\s*/?>", "\n", s)
    s = re.sub(r"(?i)</(p|div|li|section|article|blockquote|pre|ul|ol|dd|dt|figcaption)>", "\n\n", s)
    s = re.sub(r"(?i)<li[^>]*>", "- ", s)
    s = re.sub(r"<[^>]+>", " ", s)
    s = html.unescape(s)
    s = re.sub(r"[ \t\r\f\u00a0]+", " ", s)
    s = re.sub(r" *\n *", "\n", s)
    s = re.sub(r"\n{3,}", "\n\n", s)
    return s


def build_shrub(src_dir=None):
    raw = fetch("shrub-guide.html", src_dir)
    body = html_to_sections(raw)
    m = Manual("shrub", "SHRUB guide", "SHRUB", "2.95", "upstream", URLS["shrub-guide.html"],
               aliases={
                   "cc-map": "appendix-c-cc-map", "cc": "appendix-c-cc-map", "midi-cc": "appendix-c-cc-map",
                   "nrpn": "midi-usb", "usb": "midi-usb", "clock": "midi-usb", "program-change": "midi-usb",
                   "shortcuts": "appendix-a-shortcuts", "recovery": "appendix-b-recovery",
                   "oscillators": "edit-osc", "filter": "edit-osc", "matrix": "lfo", "chaos": "lfo",
                   "wavetable": "wavetables", "bass": "how-it-sounds",
               },
               note="Upstream SHRUB Operation Guide (shrub.audio/guide, guide 1.2, firmware V2.95, December 2026; the roadmap named V2.94).")

    blocks = re.split(r"@@H1 (.+?)@@", body)
    # blocks[0] is front matter; then pairs.
    seen = {}
    for i in range(1, len(blocks), 2):
        title = blocks[i].strip()
        text = blocks[i + 1].strip()
        if title in ("SHRUB Operation Guide", "OperationGuide", "SHRUB", "Table of Contents") or not text:
            continue
        sid, summ = SHRUB_H1.get(title, (slug(title), None))
        if title == "The editor":
            # Two h1 blocks carry this title in the guide (the chapter intro and its content): keep one section.
            if sid in seen:
                txt = [s for s in m.sections if s[0] == "editor"]
                if txt:
                    old = txt[0]
                    m.sections.remove(old)
                    m.sections.append((old[0], old[1], old[2], old[3] + "\n\n" + text))
                seen[sid] += 1
                continue
        if sid == "install":
            title = "SHRUB on the FM-1 and SMK-37"
        elif sid == "install-steps":
            title = "Installing SHRUB / going back to M-VAVE firmware"
        if sid in seen:
            # "The editor" appears twice (the section intro and the editor chapter); keep one with suffix.
            seen[sid] += 1
            sid = "%s-%d" % (sid, seen[sid])
        else:
            seen[sid] = 1
        # Extra curated sections: split the "MIDI and USB" block's subheading is already inside the body.
        m.add(sid, title, summ or summary_of(text), text)
    # US-only appendix: nothing to add.
    return m


# ---------------------------------------------------------------- FM-1

FM1_SECTIONS = [
    ("overview", "FM-1 hardware overview",
     "What the M-VAVE FM-1 is: a pocket synth/groovebox, its keys, encoders, buttons and connections.",
     """\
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
"""),
    ("controls", "Hardware controls (keys, encoders, buttons)",
     "How the FM-1's keys, knobs, encoders and buttons are named and what they map to in the app protocols.",
     """\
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
"""),
    ("midi-usb", "MIDI and USB",
     "MIDI channels, USB-MIDI vs BLE-MIDI vs TRS-in, what each firmware accepts, and flashing/update mode.",
     """\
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
"""),
    ("stock-firmware", "Stock firmware (M-VAVE)",
     "What the factory FM-1 firmware does and what it does not expose; primary sources for stock features.",
     """\
The stock FM-1 firmware is M-VAVE's own: it exposes the normal synth/sequence behaviour with its own UI, notes and
MIDI start/stop. It does not answer the LOOM-8 screen reader (SR) or the LOOM Control Protocol (LCP), so in the app it
is recognised as `x0x`-class only for notes and Start/Stop (`DeviceProfile`: `FirmwareFamily.STOCK`).

For a richer assistant experience install LOOM-8 (v0.46/0.47, ideally LOOM-8 Control for LCP) or SHRUB (MIDI-only
control, wavetable synth). The app never flashes firmware from the assistant tools.
"""),
    ("firmware-update", "Firmware update",
     "How firmware is installed on the FM-1: update mode, m-bootloader, backup first, and what the app refuses to do.",
     """\
1. Take a backup first: "My FM1 → Бэкапы → Make backup" reads the full 1 MiB flash over USB; keep the `.bin` and
   `backup.json`.
2. Use the FW Hub catalog to pick the firmware and install it (m-bootloader is needed for most custom firmwares; the
   official V15 installs M-VAVE's bootloader back, the app can skip it when m-bootloader is detected).
3. After a firmware change on a phone/tablet, forget `FM-1` in Bluetooth and pair again: each firmware has its own BLE
   identity.
The assistant has no tool for flashing, installing or changing the library; it can only explain the steps.
"""),
    ("backup-recovery", "Backup and recovery",
     "Backups (full image, LOOM-8 LM8B v2 backup), restoring a .loom8 project and what recovery looks like.",
     """\
- **Full flash backup**: 1 MiB image + metadata (`BackupMeta`: fw name, sha256, flash id, chip key) via raw USB.
- **LOOM-8 backup** (LM8B v2, 24 objects: 1 settings, 2..8 slot 1, 9..15 slot 2, 16..22 slot 3, 23..24 users): a full
  backup has all three projects, presets, kits and samples; a single-project `.loom8` has only slot 1 and leaves the
  other slots/presets untouched. Restoring asks on the FM-1 (`RESTORE FROM USB?` — SEL yes, HOME no) and requires STOP.
- **Recovery**: if the unit will not start, enter update mode by powering on into the loader and reinstall firmware
  with the app or M-Flasher; the backup image restores the previous firmware.
- **SHRUB safeguards**: see the SHRUB guide appendix B (USB recovery mode, built-in safeguards).
"""),
]

FM1_ALIASES = {
    "hardware": "overview", "keys": "controls", "encoders": "controls", "buttons": "controls",
    "usb": "midi-usb", "ble": "midi-usb", "ble-midi": "midi-usb", "transport": "midi-usb",
    "stock": "stock-firmware", "x0x": "stock-firmware", "update": "firmware-update", "flashing": "firmware-update",
    "backup": "backup-recovery", "restore": "backup-recovery", "loom8-restore": "backup-recovery",
}


def build_fm1(src_dir=None):
    m = Manual("fm1", "FM-1 guide", "FM-1", "1.0", "bundled",
               "fm1-crate docs: README, SKILLS, DeviceProfile, hardware facts (authored in tools/manuals/build_manuals.py)",
               aliases=FM1_ALIASES,
               note="Hardware and stock-firmware reference for the M-VAVE FM-1, authored in-repo from the app's own docs.")
    for sid, title, summary, body in FM1_SECTIONS:
        m.add(sid, title, summary, body.strip())
    return m


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--src-dir", default=None)
    ap.add_argument("--out", default=OUT)
    a = ap.parse_args()
    manuals = [build_loom(a.src_dir), build_shrub(a.src_dir), build_fm1(a.src_dir)]
    os.makedirs(a.out, exist_ok=True)
    index = {"schema": 1, "updated": UPDATED, "manuals": []}
    for m in manuals:
        text = m.render()
        path = os.path.join(a.out, m.id + ".md")
        open(path, "w", encoding="utf-8").write(text)
        index["manuals"].append({
            "id": m.id, "title": m.title, "short": m.short, "version": m.version,
            "tier": m.tier, "file": m.id + ".md", "sections": len(m.sections),
            "bytes": len(text.encode("utf-8")),
        })
        print("%s: %d sections, %d bytes" % (m.id, len(m.sections), len(text.encode("utf-8"))))
        for sid, title, summary, _ in m.sections[:200]:
            print("   %-28s %s" % (sid, title))
    open(os.path.join(a.out, "index.json"), "w", encoding="utf-8").write(
        json.dumps(index, ensure_ascii=False, indent=2) + "\n")
    print("index:", os.path.join(a.out, "index.json"))


if __name__ == "__main__":
    main()