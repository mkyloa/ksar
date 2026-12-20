#!/bin/sh
# Build the TV launcher APK with the plain Android SDK tools (no Gradle).
#   ./build.sh                  -> build/ksar.apk (version 0.0.0-dev)
#   VERSION=1.2.0 ./build.sh    -> what CI does for a release
# Needs: JDK 17 and an Android SDK with build-tools and a platform of API 34 or newer. It looks in ANDROID_SDK_ROOT,
# ANDROID_HOME, then Homebrew's android-commandlinetools, and takes the newest build-tools and platform it finds.
set -eu
cd "$(dirname "$0")"

SDK=${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools}}
BT=${BUILD_TOOLS:-$(ls -d "$SDK"/build-tools/* | sort -V | tail -1)}
JAR=${ANDROID_JAR:-$(ls -d "$SDK"/platforms/android-* | sort -V | tail -1)/android.jar}
[ -f "$JAR" ] && [ -x "$BT/aapt2" ] || { echo "no Android SDK found under $SDK (set ANDROID_SDK_ROOT)"; exit 1; }
[ -d /opt/homebrew/opt/openjdk@17 ] && export JAVA_HOME=${JAVA_HOME:-/opt/homebrew/opt/openjdk@17}
[ -n "${JAVA_HOME:-}" ] && export PATH="$JAVA_HOME/bin:$PATH"

VERSION_NAME=${VERSION:-0.0.0-dev}
# Always increasing, so any newer build installs over an older one: 30,000,000 + minutes since 2026-01-01 (UTC).
# The offset keeps it above the old date-based codes (yyMMddHH, e.g. 26122011).
VERSION_CODE=$(( 30000000 + ($(date -u +%s) - 1767225600) / 60 ))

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
# The release key (release.keystore + release.keystore.pass, kept out of git) when it's here, so your own builds
# and GitHub's releases can update each other.
if [ -z "${KEYSTORE:-}" ] && [ -f release.keystore ] && [ -f release.keystore.pass ]; then
  KEYSTORE=release.keystore
  KEYSTORE_PASS=$(cat release.keystore.pass)
fi
KS=${KEYSTORE:-ksar.keystore}
PASS=${KEYSTORE_PASS:-android}
if [ ! -f "$KS" ]; then
  keytool -genkeypair -keystore "$KS" -storepass "$PASS" -keypass "$PASS" \
    -alias ksar -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=ksar" >/dev/null 2>&1
fi
"$BT/zipalign" -f -p 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
export KSAR_KS_PASS="$PASS" # through the environment, not the command line (which any process can read)
"$BT/apksigner" sign --ks "$KS" --ks-pass env:KSAR_KS_PASS --key-pass env:KSAR_KS_PASS \
  --out "$OUT/ksar.apk" "$OUT/aligned.apk"

ls -la "$OUT/ksar.apk" | awk '{print "built", $9, $5, "bytes, versionCode '"$VERSION_CODE"'"}'
