# Smart Museum — Cloud Deployment Architecture and VM Readiness Plan

**Document status:** Corrected planning document (P2.4.1.1). Documentation only.
**Repository:** `C:\Users\souro\Desktop\MBK project`, branch `main`, commit `e2714b2`
**Scope:** P2 — backend, middleware, API, MongoDB integration, WildFly, cloud VM, Nginx, public domain/TLS, CI/CD, security, deployment and rollback.
**Out of scope:** P1 (IoT gateway, Node-RED flow logic, Mosquitto configuration) and P3 (client/admin PWAs) implementations.

> **Read-only notice.** This document describes a future deployment. It does not provision infrastructure, create cloud resources, purchase services, modify DNS or certificates, restart services, write to databases, deploy applications, or change P1/P3 code. No credential values, passwords, tokens, private keys, or secret connection strings appear in this document. All secret material is referenced by name and must be injected at runtime from a secret manager.

---

## 0. Placeholder and secret-handling conventions

| Placeholder | Meaning |
|---|---|
| `<PUBLIC_DOMAIN>` | A **registered** production domain, to be decided. Not `smartmuseum.test`. |
| `<API_HOSTNAME>` | Public API hostname, e.g. `api.<PUBLIC_DOMAIN>`. |
| `<CLIENT_HOSTNAME>` | Public client PWA hostname, e.g. `app.<PUBLIC_DOMAIN>`. |
| `<ADMIN_HOSTNAME>` | Public admin PWA hostname, e.g. `admin.<PUBLIC_DOMAIN>`. |
| `<VM_PUBLIC_IP>` | Static public IPv4 address of the VM. |
| `<VM_INTERNAL_IP>` | Private address of the VM inside the cloud network. |
| `<INJECT_FROM_SECRET_MANAGER>` | Value fetched at runtime from the chosen secret manager. |
| `<MONGO_CONNECTION_URI>` | Full MongoDB URI whose credentials come from the secret manager. |
| `<TLS_CERT_PATH>` / `<TLS_KEY_PATH>` | Paths to a publicly trusted certificate chain and its private key on the VM. |
| `<KEYSTORE_PATH_ON_VM>` | Path to a PKCS#12 keystore **only if** WildFly terminates TLS itself (not the baseline). |

Rules enforced throughout this document:

1. Secret values are never written to the repository, documentation, shell history, logs, or terminal output.
2. Secret values are never copied from `middleware/config/*.env` into this plan.
3. Production uses new secrets generated for production; DEV secrets are not promoted.
4. Private keys and keystores are stored with restrictive permissions and are never committed.

---

## 1. System components and current baseline

### 1.1 Application components

| Component | Technology | Deployable unit | Owner |
|---|---|---|---|
| Public REST API | Jakarta EE 11 / WildFly 42 | `smart-museum.war` (context `/api`) | P2 |
| Identity and access | Jakarta EE 11 / WildFly 42 | `smart-museum-iam.war` (context `/iam`) | P2 |
| Core business/persistence | Jakarta EE 11 / WildFly 42 | `smart-museum-core.war` (context `/core`) | P2 |
| Client PWA | React/Vite static WAR | `smart-museum-client.war` (context `/`) | P3 |
| Admin PWA | React/Vite static WAR | `smart-museum-admin.war` (context `/`) | P3 |
| Database | MongoDB 7 via JNoSQL/Jakarta Data | MongoDB server / Atlas | P2 |
| Broker | Mosquitto | MQTT broker | P1 |
| Flow integration | Node-RED | Flow runtime | P1 |
| Edge gateway | Python `gateway-agent` on Raspberry Pi | systemd service | P1 |

**Correction:** the stack contains **five** WildFly WARs — three middleware services and two static PWAs — not three.

### 1.2 WildFly virtual hosts and context roots (verified)

| WAR | Context root | Undertow host resource | DEV alias |
|---|---|---|---|
| `smart-museum.war` | `/api` | `api-smartmuseum-host` | `api.smartmuseum.test` |
| `smart-museum-core.war` | `/core` | `internal-host` on `internal-server` | internal only |
| `smart-museum-iam.war` | `/iam` | `internal-host` on `internal-server` | internal only |
| `smart-museum-client.war` | `/` | `smartmuseum-host` | `smartmuseum.test` |
| `smart-museum-admin.war` | `/` | `admin-smartmuseum-host` | `admin.smartmuseum.test` |

CORE and IAM are pinned to `internal-server` (127.0.0.1:8080) in their `jboss-web.xml`, so they are never served by the public listener regardless of the `Host` header. The public API and both PWAs are selected by **Undertow virtual host**, which depends on the incoming `Host` header. This has a direct consequence for Nginx: **the `Host` header must be preserved**, otherwise WildFly routes the request to `default-host` and serves the wrong application or a 404.

### 1.3 Verified current environment

- Development only, on Windows.
- Per the prior preflight, WildFly and Docker were **not running**; MongoDB connectivity cannot be re-verified in this environment.
- DEV hostnames are local aliases in the Windows hosts file.
- `deployment/README.md` states explicitly that the aliases are **local development defaults, not production domains**.
- `deployment/README.md` states that an M2 rollback drill was **not run**; rollback must be treated as unverified.
- CI exists only as `.github/workflows/middleware-ci.yml` (`mvn -B -f middleware/pom.xml verify` on Ubuntu with Java 21). There is no deployment job.

---

## 2. Environment classification: DEV versus production

### 2.1 Development environment (current)

| Aspect | DEV value |
|---|---|
| Domain | `smartmuseum.test`, `admin.smartmuseum.test`, `api.smartmuseum.test` |
| DNS | Windows hosts file → `127.0.0.1` |
| TLS | mkcert locally trusted certificate; PKCS#12 keystore for WildFly |
| WildFly profile | `dev` (`-Profile dev`) |
| Environment file | `middleware/config/dev.env` (Git-ignored) |
| Database | `localhost:27018`, database `museum_m2_sandbox`, no authentication |
| Secret storage | local env file and `%LOCALAPPDATA%` |
| Broker | Docker Compose Mosquitto on `127.0.0.1:1883`, no TLS |
| Public exposure | none |

### 2.2 Production environment (planned, not implemented)

