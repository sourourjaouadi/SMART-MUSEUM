# Smart Museum — M1 Deployment Architecture, Technical Decisions & Blocker Resolution Plan

**Project:** Smart Museum IoT / MBK  
**Repository:** `C:\Users\souro\Desktop\MBK project` (git remote: `https://github.com/sourourjaouadi/SMART-MUSEUM.git`)  
**Branch:** `main` (verified; not switched) | **HEAD:** `a5e02c352798ae27e100901abb7e9116ef8c9001`  
**Target cloud:** AWS EC2 | **Target OS:** Ubuntu Server 24.04 LTS | **Domain:** `smartmuseum-iot.me` (already secured; Namecheap)  
**Milestone:** M1 — design and audit only. No deployment, no AWS provisioning, no source/config/script/workflow modification.  
**Report:** `docs/deployment/M1_DEPLOYMENT_ARCHITECTURE_AND_RESOLUTION_PLAN.md` (the only new/updated file)

---

## 1. Executive summary

M1 completes the deployment architecture and technical decision phase. The repository contains a coherent, locally buildable stack (five WildFly WARs on Java 21/Jakarta EE 11, MongoDB 7 via JNoSQL/Jakarta Data, two React+Vite PWAs, P1 Mosquitto/Node-RED production configuration) plus a substantial body of Linux production deployment tooling under `deployment/production/`.

M0 classified most deployment prerequisites as blocked. M1 revalidates those findings against the current repository (HEAD `a5e02c3`) and refines them:

- **The internal-HTTPS blocker is narrower than M0 stated.** The production WildFly CLI template already configures an HTTPS listener on `127.0.0.1:8443` (`deployment/production/wildfly-production.cli.template:13-20`), and `create-secrets.sh` already sets `CORE_SERVICE_URL=https://localhost:8443/core` / `IAM_SERVICE_URL=https://localhost:8443/iam` (lines 59-60) and generates the internal keystore/truststore. The remaining gap is **client-side**: `InternalServiceClient.java:128` builds a plain JAX-RS client with no SSL/truststore configuration, so the API cannot actually call CORE/IAM over HTTPS at runtime. Resolution requires configuring the client to trust the internal certificate (source change, scheduled for M3).
- **MongoDB authentication is partially wired.** `create-secrets.sh` already emits `JNOSQL_MONGODB_USER/PASSWORD/AUTHENTICATION_*` into `prod.env` (lines 55-58), but `microprofile-config.properties` for CORE and IAM map only `jnosql.mongodb.host` and `jnosql.document.database` (`middleware/core/src/main/resources/META-INF/microprofile-config.properties:1-4`; `middleware/iam/...:1-4`). The JNoSQL auth keys are not bound. Resolution: map the auth properties to the same env vars (configuration change, scheduled for M3).
- **CI/CD artifact naming is broken.** `ci.yml` uploads WARs as `smart-museum-middleware-wars-*`, `smart-museum-client-war-*`, `smart-museum-admin-war-*`; `deploy.yml` downloads `smart-museum-ci-${ci_run_id}` — a name no job produces. The deploy workflow is also simulation-only (touches `.deployed` markers) unless `WILDFLY_SSH_HOST` is set. Resolution: reconcile artifact names and add a real SSH deploy step (scheduled for M6).

**No AWS resources were provisioned, no DNS/certificate changed, no source or script modified.** All conclusions below are grounded in repository evidence (file:line citations) or explicitly labeled as engineering judgment / unresolved.

---

## 2. M0 findings validation

M0's baseline was re-inspected against HEAD `a5e02c3`. Corrections and confirmations:

| M0 finding | M1 revalidation | Status |
|------------|-----------------|--------|
| internal-server has plain HTTP only; no HTTPS listener | **Partially outdated.** `deployment/production/wildfly-production.cli.template:16-20` already adds `internal-https` on `127.0.0.1:8443` using `museumInternalKS`/`museumInternalSSC`. `create-secrets.sh:33-42` generates the keystore/cert/truststore. | CONFIRMED GAP SHIFTED: server-side HTTPS exists; client-side trust missing |
| `CORE_SERVICE_URL`/`IAM_SERVICE_URL` must be HTTPS in prod | **Confirmed.** `ApiRuntimeConfiguration.java:40` enforces HTTPS in prod; `create-secrets.sh:59-60` already sets HTTPS URLs. | CONFIRMED |
| MongoDB auth not wired | **Confirmed.** `microprofile-config.properties` maps host/db only; `create-secrets.sh:55-58` emits auth env vars but they are unbound. | CONFIRMED |
| `ci.yml` / `deploy.yml` artifact name mismatch | **Confirmed.** `ci.yml` uploads `smart-museum-middleware-wars-*` / `smart-museum-client-war-*` / `smart-museum-admin-war-*`; `deploy.yml:98` downloads `smart-museum-ci-${ci_run_id}`. | CONFIRMED |
| `deploy.yml` is simulation-only | **Confirmed.** `deploy.yml:303-317` touches `.deployed` markers unless `WILDFLY_SSH_HOST` secret set. | CONFIRMED |
| `.env` contains real `INGEST_SERVICE_TOKEN` | **Confirmed** (untracked, gitignored; not reproduced). Must be rotated. | CONFIRMED |
| WildFly version ambiguity (41 vs 42) | **Confirmed.** `setup-server.sh:7` pins `42.0.0.Final`; docs reference 41/42; assessment machine had 41.0.1.Final. | CONFIRMED |

**New M1-specific finding:** `InternalServiceClient.client()` (`middleware/api/src/main/java/tn/supcom/museum/api/service/InternalServiceClient.java:128`) uses `ClientBuilder.newBuilder()` with no `SSLContext`/`KeyStore`/`TrustStore`, so even after the server-side HTTPS listener is enabled, the API's calls to `https://localhost:8443/core|iam` will fail the TLS handshake. This is the precise defect to resolve.

---

## 3. Repository baseline

| Item | Finding | Evidence |
|------|---------|----------|
| Branch | `main` | `git branch --show-current` |
| HEAD commit | `a5e02c352798ae27e100901abb7e9116ef8c9001` | `git log -1 --format` |
| Remote | `https://github.com/sourourjaouadi/SMART-MUSEUM.git` (fetch+push) | `git remote -v` |
| Remote live verification | Not performed (`git ls-remote` returned no usable output); local tracking metadata only | M0 limitation, still valid |
| Working tree | No modified tracked files; 20+ untracked files preserved | `git status --short` |
| Tracked files | 345 | `git ls-files \| count` |
| Buildable WARs present locally | 5 (`smart-museum.war`, `smart-museum-core.war`, `smart-museum-iam.war`, `smart-museum-client.war`, `smart-museum-admin.war`) | `target/` dirs (untracked, gitignored) |
| Java version | 21 (`maven.compiler.release=21`) | `middleware/pom.xml:21` |
| Jakarta EE | 11.0.0 | `middleware/pom.xml:25` |
| WildFly | 42.0.0.Final pinned in `setup-server.sh:7`; 41/42 referenced elsewhere | `setup-server.sh:7` |
| MongoDB | 7 (`mongo:7` image) | `middleware/docker-compose.m2-sandbox.yml:5` |
| JNoSQL | 1.1.20 | `middleware/pom.xml:24` |

---

## 4. Final target architecture

**Decision:** Single Ubuntu 24.04 LTS EC2 instance. Nginx terminates public TLS on 443 (and HTTP 80 for redirect/ACME) and proxies to WildFly on loopback. WildFly hosts all five WARs (API `/api`, Client `/`, Admin `/` on `default-server`; CORE `/core` and IAM `/iam` on `internal-server`). MongoDB 7 runs loopback-only via Docker with SCRAM authentication and a dedicated persistent EBS volume. Mosquitto + Node-RED are conditional (only if P1 confirms public MQTT 8883); otherwise deferred. No load balancer, no managed database, no Route53, no extra AWS services.

**Hosts:**
- `client.smartmuseum-iot.me` → Client PWA WAR (`/`)
- `admin.smartmuseum-iot.me` → Admin PWA WAR (`/`)
- `api.smartmuseum-iot.me` → API WAR (`/api`)
- Apex `smartmuseum-iot.me` → HTTP 444/reject (no application); not used for hosting.

