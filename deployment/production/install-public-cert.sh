#!/usr/bin/env bash
# Installs the Let's Encrypt certificate into WildFly, which serves HTTPS 443 itself.
#
#   install-public-cert.sh [--no-reload]
#
# Used as the certbot deploy hook (enable-https.sh installs a copy in /usr/local/sbin/ and registers
# it; certbot then runs it after every issuance and renewal, with RENEWED_LINEAGE set) and by hand.
# Converts fullchain.pem + privkey.pem to the PKCS12 key store /etc/smart-museum/tls/public.p12
# (owner smartmuseum, mode 600, replaced atomically; password TLS_KEYSTORE_PASSWORD from prod.env),
# then, if WildFly is running, reloads the key store and key manager through the local management
# interface: no restart, no dropped connection. --no-reload only writes the key store.
# Self-contained (certbot calls it outside the repository). Prints no secret.
set -euo pipefail
die() { echo "install-public-cert: ERROR: $*" >&2; exit 1; }
CONF=${SMART_MUSEUM_CONF:-/etc/smart-museum}
WILDFLY_HOME=${WILDFLY_HOME:-/opt/smart-museum/wildfly}
LINEAGE=${RENEWED_LINEAGE:-/etc/letsencrypt/live/smart-museum}
TARGET="$CONF/tls/public.p12"
OWNER=${SMART_MUSEUM_USER:-smartmuseum}
reload=1
[ "${1:-}" != --no-reload ] || reload=0

[ "$(id -u)" = 0 ] || die "Run as root."
for f in fullchain.pem privkey.pem; do [ -s "$LINEAGE/$f" ] || die "$LINEAGE/$f is missing."; done
command -v openssl > /dev/null || die "openssl is required."
password=$(sed -n 's/^TLS_KEYSTORE_PASSWORD=//p' "$CONF/prod.env" 2> /dev/null | tail -1)
[ -n "$password" ] || die "TLS_KEYSTORE_PASSWORD is missing from $CONF/prod.env."

# The certificate must be valid and match its key before anything is replaced.
openssl x509 -in "$LINEAGE/fullchain.pem" -noout -checkend 0 > /dev/null || die "The certificate has expired."
cert_key=$(openssl x509 -in "$LINEAGE/fullchain.pem" -noout -pubkey | openssl sha256)
priv_key=$(openssl pkey -in "$LINEAGE/privkey.pem" -pubout | openssl sha256)
[ "$cert_key" = "$priv_key" ] || die "fullchain.pem and privkey.pem do not match."

umask 077
tmp=$(mktemp "$TARGET.XXXXXX")
trap 'rm -f -- "$tmp"' EXIT
P12_PASSWORD=$password openssl pkcs12 -export -in "$LINEAGE/fullchain.pem" -inkey "$LINEAGE/privkey.pem" \
  -name public -out "$tmp" -passout env:P12_PASSWORD
P12_PASSWORD=$password openssl pkcs12 -in "$tmp" -nokeys -passin env:P12_PASSWORD > /dev/null 2>&1 \
  || die "The new key store cannot be read back."
chown "$OWNER:$OWNER" "$tmp" 2> /dev/null || true
chmod 600 "$tmp"
mv -f "$tmp" "$TARGET"
trap - EXIT
subject=$(openssl x509 -in "$LINEAGE/fullchain.pem" -noout -enddate | cut -d= -f2)
echo "install-public-cert: $TARGET updated (certificate valid until $subject)."

if [ "$reload" = 1 ] && systemctl is-active --quiet smart-museum-wildfly; then
  "$WILDFLY_HOME/bin/jboss-cli.sh" -c --controller=127.0.0.1:9990 \
    --commands="/subsystem=elytron/key-store=museumPublicKS:load(),/subsystem=elytron/key-manager=museumPublicKM:init()" > /dev/null \
    || die "WildFly did not reload the key store; run: systemctl restart smart-museum-wildfly"
  echo "install-public-cert: WildFly reloaded the certificate (no restart)."
fi
