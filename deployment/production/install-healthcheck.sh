#!/usr/bin/env bash
# Installs the periodic health check (run as root; safe to run again):
#   sudo bash deployment/production/install-healthcheck.sh
# Copies healthcheck.sh and lib.sh to /opt/smart-museum/bin and enables smart-museum-health.timer
# (every 5 minutes). Read the latest result:  sudo cat /var/log/smart-museum/health.txt
# History of failures:                         journalctl -u smart-museum-health -p err
set -euo pipefail
. "$(dirname "$0")/lib.sh"
[ "$(id -u)" = 0 ] || die "Run as root."
bin=$BASE/bin
install -d -m 755 "$bin"
for f in healthcheck.sh lib.sh; do install -m 755 "$HERE/$f" "$bin/$f"; done
install -m 644 "$HERE/smart-museum-health.service" "$HERE/smart-museum-health.timer" /etc/systemd/system/
systemctl daemon-reload
systemctl enable --now smart-museum-health.timer
systemctl start smart-museum-health.service || true
cat /var/log/smart-museum/health.txt  # run as root by this script