**Communication boundaries:** Public clients → Nginx (TLS) → WildFly public listeners (loopback 8180). API → CORE/IAM via HTTPS loopback 8443 (internal-server). CORE/IAM → MongoDB loopback 27017 (SCRAM auth). Node-RED → API `POST /api/ingest/measurements` + `POST /api/things` (internal service token). Management (9990) loopback-only, SSH-tunnel access only.

### 4.1 Mermaid architecture diagram

```mermaid
flowchart TB
    subgraph Internet["Internet / Professor"]
        PB[(Professor browser)]:::ext
        CB[(Client browser: client.smartmuseum-iot.me)]:::ext
        AB[(Admin browser: admin.smartmuseum-iot.me)]:::ext
        APIGW[(api.smartmuseum-iot.me)]:::ext
    end

    subgraph DNS["Namecheap BasicDNS<br/>A records → EC2 public IP"]:::dns

    subgraph EC2["Single AWS Linux EC2 (Ubuntu 24.04 LTS)<br/>Security Group: 22 restricted, 80/443 open, 8883 conditional"]:::vm
        subgraph Edge["External network (DMZ)"]:::edge
            NGINX[Nginx<br/>TLS termination 443<br/>HTTP 80 redirect + ACME<br/>host-based server blocks<br/>preserves Host header]:::infra
        end

        subgraph App["WildFly 42 / Java 21 (loopback only)"]:::app
            API[API WAR<br/>context /api<br/>default-server 127.0.0.1:8180]:::svc
            CORE[CORE WAR<br/>context /core<br/>internal-server 127.0.0.1:8443 HTTPS]:::svc
            IAM[IAM WAR<br/>context /iam<br/>internal-server 127.0.0.1:8443 HTTPS]:::svc
            CLIENT[Client PWA WAR<br/>context /<br/>default-server 127.0.0.1:8180]:::svc
            ADMIN[Admin PWA WAR<br/>context /<br/>default-server 127.0.0.1:8180]:::svc
            MGMT[WildFly management<br/>127.0.0.1:9990<br/>loopback, SSH tunnel only]:::svc
        end

        subgraph Data["Data (loopback only)"]:::data
            MON[("MongoDB 7<br/>127.0.0.1:27017<br/>SCRAM auth<br/>dedicated EBS volume + snapshots")]:::db
        end

        subgraph IoT["P1 IoT (conditional on public 8883)"]:::iot
            MOSQ[(Mosquitto<br/>8883 MQTT/TLS<br/>per-device accounts + ACL)]:::iot
            NR[Node-RED<br/>editor 127.0.0.1:1880<br/>SSH tunnel only]:::iot
        end
    end

    subgraph CI["GitHub Actions (manual workflow_dispatch)"]:::ci
        CIB[Build + test all 5 WARs<br/>SHA-256 + release manifest<br/>upload artifact]:::ci
    end

    PB -->|HTTPS| DNS
    CB -->|HTTPS| DNS
    AB -->|HTTPS| DNS
    APIGW -->|HTTPS| DNS
    DNS -.->|A record| NGINX
    NGINX -->|proxy_pass, Host preserved| API
    NGINX -->|proxy_pass, Host preserved| CLIENT
    NGINX -->|proxy_pass, Host preserved| ADMIN
    API -->|HTTPS + X-Internal-Service-Token| CORE
    API -->|HTTPS + X-Internal-Service-Token| IAM
    CORE -.->|JNoSQL + SCRAM| MON
    IAM -.->|JNoSQL + SCRAM| MON
    CIB -->|SCP + SSH deploy| NGINX
    CIB -->|SSH deploy-wars.sh| API
    NR -->|HTTP POST /api/ingest + X-Service-Token| API
    MOSQ -->|1883 internal Docker| NR
    classDef ext fill:#e1f5e1,stroke:#2e7d32;
    classDef dns fill:#fff9c4,stroke:#fbc02d;
    classDef vm fill:#eceff1,stroke:#455a64;
    classDef edge fill:#e3f2fd,stroke:#1565c0;
    classDef infra fill:#e3f2fd,stroke:#1565c0;
    classDef app fill:#fff3e0,stroke:#ef6c00;
    classDef svc fill:#fff3e0,stroke:#ef6c00;
    classDef data fill:#f3e5f5,stroke:#7b1fa2;
    classDef db fill:#f3e5f5,stroke:#7b1fa2;
    classDef iot fill:#ffe0e0,stroke:#c62828;
    classDef ci fill:#e8f5e9,stroke:#2e7d32;
```

### 4.2 Component placement

| Component | Location | Rationale |
|-----------|----------|-----------|
| Nginx | EC2, public 80/443 | Sole TLS terminator; preserves `Host` for Undertow virtual hosting |
| WildFly + 5 WARs | EC2, loopback 8180 (public) + 8443 (internal) + 9990 (mgmt) | Verified WAR-on-WildFly runtime; never exposed publicly |
| MongoDB 7 | EC2, loopback 27017, Docker, dedicated EBS volume | Simplest single-VM path; SCRAM auth; persistent EBS + snapshots |
| Mosquitto + Node-RED | EC2, conditional | Only if P1 confirms public 8883; editor loopback-only via SSH tunnel |
| gateway-agent | Off-server (Raspberry Pi / simulator) | Edge hardware; not part of single-server demo |
| Secret storage | EC2 `/etc/smart-museum/prod.env` (root-only, 0600) as interim | No secret manager assumed; AWS Secrets Manager deferred |
| CI/CD | GitHub Actions (manual `workflow_dispatch`) + SSH to EC2 | Reuses existing `ci.yml`/`deploy.yml` structure with fixes |

---

## 5. Internal HTTPS resolution (blocker B2)

### 5.1 Exact cause

`ApiRuntimeConfiguration.validate()` (`middleware/api/src/main/java/tn/supcom/museum/api/config/ApiRuntimeConfiguration.java:40`) requires `CORE_SERVICE_URL` and `IAM_SERVICE_URL` to be HTTPS in prod. `create-secrets.sh:59-60` already sets them to `https://localhost:8443/core` and `https://localhost:8443/iam`, and `wildfly-production.cli.template:16-20` already configures WildFly `internal-server` HTTPS on `127.0.0.1:8443` with `museumInternalKS`/`museumInternalSSC`.

The defect is in the client: `InternalServiceClient.client()` (`middleware/api/src/main/java/tn/supcom/museum/api/service/InternalServiceClient.java:128`) builds `ClientBuilder.newBuilder()` with **no `SSLContext`, `KeyStore`, or `TrustStore`**. At runtime, when `CORE_SERVICE_URL`/`IAM_SERVICE_URL` are `https://localhost:8443/...`, the JAX-RS client performs a TLS handshake against the self-signed internal certificate and fails because it has no trust material. `ApiRuntimeConfiguration` only validates the URL scheme — it does not verify the client can actually connect.

`deploy-wars.sh:38` confirms the intended trust material exists: `internal()` curls `https://localhost:8443` with `--cacert "$CONF/tls/internal.crt"`. The Java client lacks the equivalent.

### 5.2 Options evaluated

| Option | Description | Verdict |
|--------|-------------|---------|
| **A — Configure InternalServiceClient SSLContext** | Load `$CONF/tls/internal.p12` (or `internal.crt`) into a `TrustStore`, build an `SSLContext`, register it on the JAX-RS `ClientBuilder`. URLs stay `https://localhost:8443/...`. | **RECOMMENDED** — smallest change, keeps server-side config intact, no extra process. |
| B — Loopback TLS reverse proxy | Nginx/stunnel on 127.0.0.1:8443 terminates TLS, forwards to plain HTTP 8080. Client still must trust the proxy cert. Adds a moving part. | Not recommended — extra process, same trust problem shifted |
| C — Disable hostname verification / trust all | Insecure; violates prod security posture. | Rejected |

### 5.3 Recommended solution (Option A)

