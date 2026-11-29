#!/usr/bin/env bash
#
# Smart Museum Linux Deployment Script
# Deploys the five WAR artifacts to WildFly 42.x on Linux.
# Supports initial deployment, update, health check, and rollback.
#
# Usage:
#   ./deploy-linux.sh --war-path <path-to-war> --application <core|api|iam|client|admin> [--wildfly-home <path>] [--mode <init|update>]
#
#   --war-path       Absolute or relative path to the .war file (required for --mode update)
#   --application    One of: core, api, iam, client, admin (required)
#   --wildfly-home   Path to WildFly installation directory (default: WILDFLY_HOME env var, then ./wildfly)
#   --mode           init    : initial deployment (no existing WAR replaced)
#                     update : replace existing WAR with backup (default: init)
#                     rollback: restore previous WAR from backup
#   --health         health check after deployment (default: true)
#   --no-backup      skip backup creation (NOT recommended)
#
# Environment variables:
#   WILDFLY_HOME       Path to WildFly 42 installation (overrides --wildfly-home default)
#   SMART_MUSEUM_ENV   Profile: dev or prod (default: dev)
#   JNOSQL_MONGODB_HOST, etc.  Loaded by WildFly Elytron on startup
#

set -euo pipefail

REPO_ROOT="$(cd "$(dirname "$0")/.." && pwd)"
LOG_DIR="${REPO_ROOT}/deployment/logs"
mkdir -p "$LOG_DIR"

# ---- Defaults ----
DEFAULT_WILDFLY_HOME="${REPO_ROOT}/wildfly"
WILDFLY_HOME="${WILDFLY_HOME:-$DEFAULT_WILDFLY_HOME}"
APPLICATION=""
WAR_PATH=""
MODE="init"
DO_HEALTH=true
SKIP_BACKUP=false

# ---- Parse arguments ----
while (( "$#" )); do
    case "$1" in
        --war-path)
            WAR_PATH="$2"
            shift 2
            ;;
        --application)
            APPLICATION="$2"
            shift 2
            ;;
        --wildfly-home)
            WILDFLY_HOME="$2"
            shift 2
            ;;
        --mode)
            MODE="$2"
            shift 2
            ;;
        --no-backup)
            SKIP_BACKUP=true
            shift
            ;;
        --health)
            DO_HEALTH="${2:-true}"
            shift 2
            ;;
        --help|-h)
            echo "Usage: $0 --application <core|api|iam|client|admin> [options]"
            echo ""
            echo "  --war-path       Path to the .war file (required for --mode update)"
            echo "  --wildfly-home   WildFly installation directory"
            echo "  --mode           init|update|rollback (default: init)"
            echo "  --health         Run health check after deployment (default: true)"
            echo "  --no-backup      Skip backup creation (not recommended)"
            echo "  -h, --help       Show this help message"
            exit 0
            ;;
        *)
            echo "Unknown option: $1" >&2
            exit 1
            ;;
    esac
done

# ---- Validation ----
if [ -z "$APPLICATION" ]; then
    echo "ERROR: --application is required." >&2
    exit 1
fi

# Valid application names and WAR names
declare -A APP_NAMES=(
    ["core"]="smart-museum-core.war"
    ["api"]="smart-museum.war"
    ["iam"]="smart-museum-iam.war"
    ["client"]="smart-museum-client.war"
    ["admin"]="smart-museum-admin.war"
)

if [ -z "${APP_NAMES[$APPLICATION]+x}" ]; then
    echo "ERROR: Unknown application '$APPLICATION'. Must be one of: core, api, iam, client, admin." >&2
    exit 1
fi

WAR_NAME="${APP_NAMES[$APPLICATION]}"
WAR_FILE="${WAR_PATH:-$REPO_ROOT/middleware/core/target/smart-museum-core.war}"  # placeholder, will be corrected per app

# For non-core apps, find the WAR relative to REPO_ROOT
case "$APPLICATION" in
    api)      WAR_FILE="$REPO_ROOT/middleware/api/target/smart-museum.war" ;;
    iam)      WAR_FILE="$REPO_ROOT/middleware/iam/target/smart-museum-iam.war" ;;
    client)   WAR_FILE="$REPO_ROOT/pwa-client/deployment/target/smart-museum-client.war" ;;
    admin)    WAR_FILE="$REPO_ROOT/pwa-admin/deployment/target/smart-museum-admin.war" ;;
    core)     WAR_FILE="$REPO_ROOT/middleware/core/target/smart-museum-core.war" ;;
esac

if [ ! -f "$WAR_FILE" ]; then
    echo "ERROR: WAR file not found at: $WAR_FILE" >&2
    echo "       Build the WAR first with: ./deployment/build-linux.sh" >&2
    exit 1
