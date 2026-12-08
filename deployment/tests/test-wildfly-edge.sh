#!/usr/bin/env bash
# Tests of "WildFly is the public edge" (no reverse proxy), without WildFly, certbot or a server:
#
#   bash deployment/tests/test-wildfly-edge.sh
#
# 1. Contract of the rendered WildFly CLI template and of the systemd unit.
# 2. install-public-cert.sh with real openssl and a throwaway certificate (stubbed id, systemctl,
#    chown, jboss-cli): key store content, permissions, reload, refusals, no secret printed.
# 3. migrate-nginx-to-wildfly.sh refuses to change anything when its preflight fails.
set -euo pipefail
# Git Bash on Windows rewrites an argument such as /CN=... into a Windows path; this keeps it as is.
# Ignored on Linux.
export MSYS2_ARG_CONV_EXCL='/CN='
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
P="$HERE/production"
WORK=$(mktemp -d)
trap 'rm -rf -- "${WORK:?}"' EXIT
passed=0; failed=0
ok() { passed=$((passed + 1)); printf 'PASS  %s\n' "$1"; }
ko() { failed=$((failed + 1)); printf 'FAIL  %s\n' "$1"; [ -z "${2:-}" ] || printf '%s\n' "$2" | sed 's/^/      /'; }
t() { local name=$1; shift; if "$@" > /dev/null 2>&1; then ok "$name"; else ko "$name"; fi; }

# ---- 1. CLI template and systemd unit ----------------------------------------------------------------
CLI="$WORK/rendered.cli"
sed -e 's/@CLIENT_HOST@/client.example.org/g' -e 's/@ADMIN_HOST@/admin.example.org/g' \
    -e 's/@API_HOST@/api.example.org/g' "$P/wildfly-production.cli.template" > "$CLI"
has() { grep -qF -- "$1" "$CLI"; }
# Elytron enables TLS 1.3 only when its cipher suites are named (SSL Labs capped the grade at A- without it).
t "template: TLS 1.3 cipher suites named on the public context" sh -c "grep -F 'server-ssl-context=museumPublicSSC:add' '$CLI' | grep -qF 'cipher-suite-names=\"TLS_AES_256_GCM_SHA384'"
# The plain 127.0.0.1:8180 listener is redirected to HTTPS at the edge: local checks must use 443.
t "local checks use HTTPS 443, not the redirected 8180 listener" sh -c "! grep -nE 'http://127\.0\.0\.1:8180' '$P/deploy-wars.sh' '$P/runtime-acceptance.sh' '$P/healthcheck.sh'"
t "template: no placeholder left after rendering" sh -c "! grep -q '@[A-Z_]*@' '$CLI'"
t "template: interface external (all addresses) for 80/443" has '/interface=external:add(any-address=true)'
t "template: http socket on external, port 80" sh -c "grep -qF 'socket-binding=http:write-attribute(name=interface,value=external)' '$CLI' && grep -qF 'socket-binding=http:write-attribute(name=port,value=80)' '$CLI'"
t "template: https socket on external, port 443" sh -c "grep -qF 'socket-binding=https:write-attribute(name=interface,value=external)' '$CLI' && grep -qF 'socket-binding=https:write-attribute(name=port,value=443)' '$CLI'"
t "template: health listener 8180 on the loopback 'public' interface" has 'socket-binding=http-local:add(interface=public,port=8180)'
t "template: no other socket moved to external" sh -c "[ \$(grep -c 'value=external' '$CLI') = 2 ]"
t "template: public SSL context TLS 1.3/1.2 on the Let's Encrypt key store" sh -c "grep -qF 'key-store=museumPublicKS:add(path=\"/etc/smart-museum/tls/public.p12\",type=PKCS12' '$CLI' && grep -qF 'museumPublicSSC:add(key-manager=museumPublicKM,protocols=[\"TLSv1.3\",\"TLSv1.2\"]' '$CLI'"
t "template: HTTPS listener uses the public SSL context, HTTP/2, 1 MiB bodies" sh -c "grep -qF 'https-listener=https:write-attribute(name=ssl-context,value=museumPublicSSC)' '$CLI' && grep -qF 'name=enable-http2,value=true' '$CLI' && grep -qF 'name=max-post-size,value=1048576' '$CLI'"
t "template: X-Forwarded-* never trusted on public port 80" has 'http-listener=default:write-attribute(name=proxy-address-forwarding,value=false)'
t "template: X-Forwarded-* trusted only on the loopback 8180 listener" sh -c "[ \$(grep -c 'proxy-address-forwarding=true\|proxy-address-forwarding,value=true' '$CLI') = 1 ] && grep -qF 'http-listener=local:add(socket-binding=http-local,proxy-address-forwarding=true' '$CLI'"
t "template: HTTP->HTTPS redirect except ACME challenges" has "expression=\"not secure and not path-prefix('/.well-known/acme-challenge') -> redirect('https://%{i,Host}%U%q')\""
t "template: CSP limited to the API host" has "connect-src 'self' https://api.example.org;"
t "template: welcome page and EJB http-invoker removed, unknown hosts 404" sh -c "grep -qF 'host=default-host/location=\\/:remove' '$CLI' && grep -qF 'host=default-host/setting=http-invoker:remove' '$CLI' && grep -qF 'host=default-host/filter-ref=museum-reject:add' '$CLI' && grep -qF 'expression-filter=museum-reject:add(expression=\"response-code(404)\")' '$CLI'"
for host in smartmuseum-host admin-smartmuseum-host api-smartmuseum-host; do
  t "template: $host has ACME location, redirect (priority 10), HSTS on HTTPS, nosniff" sh -c \
    "grep -qF 'host=$host/location=\\/.well-known\\/acme-challenge:add(handler=museum-acme)' '$CLI' && grep -qF 'host=$host/filter-ref=museum-https-redirect:add(priority=10)' '$CLI' && grep -qF 'host=$host/filter-ref=museum-hsts:add(predicate=\"secure\")' '$CLI' && grep -qF 'host=$host/filter-ref=museum-nosniff:add' '$CLI'"
