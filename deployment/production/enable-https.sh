#!/usr/bin/env bash
# Public HTTPS with Let's Encrypt, served by WildFly itself (no reverse proxy). Run as root once the
# three names resolve to this server, ports 80/443 are open and WildFly is running.
# DRY_RUN=1 only validates with the Let's Encrypt staging service.
#
# WildFly serves the ACME challenges from /var/www/letsencrypt on port 80 (location
# /.well-known/acme-challenge on the three hosts), so certbot uses --webroot. After issuance and every
# renewal, the deploy hook install-public-cert.sh converts the certificate to /etc/smart-museum/tls/
# public.p12 and reloads it in WildFly without a restart.
set -euo pipefail
. "$(dirname "$0")/lib.sh"
load_hosts
[ "$(id -u)" = 0 ] || die "Run as root."
[ -n "${LETSENCRYPT_EMAIL:-}" ] || die "Set LETSENCRYPT_EMAIL in server.env."
command -v certbot > /dev/null || die "certbot is required (apt-get install certbot)."
systemctl is-active --quiet smart-museum-wildfly || die "WildFly is not running: it must answer the ACME challenges on port 80."
for h in "$CLIENT_HOST" "$ADMIN_HOST" "$API_HOST"; do
  getent hosts "$h" > /dev/null || die "$h does not resolve yet."
done
webroot=/var/www/letsencrypt
hook=/usr/local/sbin/smart-museum-install-cert
mkdir -p "$webroot/.well-known/acme-challenge"
chmod 755 "$webroot" "$webroot/.well-known" "$webroot/.well-known/acme-challenge"
install -m 755 "$HERE/install-public-cert.sh" "$hook"

# WildFly must serve a file from the webroot on port 80 for each name before Let's Encrypt is asked.
probe="smart-museum-probe-$$"
echo "$probe" > "$webroot/.well-known/acme-challenge/$probe"
trap 'rm -f -- "$webroot/.well-known/acme-challenge/$probe"' EXIT
for h in "$CLIENT_HOST" "$ADMIN_HOST" "$API_HOST"; do
  got=$(curl -fsS -m 10 -H "Host: $h" "http://127.0.0.1/.well-known/acme-challenge/$probe" 2> /dev/null || true)
  [ "$got" = "$probe" ] || die "WildFly does not serve the ACME challenge for $h on port 80 (run configure-wildfly.sh)."
done

if [ ! -f /etc/letsencrypt/live/smart-museum/fullchain.pem ]; then
  certbot certonly --webroot -w "$webroot" --cert-name smart-museum --non-interactive --agree-tos \
    -m "$LETSENCRYPT_EMAIL" -d "$CLIENT_HOST" -d "$ADMIN_HOST" -d "$API_HOST" \
    --deploy-hook "$hook" ${DRY_RUN:+--dry-run}
  if [ -n "${DRY_RUN:-}" ]; then echo "Dry run passed."; exit 0; fi
else
  # Existing certificate (issued before WildFly served port 80): same webroot, new deploy hook.
  renewal=/etc/letsencrypt/renewal/smart-museum.conf
  if ! grep -q "^renew_hook = $hook\$" "$renewal" 2> /dev/null; then
    cp -p "$renewal" "$renewal.before-wildfly-$(date +%Y%m%d-%H%M%S)"
    certbot reconfigure --cert-name smart-museum --webroot -w "$webroot" --deploy-hook "$hook" --non-interactive \
      || die "certbot reconfigure failed; the previous renewal settings are in $renewal.before-wildfly-*."
  fi
fi
"$hook"
systemctl enable --now certbot.timer
certbot renew --dry-run --cert-name smart-museum > /dev/null || die "Renewal test failed (certbot renew --dry-run)."
echo "HTTPS enabled by WildFly for $CLIENT_HOST, $ADMIN_HOST and $API_HOST; renewal is automatic."
