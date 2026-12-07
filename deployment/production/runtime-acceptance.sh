#!/usr/bin/env bash
# M5 runtime acceptance of a deployed server, with the REAL five WARs (run as root, read-only):
#
#   sudo bash deployment/production/runtime-acceptance.sh [report.json]
#
# Changes nothing: no restart, no deployment, no write to MongoDB, no secret printed.
# Each check prints PASS or FAIL; the JSON report (default /var/log/smart-museum/runtime-acceptance-
# <timestamp>.json) lists every check. Exit status 1 if any check fails.
#
# Covers: Java 21 and bounded memory of the WildFly process; listener bindings (8180, 8443, 9990,
# 27017 on loopback; only 22/80/443 [+8883 if ENABLE_MQTT=1] public); internal TLS (trusted with
# internal.crt, refused without it, host name checked, TLS 1.2+, SAN, expiry); CORE/IAM not reachable
# through the public listener; WildFly as the public edge (owns 80/443, trusted Let's Encrypt
# certificate, HTTP->HTTPS redirect, forged X-Forwarded-Proto ignored, HSTS/CSP, unknown hosts and
# the welcome page refused, Nginx off); API -> CORE/IAM -> authenticated MongoDB (health endpoints of the real
# WARs); MongoDB refuses unauthenticated access, accepts the application user with SCRAM-SHA-256
# and only readWrite on its database; MongoDB cache and memory limits and data on the dedicated
# volume; secret file permissions; deployed WARs equal to the recorded release.
set -euo pipefail
. "$(dirname "$0")/lib.sh"
[ "$(id -u)" = 0 ] || die "Run as root."
load_hosts
load_prod_env
for tool in curl openssl ss docker findmnt stat python3 sha256sum; do
  command -v "$tool" > /dev/null || die "$tool is required."
done

report=${1:-/var/log/smart-museum/runtime-acceptance-$(date -u +%Y%m%dT%H%M%SZ).json}
mkdir -p "$(dirname "$report")"
results=$(mktemp)
trap 'rm -f -- "$results"' EXIT
failures=0
container=${MONGO_CONTAINER:-smart-museum-prod-mongo}
CERT="$CONF/tls/internal.crt"

record() { # record <PASS|FAIL> <id> <detail>
  printf '%s  %-28s %s\n' "$1" "$2" "$3"
  printf '%s\t%s\t%s\n' "$1" "$2" "$3" >> "$results"
  [ "$1" = PASS ] || failures=$((failures + 1))
}
check() { # check <id> <detail> <command...>
  local id=$1 detail=$2
  shift 2
  if "$@" > /dev/null 2>&1; then record PASS "$id" "$detail"; else record FAIL "$id" "$detail"; fi
}
refused() { ! "$@"; }
proxied() { curl -fsS -m 10 --resolve "$1:443:127.0.0.1" "https://$1$2"; }
internal() { curl -fsS -m 10 --cacert "$CERT" "https://localhost:8443$1"; }
mongo_eval() { docker exec "$container" mongosh --quiet --norc --eval "$1"; }
# Authenticated as the application user; the password goes through the environment, never argv.
mongo_app_eval() {
  docker exec -e APP_PW="$JNOSQL_MONGODB_PASSWORD" "$container" mongosh --quiet --norc --eval "
    const d = db.getSiblingDB('$JNOSQL_MONGODB_AUTHENTICATION_SOURCE');
    d.auth({user: '$JNOSQL_MONGODB_USER', pwd: process.env.APP_PW, mechanism: '$JNOSQL_MONGODB_AUTHENTICATION_MECHANISM'});
    $1"
}

