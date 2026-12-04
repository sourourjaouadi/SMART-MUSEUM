#!/usr/bin/env bash
# Collects reproducible M3 validation evidence in a new directory (nothing else is overwritten):
#
#   bash deployment/m3-validate.sh [--no-build]
#
# Output: build/m3-evidence/<UTC timestamp>/  (ignored by Git)
#   summary.json       one entry per validation: PASSED, FAILED or NOT_RUN (with the reason)
#   <step>.log         full output of each validation
#   release/           the five WARs built by this run (never build/release)
#   junit-summary.json Maven Surefire totals read from the XML reports of this run
#
# A step whose tool is missing is NOT_RUN, never PASSED. The exit status is 1 if any step FAILED.
# --no-build skips the Maven/npm build (and the steps that need its WARs): they are NOT_RUN.
# Runtime acceptance with WildFly and MongoDB is not run here: it is
# deployment/production/runtime-acceptance.sh, on the server (M5).
set -uo pipefail
REPO_ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
cd "$REPO_ROOT" || exit 1
BUILD=1
[ "${1:-}" != --no-build ] || BUILD=0
OUT="$REPO_ROOT/build/m3-evidence/$(date -u +%Y%m%dT%H%M%SZ)"
mkdir -p "$OUT"
RESULTS="$OUT/results.tsv"
: > "$RESULTS"
PYTHON=
for candidate in python3 python; do
  if command -v "$candidate" > /dev/null && "$candidate" -c 'import sys; sys.exit(sys.version_info < (3, 8))' 2> /dev/null; then
    PYTHON=$candidate; break
  fi
done
[ -n "$PYTHON" ] || { echo "Python 3.8+ is required" >&2; exit 1; }

record() { # record <id> <PASSED|FAILED|NOT_RUN> <detail>
  printf '%-8s %-22s %s\n' "$2" "$1" "$3"
  printf '%s\t%s\t%s\n' "$1" "$2" "$3" >> "$RESULTS"
}
run() { # run <id> <description> <command...>
  local id=$1 description=$2 start status
  shift 2
  start=$(date +%s)
  "$@" > "$OUT/$id.log" 2>&1
  status=$?
  if [ $status -eq 0 ]; then record "$id" PASSED "$description ($(( $(date +%s) - start ))s)"
  else record "$id" FAILED "$description (exit $status, see $id.log)"; fi
}
skip() { record "$1" NOT_RUN "$2"; }

echo "M3 validation evidence -> $OUT"

# ---- Source state ----------------------------------------------------------------------------------
commit=$(git rev-parse HEAD 2> /dev/null || echo none)
{ echo "commit $commit"; echo "branch $(git branch --show-current 2> /dev/null)"; git status --porcelain --untracked-files=all; } > "$OUT/git-state.log"
if [ -z "$(git status --porcelain --untracked-files=all -- middleware pwa-client pwa-admin deployment .github)" ]; then
  record git-source-state PASSED "commit $commit, build inputs clean"
else
  record git-source-state PASSED "commit $commit, build inputs have local changes (release will be source_dirty=true; see git-state.log)"
fi

