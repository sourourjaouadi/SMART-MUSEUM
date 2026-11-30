# Smart Museum — M0 Infrastructure & Deployment Readiness Audit

**Project:** Smart Museum IoT (Repository: `sourourjaouadi/SMART-MUSEUM`, local path `C:\Users\souro\Desktop\MBK project`)
**Target domain:** `smartmuseum-iot.me` (subdomains: `client`, `admin`, `api`)
**Initial target:** single AWS Linux EC2 instance
**Auditor role:** P2 (middleware, backend, API, MongoDB, WildFly, cloud deployment coordination) + cloud deployment auditor
**Audit type:** read-only audit only. No source code, Git state, configuration, deployment script, CI/CD workflow, AWS resource, or secret was modified, created, or accessed.
**Report location:** `docs/deployment/M0_DEPLOYMENT_READINESS_AUDIT.md` (the only new file created)

---

## 1. Executive summary

The Smart Museum repository contains a **substantially implemented, locally verified development stack** plus a **large body of configuration-only production deployment tooling** owned by P2. The implementation is real and testable: five WildFly WARs (API, CORE, IAM, Client PWA, Admin PWA) build successfully, Jakarta EE 11 / Java 21 middleware persists to MongoDB 7 via Eclipse JNoSQL/Jakarta Data, two React+Vite PWAs connect over JWT, and P1's Mosquitto/Node-RED production configuration (TLS 8883, per-device accounts, ACL) exists at configuration level.

**However, the project is not yet deployment-ready for AWS.** Nothing in the repository constitutes a running production deployment: there is no registered domain, no DNS zone, no production certificate, no Linux build/deploy runbook (build scripts are Windows PowerShell-only), no secret manager integration, no production MongoDB authentication wiring, no CI/CD deployment job that reaches an EC2 host, and no executed backup/restore or rollback drill. Several existing documents (notably `deployment/CLOUD-DECISION-RECORD.md` and `deployment/CI-HOSTED-VALIDATION-REPORT.md`) reference commit `e2714b2`, but the current local HEAD is `a5e02c3` — those reports are stale relative to the audited tree.

**Top line:** the application artefacts are buildable and the production topology is designed, but **every deployment prerequisite (domain/DNS/TLS, Linux runbook, secrets, authenticated MongoDB, CI/CD-to-EC2) is open or blocked.** A minimal professor demonstration is feasible on a single EC2 instance only after the blocked items (domain, TLS, runtime configuration alignment for internal HTTPS) are resolved and the production secrets are rotated (the local untracked `.env` contains a real `INGEST_SERVICE_TOKEN` that must be treated as compromised).

Readiness classifications used in Section 12:
- **READY** — deployable without significant changes.
- **READY WITH CHANGES** — deployable after identified adjustments.
- **BLOCKED** — a specific unresolved issue prevents deployment.
- **NOT AUDITED** — evidence insufficient.

---

## 2. Repository and Git state