# ---- Java and WildFly process ---------------------------------------------------------------------
pid=$(systemctl show -p MainPID --value smart-museum-wildfly)
[ "${pid:-0}" != 0 ] || die "smart-museum-wildfly is not running."
java_bin=$(readlink -f "/proc/$pid/exe" 2> /dev/null || true)
jpid=$(pgrep -f org.jboss.as.standalone | head -1 || true)
cmdline=$(tr '\0' ' ' < "/proc/${jpid:-$pid}/cmdline" 2> /dev/null || true)
jexe=$(readlink -f "/proc/${jpid:-$pid}/exe" 2> /dev/null || echo "$java_bin")
check java-21 "WildFly JVM is Java 21 ($jexe)" sh -c "'$jexe' -version 2>&1 | grep -q 'version \"21'"
check jvm-heap-bounded "-Xmx set on the WildFly JVM" grep -q -- '-Xmx[0-9]' <<< "$cmdline"
check jvm-metaspace-bounded "-XX:MaxMetaspaceSize set" grep -q -- '-XX:MaxMetaspaceSize=' <<< "$cmdline"
check no-jvm-truststore "no JVM-wide javax.net.ssl.trustStore" refused grep -q -- '-Djavax.net.ssl.trustStore=' <<< "$cmdline"
check service-user "WildFly runs as smartmuseum" sh -c "[ \"\$(ps -o user= -p ${jpid:-$pid} | tr -d ' ')\" = smartmuseum ]"

# ---- Listeners ------------------------------------------------------------------------------------
listeners=$(ss -ltnH | awk '{print $4}')
for port in 8180 8443 9990 9993 27017; do
  bound=$(grep -E "[:.]$port\$" <<< "$listeners" || true)
  if [ -z "$bound" ] && [ "$port" = 9993 ]; then continue; fi
  if [ -n "$bound" ] && ! grep -vqE "^(127\.0\.0\.1|\[::1\]):$port\$" <<< "$bound"; then
    record PASS "loopback-$port" "$(tr '\n' ' ' <<< "$bound")"
  else
    record FAIL "loopback-$port" "expected 127.0.0.1 only, found: $(tr '\n' ' ' <<< "${bound:-nothing}")"
  fi
done
allowed='^(22|80|443)$'
[ "${ENABLE_MQTT:-0}" != 1 ] || allowed='^(22|80|443|8883)$'
# Loopback, including scoped addresses such as systemd-resolved's 127.0.0.53%lo:53, is not public.
public=$(grep -vE '^(127\.[0-9.]+(%[[:alnum:]]+)?|\[::1\](%[[:alnum:]]+)?|::1):' <<< "$listeners" | sed -E 's/.*[:.]([0-9]+)$/\1/' | sort -un || true)
unexpected=$(grep -vE "$allowed" <<< "$public" || true)
if [ -z "$unexpected" ]; then record PASS public-ports "public: $(tr '\n' ' ' <<< "$public")"
else record FAIL public-ports "unexpected public ports: $(tr '\n' ' ' <<< "$unexpected")"; fi

# ---- Internal TLS ---------------------------------------------------------------------------------
check tls-trusted-core "CORE /core/health over HTTPS with internal.crt" internal /core/health
check tls-trusted-iam "IAM /iam/health over HTTPS with internal.crt" internal /iam/health
check tls-untrusted-refused "refused with the system CAs only" refused curl -fsS -m 10 https://localhost:8443/core/health
check tls-hostname-checked "refused for another host name" refused curl -fsS -m 10 --cacert "$CERT" \
  --connect-to other.invalid:8443:127.0.0.1:8443 https://other.invalid:8443/core/health
check tls-no-tls11 "TLS 1.1 refused" refused sh -c "openssl s_client -connect 127.0.0.1:8443 -servername localhost -tls1_1 < /dev/null 2>&1 | grep -q 'Cipher is [A-Z]'"
check tls-san "certificate SAN has DNS:localhost" sh -c "openssl x509 -in '$CERT' -noout -ext subjectAltName | grep -q 'DNS:localhost'"
check tls-expiry "certificate valid for 30+ days" openssl x509 -in "$CERT" -noout -checkend 2592000
served_is_internal() {
  local served expected
  served=$(openssl s_client -connect 127.0.0.1:8443 -servername localhost < /dev/null 2> /dev/null | openssl x509 -noout -fingerprint -sha256)
  expected=$(openssl x509 -in "$CERT" -noout -fingerprint -sha256)
  [ -n "$served" ] && [ "$served" = "$expected" ]
}
check tls-served-cert "8443 serves internal.crt" served_is_internal
check tls-api-trust-config "INTERNAL_TLS_CA_CERT points to internal.crt" test "$INTERNAL_TLS_CA_CERT" = "$CERT"