done
t "template: CSP and Referrer-Policy on Client and Admin" sh -c "[ \$(grep -c 'filter-ref=museum-csp:add' '$CLI') = 2 ] && [ \$(grep -c 'filter-ref=museum-referrer:add' '$CLI') = 2 ]"
t "template: login rate limit on the API host" has "host=api-smartmuseum-host/filter-ref=museum-login-limit:add(predicate=\"path('/api/auth/login')\")"
t "template: internal-server for CORE/IAM unchanged on 127.0.0.1:8443" sh -c "grep -qF '/interface=internal:add(inet-address=127.0.0.1)' '$CLI' && grep -qF 'socket-binding=internal-https:add(interface=internal,port=8443)' '$CLI'"
batch_lines_ok() { # every command between batch and run-batch is an operation with balanced () and quotes
  awk '/^batch$/ {b=1; next} /^run-batch$/ {b=0} b && NF && $0 !~ /^#/ {
    if ($0 !~ /^\//) { print "not an operation: " $0; bad=1 }
    o=gsub(/\(/,"("); c=gsub(/\)/,")"); if (o != c) { print "parentheses: " $0; bad=1 }
    q=gsub(/"/,"\""); if (q % 2) { print "quotes: " $0; bad=1 } } END { exit bad }' "$CLI"
}
out=$(batch_lines_ok) && ok "template: every batch line is a well-formed operation" || ko "template: malformed batch line" "$out"

# ---- 1b. Old Client names redirected to CLIENT_HOST (CLIENT_REDIRECT_HOSTS) ----------------------------
R="$WORK/redirect.cli"
sed -e 's/@CLIENT_HOST@/www.example.org/g' -e 's/@CLIENT_REDIRECT_ALIASES@/"client.example.org","old.example.org"/g' \
    "$P/wildfly-client-redirect.cli.template" | grep -v '^#' > "$R"