# ---- Static checks -------------------------------------------------------------------------------
syntax() { local f rc=0; for f in deployment/*.sh deployment/production/*.sh deployment/aws/*.sh deployment/tests/*.sh; do bash -n "$f" && echo "OK $f" || { echo "FAIL $f"; rc=1; }; done; return $rc; }
run bash-syntax "bash -n on every deployment script" syntax
if command -v shellcheck > /dev/null; then
  run shellcheck "shellcheck -x -S warning" shellcheck -x -S warning deployment/*.sh deployment/production/*.sh deployment/aws/*.sh deployment/tests/*.sh
else skip shellcheck "shellcheck not installed (runs in CI job deployment-checks)"; fi
exec_bits() { local f rc=0; for f in deployment/*.sh deployment/production/*.sh deployment/aws/*.sh deployment/tests/*.sh; do
  [ "$f" = deployment/production/lib.sh ] && continue
  mode=$(git ls-files -s -- "$f" | cut -c1-6)
  if [ -z "$mode" ]; then echo "untracked $f (record with: git add --chmod=+x $f)"
  else echo "$mode $f"; [ "$mode" = 100755 ] || rc=1; fi
  done; return $rc; }
run exec-bits "executable bit recorded in Git for every tracked runnable script (untracked listed in log)" exec_bits
eol() { git ls-files --eol -- 'deployment/*.sh' 'deployment/**/*.sh' | tee /dev/stderr | grep -q 'i/crlf\|w/crlf' && return 1 || return 0; }
run line-endings "LF line endings for shell scripts (index and working tree)" eol
run release-tests "verify-release.sh valid and invalid packages" bash deployment/tests/test-verify-release.sh
run backup-tests "backup-db.sh: password never on a command line, restore safeguards" bash deployment/tests/test-backup-db.sh
run volume-tests "prepare-data-volume.sh: refusals, confirmation, idempotence, fstab" bash deployment/tests/test-prepare-data-volume.sh
run m4-tests "m4-provision.sh with a stub aws: no unconfirmed mutation, idempotent, verify" bash deployment/tests/test-m4-provision.sh
run m5-tests "m5 bootstrap/readiness contracts" bash deployment/tests/test-m5.sh
run m6-tests "m6 deployment/rollback workflow contracts" bash deployment/tests/test-m6.sh
run edge-tests "WildFly public edge: CLI template, unit, certificate hook, migration preflight" bash deployment/tests/test-wildfly-edge.sh
run secret-scan "no secret-like value in tracked files" "$PYTHON" -I deployment/tests/check_secrets.py
if command -v docker > /dev/null && docker compose version > /dev/null 2>&1; then
  compose() {
    local conf; conf=$(mktemp -d)
    printf 'MONGO_INITDB_ROOT_USERNAME=root\nMONGO_INITDB_ROOT_PASSWORD=placeholder\nMONGO_APP_DATABASE=smart_museum_prod\nMONGO_APP_USER=smartmuseum\nMONGO_APP_PASSWORD=placeholder\n' > "$conf/mongo.env"
    SMART_MUSEUM_CONF=$conf docker compose -f deployment/production/mongo/docker-compose.yml config --format json > "$OUT/compose.json" \
      && "$PYTHON" -I deployment/tests/check_compose.py "$OUT/compose.json"
  }
  run compose "production MongoDB Compose rendering and policy" compose
else skip compose "docker compose not installed (runs in CI job deployment-checks)"; fi
if "$PYTHON" -c 'import yaml' 2> /dev/null; then
  run workflows "workflow YAML and artifact contract" "$PYTHON" deployment/tests/check_workflows.py
else skip workflows "PyYAML not installed (runs in CI job deployment-checks)"; fi
tls_cert() {
  command -v keytool > /dev/null && command -v openssl > /dev/null || { echo "keytool and openssl are required"; return 2; }
  local t; t=$(mktemp -d)
  # Same commands as deployment/production/create-secrets.sh.
  KEYSTORE_PASSWORD=$(openssl rand -hex 32) && export KEYSTORE_PASSWORD
  keytool -genkeypair -alias internal -keyalg EC -groupname secp256r1 -validity 825 -dname "CN=localhost" \
    -ext "SAN=dns:localhost,ip:127.0.0.1" -storetype PKCS12 -keystore "$t/internal.p12" -storepass:env KEYSTORE_PASSWORD > /dev/null 2>&1 &&
  keytool -exportcert -rfc -alias internal -keystore "$t/internal.p12" -storepass:env KEYSTORE_PASSWORD -file "$t/internal.crt" > /dev/null 2>&1 || return 1
  openssl x509 -in "$t/internal.crt" -noout -subject -ext subjectAltName -dates
  openssl x509 -in "$t/internal.crt" -noout -ext subjectAltName | grep -q 'DNS:localhost' &&
  openssl x509 -in "$t/internal.crt" -noout -ext subjectAltName | grep -q 'IP Address:127.0.0.1' &&
  openssl x509 -in "$t/internal.crt" -noout -text | grep -q 'id-ecPublicKey' &&
  openssl x509 -in "$t/internal.crt" -noout -checkend $((800 * 86400))
  local rc=$?; rm -rf -- "$t"; return $rc
}
if command -v keytool > /dev/null && command -v openssl > /dev/null; then
  run tls-certificate "create-secrets.sh certificate: EC P-256, SAN localhost/127.0.0.1, 825 days" tls_cert
else skip tls-certificate "keytool or openssl not installed"; fi

# ---- Full build: Maven tests, PWA tests and builds, five WARs ------------------------------------------
if [ "$BUILD" = 0 ]; then
  for id in build junit verify-release war-content mongo-config; do skip "$id" "--no-build"; done
else
  run build "deployment/build-linux.sh (mvn clean verify, npm ci/test/build x2, five WARs)" \
    env ARTIFACT_DIR="$OUT/release" bash deployment/build-linux.sh
  if [ -s "$OUT/release/release-manifest.json" ]; then
    "$PYTHON" -I - "$REPO_ROOT" "$OUT/junit-summary.json" > "$OUT/junit.log" 2>&1 << 'PY'
import glob, json, os, sys, xml.etree.ElementTree as ET
root, out = sys.argv[1], sys.argv[2]
totals = {}
for path in glob.glob(os.path.join(root, "middleware", "*", "target", "surefire-reports", "TEST-*.xml")):
    module = path.split(os.sep)[-4]
    suite = ET.parse(path).getroot()
    t = totals.setdefault(module, {"tests": 0, "failures": 0, "errors": 0, "skipped": 0})
    for key in t:
        t[key] += int(suite.get(key, 0))
json.dump(totals, open(out, "w"), indent=2)
print(json.dumps(totals))
all_ok = totals and all(t["tests"] > 0 and t["failures"] == t["errors"] == t["skipped"] == 0 for t in totals.values())
sys.exit(0 if all_ok else 1)
PY
    if [ $? -eq 0 ]; then record junit PASSED "Surefire XML: $(cat "$OUT/junit.log")"
    else record junit FAILED "Surefire XML: $(cat "$OUT/junit.log")"; fi
    dirty_flag=()
    grep -q '"source_dirty": true' "$OUT/release/release-manifest.json" && dirty_flag=(--allow-dirty)
    run verify-release "verify-release.sh on this run's package ${dirty_flag[*]:-(strict)}" \
      bash deployment/verify-release.sh "${dirty_flag[@]+"${dirty_flag[@]}"}" --expected-commit "$commit" "$OUT/release"
    war_content() {
      "$PYTHON" -I - "$OUT/release" << 'PY'
import sys, zipfile, os
d = sys.argv[1]
ok = True
for app in ("client", "admin"):
    with zipfile.ZipFile(os.path.join(d, f"smart-museum-{app}.war")) as z:
        js = "".join(z.read(n).decode("utf-8", "replace") for n in z.namelist() if n.startswith("assets/") and n.endswith(".js"))
    url = "https://api.smartmuseum-iot.me/api" in js
    bad = [t for t in ("localhost:8080", "Continue with demo data", "smartmuseum.test") if t in js]
    print(f"{app}: production API URL {'present' if url else 'MISSING'}, forbidden strings {bad or 'none'}")
    ok &= url and not bad
with zipfile.ZipFile(os.path.join(d, "smart-museum.war")) as z:
    tls = "WEB-INF/classes/tn/supcom/museum/api/service/InternalTls.class" in z.namelist()
print(f"api: InternalTls.class {'present' if tls else 'MISSING'}"); ok &= tls
sys.exit(0 if ok else 1)
PY
    }
    run war-content "PWA bundles use the production API URL in API mode; API WAR has InternalTls" war_content
    mongo_config() {
      "$PYTHON" -I - "$OUT/release" << 'PY'
import io, os, re, sys, zipfile
d = sys.argv[1]
ok = True
for app in ("core", "iam"):
    with zipfile.ZipFile(os.path.join(d, f"smart-museum-{app}.war")) as war:
        props = war.read("WEB-INF/classes/META-INF/microprofile-config.properties").decode()
        jar = [n for n in war.namelist() if re.fullmatch(r"WEB-INF/lib/jnosql-mongodb-[^/]+\.jar", n)]
        with zipfile.ZipFile(io.BytesIO(war.read(jar[0]))) as lib:
            consts = set(re.findall(rb"jnosql\.mongodb\.[a-z.]+", lib.read(
                "org/eclipse/jnosql/databases/mongodb/communication/MongoDBDocumentConfigurations.class")))
    for key, var in (("user", "JNOSQL_MONGODB_USER"), ("password", "JNOSQL_MONGODB_PASSWORD"),
                     ("authentication.source", "JNOSQL_MONGODB_AUTHENTICATION_SOURCE"),
                     ("authentication.mechanism", "JNOSQL_MONGODB_AUTHENTICATION_MECHANISM")):
        prop = f"jnosql.mongodb.{key}"
        bound = f"{prop}=${{{var}:}}" in props
        known = prop.encode() in consts
        print(f"{app}: {prop} bound to {var}: {bound}; key defined by {jar[0].rsplit('/', 1)[1]}: {known}")
        ok &= bound and known
sys.exit(0 if ok else 1)
PY
    }
    run mongo-config "CORE/IAM WARs bind the 4 MongoDB auth keys, checked against the bundled JNoSQL jar" mongo_config
  else
    for id in junit verify-release war-content mongo-config; do skip "$id" "the build produced no release"; done
  fi
fi
skip runtime-acceptance "needs WildFly 42 + MongoDB 7 + the real WARs: deployment/production/runtime-acceptance.sh on the server (M5)"

# ---- Summary -------------------------------------------------------------------------------------------
"$PYTHON" -I - "$RESULTS" "$OUT/summary.json" "$commit" << 'PY'
import datetime, json, platform, sys
rows = [l.rstrip("\n").split("\t", 2) for l in open(sys.argv[1], encoding="utf-8") if l.strip()]
summary = {
    "kind": "smart-museum-m3-validation",
    "executed_at": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
    "commit": sys.argv[3],
    "platform": platform.platform(),
    "counts": {s: sum(r[1] == s for r in rows) for s in ("PASSED", "FAILED", "NOT_RUN")},
    "validations": [{"id": i, "status": s, "detail": d} for i, s, d in rows],
}
json.dump(summary, open(sys.argv[2], "w", encoding="utf-8"), indent=2)
print(f"\n{summary['counts']} -> {sys.argv[2]}")
PY
rm -f -- "$RESULTS"
! grep -q '"status": "FAILED"' "$OUT/summary.json"