# ---- Applications (real WARs) ---------------------------------------------------------------------
check api-health "API /api/health status UP and mongo UP (API -> CORE over TLS -> MongoDB)" \
  sh -c "curl -fsS -m 10 --resolve '$API_HOST:443:127.0.0.1' https://$API_HOST/api/health | grep -q '\"mongo\":\"UP\"'"
check core-health "CORE health mongo UP (authenticated)" sh -c "curl -fsS -m 10 --cacert '$CERT' https://localhost:8443/core/health | grep -q '\"mongo\":\"UP\"'"
check iam-health "IAM health mongo UP (authenticated)" sh -c "curl -fsS -m 10 --cacert '$CERT' https://localhost:8443/iam/health | grep -q '\"mongo\":\"UP\"'"
check core-not-public "CORE not served on the public listener" refused proxied "$API_HOST" /core/health
check iam-not-public "IAM not served on the public listener" refused proxied "$API_HOST" /iam/health
check client-served "Client PWA index on $CLIENT_HOST" proxied "$CLIENT_HOST" /
check admin-served "Admin PWA index on $ADMIN_HOST" proxied "$ADMIN_HOST" /
check ingest-needs-token "POST /api/ingest/measurements without token -> 401" sh -c \
  "[ \"\$(curl -s -o /dev/null -w '%{http_code}' -m 10 -X POST --resolve '$API_HOST:443:127.0.0.1' -H 'Content-Type: application/json' -d '{}' https://$API_HOST/api/ingest/measurements)\" = 401 ]"
check ai-chat-needs-token "POST /api/ai/chat without token -> 401" sh -c   "[ \"\$(curl -s -o /dev/null -w '%{http_code}' -m 10 -X POST --resolve '$API_HOST:443:127.0.0.1' -H 'Content-Type: application/json' -d '{\"message\":\"test\"}' https://$API_HOST/api/ai/chat)\" = 401 ]"
check mcp-needs-token "POST /api/mcp without token -> 401" sh -c   "[ \"\$(curl -s -o /dev/null -w '%{http_code}' -m 10 -X POST --resolve '$API_HOST:443:127.0.0.1' -H 'Content-Type: application/json' -d '{}' https://$API_HOST/api/mcp)\" = 401 ]"