t "redirect template: no placeholder left after rendering" sh -c "! grep -q '@[A-Z_]*@' '$R'"
t "redirect template: 301 to https://CLIENT_HOST with path and query, ACME excluded" grep -qF "expression=\"not path-prefix('/.well-known/acme-challenge') -> { set(attribute='%{o,Location}', value='https://www.example.org%U%q'); response-code(301) }\"" "$R"
t "redirect template: host with every old name, ACME location, HSTS on HTTPS" sh -c "grep -qF 'host=client-redirect-host:add(alias=[\"client.example.org\",\"old.example.org\"])' '$R' && grep -qF 'host=client-redirect-host/location=\\/.well-known\\/acme-challenge:add(handler=museum-acme)' '$R' && grep -qF 'host=client-redirect-host/filter-ref=museum-hsts:add(predicate=\"secure\")' '$R'"
{ echo batch; cat "$R"; echo run-batch; } > "$WORK/rb.cli"
out=$(CLI="$WORK/rb.cli"; batch_lines_ok) && ok "redirect template: every line is a well-formed operation" || ko "redirect template: malformed line" "$out"
t "configure-wildfly.sh inserts the redirect block only when CLIENT_REDIRECT_HOSTS is set" sh -c "grep -qF 'if [ -n \"\$CLIENT_REDIRECT_HOSTS\" ]' '$P/configure-wildfly.sh' && grep -qF 'wildfly-client-redirect.cli.template' '$P/configure-wildfly.sh'"
hosts_env() { # hosts_env REDIRECTS -> PUBLIC_HOSTS printed by load_hosts, or failure
  local c="$WORK/conf-$RANDOM"; mkdir -p "$c"
  printf 'CLIENT_HOST=www.example.org\nADMIN_HOST=admin.example.org\nAPI_HOST=api.example.org\nCLIENT_REDIRECT_HOSTS="%s"\n' "$1" > "$c/server.env"
  ( export SMART_MUSEUM_CONF=$c; . "$P/lib.sh"; load_hosts; echo "$PUBLIC_HOSTS" )
}
eq() { [ "$1" = "$2" ]; }
t "lib.sh: redirect names added to PUBLIC_HOSTS (certificate names)" eq "$(hosts_env client.example.org 2>&1)" 'www.example.org admin.example.org api.example.org client.example.org'
t "lib.sh: no redirect names -> the three names" eq "$(hosts_env '' 2>&1)" 'www.example.org admin.example.org api.example.org'
hosts_refused() { ! hosts_env "$1" > /dev/null 2>&1; }
t "lib.sh: redirect name equal to a served name refused" hosts_refused admin.example.org
t "lib.sh: invalid redirect name refused" hosts_refused Client.Example.org
t "enable-https.sh: certificate covers every public name, re-issued when one is missing" sh -c "grep -qF 'for h in \$PUBLIC_HOSTS; do domains+=(-d \"\$h\"); done' '$P/enable-https.sh' && grep -qF -- '--expand' '$P/enable-https.sh'"
t "enable-https.sh: refuses a name that does not resolve to this server" grep -qF 'Fix its DNS record first' "$P/enable-https.sh"

U="$P/smart-museum-wildfly.service"
t "unit: runs as smartmuseum" grep -qx 'User=smartmuseum' "$U"
t "unit: only CAP_NET_BIND_SERVICE (ambient and bounding)" sh -c "grep -qx 'AmbientCapabilities=CAP_NET_BIND_SERVICE' '$U' && grep -qx 'CapabilityBoundingSet=CAP_NET_BIND_SERVICE' '$U'"
t "unit: management and other sockets stay on loopback" grep -q -- '-b 127.0.0.1 -bmanagement 127.0.0.1' "$U"
t "unit: NoNewPrivileges kept" grep -qx 'NoNewPrivileges=true' "$U"
t "no Nginx left: templates and render script removed" sh -c "[ ! -e '$P/render-nginx.sh' ] && [ ! -e '$P/nginx' ]"
t "no Nginx left: setup-server.sh does not install nginx" sh -c "! grep -E '^apt-get install' '$P/setup-server.sh' | grep -qw nginx"
t "no Nginx left: enable-https.sh uses WildFly and the deploy hook" sh -c "! grep -qi nginx '$P/enable-https.sh' && grep -q 'install-public-cert.sh' '$P/enable-https.sh' && grep -q -- '--webroot' '$P/enable-https.sh'"
t "configure-wildfly.sh: temporary self-signed certificate never overwrites an existing key store" grep -q 'if \[ ! -s "\$public_ks" \]' "$P/configure-wildfly.sh"

