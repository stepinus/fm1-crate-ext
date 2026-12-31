# Changelog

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
