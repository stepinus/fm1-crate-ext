Fixtures for ScreenMirrorStreamTest (fm1-base mirror decoder).

stream.syx.gz and screen.bin.gz were recorded with fm1-base's own device stand:
  cd loom8-research/fm1-loom/base
  cc -std=c99 -O2 -I../app/build/gen -o mirror_test tests/mirror_test.c
  mkdir -p out && ./mirror_test --out out
  node tests/mirror_test.mjs out

The stand runs device/mirror.c against a fake panel: a screen drawn, partly drawn again, a ring too small
(some frames dropped), SEL held with keys 5 and 9, K1 +3, PRESETS -2, K2 +4, MASTER 3000, PLAY lit,
SEL dim, key 12 dim, then everything let go, and two remote requests answered.
stream.syx is the F0..F7 messages the device sent; screen.bin is the 240x240 RGB565 screen (high byte
first) the device had at the end of the session (115200 bytes).

Only the two formats are gzipped to keep the repository small; ScreenMirrorStreamTest reads them through
GZIPInputStream.