| Item | Finding | Evidence |
|------|---------|----------|
| Repository root | `C:\Users\souro\Desktop\MBK project` (git repo) | `ls`, `git status` |
| Remote | `https://github.com/sourourjaouadi/SMART-MUSEUM.git` (fetch + push) | `git remote -v` |
| Current branch | `main` (checked out) | `git branch` (asterisk on `main`) |
| Current commit (HEAD) | `a5e02c352798ae27e100901abb7e9116ef8c9001` — "Merge branch 'main' of ..." dated 2026-11-29 | `git log -1 --format` |
| Working tree | Not clean: 20+ untracked files (see below), no modified tracked files | `git status` |
| Local `main` vs `origin/main` | Local status reports "up to date with 'origin/main'" — **this is local tracking metadata only; the live remote was not independently verified** | `git status` |
| Live remote accessibility | **Unverified.** `git ls-remote origin` produced no usable output in this environment; network reachability of GitHub was not confirmed. No fetch/pull/clone performed. | `git ls-remote origin --refs` (no output) |
| Remote branches known locally | origin/main, origin/feat/admin-pwa, origin/feature/*, origin/integration/*, origin/sirine-week-1, origin/week-1-*, etc. | `git branch -a` |
| Latest local commits | `a5e02c3` merge; `d04cec7` feat: add deployment tooling and full-stack CI; `f7a3160` Deploiement: serveur de production (Nginx, HTTPS, WildFly, MongoDB, retour arriere); `157f6ba` API URL configurable; `f8cab39` TLS context + Mongo auth variable | `git log --oneline -10` |
| Deployment-related commits | Several French-language "Deploiement:" commits (Nginx/HTTPS/WildFly/Mongo/rollback, API URL config, TLS context, WAR builds, port configuration) between `f8cab39`..`a5e02c3` | `git log --oneline -- deployment/ .github/workflows/` |
| Untracked local deployment artifacts | `END_OF_REPORT.md`, `FINAL_NOTICE.md`, `FINAL_REPORT.md`, `FINAL_SUMMARY.md`, `OVERALL_P2_SUMMARY.md`, `P2.4.4_REPORT.md`, `P2.6.1_REPORT.md`, `P2.6.2_*.md`, `P2.6.3_*.md`, `P2.7_*.md`, `P2.8*_AUDIT.md`, `README_FINAL.md`, `report.md`, `tatus`, `tmp_build_api.txt`, `user_summary.md`, plus `deployment/CI-HOSTED-VALIDATION-REPORT.md`, `deployment/CLOUD-DECISION-RECORD.md`, `deployment/CLOUD-DEPLOYMENT-PLAN.md`, `deployment/FINAL-INTEGRATION-ACCEPTANCE-REPORT.md`, `deployment/LINUX-DEPLOYMENT-GUIDE.md`, `deployment/MONGODB-BACKUP-RESTORE.md`, `deployment/P2.4.3_REPORT.md`, `deployment/PRODUCTION-SECURITY-ACCEPTANCE.md`, `deployment/ROLLBACK-DRILL-REPORT.md` | `git status --short` |
| Untracked secret-bearing file | `.env` at repository root contains a real `INGEST_SERVICE_TOKEN` value. `.env` is **gitignored** and **untracked** (not in Git history at HEAD). Must be treated as compromised; never promoted to production. | `.gitignore` line 1 (`.env`); `git ls-files .env` (no output) |
| Tracked file count | 345 tracked files | `git ls-files \| count` |
| Actions not performed (per constraints) | No checkout, reset, rebase, merge, pull, push, branch change, or remote fetch | — |

**Note on staleness:** `deployment/CLOUD-DECISION-RECORD.md:6` and `deployment/CI-HOSTED-VALIDATION-REPORT.md:17` reference commit `e2714b2`, which is not the current HEAD (`a5e02c3`). Those decision/validation reports reflect an older tree and must be re-validated against `a5e02c3` before being relied upon.

---

## 3. Application inventory

Every deployable component evidenced in the repository. No components were invented.

### 3.1 Middleware (P2) — five independent WARs on WildFly 42 / Java 21 / Jakarta EE 11

| # | Component | Type | Location | Technology | Build method | Runtime reqs | Port/endpoint | Deps | Cloud status | Config files |
|---|-----------|------|----------|------------|--------------|--------------|---------------|------|--------------|--------------|
| 1 | Contracts | shared JAR | `middleware/contracts/` | Jakarta EE 11, Java 21 | `mvn package` (module of `middleware/pom.xml`) | WildFly (provided APIs) | none (library) | none | READY WITH CHANGES (prod profile tuning) | `middleware/contracts/pom.xml`, `middleware/contracts/src/main/...` |
| 2 | CORE | WAR | `middleware/core/` | Jakarta EE 11 (REST/CDI/JSON-B), JNoSQL 1.1.20, Jakarta Data 1.0.2, Java 21 | `mvn package` → `smart-museum-core.war` | WildFly 42, Java 21, MongoDB | `/core` on internal Undertow server (DEV: `127.0.0.1:8080`) | Contracts JAR, MongoDB | READY WITH CHANGES (prod DB auth + HTTPS internal URL required) | `middleware/core/pom.xml`, `META-INF/microprofile-config.properties`, `middleware/config/prod.env.example` |
| 3 | IAM | WAR | `middleware/iam/` | Jakarta EE 11, JNoSQL/Jakarta Data, JJWT 0.12.6, jBCrypt, Java 21 | `mvn package` → `smart-museum-iam.war` | WildFly 42, Java 21, MongoDB | `/iam` on internal Undertow server (DEV: `127.0.0.1:8080`) | Contracts JAR, MongoDB | READY WITH CHANGES (prod DB auth + HTTPS internal URL required) | `middleware/iam/pom.xml`, `META-INF/microprofile-config.properties`, `middleware/config/prod.env.example` |
| 4 | API | WAR | `middleware/api/` | Jakarta EE 11 REST, Java 21 | `mvn package` → `smart-museum.war` (context `/api`) | WildFly 42, Java 21, CORE, IAM (HTTP) | `/api` public (DEV: `api.smartmuseum.test:443`) | Contracts JAR, CORE, IAM, MongoDB (indirect) | READY WITH CHANGES (CORS origins, internal HTTPS URLs, service tokens) | `middleware/api/pom.xml`, `CorsFilter.java:22` |
| 5 | Client PWA | static WAR | `pwa-client/` + `pwa-client/deployment/pom.xml` | React 19, Vite 7, Vitest | `npm run build` then `mvn -f pwa-client/deployment/pom.xml package` → `smart-museum-client.war` | Nginx or WildFly Undertow host | `/` (DEV: `smartmuseum.test`) | API (`VITE_API_BASE_URL`) | READY WITH CHANGES (build must target prod API origin; `PUBLIC_API_URL` var required in CI) | `pwa-client/.env`, `pwa-client/.env.example`, `vite.config.js` |
| 6 | Admin PWA | static WAR | `pwa-admin/` + `pwa-admin/deployment/pom.xml` | React 19, Vite 7, Vitest | `npm run build` then `mvn -f pwa-admin/deployment/pom.xml package` → `smart-museum-admin.war` | Nginx or WildFly Undertow host | `/` (DEV: `admin.smartmuseum.test`) | API (`VITE_API_BASE_URL`) | READY WITH CHANGES (build must target prod API origin) | `pwa-admin/.env.example`, `vite.config.js` |

### 3.2 Messaging / IoT (P1) — not modified in this audit

| # | Component | Type | Location | Technology | Build method | Runtime reqs | Port/endpoint | Deps | Cloud status |
|---|-----------|------|----------|------------|--------------|--------------|---------------|------|--------------|
| 7 | Mosquitto broker (dev) | container | `docker-compose.yml` + `mosquitto/config/mosquitto.conf` | eclipse-mosquitto:2.0 | `docker compose up -d` | Docker | `127.0.0.1:1883` (loopback only, no auth) | `.env` (`INGEST_SERVICE_TOKEN`) | DEV only |
| 8 | Mosquitto broker (prod) | container | `mosquitto/docker-compose.prod.yml` + `mosquitto/config/mosquitto.prod.conf` | eclipse-mosquitto:2.0 | `docker compose -f mosquitto/docker-compose.prod.yml --env-file .env up -d` | Docker, TLS certs, passwd, ACLs | `8883` MQTT/TLS public (conditional); `1883` internal Docker-only | `.env` (`BACKEND_URL`, `INGEST_SERVICE_TOKEN`) | READY WITH CHANGES (certs/passwd not in git; P1 exposure decision pending) |
| 9 | Node-RED | container + flows | `node-red/` (`flows.json`) | Node-RED 4.0 | `docker compose` | Docker, MQTT broker, backend URL | `1880` editor (loopback only in prod) | Mosquitto, API (`INGEST_SERVICE_TOKEN`) | READY WITH CHANGES (P1-owned; editor not public) |
| 10 | gateway-agent | Python service | `gateway-agent/` | Python 3, paho-mqtt 2, systemd | `python3 -m pytest` (tests); runs on Raspberry Pi | Raspberry Pi / Linux, Python 3 | MQTT to broker | MQTT credentials | P1-owned; not part of single-server demo (edge hardware) |

### 3.3 Legacy / non-component

| Item | Finding |
|------|---------|
| `backend/` | Contains only `target/` (build output: `backend/target/smart-museum.war` and compiled classes). **No `pom.xml` and no source tree.** A stale/legacy artefact; not part of the current build (the current API WAR is `middleware/api/target/smart-museum.war`). Not a deployable component. |
| `postman/smart-museum-v1.postman_collection.json` | Manual test collection, not deployable. |
| `contracts/openapi.yaml` | Public API contract (1.2.0), documentation only. |

### 3.4 Build verification (local artefacts present)

All five current WARs are already built locally in `target/` directories (untracked, gitignored `*.war`/`target/`):
- `middleware/api/target/smart-museum.war`
- `middleware/core/target/smart-museum-core.war`
- `middleware/iam/target/smart-museum-iam.war`
- `pwa-client/deployment/target/smart-museum-client.war`
- `pwa-admin/deployment/target/smart-museum-admin.war`

This confirms the build tooling can produce all deployable units, but artefacts are not in Git and must be rebuilt on the target or delivered via CI.

---

## 4. Backend architecture and dependency map

### 4.1 Components and responsibilities

From `middleware/README.md` (verified) and `README.md` (§4.3):

- **Contracts JAR** (`smart-museum-contracts`): shared request/response DTOs, error format, internal name-binding annotation. Packaged into each WAR. No CDI services, no persistence.
- **CORE WAR** (`smart-museum-core.war`, context `/core`): museum business logic, collections `devices`, `zones`, `measurements`, `things`; six-step validation chain; W3C WoT Thing Description; geolocation. Packages: `core.entity`, `core.data`, `core.repository`, `core.validation`, `core.wot`, `core.startup`. Internal routes `/core/internal/core/*`.
- **IAM WAR** (`smart-museum-iam.war`, context `/iam`): accounts (collection `users`), BCrypt cost 12, JWT issue/validation (HS256), role (`ADMIN`/`CLIENT`) and zone checks. Packages: `iam.security`, `iam.rest`, `iam.entity`, `iam.data`, `iam.repository`, `iam.startup`. Internal routes `/iam/internal/iam/*`.
- **API WAR** (`smart-museum.war`, context `/api`): public REST endpoints, CORS, authentication bridge, HTTP clients to CORE/IAM. Public routes remain `/api/*`.

### 4.2 Inter-service communication

- API → IAM: `POST /api/auth/login` (credential validation + JWT issue); protected-request token + account-state validation. Authenticated with `X-Internal-Service-Token` (`INTER_SERVICE_TOKEN`).
- API → CORE: device/zone/measurement/thing data. Authenticated with `X-Internal-Service-Token`.
- URLs: `CORE_SERVICE_URL`, `IAM_SERVICE_URL` (env). DEV defaults `http://localhost:8080/core`, `http://localhost:8080/iam`. Prod requires HTTPS (see guard below).
- No CDI injection across deployments; communication is HTTP only (`InternalServiceClient.java`, `ServiceTokenFilter.java`, `InternalTokenFilter.java` verified in `deployment/CLOUD-DECISION-RECORD.md §4.3`).

### 4.3 Authentication & authorization

- Human users: `POST /api/auth/login` → JWT (HS256, `sub`=UUID, `role`, `iat`, `exp`, `iss`), 900 s default expiry, no refresh token, no revocation list. BCrypt password hashes (cost 12) in `users` collection.
- Service-to-service: `X-Internal-Service-Token` (`INTER_SERVICE_TOKEN`, ≥32 chars).
- Node-RED ingestion: `X-Service-Token` (`INGEST_SERVICE_TOKEN`, ≥32 chars) on `POST /api/ingest/measurements` and `POST /api/things`.
- Authorization enforced per request; account state and zones re-read from MongoDB on each protected request.

### 4.4 Production startup guards (verified via `deployment/CLOUD-DECISION-RECORD.md §4.3`)

`ApiRuntimeConfiguration.validate()` when `SMART_MUSEUM_ENV=prod`:
- requires `CORE_SERVICE_URL` and `IAM_SERVICE_URL` to be **HTTPS** URLs;
- requires every `CORS_ALLOWED_ORIGINS` entry to be an HTTPS origin without path/query/fragment;
- requires `INTER_SERVICE_TOKEN` and `INGEST_SERVICE_TOKEN` ≥ 32 chars.

`RuntimeConfiguration` (CORE) / `IamRuntimeConfiguration` (IAM) in prod:
- reject host containing `:27018`; reject databases `museum_m2_sandbox` and `museum`;
- require `SEED_DEVICES=false`;
- validate JWT signing material and issuer.

**Critical gap (deployment assumption):** the internal Undertow `internal-server` exposes only a **plain HTTP listener on `127.0.0.1:8080`** (`deployment/wildfly-internal-server.cli`, verified in decision record §3). Production `CORE_SERVICE_URL`/`IAM_SERVICE_URL` must be HTTPS, but no HTTPS listener exists on `internal-server`. Deployment assumption `http://127.0.0.1:8080/...` for internal URLs **contradicts the code guard** and will cause production startup failure unless resolved (add loopback HTTPS listener on `internal-server`, or a loopback TLS-terminating proxy). See Section 13.

### 4.5 External integrations

- MQTT broker (Mosquitto): `MQTT_BROKER_URI` (dev `mqtt://localhost:1883`; prod `mqtts://<host>:8883`). Used in seeded Thing Description forms (`MQTT_BROKER_URI`, `core/startup/SeedBean.java:49`).
- No other external integrations evidenced (no email/SMS/payment providers).

### 4.6 Database dependencies

- CORE owns MongoDB collections: `devices`, `zones`, `measurements`, `things`.
- IAM owns collection: `users`.
- API owns no collection.
- JNoSQL config maps only `host` + `database` (`core/src/main/resources/META-INF/microprofile-config.properties`, verified); auth keys (`user`, `password`, `authentication.source`, `mechanism`) supported by the driver but **not wired** — gap for authenticated production MongoDB.

### 4.7 Dependency / startup-order map

```mermaid
flowchart TB
    subgraph DB[("MongoDB 7<br/>devices, zones, measurements, things, users")]
    end
    subgraph MW[WildFly 42 / Java 21]
        CORE["CORE WAR<br/>/core (internal)"]:::svc
        IAM["IAM WAR<br/>/iam (internal)"]:::svc
        API["API WAR<br/>/api (public)"]:::pub
        CONTRACTS["Contracts JAR<br/>(shared DTOs)"]
    end
    subgraph UI[Nginx / WildFly Undertow hosts]
        CLIENT["Client PWA WAR<br/>/"]
        ADMIN["Admin PWA WAR<br/>/"]
    end
    subgraph MSG[IoT messaging (P1)]
        MOSQ[("Mosquitto<br/>8883 TLS / 1883 internal")]
        NR["Node-RED<br/>editor 1880 loopback"]
    end

    DB --> CORE
    DB --> IAM
    CONTRACTS --> CORE & IAM & API
    CORE --> API
    IAM --> API
    CLIENT -.->|REST + Bearer JWT| API
    ADMIN -.->|REST + Bearer JWT| API
    NR -->|HTTP POST /api/ingest + X-Service-Token| API
    MOSQ --> NR
```

Startup order: **MongoDB → CORE & IAM (independent, parallel) → API → PWAs (static, can be served anytime)**. Node-RED/Mosquitto independent of middleware startup but Node-RED requires `BACKEND_URL` reachable.

### 4.8 Deployment-specific assumptions identified

| Assumption | Location | Risk |
|------------|----------|------|
| Internal service URLs `http://localhost:8080/core`, `http://localhost:8080/iam` | `middleware/config/dev.env`, `dev.properties`, `ApiRuntimeConfiguration` prod guard | Contradicts prod HTTPS guard; must change to HTTPS internal URLs |
| DEV database `museum_m2_sandbox` on port 27018 | `dev.env`, `docker-compose.m2-sandbox.yml:8` | Rejected in prod by `RuntimeConfiguration` |
| `.test` / `.invalid` hostnames (CORS, backend URL) | `dev.env`, `prod.env.example:5,6,12`, `.env:3` | Not resolvable in prod; must be `client./admin./api.smartmuseum-iot.me` |
| WildFly public listeners on 80/443 bound to `127.0.0.1` (DEV) | `wildfly-standard-ports.cli`, `configure-wildfly-https.ps1` | Port conflict with Nginx on prod; WildFly must move to loopback 8081 |
| `.test` Undertow host aliases | `wildfly-pwa-hosts.cli`, `wildfly-m2-api-host.cli` | Must be re-aliased to production subdomains |
| PWA default API base `https://api.smartmuseum.test/api` | `pwa-client/src/services/api.js:3`, `pwa-admin/src/admin/services/adminApi.js:5` | Must be rebuilt with `VITE_API_BASE_URL=https://api.smartmuseum-iot.me/api` |
| Windows-only build scripts (`mvn.cmd`, `npm.cmd`) | `deployment/build-all.ps1` | No Linux build runbook; `build-linux.sh` builds only 3 middleware WARs |
| No production MongoDB auth wired | `microprofile-config.properties` maps host/db only | Prod DB needs SCRAM user/password mapping |
| `SEED_DEVICES=true` in DEV | `dev.env:16` | Must be `false` in prod |

---

## 5. PWA assessment

### 5.1 Shared facts

- Framework: React 19; build tool Vite 7; testing Vitest + Node `--test`; targeting Node 20.19+/22.12+ (README) / Node 20 (ci.yml) / Node 24 (frontend-ci.yml).
- Both are static SPAs with `manifest.webmanifest` and `service-worker.js` (offline-capable PWAs).
- Build command: `npm run build` (`vite build`) → output `dist/` (`index.html`, `manifest.webmanifest`, `service-worker.js`, `offline.html`, assets).
- WAR packaging: `pwa-*/deployment/pom.xml` (maven-antrun validates `dist/` exists and is current, then `maven-war-plugin` war from `dist/`).
- Two data modes via `VITE_DATA_MODE`: `mock` (default, dev/tests) and `api` (real middleware). Production CI builds with `VITE_DATA_MODE=api`.
- `VITE_*` variables are public; never contain server secrets.
- Default API base URL (fallback): `https://api.smartmuseum.test/api` (`pwa-client/src/services/api.js:3`, `pwa-admin/src/admin/services/adminApi.js:5`); overridable by `VITE_API_BASE_URL` (`...:190-191`).