# ---- 2. install-public-cert.sh (real openssl) --------------------------------------------------------
mkdir -p "$WORK/bin" "$WORK/conf/tls" "$WORK/le" "$WORK/wildfly/bin"
printf '#!/bin/sh\necho 0\n' > "$WORK/bin/id"
printf '#!/bin/sh\nexit 0\n' > "$WORK/bin/chown"
printf '#!/bin/sh\necho "systemctl $*" >> "%s/calls"\n[ "${STUB_WILDFLY_ACTIVE:-1}" = 1 ]\n' "$WORK" > "$WORK/bin/systemctl"
printf '#!/bin/sh\necho "jboss-cli $*" >> "%s/calls"\n' "$WORK" > "$WORK/wildfly/bin/jboss-cli.sh"
chmod +x "$WORK/bin/"* "$WORK/wildfly/bin/jboss-cli.sh"
PASSWORD=$(openssl rand -hex 24)
printf 'SMART_MUSEUM_ENV=prod\nTLS_KEYSTORE_PASSWORD=%s\n' "$PASSWORD" > "$WORK/conf/prod.env"
cert() { # cert <dir> <days>
  mkdir -p "$1"
  openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:P-256 -nodes -days "$2" -subj "/CN=api.example.org" \
    -addext "subjectAltName=DNS:client.example.org,DNS:admin.example.org,DNS:api.example.org" \
    -keyout "$1/privkey.pem" -out "$1/fullchain.pem" > /dev/null 2>&1
}
cert "$WORK/le" 90
H="$P/install-public-cert.sh"
run_hook() { # run_hook <lineage> [args]
  local lineage=$1; shift
  set +e
  OUT=$(PATH="$WORK/bin:$PATH" SMART_MUSEUM_CONF="$WORK/conf" WILDFLY_HOME="$WORK/wildfly" RENEWED_LINEAGE="$lineage" \
    bash "$H" "$@" 2>&1)
  STATUS=$?
  set -e
}
: > "$WORK/calls"; run_hook "$WORK/le"
[ $STATUS = 0 ] && ok "hook: installs the certificate" || ko "hook: installs the certificate" "$OUT"
KS="$WORK/conf/tls/public.p12"
t "hook: key store readable with TLS_KEYSTORE_PASSWORD and holds the certificate" sh -c \
  "P12=\"$PASSWORD\" openssl pkcs12 -in '$KS' -nokeys -passin env:P12 2>/dev/null | openssl x509 -noout -subject | grep -q 'api.example.org'"
t "hook: key store holds the private key" sh -c "P12=\"$PASSWORD\" openssl pkcs12 -in '$KS' -nocerts -nodes -passin env:P12 2>/dev/null | grep -q 'PRIVATE KEY'"
mode=$(stat -c %a "$KS" 2> /dev/null || echo "?")
case "$(uname -s)" in
  MINGW* | MSYS* | CYGWIN*) printf 'SKIP  hook: key store mode 600 (Windows file system cannot represent it; checked on Linux/CI)\n' ;;
  *) [ "$mode" = 600 ] && ok "hook: key store mode 600" || ko "hook: key store mode 600 (found $mode)" ;;
esac
t "hook: WildFly reloads key store and key manager (no restart)" grep -qF 'museumPublicKS:load(),/subsystem=elytron/key-manager=museumPublicKM:init()' "$WORK/calls"
t "hook: management interface on 127.0.0.1:9990 only" grep -qF -- '--controller=127.0.0.1:9990' "$WORK/calls"
t "hook: no restart of WildFly" sh -c "! grep -q 'restart' '$WORK/calls'"
grep -qF "$PASSWORD" <<< "$OUT" && ko "hook: password never printed" || ok "hook: password never printed"
leftovers=$(find "$WORK/conf/tls" -name 'public.p12.*' | wc -l)
[ "$leftovers" -eq 0 ] && ok "hook: no temporary file left" || ko "hook: no temporary file left ($leftovers found)"

: > "$WORK/calls"; run_hook "$WORK/le" --no-reload
[ $STATUS = 0 ] && ! grep -q jboss-cli "$WORK/calls" && ok "hook --no-reload: writes the key store, no reload" || ko "hook --no-reload" "$OUT"
: > "$WORK/calls"; STUB_WILDFLY_ACTIVE=0 run_hook "$WORK/le"
[ $STATUS = 0 ] && ! grep -q jboss-cli "$WORK/calls" && ok "hook: WildFly stopped -> no reload attempted" || ko "hook stopped" "$OUT"

before=$(sha256sum "$KS" | cut -d' ' -f1)
cert "$WORK/other" 90; cp "$WORK/le/fullchain.pem" "$WORK/mismatch.pem"; mkdir -p "$WORK/mix"
cp "$WORK/le/fullchain.pem" "$WORK/mix/fullchain.pem"; cp "$WORK/other/privkey.pem" "$WORK/mix/privkey.pem"
run_hook "$WORK/mix"
[ $STATUS != 0 ] && grep -q 'do not match' <<< "$OUT" && [ "$(sha256sum "$KS" | cut -d' ' -f1)" = "$before" ] \
  && ok "hook: certificate/key mismatch refused, key store unchanged" || ko "hook mismatch" "$OUT"
