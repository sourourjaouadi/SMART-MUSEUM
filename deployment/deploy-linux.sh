#!/usr/bin/env bash
# Deploys a release built by build-linux.sh on the production server (run as root).
#
#   sudo bash deployment/deploy-linux.sh [release directory]   default: <repository>/build/release
#   sudo bash deployment/deploy-linux.sh --rollback            restore the previous release
#
# This is a thin wrapper: the deployment itself is deployment/production/deploy-wars.sh, which
# checks SHA256SUMS, deploys CORE, IAM, API, Client and Admin in that order, runs the health
# checks and restores the previous release if anything fails.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
case "${1:-}" in
  -h | --help) sed -n '2,9p' "${BASH_SOURCE[0]}"; exit 0 ;;
  --rollback) exec "$HERE/production/deploy-wars.sh" --rollback ;;
esac
release=${1:-$HERE/../build/release}
[ -d "$release" ] || { echo "ERROR: $release does not exist; run deployment/build-linux.sh first." >&2; exit 1; }
[ -f "$release/SHA256SUMS" ] || { echo "ERROR: $release/SHA256SUMS is missing; refusing an unverified release." >&2; exit 1; }
# Packages from build-linux.sh or CI also carry release-manifest.json: check it before deploying.
if [ -f "$release/release-manifest.json" ]; then bash "$HERE/verify-release.sh" "$release"; fi
exec "$HERE/production/deploy-wars.sh" "$(cd "$release" && pwd)"
