# TLS and SSL Labs evidence (Member C, C1)

Fresh assessment of the production HTTPS edge (WildFly 42 on Ubuntu 26.04, no reverse proxy). No
configuration was changed for this assessment.

| Item | Value |
|---|---|
| SSL Labs scans | 2026-12-20, 23:13:54 to 23:14:13 UTC, engine 2.4.3, criteria 2009q, fresh (`startNew`), not published on the SSL Labs boards |
| Server checks | 2026-12-20, 23:12 to 23:16 UTC, from outside (laptop) and on the server |
| Deployed release | `6df6054`. TLS settings come from `deployment/production/wildfly-production.cli.template`, unchanged on `main` since then |

## 1. SSL Labs grades

| Host | Grade | Grade ignoring trust | Warnings | Protocols | HSTS | Forward secrecy |
|---|---|---|---|---|---|---|
| `www.smartmuseum-iot.me` | **A+** | A+ | none | TLS 1.2, TLS 1.3 | max-age 31536000 | yes (all suites) |
| `admin.smartmuseum-iot.me` | **A+** | A+ | none | TLS 1.2, TLS 1.3 | max-age 31536000 | yes |
| `api.smartmuseum-iot.me` | **A+** | A+ | none | TLS 1.2, TLS 1.3 | max-age 31536000 | yes |
| `client.smartmuseum-iot.me` (redirect) | **A+** | A+ | none | TLS 1.2, TLS 1.3 | max-age 31536000 | yes |

All four: certificate chain without issues, CAA record found (`letsencrypt.org`), one IPv4 endpoint
(13.50.54.130). Anyone can check again on https://www.ssllabs.com/ssltest/ ; the grade must be read from a
new scan, not from this file, before it is presented.

Cipher suites offered (same on the four hosts, ECDSA P-256 key):

- TLS 1.3: `TLS_AES_256_GCM_SHA384`, `TLS_AES_128_GCM_SHA256`, `TLS_CHACHA20_POLY1305_SHA256`
- TLS 1.2: `ECDHE-ECDSA` with `AES_256_GCM`, `AES_128_GCM`, `CHACHA20_POLY1305`, and the CBC suites
  `AES_256_CBC_SHA384`, `AES_128_CBC_SHA256`, `AES_256_CBC_SHA`, `AES_128_CBC_SHA`

## 2. Checks from outside

| Check | Result |
|---|---|
| TLS 1.0 / TLS 1.1 handshake | refused ("no protocols available") |
| TLS 1.2 / TLS 1.3 handshake | `ECDHE-ECDSA-AES256-GCM-SHA384` / `TLS_AES_256_GCM_SHA384` |
| `http://www`, `http://admin`, `http://api` | 302 to the same URL in HTTPS |
| `http://client`, `https://client` | 301 to `https://www.smartmuseum-iot.me/` (path and query kept) |
| Headers on `www` and `admin` | `Strict-Transport-Security: max-age=31536000`, `Content-Security-Policy` (`default-src 'self'; connect-src 'self' https://api.smartmuseum-iot.me; ... frame-ancestors 'none'`), `X-Content-Type-Options: nosniff`, `Referrer-Policy: no-referrer` |
| Headers on `api` and `client` | HSTS and `nosniff` |
| CORE and IAM through the public host | `/core/health` and `/iam/health` return 404 |
| Bare IP, unknown host name | 404 on 80 and 443 (no WildFly welcome page) |
| Ports 8180, 8443, 9990, 27017, 1883, 8883, 1880 | closed from the Internet |

## 3. Certificate and renewal

| Item | Value |
|---|---|
| Issuer | Let's Encrypt `YE1` |
| Names | `www`, `admin`, `api`, `client` `.smartmuseum-iot.me` |
| Valid until | 2027-03-07 23:14 UTC (77 days at the check) |
| Renewal | `certbot.timer` (twice a day), webroot `/var/www/letsencrypt` served by WildFly, deploy hook `/usr/local/sbin/smart-museum-install-cert` (reloads the key store in WildFly without restart) |
| Renewal test | `certbot renew --dry-run` on 2026-12-20 23:15 UTC: "all simulated renewals succeeded" |
| CAA | `smartmuseum-iot.me. CAA 0 issue "letsencrypt.org"` |

## 4. Findings

| Finding | Decision |
|---|---|
| TLS 1.2 also offers CBC suites (SSL Labs marks them weak, the grade stays A+) | Accepted. Removing them could break older clients for no grade gain. They can be dropped later in `cipher-suite-filter` of the template if the team wants GCM/ChaCha only. |
| No OCSP stapling | Accepted: Let's Encrypt has ended OCSP; not a grading factor. |
| SSL Labs sees ALPN `http/1.1` only, although `enable-http2=true` is set | No security impact. Investigate only if HTTP/2 becomes a requirement. |
| HSTS without `includeSubDomains`/`preload` | Deliberate: the apex is on GitHub Pages without valid HTTPS. Rationale in `DOCS/deployment/DOMAINES_TLS_CAA_HSTS.md`. |

## 5. Rollback

No TLS change was made for this report. If a later TLS change breaks clients: restore the previous
`standalone.xml` (`/opt/smart-museum/wildfly/standalone/configuration/standalone.xml.before-*`, made by
`configure-wildfly.sh`) and restart `smart-museum-wildfly`; the certificate and key store are not affected.