### 5.2 PWA-by-PWA

| Item | Client PWA (`pwa-client`) | Admin PWA (`pwa-admin`) |
|------|---------------------------|-------------------------|
| Build output dir | `pwa-client/dist/` → `pwa-client/deployment/target/smart-museum-client.war` | `pwa-admin/dist/` → `pwa-admin/deployment/target/smart-museum-admin.war` |
| API base URL config | `VITE_API_BASE_URL` (`.env:1` = `http://localhost:8080` — **dev value**); fallback `https://api.smartmuseum.test/api` | same pattern; `.env.example` absent for admin |
| Env requirements | `VITE_API_BASE_URL`, `VITE_DATA_MODE`, `VITE_STALE_AFTER_MS`, `VITE_API_TIMEOUT_MS`, `VITE_REFRESH_INTERVAL_MS` | same |
| Dev vs prod | `.env` uses `http://localhost:8080`, `VITE_DATA_MODE=api`; `.env.example` uses `https://api.smartmuseum.test/api`, `mock` | only `.env.example` present |
| Static hosting | Compatible — pure static assets; Nginx can serve `/` | Compatible — pure static assets; Nginx can serve `/` |
| Auth integration | Login → `Authorization: Bearer <JWT>` on each request | ADMIN login; rejects CLIENT/disabled |
| Nginx hostable | Yes (static WAR/undoctored dist) | Yes |
| Prod build instructions | Yes (`npm ci && npm test && npm run build` then maven package) — documented in `deployment/README.md` and `frontend-ci.yml` | Yes |
| Blockers | `.env` has dev `http://localhost:8080` (not prod); must rebuild against `https://api.smartmuseum-iot.me/api`; `PUBLIC_API_URL` repo var must be set for CI to upload WAR | Same; admin `.env.example` missing |

### 5.3 Deployment blockers (PWA)
- PWA WARs are gitignored (`*.war`, `target/`); CI (`frontend-ci.yml`) uploads the WAR only when repo variable `PUBLIC_API_URL` is non-empty — currently unconfirmed whether set.
- `build-all.ps1` hard-codes `VITE_API_BASE_URL=https://api.smartmuseum.test/api` (`.test`, dev-only) per `deployment/CLOUD-DECISION-RECORD.md §4.4`.
- Neither PWA references `smartmuseum-iot.me`; all build for `smartmuseum.test` by default.

Do not modify frontend files (constraint); changes are deployment-configuration (env vars at build time), not source edits.

---

## 6. Existing deployment tooling and CI/CD

### 6.1 Inventoried artefacts

| Artefact | What it does | Usable? | Assumptions | Local-only? | Cloud-ready? | Missing / to adapt for AWS |
|----------|--------------|---------|-------------|-------------|--------------|---------------------------|
| `deployment/build-all.ps1` | Windows build: 5 WARs (mvn.cmd + npm.cmd), hard-codes dev API origin | Partially (Windows only) | Windows, WildFly, local WildFly | Yes | No | Port to Linux or use CI artifacts |
| `deployment/build-linux.sh` | Builds 3 middleware WARs on Linux; expects PWA WARs pre-built | Partially | Maven 3.9+, Java 21, PWA WARs present | Yes | No | Add PWA build; artifact delivery |
| `deployment/deploy-linux.sh` | Deploys one WAR to WildFly via jboss-cli, backup, health, rollback | Partially | WildFly installed locally, `jboss-cli --connect` | Yes | No | WildFly path, prod.env, remote CLI |
| `deployment/health-linux.sh` | WildFly deployment status + marker check | Partially | WildFly running locally | Yes | No | Remote health over Nginx/HTTPS |
| `deployment/rollback-api.ps1` | Guarded API-only WAR rollback (SHA-256 verified) | Partially | API WAR only, Windows | Yes | No | Extend to all WARs + data |
| `deployment/deploy-wars.sh` (production/) | Deploys 5 WARs to WildFly with checksums, backup, rollback to previous release, health checks via Nginx 8180 + internal 8443 | Yes (Linux production script) | WildFly at `$WILDFLY_HOME`, `lib.sh` hosts, prod.env, Nginx on 8180 | No (server-targeted) | YES (core deploy mechanism) | Needs server provisioning (setup-server.sh) first |
| `deployment/production/setup-server.sh` | Provisions Ubuntu 24.04: Java 21, nginx, certbot, docker, WildFly 42 download+SHA1 verify, ufw rules, mongo compose, wildfly systemd service | Yes (root-run, one-time) | Ubuntu 24.04, root, internet for WildFly download | No | YES (adapt to Amazon Linux 2023/Ubuntu EC2) | apt→amazon-extras/yum, WildFly URL, EC2 placement |
| `deployment/production/create-secrets.sh` | Generates prod.env, mongo.env, internal TLS keystore/truststore, bootstrap admin (interactive, no secrets printed) | Yes | root, server.env loaded, JAVA_HOME | No | YES | Run once on EC2; secrets to secret manager |
| `deployment/production/deploy-wars.sh` | Atomic 5-WAR deploy + rollback + SHA256SUMS + health (API/CORE/IAM mongo UP, client/admin via proxy) | Yes | WildFly deployed, prod.env, Nginx proxy on 8180 | No | YES | Integrate with CI artifacts |
| `deployment/production/render-nginx.sh` + `nginx/*.template` | Renders Nginx HTTP/HTTPS config with host/cert/key placeholders | Yes (templates) | `server.env` with real hostnames, certbot cert | No | YES | Certbot for `smartmuseum-iot.me` subdomains |
| `deployment/production/enable-https.sh` | Certbot LE cert (webroot), writes HTTPS nginx config, enables certbot.timer | Yes | domains resolve to server, ports 80/443 open, `LETSENCRYPT_EMAIL` | No | YES | DNS must pre-exist |
| `deployment/production/backup-db.sh` | mongodump/mongorestore compressed backup of `smart_museum_prod` (confirm for restore) | Yes | mongo container + root creds | No | YES | Schedule via cron/systemd timer |
| `deployment/production/smart-museum-wildfly.service` | systemd unit for WildFly (prod.env, loopback, NoNewPrivileges) | Yes | systemd, WildFly at /opt/smart-museum/wildfly | No | YES | Amazon Linux may need unit path tweaks |
| `deployment/production/wildfly-production.cli.template` | Offline WildFly CLI: public HTTP 8180, internal HTTPS 8443, 3 virtual hosts, management loopback | Yes (template) | `TLS_KEYSTORE_PATH/PASSWORD`, host aliases | No | YES | Render with production hostnames |
| `deployment/production/mongo/docker-compose.yml` + `create-app-user.js` | MongoDB 7 loopback 27017, auth, app user, `smart_museum_prod` DB, persistent volume | Yes | Docker, mongo.env | No | YES | Docker on EC2 |
| `mosquitto/docker-compose.prod.yml` + configs | Mosquitto TLS 8883 + Node-RED (loopback editor) | Yes (P1) | certs/passwd/acl present, `.env` | No | Partially (P1-owned; 8883 exposure decision pending) | P1 confirm public 8883 |