- **Selected architecture:** WildFly `internal-server` HTTPS listener on `127.0.0.1:8443` (already templated). API calls CORE/IAM via `https://localhost:8443/core|iam` (already in `create-secrets.sh:59-60`). `InternalServiceClient` configures an `SSLContext` trusting `$CONF/tls/internal.crt` (exported by `create-secrets.sh:36-37`) or the PKCS#12 keystore (`TLS_KEYSTORE_PATH`/`TLS_KEYSTORE_PASSWORD`).
- **Listener/port mapping:** `default-server` public HTTP `127.0.0.1:8180` (Nginx backend); `internal-server` HTTPS `127.0.0.1:8443` (CORE/IAM); management `127.0.0.1:9990`.
- **Service communication path:** API → `https://localhost:8443/core/internal/core/*` and `https://localhost:8443/iam/internal/iam/*`, with `X-Internal-Service-Token` header (already implemented in `InternalServiceClient:83,91,103`).
- **Certificate/trust strategy:** Self-signed internal cert (CN=localhost, SAN dns:localhost/ip:127.0.0.1) generated by `create-secrets.sh:33-35` into `$CONF/tls/internal.p12`; public cert exported to `$CONF/tls/internal.crt`. Client truststore loaded from `internal.crt`. Validity 825 days; regenerate via `create-secrets.sh` (not overwritten if `prod.env` exists).
- **Required configuration changes:** `InternalServiceClient.java` — build `SSLContext` from `internal.crt`/keystore and pass to `ClientBuilder.newBuilder().sslContext(...)`. Read keystore path/password from `TLS_KEYSTORE_PATH`/`TLS_KEYSTORE_PASSWORD` env (already set by `create-secrets.sh:69-70`).
- **Existing files that would need changes:** `middleware/api/src/main/java/tn/supcom/museum/api/service/InternalServiceClient.java` (source — scheduled for M3, not modified now).
- **Risks:** Cert rotation requires redeploying WildFly; hostname is `localhost` (matches SAN); if `TLS_KEYSTORE_*` are missing, client cannot connect — validated by `ApiRuntimeConfiguration`/`RuntimeConfiguration` requiring them only when used.
- **Validation commands & acceptance criteria (future implementation):** 
  - `curl -fsS --cacert /etc/smart-museum/tls/internal.crt https://localhost:8443/core/health` returns `{"mongo":"UP",...}`.
  - WildFly starts with `SMART_MUSEUM_ENV=prod` and `CORE_SERVICE_URL=https://localhost:8443/core` without throwing at `ApiRuntimeConfiguration.onStart`.
  - API → CORE/IAM calls succeed (no `SSLHandshakeException`) — observable via `/api/health` and device/zone endpoints.

---

## 6. MongoDB authentication resolution (blocker B5)

### 6.1 Current state

`microprofile-config.properties` for CORE (`middleware/core/src/main/resources/META-INF/microprofile-config.properties:1-4`) and IAM (`middleware/iam/src/main/resources/META-INF/microprofile-config.properties:1-4`) map only:
- `jnosql.document.database=${JNOSQL_DOCUMENT_DATABASE}`
- `jnosql.mongodb.host=${JNOSQL_MONGODB_HOST}`

No `jnosql.mongodb.user`, `jnosql.mongodb.password`, `jnosql.mongodb.authentication.source`, or `jnosql.mongodb.authentication.mechanism` bindings. JNoSQL 1.1.20 (`middleware/pom.xml:24`) supports these keys (verified in M0 via local jar inspection). `create-secrets.sh:55-58` already emits all four auth env vars into `prod.env` (`JNOSQL_MONGODB_USER=smartmuseum`, `JNOSQL_MONGODB_PASSWORD`, `JNOSQL_MONGODB_AUTHENTICATION_SOURCE=smart_museum_prod`, `JNOSQL_MONGODB_AUTHENTICATION_MECHANISM=SCRAM-SHA-256`), but they are unbound — so CORE/IAM connect without auth and would fail against an authenticated MongoDB.

`mongo/docker-compose.yml` (`deployment/production/mongo/docker-compose.yml:4-15`) runs `mongo:7` with `MONGO_INITDB_ROOT_USERNAME=root`, `MONGO_INITDB_ROOT_PASSWORD`, `MONGO_APP_USER=smartmuseum`, `MONGO_APP_PASSWORD`, `MONGO_APP_DATABASE=smart_museum_prod`, and `create-app-user.js` (`deployment/production/mongo/create-app-user.js:1-7`) creates the `smartmuseum` user with `readWrite` on `smart_museum_prod`. The server-side auth arrangement is complete; only the client binding is missing.

### 6.2 Recommended solution

- **Configuration approach:** Add four property bindings to both `microprofile-config.properties` files, referencing the env vars `create-secrets.sh` already produces:
  - `jnosql.mongodb.user=${JNOSQL_MONGODB_USER}`
  - `jnosql.mongodb.password=${JNOSQL_MONGODB_PASSWORD}`
  - `jnosql.mongodb.authentication.source=${JNOSQL_MONGODB_AUTHENTICATION_SOURCE}`
  - `jnosql.mongodb.authentication.mechanism=${JNOSQL_MONGODB_AUTHENTICATION_MECHANISM}`
- **Database/user arrangement:** Single database `smart_museum_prod` shared by CORE (`devices`,`zones`,`measurements`,`things`) and IAM (`users`); app user `smartmuseum` with `readWrite` on that database; root user for bootstrap only. No separate DB per service (smallest compatible footprint).
- **Authentication mechanism:** SCRAM-SHA-256 (already in `prod.env.example:23` and `create-secrets.sh:58`).
- **Secret injection:** Values injected via `/etc/smart-museum/prod.env` (root-owned, 0600) loaded by WildFly systemd `EnvironmentFile=` (`smart-museum-wildfly.service:9`). Interim solution; AWS Secrets Manager deferred.
- **Required modifications:** `middleware/core/src/main/resources/META-INF/microprofile-config.properties` and `middleware/iam/src/main/resources/META-INF/microprofile-config.properties` (configuration files — scheduled for M3, not modified now).
- **RuntimeConfiguration compatibility:** `RuntimeConfiguration.validateCore()` (`middleware/core/src/main/java/tn/supcom/museum/core/config/RuntimeConfiguration.java:25-31`) rejects `:27018`, `museum_m2_sandbox`, and `museum` in prod; `create-secrets.sh` uses `localhost:27017` + `smart_museum_prod` — compatible.
- **Validation (future implementation):** WildFly starts in prod with auth env vars set; `/api/health` returns `{"mongo":"UP"}`; CORE/IAM can read/write collections (device approval, measurement persistence) proving readWrite works.

---

## 7. Server sizing

Engineering estimates only (no measurements exist in the repository; M0 §D7 lists 8 unperformed measurements).

| Scenario | Components | CPU estimate | RAM estimate | Disk estimate | JVM allocation recommendation | Expected limitations |
|----------|-----------|-------------|-------------|--------------|------------------------------|----------------------|
| A — Essential professor demo | MongoDB, CORE, IAM, API, Client PWA, Admin PWA, Nginx, WildFly | 2 vCPU | 4–6 GB | 50–80 GB (dedicated EBS for MongoDB) | `-Xmx2048m` for WildFly; cap MongoDB WiredTiger cache to ~1 GB | Co-located MongoDB + WildFly on 4 GB is credible only with both capped; 6–8 GB safer |
| B — Full IoT demo | Scenario A + Mosquitto, Node-RED, gateway simulation | 2 vCPU | 6–8 GB | 80–100 GB | `-Xmx2048m` WildFly; MongoDB cache ~1 GB; Node-RED default heap | 4 GB likely insufficient once Node-RED + Mosquitto added; OOM risk if untuned |

**Shared host tuning (mandatory regardless of scenario):**
- WildFly `JAVA_OPTS`: bounded `-Xmx` (recommend 2 GB), `-XX:+UseSerialGC` or G1 with max heap cap, metaspace limit.
- MongoDB: `wiredTigerCacheSizeGB` capped (~1 GB on a 4–6 GB host), or via `mongod` config.
- 2 GB swap as emergency cushion (not capacity).
- Nginx, Mosquitto, Node-RED: small; no tuning required.