fi

# ---- WildFly validation ----
if [ ! -d "$WILDFLY_HOME" ]; then
    echo "ERROR: WildFly home directory not found: $WILDFLY_HOME" >&2
    exit 1
fi

cli_bin="$WILDFLY_HOME/bin/jboss-cli.sh"
if [ ! -x "$cli_bin" ]; then
    echo "ERROR: WildFly CLI script not found or not executable: $cli_bin" >&2
    exit 1
fi

deployments_dir="$WILDFLY_HOME/standalone/deployments"
if [ ! -d "$deployments_dir" ]; then
    echo "ERROR: WildFly standalone/deployments directory not found: $deployments_dir" >&2
    exit 1
fi

# ---- Environment ----
PROFILE="${SMART_MUSEUM_ENV:-dev}"
log() {
    echo "[$(date -Iseconds)] $*" | tee -a "$LOG_DIR/deploy-$APPLICATION.log"
}
abort() {
    echo "ERROR: $*" >&2
    exit 1
}

log "=== Smart Museum Linux Deployment ==="
log "Application: $APPLICATION"
log "Mode: $MODE"
log "WildFly home: $WILDFLY_HOME"
log "WAR file: $WAR_FILE"
log "Profile: $PROFILE"

# ---- Backup / Rollback setup ----
BACKUP_DIR="$WILDFLY_HOME/standalone/m2-backups"
TIMESTAMP=$(date -u +%Y%m%d-%H%M%S)
CURRENT_WAR="$deployments_dir/$WAR_NAME"
ROLLBACK_WAR="$BACKUP_DIR/${TIMESTAMP}-$WAR_NAME"

if [ "$MODE" = "init" ] || [ "$MODE" = "update" ]; then
    if [ "$SKIP_BACKUP" = "false" ]; then
        if [ -f "$CURRENT_WAR" ]; then
            mkdir -p "$BACKUP_DIR"
            cp "$CURRENT_WAR" "$ROLLBACK_WAR"
            log "Backup created: $ROLLBACK_WAR"
            if [ ! -f "$ROLLBACK_WAR" ]; then
                abort "Backup creation FAILED: could not copy $CURRENT_WAR"
            fi
        else
            log "No existing WAR to backup (initial deployment)."
        fi
    else
        log "Backup skipped per --no-backup flag."
    fi
fi