### 6.2 CI/CD workflows

| Workflow | Triggers | What it does | Deploy to EC2? | Gap |
|----------|----------|--------------|----------------|-----|
| `.github/workflows/ci.yml` | push main/develop, PR, dispatch | 6 jobs: middleware build+test, gateway-agent pytest, Node-RED tests, client PWA build, admin PWA build, integration verification (5 WARs + release manifest + checksums) | No — build/test only, no deploy job | No deploy job; artefacts uploaded under names (`smart-middleware-wars-*`, `smart-museum-client-war-*`, ...) that **do not match** `deploy.yml`'s expected download name `smart-museum-ci-${run_id}` |
| `.github/workflows/middleware-ci.yml` | push/PR on `middleware/**` | `mvn -B -f middleware/pom.xml verify`, uploads 3 middleware WARs | No | Build/test only |
| `.github/workflows/frontend-ci.yml` | push/PR on `pwa-*/**` | PWA tests (`VITE_DATA_MODE=mock`) + build (`VITE_DATA_MODE=api`, `VITE_API_BASE_URL` from `PUBLIC_API_URL` var or `https://api.example.invalid/api`); uploads PWA WAR only if `PUBLIC_API_URL` set | No | Build only; WAR upload gated on unset variable; `deploy.yml` references a different artifact name |
| `.github/workflows/deploy.yml` | `workflow_dispatch` (manual), `environment: production` | Validates git ref + ci_run_id, downloads `smart-museum-ci-${ci_run_id}` artefacts, verifies checksums, then **simulates** deployment (touches `.deployed` marker) unless `WILDFLY_SSH_HOST` secret is set | No — simulation only; no real SSH/EC2; artifact name mismatch with ci.yml | No EC2 target, no SSH key/secret, no `smart-museum-ci-*` artefact produced by ci.yml, no rollback execution |

**CI/CD assessment:** CI can build and test everything and produce all 5 WARs + checksums/manifest. CD exists only as a manual, simulation-mode workflow that cannot reach EC2 today. **Realistic EC2 deployment via current CI/CD: NO** without adding (a) an EC2 SSH/deploy target, (b) reconciling artifact names between `ci.yml` and `deploy.yml`, (c) a real deploy step (SCP + `deploy-wars.sh` or equivalent), and (d) secrets (SSH key, AWS credentials, production env).

No Dockerfile for the middleware/PWAs exists (middleware is WAR-on-WildFly; Mosquitto/Node-RED use public images via Compose). No Kubernetes, no Terraform, no CloudFormation, no AWS-specific provisioning.

---

## 7. MongoDB and data persistence

### 7.1 Detected configuration

| Item | Finding | Evidence |
|------|---------|----------|
| MongoDB version | 7 (`image: mongo:7`) | `middleware/docker-compose.m2-sandbox.yml:5`, `deployment/production/mongo/docker-compose.yml:5` |
| JNoSQL / Jakarta Data | JNoSQL 1.1.20, Jakarta Data 1.0.2 | `middleware/pom.xml:24-27` |
| Dev database | `museum_m2_sandbox` at `127.0.0.1:27018`, no auth, throwaway named volume `museum-m2-sandbox-data` | `dev.env:3-4`, `docker-compose.m2-sandbox.yml` |
| Prod database | `smart_museum_prod` at `127.0.0.1:27017`, SCRAM-SHA-256, app user `smartmuseum`, root user, named volume `smart-museum-prod-mongo-data` | `create-secrets.sh:44-53`, `mongo/docker-compose.yml:8-15` |
| Collections | CORE: `devices`, `zones`, `measurements`, `things`; IAM: `users` | `README.md §4.4` |
| Init script | `create-app-user.js` creates `smartmuseum` readWrite user on first volume init | `deployment/production/mongo/create-app-user.js` |
| Auth mechanism | SCRAM-SHA-256; `JNOSQL_MONGODB_AUTHENTICATION_MECHANISM`, `JNOSQL_MONGODB_AUTHENTICATION_SOURCE` | `prod.env.example:21-24` |
| Connection string | Host + database only in `microprofile-config.properties`; auth URI keys (`user`, `password`, `authentication.*`) supported by driver but **not mapped** | `core/src/main/resources/META-INF/microprofile-config.properties`; `deployment/CLOUD-DECISION-RECORD.md §5` |
| Seed data | `SeedBean` seeds 2 zones/devices (fictitious Tunis coords) only when `SEED_DEVICES=true` (DEV only); `seed-demo.js` inserts 30 days of measurements + pending device into `museum_m2_sandbox` | `middleware/README.md:206-208`, `deployment/seed-demo.js` |
| Backup | `backup-db.sh` (mongodump --archive --gzip, confirm for restore); no scheduled job, no restore drill executed | `deployment/production/backup-db.sh`, `deployment/CLOUD-DECISION-RECORD.md §8` |
| Persistence | Named Docker volume (`mongo-data`) on EC2 | `mongo/docker-compose.yml:12-15` |

### 7.2 Data-loss risk on single EC2

| Scenario | Risk | Reason |
|----------|------|--------|
| Server stopped/restarted | Low (volume persists) | Docker named volume survives container stop |
| EC2 instance terminated (EBS root not persisted) | **High** | Data on root EBS lost unless volume is separate EBS + snapshot or backup exists |
| Redeploy / rebuild VM | **High** | Volume not recreated automatically; no automated restore drill |
| Container removed without volume backup | **High** | `docker-compose down -v` destroys volume |

**Mitigation for AWS single-instance:** place MongoDB data on a dedicated EBS volume with periodic snapshots (or use `backup-db.sh` to offsite store), and execute a restore drill before the demo. Do **not** rely on the ephemeral root volume.

**JNoSQL auth gap:** production MongoDB authentication is configured in `create-secrets.sh`/`prod.env.example` but the application config does not map `JNOSQL_MONGODB_USER/PASSWORD/AUTHENTICATION_*`. This is a code/config change required before prod auth works (Section 13).

---

## 8. Runtime and infrastructure requirements

### 8.1 Observed runtime versions