| Aspect | Production requirement |
|---|---|
| Domain | A **registered** domain, `<PUBLIC_DOMAIN>`; subdomains per Section 3.2 |
| DNS | Public A/AAAA records at the registrar/DNS provider |
| TLS | Publicly trusted certificate for the real domain (e.g. Let's Encrypt) |
| WildFly profile | `prod` (a `prod` profile is accepted by scripts, but `middleware/config/prod.env` does not exist — only `prod.env.example`) |
| Environment file | Generated at boot from the secret manager, not committed |
| Database | Authenticated, private-network MongoDB (Atlas or self-hosted); choice OPEN |
| Secret storage | Cloud secret manager with runtime injection |
| Broker | P1-owned TLS listener; P1 decision required before exposure |
| Public exposure | TCP 80 and 443 only, through Nginx |

### 2.3 Public-domain prerequisite (correction)

`smartmuseum.test` is a **development-only** name. The `.test` TLD is reserved for testing (RFC 2606) and is not a registrable public domain. It must never be presented as a production domain, and no public certificate authority will issue a publicly trusted certificate for it.

Before any public deployment:

1. Register a real domain (`<PUBLIC_DOMAIN>`) or obtain delegated control of one.
2. Create the DNS records in Section 3.2.
3. Obtain a publicly trusted certificate for those names.
4. Update WildFly virtual-host aliases and `CORS_ALLOWED_ORIGINS` to the production hostnames.
5. Update the PWA build-time API URL (P3 coordination) to `<API_HOSTNAME>`.

No DNS or certificate change is made by this task.

---

## 3. Production network architecture

### 3.1 Corrected topology

```
                         Internet
                            |
              +-------------+-------------+
              |                           |
        TCP 80 (redirect, ACME)     TCP 443 (HTTPS)
              |                           |
              +----------> Nginx <--------+
                     (sole public HTTP/HTTPS entry point)
                            |
             +--------------+---------------+
             |                              |
   Host: <API_HOSTNAME>            Host: <CLIENT_HOSTNAME>
   location /api/                  location /
             |                              |
   Host: <ADMIN_HOSTNAME>
   location /
             |                              |
             +--------------+---------------+
                            |
              WildFly public HTTP listener
              127.0.0.1:8081 (loopback only)
                            |
        +-------------------+-------------------+
        |                   |                   |
   api-smartmuseum-host  smartmuseum-host  admin-smartmuseum-host
   (smart-museum.war)    (client WAR)      (admin WAR)

   WildFly internal-server 127.0.0.1:8080
        +--> /core  (CORE WAR)
        +--> /iam   (IAM WAR)

   MongoDB: loopback 127.0.0.1:27017 or private Atlas endpoint
   WildFly management: 127.0.0.1:9990 (SSH tunnel / admin allowlist only)

   P1 boundary (not modified by P2):
   Raspberry Pi --> TCP 8883 MQTT/TLS --> Mosquitto --> Node-RED
   Node-RED --> POST http://127.0.0.1:8081/api/ingest/measurements
                (with Host: <API_HOSTNAME>, or via the Nginx API host)
```

### 3.2 Future DNS records (documented only, not created)

| Type | Name | Value | Purpose |
|---|---|---|---|
| A / AAAA | `<API_HOSTNAME>` | `<VM_PUBLIC_IP>` | Public API |
| A / AAAA | `<CLIENT_HOSTNAME>` | `<VM_PUBLIC_IP>` | Client PWA |
| A / AAAA | `<ADMIN_HOSTNAME>` | `<VM_PUBLIC_IP>` | Admin PWA |
| CAA | `<PUBLIC_DOMAIN>` | issuing CA (e.g. Let's Encrypt) | Restrict certificate issuance |

Notes:

- Avoid a wildcard record unless explicitly required; three explicit names are easier to audit.
- All three names may resolve to the same IP; Nginx separates them by `server_name`.
- Do not create public records for `smartmuseum.test` or its subdomains.

### 3.3 Port matrix (corrected and consistent)

| Component | Bind address (production) | Public inbound? | Purpose |
|---|---|---|---|
| Nginx HTTP | `0.0.0.0:80` | Yes | HTTP→HTTPS redirect and ACME HTTP-01 challenge |
| Nginx HTTPS | `0.0.0.0:443` | Yes | Public TLS termination |
| WildFly public HTTP listener | `127.0.0.1:8081` | No | Nginx upstream for API and both PWAs |
| WildFly internal server (CORE/IAM) | `127.0.0.1:8080` | No | Internal service calls only |
| WildFly management | `127.0.0.1:9990` | No | Admin via SSH tunnel or allowlisted admin IP |
| MongoDB | `127.0.0.1:27017` or Atlas endpoint | No | Database |
| Mosquitto internal | `127.0.0.1:1883` | No | Node-RED / local clients |
| Mosquitto MQTT/TLS | `0.0.0.0:8883` (optional) | P1 decision | Gateway telemetry |
| Node-RED | `127.0.0.1:1880` | No | Flow editor/runtime |

### 3.4 Port conflict and resolution (correction)

The current DEV layout applies `deployment/wildfly-standard-ports.cli`, which makes **WildFly itself** listen on TCP 80 and 443, with an `https-redirect` filter on port 80. The previous draft of this plan proposed Nginx on 80/443 **and** WildFly on 80/443 on the same VM. That is impossible: two processes cannot bind the same address/port.

Resolution for production:

1. Nginx is the **only** process bound to `0.0.0.0:80` and `0.0.0.0:443`.
2. WildFly's public HTTP listener is rebound to `127.0.0.1:8081`.
3. TLS terminates at Nginx. The WildFly `https` socket binding and `https-listener` must **not** remain on 443: either remove the listener or rebind the socket to `127.0.0.1:8443`. Leaving the default 443 binding in place will still conflict with Nginx even if the listener is unused. If end-to-end encryption to WildFly is required later, proxy over HTTPS to `127.0.0.1:8443`.
4. The `https-redirect` filter becomes redundant; Nginx performs the redirect.
5. The internal CORE/IAM server keeps `127.0.0.1:8080`, but **`CORE_SERVICE_URL` and `IAM_SERVICE_URL` must be HTTPS in production**: `ApiRuntimeConfiguration` rejects a non-HTTPS URL when `SMART_MUSEUM_ENV=prod`. `internal-server` currently has only a plain HTTP listener, so production must either replace that listener with an HTTPS listener on 8080 or add a new loopback HTTPS listener on a separate port; the certificate must be trusted by the API. This is **missing production work**, not a configuration option. See `deployment/CLOUD-DECISION-RECORD.md`, decision D6.
6. **Do not run `configure-wildfly-ports.ps1` unchanged in production.** A production-specific CLI/runbook is required. It is currently **MISSING**.

### 3.5 Firewall and security-group rules

| Direction | Protocol/Port | Source/destination | Decision |
|---|---|---|---|
| Inbound | TCP 80 | `0.0.0.0/0` | Allow (redirect + ACME) |
| Inbound | TCP 443 | `0.0.0.0/0` | Allow |
| Inbound | TCP 22 | Administrator IP(s) only | Allow (key-based SSH) |
| Inbound | TCP 8883 | Gateway IP(s) only | Optional, P1 decision; default deny |
| Inbound | TCP 8080, 8081, 8443, 9990, 27017, 27018, 1883, 1880 | Any | **Deny** |
| Outbound | TCP 443 | Any | Allow (updates, ACME, Atlas TLS) |
| Outbound | TCP 27017 | Atlas endpoint or loopback only | Allow if Atlas |
| Outbound | UDP/TCP 53 | Resolver | Allow |
| Outbound | UDP 123 | NTP | Allow |
| Outbound | All other | Any | Deny by default |

Internet-facing application traffic is TCP 80/443 only. TCP 22 is restricted to administrator IPs, and TCP 8883 is optional and gated on a P1 decision. Apply both the cloud security group and a host firewall (ufw/nftables); do not rely on one layer alone.

---

## 4. Nginx and TLS plan

### 4.1 Responsibilities

- Sole public HTTP/HTTPS entry point.
- HTTP→HTTPS redirect on port 80, plus ACME challenge path.
- TLS termination with a publicly trusted certificate for `<PUBLIC_DOMAIN>`.
- Host-based routing to the correct WildFly virtual host by preserving `Host`.
- Security headers and request-size/timeouts.
- **Must not** proxy `/core` or `/iam`; those remain internal.

### 4.2 Reference configuration (placeholders only)

```nginx
# /etc/nginx/conf.d/00-smartmuseum-http.conf
server {
    listen 80;
    listen [::]:80;
    server_name <API_HOSTNAME> <CLIENT_HOSTNAME> <ADMIN_HOSTNAME>;

    location /.well-known/acme-challenge/ {
        root /var/www/certbot;
    }

    location / {
        return 301 https://$host$request_uri;
    }
}

# /etc/nginx/conf.d/10-smartmuseum-api.conf
server {
    listen 443 ssl http2;
    listen [::]:443 ssl http2;
    server_name <API_HOSTNAME>;

    ssl_certificate     <TLS_CERT_PATH>;
    ssl_certificate_key <TLS_KEY_PATH>;
    ssl_protocols TLSv1.2 TLSv1.3;
    ssl_prefer_server_ciphers off;

    add_header Strict-Transport-Security "max-age=31536000" always;
    add_header X-Content-Type-Options "nosniff" always;
    add_header Referrer-Policy "no-referrer" always;

    client_max_body_size 1m;

    # API only. Do not proxy /core or /iam.
    location /api/ {
        proxy_pass http://127.0.0.1:8081;
        proxy_http_version 1.1;
        proxy_set_header Host $host;              # required for Undertow virtual host
        proxy_set_header X-Real-IP $remote_addr;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_set_header X-Forwarded-Proto $scheme;
        proxy_connect_timeout 5s;
        proxy_read_timeout 60s;
        proxy_send_timeout 60s;
    }

    location / {
        return 404;
    }
}

# /etc/nginx/conf.d/20-smartmuseum-client.conf
server {
    listen 443 ssl http2;
    listen [::]:443 ssl http2;
    server_name <CLIENT_HOSTNAME>;

    ssl_certificate     <TLS_CERT_PATH>;
    ssl_certificate_key <TLS_KEY_PATH>;
    ssl_protocols TLSv1.2 TLSv1.3;

    location / {
        proxy_pass http://127.0.0.1:8081;
        proxy_http_version 1.1;
        proxy_set_header Host $host;
        proxy_set_header X-Real-IP $remote_addr;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_set_header X-Forwarded-Proto $scheme;
    }
}

# /etc/nginx/conf.d/30-smartmuseum-admin.conf
server {
    listen 443 ssl http2;
    listen [::]:443 ssl http2;
    server_name <ADMIN_HOSTNAME>;

    ssl_certificate     <TLS_CERT_PATH>;
    ssl_certificate_key <TLS_KEY_PATH>;
    ssl_protocols TLSv1.2 TLSv1.3;

    location / {
        proxy_pass http://127.0.0.1:8081;
        proxy_http_version 1.1;
        proxy_set_header Host $host;
        proxy_set_header X-Real-IP $remote_addr;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_set_header X-Forwarded-Proto $scheme;
    }
}
```

Important details:

- `proxy_pass` has **no trailing slash or URI**, so the original request URI is preserved (`/api/health` stays `/api/health`).
- `listen ... http2` is used because it works on the Nginx versions shipped with Ubuntu 22.04/24.04. On Nginx ≥ 1.25.1 the `http2 on;` directive is preferred; validate with `nginx -t` before reload.
- `Host $host` is mandatory; using the upstream address as Host would break Undertow virtual-host selection.
- Nginx does not add or rewrite CORS headers. WildFly must allow the exact production PWA origins.
- The current contract does not require WebSocket. If one is added later, add `Upgrade`/`Connection` handling; do not add it speculatively.
- HSTS is intentionally limited to one year without `includeSubDomains` until every subdomain is confirmed HTTPS-only. Do not preload.

### 4.3 TLS certificate policy (correction)

| Option | Verdict for production |
|---|---|
| mkcert / self-signed | **DEV only.** Never use for public production. |
| DEV keystore (`smartmuseum-dev.p12` and related files) | **DEV only.** Do not copy to production. |
| Let's Encrypt via certbot/ACME | Recommended baseline: free, publicly trusted, automatable. |
| Commercial CA | Acceptable alternative if institutional policy requires it. |
| Cloud-managed certificate (load balancer/CDN) | Only if the architecture moves to a managed ingress; not the VM baseline. |

Production certificate requirements:

- Issued for `<API_HOSTNAME>`, `<CLIENT_HOSTNAME>`, `<ADMIN_HOSTNAME>` (one certificate with SANs or three certificates).
- Private key readable only by root/Nginx, never committed.
- Renewal automation with a tested reload hook.
- No reuse of DEV keys, keystores, or passwords.

---

## 5. WildFly deployment plan

### 5.1 Script inventory and classification

| Script | What it does | Classification |
|---|---|---|
| `build-all.ps1` | Builds PWA and middleware WARs; hard-codes `https://api.smartmuseum.test/api` | **DEV only**; Windows-oriented |
| `initialize-dev-environment.ps1` | Generates DEV env file, tokens, bootstrap admin | **DEV only** |
| `prepare-local-https.ps1` | mkcert + PKCS#12 keystore | **DEV only** |
| `configure-wildfly-https.ps1` | Imports DEV keystore/SSL context | **DEV only** |
| `configure-wildfly-ports.ps1` | Binds WildFly to 80/443 + internal 8080 | **DEV only** (conflicts with Nginx) |
| `configure-wildfly-hosts.ps1` | Creates Undertow hosts with `.test` aliases | DEV; aliases must change for production |
| `start-wildfly.ps1` | Starts WildFly with `-Profile dev|prod` | Reusable concept; Windows launcher |
| `deploy-wildfly-war.ps1` | Single-WAR deployment with backup/hash checks | Reusable concept; Windows/PowerShell |
| `deploy-core.ps1`, `deploy-iam.ps1`, `deploy-api.ps1` | Per-service deployment | Reusable concept; PowerShell |
| `deploy-client.ps1`, `deploy-admin.ps1` | PWA deployment | Reusable concept; PowerShell |
| `deploy-middleware.ps1` | CORE, IAM, API in order; requires a verified API backup even on first install | Reusable concept; PowerShell |
| `deploy-all.ps1` | Deploys five WARs; requires verified API backup + hash + `-ReplaceExisting` | Reusable concept; PowerShell |
| `check-deployments.ps1` | Deployment status check | Reusable concept; PowerShell |
| `rollback-api.ps1` | Restores **API WAR only**; requires backup path, hash, `-ConfirmRollback` | Partial; API only |
| `stop-wildfly.ps1` | Stops WildFly | DEV/tooling |
| `test-m2-runtime.ps1` | Acceptance test that **writes** to the DEV sandbox | **DEV only** |
| `set-acceptance-credentials.ps1` | Local acceptance credential file | **DEV only** |
| `Set-InternalServiceToken.ps1` | Token update helper | DEV-oriented |
| `Import-MuseumEnvironment.ps1` | Loads profile env file into process | Reusable concept; Windows paths |

### 5.2 Script portability status (evidence-based)

The scripts are **not demonstrated to be Linux-compatible**. They contain Windows-specific dependencies:

- `Get-NetTCPConnection` (Windows-only cmdlet) in `start-wildfly.ps1` and `configure-wildfly-ports.ps1`.
- `.bat` launchers (`standalone.bat`, `jboss-cli.bat`) instead of `standalone.sh`, `jboss-cli.sh`.
- Windows paths (`C:\...`, `%LOCALAPPDATA%`, `standalone\configuration\standalone.xml`).
- mkcert/Windows certificate-store trust assumptions.
- PowerShell-only XML editing and process handling.

`pwsh` on Linux does not provide `Get-NetTCPConnection` or Windows certificate-store behavior. Therefore:

| Area | Status |
|---|---|
| Run scripts unchanged on Linux | **NOT VERIFIED / unsupported** |
| Reuse logic and port to bash + `jboss-cli.sh` | Required work, **MISSING** |
| CI build on Ubuntu | Exists for Maven only; no deployment |

A production Linux runbook must be created and tested separately. This plan does not claim the existing scripts work on Linux.

### 5.3 Production WildFly layout (proposed)

| Setting | Value |
|---|---|
| Java | Temurin 21 (WildFly 42 requirement) |
| Server config | `standalone.xml` (single node) |
| Public HTTP listener | `127.0.0.1:8081` |
| Public HTTPS listener | Disabled (Nginx terminates TLS); optional `127.0.0.1:8443` |
| Internal CORE/IAM | `127.0.0.1:8080` (`internal-server`); **HTTPS listener required in production** |
| Management | `127.0.0.1:9990`, reached via SSH tunnel or admin allowlist |
| Undertow hosts | `api-smartmuseum-host`, `smartmuseum-host`, `admin-smartmuseum-host` with **production** aliases |
| Deployment order | CORE → IAM → API → client → admin |
| Service URLs | `CORE_SERVICE_URL` / `IAM_SERVICE_URL` = `https://127.0.0.1:8080/core` and `https://127.0.0.1:8080/iam` — HTTPS is enforced in `prod` by `ApiRuntimeConfiguration`, and the API must trust the certificate |
| Persistence | WARs and configuration on a persistent disk; `standalone/deployments` backed up |

**Open work:** the Undertow alias CLI files currently hard-code `.test` names. Production requires either updated CLI files or a runtime CLI operation. This is a P2 change, not performed here.

### 5.4 Production deployment procedure (Linux, separate from DEV)

> This is a future runbook. Nothing below was executed.

**Phase 0 — Decisions (blocking):** provider, domain, MongoDB service, secret manager, whether MQTT 8883 is public.

**Phase 1 — Base host**
1. Ubuntu 22.04/24.04 LTS, 4 GB RAM / 2 vCPU baseline, 50 GB disk, static IP.
2. Create a non-root sudo user; SSH keys only; disable password authentication.
3. Enable host firewall (ufw/nftables) per Section 3.5; enable unattended upgrades and time sync.

**Phase 2 — Runtime installation**
1. Install Temurin Java 21, Maven (build host only), Nginx, certbot, `mongosh`/MongoDB tools, OpenSSL.
2. Install WildFly 42 to a path without spaces; create a dedicated service user.
3. Install Docker only if P1 services are co-located (P1 decision).

**Phase 3 — Secrets**
1. Create production secrets in the cloud secret manager (Section 7).
2. Configure boot-time injection into a root-readable `0600` environment file or tmpfs.
3. Verify no secret appears in `ps`, unit files, shell history, or logs.

**Phase 4 — WildFly configuration**
1. Create a production `standalone.xml` (or CLI script) with the Section 5.3 layout.
2. Set production Undertow aliases and `CORS_ALLOWED_ORIGINS`.
3. Start WildFly as a systemd service; confirm loopback-only listeners.

**Phase 5 — Build and transfer artifacts**
1. Build on CI or a build host, not on the production VM if avoidable.
2. Run middleware tests and PWA builds; record SHA-256 for every WAR.
3. Transfer artifacts over SSH/SCP; verify hashes before deployment.

**Phase 6 — Deploy WARs**
1. Back up existing deployments (if any) with hash verification.
2. Deploy CORE, IAM, API, client, admin in order.
3. Confirm each deployment status before proceeding.

**Phase 7 — Nginx and TLS**
1. Install the Section 4.2 configuration with production hostnames.
2. Obtain the certificate (`certbot`), run `nginx -t`, reload.
3. Confirm HTTP→HTTPS redirect and certificate chain from an external client.

**Phase 8 — Verification**
1. `GET https://<API_HOSTNAME>/api/health` → service and Mongo `UP`.
2. Login, JWT, role and zone authorization checks.
3. P1 ingest path (`POST /api/ingest/measurements`) using a production service token.
4. CORS from both PWA origins.
5. TLS grade and HSTS behavior.
6. Confirm 8080/8081/8443/9990/27017/1883/1880 are unreachable from the Internet.

**Phase 9 — Operations**
1. systemd units for WildFly, Nginx, Mosquitto, Node-RED, MongoDB (as applicable).
2. Log rotation and disk-usage alerts.
3. Backup schedule and a documented restore drill.

### 5.5 DEV deployment procedure (Windows, DEV only)

> **DEV only.** This procedure uses `initialize-dev-environment.ps1`, mkcert, `dev.env`, and `-Profile dev`. It must never be used as the production procedure.

1. Prerequisites: Windows, Java 21, Maven, Node.js, WildFly 42, mkcert, Docker (for the DEV MongoDB sandbox).
2. Initialize the DEV environment once (only if `middleware/config/dev.env` is absent):
   ```powershell
   .\deployment\initialize-dev-environment.ps1 -CreateBootstrapAdmin -WriteAcceptanceCredentials
   .\deployment\prepare-local-https.ps1
   ```
3. With WildFly stopped, configure DEV HTTPS and ports:
   ```powershell
   $wildflyHome = 'C:\path\to\wildfly-42.0.0.Final'
   .\deployment\configure-wildfly-https.ps1 -WildFlyHome $wildflyHome
   .\deployment\configure-wildfly-ports.ps1 -WildFlyHome $wildflyHome
   ```
4. Add the three `.test` names to the Windows hosts file manually (elevated editor); the project does not edit it.
5. Start WildFly and create the Undertow hosts:
   ```powershell
   .\deployment\start-wildfly.ps1 -Profile dev -WildFlyHome $wildflyHome
   .\deployment\configure-wildfly-hosts.ps1 -WildFlyHome $wildflyHome
   ```
6. Build all artifacts:
   ```powershell
   .\deployment\build-all.ps1
   ```
   Note: `build-all.ps1` hard-codes `VITE_API_BASE_URL=https://api.smartmuseum.test/api`, so its output is **DEV-only** and cannot be promoted to production.
7. Deploy. `deploy-all.ps1` is an **update** path: it requires existing deployments and a verified API backup whose hash matches the current API WAR. For a first-time install, deploy the applications individually with `deploy-middleware.ps1`, `deploy-client.ps1`, and `deploy-admin.ps1`; the middleware script still requires a `-VerifiedApiBackup` file and hash, even when no API WAR is currently deployed.

   Update path (existing deployment):
   ```powershell
   $deployments = Join-Path $wildflyHome 'standalone\deployments'
   $backupDir   = Join-Path $wildflyHome 'standalone\m2-backups'
   New-Item -ItemType Directory -Path $backupDir -Force | Out-Null
   $apiBackup = Join-Path $backupDir ("smart-museum-before-update-" + (Get-Date -Format 'yyyyMMdd-HHmmss') + '.war')
   Copy-Item -LiteralPath (Join-Path $deployments 'smart-museum.war') -Destination $apiBackup
   $apiHash = (Get-FileHash -LiteralPath $apiBackup -Algorithm SHA256).Hash
   .\deployment\deploy-all.ps1 -WildFlyHome $wildflyHome -VerifiedApiBackup $apiBackup -ExpectedApiBackupSha256 $apiHash -ReplaceExisting
   ```
8. Verify and run the DEV acceptance test:
   ```powershell
   .\deployment\check-deployments.ps1 -WildFlyHome $wildflyHome
   .\deployment\test-m2-runtime.ps1 -ConfirmSandboxWrites
   ```
   The acceptance test writes records to the isolated `museum_m2_sandbox` database only. It refuses a production database.

DEV-specific limitations to carry into production planning:

- `build-all.ps1` hard-codes the `.test` API URL and uses `npm.cmd`.
- `configure-wildfly-ports.ps1` binds WildFly to 80/443 and fails if Nginx already owns those ports.
- `initialize-dev-environment.ps1` generates local DEV secrets that must not be promoted.
- `test-m2-runtime.ps1` writes data and is not a production smoke test.
- `Import-MuseumEnvironment.ps1` requires `TLS_KEYSTORE_PATH` and `TLS_KEYSTORE_PASSWORD` even when TLS terminates at Nginx. The production runbook must remove or relax this requirement; do not supply a dummy keystore just to satisfy the loader.

---

## 6. MongoDB production architecture

### 6.1 Current DEV configuration (unchanged)

- Docker Compose `middleware/docker-compose.m2-sandbox.yml`.
- Container `museum-m2-sandbox-mongo`, port 27018.
- Database `museum_m2_sandbox`, **no authentication** (acceptable for isolated DEV only).
- Not reachable from the Internet.

### 6.2 Atlas versus self-hosted (decision OPEN)

| Criterion | MongoDB Atlas | Self-hosted on VM |
|---|---|---|
| Authentication | SCRAM users, RBAC, IP access list / private endpoint | Must enable SCRAM and RBAC manually |
| Network privacy | IP allowlist, VPC peering / PrivateLink (tier-dependent) | Loopback or private subnet only |
| Backups | Continuous/cloud snapshots (tier-dependent) | `mongodump` + offsite object storage, or filesystem snapshots |
| Restore testing | Atlas restore UI/API; must still be drilled | Manual restore; must be drilled |
| Monitoring | Built-in metrics and alerts | Must add exporter/Prometheus or equivalent |
| Secret handling | Connection URI in secret manager | Connection URI and keyfile in secret manager |
| Operations burden | Low | High (patching, disk, failover) |
| Cost | Free M0 for DEV; paid tiers for production | Included in VM cost but consumes RAM/disk |
| Latency | Depends on region; keep same region as VM | Lowest (loopback) |
| Data residency | Provider regions | Fully controlled |

**Decision status: OPEN.** No provider/service is selected by this document. Selection criteria: budget, data residency, expected data volume, backup/restore requirements, and whether the project accepts an external managed dependency.

### 6.3 Production requirements (either option)

1. **Authentication enabled**; no anonymous access. Separate application user with least privilege on the application database.
2. **Private access only**: loopback for self-hosted; IP allowlist or private endpoint for Atlas. Never `0.0.0.0/0`.
3. **TLS** for Atlas connections; for self-hosted, TLS on the wire if the database is not on loopback.
4. **Backups**: automated, encrypted, retained per an agreed policy (e.g. daily for 14–30 days), stored off the VM.
5. **Restore testing**: at least one documented restore drill before go-live; an untested backup is not a backup.
6. **Monitoring**: connection count, disk usage, replication lag (if applicable), slow queries, and backup success alerts.
7. **Connection secret**: `<MONGO_CONNECTION_URI>` injected from the secret manager; never committed or logged.
8. **Schema/data changes**: treated as data operations with their own backup and rollback, not as WAR rollback.

### 6.4 Connection string handling

```
mongodb+srv://<USER>:<INJECT_FROM_SECRET_MANAGER>@<CLUSTER_HOST>/<DATABASE>?retryWrites=true&w=majority
```

or, for loopback self-hosting:

```
mongodb://<USER>:<INJECT_FROM_SECRET_MANAGER>@127.0.0.1:27017/<DATABASE>?authSource=<AUTH_DB>
```

The URI is assembled at runtime by the service manager from secret-manager values. Do not embed credentials in unit files or repository files.

---

## 7. Secret management

### 7.1 Secret inventory (names only)

| Secret name | Consumer | Production handling |
|---|---|---|
| `INGEST_SERVICE_TOKEN` | Node-RED → API ingest | Secret manager; P1 coordination |
| `INTER_SERVICE_TOKEN` | API → CORE/IAM | Secret manager |
| `JWT_SIGNING_KEY_BASE64` | IAM token signing | Secret manager; rotation invalidates sessions |
| `BOOTSTRAP_ADMIN_PASSWORD` | IAM first-run admin | Secret manager; rotate after bootstrap |
| `TLS_KEYSTORE_PASSWORD` | WildFly, only if WildFly terminates TLS | Not needed in the Nginx-terminated baseline |
| `<MONGO_CONNECTION_URI>` | CORE persistence | Secret manager |
| MQTT credentials / client keys | Gateway, Node-RED | P1-owned; secret manager or protected files |
| Certificate private key | Nginx | Root-only file, not a secret-manager string |

No values are recorded in this document. The DEV environment file remains Git-ignored; its contents are intentionally not reproduced.

### 7.2 Injection patterns

| Platform | Recommended mechanism |
|---|---|
| systemd service | `EnvironmentFile=` pointing to a `0600` root-owned file materialized at boot from the secret manager, or an `ExecStartPre` fetch into tmpfs |
| Docker Compose | `env_file` referencing a protected file, or provider-specific secret mounts |
| CI/CD | OIDC/workload identity to fetch secrets at deploy time; never print them |
| Manual admin | Fetch into the current shell without `echo`, then unset |

Requirements:

1. No secret in Git, documentation, issue trackers, build logs, or screenshots.
2. No secret in `docker inspect`, `ps`, or unit files.
3. Least-privilege access: only the service that needs a secret can read it.
4. Rotation procedure documented; `JWT_SIGNING_KEY_BASE64` rotation forces re-login.
5. DEV and production secrets are completely separate.

### 7.3 Secret-manager options

| Provider | Service | Note |
|---|---|---|
| GCP | Secret Manager | Per-secret and per-access pricing; check current free tier |
| AWS | Secrets Manager | Per-secret pricing; check current free tier |
| Azure | Key Vault | Per-operation pricing; check current free tier |

Pricing changes; verify before committing. For a student project, a single provider secret store plus systemd injection is sufficient.

---

## 8. Messaging and P1 boundary

P2 does not modify Node-RED, Mosquitto, or `gateway-agent`.

| Item | Current | Production requirement | Owner |
|---|---|---|---|
| Mosquitto listener | `127.0.0.1:1883`, no TLS (DEV) | TLS 8883 with per-device credentials; config exists in `mosquitto/` | P1 |
| Node-RED | Port 1880, DEV Compose | Private listener; production `BACKEND_URL`; secret token injection | P1 |
| Ingest endpoint | `POST /api/ingest/measurements` with `X-Service-Token` | Unchanged contract | P2 |
| Thing registration | `POST /api/things` with `X-Service-Token` | Unchanged contract | P2/P1 |
| Broker exposure | None | TCP 8883 only if P1 requires remote gateways; default deny | P1 decision |

P2 integration requirements:

- Keep `POST /api/ingest/measurements` reachable from Node-RED over loopback.
- The API WAR is bound to `api-smartmuseum-host`, so a direct call to `http://127.0.0.1:8081` must send `Host: <API_HOSTNAME>`. Alternatively, Node-RED can call `https://<API_HOSTNAME>/api/ingest/measurements` through Nginx (with the hostname resolving to the VM). Document the chosen option; do not rely on the default Undertow host.
- Accept the production `INGEST_SERVICE_TOKEN` injected from the secret manager.
- Do not route `/api/ingest/*` through the public Nginx API block unless P1 explicitly requires Internet ingestion; prefer loopback.
- Do not change the MQTT topic schema or ACLs.

**Open decision:** whether TCP 8883 is publicly exposed, restricted to gateway IPs, or replaced by a VPN. This is a P1 decision with P2 firewall impact.

---

## 9. Deployment verification

| Check | Expected | Status |
|---|---|---|
| WildFly process | Running under systemd | Planned |
| Loopback listeners | 8081, 8080, 9990 only | Planned |
| Public listeners | 80, 443 only (plus optional 8883) | Planned |
| `GET /api/health` | Service and Mongo `UP` | Endpoint exists; production run pending |
| Login | JWT returned for valid admin | Endpoint exists; production run pending |
| CORS | Only production PWA origins allowed | Config change required |
| Service token ingest | Accepted on `/api/ingest/measurements` | Contract exists; production run pending |
| Zone filtering | CLIENT restricted to authorized zones | Covered by DEV acceptance test; production run pending |
| PWA assets | Correct MIME types, manifest, service worker | DEV verified; production run pending |
| TLS | Publicly trusted chain, no warnings | Pending certificate |
| Internal services | `/core`, `/iam` unreachable publicly | Requires Nginx negative test |
| Management | 9990 unreachable publicly | Requires external port scan |

Verification must be performed from outside the VM, not only on loopback.

---

## 10. Rollback and recovery

### 10.1 Application rollback (separate from database)

| Target | Procedure | Status |
|---|---|---|
| API WAR | `rollback-api.ps1 -WildFlyHome <path> -VerifiedApiBackup <war> -ExpectedApiBackupSha256 <hash> -ConfirmRollback` | Script exists; **drill not run** |
| CORE WAR | Restore previous verified WAR copy, redeploy, verify health | No dedicated script; **NOT VERIFIED** |
| IAM WAR | Restore previous verified WAR copy, redeploy, verify health | No dedicated script; **NOT VERIFIED** |
| Client PWA WAR | Restore previous verified WAR copy, redeploy | No dedicated script; **NOT VERIFIED** |
| Admin PWA WAR | Restore previous verified WAR copy, redeploy | No dedicated script; **NOT VERIFIED** |
| Nginx config | Restore previous `conf.d` file; `nginx -t`; reload | Standard operation; not drilled here |
| WildFly config | Restore hash-verified `standalone.xml` backup while stopped | Backup mechanism exists |

**Correction:** `rollback-api.ps1` restores **only** `smart-museum.war`. It does not restore all five WARs, and it requires a verified backup path and matching SHA-256. The previous draft implied a general rollback; that was inaccurate.

### 10.2 Database recovery (separate procedure)

Database changes are not reverted by WAR rollback. A database recovery procedure must define:

1. Backup source and retention (Atlas snapshot or `mongodump`/filesystem snapshot).
2. Recovery point objective and recovery time objective.
3. Restore steps into a staging database first.
4. Validation queries and application health checks after restore.
5. A documented restore drill, with date and result.

**Status: MISSING / NOT VERIFIED.** No production backup or restore procedure exists in the repository.

### 10.3 Full-stack rollback

**Status: NOT VERIFIED.** `deployment/README.md` states that an M2 rollback drill was not run. A full-stack rollback (five WARs + configuration + database) has no tested procedure and must not be claimed as available.

### 10.4 Rollback safety rules

1. Verify SHA-256 before restoring any artifact.
2. Never copy a WAR over a live deployment without a verified backup.
3. Record pre-change state: deployment list, configuration hashes, database backup ID.
4. Test rollback in DEV before production.
5. Keep the previous Nginx configuration and certificate until the new one is verified.

---

## 11. VM sizing (revised)

### 11.1 Why 1 GB is rejected

The earlier draft proposed 1 GB RAM. That is **insufficient and not recommended** for the complete stack:

- WildFly 42 (JVM heap + metaspace + Jakarta EE subsystems).
- MongoDB (even a light working set).
- Nginx, Node-RED, Mosquitto, and the OS.
- Build or maintenance activity on the same host.

Swap does not make this safe; it causes unpredictable latency and OOM kills.

### 11.2 Revised baseline

| Resource | Baseline (consolidated student VM) | Scale-up trigger |
|---|---|---|
| RAM | **4 GB** | Use **8 GB** if MongoDB, WildFly, Nginx, Node-RED and Mosquitto share the VM and load testing shows memory pressure |
| vCPU | **2** | 4 vCPU if sustained CPU > 70% or build/deploy contention appears |
| Disk | **50 GB** SSD | Grow with data + logs + backups; monitor at 70% |
| Swap | 2 GB (emergency only) | Not a substitute for RAM |
| Public IP | Static | Required for DNS and certificates |
| OS | Ubuntu 22.04/24.04 LTS | — |

Final sizing **requires workload measurement**. The numbers above are provisional, not benchmarked.

### 11.3 Cloud provider (provisional, decision OPEN)

| Provider | Candidate 4 GB / 2 vCPU shape | Free tier suitable? | Notes |
|---|---|---|---|
| GCP | `e2-medium` | No (e2-micro is 1 GB) | Good CLI/Cloud Shell; check current pricing |
| AWS | `t3.small` / `t3.medium` | No (t2/t3.micro is 1 GB) | Broad ecosystem; watch EBS and egress costs |
| Azure | `B2s` / `B2ms` | No (B1s is 1 GB) | Student credits may apply; check eligibility |

**Provider decision: OPEN.** A free-tier 1 GB instance is not adequate for the consolidated stack. Budget for a small paid instance, or split services across hosts after measurement.

---

## 12. Cost considerations (approximate, verify current pricing)

| Item | DEV / low-traffic estimate | Notes |
|---|---|---|
| 4 GB / 2 vCPU VM | ~$25–40 / month | Provider- and region-dependent |
| 50 GB SSD | ~$2–5 / month | Check provider disk pricing |
| Static public IP | $0–4 / month | Some providers charge for unattached IPs |
| MongoDB Atlas M0 | $0 | DEV / very light use; limits apply |
| MongoDB Atlas paid tier | ~$15–60 / month | If production SLA/backups required |
| Let's Encrypt | $0 | Automation still costs engineering time |
| Secret manager | ~$0–2 / month | Low secret count |
| **Total (DEV/low traffic)** | **~$30–50 / month** | Excludes domain registration |
| **Total (8 GB production baseline)** | **~$60–100 / month** | Depends on MongoDB choice |

Cost controls: stop the VM when idle (persistent disk remains), keep MongoDB on the free tier until data volume requires otherwise, use one small VM before scaling, and set billing alerts.

---

## 13. Prerequisites checklist

### 13.1 Decisions (blocking)

- [ ] Cloud provider selected.
- [ ] Registered domain selected (`<PUBLIC_DOMAIN>`).
- [ ] MongoDB service selected (Atlas vs self-hosted).
- [ ] Secret manager selected.
- [ ] P1 decision on public MQTT 8883.
- [ ] Budget approved for a ≥4 GB VM.

### 13.2 Infrastructure

- [ ] VM with 4 GB RAM / 2 vCPU / 50 GB disk / static IP.
- [ ] Ubuntu 22.04 or 24.04 LTS.
- [ ] SSH key access; password authentication disabled.
- [ ] Security group and host firewall per Section 3.5.
- [ ] DNS records created at go-live (not part of this task).
- [ ] Outbound access for updates, ACME, and MongoDB.

### 13.3 Software

- [ ] Temurin Java 21.
- [ ] WildFly 42.
- [ ] Nginx + certbot.
- [ ] MongoDB tools (`mongosh`, `mongodump`/`mongorestore`).
- [ ] Git, Maven 3.9+, Node.js 20.19+/22.12+, npm.
- [ ] OpenSSL.
- [ ] PowerShell 7 **only if** retaining the existing scripts; otherwise a Linux-native runbook.

### 13.4 Repository and build

- [ ] Branch `main`, commit `e2714b2`; source changes reviewed.
- [ ] `middleware/config/prod.env` created from `prod.env.example` (currently **missing**).
- [ ] All five WARs build successfully; SHA-256 recorded.
- [ ] CI passes (`middleware-ci.yml`).
- [ ] No secrets committed; `.env` and `middleware/config/*.env` remain ignored.

### 13.5 P1/P3 coordination

- [ ] P1: Node-RED/Mosquitto/gateway unchanged by P2; production broker TLS and 8883 exposure decided.
- [ ] P3: PWA build-time API URL points to `<API_HOSTNAME>`; CORS origins updated; no PWA code change by P2.
- [ ] Contract unchanged: `POST /api/ingest/measurements`, `POST /api/things`, `POST /api/auth/login`, zone-filtered CLIENT access.

---

## 14. Capability matrix

Status values: **READY**, **PARTIAL**, **MISSING**, **NOT_VERIFIED**.

| Capability | Status | Evidence / gap |
|---|---|---|
| DEV Windows deployment pipeline | READY | Scripts and `deployment/README.md` exist |
| DEV HTTPS (mkcert) | READY | `prepare-local-https.ps1`, `configure-wildfly-https.ps1` |
| DEV MongoDB sandbox | READY (DEV) | Compose file; not re-verified in this environment |
| Production env file (`prod.env`) | MISSING | Only `prod.env.example` exists |
| Linux-native production runbook | MISSING | Scripts are Windows-specific |
| WildFly production port layout | MISSING | DEV layout binds 80/443; conflicts with Nginx |
| Production Undertow aliases | MISSING | CLI files hard-code `.test` names |
| Nginx production configuration | MISSING | Not in repository |
| Publicly trusted TLS | MISSING | Only DEV certificates exist |
| Public DNS | MISSING | `.test` names are local only |
| Reproducible WAR builds | PARTIAL | `build-all.ps1` is Windows-oriented and hard-codes the DEV API URL; CI builds middleware only |
| WildFly deployment | PARTIAL | DEV flow exists; production flow unproven |
| Health endpoints | READY | `/api/health`, `/core/health`, `/iam/health` |
| Automated monitoring/alerting | MISSING | No configuration in repository |
| Deployment verification | PARTIAL | `test-m2-runtime.ps1` is DEV-only and writes data |
| API-only rollback | PARTIAL | Script exists; drill not run |
| CORE/IAM/PWA rollback | NOT_VERIFIED | No dedicated scripts; no drill |
| Full-stack rollback | NOT_VERIFIED | README states no drill was run |
| Database backup/restore | MISSING | No procedure |
| Secret-manager integration | MISSING | Env files only |
| MongoDB production | OPEN / MISSING | Decision not made |
| Mosquitto production TLS | PARTIAL | Config exists; not deployed/tested |
| Node-RED production | PARTIAL | P1-owned; production settings pending |
| CI/CD | PARTIAL | CI build only; no deployment job |
| OS hardening/firewall | MISSING | No runbook |
| Cost/quota validation | NOT_VERIFIED | Estimates only |

---

## 15. Audit Corrections and Open Decisions

### 15.1 Corrections applied in this revision

| # | Previous statement | Correction |
|---|---|---|
| 1 | Credential values, tokens, keystore passwords, and a certificate thumbprint were printed | All values removed. Only variable names and `<INJECT_FROM_SECRET_MANAGER>` placeholders remain. No secret material is reproduced. |
| 2 | `smartmuseum.test` was treated as a deployable public domain | Classified as **DEV-only**. A registered domain is mandatory for public deployment. |
| 3 | Nginx and WildFly were both shown on 80/443 | Nginx is the sole public HTTP/HTTPS listener; WildFly moves to `127.0.0.1:8081`; internal CORE/IAM stays on `127.0.0.1:8080`. |
| 4 | 1 GB RAM was called sufficient | Rejected. Baseline is **4 GB / 2 vCPU**; **8 GB** if the full stack is co-located and measurement shows the need. |
| 5 | DEV scripts were presented as cloud/production steps | DEV and production procedures are now separate. DEV scripts are marked Windows-only and DEV-only where applicable. |
| 6 | MongoDB was effectively decided (Atlas M0) | Atlas vs self-hosted is an **OPEN decision** with explicit criteria. |
| 7 | Production could reuse DEV certificates | Production requires publicly trusted certificates for the real domain; DEV keystores are forbidden. |
| 8 | `rollback-api.ps1` was implied to restore the whole stack | It restores **only** the API WAR and requires explicit parameters. Full-stack rollback is **NOT VERIFIED**. |
| 9 | Database rollback was mixed with WAR rollback | Database recovery is a separate procedure with its own backups, retention, and restore drill. |
| 10 | The stack was described as three WARs in one place and five in another | Consistently **five WARs**: API, IAM, CORE, client, admin. |
| 11 | `deploy-all.ps1` was shown without parameters | It requires `-WildFlyHome`, `-VerifiedApiBackup`, `-ExpectedApiBackupSha256`, and `-ReplaceExisting`. |
| 12 | CORE/IAM were described as bound to `127.0.0.1:8080/8090` | Both are on the single `internal-server` at `127.0.0.1:8080`. |

### 15.2 Corrected production architecture (summary)

```
Internet
  |-- TCP 80  --> Nginx --> 301 HTTPS / ACME
  |-- TCP 443 --> Nginx --> 127.0.0.1:8081 (WildFly, Host preserved)
  |                          |-- api-smartmuseum-host    -> /api
  |                          |-- smartmuseum-host        -> client PWA
  |                          |-- admin-smartmuseum-host  -> admin PWA
  |                          `-- internal-server 127.0.0.1:8080 -> /core, /iam
  |-- TCP 8883 (optional, P1) --> Mosquitto
  `-- all other ports denied

MongoDB: loopback 27017 or private Atlas endpoint (never public)
Management: 127.0.0.1:9990 via SSH tunnel only
```

### 15.3 Revised VM baseline

| Resource | Value |
|---|---|
| RAM | 4 GB provisional; 8 GB if all services share the VM and measurement requires it |
| vCPU | 2 |
| Disk | 50 GB SSD |
| OS | Ubuntu 22.04/24.04 LTS |
| IP | Static public IP |
| Sizing basis | **Requires workload measurement**; not benchmarked |

### 15.4 Public-domain prerequisite

- `smartmuseum.test` and its subdomains are **DEV-only** (reserved `.test` TLD).
- Public deployment requires a registered domain.
- Future DNS records are documented in Section 3.2; none were created.
- Certificates must be publicly trusted for the real domain.

### 15.5 DEV versus production separation

| Concern | DEV | Production |
|---|---|---|
| Hostnames | `*.smartmuseum.test` | `<PUBLIC_DOMAIN>` subdomains |
| TLS | mkcert | Publicly trusted CA |
| WildFly profile | `dev` | `prod` (env file missing) |
| Scripts | Existing PowerShell | Linux-native runbook required |
| Database | `museum_m2_sandbox`, no auth | Authenticated, private, backed up |
| Secrets | Local env file | Secret manager injection |
| Public exposure | None | 80/443 only |

### 15.6 Script portability status

| Category | Status |
|---|---|
| Windows DEV scripts | Usable on Windows only |
| Linux compatibility | **NOT VERIFIED**; `Get-NetTCPConnection`, `.bat`, Windows paths |
| Production runbook | **MISSING** |
| CI | Maven build only; no CD |

### 15.7 MongoDB decision status

**OPEN.** Atlas and self-hosted MongoDB remain candidates. Decision inputs: budget, data residency, backup/restore requirements, monitoring capability, and acceptable operational burden. No connection string or credential is recorded here.

### 15.8 Remaining deployment blockers

1. No registered production domain and no public DNS records.
2. No production Nginx configuration in the repository.
3. No publicly trusted certificate.
4. WildFly DEV layout binds 80/443, conflicting with Nginx.
5. Production Undertow aliases still reference `.test`.
6. `middleware/config/prod.env` does not exist.
7. Deployment scripts are Windows-specific and unproven on Linux.
8. MongoDB production service and topology are undecided.
9. No secret-manager integration.
10. No production backup/restore procedure or drill.
11. No full-stack rollback drill; API-only rollback untested.
12. No monitoring/alerting or log aggregation.
13. No CD pipeline; CI only builds middleware.
14. No VM sizing measurement.
15. P1 decision on public MQTT 8883 is pending.
16. No OS hardening/firewall runbook.
17. PWA build hard-codes the DEV API URL; a production build parameter is missing.
18. No clean-install deployment path: the existing scripts assume an existing API WAR and backup.

---

## Appendix A — Key files inspected

| File | Relevance |
|---|---|
| `deployment/README.md` | DEV deployment, host mapping, rollback caveat |
| `deployment/configure-wildfly-ports.ps1` | DEV 80/443 + internal 8080 layout |
| `deployment/wildfly-standard-ports.cli` | Public 80/443 bindings and redirect filter |
| `deployment/wildfly-internal-server.cli` | Internal CORE/IAM server on 127.0.0.1:8080 |
| `deployment/wildfly-pwa-hosts.cli` | Client/Admin `.test` aliases |
| `deployment/wildfly-m2-api-host.cli` | API `.test` alias |
| `deployment/configure-wildfly-hosts.ps1` | Applies host CLI files |
| `deployment/configure-wildfly-https.ps1` | DEV PKCS#12 HTTPS configuration |
| `deployment/start-wildfly.ps1` | Profile-based startup; Windows port checks |
| `deployment/deploy-all.ps1` | Five-WAR deployment with backup/hash guards |
| `deployment/rollback-api.ps1` | API-only rollback with hash verification |
| `deployment/Import-MuseumEnvironment.ps1` | Profile env loading |
| `middleware/config/dev.env.example` | DEV variable names (no values reproduced) |
| `middleware/config/prod.env.example` | Production variable template (no `prod.env`) |
| `docker-compose.yml` | DEV Mosquitto + Node-RED |
| `middleware/docker-compose.m2-sandbox.yml` | DEV MongoDB sandbox |
| `mosquitto/` | P1 production broker configuration |
| `contracts/openapi.yaml` | API contract |
| `contracts/INTEGRATION-CONTRACT.md` | P1/P3 integration boundaries |
| `.github/workflows/middleware-ci.yml` | CI build only |

## Appendix B — Security summary

- Two authentication paths: JWT bearer for users, `X-Service-Token` for service-to-service ingest.
- Internal service calls use `X-Internal-Service-Token` over loopback.
- CORE and IAM are not reachable through the public listener.
- Management, database, broker, and Node-RED are private.
- Nginx is the only public HTTP/HTTPS listener.
- Production secrets are injected at runtime and never stored in the repository.
- Public TLS uses a publicly trusted certificate; DEV certificates are not reused.
- Firewall default-deny with an explicit allowlist.
- No secret values appear in this document.

## Appendix C — Document maintenance

- Re-verify provider pricing and free-tier terms before purchase.
- Update this document after each decision (provider, domain, MongoDB, secret manager, P1 8883).
- Convert the production runbook into tested scripts before claiming readiness.
- Record rollback and restore drill dates and outcomes.
- Keep DEV and production procedures separate; never copy DEV credentials into production.
