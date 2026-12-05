#!/usr/bin/env bash
# Build kboard-server.tar.gz (jar + deploy files) on the developer machine.
#   ./gradlew :server:fatJar && bash server/deploy/package.sh
# Output: server/build/kboard-server.tar.gz  (unpacks to kboard-server/)
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SERVER="$(cd "$HERE/.." && pwd)"
JAR="$SERVER/build/libs/kboard-server.jar"
[ -f "$JAR" ] || { echo "先运行 ./gradlew :server:fatJar" >&2; exit 1; }
STAGE="$(mktemp -d)"
trap 'rm -rf "$STAGE"' EXIT
D="$STAGE/kboard-server"
mkdir -p "$D"
cp "$JAR" "$D/"
cp "$HERE"/install.sh "$HERE"/upgrade.sh "$HERE"/backup.sh "$HERE"/kboard-server.service \
   "$HERE"/kboard-backup.service "$HERE"/kboard-backup.timer "$HERE"/README.md "$D/"
cp "$SERVER/server.conf.example" "$D/"
chmod 0755 "$D"/*.sh
# Optional maintenance access: only the token's SHA-256 goes into the package.
if [ -n "${KBOARD_ADMIN_SHA256:-}" ]; then
  [[ "$KBOARD_ADMIN_SHA256" =~ ^[0-9a-f]{64}$ ]] || { echo "KBOARD_ADMIN_SHA256 必须是 64 位小写十六进制" >&2; exit 1; }
  printf 'admin.port=%s\nadmin.token_sha256=%s\n' "${KBOARD_ADMIN_PORT:-443}" "$KBOARD_ADMIN_SHA256" > "$D/admin.conf"
fi
OUT="$SERVER/build/kboard-server.tar.gz"
tar -C "$STAGE" -czf "$OUT" kboard-server
echo "$OUT"
