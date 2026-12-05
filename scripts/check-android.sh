#!/bin/sh
# Build from a standard Android SDK, or use the toolchain beside this checkout.
set -eu
project=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
workspace=$(dirname "$project")
tools="$workspace/.tooling"
if [ -z "${JAVA_HOME:-}" ] && [ -x "$tools/jdk/jdk-21.0.13.1+2/bin/java" ]; then
    export JAVA_HOME="$tools/jdk/jdk-21.0.13.1+2"
fi
if [ -z "${ANDROID_HOME:-}" ] && [ -d "$tools/android-sdk" ]; then
    export ANDROID_HOME="$tools/android-sdk"
fi
if [ -z "${KBOARD_DEBUG_KEYSTORE:-}" ] && [ -f "$tools/signing/kboard-test.keystore" ]; then
    export KBOARD_DEBUG_KEYSTORE="$tools/signing/kboard-test.keystore"
fi
gradle="$project/gradlew"
if [ -x "$tools/gradle/gradle-9.5.0/bin/gradle" ]; then
    gradle="$tools/gradle/gradle-9.5.0/bin/gradle"
elif [ -n "${GRADLE_HOME:-}" ] && [ -x "$GRADLE_HOME/bin/gradle" ]; then
    gradle="$GRADLE_HOME/bin/gradle"
fi
if [ "${1:-}" = --release ]; then
    shift
    if [ -z "${KBOARD_TEST_RELEASE_KEYSTORE:-}" ] && [ -f "$tools/signing/kboard-test.keystore" ]; then
        export KBOARD_TEST_RELEASE_KEYSTORE="$tools/signing/kboard-test.keystore"
    fi
    set -- "$@" :app:assembleRelease
fi
exec "$gradle" -p "$project" --max-workers=2 "$@" \
    :shared:desktopTest :shared:testDebugUnitTest :app:testDebugUnitTest \
    :app:assembleDebug :app:assembleDebugAndroidTest
