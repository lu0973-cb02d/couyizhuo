#!/usr/bin/env bash
set -euo pipefail
project=$(cd "$(dirname "$0")/.." && pwd)
output=${1:?Pass the desired .jar output path}
sdk=${ANDROID_HOME:-"$project/../.tooling/android-sdk"}
jdk=${JAVA_HOME:-"$project/../.tooling/jdk/jdk-21.0.13.1+2"}
platform="$sdk/platforms/android-35"
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
mkdir -p "$out/classes"
libs="$platform/android.jar:$platform/uiautomator.jar:$platform/optional/android.test.base.jar"
"$jdk/bin/javac" --release 8 -classpath "$libs" -d "$out/classes" "$project/quality/TreeProbe.java"
"$jdk/bin/jar" cf "$out/classes.jar" -C "$out/classes" .
JAVA_HOME="$jdk" "$sdk/build-tools/35.0.0/d8" --min-api 23 --lib "$platform/android.jar" --lib "$platform/uiautomator.jar" \
    --lib "$platform/optional/android.test.base.jar" --output "$out/probe.jar" "$out/classes.jar"
cp "$out/probe.jar" "$output"
