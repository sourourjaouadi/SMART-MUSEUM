#!/usr/bin/env bash
# Tests of the release provenance chain: deployment/release_manifest.py (write and verify) through
# deployment/verify-release.sh and deployment/deploy-linux.sh (verification step only).
#
#   bash deployment/tests/test-verify-release.sh
#
# Builds small but real WAR (ZIP) fixtures in a temporary directory; nothing in the repository is
# written. Prints one line per case and "N passed, M failed"; exits 1 if any case fails.
# Requires bash, Python 3.8+ and sha256sum.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
PYTHON=
for candidate in python3 python; do
  if command -v "$candidate" > /dev/null && "$candidate" -c 'import sys; sys.exit(sys.version_info < (3, 8))' 2> /dev/null; then
    PYTHON=$candidate; break
  fi
done
[ -n "$PYTHON" ] || { echo "Python 3.8+ is required" >&2; exit 1; }

WORK=$(mktemp -d)
trap 'rm -rf -- "${WORK:?}"' EXIT
COMMIT=0123456789abcdef0123456789abcdef01234567
OTHER=89abcdef0123456789abcdef0123456789abcdef
REPO=example-owner/SMART-MUSEUM
RUN=4242
passed=0
failed=0

# make_wars <dir>: the five WARs with the entries the verification requires.
make_wars() {
  "$PYTHON" -I - "$1" << 'PY'
import os, sys, zipfile
d = sys.argv[1]
os.makedirs(d, exist_ok=True)
mw = ["WEB-INF/jboss-web.xml", "WEB-INF/beans.xml", "WEB-INF/lib/smart-museum-contracts-1.0.0.jar"]
pwa = ["index.html", "manifest.webmanifest", "service-worker.js", "WEB-INF/jboss-web.xml", "WEB-INF/web.xml"]
for war, entries in [("smart-museum-core.war", mw), ("smart-museum-iam.war", mw), ("smart-museum.war", mw),
                     ("smart-museum-client.war", pwa), ("smart-museum-admin.war", pwa)]:
    with zipfile.ZipFile(os.path.join(d, war), "w") as z:
        for e in entries:
            z.writestr(e, f"{war}:{e}\n")
PY
}

sums() { (cd "$1" && sha256sum smart-museum-core.war smart-museum-iam.war smart-museum.war smart-museum-client.war smart-museum-admin.war > SHA256SUMS); }

# manifest <dir> <origin ci|local> [dirty] [skipped] [commit]: written by the real writer.
manifest() {
  local dir=$1 origin=$2 dirty=${3:-false} skipped=${4:-false} commit=${5:-$COMMIT}
  if [ "$origin" = ci ]; then
    env GITHUB_ACTIONS=true GITHUB_REPOSITORY="$REPO" GITHUB_RUN_ID="$RUN" GITHUB_RUN_ATTEMPT=1 \
      GITHUB_EVENT_NAME=push GITHUB_REF=refs/heads/main GITHUB_SHA="$commit" \
      GITHUB_WORKFLOW_REF="$REPO/.github/workflows/ci.yml@refs/heads/main" \
      "$PYTHON" -I "$HERE/release_manifest.py" write "$dir" --commit "$commit" --source-dirty "$dirty" \
      --tests-skipped "$skipped" --public-api-url https://api.smartmuseum-iot.me/api --java 21 --node 22.16.0
  else
    env -u GITHUB_ACTIONS "$PYTHON" -I "$HERE/release_manifest.py" write "$dir" --commit "$commit" \
      --source-dirty "$dirty" --tests-skipped "$skipped" --public-api-url https://api.smartmuseum-iot.me/api \
      --java 21 --node 22.16.0
  fi
}

# release <name> <origin> [dirty] [skipped] [commit] -> path of a complete, consistent package
release() {
  local dir="$WORK/$1"
  make_wars "$dir"; sums "$dir"; manifest "$dir" "$2" "${3:-false}" "${4:-false}" "${5:-$COMMIT}"
  echo "$dir"
}

# edit_manifest <dir> <python expression on m>
edit_manifest() {
  "$PYTHON" -I - "$1/release-manifest.json" "$2" << 'PY'
import json, sys
path, code = sys.argv[1], sys.argv[2]
m = json.load(open(path, encoding="utf-8"))
exec(code)
json.dump(m, open(path, "w", encoding="utf-8"), indent=2)
PY
}

