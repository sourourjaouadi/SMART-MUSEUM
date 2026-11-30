#!/usr/bin/env bash
# Installs the daily database backup (run as root; safe to run again):
#   sudo bash deployment/production/install-backup-timer.sh
# Copies backup-daily.sh, backup-db.sh and lib.sh to /opt/smart-museum/bin, so the backup does not
# depend on a checkout in a home directory, then enables smart-museum-backup.timer (02:30 UTC).
# Check:  systemctl list-timers smart-museum-backup.timer
# Now:    sudo systemctl start smart-museum-backup.service && journalctl -u smart-museum-backup -n 20
set -euo pipefail
. "$(dirname "$0")/lib.sh"
[ "$(id -u)" = 0 ] || die "Run as root."
bin=$BASE/bin
install -d -m 755 "$bin"
for f in backup-daily.sh backup-db.sh lib.sh; do install -m 755 "$HERE/$f" "$bin/$f"; done
install -m 644 "$HERE/smart-museum-backup.service" "$HERE/smart-museum-backup.timer" /etc/systemd/system/
systemctl daemon-reload
systemctl enable --now smart-museum-backup.timer
systemctl list-timers --no-pager smart-museum-backup.timer
