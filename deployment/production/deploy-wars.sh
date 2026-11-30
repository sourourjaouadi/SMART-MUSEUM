#!/usr/bin/env bash
# deploy-wars.sh <directory with the five WARs>   deploy, check, restore on failure
# deploy-wars.sh --rollback                       restore the previous release
# deploy-wars.sh --check                          health checks only (nothing is deployed)
# The directory must contain SHA256SUMS and the files must match it.
set -euo pipefail
. "$(dirname "$0")/lib.sh"
load_hosts
WARS=(smart-museum-core.war smart-museum-iam.war smart-museum.war smart-museum-client.war smart-museum-admin.war)
target="$WILDFLY_HOME/standalone/deployments"
releases="$BASE/releases"
[ -d "$target" ] || die "No WildFly at $WILDFLY_HOME."
mkdir -p "$releases"

install_war() {
  local war=$1 source=$2 i
  rm -f -- "${target:?}/${war:?}.failed"
  cp "$source" "$target/$war.staging"
  # Whole seconds: WildFly copies this time to the .deployed marker with less precision.
  touch -d "@$(date +%s)" "$target/$war.staging"
  mv -f "$target/$war.staging" "$target/$war"
  touch "$target/$war.dodeploy"
  for ((i = 0; i < 180; i++)); do
    if [ -e "$target/$war.failed" ]; then echo "$war failed to deploy." >&2; return 1; fi
    if [ ! -e "$target/$war.dodeploy" ] && [ ! -e "$target/$war.isdeploying" ] \
      && [ -e "$target/$war.deployed" ] && [ ! "$target/$war" -nt "$target/$war.deployed" ]; then
      echo "$war deployed"
      return 0
    fi
    sleep 1
  done
  echo "$war: no deployment result after 180 s." >&2
  return 1
}

proxied() {
  curl -fsS -m 10 -H "Host: $1" -H "X-Forwarded-Proto: https" -H "X-Forwarded-Port: 443" "http://127.0.0.1:8180$2"
}
internal() { curl -fsS -m 10 --cacert "$CONF/tls/internal.crt" "https://localhost:8443$1"; }
healthy() { grep -q '"mongo":"UP"'; }

check() {
  local i
  for ((i = 0; i < 15; i++)); do
    if proxied "$API_HOST" /api/health 2> /dev/null | healthy \
      && internal /core/health 2> /dev/null | healthy \
      && internal /iam/health 2> /dev/null | healthy \
      && proxied "$CLIENT_HOST" / > /dev/null 2>&1 \
      && proxied "$ADMIN_HOST" / > /dev/null 2>&1; then
      echo "Health checks passed: API, CORE, IAM, Client, Admin."
      return 0
    fi
    sleep 2
  done
  echo "Health checks failed." >&2
  return 1
}

install_all() {
  local w
  for w in "${WARS[@]}"; do install_war "$w" "$1/$w" || return 1; done
  check
}

if [ "${1:-}" = --check ]; then
  check || exit 1
  exit 0
fi

if [ "${1:-}" = --rollback ]; then
  [ -f "$releases/previous/SHA256SUMS" ] || die "There is no previous release."
  (cd "$releases/previous" && sha256sum -c --quiet SHA256SUMS) || die "The previous release is damaged."
  install_all "$releases/previous" || die "Rollback failed."
  # Record what now runs, as after a deployment (runtime-acceptance.sh compares with current.sha256).
  restored=$(readlink -f "$releases/previous")
  (cd "$target" && sha256sum "${WARS[@]}") > "$releases/current.sha256"
  ln -sfn "$restored" "$releases/current"
  echo "Rolled back to the previous release ($restored)."
  exit 0
fi

source=${1:?directory with the five WARs}
source=$(cd "$source" && pwd)
for w in "${WARS[@]}"; do [ -s "$source/$w" ] || die "$source/$w is missing or empty."; done
# Checksums are mandatory. Releases come through deployment/deploy-linux.sh, which also verifies
# the provenance manifest (CI build, committed sources, tests) before calling this script.
[ -f "$source/SHA256SUMS" ] || die "$source/SHA256SUMS is missing; use deployment/deploy-linux.sh. Nothing was deployed."
(cd "$source" && sha256sum -c --quiet SHA256SUMS) || die "Checksums do not match; nothing was deployed."

# Copy of the release running now. "previous" moves to it only once the new release has succeeded,
# so after a failed and restored release, --rollback still goes back one real release.
backup=
if [ -f "$target/smart-museum.war" ]; then
  backup="$releases/backup-$(date +%Y%m%d-%H%M%S)"
  mkdir "$backup"
  for w in "${WARS[@]}"; do cp -p "$target/$w" "$backup/"; done
  (cd "$backup" && sha256sum "${WARS[@]}" > SHA256SUMS)
fi
if ! install_all "$source"; then
  [ -n "$backup" ] || die "Deployment failed and there is no earlier release to restore."
  echo "Restoring the previous release..." >&2
  install_all "$backup" || die "Deployment failed AND the restore failed."
  die "Deployment failed; the previous release was restored."
fi
[ -z "$backup" ] || ln -sfn "$backup" "$releases/previous"
(cd "$target" && sha256sum "${WARS[@]}") | tee "$releases/current.sha256"
ln -sfn "$source" "$releases/current"
# Keep the 5 most recent backups (and always the one "previous" points to).
keep=$(readlink -f "$releases/previous" 2> /dev/null || true)
find "$releases" -maxdepth 1 -type d -name 'backup-*' -printf '%f\n' | sort -r | tail -n +6 | while read -r old; do
  [ "$releases/$old" = "$keep" ] || rm -rf -- "${releases:?}/$old"
done
