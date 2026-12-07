#!/usr/bin/env bash
# Read-only consolidated M5 readiness check.
# Output categories: PASS, FAIL, WARN, BLOCKED. It never repairs or restarts services.
set -u
. "$(dirname "$0")/lib.sh"
CONF=${SMART_MUSEUM_CONF:-/etc/smart-museum}
fail=0
warn=0
blocked=0
pass=0

record() {
  printf '%-8s %s\n' "$1" "$2"
  case "$1" in
    PASS) pass=$((pass + 1));;
    FAIL) fail=$((fail + 1));;
    WARN) warn=$((warn + 1));;
    BLOCKED) blocked=$((blocked + 1));;
  esac
}
blocked_missing() {
  record BLOCKED "$1; remediation: install/prepare it with m5-bootstrap.sh and deploy M5 prerequisites."
}

if [ -r /etc/os-release ]; then
  . /etc/os-release
  if [ "${ID:-}" = ubuntu ] && { [ "${VERSION_ID:-}" = 24.04 ] || [ "${VERSION_ID:-}" = 26.04 ]; }; then
    record PASS "Operating system: Ubuntu ${VERSION_ID}"
  else
    record FAIL "Operating system mismatch: found ${PRETTY_NAME:-unknown}; remediation: use Ubuntu 26.04 (or 24.04) x86_64."
  fi
else
  record FAIL "Operating system is unknown; remediation: run on Ubuntu 26.04 (or 24.04)."
fi
case "$(uname -m 2>/dev/null || true)" in x86_64|amd64) record PASS "Architecture: x86_64";; *) record FAIL "Architecture unsupported: $(uname -m 2>/dev/null); remediation: use x86_64.";; esac

missing=
for tool in apt-get curl openssl java systemctl ss docker findmnt ufw certbot; do
  command -v "$tool" > /dev/null 2>&1 || missing="$missing $tool"
done
[ -z "$missing" ] && record PASS "Required tools present" || record FAIL "Missing prerequisite tools:$missing; remediation: rerun m5-bootstrap.sh apply."

if command -v docker > /dev/null 2>&1; then
  docker info > /dev/null 2>&1 && record PASS "Docker daemon available" || record WARN "Docker daemon unavailable; remediation: start Docker and rerun."
  docker compose version > /dev/null 2>&1 && record PASS "Docker Compose available" || record FAIL "Docker Compose unavailable; remediation: install docker-compose-v2."
else
  blocked_missing "Docker unavailable"
fi

if [ -f "$CONF/prod.env" ]; then
  stat -c 'mode=%a owner=%U' "$CONF/prod.env" 2>/dev/null | grep -q 'mode=600.*owner=root' &&
    record PASS "prod.env permissions root:0600" ||
    record FAIL "prod.env permission is unsafe; remediation: install -o root -g root -m 600 $CONF/prod.env."
else
  record BLOCKED "prod.env missing; remediation: run create-secrets.sh on the server."
fi

data_dir=${MONGO_DATA_DIR:-/srv/smart-museum/mongo}
if [ -f "$CONF/server.env" ]; then
  # shellcheck disable=SC1091
  . "$CONF/server.env"
fi
data_dir=${MONGO_DATA_DIR:-/srv/smart-museum/mongo}
if [ -d "$data_dir" ]; then
  mount=$(findmnt -n -o TARGET --target "$data_dir" 2>/dev/null || echo unknown)
  [ "$mount" != / ] && [ "$mount" != unknown ] && record PASS "MongoDB data mount: $data_dir -> $mount" ||
    record FAIL "MongoDB data is missing or on root filesystem; remediation: prepare and mount a dedicated volume."
else
  record FAIL "MongoDB data directory missing: $data_dir; remediation: prepare the data volume."
fi

if command -v docker > /dev/null 2>&1; then
  state=$(docker inspect -f '{{.State.Status}} {{.State.Health.Status}}' smart-museum-prod-mongo 2>/dev/null || true)
  [ -n "$state" ] && printf '%s' "$state" | grep -q 'running healthy' &&
    record PASS "MongoDB container running and healthy" ||
    record BLOCKED "MongoDB container state unavailable or unhealthy; remediation: inspect docker compose logs."
fi

if systemctl is-active --quiet smart-museum-wildfly 2>/dev/null; then
  record PASS "WildFly systemd service active"
else
  record BLOCKED "WildFly systemd service inactive; remediation: inspect journalctl -u smart-museum-wildfly."