# ---- Rollback mode ----
if [ "$MODE" = "rollback" ]; then
    # Find the most recent backup
    backups=($(ls -t "$BACKUP_DIR"/${WAR_NAME}-* 2>/dev/null))
    if [ ${#backups[@]} -eq 0 ]; then
        abort "No backups found for $WAR_NAME in $BACKUP_DIR. Cannot rollback."
    fi
    RESTORE_WAR="${backups[0]}"
    log "Rolling back to: $RESTORE_WAR"
    # Copy backup to staging, then move to deployments
    staging="$deployments_dir/${WAR_NAME}.m2-staging"
    cp "$RESTORE_WAR" "$staging"
    # Remove any old markers
    rm -f "$deployments_dir/${WAR_NAME}.deployed" "$deployments_dir/${WAR_NAME}.failed"
    # Move staging to deployment
    mv "$staging" "$CURRENT_WAR"
    log "Rollback: $WAR_NAME restored from $RESTORE_WAR"
    # Run health check
    if [ "$DO_HEALTH" = "true" ]; then
        log "Running health check after rollback..."
        # Quick check: see if WildFly recognizes the deployment
        "$cli_bin" --connect --command="/deployment=$WAR_NAME:read-attribute(name=status)" >/dev/null 2>&1 && \
            log "WildFly reports deployment OK after rollback." || \
            log "WildFly deployment status check returned non-zero (may be expected during startup)."
    fi
    log "=== ROLLBACK COMPLETE ==="
    exit 0
fi

# ---- Pre-deployment: Stage the WAR ----
staging="$deployments_dir/${WAR_NAME}.m2-staging"
log "Staging $WAR_NAME to $staging"
cp "$WAR_FILE" "$staging"
log "Verifying WAR hash..."
war_hash=$(sha256sum "$WAR_FILE" | awk '{print $1}')
staging_hash=$(sha256sum "$staging" | awk '{print $1}')
if [ "$war_hash" != "$staging_hash" ]; then
    abort "WAR hash mismatch: source=$war_hash staging=$staging_hash"
fi
log "WAR hash verified."

# ---- Remove old markers ----
rm -f "$deployments_dir/${WAR_NAME}.deployed" "$deployments_dir/${WAR_NAME}.failed"

# ---- Trigger deployment via WildFly CLI ----
expected_name="$WAR_NAME"
log "Triggering WildFly deployment of $expected_name..."
"$cli_bin" --connect --command="deploy $staging" >/dev/null 2>&1
deployment_ok=false
last_status="WildFly has not reported deployment status yet."
cli_check_interval_seconds=15
deployment_timeout_seconds=180
started_at=$(date -u +%s)
next_cli_check=$started_at

while (( ($(date -u +%s) - started_at) < deployment_timeout_seconds )); do
    if [ -f "$deployments_dir/${WAR_NAME}.failed" ]; then
        last_status=$(cat "$deployments_dir/${WAR_NAME}.failed" 2>/dev/null || echo "unknown")
        break
    fi
    if [ -f "$deployments_dir/${WAR_NAME}.deployed" ]; then
        deployment_ok=true
        break
    fi

    if (( ($(date -u +%s) - started_at) >= next_cli_check )); then
        status_cmd="--command=/deployment=$expected_name:read-attribute(name=status)"
        cli_output=$("$cli_bin" --connect --output-json $status_cmd 2>/dev/null) || true
        cli_exit=$?
        if [ "$cli_exit" -eq 0 ]; then
            try_parse=$(echo "$cli_output" | python3 -c "import sys,json; d=json.load(sys.stdin); print('ok' if d.get('outcome')=='success' and d.get('result')=='OK' else 'fail')" 2>/dev/null) || echo "fail"
            if [ "$try_parse" = "ok" ]; then
                deployment_ok=true
                break
            fi
        fi
        last_status=$($try_parse 2>/dev/null || echo "WildFly status check failed")
        next_cli_check=$(date -u +$(( $(date -u +%s) + cli_check_interval_seconds ))
    fi
    sleep 2
done

# ---- Post-deployment ----
if [ "$deployment_ok" = "true" ]; then
    # Create deployed marker
    touch "$deployments_dir/${WAR_NAME}.deployed"
    log "$expected_name deployed successfully and WildFly reports status OK."

    # Health check (optional)
    if [ "$DO_HEALTH" = "true" ]; then
        log "Running health check after deployment..."
        # Verify the deployment is visible and the context is accessible
        # For the API, check /api/health; for core, check /core/health; etc.
        case "$APPLICATION" in
            api)
                health_result=$("$cli_bin" --connect --command="/host=default/server=default-server/application=deployer/deployment=smart-museum:read-resource" 2>/dev/null | python3 -c "
import sys,json
try:
    data=json.load(sys.stdin)
    # Check that the WAR is listed
    print('WAR listed' if 'smart-museum' in str(data) else 'not listed')
except: print('error')
" 2>/dev/null) || health_result="check skipped"
                log "API health check: $health_result"
                ;;
            core)
                log "Core health check: verifying WildFly recognizes deployment..."
                "$cli_bin" --connect --command="/deployment=$expected_name:read-attribute(name=status)" >/dev/null 2>&1 && \
                    log "Core deployment status: OK" || \
                    log "Core deployment status: check manually"
                ;;
            iam)
                log "IAM health check: verifying WildFly deployment..."
                "$cli_bin" --connect --command="/deployment=$expected_name:read-attribute(name=status)" >/dev/null 2>&1 && \
                    log "IAM deployment status: OK" || \
                    log "IAM deployment status: check manually"
                ;;
            client|admin)
                log "PWA deployment status: verifying WildFly recognizes deployment..."
                "$cli_bin" --connect --command="/deployment=$expected_name:read-attribute(name=status)" >/dev/null 2>&1 && \
                    log "PWA deployment status: OK" || \
                    log "PWA deployment status: check manually"
                ;;
        esac
    fi

    log "=== DEPLOYMENT COMPLETE ==="
else
    # Deployment failed - restore backup if available
    if [ -f "$ROLLBACK_WAR" ] && [ "$MODE" = "update" ]; then
        log "Deployment FAILED. Restoring backup: $ROLLBACK_WAR"
        staging="$deployments_dir/${WAR_NAME}.m2-staging"
        cp "$ROLLBACK_WAR" "$staging"
        mv "$staging" "$CURRENT_WAR"
        log "Rollback: $WAR_NAME restored from verified backup."
    fi

    # Create failed marker
    touch "$deployments_dir/${WAR_NAME}.failed"

    last_status="Deployment timeout or failure after $deployment_timeout_seconds seconds."
    if [ -n "$last_status" ] && [ "$last_status" != "WildFly has not reported deployment status yet." ]; then
        log "Last WildFly status: $last_status"
    fi

    log "Deployment FAILED for $expected_name."
    log "See $LOG_DIR/deploy-$APPLICATION.log for full details."
    exit 1
fi