# shellcheck shell=bash
# Shared settings, sourced by the other scripts.
CONF=${SMART_MUSEUM_CONF:-/etc/smart-museum}
BASE=${SMART_MUSEUM_BASE:-/opt/smart-museum}
WILDFLY_HOME=${WILDFLY_HOME:-$BASE/wildfly}
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
export HERE

die() { echo "ERROR: $*" >&2; exit 1; }

load_hosts() {
  [ -f "$CONF/server.env" ] || die "$CONF/server.env is missing (copy server.env.example)."
  # shellcheck disable=SC1091
  . "$CONF/server.env"
  local h
  for h in CLIENT_HOST ADMIN_HOST API_HOST; do
    [[ "${!h:-}" =~ ^[a-z0-9]([a-z0-9.-]*[a-z0-9])?$ ]] || die "$h must be a lowercase host name."
    [[ "${!h}" != *example.invalid ]] || die "$h still has the example value."
  done
  if [ "$CLIENT_HOST" = "$ADMIN_HOST" ] || [ "$CLIENT_HOST" = "$API_HOST" ] || [ "$ADMIN_HOST" = "$API_HOST" ]; then
    die "The three host names must be different."
  fi
  # Old Client names, redirected permanently to CLIENT_HOST (for example client.* -> www.*).
  CLIENT_REDIRECT_HOSTS=${CLIENT_REDIRECT_HOSTS:-}
  for h in $CLIENT_REDIRECT_HOSTS; do
    [[ "$h" =~ ^[a-z0-9]([a-z0-9.-]*[a-z0-9])?$ ]] || die "CLIENT_REDIRECT_HOSTS: $h must be a lowercase host name."
    case " $CLIENT_HOST $ADMIN_HOST $API_HOST " in *" $h "*) die "CLIENT_REDIRECT_HOSTS must not repeat $h." ;; esac
  done
  # Every name served on 80/443, so every name on the certificate.
  # shellcheck disable=SC2034 # used by the scripts that source lib.sh
  PUBLIC_HOSTS="$CLIENT_HOST $ADMIN_HOST $API_HOST${CLIENT_REDIRECT_HOSTS:+ $CLIENT_REDIRECT_HOSTS}"
}

# Supported server: Ubuntu 24.04 or 26.04 LTS, x86_64.
check_os() {
  [ -r "${OS_RELEASE:-/etc/os-release}" ] || die "Cannot identify the operating system."
  local ID VERSION_ID PRETTY_NAME
  # shellcheck disable=SC1090
  . "${OS_RELEASE:-/etc/os-release}"
  [ "${ID:-}" = ubuntu ] && { [ "${VERSION_ID:-}" = 24.04 ] || [ "${VERSION_ID:-}" = 26.04 ]; }     || die "Ubuntu 24.04 or 26.04 is required (found ${PRETTY_NAME:-unknown})."
  case "$(uname -m)" in
    x86_64|amd64) ;;
    *) die "x86_64/amd64 architecture is required (found $(uname -m))." ;;
  esac
}

load_prod_env() {
  [ -f "$CONF/prod.env" ] || die "$CONF/prod.env is missing (run create-secrets.sh)."
  set -a
  # shellcheck disable=SC1091
  . "$CONF/prod.env"
  set +a
}
