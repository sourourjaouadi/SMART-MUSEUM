#!/usr/bin/env bash
# Tests deployment/production/backup-db.sh without Docker or MongoDB: a stub "docker" runs the
# in-container script locally, and stub mongodump/mongorestore record their arguments.
#
#   bash deployment/tests/test-backup-db.sh
#
# Checks: the root password never appears on a command line; it is passed through a --config file
# that is mode 600 and removed afterwards; dump and restore target MONGO_APP_DATABASE; restore asks
# for confirmation and refuses damaged or missing files; an existing output file is never overwritten.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
WORK=$(mktemp -d)
trap 'rm -rf -- "${WORK:?}"' EXIT
mkdir -p "$WORK/bin" "$WORK/tmp"
PASSWORD=$(printf 'p%.0s' {1..8})-stub-root-password
export MONGO_INITDB_ROOT_USERNAME=root MONGO_INITDB_ROOT_PASSWORD="$PASSWORD" MONGO_APP_DATABASE=smart_museum_prod
export STUB_LOG="$WORK/calls.log" TMPDIR="$WORK/tmp"

cat > "$WORK/bin/docker" << 'STUB'
#!/usr/bin/env bash
# docker exec [-i] <container> sh -c <script>
[ "$1" = exec ] || exit 99
shift
[ "$1" = -i ] && shift
shift  # container
[ "$1" = sh ] && [ "$2" = -c ] || exit 98
exec sh -c "$3"
STUB
for tool in mongodump mongorestore; do
  cat > "$WORK/bin/$tool" << STUB
#!/usr/bin/env bash
printf '%s' "$tool" >> "\$STUB_LOG"; printf ' [%s]' "\$@" >> "\$STUB_LOG"; echo >> "\$STUB_LOG"
while [ \$# -gt 0 ]; do
  if [ "\$1" = --config ]; then
    echo "config-mode \$(stat -c %a "\$2" 2>/dev/null || stat -f %Lp "\$2")" >> "\$STUB_LOG"
    grep -q '^password: "' "\$2" && echo "config-has-password yes" >> "\$STUB_LOG"
    echo "config-path \$2" >> "\$STUB_LOG"
  fi
  shift
done
if [ "$tool" = mongodump ]; then printf 'dump' | gzip; else cat > /dev/null; fi
STUB
done
chmod +x "$WORK/bin/"*
export PATH="$WORK/bin:$PATH"

passed=0; failed=0
ok() { passed=$((passed + 1)); printf 'PASS  %s\n' "$1"; }
ko() { failed=$((failed + 1)); printf 'FAIL  %s\n' "$1"; }
B="$HERE/production/backup-db.sh"

# Backup
: > "$STUB_LOG"
if bash "$B" "$WORK/backup.gz" > "$WORK/out.log" 2>&1 && gzip -t "$WORK/backup.gz"; then ok "backup writes a valid gzip archive"; else ko "backup writes a valid gzip archive"; cat "$WORK/out.log"; fi
grep -q '^mongodump .*\[--db\] \[smart_museum_prod\]' "$STUB_LOG" && ok "backup dumps MONGO_APP_DATABASE" || ko "backup dumps MONGO_APP_DATABASE"
grep -q '\[--username\] \[root\] \[--authenticationDatabase\] \[admin\]' "$STUB_LOG" && ok "backup authenticates as root on admin" || ko "backup authenticates as root on admin"
grep -qF "$PASSWORD" "$STUB_LOG" && ko "password absent from the command line" || ok "password absent from the command line"
grep -q '^config-mode 600$' "$STUB_LOG" && ok "password config file is mode 600" || ko "password config file is mode 600 ($(grep config-mode "$STUB_LOG"))"
grep -q '^config-has-password yes$' "$STUB_LOG" && ok "password passed through --config" || ko "password passed through --config"
cfg=$(sed -n 's/^config-path //p' "$STUB_LOG" | head -1)
[ -n "$cfg" ] && [ ! -e "$cfg" ] && ok "config file removed after use" || ko "config file removed after use"
if bash "$B" "$WORK/backup.gz" > /dev/null 2>&1; then ko "existing backup file is not overwritten"; else ok "existing backup file is not overwritten"; fi

# Restore
: > "$STUB_LOG"
if CONFIRM=RESTORE bash "$B" --restore "$WORK/backup.gz" > /dev/null 2>&1; then ok "restore with CONFIRM=RESTORE"; else ko "restore with CONFIRM=RESTORE"; fi
grep -q '^mongorestore .*\[--drop\] \[--nsInclude\] \[smart_museum_prod\.\*\]' "$STUB_LOG" && ok "restore limited to MONGO_APP_DATABASE" || ko "restore limited to MONGO_APP_DATABASE"
grep -qF "$PASSWORD" "$STUB_LOG" && ko "restore: password absent from the command line" || ok "restore: password absent from the command line"
: > "$STUB_LOG"
if echo no | bash "$B" --restore "$WORK/backup.gz" > /dev/null 2>&1; then ko "restore cancelled without RESTORE"; else ok "restore cancelled without RESTORE"; fi
[ ! -s "$STUB_LOG" ] && ok "cancelled restore runs nothing" || ko "cancelled restore runs nothing"
printf 'not gzip' > "$WORK/bad.gz"
if CONFIRM=RESTORE bash "$B" --restore "$WORK/bad.gz" > /dev/null 2>&1; then ko "damaged backup refused"; else ok "damaged backup refused"; fi
if CONFIRM=RESTORE bash "$B" --restore "$WORK/missing.gz" > /dev/null 2>&1; then ko "missing backup refused"; else ok "missing backup refused"; fi

echo "$passed passed, $failed failed"
[ "$failed" -eq 0 ]
