#!/usr/bin/env bash
# Health checks of a running production server (run as root; nothing is deployed or changed):
# API /api/health and the five virtual hosts through WildFly, CORE and IAM over internal HTTPS
# with the internal certificate.
#
#   sudo bash deployment/health-linux.sh
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
case "${1:-}" in -h | --help) sed -n '2,6p' "${BASH_SOURCE[0]}"; exit 0 ;; esac
exec "$HERE/production/deploy-wars.sh" --check
