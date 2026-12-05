#!/usr/bin/env bash
# Online SQLite backup to /opt/kboard/data/backups/kboard-YYYYmmdd-HHMMSS.db, keeping the newest 14.
set -euo pipefail
BASE="${KBOARD_HOME:-/opt/kboard}"
DB="${KBOARD_DB:-$BASE/data/kboard.db}"
DEST="${KBOARD_BACKUP_DIR:-$BASE/data/backups}"
KEEP=14

[ -f "$DB" ] || { echo "数据库不存在: $DB" >&2; exit 1; }
command -v sqlite3 >/dev/null || { echo "缺少 sqlite3（apt-get install sqlite3）" >&2; exit 1; }
umask 077
mkdir -p "$DEST"
OUT="$DEST/kboard-$(date +%Y%m%d-%H%M%S).db"
sqlite3 "$DB" ".timeout 5000" ".backup '$OUT'"
if [ "$(sqlite3 "$OUT" 'PRAGMA integrity_check;')" != "ok" ]; then
  echo "备份校验失败: $OUT" >&2
  rm -f "$OUT"
  exit 1
fi
echo "备份完成: $OUT"
# Prune: keep the newest $KEEP files.
ls -1t "$DEST"/kboard-*.db 2>/dev/null | tail -n +$((KEEP + 1)) | xargs -r rm -f --