**Architecture constraint:** x86_64 recommended (fully supported by all components); ARM64 compatible in principle but unverified in this repo (no multi-arch build/test). Do not select EC2 instance based on Free Tier label; cost validation is M2.

---

## 8. Deployment toolkit assessment

| File/component | Current purpose | Classification | Required action | Risk/dependency |
|----------------|----------------|----------------|-----------------|-----------------|
| `deployment/production/setup-server.sh` | Provisions Ubuntu 24.04: Java 21, nginx, certbot, docker, WildFly 42 (SHA1-verified), ufw, mongo compose, wildfly systemd | ADAPT | Distro/package manager differences on Amazon Linux 2023; WildFly URL/SHA1; pin WildFly 42.0.0.Final | Root execution; internet for WildFly download |
| `deployment/production/create-secrets.sh` | Generates `prod.env`, `mongo.env`, internal TLS keystore/truststore, bootstrap admin | REUSE AS-IS | Run interactively on EC2 once; feed values to secret manager later | Requires `server.env` loaded; JAVA_HOME |
| `deployment/production/deploy-wars.sh` | Atomic 5-WAR deploy with checksums, backup, rollback to previous release, health checks via Nginx 8180 + internal 8443 | REUSE AS-IS | Requires WildFly installed, `prod.env`, Nginx proxy on 8180, rendered `server.env` | WildFly must be running; health checks depend on TLS trust |
| `deployment/production/backup-db.sh` | mongodump/mongorestore compressed backup of `smart_museum_prod` with restore confirmation | REUSE AS-IS | Schedule via cron/systemd timer; copy off-instance | Requires `mongo.env` creds; container running |
| `deployment/production/enable-https.sh` | Certbot LE cert (webroot), writes HTTPS nginx config, enables certbot.timer | REUSE AS-IS | Domains must resolve to EC2; ports 80/443 open; `LETSENCRYPT_EMAIL` set | DNS pre-exists; Namecheap BasicDNS sufficient |
| `deployment/production/render-nginx.sh` | Renders Nginx HTTP/HTTPS config from templates | REUSE AS-IS | Substitute `@CLIENT_HOST@`/`@ADMIN_HOST@`/`@API_HOST@` with `smartmuseum-iot.me` subdomains | Cert/key paths |
| `deployment/production/nginx/*.template` | Nginx server blocks (HTTP challenge, HTTPS, proxy, rate limit, security headers) | REUSE WITH CONFIGURATION | Render for 3 subdomains; unknown-host 444; apex 444 | Certbot cert paths |
| `deployment/production/lib.sh` | Shared `CONF`/`BASE`/`WILDFLY_HOME`, `load_hosts()`, `load_prod_env()` | REUSE AS-IS | None | `server.env` required |
| `deployment/production/mongo/docker-compose.yml` + `create-app-user.js` | MongoDB 7 loopback 27017, auth, app user, persistent volume | REUSE AS-IS | Dedicated EBS volume for `mongo-data` | Docker on EC2 |
| `deployment/production/smart-museum-wildfly.service` | systemd unit for WildFly (prod.env, non-root, hardening) | REUSE AS-IS | `EnvironmentFile=/etc/smart-museum/prod.env` | systemd; WildFly path |
| `deployment/production/wildfly-production.cli.template` | Offline WildFly CLI: public HTTP 8180, internal HTTPS 8443, 3 virtual hosts | REUSE WITH CONFIGURATION | Render host aliases `@CLIENT_HOST@`/`@ADMIN_HOST@`/`@API_HOST@` → `smartmuseum-iot.me` subdomains | Keystore path/password |
| `deployment/wildfly-internal-server.cli` | DEV internal server (HTTP 8080 + HTTPS 8443, `museumLocalDevSSC`) | DO NOT USE (prod) | Production uses `wildfly-production.cli.template` instead | DEV-only |
| `deployment/build-linux.sh` | Builds 3 middleware WARs on Linux; expects PWA WARs pre-built | ADAPT | Add PWA build (`npm run build` + maven package) or rely on CI artifacts | Maven 3.9+, Java 21 |
| `deployment/build-all.ps1` | Windows-only build (`mvn.cmd`/`npm.cmd`), hard-codes dev API origin | DO NOT USE for Linux | Replaced by CI-based Linux build | Windows-only |
| `.github/workflows/ci.yml` | Builds + tests all components, produces 5 WARs + checksums + manifest | REUSE WITH CONFIGURATION | Reconcile artifact names with `deploy.yml`; no deploy job | Artifact naming mismatch |
| `.github/workflows/deploy.yml` | Manual production CD; validation + simulation-only deploy | REDESIGN (deploy step) | Add real SSH deploy (`scp` + `deploy-wars.sh`), reconcile artifact names, add health checks | `WILDFLY_SSH_HOST` secret; EC2 target |
| `.github/workflows/frontend-ci.yml` | PWA tests + build; WAR upload gated on `PUBLIC_API_URL` var | REUSE WITH CONFIGURATION | Set `PUBLIC_API_URL=https://api.smartmuseum-iot.me/api` repo var; `VITE_DATA_MODE=api` | Repo variable must be set |
| `deployment/rollback-api.ps1` | Guarded API-only WAR rollback (Windows) | DO NOT USE for prod | Linux rollback via `deploy-wars.sh --rollback` covers all 5 WARs | Windows-only |

**Ubuntu compatibility:** `setup-server.sh` targets Ubuntu 24.04 (`apt-get`, `ufw`, `docker.io`, `docker-compose-v2`, `openjdk-21-jre-headless`). On Amazon Linux 2023, `apt-get`/`ufw`/`docker-compose-v2` would need `yum`/`dnf`/`firewalld` equivalents — adaptation required (M3/M4). Ubuntu 24.04 is the recommended OS to minimize adaptation.

---

## 9. CI/CD deployment architecture

### 9.1 Current workflow behavior (verified)

| Workflow | Triggers | What it does | Deploy to EC2? | Gap |
|----------|----------|--------------|----------------|-----|
| `ci.yml` | push main/develop, PR, dispatch | 6 jobs: middleware build+test, gateway-agent pytest, Node-RED tests, client PWA build, admin PWA build, integration verification (5 WARs + SHA-256 + release manifest) | No | No deploy job; artifact names don't match `deploy.yml` |
| `middleware-ci.yml` | push/PR on `middleware/**` | `mvn -B -f middleware/pom.xml verify`, uploads 3 middleware WARs | No | Build/test only |
| `frontend-ci.yml` | push/PR on `pwa-*/**` | PWA tests (`VITE_DATA_MODE=mock`) + build (`VITE_DATA_MODE=api`, `VITE_API_BASE_URL` from `PUBLIC_API_URL` var or `https://api.example.invalid/api`); uploads PWA WAR only if `PUBLIC_API_URL` set | No | Build only; upload gated on unset repo var |
| `deploy.yml` | `workflow_dispatch` (manual), `environment: production` | Validates git ref + ci_run_id, downloads `smart-museum-ci-${ci_run_id}`, checksum verification, then **simulates** deployment (touches `.deployed` markers) unless `WILDFLY_SSH_HOST` secret set | No — simulation only | Artifact name mismatch; no EC2 SSH target; no real deploy step |

**Artifact naming mismatch (exact):** `ci.yml` uploads `smart-museum-middleware-wars-${run_id}`, `smart-museum-client-war-${run_id}`, `smart-museum-admin-war-${run_id}` plus `smart-museum-release-manifest-${run_id}` and `checksums.txt`. `deploy.yml:98` downloads `smart-museum-ci-${inputs.ci_run_id}` — a name produced by no job.

### 9.2 Recommended minimal pipeline (design, not implemented)

