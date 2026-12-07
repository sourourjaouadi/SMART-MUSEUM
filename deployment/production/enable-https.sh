#!/usr/bin/env bash
# Public HTTPS with Let's Encrypt, served by WildFly itself (no reverse proxy). Run as root once every
# public name (CLIENT_HOST, ADMIN_HOST, API_HOST and CLIENT_REDIRECT_HOSTS) resolves to this server,
# ports 80/443 are open and WildFly is running. Run it again after adding a name: the certificate is
# re-issued with the new name list (same lineage, same key store, no restart).
# DRY_RUN=1 only validates with the Let's Encrypt staging service.
#
# WildFly serves the ACME challenges from /var/www/letsencrypt on port 80 (location
# /.well-known/acme-challenge on every host), so certbot uses --webroot. After issuance and every
# renewal, the deploy hook install-public-cert.sh converts the certificate to /etc/smart-museum/tls/
# public.p12 and reloads it in WildFly without a restart.
set -euo pipefail
. "$(dirname "$0")/lib.sh"
load_hosts
[ "$(id -u)" = 0 ] || die "Run as root."
[ -n "${LETSENCRYPT_EMAIL:-}" ] || die "Set LETSENCRYPT_EMAIL in server.env."
command -v certbot > /dev/null || die "certbot is required (apt-get install certbot)."
systemctl is-active --quiet smart-museum-wildfly || die "WildFly is not running: it must answer the ACME challenges on port 80."
# Each name must resolve to the same address as API_HOST (already served here): a name that still
# points elsewhere (for example www on GitHub Pages) would make Let's Encrypt fail.
api_ips=$(getent ahostsv4 "$API_HOST" | awk '{print $1}' | sort -u)
[ -n "$api_ips" ] || die "$API_HOST does not resolve yet."
for h in $PUBLIC_HOSTS; do
  ips=$(getent ahostsv4 "$h" | awk '{print $1}' | sort -u)
  [ -n "$ips" ] || die "$h does not resolve yet."
  [ "$ips" = "$api_ips" ] || die "$h resolves to $(paste -sd' ' <<< "$ips") instead of this server ($(paste -sd' ' <<< "$api_ips")). Fix its DNS record first."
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
for h in $PUBLIC_HOSTS; do
  got=$(curl -fsS -m 10 -H "Host: $h" "http://127.0.0.1/.well-known/acme-challenge/$probe" 2> /dev/null || true)
  [ "$got" = "$probe" ] || die "WildFly does not serve the ACME challenge for $h on port 80 (run configure-wildfly.sh)."
done

domains=()
for h in $PUBLIC_HOSTS; do domains+=(-d "$h"); done
live=/etc/letsencrypt/live/smart-museum/fullchain.pem
missing=
if [ -f "$live" ]; then
  names=$(openssl x509 -in "$live" -noout -ext subjectAltName 2> /dev/null | tr ',' '\n' | sed -n 's/^ *DNS://p')
  for h in $PUBLIC_HOSTS; do grep -qxF "$h" <<< "$names" || missing="$missing $h"; done
fi
if [ ! -f "$live" ] || [ -n "$missing" ]; then
  # First issuance, or a name was added (for example www): same lineage, new name list.
  [ -z "$missing" ] || echo "Adding to the certificate:$missing"
  certbot certonly --webroot -w "$webroot" --cert-name smart-museum --non-interactive --agree-tos \
    -m "$LETSENCRYPT_EMAIL" "${domains[@]}" --expand --deploy-hook "$hook" ${DRY_RUN:+--dry-run}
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
echo "HTTPS enabled by WildFly for $PUBLIC_HOSTS; renewal is automatic."