# expect <pass|fail> <name> <expected stderr text or -> command...
expect() {
  local want=$1 name=$2 text=$3 out status
  shift 3
  set +e
  out=$("$@" 2>&1)
  status=$?
  set -e
  if { [ "$want" = pass ] && [ $status -eq 0 ]; } || { [ "$want" = fail ] && [ $status -ne 0 ]; }; then
    if [ "$text" = - ] || grep -qF -- "$text" <<< "$out"; then
      passed=$((passed + 1)); printf 'PASS  %s\n' "$name"; return
    fi
  fi
  failed=$((failed + 1)); printf 'FAIL  %s (exit %s)\n%s\n' "$name" "$status" "$(sed 's/^/      /' <<< "$out")"
}

V="$HERE/verify-release.sh"
CI_STRICT=(--require-ci --ci-run-id "$RUN" --repository "$REPO" --ref refs/heads/main --expected-commit "$COMMIT")

# ---- valid packages ---------------------------------------------------------------------------
d=$(release ok-ci ci)
expect pass "CI package, strict deploy.yml checks" "origin ci (run $RUN" bash "$V" "${CI_STRICT[@]}" "$d"
expect pass "CI package, legacy call form <dir> <commit>" - bash "$V" "$d" "$COMMIT"
expect pass "repeated verification is deterministic" - bash "$V" "${CI_STRICT[@]}" "$d"
d=$(release ok-local local)
expect pass "clean local package without --require-ci" "origin local" bash "$V" --expected-commit "$COMMIT" "$d"
d=$(release ok-dirty local true)
expect pass "dirty local package with --allow-dirty (local trial)" "DIRTY: not deployable" bash "$V" --allow-dirty "$d"

# ---- provenance ---------------------------------------------------------------------------------
expect fail "dirty package refused by default" "source_dirty=true" bash "$V" "$WORK/ok-dirty"
d=$(release dirty-ci ci true)
expect fail "dirty CI package refused" "source_dirty=true" bash "$V" "${CI_STRICT[@]}" "$d"
expect fail "local package refused when CI is required" "CI-built release is required" bash "$V" --require-ci "$WORK/ok-local"
expect fail "expected commit mismatch" "expected $OTHER" bash "$V" --expected-commit "$OTHER" "$WORK/ok-ci"
expect fail "wrong CI run id" "expected run 9999" bash "$V" --require-ci --ci-run-id 9999 "$WORK/ok-ci"
expect fail "wrong repository (fork)" "expected attacker/SMART-MUSEUM" bash "$V" --require-ci --repository attacker/SMART-MUSEUM "$WORK/ok-ci"
expect fail "wrong ref (feature branch)" "expected refs/heads/release" bash "$V" --require-ci --ref refs/heads/release "$WORK/ok-ci"
d=$(release no-commit ci); edit_manifest "$d" 'del m["git_commit"]'
expect fail "missing git_commit fails closed" "git_commit is missing" bash "$V" "$d"
d=$(release short-commit local); edit_manifest "$d" 'm["git_commit"] = "0123456"'
expect fail "abbreviated commit refused" "40-character" bash "$V" "$d"
d=$(release unknown-commit local); edit_manifest "$d" 'm["git_commit"] = "unknown"'
expect fail "unknown commit refused" "40-character" bash "$V" "$d"
d=$(release no-dirty-flag local); edit_manifest "$d" 'del m["source_dirty"]'
expect fail "missing source_dirty fails closed" "source state of the build is unknown" bash "$V" "$d"
d=$(release v1 local); edit_manifest "$d" 'del m["manifest_version"]; m["git_tracked_changes"] = False'
expect fail "version 1 manifest (pre-remediation) refused" "manifest_version must be 2" bash "$V" "$d"
d=$(release fake-ci local); edit_manifest "$d" 'm["build_origin"] = "ci"'
expect fail "ci origin without ci block refused" "ci provenance block is missing" bash "$V" "$d"
d=$(release forged-ci ci); edit_manifest "$d" 'm["ci"]["workflow_ref"] = "x/y/.github/workflows/other.yml@refs/heads/main"'
expect fail "CI package from another workflow refused" "not built by .github/workflows/ci.yml" bash "$V" --require-ci "$d"
d=$(release sha-mismatch ci); edit_manifest "$d" "m['ci']['sha'] = '$OTHER'"
expect fail "ci.sha differs from git_commit" "ci.sha differs" bash "$V" --require-ci "$d"

