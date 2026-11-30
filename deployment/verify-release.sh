#!/usr/bin/env bash
# Verifies a release package before it is trusted. CI, deploy.yml and the server run the same checks
# (deployment/release_manifest.py verify):
#
#   deployment/verify-release.sh [options] <release directory> [expected git commit]
#
#   --expected-commit SHA   the package must have been built from this commit
#   --require-ci            the package must have been built by .github/workflows/ci.yml
#   --ci-run-id ID          ... by this GitHub Actions run          (with --require-ci)
#   --repository OWNER/NAME ... in this repository                  (with --require-ci)
#   --ref REF               ... from this ref, e.g. refs/heads/main (with --require-ci)
#   --allow-dirty           accept a build from uncommitted sources (local trials only, never deploy)
#   --allow-skipped-tests   accept SKIP_TESTS=1 builds              (local trials only, never deploy)
#
# Refused (fails closed): a missing, empty, extra, stale or tampered WAR; any unexpected file; a
# SHA256SUMS or manifest that does not match the WARs; a missing or malformed commit; a build from
# dirty sources; skipped tests; PWAs not in API mode; a CI claim that does not match the run.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
die() { printf 'verify-release: ERROR: %s\n' "$*" >&2; exit 1; }

PYTHON=
for candidate in python3 python; do
  if command -v "$candidate" > /dev/null && "$candidate" -c 'import sys; sys.exit(sys.version_info < (3, 8))' 2> /dev/null; then
    PYTHON=$candidate
    break
  fi
done
[ -n "$PYTHON" ] || die "Python 3.8+ is required (python3 or python)."

options=()
positional=()
while [ $# -gt 0 ]; do
  case "$1" in
    --expected-commit | --ci-run-id | --repository | --ref)
      [ $# -ge 2 ] || die "$1 needs a value."
      options+=("$1" "$2"); shift 2 ;;
    --require-ci | --allow-dirty | --allow-skipped-tests) options+=("$1"); shift ;;
    -h | --help) sed -n '2,18p' "${BASH_SOURCE[0]}"; exit 0 ;;
    -*) die "unknown option $1" ;;
    *) positional+=("$1"); shift ;;
  esac
done
[ ${#positional[@]} -ge 1 ] && [ ${#positional[@]} -le 2 ] \
  || die "usage: verify-release.sh [options] <release directory> [expected git commit]"
[ ${#positional[@]} -lt 2 ] || [ -z "${positional[1]}" ] || options+=(--expected-commit "${positional[1]}")

exec "$PYTHON" -I "$HERE/release_manifest.py" verify "${positional[0]}" "${options[@]+"${options[@]}"}"