# ---- Public edge: WildFly serves 80/443 itself (no reverse proxy) ------------------------------------
pub() { curl -sS -m 10 --resolve "$1:443:127.0.0.1" "${@:3}" "https://$1$2"; }
edge_owner_is_java() { ss -ltnpH 'sport = :443' | grep -q '"java"' && ss -ltnpH 'sport = :80' | grep -q '"java"'; }
edge_cert_trusted() {
  local h
  for h in $PUBLIC_HOSTS; do
    openssl s_client -connect 127.0.0.1:443 -servername "$h" -verify_hostname "$h" < /dev/null 2>&1 \
      | grep -q 'Verify return code: 0 (ok)' || return 1
  done
}
edge_redirects() {
  local out
  out=$(curl -s -o /dev/null -m 10 -w '%{http_code} %{redirect_url}' --resolve "$API_HOST:80:127.0.0.1" "http://$API_HOST/api/health")
  [[ "$out" =~ ^30[1278]\ https://$API_HOST/api/health$ ]]
}
edge_headers() {
  local h
  h=$(pub "$CLIENT_HOST" / -o /dev/null -D -)
  grep -qi '^strict-transport-security: max-age=' <<< "$h" && grep -qi '^content-security-policy: ' <<< "$h" \
    && grep -qi '^x-content-type-options: nosniff' <<< "$h"
}
edge_status() { [ "$(curl -s -o /dev/null -m 10 -w '%{http_code}' "${@:2}")" = "$1" ]; }
edge_xff_ignored() { # a forged X-Forwarded-Proto on port 80 must not avoid the redirect
  local code
  code=$(curl -s -o /dev/null -m 10 -w '%{http_code}' -H 'X-Forwarded-Proto: https' --resolve "$API_HOST:80:127.0.0.1" "http://$API_HOST/api/health")
  [[ "$code" =~ ^30[1278]$ ]]
}
check edge-owner "WildFly (java) owns ports 80 and 443" edge_owner_is_java
check edge-cert "Let's Encrypt certificate on 443 trusted for every public name" edge_cert_trusted
check edge-cert-expiry "public certificate valid for 14+ days" sh -c "openssl s_client -connect 127.0.0.1:443 -servername '$API_HOST' < /dev/null 2> /dev/null | openssl x509 -noout -checkend 1209600"
check edge-tls11-refused "TLS 1.1 refused on 443" refused sh -c "openssl s_client -connect 127.0.0.1:443 -servername '$API_HOST' -tls1_1 < /dev/null 2>&1 | grep -q 'Cipher is [A-Z]'"
check edge-redirect "HTTP 80 redirects to HTTPS" edge_redirects
check edge-forwarded-ignored "forged X-Forwarded-Proto on port 80 is ignored" edge_xff_ignored
check edge-headers "HSTS, CSP and nosniff on the Client host" edge_headers
check edge-api-health "https://$API_HOST/api/health mongo UP" sh -c "curl -fsS -m 10 --resolve '$API_HOST:443:127.0.0.1' 'https://$API_HOST/api/health' | grep -q '\"mongo\":\"UP\"'"
check edge-core-hidden "/core/health is 404 on the public API host" edge_status 404 --resolve "$API_HOST:443:127.0.0.1" "https://$API_HOST/core/health"
check edge-unknown-host "unknown host names get 404" edge_status 404 -H 'Host: unknown.invalid' http://127.0.0.1/
check edge-no-welcome "no WildFly welcome page or http-invoker by IP" edge_status 404 http://127.0.0.1/wildfly-services
edge_client_redirect() { # every old Client name -> 301 https://CLIENT_HOST/same/path?query, on 443 and 80
  local h out
  for h in $CLIENT_REDIRECT_HOSTS; do
    out=$(curl -s -o /dev/null -m 10 -w '%{http_code} %{redirect_url}' --resolve "$h:443:127.0.0.1" "https://$h/zones?x=1")
    [ "$out" = "301 https://$CLIENT_HOST/zones?x=1" ] || return 1
    out=$(curl -s -o /dev/null -m 10 -w '%{http_code} %{redirect_url}' --resolve "$h:80:127.0.0.1" "http://$h/")
    [ "$out" = "301 https://$CLIENT_HOST/" ] || return 1
  done
}
if [ -n "$CLIENT_REDIRECT_HOSTS" ]; then
  check edge-client-redirect "old Client names ($CLIENT_REDIRECT_HOSTS) -> 301 https://$CLIENT_HOST" edge_client_redirect
fi
check edge-nginx-off "Nginx is not serving (stopped or absent)" refused systemctl is-active --quiet nginx

# ---- MongoDB authentication, configuration and storage ------------------------------------------
check mongo-config "prod.env: user smartmuseum, source/database smart_museum_prod, SCRAM-SHA-256" sh -c \
  "[ '$JNOSQL_MONGODB_USER' = smartmuseum ] && [ '$JNOSQL_MONGODB_AUTHENTICATION_SOURCE' = smart_museum_prod ] && [ '$JNOSQL_DOCUMENT_DATABASE' = smart_museum_prod ] && [ '$JNOSQL_MONGODB_AUTHENTICATION_MECHANISM' = SCRAM-SHA-256 ]"
unauthenticated_refused() {
  local out
  out=$(mongo_eval "db.getSiblingDB('$JNOSQL_DOCUMENT_DATABASE').getCollectionNames()" 2>&1 || true)
  grep -qiE 'unauthorized|requires authentication' <<< "$out"
}
app_authenticated() {
  mongo_app_eval "print(d.runCommand({connectionStatus:1}).authInfo.authenticatedUsers.length)" | grep -qx 1
}
app_roles_only_readwrite() {
  mongo_app_eval "print(JSON.stringify(d.runCommand({connectionStatus:1}).authInfo.authenticatedUserRoles))" \
    | grep -qxF "[{\"role\":\"readWrite\",\"db\":\"$JNOSQL_DOCUMENT_DATABASE\"}]"
}
# MongoDB 7 answers listDatabases for any user, filtered to the databases it may use:
# check that filtered list, and that the full list (authorizedDatabases:false) is refused.
app_sees_only_own_database() {
  mongo_app_eval "print(JSON.stringify(db.adminCommand({listDatabases:1, nameOnly:true}).databases.map(x => x.name)))" \
    | grep -qxF "[\"$JNOSQL_DOCUMENT_DATABASE\"]"
}
app_can_list_all_databases() {
  mongo_app_eval "print(db.adminCommand({listDatabases:1, nameOnly:true, authorizedDatabases:false}).ok)" 2> /dev/null \
    | grep -qx 1
}
check mongo-unauth-refused "unauthenticated listCollections refused" unauthenticated_refused
check mongo-app-auth "application user authenticates ($JNOSQL_MONGODB_AUTHENTICATION_MECHANISM)" app_authenticated
check mongo-app-roles "application user has only readWrite on $JNOSQL_DOCUMENT_DATABASE" app_roles_only_readwrite
check mongo-app-db-visible "application user sees only $JNOSQL_DOCUMENT_DATABASE" app_sees_only_own_database
check mongo-app-no-admin "application user cannot list every database" refused app_can_list_all_databases
mongod_args=$(docker inspect -f '{{join .Args " "}}' "$container" 2> /dev/null || true)
check mongo-cache-capped "mongod started with --wiredTigerCacheSizeGB ($mongod_args)" grep -q -- '--wiredTigerCacheSizeGB' <<< "$mongod_args"
mem=$(docker inspect -f '{{.HostConfig.Memory}}' "$container")
check mongo-mem-limit "container memory limit $((mem / 1048576)) MB" test "$mem" -gt 0
data_dir=$(docker inspect -f '{{range .Mounts}}{{if eq .Destination "/data/db"}}{{.Source}}{{end}}{{end}}' "$container")
data_mount=$(findmnt -n -o TARGET --target "$data_dir" 2> /dev/null || echo unknown)
check mongo-data-volume "data $data_dir on mount $data_mount (not /)" test "$data_mount" != /
check mongo-loopback-publish "Docker publishes 27017 on 127.0.0.1 only" sh -c \
  "docker port '$container' 27017 | grep -vq '^127\.0\.0\.1:' && exit 1 || exit 0"

# ---- Secrets and release ------------------------------------------------------------------------
check perm-prod-env "prod.env root 600" sh -c "[ \"\$(stat -c '%U %a' '$CONF/prod.env')\" = 'root 600' ]"
check perm-mongo-env "mongo.env root 600" sh -c "[ \"\$(stat -c '%U %a' '$CONF/mongo.env')\" = 'root 600' ]"
check perm-tls-dir "tls/ smartmuseum 700" sh -c "[ \"\$(stat -c '%U %a' '$CONF/tls')\" = 'smartmuseum 700' ]"
check perm-keystore "internal.p12 smartmuseum 600" sh -c "[ \"\$(stat -c '%U %a' '$CONF/tls/internal.p12')\" = 'smartmuseum 600' ]"
check release-recorded "deployed WARs equal releases/current.sha256" sh -c \
  "cd '$WILDFLY_HOME/standalone/deployments' && sha256sum -c --quiet '$BASE/releases/current.sha256'"

# ---- Report -------------------------------------------------------------------------------------
python3 -I - "$results" "$report" "$(hostname)" << 'PY'
import datetime, json, sys
rows = [line.rstrip("\n").split("\t", 2) for line in open(sys.argv[1], encoding="utf-8") if line.strip()]
checks = [{"status": s, "id": i, "detail": d} for s, i, d in rows]
summary = {
    "kind": "smart-museum-runtime-acceptance",
    "host": sys.argv[3],
    "executed_at": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
    "passed": sum(c["status"] == "PASS" for c in checks),
    "failed": sum(c["status"] != "PASS" for c in checks),
    "checks": checks,
}
json.dump(summary, open(sys.argv[2], "w", encoding="utf-8"), indent=2)
print(f"\n{summary['passed']} passed, {summary['failed']} failed. Report: {sys.argv[2]}")
PY
chmod 600 "$report"
[ "$failures" -eq 0 ]
