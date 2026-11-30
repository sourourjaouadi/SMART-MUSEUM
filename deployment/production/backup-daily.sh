#!/usr/bin/env bash
# Daily database backup, run by smart-museum-backup.timer (installed by install-backup-timer.sh).
#
#   backup-daily.sh     writes $BACKUP_DIR/smart_museum_prod-<UTC time>.archive.gz with backup-db.sh,
#                       then deletes backups older than $KEEP_DAYS days (the newest is always kept).
#
# BACKUP_DIR defaults to /srv/smart-museum/backups (the data volume, root only); KEEP_DAYS to 14.
# The files contain personal data (accounts): the directory is mode 700.
set -euo pipefail
. "$(dirname "$0")/lib.sh"
dir=${BACKUP_DIR:-/srv/smart-museum/backups}
keep=${KEEP_DAYS:-14}
[[ "$keep" =~ ^[0-9]+$ ]] && [ "$keep" -ge 1 ] || die "KEEP_DAYS must be a whole number of days, 1 or more."
umask 077
install -d -m 700 "$dir"
file="$dir/smart_museum_prod-$(date -u +%Y%m%d-%H%M%S).archive.gz"
bash "$HERE/backup-db.sh" "$file"
# Older backups are removed only after a new one has been written and checked by backup-db.sh.
find "$dir" -maxdepth 1 -type f -name 'smart_museum_prod-*.archive.gz' -mtime "+$((keep - 1))" ! -path "$file" -print -delete \
  | sed 's/^/Removed old backup: /'
echo "Backups kept: $(find "$dir" -maxdepth 1 -type f -name 'smart_museum_prod-*.archive.gz' | wc -l)"
