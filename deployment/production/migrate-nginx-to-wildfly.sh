#!/usr/bin/env bash
# One-time migration of a running server from "Nginx in front of WildFly" to "WildFly serves 80/443".
#
#   sudo bash deployment/production/migrate-nginx-to-wildfly.sh            check, back up, migrate, verify
#   sudo bash deployment/production/migrate-nginx-to-wildfly.sh --check    read-only: what would happen
#   sudo bash deployment/production/migrate-nginx-to-wildfly.sh --rollback [backup dir]
#                                                                           back to Nginx from a backup
#
# Run from an up-to-date checkout of main (the new configure-wildfly.sh, CLI template and service).
# Downtime: from "stop WildFly" to "WildFly answers on 443", usually 1-2 minutes (the five WARs redeploy).
# Backups (root only) in /root/smart-museum-edge-backup-<timestamp>/: standalone.xml, the systemd unit,
# /etc/nginx, the certbot renewal file. If any step or check fails, the previous state is restored
# automatically (Nginx back on 80/443, previous WildFly configuration) and the script exits 1.
# Nginx is stopped and disabled but NOT uninstalled, so --rollback stays possible.
# Never touches MongoDB, the WARs, prod.env secrets or the Let's Encrypt certificate itself.
set -euo pipefail
. "$(dirname "$0")/lib.sh"
[ "$(id -u)" = 0 ] || die "Run as root."
load_hosts
UNIT=/etc/systemd/system/smart-museum-wildfly.service
CONFIG="$WILDFLY_HOME/standalone/configuration/standalone.xml"
LE=/etc/letsencrypt/live/smart-museum
RENEWAL=/etc/letsencrypt/renewal/smart-museum.conf
say() { printf '[migrate] %s\n' "$*"; }

java_on_443() { ss -ltnpH 'sport = :443' 2> /dev/null | grep -q '"java"'; }
https_ok() { # https_ok <host> <path> <grep>
  curl -fsS -m 10 --resolve "$1:443:127.0.0.1" "https://$1$2" 2> /dev/null | grep -q "$3"
}

restore() { # restore <backup dir>
  local b=$1
  say "Restoring the Nginx edge from $b ..."
  systemctl stop smart-museum-wildfly || true
  [ -f "$b/standalone.xml" ] && cp -p "$b/standalone.xml" "$CONFIG"
  [ -f "$b/smart-museum-wildfly.service" ] && cp -p "$b/smart-museum-wildfly.service" "$UNIT"
  [ -f "$b/smart-museum.conf.renewal" ] && cp -p "$b/smart-museum.conf.renewal" "$RENEWAL"
  systemctl daemon-reload
  systemctl enable nginx > /dev/null 2>&1 || true
  systemctl start nginx
  systemctl start smart-museum-wildfly
  for _ in $(seq 1 90); do
    curl -fsS -m 5 --resolve "$API_HOST:443:127.0.0.1" "https://$API_HOST/api/health" 2> /dev/null | grep -q '"mongo":"UP"' && break
    sleep 2
  done
  say "Rollback done: Nginx serves 80/443 again. Check: curl https://$API_HOST/api/health"
}

case "${1:-}" in
  --rollback)
    b=${2:-$(ls -1d /root/smart-museum-edge-backup-* 2> /dev/null | sort | tail -1)}
    [ -n "$b" ] && [ -f "$b/standalone.xml" ] || die "No migration backup found (give its directory)."
    restore "$b"
    exit 0 ;;
  --check | "") ;;
  *) die "unknown argument $1" ;;
esac

# ---- Preflight (read-only) -------------------------------------------------------------------------
problems=0
check() { if "${@:2}" > /dev/null 2>&1; then say "OK   $1"; else say "FAIL $1"; problems=$((problems + 1)); fi; }
check "WildFly service active" systemctl is-active --quiet smart-museum-wildfly
check "Let's Encrypt certificate present ($LE/fullchain.pem)" test -s "$LE/fullchain.pem"
check "Let's Encrypt private key present ($LE/privkey.pem)" test -s "$LE/privkey.pem"
check "certificate valid for 7+ days" openssl x509 -in "$LE/fullchain.pem" -noout -checkend 604800
check "prod.env has TLS_KEYSTORE_PASSWORD" grep -q '^TLS_KEYSTORE_PASSWORD=.' "$CONF/prod.env"
check "new CLI template in this checkout" grep -q 'museumPublicSSC' "$HERE/wildfly-production.cli.template"
check "new systemd unit in this checkout" grep -q 'CAP_NET_BIND_SERVICE' "$HERE/smart-museum-wildfly.service"
check "API healthy before migration" https_ok "$API_HOST" /api/health '"mongo":"UP"'
check "ufw allows 80 and 443" sh -c "ufw status | grep -qE '^80/tcp +ALLOW' && ufw status | grep -qE '^443/tcp +ALLOW'"
if java_on_443; then say "Already migrated: WildFly owns port 443. Nothing to do."; exit 0; fi
[ "$problems" = 0 ] || die "$problems preflight check(s) failed; nothing was changed."
if [ "${1:-}" = --check ]; then say "Preflight passed. Run without --check to migrate."; exit 0; fi

