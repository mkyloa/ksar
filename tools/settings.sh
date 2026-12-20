#!/bin/sh
# Save ksar's settings (favourites, rows, hidden apps, look) to a file, or put them back after a reinstall.
#   ./tools/settings.sh <adb serial> save    [file]     default file: ksar-settings.json
#   ./tools/settings.sh <adb serial> restore [file]
# The Home Assistant token is never in the file: push it again with push-token.sh.
set -eu
SERIAL=${1:?usage: settings.sh <adb serial> save|restore [file]}
CMD=${2:?usage: settings.sh <adb serial> save|restore [file]}
FILE=${3:-ksar-settings.json}
PKG=io.github.mkyloa.ksar
DIR=/sdcard/Android/data/$PKG/files

case "$SERIAL" in
  *:*) adb connect "$SERIAL" >/dev/null 2>&1 || true ;;
esac
adb -s "$SERIAL" get-state >/dev/null 2>&1 || { echo "can't reach $SERIAL over adb: is the TV on, with network debugging enabled?"; exit 1; }

case "$CMD" in
  save)
    adb -s "$SERIAL" pull "$DIR/settings.json" "$FILE" >/dev/null 2>&1 \
      || { echo "no settings on the TV yet: change any setting in ksar once, then try again"; exit 1; }
    echo "saved to $FILE"
    ;;
  restore)
    [ -f "$FILE" ] || { echo "$FILE not found"; exit 1; }
    # The app's files/ folder only exists once the app has run; adb can't create it on Android 11+.
    adb -s "$SERIAL" shell "am start -W -n $PKG/.HomeActivity >/dev/null; for i in 1 2 3 4 5; do [ -d $DIR ] && break; sleep 1; done"
    adb -s "$SERIAL" push "$FILE" "$DIR/restore.json" >/dev/null
    adb -s "$SERIAL" shell "am start -n $PKG/.HomeActivity" >/dev/null 2>&1
    echo "pushed $FILE; ksar applies it as it opens (a file it can't read is ignored)"
    ;;
  *) echo "usage: settings.sh <adb serial> save|restore [file]"; exit 1 ;;
esac
