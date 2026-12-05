#!/usr/bin/env bash
# Run on an Android test device. The release UI and the reference host use different installed processes.
set -euo pipefail
if [[ $# != 5 ]]; then
    echo "Usage: $0 ANDROID_SERIAL APP.apk PEER.apk TREE_PROBE.jar RESULTS_DIR" >&2
    exit 2
fi
serial=$1
app_apk=$2
peer_apk=$3
tree_probe=$4
output=$5
quality=$(cd "$(dirname "$0")" && pwd)
adb_bin=${ADB:-adb}
run_adb() { "$adb_bin" -s "$serial" "$@"; }
mkdir -p "$output"
install_exact() {
    local package=$1 apk=$2 path expected
    expected=$(sha256sum "$apk" | cut -d' ' -f1)
    path=$(run_adb shell pm path "$package" | tr -d '\r' | sed -n '1s/^package://p') || path=
    if [[ -n $path ]] && run_adb shell sha256sum "$path" | rg -q "^$expected "; then
        return
    fi
    run_adb install -r -t "$apk"
}
install_exact com.kc.board.android "$app_apk"
install_exact com.kc.board.qa.peer "$peer_apk"
read -r code instance < <(python3 -c 'import secrets; print(f"{secrets.randbelow(10000):04d}", secrets.token_hex(7))')
installed=$(run_adb shell pm path com.kc.board.android | tr -d '\r' | sed -n '1s/^package://p')
expected=$(sha256sum "$app_apk" | cut -d' ' -f1)
run_adb shell sha256sum "$installed" | tee "$output/installed-sha256.txt" | rg -q "$expected"
run_adb shell input keyevent KEYCODE_WAKEUP
run_adb shell wm dismiss-keyguard
run_adb shell am force-stop com.kc.board.android
run_adb shell am force-stop com.kc.board.qa.peer
started=$(run_adb shell date +%s | tr -d '\r')
entry=${INVITATION_ENTRY:-code}
fixture_options=()
case $entry in
    code|link) marker=QA_INVITE ;;
    direct) marker=QA_DIRECT; fixture_options=(-e direct true) ;;
    address) marker=QA_ADDRESS; fixture_options=(-e direct true) ;;
    *) echo "INVITATION_ENTRY must be code, link, direct, or address" >&2; exit 2 ;;
esac
run_adb shell am instrument -w -r -e code "$code" -e instance "$instance" "${fixture_options[@]}" \
    com.kc.board.qa.peer/com.kc.board.net.LanPeerCheck > "$output/reference-host.txt" 2>&1 &
peer_pid=$!
cleanup_peer() {
    run_adb shell am force-stop com.kc.board.qa.peer >/dev/null 2>&1 || true
    wait "$peer_pid" 2>/dev/null || true
}
trap cleanup_peer EXIT
for _ in {1..60}; do
    if rg -q "$marker " "$output/reference-host.txt"; then break; fi
    if ! kill -0 "$peer_pid" 2>/dev/null; then cat "$output/reference-host.txt"; exit 1; fi
    sleep 1
done
rg "$marker " "$output/reference-host.txt"
invitation=()
if [[ $entry != code ]]; then
    uri=$(sed -n "s/.*$marker \\(kboard:[^[:space:]]*\\).*/\\1/p" "$output/reference-host.txt" | head -1)
    test -n "$uri"
    invitation=(--invite-uri "$uri")
fi
if [[ ${CHECK_TURN_CONTROLS:-0} == 1 ]]; then
    invitation+=(--check-turn-controls)
fi
if [[ ${CHECK_ROOM_NAVIGATION:-1} == 1 ]]; then
    invitation+=(--check-room-navigation)
fi
python3 -Bu "$quality/rooms-device.py" --host "$serial" --adb "$adb_bin" --join-code "$code" \
    "${invitation[@]}" --tree-probe "$tree_probe" --artifacts "$output" > "$output/guest.txt" 2>&1 || {
        cat "$output/guest.txt"
        tail -24 "$output/reference-host.txt"
        exit 1
    }
cat "$output/guest.txt"
for _ in {1..95}; do
    if ! kill -0 "$peer_pid" 2>/dev/null; then break; fi
    sleep 1
done
rg 'QA_BLACK|QA_WHITE|QA_WINNER|QA_CONTINUITY|QA_INVITE|QA_DIRECT|QA_ADDRESS|PASS independent' "$output/reference-host.txt"
for expected_event in QA_BLACK QA_WHITE 'QA_WINNER.*0' 'QA_CONTINUITY admissions=1 explicit_departure=true' 'PASS independent Android LAN host'; do
    rg -q "$expected_event" "$output/reference-host.txt"
done
test "$(rg -c 'QA_GUEST joined by production' "$output/reference-host.txt")" = 1
run_adb logcat -b crash -d -T "$started.000" > "$output/crash.txt"