# An already expired certificate: keytool can back-date it (valid from 3 days ago for 1 day).
mkdir -p "$WORK/expired"
if command -v keytool > /dev/null && keytool -genkeypair -alias x -keyalg EC -groupname secp256r1 -startdate -3d -validity 1 \
     -dname "CN=api.example.org" -storetype PKCS12 -keystore "$WORK/expired/x.p12" -storepass changeit > /dev/null 2>&1; then
  openssl pkcs12 -in "$WORK/expired/x.p12" -nocerts -nodes -passin pass:changeit -out "$WORK/expired/privkey.pem" > /dev/null 2>&1 || true
  openssl pkcs12 -in "$WORK/expired/x.p12" -nokeys -passin pass:changeit -out "$WORK/expired/fullchain.pem" > /dev/null 2>&1 || true
fi
if [ ! -s "$WORK/expired/fullchain.pem" ] || openssl x509 -in "$WORK/expired/fullchain.pem" -noout -checkend 0 > /dev/null 2>&1; then
  printf 'SKIP  hook: expired certificate refused (no expired test certificate could be created here)\n'
else
  run_hook "$WORK/expired"
  [ $STATUS != 0 ] && grep -q 'expired' <<< "$OUT" && [ "$(sha256sum "$KS" | cut -d' ' -f1)" = "$before" ] \
    && ok "hook: expired certificate refused, key store unchanged" || ko "hook expired" "$OUT"
fi
run_hook "$WORK/missing"
[ $STATUS != 0 ] && grep -q 'missing' <<< "$OUT" && ok "hook: missing certificate refused" || ko "hook missing" "$OUT"
cp "$WORK/conf/prod.env" "$WORK/prod.env.bak"; printf 'SMART_MUSEUM_ENV=prod\n' > "$WORK/conf/prod.env"
run_hook "$WORK/le"
[ $STATUS != 0 ] && grep -q 'TLS_KEYSTORE_PASSWORD is missing' <<< "$OUT" && ok "hook: missing keystore password refused" || ko "hook no password" "$OUT"
cp "$WORK/prod.env.bak" "$WORK/conf/prod.env"

# ---- 3. Migration preflight refuses and changes nothing -----------------------------------------------
mkdir -p "$WORK/mig/bin" "$WORK/mig/conf"
printf 'CLIENT_HOST=client.example.org\nADMIN_HOST=admin.example.org\nAPI_HOST=api.example.org\n' > "$WORK/mig/conf/server.env"
printf '#!/bin/sh\necho 0\n' > "$WORK/mig/bin/id"
printf '#!/bin/sh\necho "systemctl $*" >> "%s/mig/calls"\nexit 3\n' "$WORK" > "$WORK/mig/bin/systemctl"
for tool in curl ss ufw; do printf '#!/bin/sh\nexit 1\n' > "$WORK/mig/bin/$tool"; done
chmod +x "$WORK/mig/bin/"*
: > "$WORK/mig/calls"
set +e
OUT=$(PATH="$WORK/mig/bin:$PATH" SMART_MUSEUM_CONF="$WORK/mig/conf" WILDFLY_HOME="$WORK/mig/wildfly" bash "$P/migrate-nginx-to-wildfly.sh" 2>&1)
STATUS=$?
set -e
[ $STATUS != 0 ] && grep -q 'nothing was changed' <<< "$OUT" && ok "migrate: failed preflight stops before any change" || ko "migrate preflight" "$OUT"
grep -qE 'systemctl (stop|start|disable|daemon-reload)' "$WORK/mig/calls" && ko "migrate: no service touched on failed preflight" || ok "migrate: no service touched on failed preflight"
set +e
OUT=$(PATH="$WORK/mig/bin:$PATH" SMART_MUSEUM_CONF="$WORK/mig/conf" bash "$P/migrate-nginx-to-wildfly.sh" --rollback "$WORK/none" 2>&1); STATUS=$?
set -e
[ $STATUS != 0 ] && grep -q 'No migration backup found' <<< "$OUT" && ok "migrate --rollback: refuses without a backup" || ko "migrate rollback" "$OUT"
for s in install-public-cert.sh migrate-nginx-to-wildfly.sh enable-https.sh configure-wildfly.sh; do
  t "syntax: $s" bash -n "$P/$s"
done

echo "$passed passed, $failed failed"
[ "$failed" -eq 0 ]
