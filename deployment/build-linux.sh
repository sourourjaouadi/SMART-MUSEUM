#!/usr/bin/env bash
# Builds, tests and verifies the five Smart Museum WARs on Linux (Ubuntu 24.04, Bash).
#
#   deployment/build-linux.sh
#
# Optional environment:
#   PUBLIC_API_URL  public API base URL compiled into the PWAs, https://<api-host>/api
#                   (default https://api.smartmuseum-iot.me/api). Passed to Vite as VITE_API_BASE_URL,
#                   with VITE_DATA_MODE=api: the WARs never contain the demo mode.
#   ARTIFACT_DIR    output directory (default <repository>/build/release)
#   SKIP_TESTS=1    skip the Maven and PWA tests (local trials only, never for a release)
#
# Requirements: Java 21 (JDK), Maven 3.9+, Node.js 20.19+ or 22.12+ with npm, git, Python 3.8+,
# sha256sum, and unzip or jar. Must run from a Git checkout: the manifest records the commit and
# whether the build inputs (middleware/, pwa-client/, pwa-admin/, deployment/) had uncommitted or
# untracked changes (source_dirty). Dirty builds are produced for local trials but refused by
# verify-release.sh, so they can never be deployed.
#
# Output in ARTIFACT_DIR: smart-museum.war, smart-museum-core.war, smart-museum-iam.war,
# smart-museum-client.war, smart-museum-admin.war, SHA256SUMS (the format checked by
# deployment/production/deploy-wars.sh) and release-manifest.json. No secret is read or written:
# the WARs get their configuration from /etc/smart-museum/prod.env on the server.
# Any failure stops the script with a non-zero exit status.
set -euo pipefail

