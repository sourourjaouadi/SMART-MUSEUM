#!/usr/bin/env bash
# Deploys a verified release on the production server (run as root).
#
#   sudo bash deployment/deploy-linux.sh <release directory> [--expected-commit SHA]
#   sudo bash deployment/deploy-linux.sh --allow-local <release directory>   clean local build of build-linux.sh
#   sudo bash deployment/deploy-linux.sh --rollback                           restore the previous release
#
# The release must pass deployment/verify-release.sh: the five WARs, SHA256SUMS and a version 2
# release-manifest.json, built by CI (.github/workflows/ci.yml) from committed sources with tests.
# --allow-local also accepts a build-linux.sh package made outside CI, still only from committed
# sources (source_dirty=false) with tests. Dirty or test-skipped builds are always refused.
#
# The deployment itself is deployment/production/deploy-wars.sh: CORE, IAM, API, Client, Admin in
# that order, health checks, and automatic restore of the previous release if anything fails.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
die() { echo "ERROR: $*" >&2; exit 1; }

require_ci=(--require-ci)
expected=()
release=
while [ $# -gt 0 ]; do
  case "$1" in
    -h | --help) sed -n '2,14p' "${BASH_SOURCE[0]}"; exit 0 ;;
    --rollback) exec bash "$HERE/production/deploy-wars.sh" --rollback ;;
    --allow-local) require_ci=(); shift ;;
    --expected-commit) [ $# -ge 2 ] || die "--expected-commit needs a value."; expected=(--expected-commit "$2"); shift 2 ;;
    -*) die "unknown option $1" ;;
    *) [ -z "$release" ] || die "only one release directory"; release=$1; shift ;;
  esac
done
[ -n "$release" ] || die "usage: deploy-linux.sh <release directory> (see --help)"
[ -d "$release" ] || die "$release does not exist."
release=$(cd "$release" && pwd)

# Fails closed: a missing manifest, dirty sources, skipped tests or a non-CI build stop here.
bash "$HERE/verify-release.sh" "${require_ci[@]+"${require_ci[@]}"}" "${expected[@]+"${expected[@]}"}" "$release" \
  || die "$release failed verification; nothing was deployed."
exec bash "$HERE/production/deploy-wars.sh" "$release"
