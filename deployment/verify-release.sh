#!/usr/bin/env bash
# Verifies a release package before it is trusted (CI, deploy.yml and the server use the same checks).
#
#   deployment/verify-release.sh <release directory> [expected git commit]
#
# The package is the output of build-linux.sh (CI artifact smart-museum-ci-<run id>):
# exactly five non-empty WARs, SHA256SUMS listing exactly them, and release-manifest.json with the
# same sizes and SHA-256, PWAs in API mode, tests not skipped and, if given, the expected commit.
set -euo pipefail
die() { printf 'verify-release: ERROR: %s\n' "$*" >&2; exit 1; }
dir=${1:?usage: verify-release.sh <release directory> [expected git commit]}
expected=${2:-}
[ -d "$dir" ] || die "$dir is not a directory."
command -v sha256sum > /dev/null || die "sha256sum is required."
PYTHON=
for candidate in python3 python; do
  if command -v "$candidate" > /dev/null && "$candidate" -c 'import sys; sys.exit(sys.version_info < (3, 8))' 2> /dev/null; then
    PYTHON=$candidate
    break
  fi
done
[ -n "$PYTHON" ] || die "Python 3.8+ is required (python3 or python)."

WARS=(smart-museum-core.war smart-museum-iam.war smart-museum.war smart-museum-client.war smart-museum-admin.war)
for war in "${WARS[@]}"; do [ -s "$dir/$war" ] || die "$war is missing or empty."; done
[ -s "$dir/SHA256SUMS" ] || die "SHA256SUMS is missing."
[ -s "$dir/release-manifest.json" ] || die "release-manifest.json is missing."

listed=$(awk '{sub(/^\*/, "", $2); print $2}' "$dir/SHA256SUMS" | tr -d '\r' | sort)
[ "$listed" = "$(printf '%s\n' "${WARS[@]}" | sort)" ] || die "SHA256SUMS must list exactly the five WARs."
(cd "$dir" && sha256sum -c --quiet SHA256SUMS) || die "A WAR does not match SHA256SUMS."

"$PYTHON" - "$dir" "$expected" "${WARS[@]}" << 'PY' || die "release-manifest.json does not match the package."
import hashlib, json, os, re, sys
directory, expected, wars = sys.argv[1], sys.argv[2], sys.argv[3:]
manifest = json.load(open(os.path.join(directory, "release-manifest.json"), encoding="utf-8"))
errors = []
entries = {a.get("file"): a for a in manifest.get("artifacts", [])}
if sorted(entries) != sorted(wars):
    errors.append("the manifest must list exactly the five WARs")
for war in wars:
    path = os.path.join(directory, war)
    entry = entries.get(war, {})
    with open(path, "rb") as f:
        digest = hashlib.sha256(f.read()).hexdigest()
    if entry.get("sha256") != digest:
        errors.append(f"{war}: SHA-256 differs from the manifest")
    if entry.get("size_bytes") != os.path.getsize(path):
        errors.append(f"{war}: size differs from the manifest")
if manifest.get("pwa_data_mode") != "api":
    errors.append("the PWAs were not built in API mode")
if not re.fullmatch(r"https://[A-Za-z0-9.-]+(:[0-9]+)?/api", str(manifest.get("public_api_url", ""))):
    errors.append("public_api_url is not an https://<host>/api URL")
if manifest.get("tests_skipped") is not False:
    errors.append("the release was built with SKIP_TESTS=1")
commit = str(manifest.get("git_commit", ""))
if expected and commit != expected:
    errors.append(f"built from commit {commit}, expected {expected}")
for error in errors:
    print("verify-release: " + error, file=sys.stderr)
if errors:
    sys.exit(1)
print(f"verify-release: OK, commit {commit}, API {manifest['public_api_url']}, built {manifest.get('built_at')}")
PY