1. Trigger: `workflow_dispatch` manual production deployment (with `environment: production` approval), optionally on merge to `main` after gate.
2. Build middleware: `mvn -B -f middleware/pom.xml verify` (Java 21).
3. Build Client PWA: `npm ci && npm test (mock) && npm run build (api)` with `VITE_API_BASE_URL=https://api.smartmuseum-iot.me/api`, `VITE_DATA_MODE=api`.
4. Build Admin PWA: same.
5. Package all 5 WARs (maven-antrun validates `dist/` then `maven-war-plugin`).
6. Validate 5 expected artifacts exist and are non-empty; compute SHA-256.
7. Generate release manifest (`git_commit`, `build_timestamp`, `release_id`, artifacts with size/sha256).
8. Create single deployment package (5 WARs + `SHA256SUMS` + manifest).
9. Upload artifact to GitHub (`actions/upload-artifact@v4`).
10. Deploy job (manual, `environment: production`, requires approval): download artifact, verify checksums, SCP to EC2 deployment user, SSH run `deploy-wars.sh <package-dir>`.
11. Health checks: `deploy-wars.sh` built-in `check()` (API/CORE/IAM mongo UP, client/admin via Nginx proxy).
12. Failure handling: `deploy-wars.sh` auto-rolls back to previous release on failure; workflow marks failed.
13. Rollback: `deploy-wars.sh --rollback` restores previous release (all 5 WARs).
14. Deployment reporting: workflow summary + uploaded manifest artifact.

**Auth model:** Dedicated deployment user on EC2 (non-root, sudo only for deploy if needed), SSH key pair; private key in GitHub Actions secret (`SSH_DEPLOY_KEY`), public key in `~deploy_user/.ssh/authorized_keys`. GitHub `environment: production` with required reviewers (professor/team lead). Least privilege: key scoped to deploy user only.

**What must not be done before gate:** No AWS resource creation; no `WILDFLY_SSH_HOST`/`SSH_DEPLOY_KEY` secrets added until EC2 exists (M4); no automatic deploy-on-merge until manual flow proven.

---

## 10. Secrets strategy (no paid service assumed)

### 10.1 Secrets inventory (names only)

| Secret | Consumer | Rotation required? | Notes |
|--------|----------|--------------------|-------|
| `INGEST_SERVICE_TOKEN` | API (`ServiceTokenFilter`), Node-RED | **Yes** — local `.env` value exposed/compromised | ≥32 chars; never reused from local `.env` |
| `INTER_SERVICE_TOKEN` | API → CORE/IAM | Yes | ≥32 chars |
| `JWT_SIGNING_KEY_BASE64` | IAM | Yes (with overlap window) | ≥32 random bytes Base64 |
| `BOOTSTRAP_ADMIN_PASSWORD` | IAM bootstrap | Yes — change after first login | Remove env vars after bootstrap |
| `JNOSQL_MONGODB_PASSWORD` | CORE, IAM | Yes | SCRAM-SHA-256 |
| `MONGO_INITDB_ROOT_PASSWORD` | MongoDB root | Yes | Bootstrap only |
| `TLS_KEYSTORE_PASSWORD` | WildFly internal HTTPS | On cert regeneration | Internal cert only |
| `SSH_DEPLOY_KEY` | GitHub Actions → EC2 | On key rotation | Deploy user only |
| MQTT device passwords | Mosquitto `passwd`, gateway | P1-owned | Conditional |

### 10.2 Lifecycle

1. **Generation:** `create-secrets.sh` (`openssl rand`) on EC2; new production values only — never copy local `.env`.
2. **Storage:** `/etc/smart-museum/prod.env` (root-owned, mode 0600) and `/etc/smart-museum/mongo.env` (0600); `CONF/tls` (0700 dir, keystore 0600). Interim: root-owned config files with strict permissions are appropriate. Target: AWS Secrets Manager (deferred).
3. **Injection:** WildFly systemd `EnvironmentFile=/etc/smart-museum/prod.env` (`smart-museum-wildfly.service:9`); Docker `env_file` for MongoDB (`mongo/docker-compose.yml:8`).
4. **Usage:** Process environment only; never in Git, WAR, image layer, shell history, or logs. `create-secrets.sh` prints nothing secret.
5. **Rotation:** Regenerate value, update `prod.env`, restart WildFly; invalidate prior JWTs on signing-key rotation (no overlap window implemented — clients re-login; acceptable for demo, document limitation).
6. **Revocation:** Remove old value from `prod.env`; restart services; rotate MongoDB passwords via `mongosh` + update `prod.env`.

**Never commit:** `.env`, `middleware/config/*.env`, `mosquitto/config/passwd`, `mosquitto/certs/`, `*.war`, `target/`, any file containing actual secret values (already covered by `.gitignore`).

---

## 11. DNS, routing & TLS architecture

**Domain:** `smartmuseum-iot.me` (already secured; Namecheap). Namecheap BasicDNS is sufficient — A records + optional CNAME; no paid DNS required.

**DNS records (to be created by owner, not in this audit):**
- `A client.smartmuseum-iot.me → <EC2 public IP>`
- `A admin.smartmuseum-iot.me → <EC2 public IP>`
- `A api.smartmuseum-iot.me → <EC2 public IP>`
- Apex `smartmuseum-iot.me`: no application hosted; return 444/reject at Nginx (or simple landing page — deferred). **Decision:** apex rejects (minimal attack surface); revisit if a landing page is desired.

**Nginx routing (`deployment/production/nginx/https.conf.template`, rendered by `render-nginx.sh`):**
- `client.smartmuseum-iot.me` → `proxy_pass http://127.0.0.1:8180` (Client PWA WAR `/`)
- `admin.smartmuseum-iot.me` → `proxy_pass http://127.0.0.1:8180` (Admin PWA WAR `/`)
- `api.smartmuseum-iot.me` → `proxy_pass http://127.0.0.1:8180` for `^~ /api/` only; `location /` returns 404 (CORE/IAM never public)
- Unknown host / apex → `return 444`
- HTTP 80 → ACME challenge (`/.well-known/acme-challenge/`) + redirect to HTTPS
- `Host` header preserved (`proxy_set_header Host $host;`) — mandatory for Undertow virtual host selection
- Security headers: HSTS (after HTTPS proven), `X-Content-Type-Options`, `Referrer-Policy`, restrictive CSP
- Login rate limiting (`limit_req zone=museum_login`) on `/api/auth/login`

**TLS:**
- Certificate scope: single certificate covering `client.`, `admin.`, `api.smartmuseum-iot.me` (SANs), or 3 certs. ACME HTTP-01 via certbot webroot (`enable-https.sh`).
- `mqtt.smartmuseum-iot.me`: evaluated only if external MQTT required; **deferred** pending P1 confirmation (not in demo scope).
- Renewal: `certbot.timer` (systemd) + `nginx -t` + reload deploy hook. Not tested yet — scheduled for M7 validation.
- Do not issue certificates or change DNS in M1.

---

## 12. Persistence & backup strategy

| Layer | Approach | Evidence |
|-------|----------|----------|
| MongoDB data | Docker named volume `mongo-data` on dedicated EBS volume attached to EC2 | `mongo/docker-compose.yml:12-15` |
| MongoDB auth | SCRAM-SHA-256; app user `smartmuseum` `readWrite` on `smart_museum_prod`; root bootstrap | `create-app-user.js`; `create-secrets.sh:44-53` |
| WildFly deployments | WARs on root EBS; redeployable from artefacts; `standalone/` config on EBS | `deploy-wars.sh` |
| Nginx certs | `/etc/letsencrypt` on root EBS; reconfigured on rebuild | `enable-https.sh` |
| Backups | `backup-db.sh` (mongodump `--archive --gzip`, restore with `CONFIRM=RESTORE`) | `backup-db.sh:1-26` |
| Off-instance copy | Backup file copied off EC2 (engineering judgment; mechanism TBD in M3/M6) | — |

**Minimum viable (demo):** `backup-db.sh` executed manually before demo; EBS snapshot of the MongoDB volume; restore drill executed once to prove recoverability.

**Production-like (recommended):** Daily `backup-db.sh` via cron/systemd timer; retention (e.g., 7 daily + 4 weekly); EBS snapshots weekly; off-instance copy of backup files; quarterly restore drill.

**Server restart:** Docker named volume + `restart: unless-stopped`; WildFly systemd `Restart=on-failure`; data survives reboot.