REPO_ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
PUBLIC_API_URL=${PUBLIC_API_URL:-https://api.smartmuseum-iot.me/api}
ARTIFACT_DIR=${ARTIFACT_DIR:-$REPO_ROOT/build/release}
SKIP_TESTS=${SKIP_TESTS:-0}

# Five WARs: name in the release, then the path where its build writes it.
WARS=(smart-museum-core.war smart-museum-iam.war smart-museum.war smart-museum-client.war smart-museum-admin.war)
declare -A SOURCE=(
  [smart-museum-core.war]=middleware/core/target/smart-museum-core.war
  [smart-museum-iam.war]=middleware/iam/target/smart-museum-iam.war
  [smart-museum.war]=middleware/api/target/smart-museum.war
  [smart-museum-client.war]=pwa-client/deployment/target/smart-museum-client.war
  [smart-museum-admin.war]=pwa-admin/deployment/target/smart-museum-admin.war
)

log() { printf '[build-linux] %s\n' "$*"; }
die() { printf '[build-linux] ERROR: %s\n' "$*" >&2; exit 1; }

version_at_least() { # version_at_least <actual> <minimum>, dotted numbers
  [ "$(printf '%s\n%s\n' "$2" "$1" | sort -t. -k1,1n -k2,2n -k3,3n | head -1)" = "$2" ]
}

# ---- 1. Prerequisites -------------------------------------------------------------------------
command -v java > /dev/null || die "Java 21 is required: java was not found."
java_version=$(java -XshowSettings:properties -version 2>&1 | awk -F' = ' '/java.specification.version/ {print $2}' | tr -d '\r')
[ "$java_version" = 21 ] || die "Java 21 is required (found Java ${java_version:-unknown})."
command -v mvn > /dev/null || die "Maven 3.9+ is required: mvn was not found."
maven_version=$(mvn -v 2>/dev/null | awk '/^Apache Maven/ {print $3; exit}' | tr -d '\r')
version_at_least "${maven_version:-0}" 3.9.0 || die "Maven 3.9+ is required (found ${maven_version:-unknown})."
{ command -v node > /dev/null && command -v npm > /dev/null; } || die "Node.js and npm are required."
node_version=$(node -p 'process.versions.node' | tr -d '\r')
if ! { version_at_least "$node_version" 22.12.0 || { [ "${node_version%%.*}" = 20 ] && version_at_least "$node_version" 20.19.0; }; }; then
  die "Node.js 20.19+ or 22.12+ is required by Vite 7 (found $node_version)."
fi
command -v sha256sum > /dev/null || die "sha256sum is required."
command -v git > /dev/null || die "git is required: the release records the source commit."
PYTHON=
for candidate in python3 python; do
  if command -v "$candidate" > /dev/null && "$candidate" -c 'import sys; sys.exit(sys.version_info < (3, 8))' 2> /dev/null; then
    PYTHON=$candidate; break
  fi
done
[ -n "$PYTHON" ] || die "Python 3.8+ is required (writes and checks release-manifest.json)."
if command -v unzip > /dev/null; then zip_list() { unzip -Z1 "$1"; }; zip_test() { unzip -tq "$1" > /dev/null; }
elif command -v jar > /dev/null; then zip_list() { jar tf "$1"; }; zip_test() { jar tf "$1" > /dev/null; }
else die "unzip or jar is required to verify the WARs."; fi

[[ "$PUBLIC_API_URL" =~ ^https://[A-Za-z0-9.-]+(:[0-9]+)?/api$ ]] \
  || die "PUBLIC_API_URL must look like https://<api-host>/api (got: $PUBLIC_API_URL)."
case "$SKIP_TESTS" in 0 | 1) ;; *) die "SKIP_TESTS must be 0 or 1." ;; esac

log "Java $java_version, Maven $maven_version, Node.js $node_version"
log "PWA API URL: $PUBLIC_API_URL (VITE_DATA_MODE=api)"
[ "$SKIP_TESTS" = 0 ] || log "WARNING: tests are skipped; do not deploy this build."

# ---- 2. Middleware: contracts JAR, CORE, IAM and API WARs ---------------------------------------
cd "$REPO_ROOT"
commit=$(git -C "$REPO_ROOT" rev-parse --verify HEAD 2> /dev/null) \
  || die "$REPO_ROOT is not a Git checkout with a commit: the release could not record its source."
# Recorded before the build: npm ci and Maven only write ignored paths (node_modules, dist, target).
source_dirty=false
if [ -n "$(git -C "$REPO_ROOT" status --porcelain --untracked-files=all -- middleware pwa-client pwa-admin deployment)" ]; then
  source_dirty=true
  log "WARNING: build inputs have uncommitted or untracked changes; this release will not be deployable."
fi
# Transient repository errors (Maven Central, including HTTP 429 rate limiting) are retried instead of
# failing the build: aether.connector.* is read by Maven 3.9 (resolver 1), aether.transport.http.* by
# newer Maven (resolver 2). Linear back-off: 10 s, 20 s, ... 80 s, about 6 minutes in the worst case.
MAVEN_ARGS=(-B -ntp -Daether.connector.http.retryHandler.count=5
  -Daether.transport.http.retryHandler.count=8 -Daether.transport.http.retryHandler.interval=10000
  "-Daether.transport.http.retryHandler.serviceUnavailable=429,503")
if [ "$SKIP_TESTS" = 0 ]; then
  log "Middleware: mvn clean verify (tests included)"
  mvn "${MAVEN_ARGS[@]}" -f middleware/pom.xml clean verify
else
  log "Middleware: mvn clean package (tests skipped)"
  mvn "${MAVEN_ARGS[@]}" -f middleware/pom.xml clean package -DskipTests
fi

# ---- 3. PWAs: clean install from the lockfile, tests, API-mode build, static WAR -----------------
for app in client admin; do
  dir="$REPO_ROOT/pwa-$app"
  log "PWA $app: npm ci"
  (cd "$dir" && npm ci --no-audit --no-fund)
  if [ "$SKIP_TESTS" = 0 ]; then
    log "PWA $app: npm test (mock mode, as in development)"
    (cd "$dir" && VITE_DATA_MODE=mock npm test)
  fi
  log "PWA $app: production build"
  rm -rf -- "${dir:?}/dist"
  (cd "$dir" && VITE_DATA_MODE=api VITE_API_BASE_URL="$PUBLIC_API_URL" npm run build)
  for file in index.html manifest.webmanifest service-worker.js; do
    [ -s "$dir/dist/$file" ] || die "pwa-$app/dist/$file is missing after the build."
  done
  grep -qF "$PUBLIC_API_URL" "$dir"/dist/assets/*.js || die "pwa-$app: the bundle does not contain $PUBLIC_API_URL."
  for text in "Continue with demo data" "localhost:8080" "smartmuseum.test"; do
    [[ "$PUBLIC_API_URL" == *"$text"* ]] && continue
    if grep -lF "$text" "$dir"/dist/assets/*.js > /dev/null; then die "pwa-$app: '$text' must not be in the production bundle."; fi
  done
  log "PWA $app: WAR"
  mvn "${MAVEN_ARGS[@]}" -f "pwa-$app/deployment/pom.xml" clean package
done

# ---- 4. Collect and verify the five WARs ----------------------------------------------------------
if [ -e "$ARTIFACT_DIR" ] && [ ! -d "$ARTIFACT_DIR" ]; then die "$ARTIFACT_DIR exists and is not a directory."; fi
mkdir -p "$ARTIFACT_DIR"
# Only the files this script writes are replaced; anything else in the directory is left alone.
for name in "${WARS[@]}" SHA256SUMS release-manifest.json; do rm -f -- "${ARTIFACT_DIR:?}/$name"; done

for war in "${WARS[@]}"; do
  src="$REPO_ROOT/${SOURCE[$war]}"
  [ -s "$src" ] || die "${SOURCE[$war]} is missing or empty."
  zip_test "$src" || die "${SOURCE[$war]} is not a valid WAR (ZIP) file."
  entries=$(zip_list "$src" | tr -d '\r')
  case "$war" in
    smart-museum-client.war | smart-museum-admin.war) required="index.html manifest.webmanifest service-worker.js WEB-INF/jboss-web.xml WEB-INF/web.xml" ;;
    *) required="WEB-INF/jboss-web.xml WEB-INF/beans.xml"
       grep -qE '^WEB-INF/lib/smart-museum-contracts-[^/]+\.jar$' <<< "$entries" \
         || die "$war does not contain the shared contracts JAR (WEB-INF/lib/smart-museum-contracts-*.jar)." ;;
  esac
  for entry in $required; do
    grep -qxF "$entry" <<< "$entries" || die "$war does not contain $entry."
  done
  if grep -qE '(^|/)(\.env|prod\.env|mongo\.env)$|\.p12$|\.key$' <<< "$entries"; then
    die "$war contains an environment file or a private key."
  fi
  cp -- "$src" "$ARTIFACT_DIR/$war"
  log "OK $war ($(wc -c < "$ARTIFACT_DIR/$war" | tr -d ' ') bytes)"
done

(cd "$ARTIFACT_DIR" && sha256sum "${WARS[@]}" > SHA256SUMS && sha256sum -c --quiet SHA256SUMS) \
  || die "SHA256SUMS could not be written or verified."

# ---- 5. Release manifest ----------------------------------------------------------------------------
# Provenance (manifest_version 2, see deployment/release_manifest.py): commit, source_dirty, and
# build_origin=ci with the GitHub run details when built in GitHub Actions, local otherwise.
"$PYTHON" -I "$REPO_ROOT/deployment/release_manifest.py" write "$ARTIFACT_DIR" \
  --commit "$commit" --source-dirty "$source_dirty" \
  --tests-skipped "$([ "$SKIP_TESTS" = 1 ] && echo true || echo false)" \
  --public-api-url "$PUBLIC_API_URL" --java "$java_version" --node "$node_version" \
  || die "release-manifest.json could not be written."

# Self-check with the deployment rules relaxed only for what this build declared.
verify_flags=()
[ "$source_dirty" = false ] || verify_flags+=(--allow-dirty)
[ "$SKIP_TESTS" = 0 ] || verify_flags+=(--allow-skipped-tests)
"$PYTHON" -I "$REPO_ROOT/deployment/release_manifest.py" verify "$ARTIFACT_DIR" \
  --expected-commit "$commit" "${verify_flags[@]+"${verify_flags[@]}"}" \
  || die "The release in $ARTIFACT_DIR failed verification (unexpected files in that directory?)."

log "Release ready in $ARTIFACT_DIR (commit $commit):"
(cd "$ARTIFACT_DIR" && cat SHA256SUMS)
if [ "$source_dirty" = true ] || [ "$SKIP_TESTS" = 1 ]; then
  log "WARNING: NOT DEPLOYABLE (dirty sources or skipped tests); verify-release.sh will refuse it."
else
  log "Deploy on the server with: sudo bash deployment/deploy-linux.sh <directory with these files>"
fi
