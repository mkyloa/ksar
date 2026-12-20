#!/bin/sh
# Build the TV launcher APK with the plain Android SDK tools (no Gradle).
#   ./build.sh            -> build/ksar.apk
# Needs: JDK 17 (brew install openjdk@17) and the SDK in /opt/homebrew/share/android-commandlinetools.
set -eu
cd "$(dirname "$0")"

SDK=${ANDROID_SDK_ROOT:-/opt/homebrew/share/android-commandlinetools}
BT=$SDK/build-tools/36.0.0
JAR=$SDK/platforms/android-37.0/android.jar
export JAVA_HOME=${JAVA_HOME:-/opt/homebrew/opt/openjdk@17}
export PATH="$JAVA_HOME/bin:$PATH"

VERSION_NAME=0.1.0
VERSION_CODE=$(date +%y%m%d%H)   # e.g. 26112714, always increasing

OUT=build
rm -rf "$OUT"
mkdir -p "$OUT/res" "$OUT/gen" "$OUT/classes" "$OUT/dex"

# 1. resources + manifest
"$BT/aapt2" compile --dir res -o "$OUT/res/res.zip"
"$BT/aapt2" link -o "$OUT/unsigned.apk" -I "$JAR" \
  --manifest AndroidManifest.xml -A assets --java "$OUT/gen" \
  --min-sdk-version 34 --target-sdk-version 34 \
  --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" \
  "$OUT/res/res.zip"

# 2. java -> classes -> dex
find src "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
javac -source 17 -target 17 -Xlint:-options -encoding UTF-8 \
  -classpath "$JAR" -d "$OUT/classes" @"$OUT/sources.txt"
"$BT/d8" --release --min-api 34 --lib "$JAR" --output "$OUT/dex" \
  $(find "$OUT/classes" -name '*.class')
(cd "$OUT/dex" && zip -q -u ../unsigned.apk classes.dex)

# 3. align + sign. The key is never committed. Without one, a local key is created with a throwaway password:
#    fine for your own TV. For APKs you publish, use your own: KEYSTORE=… KEYSTORE_PASS=… ./build.sh
KS=${KEYSTORE:-ksar.keystore}
PASS=${KEYSTORE_PASS:-android}
if [ ! -f "$KS" ]; then
  keytool -genkeypair -keystore "$KS" -storepass "$PASS" -keypass "$PASS" \
    -alias ksar -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=ksar" >/dev/null 2>&1
fi
"$BT/zipalign" -f -p 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
"$BT/apksigner" sign --ks "$KS" --ks-pass "pass:$PASS" --key-pass "pass:$PASS" \
  --out "$OUT/ksar.apk" "$OUT/aligned.apk"

ls -la "$OUT/ksar.apk" | awk '{print "built", $9, $5, "bytes, versionCode '"$VERSION_CODE"'"}'
