#!/bin/sh
# Give ksar its Home Assistant URL and token, without the token touching the repo, your shell history or a chat.
# 1. Home Assistant › your profile › Security › Long-lived access tokens › Create token ("ksar").
#    Select the token and copy it (Home Assistant's copy button only works over https).
# 2. ./tools/push-token.sh <adb serial> <home assistant url>
#      e.g. ./tools/push-token.sh 192.168.1.50:5555 http://homeassistant.local:8123
# The token is read from the clipboard and checked against Home Assistant first. It's pushed into the app's own
# folder, and the app moves it into private storage and deletes the file as soon as it's in front.
set -eu
SERIAL=${1:?usage: push-token.sh <adb serial> <home assistant url>}
HA=${2:-${HA_URL:-}}
[ -n "$HA" ] || { echo "usage: push-token.sh <adb serial> <home assistant url>"; exit 1; }
HA=${HA%/}
case "$HA" in
  http://*|https://*) ;;
  *) HA="http://$HA" ;;
esac
case "$HA" in
  *[\"\\\ ]*) echo "that doesn't look like a URL: $HA"; exit 1 ;;
esac
PKG=io.github.mkyloa.ksar

case "$(uname)" in
  Darwin) TOKEN=$(pbpaste) ;;
  *) TOKEN=$(xclip -o -selection clipboard 2>/dev/null || wl-paste 2>/dev/null || true) ;;
esac
TOKEN=$(printf %s "$TOKEN" | tr -d '[:space:]')
case "$TOKEN" in
  eyJ*.*.*) ;;
  *) echo "clipboard doesn't look like a Home Assistant token (expected eyJ….….…)"; exit 1 ;;
esac
[ "$(printf %s "$TOKEN" | tr -cd . | wc -c | tr -d ' ')" = 2 ] || { echo "clipboard isn't a single token (expected exactly 2 dots)"; exit 1; }
# The header goes to curl on stdin, so the token never shows up in the process list.
CODE=$(printf 'Authorization: Bearer %s' "$TOKEN" | curl -s -o /dev/null -w '%{http_code}' -H @- "$HA/api/" || true)
[ "$CODE" = 200 ] || { echo "Home Assistant at $HA refused this token (HTTP $CODE)"; exit 1; }

# A network serial (ip:port) may have dropped since the last adb session: reconnect it first.
case "$SERIAL" in
  *:*) adb connect "$SERIAL" >/dev/null 2>&1 || true ;;
esac
adb -s "$SERIAL" get-state >/dev/null 2>&1 || { echo "can't reach $SERIAL over adb: is the TV on, with network debugging enabled?"; exit 1; }

TMP=$(mktemp)
trap 'rm -f "$TMP"' EXIT
printf '{"ha":"%s","token":"%s"}' "$HA" "$TOKEN" > "$TMP"
# The app's files/ folder only exists once the app has run; adb can't create it on Android 11+.
adb -s "$SERIAL" shell "am start -W -n $PKG/.HomeActivity >/dev/null; for i in 1 2 3 4 5; do [ -d /sdcard/Android/data/$PKG/files ] && break; sleep 1; done"
adb -s "$SERIAL" push "$TMP" "/sdcard/Android/data/$PKG/files/setup.json" >/dev/null
adb -s "$SERIAL" shell "am start -n $PKG/.HomeActivity" >/dev/null
echo "token pushed to $SERIAL; the top bar should show '● n on' or '○ all off' within a few seconds"
