#!/bin/sh
# Smoke test on a device or emulator: install build/ksar.apk, start it, press through ⚙, the rows, the number keys,
# ⚙ › wallpaper and an app's menu, then fail if ksar crashed or stopped. Leaves build/smoke.png. Without Home Assistant or
# Jellyfin it checks the empty states.
#   ./tools/smoke.sh [adb serial]
# SMOKE_HOME=1 also makes ksar the home screen first (CI does; on your own TV that's your call), so Home is tested too.
set -eu
cd "$(dirname "$0")/.."
A="adb${1:+ -s $1}"
PKG=io.github.mkyloa.ksar
key() { $A shell input keyevent "$@"; sleep 0.6; }
alive() { [ -n "$($A shell pidof $PKG | tr -d '\r')" ]; }

$A install -r build/ksar.apk >/dev/null
[ "${SMOKE_HOME:-}" = 1 ] && $A shell cmd role add-role-holder android.app.role.HOME $PKG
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
# ⚙ › wallpaper: the (empty) collection, the list of places to find more, and back out
key KEYCODE_0; key DPAD_CENTER; key DPAD_DOWN; key DPAD_CENTER
key DPAD_CENTER; key BACK
key DPAD_DOWN; key DPAD_CENTER; key DPAD_DOWN; key DPAD_DOWN; key BACK
key BACK; key BACK
# an app's long-press menu
key KEYCODE_9; key KEYCODE_1; key DPAD_DOWN; key --longpress DPAD_CENTER; key BACK
$A shell dumpsys activity activities | grep -m1 topResumedActivity | grep -q $PKG \
  || { echo "ksar isn't in front after the key presses:"; $A shell dumpsys activity activities | grep -m1 topResumedActivity; exit 1; }
$A exec-out screencap -p > build/smoke.png || true
key HOME
sleep 2
if [ "${SMOKE_HOME:-}" = 1 ]; then # Home must bring ksar back (a slow emulator gets 10 s)
  back=no
  for i in 1 2 3 4 5; do
    $A shell dumpsys activity activities | grep -m1 topResumedActivity | grep -q $PKG && { back=yes; break; }
    sleep 2
  done
  if [ $back = no ]; then
    echo "Home didn't bring ksar back. In front:"; $A shell dumpsys activity activities | grep -m1 topResumedActivity
    echo "home role:"; $A shell cmd role get-role-holders android.app.role.HOME
    $A exec-out screencap -p > build/smoke-home.png || true
    exit 1
  fi
fi
if $A logcat -d -b crash | grep -q "$PKG"; then
  echo "ksar crashed:"; $A logcat -d -b crash | grep -A20 "FATAL EXCEPTION" | head -40; exit 1
fi
alive || { echo "ksar stopped during the test"; exit 1; }
echo "smoke ok · screenshot in build/smoke.png"
