#!/usr/bin/env bash
# Replace the server jar and restart. The previous jar is kept as kboard-server.jar.prev for rollback.
#   upgrade.sh <new-kboard-server.jar>     upgrade
#   upgrade.sh --rollback                  go back to the previous jar
set -euo pipefail
BASE=/opt/kboard
JAR="$BASE/kboard-server.jar"
PREV="$BASE/kboard-server.jar.prev"

if [ "$(id -u)" -ne 0 ]; then
  exec sudo -E bash "$0" "$@"
fi

if [ "${1:-}" = "--rollback" ]; then
  [ -f "$PREV" ] || { echo "没有可回滚的旧版本" >&2; exit 1; }
  mv -f "$PREV" "$JAR"
else
  NEW="${1:-}"
  [ -f "$NEW" ] || { echo "用法: upgrade.sh <新的 kboard-server.jar> | --rollback" >&2; exit 1; }
  if [ -x "$BASE/backup.sh" ]; then
    runuser -u kboard -- "$BASE/backup.sh" || echo "（备份失败，继续升级）"
  fi
  [ -f "$JAR" ] && cp -f "$JAR" "$PREV"
  install -m 0644 -o root -g kboard "$NEW" "$JAR.new"
  mv -f "$JAR.new" "$JAR"
fi
systemctl restart kboard-server
sleep 4
if systemctl is-active --quiet kboard-server; then
  echo "服务已重启并在运行"
else
  echo "服务未能启动，请查看 journalctl -u kboard-server -e；可用 upgrade.sh --rollback 回滚" >&2
  exit 1
fi
