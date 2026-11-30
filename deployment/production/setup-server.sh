#!/usr/bin/env bash
# First setup of an Ubuntu 24.04 server. Run as root from a checkout of the repository.
set -euo pipefail
. "$(dirname "$0")/lib.sh"
[ "$(id -u)" = 0 ] || die "Run as root."
load_hosts

# M5 bootstrap guardrails: refuse unsupported hosts before installing or starting anything.
if [ "${SMART_MUSEUM_TEST:-0}" != 1 ]; then
  [ -r /etc/os-release ] || die "Cannot identify the operating system."
  . /etc/os-release
  [ "${ID:-}" = ubuntu ] && [ "${VERSION_ID:-}" = 24.04 ] || die "Ubuntu 24.04 is required (found ${PRETTY_NAME:-unknown})."
  case "$(uname -m)" in
    x86_64|amd64) ;;
    *) die "x86_64/amd64 architecture is required (found $(uname -m))." ;;
  esac
fi
VERSION=42.0.0.Final
SHA1=95d45f6b4eeeddeefb17aa329800ce90929799c8

export DEBIAN_FRONTEND=noninteractive
if [ "${SMART_MUSEUM_TEST:-0}" != 1 ]; then
  command -v apt-get > /dev/null || die "apt-get is required."
fi
apt-get update -q
apt-get install -yq openjdk-21-jre-headless nginx certbot curl unzip openssl procps ufw docker.io docker-compose-v2

# Java 21 is required: WildFly and keytool (create-secrets.sh) run from this JDK, even if another
# Java is installed later and becomes the system default.
JAVA21_HOME=$(dirname "$(dirname "$(readlink -f "$(command -v java)")")")
for candidate in /usr/lib/jvm/java-21-openjdk-*; do [ -x "$candidate/bin/java" ] && JAVA21_HOME=$candidate; done
"$JAVA21_HOME/bin/java" -version 2>&1 | grep -q 'version "21' || die "Java 21 is required (found: $("$JAVA21_HOME/bin/java" -version 2>&1 | head -1))."
export JAVA_HOME=$JAVA21_HOME PATH="$JAVA21_HOME/bin:$PATH"

id smartmuseum > /dev/null 2>&1 || useradd --system --home-dir "$BASE" --shell /usr/sbin/nologin smartmuseum
mkdir -p "$BASE"
if [ ! -d "$WILDFLY_HOME" ]; then
  download="$BASE/wildfly-$VERSION.zip"
  curl -fL --retry 5 -o "$download" "https://github.com/wildfly/wildfly/releases/download/$VERSION/wildfly-$VERSION.zip"
  echo "$SHA1  $download" | sha1sum -c -
  unzip -q "$download" -d "$BASE"
  mv "$BASE/wildfly-$VERSION" "$WILDFLY_HOME"
fi
[ -f "$CONF/prod.env" ] || "$HERE/create-secrets.sh"
systemctl stop smart-museum-wildfly 2> /dev/null || true
"$HERE/configure-wildfly.sh"
chown -R smartmuseum:smartmuseum "$BASE" "$CONF/tls"
chgrp smartmuseum "$CONF"
chmod 750 "$CONF"

# Public: SSH, HTTP, HTTPS, and MQTT over TLS only when Mosquitto runs here (ENABLE_MQTT=1).
# MongoDB, WildFly and management stay on loopback.
ufw allow OpenSSH
ufw allow 80/tcp
ufw allow 443/tcp
case "${ENABLE_MQTT:-0}" in
  1) ufw allow 8883/tcp ;;
  0) ufw delete allow 8883/tcp > /dev/null 2>&1 || true ;;
  *) die "ENABLE_MQTT must be 0 or 1." ;;
esac
ufw --force enable

# Emergency swap (M1 section 7: 2 GB, a cushion against OOM kills, not capacity). Idempotent.
SWAP_SIZE=${SWAP_SIZE:-2G}
if [ "$SWAP_SIZE" != 0 ] && [ -z "$(swapon --show=NAME --noheadings)" ]; then
  [[ "$SWAP_SIZE" =~ ^[0-9]+[MG]$ ]] || die "SWAP_SIZE must look like 2G, 512M or 0."
  if [ ! -f /swapfile ]; then
    fallocate -l "$SWAP_SIZE" /swapfile
    chmod 600 /swapfile
    mkswap /swapfile > /dev/null
  fi
  swapon /swapfile
  grep -q '^/swapfile ' /etc/fstab || echo '/swapfile none swap sw 0 0' >> /etc/fstab
fi
echo 'vm.swappiness=10' > /etc/sysctl.d/90-smart-museum.conf
sysctl -q -p /etc/sysctl.d/90-smart-museum.conf

# MongoDB data on the dedicated data volume (EBS), never silently on the root disk.
MONGO_DATA_DIR=${MONGO_DATA_DIR:-/srv/smart-museum/mongo}
[[ "$MONGO_DATA_DIR" == /* ]] || die "MONGO_DATA_DIR must be an absolute path."
mkdir -p "$MONGO_DATA_DIR"
data_mount=$(findmnt -n -o TARGET --target "$MONGO_DATA_DIR")
if [ "$data_mount" = / ] && [ "${ALLOW_ROOT_DISK_MONGO:-0}" != 1 ]; then
  die "$MONGO_DATA_DIR is on the root file system. Mount the MongoDB data volume first (see README), or set ALLOW_ROOT_DISK_MONGO=1 on a test machine."
fi
chown 999:999 "$MONGO_DATA_DIR"  # mongodb user of the mongo:7 image
chmod 700 "$MONGO_DATA_DIR"
[[ "${MONGO_WT_CACHE_GB:-1}" =~ ^[0-9]+(\.[0-9]+)?$ ]] || die "MONGO_WT_CACHE_GB must be a number of GB."
[[ "${MONGO_MEM_LIMIT:-1536m}" =~ ^[0-9]+[mg]$ ]] || die "MONGO_MEM_LIMIT must look like 1536m or 2g."
export MONGO_DATA_DIR MONGO_WT_CACHE_GB="${MONGO_WT_CACHE_GB:-1}" MONGO_MEM_LIMIT="${MONGO_MEM_LIMIT:-1536m}"
echo "MongoDB data: $MONGO_DATA_DIR (mount $data_mount), cache ${MONGO_WT_CACHE_GB} GB, limit $MONGO_MEM_LIMIT"
docker compose -f "$HERE/mongo/docker-compose.yml" up -d
install -m 644 "$HERE/smart-museum-wildfly.service" /etc/systemd/system/
install -d -m 755 /etc/systemd/system/smart-museum-wildfly.service.d
printf '[Service]\nEnvironment=JAVA_HOME=%s\n' "$JAVA21_HOME" > /etc/systemd/system/smart-museum-wildfly.service.d/java.conf
chmod 644 /etc/systemd/system/smart-museum-wildfly.service.d/java.conf
systemctl daemon-reload
systemctl enable --now smart-museum-wildfly
echo "Server ready. Next: deploy-wars.sh <directory>, then enable-https.sh."
