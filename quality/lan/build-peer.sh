#!/usr/bin/env bash
set -euo pipefail
project=$(cd "$(dirname "$0")/../.." && pwd)
out=${1:?Pass an output directory for the standalone Android QA peer}
mode=${2:-audit}
case "$mode" in audit|player|checks) ;; *) echo 'Choose audit, player or checks' >&2; exit 2 ;; esac
mkdir -p "$out"
out=$(cd "$out" && pwd)
temp=$(mktemp -d)
trap 'rm -rf "$temp"' EXIT
sdk=${ANDROID_HOME:-"$project/../.tooling/android-sdk"}
jdk=${JAVA_HOME:-"$project/../.tooling/jdk/jdk-21.0.13.1+2"}
bt=${ANDROID_BUILD_TOOLS:-"$sdk/build-tools/35.0.0"}
android="$sdk/platforms/android-36/android.jar"
build_project=${KBOARD_BUILT_PROJECT:-"$project"}
app="$build_project/app/build/outputs/apk/debug/app-debug.apk"
classes="$build_project/app/build/tmp/kotlin-classes/debug"
shared="$build_project/shared/build/libs/shared-desktop.jar"
gradle_dir=${GRADLE_HOME:-"$project/../.tooling/gradle/gradle-9.5.0"}
libs=("$gradle_dir"/lib/kotlin-stdlib-[0-9]*.jar)
stdlib=${KOTLIN_STDLIB:-"${libs[0]}"}
if ! test -f "$app" || ! test -f "$shared"; then
    echo "Build :app:assembleDebug and :shared:desktopJar before packaging the QA peer." >&2
    exit 2
fi
fixture=LanPeerCheck
if [[ $mode == checks ]]; then fixture=DirectChecks; fi
mkdir "$temp/classes" "$temp/dex"
"$jdk/bin/javac" --release 17 -cp "$android:$classes:$shared:$stdlib" -d "$temp/classes" "$project/quality/lan/$fixture.java"
"$jdk/bin/jar" cf "$temp/test.jar" -C "$temp/classes" .
JAVA_HOME="$jdk" "$bt/d8" --min-api 23 --lib "$android" --classpath "$classes" --classpath "$shared" --classpath "$stdlib" \
    --output "$temp/dex" "$temp/test.jar"
manifest="$project/quality/lan/AndroidManifest.xml"
if [[ $mode == checks ]]; then
    sed -e 's/com.kc.board.qa.peer/com.kc.board.qa.roomchecks/g' -e 's/LanPeerCheck/DirectChecks/g' "$manifest" > "$temp/AndroidManifest.xml"
    manifest="$temp/AndroidManifest.xml"
elif [[ $mode == player ]]; then
    sed 's/com\.kc\.board\.qa\.peer/com.kc.board.qa.playerhost/g' "$manifest" > "$temp/AndroidManifest.xml"
    manifest="$temp/AndroidManifest.xml"
fi
"$bt/aapt2" link -I "$android" --manifest "$manifest" -o "$temp/unsigned.apk"
python3 - "$app" "$temp/unsigned.apk" "$temp/dex/classes.dex" <<'PY'
import re, sys, zipfile
with zipfile.ZipFile(sys.argv[1]) as original, zipfile.ZipFile(sys.argv[2], 'a', zipfile.ZIP_DEFLATED) as fixture:
    names = {n: int(m[1] or 1) for n in original.namelist() if (m := re.fullmatch(r'classes([2-9]|[1-9][0-9]+)?\.dex', n))}
    for name in names:
        fixture.writestr(name, original.read(name))
    fixture.write(sys.argv[3], f'classes{max(names.values()) + 1}.dex')
PY
"$bt/zipalign" -P 16 -f 4 "$temp/unsigned.apk" "$temp/aligned.apk"
if ! test -f "$out/qa-peer.jks"; then
    "$jdk/bin/keytool" -genkeypair -keystore "$out/qa-peer.jks" -alias peer -keyalg RSA -keysize 2048 \
        -dname 'CN=Independent Android QA Peer' -validity 5000 -storepass android -keypass android >/dev/null 2>&1
fi
JAVA_HOME="$jdk" "$bt/apksigner" sign --min-sdk-version 23 --ks "$out/qa-peer.jks" --ks-pass pass:android \
    --key-pass pass:android --out "$out/peer.apk" "$temp/aligned.apk"
JAVA_HOME="$jdk" "$bt/apksigner" verify "$out/peer.apk"
sha256sum "$out/peer.apk"
