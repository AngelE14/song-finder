#!/usr/bin/env bash
# Installs and starts the APK on the running emulator and fails when the app does not stay alive.
set -euo pipefail
apk=$1 app=de.songfinder.app
mkdir -p smoke
trap 'adb exec-out screencap -p > smoke/screenshot.png || true; adb logcat -d > smoke/logcat.txt || true' EXIT

adb install -r "$apk"
adb logcat -c || true # sometimes busy; the app was not running before anyway
adb shell am start -W -n "$app/.MainActivity"
sleep 10
adb logcat -d > smoke/logcat.txt
# Other apps of the emulator image crash now and then, so look for ours.
if grep -A 1 "FATAL EXCEPTION" smoke/logcat.txt | grep -F "Process: $app,"; then
  grep -A 40 "FATAL EXCEPTION" smoke/logcat.txt; echo "::error::App crashed"; exit 1
fi
adb shell pidof "$app" || { echo "::error::App is not running"; exit 1; }