**Server replacement/rebuild:** Provision new EC2, restore MongoDB from backup (`mongorestore`), redeploy 5 WARs from CI artefacts, re-run `create-secrets.sh` (new secrets — do not restore old `prod.env` blindly), re-issue TLS cert.

**Deployment rollback:** `deploy-wars.sh --rollback` restores previous release (all 5 WARs + SHA256SUMS). Database rollback not automated — restoring an older DB is a manual, conscious operation (data divergence risk).

**Future acceptance test:** Restart EC2 / restart containers; verify `/api/health` returns `{"status":"UP","mongo":"UP"}` and pre-demo measurements are still present; perform `backup-db.sh` → restore to a scratch DB → verify document counts. Not executed in M1.

---

## 13. Security & operational risks

| Risk | Severity | Mitigation (design) |
|------|----------|---------------------|
| `INGEST_SERVICE_TOKEN` exposed in local `.env` | Critical | Rotate; generate new production value via `create-secrets.sh`; never copy `.env` to EC2 or Git |
| API cannot call CORE/IAM over HTTPS (client trust missing) | Critical | Configure `InternalServiceClient` SSLContext trusting `internal.crt` (M3) |
| MongoDB auth unbound | Critical | Bind `jnosql.mongodb.user/password/authentication.*` in `microprofile-config.properties` (M3) |
| No production domain/DNS/TLS evidence | Critical | Owner creates Namecheap A records + certbot cert (M7); domain already secured |
| No CI/CD-to-EC2 path | High | Reconcile artifact names; add SSH deploy step (M6); `deploy.yml` currently simulation-only |
| WildFly version ambiguity (41 vs 42) | Medium | Pin `42.0.0.Final` everywhere (`setup-server.sh:7` already does) |
| Co-located MongoDB + WildFly OOM on 4 GB | Medium | Cap JVM heap (`-Xmx2048m`) and MongoDB WiredTiger cache (~1 GB); 6–8 GB preferred |
| No backup/restore drill executed | High | Execute restore drill before demo (M9) |
| Public MQTT 8883 exposure undecided | Medium (conditional) | Deferred pending P1 confirmation; firewall closed by default |
| Secrets on disk (interim) | Medium | Root-only `prod.env` 0600; migrate to secret manager post-demo |
| No monitoring/alerting | Low | Health endpoints exist; add log rotation + health polling post-demo |

No secrets printed or inspected in this report.

---

## 14. Professor demo scope

**Mandatory (essential for demo):**
- Public HTTPS on `https://{client,admin,api}.smartmuseum-iot.me`
- Client authentication (JWT login via `/api/auth/login`)
- Admin authentication (ADMIN role)
- Admin: view device inventory, approve/reject pending device, create CLIENT with zones
- Client: view zones/devices, latest & historical measurements
- API health endpoint `GET /api/health` → `{"status":"UP","mongo":"UP"}`
- CORE + IAM + MongoDB persistence (measurements survive restart)
- Bootstrap ADMIN account; password changed after first login

**Optional (IoT extension, conditional on P1):**
- Mosquitto 8883 + Node-RED ingestion chain (`POST /api/ingest/measurements`)
- Gateway simulation publishing a measurement; appears in Client PWA
- MQTT TLS certs + device passwords

**Deferred:** Managed MongoDB, secret manager, monitoring/alerting, automatic deploy-on-merge, rollback drill (as scheduled), apex landing page.

**Demonstration sequence:**
1. Professor visits `https://admin.smartmuseum-iot.me`, logs in as ADMIN.
2. ADMIN views pending device, approves it; creates a CLIENT with zone(s).
3. Professor visits `https://client.smartmuseum-iot.me`, logs in as CLIENT.
4. CLIENT sees zones/devices and latest/historical measurements.
5. `https://api.smartmuseum-iot.me/api/health` returns healthy.
6. (Optional) Node-RED posts a measurement; it appears in Client PWA.

**Acceptance criteria:** All mandatory endpoints return 200 with expected payloads; measurements persist across a WildFly restart; ADMIN→CLIENT provisioning works end-to-end.

---

## 15. Decision log

| ID | Topic | Recommended decision | Alternatives | Evidence | Status | Verification required |
|----|-------|---------------------|--------------|----------|--------|----------------------|
| D1 | OS | Ubuntu Server 24.04 LTS | Amazon Linux 2023 | `setup-server.sh:1,12` (apt/ufw/docker on Ubuntu) | RECOMMENDED | Validate package names on target distro if Amazon Linux |
| D2 | Java | Java 21 | Java 17/25 | `middleware/pom.xml:21` | DECIDED | Confirm runtime JRE 21 on EC2 |
| D3 | WildFly | 42.0.0.Final | 41.0.1.Final | `setup-server.sh:7`; `CLOUD-DECISION-RECORD.md` ambiguity | DECIDED (pin) | Verify download URL/SHA1; test startup |
| D4 | Application architecture | Nginx → WildFly loopback (8180 public, 8443 internal); CORE/IAM internal-only | Co-locate all on public ports; separate VMs | `wildfly-production.cli.template`; `ApiRuntimeConfiguration.java:40` | DECIDED | Validate Undertow virtual host selection |
| D5 | Internal HTTPS | WildFly `internal-server` HTTPS on 127.0.0.1:8443 + `InternalServiceClient` SSLContext trust | Loopback TLS proxy; trust-all (rejected) | `wildfly-production.cli.template:13-20`; `InternalServiceClient.java:128` | DECIDED (design) | Implement client trust (M3); runtime test |
| D6 | MongoDB auth | Bind `jnosql.mongodb.user/password/authentication.*` in `microprofile-config.properties`; SCRAM-SHA-256; single `smart_museum_prod` DB | Managed Atlas; separate DBs | `microprofile-config.properties` (core/iam); `create-secrets.sh:55-58`; `create-app-user.js` | DECIDED (design) | Bind props (M3); startup + health test |
| D7 | Database persistence | Self-hosted MongoDB 7 on EC2, dedicated EBS volume + snapshots | MongoDB Atlas | `mongo/docker-compose.yml`; M0 §D3 | DECIDED (demo) | EBS snapshot/restore drill (M9) |
| D8 | Nginx | Sole TLS terminator; host-based routing; preserves `Host` | WildFly public TLS; ALB | `nginx/https.conf.template`; `wildfly-production.cli.template:6-8` | DECIDED | `nginx -t`; ACME issuance (M7) |
| D9 | DNS/TLS | Namecheap BasicDNS A records for 3 subdomains; certbot ACME HTTP-01 | Route53; imported cert; DNS-01 | `server.env.example`; `enable-https.sh` | DECIDED (design) | Owner creates DNS; cert issuance (M7) |
| D10 | CI/CD | Manual `workflow_dispatch` prod deploy over SSH; reconcile artifact names | Auto-deploy on merge; CodeDeploy | `ci.yml`; `deploy.yml` | DECIDED (design) | Implement deploy step (M6); manual approval |
| D11 | Secrets | Root-owned `/etc/smart-museum/prod.env` (0600) interim; AWS Secrets Manager deferred | Secrets Manager now; Vault | `create-secrets.sh`; `lib.sh:24-30` | DECIDED (interim) | Rotate `INGEST_SERVICE_TOKEN` before demo |
| D12 | IoT scope | Conditional — Mosquitto+Node-RED only if P1 confirms public 8883; otherwise deferred | Include in demo regardless | `mosquitto/docker-compose.prod.yml:16`; M0 B7 | CONDITIONAL | P1 written confirmation |
| D13 | Resource sizing | Scenario A: 2 vCPU / 4–6 GB / 50–80 GB; Scenario B: 2 vCPU / 6–8 GB / 80–100 GB | 8 GB fixed; managed DB | M0 §8.3 (engineering judgment) | RECOMMENDED | No measurements exist; M2 cost validation |
| D14 | Backup | `backup-db.sh` + EBS snapshots; restore drill before demo | Atlas automated backups | `backup-db.sh`; M0 §7 | DECIDED (demo) | Execute restore drill (M9) |
| D15 | Deployment strategy | Manual SSH deploy of 5 WARs via `deploy-wars.sh`; rollback via `--rollback` | CI auto-deploy; blue/green | `deploy-wars.sh`; `deploy.yml` | DECIDED | Test rollback (M6/M9) |

