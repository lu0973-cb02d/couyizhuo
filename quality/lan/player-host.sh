#!/usr/bin/env bash
# Run an ordinary LAN room in its own Android process while a player controls the release app.
set -euo pipefail
mode=${1:-}
serial=${2:-}
adb_bin=${ADB:-adb}
package=com.kc.board.qa.playerhost
if [[ -z $serial || ($mode != start && $mode != stop) ]]; then
    echo "Usage: $0 start SERIAL PLAYER_HOST.apk OUTPUT_DIR | $0 stop SERIAL" >&2
    exit 2
fi
if [[ $mode == stop ]]; then
    "$adb_bin" -s "$serial" shell am force-stop "$package"
    exit
fi
[[ $# == 4 ]] || { echo "Starting requires a player host APK and an output directory" >&2; exit 2; }
apk=$3
out=$4
think_ms=${PLAYER_THINK_MS:-5000}
if ! [[ $think_ms =~ ^[0-9]{1,5}$ ]] || (( 10#$think_ms > 30000 )); then
    echo "PLAYER_THINK_MS must be an integer from 0 to 30000" >&2
    exit 2
fi
mkdir -p "$out"
out=$(cd "$out" && pwd)
if [[ -s $out/invitation.txt ]] && "$adb_bin" -s "$serial" shell pidof "$package" >/dev/null 2>&1; then
    cat "$out/invitation.txt"
    exit
fi
if [[ -s $out/host.txt ]]; then
    mv "$out/host.txt" "$out/host-$(date -u +%Y%m%dT%H%M%SZ).txt"
fi
rm -f "$out/invitation.txt"
"$adb_bin" -s "$serial" install -r -t "$apk" > "$out/installation.txt"
nohup "$adb_bin" -s "$serial" shell am instrument -w -r -e player true -e thinkMs "$think_ms" \
    "$package/com.kc.board.net.LanPeerCheck" < /dev/null > "$out/host.txt" 2>&1 &
peer_pid=$!
for _ in {1..75}; do
    if rg -q 'PLAYER_LOCAL_LINK kboard://' "$out/host.txt"; then break; fi
    if ! kill -0 "$peer_pid" 2>/dev/null; then cat "$out/host.txt"; exit 1; fi
    sleep 1
done
if ! rg -q 'PLAYER_LOCAL_LINK kboard://' "$out/host.txt"; then
    "$adb_bin" -s "$serial" shell am force-stop "$package"
    tail -25 "$out/host.txt"
    exit 1
fi
awk '
    /stream=PLAYER_CODE /       { print "房间码 " $NF }
    /stream=PLAYER_INVITE /     { print "附近棋桌邀请 " $NF }
    /stream=PLAYER_LAN_LINK /   { print "同一局域网的邀请 " $NF }
    /stream=PLAYER_LOCAL_LINK / { print "同一设备的邀请 " $NF }
' "$out/host.txt" > "$out/invitation.txt"
cat "$out/invitation.txt"
echo "Room transcript: $out/host.txt"