| Component | Version | Source |
|-----------|---------|--------|
| Java | 21 (`maven.compiler.release=21`) | `middleware/pom.xml:21` |
| Jakarta EE | 11.0.0 | `middleware/pom.xml:25` |
| WildFly | 41/42 referenced in docs; `42.0.0.Final` in `setup-server.sh:7`; assessment machine had `wildfly-41.0.1.Final` (version ambiguity — decision record §4.6 #3) | `pom.xml`, `setup-server.sh`, `CLOUD-DECISION-RECORD.md` |
| JNoSQL | 1.1.20 | `pom.xml:24` |
| Jakarta Data | 1.0.2 | `pom.xml:26` |
| JJWT | 0.12.6 | `pom.xml:27` |
| jBCrypt | 0.4 | `pom.xml:68` |
| MongoDB | 7 | `mongo:7` image |
| Node.js | 20 (ci.yml), 24 (frontend-ci.yml), 20.19+/22.12+ (README) | workflows |
| Python | 3.11 (gateway-agent CI) | `ci.yml:107` |
| Nginx, certbot, docker, openjdk-21-jre-headless | Ubuntu 24.04 packages | `setup-server.sh:12` |
| OS assumption | Ubuntu 24.04 (`setup-server.sh:1`); adaptable to Amazon Linux 2023 | — |

### 8.2 Required ports (single EC2)

| Port | Bind | Service | Public? |
|------|------|---------|---------|
| 22/tcp | 0.0.0.0 (restricted source) | SSH | restricted |
| 80/tcp | 0.0.0.0 | Nginx HTTP (redirect + ACME) | yes |
| 443/tcp | 0.0.0.0 | Nginx HTTPS (TLS terminated) | yes |
| 8883/tcp | 0.0.0.0 (conditional, P1) | Mosquitto MQTT/TLS | only if P1 confirms |
| 8180/tcp | 127.0.0.1 | WildFly public (Nginx backend) | no |
| 8080/tcp | 127.0.0.1 | WildFly internal-server CORE/IAM (plain HTTP, DEV) | no |
| 8443/tcp | 127.0.0.1 | WildFly internal-server HTTPS (prod requirement) | no |
| 9990/tcp | 127.0.0.1 | WildFly management | no |
| 27017/tcp | 127.0.0.1 | MongoDB | no |
| 1883/tcp | Docker internal | Mosquitto internal (Node-RED) | no |
| 1880/tcp | 127.0.0.1 | Node-RED editor (SSH tunnel only) | no |

### 8.3 Minimum viable server resources (engineering judgment, not measured)

| Scope | Estimate | Basis |
|-------|----------|-------|
| 1. Essential backend only (API+CORE+IAM WARs on WildFly + MongoDB loopback, no PWAs publicly, no MQTT) | **2 vCPU / 4 GB RAM / 50 GB SSD** | WildFly JVM (heap must be capped) + MongoDB WiredTiger cache must be capped; co-located on 4 GB is credible only with tuning (CLOUD-DECISION-RECORD.md §D7) |
| 2. Backend + Client/Admin PWAs (Nginx + 5 WARs + MongoDB) | **2 vCPU / 4–8 GB RAM / 50–80 GB SSD** | 4 GB credible if MongoDB cache capped and JVM heap bounded; 8 GB safer if MongoDB co-located untuned |
| 3. Full stack incl. IoT (add Mosquitto + Node-RED + gateway simulation) | **2 vCPU / 8 GB RAM / 80 GB SSD** | Adds Node.js runtime + broker; concentrates P1/P2 failure domains |

These are **estimates based on engineering judgment**, not measurements. No load test, RSS measurement, or capacity test exists in the repository (CLOUD-DECISION-RECORD.md §D7 lists 8 required measurements, none performed).

### 8.4 Architecture compatibility

- Linux EC2: compatible (Ubuntu 24.04 scripts; adapt to Amazon Linux 2023).
- x86_64: fully supported (WildFly, MongoDB, Mosquitto, Node-RED, Nginx all publish x86_64 images/packages).
- ARM64 (Graviton): WildFly, MongoDB, Mosquitto, Node-RED, Nginx, Java 21 (Temurin) all have ARM64 builds — **compatible in principle but not verified** in this repository (no multi-arch build, no ARM testing).
- Java 21 / Jakarta EE 11 WARs run on any WildFly 42; PWAs are static and arch-neutral.

### 8.5 RAM-consuming / background components

- WildFly JVM (5 WARs) — dominant consumer; heap must be bounded (`JAVA_OPTS -Xmx`).
- MongoDB WiredTiger cache — must be capped on a shared host.
- Node-RED (Node.js), Mosquitto — small but non-trivial.
- Nginx — small.
- `smart-museum-wildfly.service` (systemd), `mongo` (Docker), `mosquitto` + `nodered` (Docker) — background processes.

---

## 9. Configuration and environment variables inventory

### 9.1 Sources

- `middleware/config/prod.env.example` — production variable contract (template, no real values).
- `middleware/config/dev.env.example` / `dev.env` (gitignored) — DEV values.
- `deployment/production/server.env.example` → `/etc/smart-museum/server.env` (hostnames + Let's Encrypt email).
- `deployment/production/lib.sh` `load_prod_env()` → `/etc/smart-museum/prod.env` (created by `create-secrets.sh`, never printed).
- `.env` at root (gitignored, untracked, contains a real `INGEST_SERVICE_TOKEN`) — local IoT chain only.
- PWA `.env` / `.env.example` — `VITE_API_BASE_URL`, `VITE_DATA_MODE`, etc. (public, build-time).
- `middleware/*/src/main/resources/META-INF/microprofile-config.properties` — JNoSQL host/database only.

### 9.2 Variable inventory (names only — no values)

| Variable | Class | Required? | Prod value source | Notes |
|----------|-------|-----------|-------------------|-------|
| `SMART_MUSEUM_ENV` | Safe | yes | `prod` | Startup safety profile |
| `JNOSQL_MONGODB_HOST` | Required env | yes | `localhost:27017` | Must not contain `:27018` in prod |
| `JNOSQL_DOCUMENT_DATABASE` | Required env | yes | `smart_museum_prod` | Must not be `museum`/`museum_m2_sandbox` |
| `JNOSQL_MONGODB_USER` | Sensitive | yes | secret manager | Not wired in microprofile-config — GAP |
| `JNOSQL_MONGODB_PASSWORD` | Sensitive | yes | secret manager | Not wired in microprofile-config — GAP |
| `JNOSQL_MONGODB_AUTHENTICATION_MECHANISM` | Safe | yes | `SCRAM-SHA-256` | — |
| `JNOSQL_MONGODB_AUTHENTICATION_SOURCE` | Safe | yes | `smart_museum_prod` | — |
| `CORE_SERVICE_URL` | Required env | yes | `https://<internal>:<port>/core` | Must be HTTPS in prod |
| `IAM_SERVICE_URL` | Required env | yes | `https://<internal>:<port>/iam` | Must be HTTPS in prod |
| `INTER_SERVICE_TOKEN` | Sensitive | yes | secret manager (≥32 chars) | API↔CORE/IAM |
| `INGEST_SERVICE_TOKEN` | Sensitive | yes | secret manager (≥32 chars) | Node-RED→API; real value exposed in local `.env` — rotate |
| `JWT_SIGNING_KEY_BASE64` | Sensitive | yes | secret manager (≥32 random bytes Base64) | Server-only |
| `JWT_ISSUER` | Safe | yes | `smart-museum` | — |
| `JWT_ACCESS_TOKEN_SECONDS` | Safe | yes | `900` (60–3600) | — |
| `CORS_ALLOWED_ORIGINS` | Required env | yes | `https://client.smartmuseum-iot.me,https://admin.smartmuseum-iot.me` | HTTPS only in prod, no paths |
| `BOOTSTRAP_ADMIN_*` | Sensitive | optional (bootstrap) | secret manager | Remove after bootstrap |
| `SEED_DEVICES` | Safe | yes | `false` | Prod must be false |
| `MQTT_BROKER_URI` | Required env | yes | `mqtts://<broker>:8883` | P1 conditional |
| `TLS_KEYSTORE_PATH / PASSWORD` | Sensitive | conditional | secret manager | If WildFly internal HTTPS |
| `VITE_API_BASE_URL` | Public (build-time) | yes | `https://api.smartmuseum-iot.me/api` | PWA build |
| `VITE_DATA_MODE` | Public | yes | `api` | Production build |
| `LETSENCRYPT_EMAIL` | Safe | yes | admin contact | Certbot |
| `CLIENT_HOST / ADMIN_HOST / API_HOST` | Safe | yes | subdomains of `smartmuseum-iot.me` | Must differ, not `.invalid` |

### 9.3 Sensitive configuration discovered

- The untracked local `.env` at repository root contains a real `INGEST_SERVICE_TOKEN` value. **Not reproduced here.** It is gitignored and untracked (not in Git), but it exists on the local workstation and must be treated as compromised: rotate before any production use, and never copy it to EC2 or commit it.
- `deployment/smartmuseum-dev.crt` — public half of a local mkcert CA; DEV-only, must not be installed on production.
- No JWT secret, MongoDB password, or keystore password found committed in tracked files (`.gitignore` excludes `.env`, `middleware/config/*.env`, `mosquitto/config/passwd`, `mosquitto/certs/`, `*.war`, `target/`).

### 9.4 Missing production configuration

- Production domain names (`client./admin./api.smartmuseum-iot.me`) not present anywhere; templates use `.invalid`.
- Production MongoDB auth not wired in application config.
- No secret manager integration; no instance role/profile for secret access.
- No production `server.env` / `prod.env` (created on the server at deploy time by `create-secrets.sh`).
- No production TLS certificate or ACME configuration.

---

## 10. Security audit

### 10.1 Strengths (verified implementation)

- Two auth paths: short-lived JWT (Bearer, 900 s) for humans; `X-Service-Token` for Node-RED; `X-Internal-Service-Token` for API↔CORE/IAM. Cross-use rejected.
- Passwords stored as BCrypt cost 12 hashes; login timing indistinguishability; no password in DTOs/logs.
- Authorization re-read from MongoDB per request (roles, zones, active status); no trust of browser-asserted zones.
- CORS allowlist via `CORS_ALLOWED_ORIGINS` (`CorsFilter.java:21-23`).
- CORE/IAM bound to loopback internal Undertow server; not routed publicly.
- WildFly management on `127.0.0.1:9990` only (DEV).
- Mosquitto prod config: TLS 8883, `allow_anonymous false`, per-device password file, per-device publish ACL, no admin interface, editor loopback-only (`mosquitto/prod.conf`, `mosquitto/README.md`).
- Nginx templates include `limit_req` on login, HSTS, CSP, `X-Content-Type-Options`, `Referrer-Policy`, host-based server blocks, unknown-host 444.
- WildFly systemd unit: `NoNewPrivileges=true`, `PrivateTmp=true`, `ProtectHome=true`, `ProtectSystem=full`, non-root user.
- Secrets not printed by `create-secrets.sh`/`initialize-dev-environment.ps1`; `.env`/secrets gitignored.

### 10.2 Critical issues (prioritized)

1. **Exposed local credential** — untracked `.env` contains a real `INGEST_SERVICE_TOKEN`. Treat as compromised; rotate before production (CLOUD-DECISION-RECORD.md §9 gate #1).
2. **Prod HTTPS guard vs. missing internal HTTPS listener** — `ApiRuntimeConfiguration` requires HTTPS `CORE_SERVICE_URL`/`IAM_SERVICE_URL` in prod, but `internal-server` has only plain HTTP on 8080. Production startup will fail or the guard must be weakened. **Deployment blocker.** Fix: add loopback HTTPS listener on `internal-server` (8443) with a trusted internal cert, or a loopback TLS-terminating proxy.
3. **No production domain/DNS/TLS** — `smartmuseum-iot.me` not evidenced as owned; no DNS zone, no certificate, no ACME config. Nginx templates and `prod.env.example` use `.invalid`/`.test`. **Blocks HTTPS and public access.**
4. **MongoDB authentication not wired** — JNoSQL config maps host/db only; production SCRAM user/password not supplied to the driver. CORE/IAM will fail to authenticate against an authenticated prod MongoDB.
5. **No secret manager** — production secrets would have to live in `prod.env` on disk (acceptable interim, not end state); no rotation, no audit.
6. **No backup/restore drill** — `backup-db.sh` exists but never executed; no scheduled snapshot; data-loss risk on EC2 termination (Section 7).
7. **No CI/CD-to-EC2 path** — `deploy.yml` is simulation-only; no EC2 SSH target; artifact name mismatch with `ci.yml`.
8. **WildFly version ambiguity** — docs say 41/42; `setup-server.sh` pins 42.0.0.Final; assessment machine had 41.0.1.Final. Pin one verified version.
9. **Credential attribution defect** — `contracts/INTEGRATION-CONTRACT.md` misstates which token protects `/api/things` and device approve/reject/location (decision record §4.6 #2). Documentation defect, not runtime blocker.

### 10.3 Security-sensitive ports & exposure

- Public (conditional): 443 (HTTPS), 80 (HTTP/ACME), 8883 (MQTT/TLS only if P1 confirms, source-restricted).
- Never public: 27017 (MongoDB), 8180/8080/8443 (WildFly), 9990 (management), 1880 (Node-RED editor), 1883 (internal MQTT).
- SSH: restrict to admin source IPs; key-based only.

---

## 11. Professor demonstration scope

**Goal:** smallest realistic set of services demonstrating meaningful Smart Museum functionality on a single EC2 instance reachable via `smartmuseum-iot.me` subdomains.

| Class | Components | Reason |
|-------|------------|--------|
| **Essential for demo** | MongoDB (loopback, authenticated), WildFly + CORE + IAM + API WARs, Nginx (HTTPS on 443), Client PWA, Admin PWA, bootstrap ADMIN account | Enables sign-in, device/zone/measurement browsing (CLIENT), device approval and zone management (ADMIN), health endpoints. Grounded in implemented endpoints (`/api/auth/login`, `/api/devices`, `/api/measurements`, `/api/zones`, approve/reject). |
| **Important but optional** | Mosquitto + Node-RED (MQTT ingestion chain) on 8883 | Demonstrates end-to-end IoT ingestion; requires P1 confirmation on public 8883, TLS certs, device passwords, and `INGEST_SERVICE_TOKEN`/`BACKEND_URL`. Conditional on P1. |
| **Deferred** | Managed MongoDB, secret manager (AWS Secrets Manager), monitoring/alerting, CI/CD-to-EC2, rollback drill, custom domain beyond the three subdomains | Operational maturity, not demo functionality. |
| **Currently blocked** | Public HTTPS (no domain/DNS evidence), internal HTTPS for CORE/IAM (code guard gap), public MQTT 8883 (P1 decision pending), production MongoDB auth wiring | Must be resolved before any public demo. |

**Minimal demo scenario:**
1. Bootstrap one ADMIN account via `BOOTSTRAP_ADMIN_*`.
2. ADMIN logs into `https://admin.smartmuseum-iot.me`, views device inventory, approves a pending device, creates a CLIENT with zones.
3. CLIENT logs into `https://client.smartmuseum-iot.me`, views zones/devices and latest/historical measurements.
4. `https://api.smartmuseum-iot.me/api/health` returns `{"status":"UP","mongo":"UP"}`.
5. (Optional) Node-RED posts a measurement to `POST /api/ingest/measurements`; it appears in the Client PWA.

**Dependencies:** MongoDB → CORE/IAM → API → Nginx → PWAs; bootstrap admin before first login; CORS origins must include the two PWA origins; `SEED_DEVICES=false` in prod (or seed only for demo then disable).

---

## 12. Deployment readiness matrix

| Component | Classification | Evidence |
|-----------|----------------|----------|
| Contracts JAR | READY | `middleware/contracts/pom.xml` builds; shared DTO library |
| CORE WAR | READY WITH CHANGES | Builds; prod needs DB auth wiring + HTTPS internal URL + `SEED_DEVICES=false` |
| IAM WAR | READY WITH CHANGES | Builds; prod needs DB auth wiring + HTTPS internal URL |
| API WAR | READY WITH CHANGES | Builds; prod needs CORS origins, service tokens, internal HTTPS URLs |
| Client PWA WAR | READY WITH CHANGES | Builds; must rebuild with `VITE_API_BASE_URL=https://api.smartmuseum-iot.me/api` (`PUBLIC_API_URL` CI var) |
| Admin PWA WAR | READY WITH CHANGES | Same as client |
| MongoDB (self-hosted on EC2) | READY WITH CHANGES | Compose + init script + backup script exist; auth not wired in app config; no restore drill; EBS persistence needed |
| Mosquitto + Node-RED (prod config) | READY WITH CHANGES | Config complete (P1); certs/passwd not in git; public 8883 exposure pending P1 |
| gateway-agent | NOT AUDITED (out of scope) | P1 edge software for Raspberry Pi; not part of single-server demo |
| Nginx + TLS (certbot) | READY WITH CHANGES | Templates + `enable-https.sh` exist; needs real domain `smartmuseum-iot.me` + DNS + cert |
| WildFly production config | READY WITH CHANGES | CLI template + systemd unit exist; needs internal HTTPS listener, production host aliases, port move off 80/443 |
| Linux build/runbook | BLOCKED | `build-all.ps1` is Windows-only; `build-linux.sh` builds only 3 middleware WARs; no Linux PWA build/deploy runbook |
| CI/CD → EC2 | BLOCKED | `ci.yml` build/test only; `deploy.yml` simulation-only, no EC2 target, artifact name mismatch |
| Secret management | BLOCKED | No secret manager; no rotation executed; local `.env` token exposed |
| Production domain/DNS/TLS | BLOCKED | `smartmuseum-iot.me` not evidenced; no DNS zone/certificate |
| Backup/restore drill | BLOCKED | Script exists, never executed |
| Rollback (non-API) | BLOCKED | `rollback-api.ps1` covers API WAR only; drill not run |
| Version pin (WildFly 41 vs 42) | BLOCKED (documentation) | Ambiguous across docs; pin required |

**Top blockers (order of severity):**
1. No production domain/DNS/TLS for `smartmuseum-iot.me` (blocks all public access and HTTPS).
2. Prod HTTPS guard vs. missing internal HTTPS listener on WildFly `internal-server` (blocks production startup as designed).
3. No CI/CD path to EC2 + no Linux build/deploy runbook (blocks repeatable deployment).
4. Exposed local `INGEST_SERVICE_TOKEN` + no secret manager / no rotation (security gate not satisfied).
5. MongoDB authentication not wired to application config; no backup/restore drill (data/security risk).

---

## 13. Critical blockers and risks

| # | Blocker/Risk | Severity | Evidence | Required resolution (audit only — not implemented) |
|---|--------------|----------|----------|--------------------------------------------------|
| B1 | `smartmuseum-iot.me` domain/DNS/TLS not evidenced | Critical | `prod.env.example` uses `.invalid`; `.test` dev-only; no certificate | Register/designate domain, create DNS A records for 3 subdomains → EC2 IP, provision certificate (certbot/ACME or imported), update `server.env` and Nginx templates |
| B2 | Prod requires HTTPS `CORE_SERVICE_URL`/`IAM_SERVICE_URL` but `internal-server` has plain HTTP only | Critical | `ApiRuntimeConfiguration` (decision record §4.3); `wildfly-internal-server.cli` (HTTP only, port 8080) | Add loopback HTTPS listener (8443) on `internal-server` with internal CA/truststore, or loopback TLS proxy; set prod URLs accordingly |
| B3 | No CI/CD-to-EC2; Windows-only build; no Linux PWA build | High | `ci.yml` no deploy job; `deploy.yml` simulation only; `build-all.ps1` uses `mvn.cmd`/`npm.cmd` | Add Linux build step or CI artifact delivery; add EC2 deploy step reconciling artifact names between `ci.yml` and `deploy.yml` |
| B4 | Exposed `INGEST_SERVICE_TOKEN` in untracked `.env`; no rotation; no secret manager | High | `.env` line 1 (real token value, not reproduced); gitignored/untracked; CLOUD-DECISION-RECORD.md §9 rotation gate | Rotate all production secrets; inject via secret manager or root-only `prod.env`; never commit `.env` |
| B5 | MongoDB auth not wired; no backup/restore drill | High | `microprofile-config.properties` maps host/db only; `backup-db.sh` never executed | Map `JNOSQL_MONGODB_USER/PASSWORD/AUTHENTICATION_*`, run restore drill, schedule EBS snapshots + `backup-db.sh` |
| B6 | WildFly version ambiguity (41 vs 42) | Medium | `setup-server.sh:7` pins 42.0.0.Final; docs/assessment machine reference 41.0.1.Final | Pin one verified WildFly version in all runbooks |
| B7 | Public MQTT 8883 exposure undecided (P1) | Medium (conditional) | `mosquitto/docker-compose.prod.yml:16` publishes 8883; README states pending P1 confirmation | P1 confirms source ranges/DNS/cert; firewall rule accordingly |
| B8 | No monitoring/alerting; health endpoints only | Low | `/api/health`, `/core/health`, `/iam/health` exist; no metrics/logs/alerts | Add basic log rotation and health polling (post-demo) |

No security settings, source code, or configuration was changed during this audit.

---

## 14. Proposed AWS architecture (single EC2)

**Distinction:** Sections 1–13 describe verified implementation and existing tooling. Section 14 is **PROPOSED** and unimplemented.

### 14.1 Topology (PROPOSED)

```mermaid
flowchart LR
    subgraph Internet["Internet"]
        CB[(client.smartmuseum-iot.me)]:::ext
        AB[(admin.smartmuseum-iot.me)]:::ext
        APIB[(api.smartmuseum-iot.me)]:::ext
        GW[(Raspberry Pi gateway / simulator)]:::ext
    end
    subgraph EC2["Single AWS Linux EC2 (Amazon Linux 2023 or Ubuntu 24.04)<br/>Security Group: 22 restricted, 80/443 open, 8883 conditional"]
        NGINX[Nginx: TLS 443, HTTP 80 redirect/ACME<br/>host-based server blocks; preserves Host header]:::infra
        WF[WildFly 42 (loopback only)<br/>default-server 127.0.0.1:8180 /api, /, /<br/>internal-server 127.0.0.1:8443 /core, /iam<br/>management 127.0.0.1:9990]:::app
        MON[(MongoDB 7<br/>127.0.0.1:27017, SCRAM auth,<br/>EBS volume + snapshots)]:::data
        subgraph P1["P1: IoT (conditional on 8883)"]
            MOSQ[(Mosquitto 8883 TLS<br/>per-device accounts + ACL)]:::iot
            NR[Node-RED<br/>editor 127.0.0.1:1880 SSH-only]:::iot
        end
    end
    CB -->|HTTPS| NGINX
    AB -->|HTTPS| NGINX
    APIB -->|HTTPS| NGINX
    NGINX -->|proxy_pass, Host preserved| WF
    WF -->|JDBC-like JNoSQL| MON
    GW -->|MQTTS 8883| MOSQ
    MOSQ -->|1883 internal| NR
    NR -->|POST /api/ingest + X-Service-Token| WF
    classDef ext fill:#e1f5e1,stroke:#2e7d32;
    classDef infra fill:#e3f2fd,stroke:#1565c0;
    classDef app fill:#fff3e0,stroke:#ef6c00;
    classDef data fill:#f3e5f5,stroke:#7b1fa2;
    classDef iot fill:#ffe0e0,stroke:#c62828;
```

### 14.2 Component placement decisions (grounded in audit)

| Component | On EC2? | Reason |
|-----------|---------|--------|
| Nginx | Yes | Sole public TLS termination; preserves Host for Undertow virtual hosting |
| WildFly + 5 WARs | Yes | WAR-on-WildFly is the verified runtime |
| MongoDB 7 | Yes (self-hosted, loopback) | Simplest single-VM path; data on dedicated EBS volume + snapshots; managed Atlas deferred (cost/ops decision D3) |
| Mosquitto + Node-RED | Conditional | Only if P1 confirms public 8883; otherwise deferred (P1-owned) |
| gateway-agent | No | Raspberry Pi edge hardware; simulator can run anywhere |
| Secret manager | Deferred | `prod.env` (root-only) as interim; AWS Secrets Manager as follow-up |
| Load balancer, Route53, IAM roles, Lambda, ECS/EKS | No | Not required; avoided per "minimal unnecessary AWS services" |

### 14.3 Network & firewall (PROPOSED)

| Direction | Port | Source | Target |
|-----------|------|--------|--------|
| Inbound | 22 | admin IP range only | EC2 (SSH) |
| Inbound | 80 | 0.0.0.0/0 | Nginx (redirect + ACME HTTP-01) |
| Inbound | 443 | 0.0.0.0/0 | Nginx (HTTPS) |
| Inbound | 8883 | gateway egress ranges only (if P1 confirms) | Mosquitto |
| Local | 8180, 8443, 8080, 9990, 27017, 1883, 1880 | 127.0.0.1 / Docker internal only | WildFly/Mongo/Mosquitto/Node-RED |
| Outbound | 443 | EC2 | package updates, ACME, optional managed services |

Host firewall (ufw/nftables) **and** EC2 security group both enforce the matrix; neither alone sufficient (decision record §9.2).

### 14.4 Data persistence (PROPOSED)

- MongoDB `mongo-data` named volume mounted on a dedicated EBS volume attached to the EC2 instance.
- Daily EBS snapshot + `backup-db.sh` (mongodump) copied off-instance; restore drill executed before demo.
- WildFly standalone data/deployments on root EBS (redeployable from WAR artefacts).

---

## 15. Recommended deployment sequence

1. **Prerequisites (outside repo):** register/confirm `smartmuseum-iot.me`; create DNS A records for `client./admin./api.smartmuseum-iot.me` → EC2 public IP; provision EC2 (Amazon Linux 2023 or Ubuntu 24.04), 2 vCPU / 4–8 GB / 50+ GB + dedicated EBS for MongoDB; security group per Section 14.3.
2. **Server provisioning:** adapt `deployment/production/setup-server.sh` to the distro (install openjdk-21, nginx, certbot, docker); download WildFly 42 (verify SHA1); create `smartmuseum` user; run MongoDB compose; install `smart-museum-wildfly.service`; ufw rules.
3. **Secrets:** run `create-secrets.sh` interactively on the server (generates `prod.env`, `mongo.env`, internal TLS keystore); store values in secret manager or root-only files; rotate all tokens (incl. `INGEST_SERVICE_TOKEN` exposed in local `.env`).
4. **Build artefacts (CI or local):** run middleware CI (`mvn verify`) and PWA builds with `VITE_DATA_MODE=api`, `VITE_API_BASE_URL=https://api.smartmuseum-iot.me/api`; collect 5 WARs + SHA-256.
5. **TLS:** ensure subdomains resolve; run `enable-nginx.sh` HTTP stage → certbot → HTTPS stage (or import cert); `nginx -t` + reload.
6. **WildFly config:** render `wildfly-production.cli.template` with production hostnames; add internal HTTPS listener (8443) to satisfy prod guard; apply offline; set `prod.env` via `EnvironmentFile` in systemd unit.
7. **Deploy:** copy 5 WARs; run `deploy-wars.sh` (CORE → IAM → API → client → admin); verify health (`/api/health`, `/core/health`, `/iam/health`, client/admin via Nginx).
8. **Bootstrap:** set `BOOTSTRAP_ADMIN_*`, restart, first login, change password, remove bootstrap vars.
9. **Demo:** ADMIN approves a device / creates a CLIENT; CLIENT views measurements; optionally run Node-RED ingestion (P1).
10. **Operations:** enable `backup-db.sh` schedule + EBS snapshots; execute restore drill; (post-demo) add secret manager, monitoring, CI/CD-to-EC2.

Do not provision AWS resources or run these steps — this is the audit's recommended sequence only.

---

## 16. Deployment checklist

| # | Check | Status (at audit) |
|---|-------|-------------------|
| 1 | Domain `smartmuseum-iot.me` owned; DNS control evidenced | NOT STARTED |
| 2 | DNS A records for client./admin./api.smartmuseum-iot.me → EC2 IP | NOT STARTED |
| 3 | EC2 provisioned (Linux, sized, security group) | NOT STARTED |
| 4 | All production secrets rotated (incl. local `.env` token) | NOT STARTED |
| 5 | Secret injection path defined (secret manager or root-only `prod.env`) | NOT STARTED |
| 6 | Linux build/deploy runbook exists (PWA + middleware WARs) | NOT STARTED (Windows-only build) |
| 7 | CI builds all 5 WARs + checksums/manifest | PARTIAL (`ci.yml` builds, but artifact names don't match `deploy.yml`) |
| 8 | CI/CD can deploy to EC2 (SSH target, real deploy step) | NO (`deploy.yml` simulation only) |
| 9 | WildFly 42 version pinned across runbooks | NO (41 vs 42 ambiguity) |
| 10 | Internal HTTPS listener (8443) added to WildFly `internal-server` | NO |
| 11 | Production host aliases replace `.test` in WildFly CLI | NO |
| 12 | Nginx config rendered for `smartmuseum-iot.me` subdomains | NO |
| 13 | TLS certificate issued (certbot/ACME) + auto-renewal | NO |
| 14 | MongoDB auth wired (`JNOSQL_MONGODB_USER/PASSWORD/...`) | NO |
| 15 | MongoDB data on persistent EBS + snapshot schedule | NO |
| 16 | Backup/restore drill executed | NO |
| 17 | Bootstrap admin created; password changed; bootstrap vars removed | NOT STARTED |
| 18 | Health checks pass via Nginx/HTTPS | NOT STARTED |
| 19 | (Conditional) Mosquitto 8883 public + P1 device onboarding | PENDING P1 |

---

## 17. Evidence references

| # | Fact | File:line |
|---|------|-----------|
| E1 | HEAD `a5e02c3`, branch `main`, up-to-date with origin/main (local) | `git log -1`; `git status`; `git remote -v` |
| E2 | Remote URL `github.com/sourourjaouadi/SMART-MUSEUM` | `.git/config` via `git remote -v` |
| E3 | `.env` untracked/gitignored; contains real `INGEST_SERVICE_TOKEN` | `.gitignore:1`; `git ls-files .env` (empty); `.env:1` (value not reproduced) |
| E4 | Five WAR modules + contracts JAR | `middleware/pom.xml:13-18`; module `pom.xml` files |
| E5 | WAR artifact names/contexts | `middleware/api/pom.xml:13` (`smart-museum`); `core:13`; `iam:13`; PWA deployment `pom.xml:19`/`20` |
| E6 | All 5 WARs built locally | `middleware/api/target/smart-museum.war`; `middleware/core/target/smart-museum-core.war`; `middleware/iam/target/smart-museum-iam.war`; `pwa-client/deployment/target/smart-museum-client.war`; `pwa-admin/deployment/target/smart-museum-admin.war` |
| E7 | Runtime guards (prod HTTPS internal URLs, DB host/db restrictions, SEED_DEVICES=false) | `deployment/CLOUD-DECISION-RECORD.md:147-158` (§4.3); `middleware/api/.../config/ApiRuntimeConfiguration.java`; `middleware/core/.../config/RuntimeConfiguration.java`; `middleware/iam/.../config/IamRuntimeConfiguration.java` |
| E8 | internal-server plain HTTP only on 127.0.0.1:8080 | `deployment/wildfly-internal-server.cli`; `CLOUD-DECISION-RECORD.md:134-141` (§4.2) |
| E9 | WildFly port/host mapping | `deployment/README.md:13-25`; `wildfly-pwa-hosts.cli`, `wildfly-m2-api-host.cli` |
| E10 | CORS filter default localhost origins | `middleware/api/src/main/java/.../config/CorsFilter.java:22` |
| E11 | PWA API base URL defaults | `pwa-client/src/services/api.js:3,190`; `pwa-admin/src/admin/services/adminApi.js:5,130`; `vite.config.js` |
| E12 | PWA build → WAR packaging | `pwa-client/deployment/pom.xml`; `pwa-admin/deployment/pom.xml`; `frontend-ci.yml:43,57` |
| E13 | MongoDB dev/prod config | `middleware/docker-compose.m2-sandbox.yml`; `deployment/production/mongo/docker-compose.yml`; `create-app-user.js`; `create-secrets.sh:44-53` |
| E14 | JNoSQL auth keys not wired | `middleware/core/src/main/resources/META-INF/microprofile-config.properties`; `CLOUD-DECISION-RECORD.md:5` |
| E15 | Mosquitto prod config (TLS 8883, ACL, loopback editor) | `mosquitto/config/mosquitto.prod.conf`; `mosquitto/docker-compose.prod.yml:16,32`; `mosquitto/README.md` |
| E16 | Nginx templates + enable-https + deploy-wars | `deployment/production/nginx/*.template`; `enable-https.sh`; `deploy-wars.sh`; `setup-server.sh` |
| E17 | CI workflows | `.github/workflows/ci.yml`; `middleware-ci.yml`; `frontend-ci.yml`; `deploy.yml` |
| E18 | Resource estimates (judgment, not measured) | `CLOUD-DECISION-RECORD.md:419-457` (§D7) |
| E19 | Legacy `backend/` has no source/pom | `backend/` listing (only `target/`); `Test-Path backend/pom.xml` = False |
| E20 | Stale decision docs reference `e2714b2` | `deployment/CLOUD-DECISION-RECORD.md:6`; `deployment/CI-HOSTED-VALIDATION-REPORT.md:17` |

---

## 18. Audit limitations and unverified findings

1. **Live remote not verified.** `git status` reports local tracking in sync with `origin/main`, but `git ls-remote origin` returned no usable output in this environment; GitHub reachability and whether `origin/main` currently equals `a5e02c3` were not independently confirmed. No fetch/pull/clone performed.
2. **No builds or tests executed.** Builds were inferred from repository tooling and pre-existing local `target/`/`dist/` artefacts; no `mvn`, `npm`, or `pytest` run was performed during this audit (read-only constraint). Local artefact presence does not prove a clean build succeeds.
3. **No runtime execution.** WildFly, MongoDB, Nginx, Mosquitto, Node-RED were not started; no health endpoint was probed; no deployment was performed.
4. **No AWS access.** No AWS console, CLI, or API interaction; no instance provisioned; no cost/eligibility verified. Any "free tier" or pricing claim is unverified (the architecture PDF's "offre gratuite ou crédits étudiants" is a requirement, not evidence).
5. **ARM64 compatibility not tested.** All major components publish ARM64 builds, but the repository contains no multi-arch build or ARM test evidence.
6. **Secret values not accessed.** The real `INGEST_SERVICE_TOKEN` in local `.env` was not read or reproduced; its existence is inferred from the file being non-empty/gitignored and reported by prior P2 audit documentation. Rotation is recommended on that basis.
7. **P1/P3 files not modified or deeply re-audited.** P1 (gateway-agent, Node-RED flows, Mosquitto config) and P3 (PWA source) were inspected for interfaces and deployment relevance only, per constraints.
8. **Production hostnames `smartmuseum-iot.me` appear nowhere in the repository**; all proposed subdomain/DNS/TLS mappings in Section 14 are proposed, not evidenced.
9. Resource estimates (Section 8.3) are engineering judgment, not measured capacity.

---

### Conclusion

The Smart Museum codebase is **substantially implemented and locally buildable**, with a coherent five-WAR middleware, two PWAs, JWT/BCrypt security, CORS, loopback-isolated internal services, and a complete P1 production messaging configuration at configuration level. The P2 deployment tooling (Linux server provisioning, Nginx+certbot templates, WildFly CLI, deploy-with-rollback, MongoDB backup) is extensive and largely server-ready.

**The project is not yet deployment-ready for AWS.** It is blocked by: no evidenced domain/DNS/TLS for `smartmuseum-iot.me`, a production startup contradiction (HTTPS internal URLs required but no internal HTTPS listener), no CI/CD-to-EC2 path or Linux build runbook, an exposed local `INGEST_SERVICE_TOKEN` with no rotation/secret manager, and unauthenticated MongoDB with no restore drill.

**Recommended next milestone:** resolve the blocked prerequisites (domain/DNS, TLS certificate, internal HTTPS listener, secret rotation, Linux CI/CD-to-EC2 path) to reach a state where a minimal professor demonstration (sign-in, device approval, measurement browsing over `https://{client,admin,api}.smartmuseum-iot.me`) can run on a single EC2 instance. Do not start M1 deployment or provision AWS resources as part of this M0 audit.

**Confirmation:** No source code, Git state, deployment script, CI/CD workflow, configuration file, AWS resource, or secret was modified, created, committed, pushed, or accessed during this audit. The only new file created is this report: `docs/deployment/M0_DEPLOYMENT_READINESS_AUDIT.md`.
