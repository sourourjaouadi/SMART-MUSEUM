#!/usr/bin/env bash
#
# Smart Museum Linux Build Script
# Builds all five WAR artifacts for Linux deployment.
# Requires Maven 3.9+ and Java 21 (Temurin).
# Does NOT build PWA frontends (Node.js build); those are separate.
#

set -euo pipefail

REPO_ROOT="$(cd "$(dirname "$0")/.." && pwd)"
LOG_DIR="${REPO_ROOT}/deployment/logs"
mkdir -p "$LOG_DIR"

log() {
    echo "[$(date -Iseconds)] $*" | tee -a "$LOG_DIR/build.log"
}

abort() {
    echo "ERROR: $*" >&2
    exit 1
}

# ---- Prerequisites ----
if ! command -v mvn &>/dev/null; then
    abort "Maven not found in PATH. Install Maven 3.9+ and ensure 'mvn' is available."
fi

if ! command -v java &>/dev/null; then
    abort "Java not found in PATH. Java 21 (Temurin/HotSpot) is required."
fi

java_version=$(java -version 2>&1 | head -1)
log "Java runtime: $java_version"

# ---- Build middleware modules ----
log "Building middleware/core..."
cd "$REPO_ROOT/middleware/core"
mvn -B clean package -q 2>&1 | tee "$LOG_DIR/core.log"
if [ $? -ne 0 ]; then
    abort "Middleware core build FAILED. See $LOG_DIR/core.log"
fi
log "Middleware core build OK."

log "Building middleware/iam..."
cd "$REPO_ROOT/middleware/iam"
mvn -B clean package -q 2>&1 | tee "$LOG_DIR/iam.log"
if [ $? -ne 0 ]; then
    abort "Middleware IAM build FAILED. See $LOG_DIR/iam.log"
fi
log "Middleware IAM build OK."

log "Building middleware/api..."
cd "$REPO_ROOT/middleware/api"
mvn -B clean package -q 2>&1 | tee "$LOG_DIR/api.log"
if [ $? -ne 0 ]; then
    abort "Middleware API build FAILED. See $LOG_DIR/api.log"
fi
log "Middleware API build OK."

# ---- Build PWAs (frontend) ----
# The PWAs require Node.js and are built separately. This script only
# builds the Java WARs. The PWA WARs are expected to already exist
# under pwa-client/deployment/target/ and pwa-admin/deployment/target/.
log "Checking PWA WAR artifacts..."
for war in smart-museum-client.war smart-museum-admin.war; do
    if [ ! -f "pwa-client/deployment/target/$war" ] && [ ! -f "pwa-admin/deployment/target/$war" ]; then
        log "WARNING: PWA WAR artifact $war not found. "
        log "  Expected at pwa-client/deployment/target/ or pwa-admin/deployment/target/"
        log "  Build PWAs separately with: npm run build (per PWA module)"
    fi
done
log "PWA artifact check complete."

# ---- Collect WAR artifacts ----
log "Collecting all five WAR artifacts..."
ARTIFACTS=(
    "middleware/core/target/smart-museum-core.war"
    "middleware/iam/target/smart-museum-iam.war"
    "middleware/api/target/smart-museum.war"
    "pwa-client/deployment/target/smart-museum-client.war"
    "pwa-admin/deployment/target/smart-museum-admin.war"
)

for war in "${ARTIFACTS[@]}"; do
    full_path="$REPO_ROOT/$war"
    if [ ! -f "$full_path" ]; then
        abort "Required WAR not found: $war (looking at $full_path)"
    fi
    log "  OK: $war ($(stat -c %s "$full_path") bytes)"
done

log ""
log "=== BUILD COMPLETE ==="
log "All five WAR artifacts are present:"
for war in "${ARTIFACTS[@]}"; do
    echo "  $war"
done
log "Log directory: $LOG_DIR"