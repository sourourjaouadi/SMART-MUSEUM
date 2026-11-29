#!/usr/bin/env bash
#
# Smart Museum Linux Health Check Script
# Checks the health of a deployed WAR in WildFly.
#

set -euo pipefail

if [ $# -lt 1 ]; then
    echo "Usage: $0 --application <core|api|iam|client|admin> [--wildfly-home <path>]"
    exit 1
fi

APPLICATION=""
WILDFLY_HOME="${REPO_ROOT}/wildfly"

# ---- Parse arguments ----
while (( "$#" )); do
    case "$1" in
        --application)
            APPLICATION="$2"
            shift 2
            ;;
        --wildfly-home)
            WILDFLY_HOME="$2"
            shift 2
            ;;
        --help|-h)
            echo "Usage: $0 --application <core|api|iam|client|admin> [--wildfly-home <path>]"
            exit 0
            ;;
        *)
            echo "Unknown option: $1" >&2
            exit 1
            ;;
    esac
done

if [ -z "$APPLICATION" ]; then
    echo "ERROR: --application is required." >&2
    exit 1
fi

REPO_ROOT="$(cd "$(dirname "$0")/.." && pwd)"
LOG_DIR="${REPO_ROOT}/deployment/logs"

# ---- Validation ----
case "$APPLICATION" in
    core|api|iam|client|admin) ;;
    *) echo "ERROR: Unknown application '$APPLICATION'. Must be one of: core, api, iam, client, admin." >&2; exit 1 ;;
esac

cli_bin="$WILDFLY_HOME/bin/jboss-cli.sh"
if [ ! -x "$cli_bin" ]; then
    echo "ERROR: WildFly CLI not found or not executable: $cli_bin" >&2
    exit 1
fi

log() {
    echo "[$(date -Iseconds)] $*" | tee -a "$LOG_DIR/health-$APPLICATION.log"
}

log "=== Smart Museum Health Check ==="
log "Application: $APPLICATION"
log "WildFly home: $WILDFLY_HOME"

# ---- Check deployment status ----
expected_name=""
case "$APPLICATION" in
    core)   expected_name="smart-museum-core.war" ;;
    api)    expected_name="smart-museum.war" ;;
    iam)    expected_name="smart-museum-iam.war" ;;
    client) expected_name="smart-museum-client.war" ;;
    admin)  expected_name="smart-museum-admin.war" ;;
esac

log "Checking deployment status for $expected_name..."
status_output=$("$cli_bin" --connect --command="/deployment=$expected_name:read-attribute(name=status)" 2>/dev/null)
if [ $? -eq 0 ]; then
    # Try JSON parse
    status_json=$(echo "$status_output" | python3 -c "import sys,json; d=json.load(sys.stdin); print(d.get('outcome','?'), d.get('result','?'))" 2>/dev/null)
    if [ "$status_json" = "success OK" ]; then
        log "Deployment status: OK - $expected_name is deployed and running."
    else
        log "Deployment status: partial - $status_json"
    fi
else
    log "Could not read deployment status (CLI may not be running or deployment not found)."
fi

# ---- Check deployed marker file ----
if [ -f "$WILDFLY_HOME/standalone/deployments/${expected_name}.deployed" ]; then
    log "Deployed marker file present: $expected_name.deployed"
else
    log "Deployed marker file NOT present: $expected_name.deployed"
fi

if [ -f "$WILDFLY_HOME/standalone/deployments/${expected_name}.failed" ]; then
    log "Failed marker file present: $expected_name.failed"
    failed_content=$(cat "$WILDFLY_HOME/standalone/deployments/${expected_name}.failed" 2>/dev/null)
    log "Failed marker content: $failed_content"
else
    log "Failed marker file NOT present: $expected_name.failed"
fi

# ---- Summary ----
log "=== Health Check Complete ==="
echo ""
echo "Health check summary for $APPLICATION:"
echo "  - WildFly CLI: $WILDFLY_HOME/bin/jboss-cli.sh"
echo "  - Deployment: $expected_name"
echo "  - Deployed marker: $(test -f $WILDFLY_HOME/standalone/deployments/${expected_name}.deployed && echo 'YES' || echo 'NO')"
echo "  - Failed marker: $(test -f $WILDFLY_HOME/standalone/deployments/${expected_name}.failed && echo 'YES' || echo 'NO')"