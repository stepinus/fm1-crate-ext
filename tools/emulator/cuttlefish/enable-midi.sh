#!/bin/bash
# Re-apply the MIDI feature config on a Cuttlefish instance (needed once per fresh
# device, because the aosp_cf_arm64_only_phone image ships without FEATURE_MIDI).
# The change lives in the guest overlayfs (/mnt/scratch) and survives adb reboot,
# cvd stop/start — but is lost on `cvd remove`/`cvd reset` or a fresh `cvd create`.
set -e
S="${1:-127.0.0.1:6520}"
adb -s "$S" root
sleep 3
adb -s "$S" remount
adb -s "$S" shell 'printf "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<permissions>\n    <feature name=\"android.software.midi\" />\n</permissions>\n" > /system/etc/permissions/android.software.midi.xml'
adb -s "$S" shell 'cat /system/etc/permissions/android.software.midi.xml'
echo "Now run: adb -s $S reboot  (overlayfs needs a reboot; then adb root again)"
