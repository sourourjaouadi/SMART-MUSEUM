#!/usr/bin/env bash
# Checks the DEV INGEST_SERVICE_TOKEN before and after a rotation, WITHOUT printing it:
#
#   bash deployment/check-ingest-token.sh [--compromised-sha256 <hex>]
#
# Reads the two DEV copies that must hold the same value (contracts/INTEGRATION-CONTRACT.md):
#   middleware/config/dev.env   WildFly DEV (P2)       -> API ServiceTokenFilter
#   .env (repository root)      Node-RED container (P1) -> X-Service-Token header
# Reports for each: present, length >= 32 (the API refuses shorter values), and whether both copies
# are equal (compared by SHA-256). With --compromised-sha256 (the SHA-256 of the exposed value,
# computed once by whoever still has it: printf %s "$OLD" | sha256sum), it also fails while either
# copy still holds the compromised token. Exit status 0 only if every check passes.
# Never prints, logs or changes a token. Production tokens are separate (create-secrets.sh).
set -euo pipefail
ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
compromised=
if [ "${1:-}" = --compromised-sha256 ]; then
  compromised=$(tr 'A-F' 'a-f' <<< "${2:?hash required}")
  [[ "$compromised" =~ ^[0-9a-f]{64}$ ]] || { echo "ERROR: --compromised-sha256 needs 64 hex characters" >&2; exit 2; }
fi

fingerprint() { # fingerprint <file>: SHA-256 of the INGEST_SERVICE_TOKEN value, or nothing
  local line value
  [ -f "$1" ] || return 0
  line=$(grep -E '^[[:space:]]*INGEST_SERVICE_TOKEN=' "$1" | tail -1 || true)
  [ -n "$line" ] || return 0
  value=${line#*=}; value=${value%$'\r'}; value=${value%\"}; value=${value#\"}
  printf '%s %s' "${#value}" "$(printf %s "$value" | sha256sum | cut -d' ' -f1)"
}

failures=0
report() { printf '%-5s %s\n' "$1" "$2"; [ "$1" = OK ] || failures=$((failures + 1)); }
declare -A hash
for file in middleware/config/dev.env .env; do
  read -r length digest <<< "$(fingerprint "$ROOT/$file")" || true
  if [ -z "${digest:-}" ]; then report FAIL "$file: INGEST_SERVICE_TOKEN not set (or file missing)"; continue; fi
  hash[$file]=$digest
  if [ "$length" -ge 32 ]; then report OK "$file: set, $length characters"; else report FAIL "$file: only $length characters (32 required)"; fi
  if [ -n "$compromised" ]; then
    if [ "$digest" = "$compromised" ]; then report FAIL "$file: still the COMPROMISED token, rotate it"
    else report OK "$file: not the compromised token"; fi
  fi
  if git -C "$ROOT" ls-files --error-unmatch "$file" > /dev/null 2>&1; then report FAIL "$file is tracked by Git"
  else report OK "$file: not tracked by Git"; fi
  unset length digest
done
if [ -n "${hash[middleware/config/dev.env]:-}" ] && [ -n "${hash[.env]:-}" ]; then
  if [ "${hash[middleware/config/dev.env]}" = "${hash[.env]}" ]; then report OK "both copies are identical (Node-RED will be accepted)"
  else report FAIL "the copies differ: Node-RED ingestion will get 401"; fi
fi
[ "$failures" -eq 0 ]
