#!/usr/bin/env bash
set -euo pipefail

project=$(cd "$(dirname "$0")/.." && pwd)
compiled=$(mktemp -d)
trap 'rm -rf "$compiled"' EXIT

mapfile -d '' sources < <(find "$project/shared/src/commonMain/kotlin" -type f -name '*.kt' -print0)
main=board.audit.BoardAuditKt
extra_classpath=""
arguments=()
if [[ "${1:-}" == "--rooms" || "${1:-}" == "--player-records" ]]; then
    room_code="$project/app/src/main/java/com/kc/board/net"
    sources+=("$room_code/RoomModel.kt" "$room_code/RoomWire.kt" "$room_code/RoomAuthority.kt" "$room_code/ComputerPace.kt" "$room_code/RoomDirectory.kt"
              "$room_code/Avatars.kt" "$room_code/RoomIdentity.kt" "$project/quality/RoomAudit.kt")
    main=com.kc.board.net.RoomAuditKt
    if [[ $1 == --player-records ]]; then arguments=("$@"); fi
elif [[ "${1:-}" == "--room-sounds" ]]; then
    sources+=("$project/app/src/main/java/com/kc/board/net/RoomModel.kt"
              "$project/app/src/main/java/com/kc/board/ui/RoomSoundChanges.kt" "$project/quality/RoomSoundAudit.kt")
    main=com.kc.board.ui.RoomSoundAuditKt
elif [[ "${1:-}" == "--invites" ]]; then
    sources+=("$project/app/src/main/java/com/kc/board/net/RoomModel.kt"
              "$project/app/src/main/java/com/kc/board/net/LanEndpoint.kt"
              "$project/app/src/main/java/com/kc/board/ui/RoomQrCodec.kt" "$project/quality/RoomInviteAudit.kt")
    main=com.kc.board.ui.RoomInviteAuditKt
    extra_classpath=":$project/app/libs/zxing-core-3.5.3.jar"
    shift
    arguments=("$@")
else
    sources+=("$project/quality/BoardAudit.kt")
fi

if command -v kotlinc >/dev/null && command -v kotlin >/dev/null; then
    kotlinc "${sources[@]}" -classpath "${extra_classpath#:}" -d "$compiled/classes"
    kotlin -classpath "$compiled/classes$extra_classpath" "$main" "${arguments[@]}"
    exit
fi

gradle_dir=${GRADLE_HOME:-"$project/../.tooling/gradle/gradle-9.5.0"}
java_cmd=java
if [[ -n "${JAVA_HOME:-}" ]]; then
    java_cmd="$JAVA_HOME/bin/java"
elif [[ -x "$project/../.tooling/jdk/jdk-21.0.13.1+2/bin/java" ]]; then
    java_cmd="$project/../.tooling/jdk/jdk-21.0.13.1+2/bin/java"
fi
standard=("$gradle_dir"/lib/kotlin-stdlib-[0-9]*.jar)
[[ -f "${standard[0]}" ]] || { echo 'Install Kotlin CLI, or set GRADLE_HOME to a Gradle distribution with the embedded Kotlin compiler.' >&2; exit 2; }
"$java_cmd" -Xmx512m -cp "$gradle_dir/lib/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
    -no-stdlib -no-reflect -classpath "${standard[0]}$extra_classpath" -d "$compiled/classes" "${sources[@]}"
"$java_cmd" -Xmx384m -cp "$compiled/classes:${standard[0]}$extra_classpath" "$main" "${arguments[@]}"