fi
# WildFly is the public edge: it must own 80/443 itself, and no reverse proxy may hold those ports.
if systemctl is-active --quiet nginx 2>/dev/null; then
  record FAIL "Nginx is active; remediation: WildFly serves 80/443 (migrate-nginx-to-wildfly.sh), stop and disable nginx."
else
  record PASS "No reverse proxy active (WildFly is the public edge)"
fi
if ss -ltnpH 'sport = :443' 2>/dev/null | grep -q '"java"'; then
  record PASS "WildFly listens on 443"
else
  record WARN "WildFly does not listen on 443 yet; remediation: run configure-wildfly.sh, restart smart-museum-wildfly."
fi
if [ -s "$CONF/tls/public.p12" ]; then
  stat -c '%U %a' "$CONF/tls/public.p12" 2>/dev/null | grep -qx 'smartmuseum 600' &&
    record PASS "Public key store public.p12 owned by smartmuseum, mode 600" ||
    record FAIL "public.p12 ownership/permissions unsafe; remediation: rerun install-public-cert.sh."
else
  record WARN "Public key store public.p12 missing; remediation: run configure-wildfly.sh then enable-https.sh."
fi

cert=/etc/letsencrypt/live/smart-museum/fullchain.pem
if [ -s "$cert" ]; then
  openssl x509 -in "$cert" -noout -checkend 2592000 > /dev/null 2>&1 &&
    record PASS "Production TLS certificate valid for 30+ days" ||
    record WARN "TLS certificate missing or expires within 30 days; remediation: renew certbot certificates."
else
  record WARN "Production TLS certificate not found; remediation: run enable-https.sh after DNS and port 80 are ready."
fi

if command -v ufw > /dev/null 2>&1; then
  ufw status 2>/dev/null | grep -q 'Status: active' &&
    record PASS "UFW active" ||
    record FAIL "UFW inactive; remediation: allow SSH/80/443 and enable ufw."
fi

swapon --show=NAME --noheadings 2>/dev/null | grep -q . &&
  record PASS "Swap active" ||
  record WARN "Swap inactive; remediation: rerun m5-bootstrap.sh apply or set SWAP_SIZE."

mem_kb=$(awk '/MemTotal/{print $2}' /proc/meminfo 2>/dev/null || echo 0)
mem_gib=$(awk '/MemTotal/{printf "%.1f", $2/1048576}' /proc/meminfo 2>/dev/null || echo 0)
disk_pct=$(df -P /srv/smart-museum 2>/dev/null | awk 'NR==2 {gsub(/%/, "", $5); print $5}' || echo 0)
[ "${mem_kb:-0}" -ge 3500000 ] && record PASS "Memory capacity: ${mem_gib} GiB" ||
  record WARN "Memory below 4 GiB target; remediation: use c7i-flex.large or larger."
case "${disk_pct:-0}" in ''|*[!0-9]*) record WARN "Disk usage could not be measured.";; *)
  [ "$disk_pct" -lt 90 ] && record PASS "Persistent disk usage below 90%" || record FAIL "Persistent disk usage is ${disk_pct}%; remediation: free disk or increase storage."; ;;
esac

if command -v ss > /dev/null 2>&1; then
  listeners=$(ss -ltnH 2>/dev/null || true)
  bad=$(printf '%s\n' "$listeners" | awk '
    $1 == "LISTEN" {
      local = $4
      if (local ~ /^\[/) {
        sub(/^\[/, "", local)
        split(local, a, /\]:/)
        addr = a[1]
        port = a[2]
      } else {
        n = split(local, a, ":")
        port = a[n]
        addr = local
        sub(/:[0-9]+$/, "", addr)
      }
      if (addr ~ /^127\./) next
      if (addr == "::1") next
      if (addr ~ /^::1%/) next
      if (addr == "0.0.0.0" || addr == "::") {
        if (port == 22 || port == 80 || port == 443 || port == 8883) next
        print port
        next
      }
      print port
    }
  ' | sort -un)
  [ -z "$bad" ] && record PASS "No unexpected public listeners" || record FAIL "Unexpected public listeners: $bad; remediation: bind loopback services and restrict firewall."
else
  record BLOCKED "Cannot verify public listeners: ss unavailable."
fi

printf 'SUMMARY PASS=%d FAIL=%d WARN=%d BLOCKED=%d\n' "$pass" "$fail" "$warn" "$blocked"
[ "$fail" -eq 0 ] && [ "$blocked" -eq 0 ]