# ---- Backup ----------------------------------------------------------------------------------------
backup="/root/smart-museum-edge-backup-$(date +%Y%m%d-%H%M%S)"
mkdir -m 700 "$backup"
cp -p "$CONFIG" "$backup/standalone.xml"
cp -p "$UNIT" "$backup/smart-museum-wildfly.service"
[ -f "$RENEWAL" ] && cp -p "$RENEWAL" "$backup/smart-museum.conf.renewal"
tar -C / -czf "$backup/etc-nginx.tar.gz" etc/nginx 2> /dev/null || true
say "Backup in $backup"

fail() { say "FAILED: $*"; restore "$backup"; exit 1; }

# ---- Migration -------------------------------------------------------------------------------------
say "1/6 Public key store from the current Let's Encrypt certificate"
bash "$HERE/install-public-cert.sh" --no-reload || fail "install-public-cert.sh"
say "2/6 Stop WildFly and apply the WildFly-edge configuration"
systemctl stop smart-museum-wildfly
bash "$HERE/configure-wildfly.sh" || fail "configure-wildfly.sh"
chown -R smartmuseum:smartmuseum "$WILDFLY_HOME/standalone"
install -m 644 "$HERE/smart-museum-wildfly.service" "$UNIT"
systemctl daemon-reload
say "3/6 Stop and disable Nginx (kept installed for rollback)"
systemctl stop nginx || true
systemctl disable nginx > /dev/null 2>&1 || true
say "4/6 Start WildFly on 80/443"
systemctl start smart-museum-wildfly || fail "WildFly did not start"
ready=0
for _ in $(seq 1 120); do
  if java_on_443 && https_ok "$API_HOST" /api/health '"mongo":"UP"'; then ready=1; break; fi
  sleep 2
done
[ "$ready" = 1 ] || fail "WildFly did not answer https://$API_HOST/api/health within 4 minutes"

say "5/6 Verify the public edge"
openssl s_client -connect 127.0.0.1:443 -servername "$API_HOST" -verify_hostname "$API_HOST" < /dev/null 2>&1 \
  | grep -q 'Verify return code: 0 (ok)' || fail "certificate not trusted for $API_HOST on 443"
for h in "$CLIENT_HOST" "$ADMIN_HOST"; do
  https_ok "$h" / '<' || fail "https://$h/ not served"
done
code=$(curl -s -o /dev/null -m 10 -w '%{http_code} %{redirect_url}' --resolve "$API_HOST:80:127.0.0.1" "http://$API_HOST/api/health")
[[ "$code" =~ ^30[1278]\ https://$API_HOST/api/health$ ]] || fail "HTTP is not redirected to HTTPS ($code)"
curl -sI -m 10 --resolve "$CLIENT_HOST:443:127.0.0.1" "https://$CLIENT_HOST/" | grep -qi '^strict-transport-security:' \
  || fail "HSTS header missing"
curl -sI -m 10 --resolve "$CLIENT_HOST:443:127.0.0.1" "https://$CLIENT_HOST/" | grep -qi '^content-security-policy:' \
  || fail "CSP header missing"
[ "$(curl -s -o /dev/null -m 10 -w '%{http_code}' --resolve "$API_HOST:443:127.0.0.1" "https://$API_HOST/core/health")" = 404 ] \
  || fail "/core is reachable on the public API host"
[ "$(curl -s -o /dev/null -m 10 -w '%{http_code}' -H 'Host: unknown.invalid' http://127.0.0.1/)" = 404 ] \
  || fail "unknown host names are served"

say "6/6 Certificate renewal through WildFly"
bash "$HERE/enable-https.sh" || fail "enable-https.sh (renewal through WildFly)"

say "Done: WildFly serves 80/443 directly; Nginx is stopped and disabled (still installed)."
say "Rollback if needed: sudo bash $HERE/migrate-nginx-to-wildfly.sh --rollback $backup"
say "Next: sudo bash $HERE/runtime-acceptance.sh"
