#!/bin/sh
# ksar's plain-JVM checks (tests/): the pure logic, no device needed. Uses the same SDK lookup as build.sh.
set -eu
cd "$(dirname "$0")/.."
SDK=${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools}}
JAR=${ANDROID_JAR:-$(ls -d "$SDK"/platforms/android-* | sort -V | tail -1)/android.jar}
[ -d /opt/homebrew/opt/openjdk@17 ] && export JAVA_HOME=${JAVA_HOME:-/opt/homebrew/opt/openjdk@17}
[ -n "${JAVA_HOME:-}" ] && export PATH="$JAVA_HOME/bin:$PATH"
OUT=build/tests
rm -rf "$OUT" && mkdir -p "$OUT"
# R.java comes from the resources: a stand-in is enough for these checks
mkdir -p "$OUT/gen/io/github/mkyloa/ksar"
printf 'package io.github.mkyloa.ksar;\npublic final class R { public static final class drawable { public static final int mark = 0; } }\n' \
  > "$OUT/gen/io/github/mkyloa/ksar/R.java"
javac -source 17 -target 17 -Xlint:-options -nowarn -encoding UTF-8 -classpath "$JAR" -d "$OUT" \
  $(find src tests "$OUT/gen" -name '*.java') 2>&1 | grep -v '^Note:' || true
java -cp "$OUT:$JAR" io.github.mkyloa.ksar.Tests