# ---- package content ------------------------------------------------------------------------------
d=$(release missing-war ci); rm "$d/smart-museum-iam.war"
expect fail "missing WAR" "smart-museum-iam.war is missing" bash "$V" "$d"
d=$(release extra-war ci); cp "$d/smart-museum.war" "$d/smart-museum-extra.war"
expect fail "unexpected extra WAR" "unexpected file in the release: smart-museum-extra.war" bash "$V" "$d"
d=$(release extra-file ci); echo x > "$d/notes.txt"
expect fail "unexpected extra file" "unexpected file in the release: notes.txt" bash "$V" "$d"
d=$(release empty-war ci); : > "$d/smart-museum.war"
expect fail "empty WAR" "smart-museum.war is empty" bash "$V" "$d"
d=$(release stale-war ci)
"$PYTHON" -I -c 'import zipfile,sys; z=zipfile.ZipFile(sys.argv[1],"a"); z.writestr("WEB-INF/classes/New.class","x"); z.close()' "$d/smart-museum-core.war"
sums "$d"
expect fail "stale or replaced WAR (SHA256SUMS regenerated, manifest not)" "differs from the manifest" bash "$V" "$d"
d=$(release tampered ci); printf 'X' >> "$d/smart-museum-client.war"
expect fail "tampered WAR" "does not match SHA256SUMS" bash "$V" "$d"
d=$(release bad-zip ci); printf 'not a zip' > "$d/smart-museum-admin.war"; sums "$d"
expect fail "WAR that is not a ZIP" "not a valid WAR" bash "$V" "$d"
d=$(release no-sums ci); rm "$d/SHA256SUMS"
expect fail "missing SHA256SUMS" "SHA256SUMS is missing" bash "$V" "$d"
d=$(release short-sums ci); sed -i '/smart-museum-admin.war/d' "$d/SHA256SUMS"
expect fail "SHA256SUMS without one WAR" "list exactly the five WARs" bash "$V" "$d"
d=$(release no-manifest ci); rm "$d/release-manifest.json"
expect fail "missing manifest" "release-manifest.json is missing" bash "$V" "$d"
d=$(release bad-json ci); echo '{' > "$d/release-manifest.json"
expect fail "invalid manifest JSON" "not valid JSON" bash "$V" "$d"
d=$(release secret ci)
"$PYTHON" -I -c 'import zipfile,sys; z=zipfile.ZipFile(sys.argv[1],"a"); z.writestr("WEB-INF/classes/prod.env","x"); z.close()' "$d/smart-museum.war"
sums "$d"; manifest "$d" ci
expect fail "WAR containing an environment file" "contains an environment file or key" bash "$V" "$d"
d=$(release no-contracts ci)
"$PYTHON" -I - "$d/smart-museum-core.war" << 'PY'
import sys, zipfile
p = sys.argv[1]
with zipfile.ZipFile(p, "w") as z:
    z.writestr("WEB-INF/jboss-web.xml", "x"); z.writestr("WEB-INF/beans.xml", "x")
PY
sums "$d"; manifest "$d" ci
expect fail "middleware WAR without the contracts JAR" "shared contracts JAR" bash "$V" "$d"

# ---- build options ------------------------------------------------------------------------------
d=$(release skipped ci false true)
expect fail "tests skipped refused" "without its tests" bash "$V" "$d"
expect pass "tests skipped accepted with --allow-skipped-tests" - bash "$V" --allow-skipped-tests "$d"
d=$(release mock ci); edit_manifest "$d" 'm["pwa_data_mode"] = "mock"'
expect fail "PWAs in mock mode refused" "API mode" bash "$V" "$d"
d=$(release http-url ci); edit_manifest "$d" 'm["public_api_url"] = "http://api.smartmuseum-iot.me/api"'
expect fail "non-HTTPS API URL refused" "public_api_url" bash "$V" "$d"

# ---- deploy-linux.sh refuses before deploying (verification step only) ---------------------------
expect fail "deploy-linux.sh refuses a local package by default" "nothing was deployed" bash "$HERE/deploy-linux.sh" "$WORK/ok-local"
expect fail "deploy-linux.sh refuses a dirty package even with --allow-local" "nothing was deployed" bash "$HERE/deploy-linux.sh" --allow-local "$WORK/ok-dirty"
expect fail "deploy-linux.sh refuses a missing directory" "does not exist" bash "$HERE/deploy-linux.sh" "$WORK/none"

# ---- usage errors -------------------------------------------------------------------------------
expect fail "verify-release.sh without a directory" "usage" bash "$V"
expect fail "verify-release.sh with an unknown option" "unknown option" bash "$V" --bogus "$WORK/ok-ci"
expect fail "verify-release.sh on a missing directory" "is not a directory" bash "$V" "$WORK/none"

echo "$passed passed, $failed failed"
[ "$failed" -eq 0 ]
