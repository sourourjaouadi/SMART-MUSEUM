#!/usr/bin/env bash
# Tests backup-daily.sh with a stub backup-db.sh (no Docker): a new backup is written, backups older
# than KEEP_DAYS are removed, recent ones and unrelated files are kept, a failed backup removes nothing.
set -uo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
WORK=$(mktemp -d)
trap 'rm -rf -- "${WORK:?}"' EXIT
passed=0; failed=0
pt() { passed=$((passed + 1)); printf 'PASS  %s\n' "$1"; }
ft() { failed=$((failed + 1)); printf 'FAIL  %s\n' "$1"; }

mkdir -p "$WORK/scripts" "$WORK/backups"
cp "$HERE/production/backup-daily.sh" "$HERE/production/lib.sh" "$WORK/scripts/"
cat > "$WORK/scripts/backup-db.sh" << 'STUB'
#!/usr/bin/env bash
[ -z "${STUB_FAIL:-}" ] || { echo "stub: backup failed" >&2; exit 1; }
echo data | gzip > "$1"
STUB
export BACKUP_DIR="$WORK/backups" KEEP_DAYS=14
old="$BACKUP_DIR/smart_museum_prod-20260101-000000.archive.gz"
recent="$BACKUP_DIR/smart_museum_prod-20261125-000000.archive.gz"
other="$BACKUP_DIR/notes.txt"
reset() { touch "$old" "$recent" "$other"; touch -d '20 days ago' "$old"; touch -d '3 days ago' "$recent"; }
count() { find "$BACKUP_DIR" -name 'smart_museum_prod-*.archive.gz' | wc -l; }

reset
if bash "$WORK/scripts/backup-daily.sh" > "$WORK/out" 2>&1; then pt "daily backup runs"; else ft "daily backup runs"; cat "$WORK/out"; fi
[ ! -e "$old" ] && pt "backup older than KEEP_DAYS removed" || ft "backup older than KEEP_DAYS removed"
[ -e "$recent" ] && pt "recent backup kept" || ft "recent backup kept"
[ -e "$other" ] && pt "unrelated file kept" || ft "unrelated file kept"
[ "$(count)" = 2 ] && pt "new backup written" || ft "new backup written ($(count) backups)"
[ "$(stat -c %a "$BACKUP_DIR")" = 700 ] && pt "backup directory is mode 700" || ft "backup directory is mode 700"

reset
STUB_FAIL=1 bash "$WORK/scripts/backup-daily.sh" > "$WORK/out" 2>&1
[ $? -ne 0 ] && [ -e "$old" ] && pt "failed backup: error and nothing removed" || ft "failed backup: error and nothing removed"
KEEP_DAYS=0 bash "$WORK/scripts/backup-daily.sh" > "$WORK/out" 2>&1
[ $? -ne 0 ] && pt "KEEP_DAYS=0 refused" || ft "KEEP_DAYS=0 refused"

printf '%d passed, %d failed\n' "$passed" "$failed"
[ "$failed" -eq 0 ]
