#!/usr/bin/env bash
# Periodic health check of the production server (read-only), run by smart-museum-health.timer.
#
#   healthcheck.sh          prints one line per check, writes $STATUS_FILE, exit 1 if any check FAILs
#
# Checks: API health (API -> CORE -> MongoDB) on the loopback listener, public HTTPS on the API host,
# WildFly service, MongoDB container health, free space on / and on the data volume, days left on the
# public certificate, age of the newest database backup. Results go to the journal
# (journalctl -u smart-museum-health) and to STATUS_FILE (default /var/log/smart-museum/health.txt).
# Thresholds: DISK_MIN_FREE_PCT (default 15), CERT_MIN_DAYS (14), BACKUP_MAX_AGE_HOURS (30).
# Prints no secret and changes nothing on the server.
set -uo pipefail
. "$(dirname "$0")/lib.sh"
load_hosts
STATUS_FILE=${STATUS_FILE:-/var/log/smart-museum/health.txt}
DISK_MIN_FREE_PCT=${DISK_MIN_FREE_PCT:-15}
CERT_MIN_DAYS=${CERT_MIN_DAYS:-14}
BACKUP_MAX_AGE_HOURS=${BACKUP_MAX_AGE_HOURS:-30}
BACKUP_DIR=${BACKUP_DIR:-/srv/smart-museum/backups}
CERT=${CERT:-/etc/letsencrypt/live/smart-museum/fullchain.pem}
MONGO_CONTAINER=${MONGO_CONTAINER:-smart-museum-prod-mongo}
DATA_MOUNT=${DATA_MOUNT:-/srv/smart-museum}

lines=()
failed=0
result() { # result <OK|WARN|FAIL> <check> <detail>
  lines+=("$(printf '%-4s %-16s %s' "$1" "$2" "$3")")
  [ "$1" != FAIL ] || failed=$((failed + 1))
}

# Local HTTPS on 443 (certificate checked): the plain 8180 listener redirects to HTTPS since WildFly is the edge.
if curl -fsS -m 10 --resolve "$API_HOST:443:127.0.0.1" "https://$API_HOST/api/health" 2> /dev/null \
  | grep -q '"mongo":"UP"'; then result OK api "status UP, mongo UP"
else result FAIL api "no healthy answer from https://$API_HOST/api/health on this server"; fi

code=$(curl -s -o /dev/null -m 10 -w '%{http_code}' --resolve "$API_HOST:443:127.0.0.1" "https://$API_HOST/api/health" 2> /dev/null)
if [ "$code" = 200 ]; then result OK https "https://$API_HOST/api/health 200"
else result FAIL https "https://$API_HOST/api/health answered ${code:-nothing}"; fi

if systemctl is-active --quiet smart-museum-wildfly; then result OK wildfly "active"
else result FAIL wildfly "smart-museum-wildfly is not active"; fi

state=$(docker inspect -f '{{.State.Health.Status}}' "$MONGO_CONTAINER" 2> /dev/null || echo missing)
if [ "$state" = healthy ]; then result OK mongodb "container healthy"
else result FAIL mongodb "container $MONGO_CONTAINER: $state"; fi

for m in / "$DATA_MOUNT"; do
  used=$(df -P "$m" 2> /dev/null | awk 'NR == 2 { gsub("%", "", $5); print $5 }')
  if [ -z "$used" ]; then result FAIL "disk $m" "not mounted or unreadable"; continue; fi
  free=$((100 - used))
  if [ "$free" -ge "$DISK_MIN_FREE_PCT" ]; then result OK "disk $m" "$free% free"
  else result FAIL "disk $m" "only $free% free (minimum $DISK_MIN_FREE_PCT%)"; fi
done

if [ -s "$CERT" ]; then
  end=$(openssl x509 -in "$CERT" -noout -enddate 2> /dev/null | cut -d= -f2)
  days=$(( ($(date -d "$end" +%s) - $(date +%s)) / 86400 ))
  if [ "$days" -ge "$CERT_MIN_DAYS" ]; then result OK certificate "$days days left"
  else result FAIL certificate "$days days left (renewal should have happened at 30)"; fi
else result FAIL certificate "$CERT missing"; fi

newest=$(find "$BACKUP_DIR" -maxdepth 1 -type f -name 'smart_museum_prod-*.archive.gz' -printf '%T@\n' 2> /dev/null | sort -n | tail -1)
if [ -n "$newest" ]; then
  age=$(( ($(date +%s) - ${newest%.*}) / 3600 ))
  if [ "$age" -le "$BACKUP_MAX_AGE_HOURS" ]; then result OK backup "newest is ${age} h old"
  else result FAIL backup "newest is ${age} h old (maximum $BACKUP_MAX_AGE_HOURS h)"; fi
else result FAIL backup "no backup in $BACKUP_DIR"; fi

summary="$(date -u +%FT%TZ) $([ "$failed" = 0 ] && echo HEALTHY || echo "UNHEALTHY ($failed failed)")"
printf '%s\n' "$summary" "${lines[@]}"
mkdir -p "$(dirname "$STATUS_FILE")"
printf '%s\n' "$summary" "${lines[@]}" > "$STATUS_FILE.tmp" && mv -f "$STATUS_FILE.tmp" "$STATUS_FILE"
[ "$failed" = 0 ]
