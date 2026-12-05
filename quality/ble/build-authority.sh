#!/usr/bin/env bash
set -euo pipefail
base=$(cd "$(dirname "$0")/../.." && pwd)
out=${1:?Pass an output directory}
app="$base/app/build/tmp/kotlin-classes/debug/com/kc/board/net"
shared="$base/shared/build/libs/shared-desktop.jar"
if ! test -f "$app/RoomAuthority.class" || ! test -f "$shared"; then
    echo "Build :app:compileDebugKotlin and :shared:desktopJar before preparing the radio host." >&2
    exit 2
fi
if [ -n "${KOTLIN_STDLIB:-}" ]; then
    stdlib=$KOTLIN_STDLIB
else
    gradle_dir=${GRADLE_HOME:-"$base/../.tooling/gradle/gradle-9.5.0"}
    jars=("$gradle_dir"/lib/kotlin-stdlib-[0-9]*.jar)
    stdlib=${jars[0]}
fi
javac=${JAVA_HOME:+"$JAVA_HOME/bin/"}javac
mkdir -p "$out/classes/com/kc/board"
cp -R "$app" "$out/classes/com/kc/board/"
cp "$shared" "$out/shared.jar"
cp "$stdlib" "$out/kotlin-stdlib.jar"
"$javac" --release 17 -cp "$out/classes:$out/shared.jar:$out/kotlin-stdlib.jar" -d "$out/classes" "$base/quality/ble/RadioAuthority.java"
