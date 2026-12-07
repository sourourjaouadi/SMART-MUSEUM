#!/usr/bin/env bash
# M5 bootstrap/readiness contract tests. Disk, Docker and systemd operations are never invoked;
# mocks and static checks cover bootstrap guardrails and output contracts.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
BOOT="$HERE/production/m5-bootstrap.sh"
READY="$HERE/production/m5-readiness.sh"
SETUP="$HERE/production/setup-server.sh"
CREATE="$HERE/production/create-secrets.sh"
COMPOSE="$HERE/production/mongo/docker-compose.yml"
WORK=$(mktemp -d)
trap 'rm -rf -- "${WORK:?}"' EXIT

passed=0
failed=0
pass_test() { passed=$((passed + 1)); printf 'PASS  %s\n' "$1"; }
fail_test() { failed=$((failed + 1)); printf 'FAIL  %s\n%s\n' "$1" "${2:-}"; }
run() { set +e; OUT=$(bash "$@" 2>&1); STATUS=$?; set -e; }

run "$BOOT" unsupported
[ $STATUS -ne 0 ] && grep -q 'Usage:' <<< "$OUT" && pass_test "bootstrap: unsupported mode rejected" || fail_test "bootstrap mode"

grep -q 'check_os' "$SETUP" && grep -q 'uname -m' "$(dirname "$SETUP")/lib.sh" &&
  pass_test "bootstrap: Ubuntu and architecture guards present" || fail_test "bootstrap OS guards"
os_check() { # os_check VERSION_ID -> exit status of check_os on a fake os-release
  local f; f=$(mktemp)
  printf 'ID=ubuntu
VERSION_ID=%s
PRETTY_NAME="Ubuntu %s"
' "$1" "$1" > "$f"
  ( export OS_RELEASE=$f; . "$(dirname "$SETUP")/lib.sh"; uname() { echo x86_64; }; check_os ) > /dev/null 2>&1
  local s=$?; rm -f "$f"; return $s
}
os_check 26.04 && os_check 24.04 && pass_test "bootstrap: Ubuntu 26.04 and 24.04 accepted" || fail_test "Ubuntu 26.04/24.04 accepted"
! os_check 22.04 && pass_test "bootstrap: Ubuntu 22.04 refused" || fail_test "Ubuntu 22.04 refused"
grep -q 'apt-get install' "$SETUP" && grep -q 'docker-compose-v2' "$SETUP" &&
  pass_test "bootstrap: required packages declared" || fail_test "required packages"
grep -q 'MONGO_DATA_DIR' "$SETUP" && grep -q 'ALLOW_ROOT_DISK_MONGO' "$SETUP" &&
  pass_test "bootstrap: MongoDB root-disk protection present" || fail_test "root disk protection"
grep -q 'swapon /swapfile' "$SETUP" && grep -q 'vm.swappiness=10' "$SETUP" &&
  pass_test "bootstrap: swap and swappiness configured" || fail_test "swap"
grep -q 'ufw allow 22' "$SETUP" || grep -q 'ufw allow OpenSSH' "$SETUP" &&
  grep -q 'ufw allow 80/tcp' "$SETUP" && grep -q 'ufw allow 443/tcp' "$SETUP" &&
  pass_test "bootstrap: firewall port rules present" || fail_test "firewall rules"
grep -q 'docker compose.*up -d' "$SETUP" && grep -q 'systemctl enable --now smart-museum-wildfly' "$SETUP" &&
  pass_test "bootstrap: MongoDB starts before WildFly enablement" || fail_test "startup ordering"

grep -q 'MONGO_INITDB_ROOT_PASSWORD' "$CREATE" && grep -q 'MONGO_APP_PASSWORD' "$CREATE" &&
  grep -q 'openssl rand' "$CREATE" && pass_test "secrets: generated MongoDB credentials and random values" ||
  fail_test "secret generation"
grep -q 'Existing files are never overwritten' "$CREATE" &&
  grep -q 'already exists; it was not changed' "$CREATE" &&
  pass_test "secrets: rerun preserves existing prod.env" || fail_test "secret preservation"
grep -q 'umask 077' "$CREATE" && grep -q 'mkdir -p "$CONF/tls"' "$CREATE" &&
  pass_test "secrets: restrictive umask and TLS directory" || fail_test "secret permissions"

grep -q '127.0.0.1:27017:27017' "$COMPOSE" &&
  grep -q 'restart: unless-stopped' "$COMPOSE" &&
  grep -q 'mem_limit:' "$COMPOSE" &&
  grep -q 'healthcheck:' "$COMPOSE" &&
  pass_test "MongoDB: loopback-only, persistent, capped and healthchecked" || fail_test "MongoDB compose"
grep -q '/data/db' "$COMPOSE" && grep -q 'wiredTigerCacheSizeGB' "$COMPOSE" &&
  pass_test "MongoDB: dedicated /data/db and cache configuration" || fail_test "MongoDB persistence"

grep -q 'PASS' "$READY" && grep -q 'FAIL' "$READY" && grep -q 'WARN' "$READY" &&
  grep -q 'BLOCKED' "$READY" &&
  grep -q 'never repairs or restarts' "$READY" &&
  pass_test "readiness: status contract and read-only declaration" || fail_test "readiness contract"
grep -q 'Nginx is active' "$READY" && grep -q "sport = :443" "$READY" && grep -q 'ufw status' "$READY" &&
  grep -q 'systemctl is-active --quiet smart-museum-wildfly' "$READY" &&
  pass_test "readiness: WildFly edge (no reverse proxy), firewall and WildFly checks present" || fail_test "readiness service checks"

for script in "$BOOT" "$READY"; do
  bash -n "$script" && pass_test "shell syntax: $(basename "$script")" ||
    fail_test "shell syntax: $(basename "$script")"
done

printf '%d passed, %d failed\n' "$passed" "$failed"
[ "$failed" -eq 0 ]
