#!/bin/sh
# Smoke test on a device or emulator: install build/ksar.apk, start it, press through ⚙, the rows, the number keys
# and an app's menu, then fail if ksar crashed or stopped. Leaves build/smoke.png. Without Home Assistant or
# Jellyfin it checks the empty states.
#   ./tools/smoke.sh [adb serial]
set -eu
cd "$(dirname "$0")/.."
A="adb${1:+ -s $1}"
PKG=io.github.mkyloa.ksar
key() { $A shell input keyevent "$@"; sleep 0.6; }
alive() { [ -n "$($A shell pidof $PKG | tr -d '\r')" ]; }

$A install -r build/ksar.apk >/dev/null
$A logcat -c
$A shell am start -W -n $PKG/.HomeActivity >/dev/null
sleep 6
alive || { echo "ksar isn't running after start"; exit 1; }

# the home screen: rows and number keys
for k in DPAD_DOWN DPAD_DOWN DPAD_RIGHT DPAD_UP DPAD_LEFT KEYCODE_1 KEYCODE_2 KEYCODE_3 DPAD_DOWN; do key $k; done
# ⚙: open it, walk down every line, come back
key KEYCODE_0; key DPAD_CENTER
for i in $(seq 1 30); do key DPAD_DOWN; done
key BACK
# ⚙ › about, ⚙ › rows (open and back)
key KEYCODE_0; key DPAD_CENTER; key DPAD_CENTER; key BACK; key BACK
# an app's long-press menu
key KEYCODE_9; key KEYCODE_1; key DPAD_DOWN; key --longpress DPAD_CENTER; key BACK
key HOME
sleep 2

$A exec-out screencap -p > build/smoke.png || true
if $A logcat -d -b crash | grep -q "$PKG"; then
  echo "ksar crashed:"; $A logcat -d -b crash | grep -A20 "FATAL EXCEPTION" | head -40; exit 1
fi
alive || { echo "ksar stopped during the test"; exit 1; }
echo "smoke ok · screenshot in build/smoke.png"