No unverified choice is marked confirmed. DECIDED items are design decisions grounded in evidence, still requiring implementation validation in M3–M9.

---

## 16. Ordered implementation roadmap (M2–M9)

### M2 — AWS cost & infrastructure eligibility gate
**Goal:** Confirm AWS feasibility, billing exposure, credits, and instance eligibility before any resource creation.
**Tasks:** EC2 instance shape & pricing (x86_64, Ubuntu 24.04), EBS + snapshot pricing, outbound data transfer, region selection, Free Tier / credits eligibility & expiration, account spend alerts, emergency shutdown procedure.
**Files affected:** None (decision document only).
**Dependencies:** None.
**Risks:** Free Tier insufficient for 4–8 GB co-located stack; unexpected data-transfer cost.
**Acceptance:** Documented monthly cost estimate; approval to proceed; instance shape selected.
**Must not do before gate:** Provision any AWS resource.

### M3 — Linux deployment preparation (blocker resolution)
**Goal:** Resolve M1 technical blockers; validate production config, Linux build, runtime, deploy/recovery scripts.
**Tasks:**
- Pin WildFly 42.0.0.Final across runbooks.
- Implement `InternalServiceClient` SSLContext trusting `internal.crt` (source change).
- Bind MongoDB auth props in both `microprofile-config.properties`.
- Adapt `setup-server.sh` to target distro (Ubuntu 24.04 preferred).
- Add PWA build to Linux build path (or confirm CI artifact delivery).
- Reconcile `ci.yml`/`deploy.yml` artifact names.
- Rotate all production secrets (incl. `INGEST_SERVICE_TOKEN`).
**Files affected:** `InternalServiceClient.java`, `microprofile-config.properties` (core & iam), `setup-server.sh` (adapt), workflows (artifact names).
**Dependencies:** M2 gate passed.
**Risks:** Source/config changes introduce regressions; WildFly download/hash mismatch.
**Acceptance:** Clean `mvn verify`; WildFly starts in prod with HTTPS internal URLs + MongoDB auth; `/api/health` healthy locally.
**Must not do before M3 complete:** Provision EC2 or run deploy.

### M4 — AWS VM provisioning
**Goal:** Provision the single EC2 instance after cost gate.
**Tasks:** Launch Ubuntu 24.04 EC2, attach dedicated EBS volume for MongoDB, security group (22 restricted, 80/443 open, 8883 closed by default), key pair, elastic IP/static public IP.
**Files affected:** None.
**Dependencies:** M2 gate; M3 scripts ready.
**Risks:** Instance unreachable; EBS volume attachment.
**Acceptance:** SSH access confirmed; security group matches Section 14.3 matrix.
**Must not do before M2 gate:** Any AWS creation.

### M5 — Server bootstrap & hardening
**Goal:** Install runtime and server foundations.
**Tasks:** Run adapted `setup-server.sh` (Java 21, nginx, certbot, docker, WildFly 42, `smartmuseum` user, ufw, mongo compose, systemd unit); create `server.env` with real hostnames; run `create-secrets.sh` (prod.env, mongo.env, internal TLS); render `wildfly-production.cli.template` with production hostnames; start WildFly.
**Files affected:** `/etc/smart-museum/*` (server-side, outside repo).
**Dependencies:** M4.
**Risks:** WildFly port conflicts; certbot prerequisites.
**Acceptance:** WildFly running on loopback; MongoDB running; `ufw`/`security group` enforce port matrix.
**Must not do before M4:** Provisioning.

### M6 — CI/CD implementation
**Goal:** Working manual production deployment pipeline to EC2.
**Tasks:** Add SSH deploy job to `deploy.yml` (download artifact, verify checksums, SCP, SSH `deploy-wars.sh`), set GitHub secrets (`SSH_DEPLOY_KEY`, `WILDFLY_SSH_HOST`), set `PUBLIC_API_URL` repo var, test manual deploy end-to-end, test `deploy-wars.sh --rollback`.
**Files affected:** `.github/workflows/deploy.yml` (design; not modified in M1), GitHub secrets.
**Dependencies:** M3 (artifact names reconciled); M5 (EC2 reachable).
**Risks:** SSH key exposure; deploy failure mid-way.
**Acceptance:** Manual workflow deploys all 5 WARs to EC2; health checks pass; rollback restores previous release.
**Must not do before M5:** Connect to EC2 / deploy.

### M7 — DNS, reverse proxy & HTTPS
**Goal:** Public HTTPS endpoints on `smartmuseum-iot.me` subdomains.
**Tasks:** Owner creates Namecheap A records (3 subdomains → EC2 IP); run `enable-https.sh` (certbot ACME HTTP-01); `nginx -t` + reload; enable `certbot.timer`; verify HSTS/security headers.
**Files affected:** None in repo (DNS at Namecheap; certs on EC2).
**Dependencies:** M5 (Nginx installed); EC2 public IP known.
**Risks:** DNS propagation delay; ACME rate limits; port 80 blocked.
**Acceptance:** `https://api.smartmuseum-iot.me/api/health` reachable over public TLS; cert valid; auto-renewal timer active.
**Must not do before M5:** Issue certificates / change DNS.

### M8 — Application deployment & IoT integration
**Goal:** Deploy application; integrate IoT if in scope.
**Tasks:** Build 5 WARs (CI) with `VITE_API_BASE_URL=https://api.smartmuseum-iot.me/api`; deploy via `deploy-wars.sh` (CORE→IAM→API→client→admin); bootstrap ADMIN; optionally stand up Mosquitto+Node-RED (if P1 confirmed) on 8883.
**Files affected:** None in repo (artefacts on EC2).
**Dependencies:** M7 (TLS); M6 (deploy pipeline).
**Risks:** CORS origins mismatch; P1 not confirming 8883.
**Acceptance:** All 5 WARs deployed; health endpoints OK via Nginx/HTTPS.
**Must not do before M7:** Public TLS termination.

### M9 — Acceptance, persistence, recovery & professor demonstration
**Goal:** Validate full system and prepare final demonstration.
**Tasks:** Execute restore drill (backup → scratch DB → verify counts); restart EC2/containers and verify data persistence; run demo sequence (Section 14); document runbook; post-demo: add monitoring, secret manager.
**Files affected:** None.
**Dependencies:** M8.
**Risks:** Backup doesn't restore; data lost on restart.
**Acceptance:** Demo sequence succeeds end-to-end; data survives restart; restore drill documented.
**Must not do before M8:** Public demonstration.

---

## 17. Blockers & unresolved decisions

| # | Item | Classification | Evidence | Resolution needed |
|---|------|----------------|----------|-------------------|
| U1 | Production domain/DNS/TLS not yet active | UNRESOLVED (domain secured; DNS/cert not created) | Domain `smartmuseum-iot.me` secured externally; repo templates use `.invalid` | Owner creates Namecheap A records; certbot cert (M7) |
| U2 | `InternalServiceClient` lacks SSL trust for internal HTTPS | UNRESOLVED (design complete) | `InternalServiceClient.java:128` plain client; `wildfly-production.cli.template:13-20` server HTTPS exists | Implement client trust (M3) |
| U3 | MongoDB auth props unbound | UNRESOLVED (design complete) | `microprofile-config.properties` host/db only; `create-secrets.sh:55-58` emits auth env vars | Bind props (M3) |
| U4 | CI/CD artifact name mismatch + no real deploy step | UNRESOLVED (design complete) | `ci.yml` uploads `smart-museum-middleware-wars-*`; `deploy.yml:98` downloads `smart-museum-ci-*`; `deploy.yml` simulation-only | Reconcile names + add SSH deploy (M6) |
| U5 | WildFly version ambiguity | UNRESOLVED (design decision: 42.0.0.Final) | `setup-server.sh:7` vs docs referencing 41/42 | Pin 42.0.0.Final everywhere (M3) |
| U6 | Public MQTT 8883 exposure | CONDITIONAL (P1 decision) | `mosquitto/docker-compose.prod.yml:16` publishes 8883 | P1 written confirmation before opening firewall |
| U7 | Resource sizing unverified | RECOMMENDED (engineering judgment) | M0 §8.3; no measurements | M2 cost validation; no instance selected on Free Tier label |

