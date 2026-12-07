#!/usr/bin/env bash
# Tests healthcheck.sh with stub curl, docker, systemctl, df and openssl (no server needed).
set -uo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
WORK=$(mktemp -d)
trap 'rm -rf -- "${WORK:?}"' EXIT
passed=0; failed=0
pt() { passed=$((passed + 1)); printf 'PASS  %s\n' "$1"; }
ft() { failed=$((failed + 1)); printf 'FAIL  %s\n' "$1"; }

mkdir -p "$WORK/bin" "$WORK/etc" "$WORK/backups"
printf 'CLIENT_HOST=client.test.local\nADMIN_HOST=admin.test.local\nAPI_HOST=api.test.local\n' > "$WORK/etc/server.env"
cat > "$WORK/bin/curl" << 'STUB'
#!/bin/sh
case "$*" in *%{http_code}*) printf '%s' "${STUB_HTTPS:-200}" ;; *) [ -n "${STUB_API_DOWN:-}" ] && exit 7; echo '{"status":"UP","mongo":"UP"}' ;; esac
STUB
printf '#!/bin/sh\n[ -z "${STUB_WILDFLY_DOWN:-}" ]\n' > "$WORK/bin/systemctl"
printf '#!/bin/sh\necho "${STUB_MONGO:-healthy}"\n' > "$WORK/bin/docker"
printf '#!/bin/sh\necho "Filesystem 1024-blocks Used Available Capacity Mounted"\necho "/dev/x 100 50 50 ${STUB_DISK_USED:-40}%% $2"\n' > "$WORK/bin/df"
printf '#!/bin/sh\necho "notAfter=$(date -u -d "+${STUB_CERT_DAYS:-60} days" "+%%b %%d %%H:%%M:%%S %%Y GMT")"\n' > "$WORK/bin/openssl"
chmod +x "$WORK/bin/"*
echo stub-certificate > "$WORK/cert.pem"
export PATH="$WORK/bin:$PATH" SMART_MUSEUM_CONF="$WORK/etc" STATUS_FILE="$WORK/health.txt" BACKUP_DIR="$WORK/backups" \
  CERT="$WORK/cert.pem" DATA_MOUNT="$WORK"
backup="$WORK/backups/smart_museum_prod-20261206-023246.archive.gz"
touch "$backup"
run() { bash "$HERE/production/healthcheck.sh" > "$WORK/out" 2>&1; }

run && grep -q HEALTHY "$STATUS_FILE" && pt "all checks pass: exit 0, HEALTHY" || { ft "all checks pass"; cat "$WORK/out"; }
STUB_API_DOWN=1 run; [ $? -ne 0 ] && grep -q '^FAIL api' "$WORK/out" && pt "API down is a failure" || ft "API down is a failure"
STUB_HTTPS=502 run; [ $? -ne 0 ] && grep -q '^FAIL https' "$WORK/out" && pt "public HTTPS error is a failure" || ft "public HTTPS error is a failure"
STUB_WILDFLY_DOWN=1 run; [ $? -ne 0 ] && grep -q '^FAIL wildfly' "$WORK/out" && pt "WildFly stopped is a failure" || ft "WildFly stopped is a failure"
STUB_MONGO=unhealthy run; [ $? -ne 0 ] && grep -q '^FAIL mongodb' "$WORK/out" && pt "MongoDB unhealthy is a failure" || ft "MongoDB unhealthy is a failure"
STUB_DISK_USED=95 run; [ $? -ne 0 ] && grep -q '^FAIL disk' "$WORK/out" && pt "disk 95% used is a failure" || ft "disk 95% used is a failure"
STUB_CERT_DAYS=5 run; [ $? -ne 0 ] && grep -q '^FAIL certificate' "$WORK/out" && pt "certificate 5 days left is a failure" || ft "certificate 5 days left is a failure"
touch -d '3 days ago' "$backup"; run; [ $? -ne 0 ] && grep -q '^FAIL backup' "$WORK/out" && pt "3-day-old backup is a failure" || ft "3-day-old backup is a failure"
rm -f "$backup"; run; [ $? -ne 0 ] && grep -q 'no backup' "$WORK/out" && pt "missing backup is a failure" || ft "missing backup is a failure"
grep -q UNHEALTHY "$STATUS_FILE" && pt "status file records the failure" || ft "status file records the failure"

printf '%d passed, %d failed\n' "$passed" "$failed"
[ "$failed" -eq 0 ]
