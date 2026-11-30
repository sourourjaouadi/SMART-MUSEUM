#!/usr/bin/env bash
# Runs deploy-wars.sh against a simulated WildFly (a scanner loop turns .dodeploy into .deployed, or
# .failed for a WAR containing BROKEN) and simulated health checks. No server, no network.
# Covers: first release, refused checksum, valid release, failed release restored automatically,
# and --rollback going back one real release afterwards.
set -uo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
SCRIPT="$HERE/production/deploy-wars.sh"
WORK=$(mktemp -d)
scanner=
cleanup() { [ -z "$scanner" ] || kill "$scanner" 2> /dev/null; rm -rf -- "${WORK:?}"; }
trap cleanup EXIT
passed=0; failed=0
pt() { passed=$((passed + 1)); printf 'PASS  %s\n' "$1"; }
ft() { failed=$((failed + 1)); printf 'FAIL  %s\n' "$1"; }

export SMART_MUSEUM_CONF="$WORK/etc" SMART_MUSEUM_BASE="$WORK/opt" WILDFLY_HOME="$WORK/opt/wildfly"
dep="$WILDFLY_HOME/standalone/deployments"
mkdir -p "$SMART_MUSEUM_CONF" "$dep" "$WORK/bin"
printf 'CLIENT_HOST=client.test.local\nADMIN_HOST=admin.test.local\nAPI_HOST=api.test.local\n' > "$SMART_MUSEUM_CONF/server.env"
# Health checks always answer UP: failures come only from the simulated deployment scanner.
printf '#!/bin/sh\necho %s\n' "'{\"status\":\"UP\",\"mongo\":\"UP\"}'" > "$WORK/bin/curl"
chmod +x "$WORK/bin/curl"
export PATH="$WORK/bin:$PATH"

( while :; do
    for m in "$dep"/*.dodeploy; do
      [ -e "$m" ] || continue
      war=${m%.dodeploy}
      rm -f "$war.deployed" "$war.failed"
      if grep -q BROKEN "$war"; then touch "$war.failed"; else touch -r "$war" "$war.deployed"; fi
      rm -f "$m"
    done
    sleep 0.2
  done ) &
scanner=$!

WARS=(smart-museum-core.war smart-museum-iam.war smart-museum.war smart-museum-client.war smart-museum-admin.war)
release() { # release <dir> <label> [broken WAR]
  mkdir -p "$1"
  for w in "${WARS[@]}"; do
    if [ "$w" = "${3:-}" ]; then echo "BROKEN $2" > "$1/$w"; else echo "$2 $w" > "$1/$w"; fi
  done
  (cd "$1" && sha256sum "${WARS[@]}" > SHA256SUMS)
}
running() { cat "$dep/smart-museum.war"; }
deploy() { bash "$SCRIPT" "$@" > "$WORK/last.log" 2>&1; }

release "$WORK/rel-a" A
release "$WORK/rel-b" B
release "$WORK/rel-c" C smart-museum.war
release "$WORK/rel-bad" BAD
echo tampered >> "$WORK/rel-bad/smart-museum-admin.war"

deploy "$WORK/rel-a" && [ "$(running)" = "A smart-museum.war" ] && pt "release A deployed" || ft "release A deployed"
deploy "$WORK/rel-bad"; [ $? -ne 0 ] && [ "$(running)" = "A smart-museum.war" ] &&
  pt "wrong checksum refused, A still running" || ft "wrong checksum refused"
deploy "$WORK/rel-b" && [ "$(running)" = "B smart-museum.war" ] && pt "release B deployed" || ft "release B deployed"
deploy "$WORK/rel-c"; [ $? -ne 0 ] && [ "$(running)" = "B smart-museum.war" ] &&
  grep -q 'previous release was restored' "$WORK/last.log" &&
  pt "release C fails, B restored automatically" || ft "release C fails, B restored automatically"
deploy --rollback && [ "$(running)" = "A smart-museum.war" ] &&
  pt "--rollback after the failed release goes back to A" || ft "--rollback after the failed release goes back to A (running: $(running))"
(cd "$dep" && sha256sum -c --quiet "$SMART_MUSEUM_BASE/releases/current.sha256") &&
  [ "$(cat "$SMART_MUSEUM_BASE/releases/current/smart-museum.war")" = "A smart-museum.war" ] &&
  pt "after --rollback, current and current.sha256 describe the running release" ||
  ft "after --rollback, current and current.sha256 describe the running release"
for w in "${WARS[@]}"; do [ -e "$dep/$w.deployed" ] || ft "$w has no .deployed marker"; done
[ ! -e "$dep/smart-museum.war.failed" ] && pt "no .failed marker left" || ft "no .failed marker left"

printf '%d passed, %d failed\n' "$passed" "$failed"
[ "$failed" -eq 0 ]