---

## 18. Final M1 acceptance checklist

| # | Check | Status |
|---|-------|--------|
| 1 | Target architecture defined (single EC2, Nginx TLS, WildFly loopback, MongoDB loopback, conditional IoT) | DECIDED |
| 2 | Component communication paths specified (API↔CORE/IAM HTTPS 8443, CORE/IAM↔Mongo SCRAM 27017, Nginx→WildFly 8180) | DECIDED |
| 3 | Internal HTTPS blocker root-caused (client trust missing, not server listener) and resolution selected | DECIDED (Option A) |
| 4 | MongoDB auth resolution specified (bind `microprofile-config.properties` to `create-secrets.sh` env vars) | DECIDED |
| 5 | Deployment toolkit reuse/adaptation matrix completed | COMPLETE |
| 6 | Server sizing estimates for Scenarios A & B (engineering judgment, labeled) | COMPLETE |
| 7 | CI/CD pipeline designed with artifact-name mismatch identified and fix specified | COMPLETE |
| 8 | Secrets strategy (lifecycle, interim root-only files, rotation) designed | COMPLETE |
| 9 | DNS/TLS architecture for `smartmuseum-iot.me` subdomains designed; Namecheap BasicDNS deemed sufficient | COMPLETE |
| 10 | Persistence/backup strategy (dedicated EBS, `backup-db.sh`, restore drill) defined | COMPLETE |
| 11 | Professor demo scope (mandatory vs optional) and sequence defined | COMPLETE |
| 12 | Decision log with status labels (DECIDED/RECOMMENDED/CONDITIONAL/UNRESOLVED) | COMPLETE |
| 13 | Ordered M2–M9 roadmap with gates, dependencies, acceptance criteria | COMPLETE |
| 14 | No source code, config, workflow, deployment script, or Git state modified | CONFIRMED |
| 15 | No AWS resources provisioned; no DNS/certificate changed | CONFIRMED |
| 16 | No secrets printed or inspected | CONFIRMED |

---

## 19. Appendix: files inspected & commands executed

**Files inspected (repository evidence):**
- `middleware/pom.xml` (Java 21, Jakarta EE 11, JNoSQL 1.1.20, Jakarta Data 1.0.2, modules)
- `middleware/api/pom.xml`, `middleware/core/pom.xml`, `middleware/iam/pom.xml`, `middleware/contracts/pom.xml`
- `middleware/api/src/main/java/tn/supcom/museum/api/config/ApiRuntimeConfiguration.java`
- `middleware/api/src/main/java/tn/supcom/museum/api/service/InternalServiceClient.java`
- `middleware/api/src/main/java/tn/supcom/museum/api/config/CorsFilter.java`
- `middleware/core/src/main/java/tn/supcom/museum/core/config/RuntimeConfiguration.java`
- `middleware/core/src/main/resources/META-INF/microprofile-config.properties`
- `middleware/iam/src/main/resources/META-INF/microprofile-config.properties`
- `middleware/config/prod.env.example`, `middleware/config/dev.env.example`
- `middleware/docker-compose.m2-sandbox.yml`
- `pwa-client/src/services/api.js`, `pwa-admin/src/admin/services/adminApi.js`
- `pwa-client/deployment/pom.xml`, `pwa-admin/deployment/pom.xml`
- `.github/workflows/ci.yml`, `middleware-ci.yml`, `frontend-ci.yml`, `deploy.yml`
- `deployment/production/setup-server.sh`, `create-secrets.sh`, `deploy-wars.sh`, `backup-db.sh`, `enable-https.sh`, `render-nginx.sh`, `lib.sh`
- `deployment/production/wildfly-production.cli.template`
- `deployment/production/mongo/docker-compose.yml`, `deployment/production/mongo/create-app-user.js`
- `deployment/production/smart-museum-wildfly.service`
- `deployment/production/nginx/http.conf.template`, `nginx/https.conf.template`, `nginx/proxy.conf`
- `deployment/wildfly-internal-server.cli`, `deployment/wildfly-standard-ports.cli`
- `deployment/server.env.example`, `deployment/README.md`
- `mosquitto/config/mosquitto.prod.conf`, `mosquitto/docker-compose.prod.yml`
- `deployment/CLOUD-DECISION-RECORD.md`, `deployment/CLOUD-DEPLOYMENT-PLAN.md`
- `DOCS/deployment/M0_DEPLOYMENT_READINESS_AUDIT.md` (baseline)
- `.gitignore`

**Commands executed (read-only only):**
- `git branch --show-current` → `main`
- `git log -1 --format='%H %s %ci'` → `a5e02c3...`
- `git status --short` (untracked files listed, no modifications)
- `git remote -v` → `https://github.com/sourourjaouadi/SMART-MUSEUM.git`
- File reads via Read tool (no writes, no executions of scripts/builds/tests)

**Tests actually executed:** None (read-only milestone; no build, test, deploy, or runtime execution performed).

**Files created/updated:** Only `docs/deployment/M1_DEPLOYMENT_ARCHITECTURE_AND_RESOLUTION_PLAN.md`. No other repository file modified, deleted, or created.

**Repository state:** Branch `main`, HEAD `a5e02c3`, unchanged; all pre-existing untracked files preserved.

**M1 completion status:** Complete. Design and audit phase finished; no implementation started. Recommended next milestone: M2 (AWS cost & infrastructure eligibility gate).

---

## 20. Roadmap status (updated 2026-11-30)

Status of the section 16 roadmap. Evidence: [`M3_M4_EXECUTION_REPORT.md`](M3_M4_EXECUTION_REPORT.md).
The sequence and the scope of each milestone are unchanged.

| Milestone | Status | Evidence | Next gate |
|---|---|---|---|
| M0 Readiness audit | DONE | `M0_DEPLOYMENT_READINESS_AUDIT.md` | — |
| M1 Architecture & plan | DONE | This document | — |
| M2 AWS cost & eligibility gate | ANALYSIS DONE, **APPROVAL PENDING** | Execution report §6 (Free plan instance list, eu-north-1 prices, monthly estimate). No separate M2 document exists in the repository. | Team approves the instance type and budget; budget alerts are created first (`m4-provision.sh apply` does this) |
| M3 Linux deployment preparation | IMPLEMENTATION COMPLETE; **runtime acceptance BLOCKED locally** | PR #17, branch `feature/m3-m4-deployment-prep`; local build/tests/release verification; GitHub CI run 46414743985 | "WildFly starts in prod with internal HTTPS + MongoDB auth, `/api/health` healthy" runs on the first server with `runtime-acceptance.sh` (no WildFly/MongoDB/Docker on the build workstation) |
| M4 AWS VM provisioning | **READY TO EXECUTE, NOT EXECUTED** | `deployment/aws/m4-provision.sh` (plan/preflight/apply/verify), 31 stubbed tests; `prepare-data-volume.sh`, 25 tests | M2 approval + explicit authorization to create resources; then `apply`, `verify` (SSH) = M4 acceptance |
| M5 Server bootstrap & hardening | IMPLEMENTATION COMPLETE; **server verification BLOCKED by M4** | `m5-bootstrap.sh`, `m5-readiness.sh`, `setup-server.sh`, `create-secrets.sh`, `runtime-acceptance.sh`, `test-m5.sh` | M4 execution, then server bootstrap and runtime acceptance |
| M6 CI/CD to EC2 | IMPLEMENTATION COMPLETE; **live deployment BLOCKED** | `ci.yml`, `deploy.yml`, `m6-deploy.sh`, `test-m6.sh` | M5 server acceptance; configure the protected `production` environment and SSH secrets |
| M7 DNS & HTTPS | NOT STARTED | `enable-https.sh`, Nginx templates | M5; Namecheap A records |
| M8 Application deployment & IoT | NOT STARTED | — | M6, M7; DEV token rotation (P1+P2) before closing |
| M9 Acceptance & demo | NOT STARTED | — | M8 |
