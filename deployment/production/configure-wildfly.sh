#!/usr/bin/env bash
# Configures WildFly for production, with WildFly stopped. It always starts from the
# pristine standalone.xml, so it can be run again after a host name change.
set -euo pipefail
. "$(dirname "$0")/lib.sh"
load_hosts
load_prod_env
config="$WILDFLY_HOME/standalone/configuration/standalone.xml"
pristine="$config.pristine"
[ -f "$config" ] || die "No WildFly at $WILDFLY_HOME."
if pgrep -f org.jboss.as.standalone > /dev/null; then die "Stop WildFly first."; fi
[ -f "$pristine" ] || cp -p "$config" "$pristine"
before="$config.before-$(date +%Y%m%d-%H%M%S)"
cp -p "$config" "$before"
cp -p "$pristine" "$config"
cli=$(mktemp)
trap 'rm -f -- "${cli:?}" "$cli.redirect" "$cli.new"' EXIT
render() { # render ALIASES TEMPLATE
  sed -e "s/@CLIENT_HOST@/$CLIENT_HOST/g" -e "s/@ADMIN_HOST@/$ADMIN_HOST/g" -e "s/@API_HOST@/$API_HOST/g" \
    -e "s/@CLIENT_REDIRECT_ALIASES@/$1/g" "$2"
}
render "" "$HERE/wildfly-production.cli.template" > "$cli"
# Old Client names (CLIENT_REDIRECT_HOSTS in server.env): one host that only redirects to CLIENT_HOST,
# added to the same batch, just before run-batch.
if [ -n "$CLIENT_REDIRECT_HOSTS" ]; then
  # shellcheck disable=SC2086 # a list of validated host names
  aliases=$(printf '"%s",' $CLIENT_REDIRECT_HOSTS)
  render "${aliases%,}" "$HERE/wildfly-client-redirect.cli.template" | grep -v '^#' > "$cli.redirect"
  awk -v f="$cli.redirect" '/^run-batch$/ { while ((getline l < f) > 0) print l } { print }' "$cli" > "$cli.new"
  mv -f "$cli.new" "$cli"
fi
# WildFly serves HTTPS 443 itself. Until Let's Encrypt has issued the certificate (enable-https.sh),
# it uses a temporary self-signed one, so the server can start. Never replaces an existing key store.
public_ks="$CONF/tls/public.p12"
if [ ! -s "$public_ks" ]; then
  command -v keytool > /dev/null || die "keytool (Java 21) is required."
  [ -n "${TLS_KEYSTORE_PASSWORD:-}" ] || die "TLS_KEYSTORE_PASSWORD is missing from $CONF/prod.env."
  # shellcheck disable=SC2086 # PUBLIC_HOSTS: validated host names, split on purpose
  ( umask 077
    keytool -genkeypair -alias public -keyalg EC -groupname secp256r1 -validity 30 -dname "CN=$API_HOST" \
      -ext "SAN=$(printf 'dns:%s,' $PUBLIC_HOSTS | sed 's/,$//')" -storetype PKCS12 -keystore "$public_ks" \
      -storepass:env TLS_KEYSTORE_PASSWORD > /dev/null 2>&1 ) || die "The temporary public certificate could not be created."
  chown smartmuseum:smartmuseum "$public_ks" 2> /dev/null || true
  echo "Temporary self-signed certificate in $public_ks (run enable-https.sh for Let's Encrypt)."
fi
mkdir -p /var/www/letsencrypt/.well-known/acme-challenge
chmod 755 /var/www/letsencrypt /var/www/letsencrypt/.well-known /var/www/letsencrypt/.well-known/acme-challenge
if ! "$WILDFLY_HOME/bin/jboss-cli.sh" --file="$cli" || ! grep -q '<server name="internal-server"' "$config" || ! grep -q 'museumPublicSSC' "$config"; then
  cp -p "$before" "$config"
  die "WildFly CLI failed; the previous standalone.xml was restored."
fi
# The API trusts the internal certificate through INTERNAL_TLS_CA_CERT (prod.env), only for its calls
# to CORE and IAM. No JVM-wide trust store is installed: the JDK authorities stay unchanged.
[ -n "${INTERNAL_TLS_CA_CERT:-}" ] || die "INTERNAL_TLS_CA_CERT is missing from $CONF/prod.env (see create-secrets.sh)."
[ -s "$INTERNAL_TLS_CA_CERT" ] || die "$INTERNAL_TLS_CA_CERT is missing or empty."
conf="$WILDFLY_HOME/bin/standalone.conf"
if grep -q "smart-museum truststore" "$conf"; then
  die "$conf still sets the old JVM-wide smart-museum truststore; remove those two lines."
fi
echo "WildFly configured: public HTTP 80 / HTTPS 443, health listener 127.0.0.1:8180, CORE/IAM on https://localhost:8443 only."
