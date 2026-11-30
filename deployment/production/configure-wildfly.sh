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
trap 'rm -f -- "${cli:?}"' EXIT
sed -e "s/@CLIENT_HOST@/$CLIENT_HOST/" -e "s/@ADMIN_HOST@/$ADMIN_HOST/" -e "s/@API_HOST@/$API_HOST/" \
  "$HERE/wildfly-production.cli.template" > "$cli"
if ! "$WILDFLY_HOME/bin/jboss-cli.sh" --file="$cli" || ! grep -q '<server name="internal-server"' "$config"; then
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
echo "WildFly configured: proxy listener 127.0.0.1:8180, CORE/IAM on https://localhost:8443 only."
