#!/usr/bin/env bash
# M5 bootstrap orchestration for a fresh Ubuntu 24.04 server.
# Run once for the initial setup; rerun safely to verify/reapply the idempotent configuration.
set -euo pipefail
. "$(dirname "$0")/lib.sh"
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
MODE=${1:-apply}
case "$MODE" in
  preflight)
    [ -r /etc/os-release ] || die "Cannot identify the operating system."
    . /etc/os-release
    [ "${ID:-}" = ubuntu ] && [ "${VERSION_ID:-}" = 24.04 ] || die "Ubuntu 24.04 is required (found ${PRETTY_NAME:-unknown})."
    case "$(uname -m)" in x86_64|amd64) ;; *) die "x86_64/amd64 architecture is required (found $(uname -m)).";; esac
    for tool in apt-get curl openssl java systemctl findmnt ufw; do command -v "$tool" > /dev/null || die "Missing prerequisite: $tool"; done
    [ -f "$CONF/server.env" ] || die "$CONF/server.env is missing (copy server.env.example)."
    echo "M5 preflight: PASS"
    ;;
  apply)
    bash "$HERE/setup-server.sh"
    echo "M5 bootstrap applied. Run runtime-acceptance.sh; it is read-only."
    ;;
  *)
    die "Usage: m5-bootstrap.sh [preflight|apply]"
    ;;
esac
