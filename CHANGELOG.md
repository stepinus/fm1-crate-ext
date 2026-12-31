# Changelog

## 0.7.0-beta.2 (31 December 2026)

Assistant reliability and LOOM-8 guidance:

- The LOOM-8 manual (wiki-derived control reference) is now embedded in the assistant system prompt, so the model knows the device layout, button/encoder/menu behaviour and LCP capabilities instead of guessing.
- The agent step budget is raised from 8 to 36 iterations; long multi-step tasks no longer die with `AIAgentMaxNumberOfIterationsReachedException`.
- LCP diagnostics: when a device answers but LCP is unavailable, the tool returns a structured reason (late HELLO, float32/int32/fw mismatch, stock firmware without LCP) plus `lcp:true/false`, and the client LCP timeout is 1200 ms. On a stock LOOM-8 v0.47 the answer is "LCP unavailable" because stock firmware does not implement LCP; the client parser is fine. Full control needs the LOOM-8 Control 0.47 firmware (fork release `stepinus/fm1-loom-control`, tag `lc-0.47-mirror-ble.1`).
- Assistant tool prompts and LCP tool guidance updated: stock-stock recipe is exactly 16 operations with `fm1_status` + `fm1_lcp_status`, toggle is a flip that reads the mask first, read-only LCP polls are exempt from the repeat guard, track map corrected (Conductor=8, AUX_PUNCH=9, AUX_FX1=10, AUX_FX2=11), `smpl` tool exposed, JSON args covered by tests.
- LOOM-8 sample bank unchanged (no audio samples bundled or attached).
- Tests: 367 jvmTest, 0 failures/errors/skipped.

## 0.7.0-beta.1 (31 December 2026)

The Assistant tab: chat with an OpenAI-compatible model (RouterAI by default) that can drive a
connected FM-1. It speaks the LOOM Control Protocol (LCP v1) for buttons, keys, encoders, MASTER
and menu navigation, reads the device state, keeps chat history and connects through the same
USB-MIDI transport as Tutor.

Samples for LOOM-8: a sample-bank client and a Samples inbox in Assistant. WAV files (or other
audio, converted to WAV on import) are staged on the phone, then written to the LOOM-8 sample bank
over the bank protocol. The sample-bank feature is included in the APK; no audio sample files are
bundled in this repository or attached to the release.

## 0.2.0 (23 December 2026)

A web version and a desktop version for Windows, Mac and Linux. They look the same and do what the Android app does: discover, preview, record, keep a
collection, and install over USB. The rules that keep an FM-1 safe are the same code on all of them.

An install that goes through the official V15 now tries again when the FM-1 is slow to answer after its restart.

Sign in to The Firmware Hub with a code by mail. Favourites are then the same in Crate and on the website, firmwares hidden there stay out
of Dig, and you can send a rating to the hub. Ratings, notes and the wishlist are never sent by themselves.

Record a preview: a video with the firmware's screen and sound, and the sound alone as WAV. Taken from the emulator itself, so no microphone.

## 0.1.0 (23 December 2026)

First release: discover with pictures, filters and orders, previews that run the firmware, wishlist, queue, collection with sync,
and installing over USB. Installing is tested against a simulated FM-1 only.
