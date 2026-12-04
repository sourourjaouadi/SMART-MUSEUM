# SMART-MUSEUM — Project Architecture and Context

Single reference for the whole project: what it does, how it is built, how it is deployed, and
where each milestone stands. Written so that a new team member, a reviewer or an AI assistant can
work on the project without reading every other document first.

| Item | Value |
|---|---|
| Last updated | 2026-11-30 |
| Repository | `https://github.com/sourourjaouadi/SMART-MUSEUM` |
| Reference branch for this document | `feature/m3-m4-deployment-prep` (3 commits ahead of `main` `f6d9006`, not yet pushed) plus M5 work in progress in the working tree |
| Production domain | `smartmuseum-iot.me` (Namecheap): `client.`, `admin.`, `api.` |
| Authoritative detail | Section 18 lists the source documents. If this file and the code disagree, the code wins. |

---

## 1. Project summary

**Smart Museum** monitors the environmental conditions of museum rooms to protect artifacts.

1. A **BME280** sensor on a **Raspberry Pi** measures temperature, humidity and pressure per zone.
2. Readings travel over **MQTT** (Mosquitto) to **Node-RED**, which validates them and forwards them over HTTP.
3. A **Jakarta EE 11 middleware** on **WildFly** validates, stores (**MongoDB**) and exposes them through a secured REST API.
4. Two **React PWAs** show the data: a client dashboard for museum staff and an admin back office.

Main objectives:

- collect measurements in several zones and transport them reliably;
- validate and store every measurement with its device, zone, source (`real` or `simulated`) and quality;
- describe each device with a **W3C Web of Things (WoT) Thing Description**, and require an ADMIN to approve new devices;
- restrict access by role (`ADMIN`, `CLIENT`) and by zone;
- offer installable, offline-capable PWAs.

### Team and ownership

| Work package | Scope | Rule |
|---|---|---|
| **P1 — IoT** | Sensor, `gateway-agent/`, MQTT, `mosquitto/`, `node-red/` | Not modified by P2/P3 without coordination |
| **P2 — Middleware & DevOps** | `middleware/` (`api`, `iam`, `core`, `contracts`), MongoDB, API contract, `deployment/`, CI/CD, AWS | Owner of all deployment milestones (M0–M9) |
| **P3 — Frontend** | `pwa-client/`, `pwa-admin/` | P2 may change build configuration only |

Team 4: Sirine Ben Yahia, Sourour Jaouadi, Yesmine Haddar.

---

## 2. System architecture

### 2.1 Layers

| Layer | Components | Technology |
|---|---|---|
| Edge | BME280 → `gateway-agent` on Raspberry Pi (real zone `salle-01`; simulated zone `salle-02`) | Python 3, paho-mqtt 2, systemd |
| Messaging | Mosquitto broker → Node-RED flow | MQTT QoS 1; Node-RED (`node-red/flows.json`) |
| Middleware | Three WARs on WildFly 42: **API** (public REST), **IAM** (identity), **CORE** (business logic, WoT, persistence) + shared **Contracts** JAR | Java 21, Jakarta EE 11 (REST, CDI, JSON-B), Jakarta Data 1.0, Eclipse JNoSQL 1.1.20, JJWT 0.12, jBCrypt |
| Database | MongoDB 7 | Docker |
| Presentation | `pwa-client` (CLIENT), `pwa-admin` (ADMIN), each packaged as a static WAR | React 19, Vite 7, Vitest |

### 2.2 Logical data flow

```mermaid
flowchart TB
    subgraph EDGE["Edge: Raspberry Pi"]
        SENSOR["BME280"] -->|I2C| AGENT["gateway-agent"]
    end
    subgraph MSG["Messaging"]
        BROKER["Mosquitto"] --> NODERED["Node-RED<br/>validation, source label, retries"]
    end
    subgraph MW["WildFly 42"]
        API["API WAR /api"]
        IAM["IAM WAR /iam (internal)"]
        CORE["CORE WAR /core (internal)"]
    end
    DB[("MongoDB 7")]
    CLIENT["pwa-client"]
    ADMIN["pwa-admin"]

    AGENT -->|"MQTT QoS 1: telemetry, status (LWT), td"| BROKER
    NODERED -->|"POST /api/ingest/measurements, POST /api/things<br/>X-Service-Token"| API
    CLIENT <-->|"REST + Bearer JWT"| API
    ADMIN <-->|"REST + Bearer JWT (ADMIN)"| API
    API <-->|"HTTPS + X-Internal-Service-Token"| IAM
    API <-->|"HTTPS + X-Internal-Service-Token"| CORE
    CORE <-->|"devices, zones, measurements, things"| DB
    IAM <-->|"users"| DB
```

Rules that never change:

- The PWAs only call the public API with a short-lived JWT. They never reach MongoDB, the broker, CORE, IAM or the ingestion token.
- CORE and IAM are internal services that only API calls. The services share no CDI beans; the Contracts JAR is packaged into each WAR.
- CORE owns `devices`, `zones`, `measurements` and `things`; IAM owns `users`; API has no collection.

### 2.3 Path of a measurement

1. `gateway-agent` reads the BME280 and builds one message per property, each with a UUID `measurementId` and a UTC `observedAt`.
2. It publishes on `museum/v1/{zoneId}/{deviceId}/telemetry` with QoS 1, queuing up to 5,000 messages offline.
3. Node-RED validates the message (JSON, fields, UUID, ids, property, finite value, unit, UTC date, topic/body consistency) and sets `source`: `simulated` when `deviceId` starts with `sim-` or `gatewayId` with `gw-sim`, otherwise `real`. Invalid messages go to a rejection log.
4. Node-RED calls `POST /api/ingest/measurements` with `X-Service-Token`. On `5xx` or a network error it retries with the same id (2 s → 60 s, 30 attempts). This is safe because ingestion is idempotent.
5. API checks the service token and calls CORE, which runs the six-step validation chain (§3.3).
6. CORE stores the measurement: `202` for a new one, `200` for a duplicate `measurementId`.
7. Users sign in through API → IAM (JWT). For each request, API asks IAM to validate the token and the account state, then calls CORE for the data the user is allowed to see.

---

## 3. Components

### 3.1 Edge — `gateway-agent/` (P1)

- Real device `bme280-01` (zone `salle-01`, gateway `gw-01`); simulated `sim-bme280-02` (zone `salle-02`, gateway `gw-sim`). A simulated value can never be presented as real.
- Publishes `online`/`offline` on `.../status` (retained, MQTT Last Will) and its Thing Description on `.../td` (retained) at each connection.
- Reconnects automatically. MQTT credentials come from the environment (`MQTT_USERNAME`, `MQTT_PASSWORD`). Optional MQTT over TLS.

### 3.2 Messaging — `mosquitto/`, `node-red/` (P1)

| Topic | QoS | Content |
|---|---|---|
| `museum/v1/{zoneId}/{deviceId}/telemetry` | 1 | One measurement (JSON) |
| `museum/v1/{zoneId}/{deviceId}/status` | 1, retained | `online` / `offline` (not consumed by the middleware yet) |
| `museum/v1/{zoneId}/{deviceId}/td` | 1, retained | Thing Description announcement → `POST /api/things` |

| Middleware response | Node-RED action |
|---|---|
| `202`, `200` | Success |
| `400`, `403`, `422` | Permanent rejection, logged (`REJECTED_LOG_FILE`) |
| `401` | Configuration alert (token refused) |
| `409` (things), `5xx`, network error | Retry with the same id |

- Node-RED environment: `MQTT_HOST`, `MQTT_PORT`, `BACKEND_URL`, `INGEST_SERVICE_TOKEN`, `INGEST_MAX_ATTEMPTS`, `REJECTED_LOG_FILE`.
- Local run: `docker-compose.yml` at the root, with Mosquitto on `127.0.0.1:1883` and Node-RED on `localhost:1880`.
- Production broker configuration (TLS 8883, one account per device, ACL): `mosquitto/docker-compose.prod.yml`. Whether it runs on the server is a **P1 decision that is still open**.

### 3.3 Middleware — `middleware/` (P2)

Maven parent `middleware/pom.xml` (Java 21, `jnosql.version` 1.1.20, JUnit 5.11).

| Module | Artifact | Context root / server | Responsibility |
|---|---|---|---|
| `contracts` | `smart-museum-contracts` JAR | packaged in each WAR | Shared DTOs, error format, internal-service binding |
| `api` | `smart-museum.war` | `/api`, virtual host `api-smartmuseum-host` (public) | REST resources, CORS, error mapping, auth bridge, `InternalServiceClient` to CORE/IAM |
| `iam` | `smart-museum-iam.war` | `/iam`, `internal-server` / `internal-host` | Sign-in, accounts, BCrypt (cost 12), JWT issue/validation, roles and zones |
| `core` | `smart-museum-core.war` | `/core`, `internal-server` / `internal-host` | Validation chain, WoT, discovery, geolocation, Jakarta Data repositories |

**Measurement validation chain** (`core.validation`, Chain of Responsibility):

| # | Step | Rejection |
|---|---|---|
| 1 | Schema: structure, ids, UUID, ISO 8601 UTC, known property, `source`, `quality` | 400 |
| 2 | Device identity: exists and belongs to the zone | 403 |
| 3 | Range: temperature −40…85 °C, humidity 0…100 %, pressure 300…1,100 hPa, illuminance 0…100,000 lx; quality not `bad`; not in the future | 422 |
| 4 | Trust: device is `active` (approved by an ADMIN) | 403 |
| 5 | Affordance: property and unit declared in its Thing Description | 422 |
| 6 | Persistence: idempotent on `measurementId` | 200 duplicate / 202 accepted |

- **Discovery:** a new device starts as `pending` with its Thing Description. An ADMIN approves it (`active`) or rejects it, and only `active` devices can send measurements.
- **Geolocation:** each zone has WGS84 coordinates and a floor. A device inherits its zone's location unless it gets its own, and its `zoneId` never changes.
- **Runtime configuration checks** (fail at deployment, not at the first request): `SMART_MUSEUM_ENV` must be `dev` or `prod`. In PROD:
  - internal URLs must be HTTPS and `INTERNAL_TLS_CA_CERT` must load;
  - MongoDB authentication is required (user, password and source together; mechanism SCRAM);
  - tokens must be 32 characters or more;
  - the DEV sandbox database and port are refused.

### 3.4 Database — MongoDB 7

| Collection | Owner | Content |
|---|---|---|
| `devices` | CORE | id, type, zone, gateway, status (`pending`/`active`/`rejected`/`offline`), Thing Description link, last activity, optional own location |
| `zones` | CORE | id, name, WGS84 latitude/longitude, floor |
| `measurements` | CORE | device, zone, gateway, property, value, unit, `observedAt`, `receivedAt`, source, quality |
| `things` | CORE | WoT Thing Description (JSON-LD), declared properties and units |
| `users` | IAM | name, email, BCrypt hash, role, status, authorized zones |

JNoSQL settings (MicroProfile Config, both CORE and IAM):

| Property | Variable |
|---|---|
| `jnosql.mongodb.host` | `JNOSQL_MONGODB_HOST` |
| `jnosql.document.database` | `JNOSQL_DOCUMENT_DATABASE` |
| `jnosql.mongodb.user` | `JNOSQL_MONGODB_USER` |
| `.password` | `JNOSQL_MONGODB_PASSWORD` |
| `.authentication.source` | `JNOSQL_MONGODB_AUTHENTICATION_SOURCE` |
| `.authentication.mechanism` | `JNOSQL_MONGODB_AUTHENTICATION_MECHANISM` |

The four authentication properties default to empty, so DEV stays unauthenticated. The keys are verified against the JNoSQL 1.1.20 jar.

### 3.5 Presentation — `pwa-client/`, `pwa-admin/` (P3)

- Build-time variables:
  - `VITE_DATA_MODE`: `mock` (dev server and tests) or `api` (production build; the demo entry is removed from the bundle);
  - `VITE_API_BASE_URL`: production value `https://api.smartmuseum-iot.me/api`. The build scripts call it `PUBLIC_API_URL`.
- **Client (CLIENT role):** sign-in, conservation dashboard per zone (latest values, source, freshness, 15 s refresh), history with filters, SVG chart and table, offline states. The alerts panel is a placeholder.
- **Admin (ADMIN role):** ADMIN sign-in, overview, device inventory, approve/reject, zones and locations, CLIENT account creation. The user list and thresholds have no endpoint yet.
- Each PWA is a static WAR (`deployment/pom.xml`) on its own WildFly virtual host: `smartmuseum-host` and `admin-smartmuseum-host`.

---

## 4. Interfaces

### 4.1 Public REST API (`/api`, contract `contracts/openapi.yaml`)

| Method | Endpoint | Auth | Purpose |
|---|---|---|---|
| GET | `/api/health` | none | `{"status":"UP","mongo":"UP"}` |
| POST | `/api/auth/login` | none | JWT (`expiresIn` 900 s) + account |
| POST | `/api/users` | Bearer ADMIN | Create a CLIENT with zones |
| GET | `/api/devices?status=`, `/api/devices/{id}` | Bearer | Devices (CLIENT: own zones); `Link` header `rel="describedby"` to the Thing Description |
| POST | `/api/devices/{id}/approve`, `/reject` | Bearer ADMIN | Discovery decision |
| PUT / DELETE | `/api/devices/{id}/location` | Bearer ADMIN | Own WGS84 location |
| GET | `/api/zones`, `/api/zones/{id}` | Bearer | Zones (CLIENT: own zones) |
| PUT | `/api/zones/{id}` | Bearer ADMIN | Create or update a zone |
| GET | `/api/measurements/latest?zoneId=` | Bearer | Latest value per device and property |
| GET | `/api/measurements?deviceId=&property=&from=&to=&limit=` | Bearer | History (default 1,000, max 5,000) |
| GET | `/api/things`, `/api/things/{id}` | Bearer ADMIN | Thing Descriptions (`application/td+json`) |
| POST | `/api/things` | `X-Service-Token` | Thing Description announcement |
| POST | `/api/ingest/measurements` | `X-Service-Token` | Measurement ingestion |

Errors use `{"error":"...","message":"..."}`: `401` means no or invalid credentials, `403` means not allowed (role or zone), `409` means a state conflict.

### 4.2 Authentication paths

| Caller | Credential | Checked by |
|---|---|---|
| People (PWAs) | `Authorization: Bearer <JWT>`, 15 min, signed with `JWT_SIGNING_KEY_BASE64` | API → IAM (token and current account state) |
| Node-RED | `X-Service-Token` = `INGEST_SERVICE_TOKEN` (never in a browser) | API `ServiceTokenFilter` |
| API → CORE/IAM | `X-Internal-Service-Token` = `INTER_SERVICE_TOKEN`, over internal HTTPS | CORE / IAM filters |

---

## 5. Security model

- **Passwords:** BCrypt cost 12, with constant-time login that doesn't reveal which emails exist.
- **Authorization:** enforced server-side on every endpoint; CLIENT zones come from the stored account, never from the token or the browser.
- **Device trust:** only `active` devices, and only the properties and units declared in their Thing Description.
- **Internal HTTPS (production):** CORE and IAM listen only on `127.0.0.1:8443`, with an EC P-256 certificate (`CN=localhost`, SAN `DNS:localhost, IP:127.0.0.1`, 825 days) generated on the server. API trusts **only** that certificate (`InternalTls`, `INTERNAL_TLS_CA_CERT`), host name verification stays on, there is no JVM-wide trust store and no trust-all.
- **Secrets:** generated on the server by `create-secrets.sh` into `/etc/smart-museum/prod.env` and `mongo.env` (root, `0600`); `tls/` is `smartmuseum`, `0700`. Never printed, never in Git, WARs or `VITE_*`. `check_secrets.py` (CI) blocks secret-like literals in tracked files.
- **Network:** public ports are 22 (operator IP only), 80 and 443; 8883 only if MQTT runs on the server. WildFly (8180, 8443, 9990) and MongoDB (27017) are bound to loopback.
- **Known open item:** the DEV `INGEST_SERVICE_TOKEN` from a teammate's local `.env` is considered compromised. Rotating it needs a joint P1 + P2 action (procedure in `M3_REMEDIATION_REPORT.md` §5.3, checker `deployment/check-ingest-token.sh`). Production uses separate, freshly generated tokens.

---

## 6. Environments

### 6.1 DEV (Windows workstations, PowerShell scripts in `deployment/*.ps1`)

| Deployment | Address |
|---|---|
| Client / Admin / API | `https://smartmuseum.test/`, `https://admin.smartmuseum.test/`, `https://api.smartmuseum.test/api` (mkcert, WildFly on 443/80) |
| CORE / IAM | `http://localhost:8080/core`, `/iam` (internal server, loopback) |
| MongoDB | sandbox `museum_m2_sandbox` on `127.0.0.1:27018` (`middleware/docker-compose.m2-sandbox.yml`) |
| Configuration | `middleware/config/dev.env` (ignored by Git), `initialize-dev-environment.ps1`, `start-wildfly.ps1 -Profile dev` |

### 6.2 PROD (one AWS EC2 VM, live since 2026-11-30; WildFly is the public edge since 2026-12-04)

```mermaid
flowchart LR
    U["Browsers"] -->|"HTTPS 443 / HTTP 80 redirect"| DS
    GW["Raspberry Pi"] -.->|"MQTT TLS 8883 (if P1 confirms)"| MQ["Mosquitto"]
    subgraph VM["EC2 Ubuntu 24.04, c7i-flex.large, eu-north-1"]
        DS["WildFly default-server<br/>0.0.0.0:443 (Let's Encrypt) and :80<br/>client / admin / api hosts"]
        DS --- IS["WildFly internal-server<br/>https 127.0.0.1:8443<br/>/core, /iam"]
        IS -->|"127.0.0.1:27017 SCRAM-SHA-256"| M[("MongoDB 7 (Docker)<br/>data on dedicated EBS")]
        MQ -.-> NR["Node-RED"] -.-> DS
    end
```

| Listener | Bind | Purpose |
|---|---|---|
| WildFly `default-server` HTTP 80 / HTTPS 443 | public (`external` interface) | Public edge, no reverse proxy: Let's Encrypt certificate (`public.p12`, reloaded without restart), HTTP→HTTPS redirect, HSTS/CSP/nosniff, ACME challenges, host routing (`client.`, `admin.`, `api.`; only `/api` on `api.`), unknown hosts 404, login request limit; `X-Forwarded-*` ignored |
| WildFly HTTP `local` listener | `127.0.0.1:8180` | Server-side health checks only (`deploy-wars.sh`, `runtime-acceptance.sh`) |
| WildFly HTTPS `internal-server` | `127.0.0.1:8443` | CORE and IAM only (TLS 1.2/1.3, `museumInternalKS`) |
| WildFly management | `127.0.0.1:9990` | Never public |
| MongoDB | `127.0.0.1:27017` | App user `smartmuseum`, role `readWrite` on `smart_museum_prod`, SCRAM-SHA-256 |

- **WildFly:** 42.0.0.Final on Java 21 (`openjdk-21-jre-headless`, `JAVA_HOME` pinned through a systemd drop-in). Runs as the `smartmuseum` user with the systemd unit `smart-museum-wildfly` (`EnvironmentFile=/etc/smart-museum/prod.env`, hardening options). JVM: `-Xms256m -Xmx1024m -XX:MaxMetaspaceSize=384m`.
- **MongoDB:** `deployment/production/mongo/docker-compose.yml`. `mongo:7`, bind mount `${MONGO_DATA_DIR}` (default `/srv/smart-museum/mongo`, on the dedicated volume), `--wiredTigerCacheSizeGB 1`, `mem_limit 1536m`, healthcheck, log rotation. The user is created by `create-app-user.js`.
- **Memory budget (4 GiB):** WildFly ≈ 1.6 GiB, MongoDB ≤ 1.5 GiB, OS/Docker ≈ 0.7 GiB, plus a 2 GB swap file.
- **Server configuration files:**
  - `/etc/smart-museum/server.env`: host names, `MONGO_*`, `SWAP_SIZE`, `ENABLE_MQTT`; no secrets.
  - `prod.env`, `mongo.env`, `tls/`: secrets.

---

## 7. Build, release and CI/CD

### 7.1 The five WARs

| WAR | Built from |
|---|---|
| `smart-museum-core.war` | `middleware/core` |
| `smart-museum-iam.war` | `middleware/iam` |
| `smart-museum.war` | `middleware/api` |
| `smart-museum-client.war` | `pwa-client/deployment` (after `npm run build` in API mode) |
| `smart-museum-admin.war` | `pwa-admin/deployment` |

**Linux build:** `bash deployment/build-linux.sh` (Java 21, Maven 3.9+, Node 20.19+/22.12+, git, Python 3.8+). It runs:

1. `mvn clean verify` with all tests;
2. for each PWA: `npm ci`, tests, then an API-mode build, with bundle checks (production URL present; no demo, localhost or `.test` URLs);
3. WAR packaging;
4. WAR content checks (required entries, contracts JAR, no `.env`/key files);
5. writing `build/release/`: the 5 WARs, `SHA256SUMS` and `release-manifest.json`.

### 7.2 Release provenance (manifest version 2)

`deployment/release_manifest.py` writes and verifies:

- `git_commit` (40 hex characters);
- `source_dirty`: tracked or untracked changes under `middleware/`, `pwa-client/`, `pwa-admin/` or `deployment/`;
- `build_origin`: `ci` or `local`, with a `ci` block for CI builds (repository, `workflow_ref`, `run_id`, `event`, `ref`, `sha`);
- `tests_skipped`, `public_api_url`, `pwa_data_mode`;
- the size and SHA-256 of each WAR.

`deployment/verify-release.sh` **fails closed**. It refuses:

- a missing, extra, empty, stale or tampered WAR, or any unexpected file;
- an invalid `SHA256SUMS` or manifest, or the old manifest format;
- dirty sources or skipped tests;
- PWAs not built in API mode;
- with `--require-ci`, a run, repository, ref, workflow or commit that differs from the expected one.

The manifest is not signed. Trust in a CI package comes from `deploy.yml`, which takes it directly from a GitHub run it has checked through the API.

### 7.3 Workflows (`.github/workflows/`)

| Workflow | Trigger | Content |
|---|---|---|
| `ci.yml` | push `main`/`develop`, PR, manual | P1 tests (gateway pytest, Node-RED); **`deployment-checks`**: bash syntax, ShellCheck, deployment test suites, secret scan, Compose policy, workflow contract; **`release`**: `build-linux.sh`, strict verification, upload `smart-museum-ci-<run id>` (30 days), build log always uploaded; **`verify-release`**: download and re-verify |
| `deploy.yml` | **manual only** (`workflow_dispatch`, input `ci_run_id`) | Accepts only a successful **push** run of `ci.yml` on **`main`** of this repository whose commit is on `main`; downloads the artifact with `run-id`; `verify-release.sh --require-ci`. **No deployment and no secrets yet (M6).** |
| `middleware-ci.yml`, `frontend-ci.yml` | path-filtered | Module builds and tests |

### 7.4 Deployment on the server

1. `sudo bash deployment/deploy-linux.sh <CI package> [--expected-commit SHA]` verifies the package first (a CI package is required by default; `--allow-local` accepts a clean local build), then runs `production/deploy-wars.sh`.
2. `deploy-wars.sh` requires `SHA256SUMS` and deploys CORE → IAM → API → Client → Admin through the deployment scanner, with health checks after the deployment.
3. If anything fails, it **automatically restores** the previous release. It keeps 5 backups, and `--rollback` restores manually.
4. Windows `build-all.ps1` WARs have no manifest and can never be deployed to production.

---

## 8. Deployment and operations scripts

| Script | Where it runs | Role | Safety |
|---|---|---|---|
| `deployment/aws/m4-provision.sh` | Operator machine (AWS CLI v2) | M4: `plan` (no AWS call, cost), `preflight` (read-only), `apply` (budget → key → SG → instance → data volume → Elastic IP), `verify` (M4 acceptance incl. SSH), `stop`/`start`, `teardown-plan` (prints only) | `--confirm-cost` + typed phrase; idempotent by tags; refuses `0.0.0.0/0` SSH, unusable types and a config inside the repo; never deletes |
| `deployment/production/prepare-data-volume.sh` | Server, root | Formats and mounts the EBS data volume on `/srv/smart-museum` (fstab by UUID, `nofail`) | Inspect-only by default; formats only an empty, unmounted, unpartitioned non-root disk after the device path is typed; never reformats |
| `deployment/production/m5-bootstrap.sh` *(M5, in progress)* | Server, root | `preflight` (Ubuntu 24.04, x86_64, commands) / `apply` (runs `setup-server.sh`) | Read-only preflight; idempotent apply |
| `deployment/production/setup-server.sh` | Server, root | Packages, Java 21 check, `smartmuseum` user, WildFly 42 (SHA-1 checked), secrets (first run), WildFly configuration, UFW, swap, MongoDB data-volume check, Compose, systemd | Refuses MongoDB data on the root disk; never overwrites secrets |
| `deployment/production/create-secrets.sh` | Server, root | `prod.env`, `mongo.env`, internal keystore and certificate, first ADMIN | Never overwrites `prod.env`; prints nothing secret |
| `deployment/production/configure-wildfly.sh` | Server, root | Applies the production CLI template to a pristine `standalone.xml` | Restores the previous file on failure |
| `deployment/production/enable-https.sh`, `install-public-cert.sh` | Server, root | Let's Encrypt via WildFly (`--webroot`, `DRY_RUN=1` for staging); deploy hook converts the certificate to `public.p12` and reloads WildFly | Checks WildFly serves ACME first; never restarts WildFly |
| `deployment/production/migrate-nginx-to-wildfly.sh` | Server, root | One-time move of a running server from Nginx to the WildFly edge (`--check`, `--rollback`) | Backup first; automatic return to Nginx on any failed check |
| `deployment/deploy-linux.sh`, `health-linux.sh` | Server, root | Verify + deploy / rollback; health checks only | Verification before any change |
| `deployment/production/runtime-acceptance.sh` | Server, root | 36+ read-only checks with the real WARs (JVM, listeners, TLS trust and host name, health, MongoDB auth and roles, limits, data volume, permissions, deployed checksums); JSON report | Changes nothing |
| `deployment/production/m5-readiness.sh` *(M5, in progress)* | Server, root | Read-only PASS/FAIL/WARN/BLOCKED readiness report | Changes nothing |
| `deployment/production/backup-db.sh` | Server, root | `mongodump` / `mongorestore` of `smart_museum_prod` | Password only in a 0600 `--config` file; restore needs `RESTORE`; never overwrites a file |
| `deployment/m3-validate.sh` | Build machine | Collects all local evidence into `build/m3-evidence/<UTC>/summary.json` (PASSED/FAILED/NOT_RUN) | Writes only there |
| `deployment/check-ingest-token.sh` | DEV machine | Checks that the DEV token copies match and are not the compromised value, by SHA-256 fingerprint | Never prints a token |

**Server order (M5):** `prepare-data-volume.sh` → `server.env` → `m5-bootstrap.sh preflight` / `apply` (`setup-server.sh`) → `deploy-linux.sh` → `runtime-acceptance.sh` + `m5-readiness.sh` → `enable-https.sh` (M7).

---

## 9. Testing (counts verified on 2026-11-30)

| Area | Command | Tests |
|---|---|---|
| Middleware | `mvn -f middleware/pom.xml clean verify` | 93 (CORE 55, IAM 16, API 22), including TLS trust and MongoDB authentication tests |
| Client PWA | `cd pwa-client && npm test` | 46 Node + 14 Vitest |
| Admin PWA | `cd pwa-admin && npm test` | 17 Node + 45 Vitest |
| Gateway agent (P1) | `python -m pytest -q` | 39 |
| Node-RED (P1) | `node --test node-red/test/flows.test.mjs` | 31 |
| Release provenance | `bash deployment/tests/test-verify-release.sh` | 43 |
| Backups | `bash deployment/tests/test-backup-db.sh` | 15 |
| Data volume | `bash deployment/tests/test-prepare-data-volume.sh` | 25 |
| M4 provisioning (stub `aws`) | `bash deployment/tests/test-m4-provision.sh` | 31 |
| M5 contract (in progress) | `bash deployment/tests/test-m5.sh` | 16 (passed in a local run; not yet committed) |
| Static checks | `check_secrets.py`, `check_compose.py`, `check_workflows.py`, ShellCheck | CI job `deployment-checks` |
| Everything local | `bash deployment/m3-validate.sh` | Last clean run: 15 PASSED, 0 FAILED, 4 NOT_RUN (ShellCheck, Compose, YAML, runtime: tools or server unavailable) |

**Never verified yet:** the stack running on a real Ubuntu server, with WildFly 42, authenticated MongoDB and the real WARs over internal HTTPS. This is the M5 runtime gate, run with `runtime-acceptance.sh`.

---

## 10. AWS architecture and cost (M2 input, M4 target)

| Item | Decision |
|---|---|
| Region | `eu-north-1` (Stockholm) |
| Instance | **c7i-flex.large** (2 vCPU, 4 GiB, x86_64). The AWS **Free plan** account can only launch t3/t4g micro and small, c7i-flex.large and m7i-flex.large; t3.medium is not allowed. Use m7i-flex.large (8 GiB) only if Mosquitto and Node-RED move onto the server. |
| OS | Ubuntu 24.04 LTS amd64 (Canonical AMI from SSM), IMDSv2 required |
| Storage | 20 GiB gp3 root (encrypted, deleted with the instance) + **20 GiB gp3 data** (encrypted, kept on termination, MongoDB) |
| Network | Default VPC, one AZ, one Elastic IP; security group 22 (operator /32), 80, 443; 8883 only if enabled |
| Not used | Load balancer, NAT gateway, RDS, Route 53, CloudFront |
| Cost (to confirm in the AWS Pricing Calculator) | ≈ 74 USD/month always on; ≈ 19 USD/month at ~120 h; ≈ 8 USD/month stopped (EBS + public IPv4 still billed) |
| Budget | **Stop the instance when idle.** 100 USD of credits ≈ 1.3 months always on. Monthly AWS Budget with alerts is created first. |
| Account risk | The Free plan ends 6 months after account creation (team date 2027-05-29) or when credits run out. After that, AWS closes the account unless it is upgraded to the Paid plan (data kept 90 days). Check credit expiry in Billing → Credits. |

---

## 11. Roadmap and status (M1 §16 / §20)

| Milestone | Goal | Status |
|---|---|---|
| M0 | Deployment readiness audit | DONE |
| M1 | Architecture, decisions, M2–M9 roadmap | DONE |
| M2 | AWS cost and eligibility gate | Analysis done; **team approval pending** |
| M3 | Linux deployment preparation (TLS trust, MongoDB auth, WildFly 42/Java 21, Linux build, CI artifacts, provenance) | **Implementation complete** (PR #17 merged + branch `feature/m3-m4-deployment-prep`). The runtime acceptance item ("WildFly in prod with HTTPS + MongoDB auth, `/api/health` healthy") is **BLOCKED** until a server exists. |
| M4 | AWS VM provisioning | **Automation ready and tested, not executed**: needs M2 approval and explicit authorization. Acceptance: `m4-provision.sh verify` incl. SSH. |
| M5 | Server bootstrap and hardening | Implementation in progress in the working tree (`m5-bootstrap.sh`, `m5-readiness.sh`, `test-m5.sh`, `M5_IMPLEMENTATION_REPORT.md`, not committed). Server verification blocked by M4. |
| M6 | CI/CD to EC2 (SSH job, `production` environment with reviewers, secrets) | Not started (artifact contract and gating done) |
| M7 | DNS (Namecheap A records) and public HTTPS | Not started |
| M8 | Application deployment and IoT integration | Not started; requires the DEV token rotation and P1's MQTT decision |
| M9 | Acceptance, persistence, restore drill, professor demo | Not started |

Sequence: **M2 approval → M4 → M5 → M6 / M7 → M8 → M9.** No milestone starts before its gate.

---

## 12. Open decisions and blockers

| # | Item | Owner | Blocks |
|---|---|---|---|
| 1 | Push `feature/m3-m4-deployment-prep` and open the PR. The CI-only checks and the first deployable manifest-v2 package depend on it; the existing artifact `smart-museum-ci-46414743985` is v1 and refused by design. | P2 (team approval) | M5 deployment |
| 2 | M2 approval: instance type, region, sizes, budget, stop-when-idle policy | Team / account owner | M4 |
| 3 | Authorization to run `m4-provision.sh apply` | Account owner | M4 |
| 4 | Runtime acceptance on the server (M3 runtime item and M5 exit) | P2 | M5 |
| 5 | DEV `INGEST_SERVICE_TOKEN` rotation | P1 + P2 | M8 |
| 6 | Public MQTT 8883 / Mosquitto on the server (`ENABLE_MQTT`) | P1 | M8 |
| 7 | Not yet built in the application: MQTT status consumption, user list and threshold endpoints, alerts | P2 / P3 | Post-demo |

---

## 13. Working rules

- **Ownership:** respect P1/P2/P3 boundaries (§1). Cross-package changes are coordinated first.
- **Git:** never commit to `main` directly; feature branch → PR → green CI → merge. No force push, reset or history rewriting. Commit messages end with the team's attribution convention.
- **Secrets:** never in Git, logs, reports, WARs or `VITE_*`. Production secrets are created only on the server. Report secrets by name, never by value.
- **AWS:** nothing is created, changed or deleted without explicit authorization. Always run `plan` and `preflight` before `apply`. Stop the instance when idle.
- **Destructive operations** (formatting, restore, teardown) require typed confirmation and are never automated silently.
- **Evidence:** a result is reported as PASS only if it ran. Otherwise it is NOT RUN or BLOCKED, with the reason.
- **Builds:** only CI packages from `main` are deployable; local or dirty builds are for trials.

---

## 14. Glossary

| Term | Meaning |
|---|---|
| WoT Thing Description | W3C JSON-LD document describing a device's properties, units and interactions |
| Discovery | Registration of a new device as `pending` from its Thing Description, then ADMIN approval |
| `source` | `real` or `simulated`, set by Node-RED from the identifiers, never by the sender |
| Internal server | Second WildFly Undertow server (`127.0.0.1:8443`, HTTPS) hosting CORE and IAM |
| Release package | Five WARs + `SHA256SUMS` + `release-manifest.json` (v2) |
| `source_dirty` | The build inputs had uncommitted or untracked changes; such a package is never deployable |
| Free plan | AWS account plan (accounts after 2025-07-15): credits instead of monthly free usage, limited instance types, ends after 6 months |

---

## 15. Repository map

```text
SMART-MUSEUM/
|-- gateway-agent/        P1 Raspberry Pi agent (Python), tests
|-- node-red/             P1 flow + tests
|-- mosquitto/            P1 broker configs (dev, prod TLS 8883)
|-- docker-compose.yml    local Mosquitto + Node-RED
|-- middleware/           P2 Maven parent: contracts/, core/, iam/, api/, config/ (templates), DEV sandbox compose
|-- pwa-client/ pwa-admin/  P3 React/Vite apps + deployment/ (static WAR)
|-- contracts/openapi.yaml  public API contract;  postman/
|-- deployment/
|   |-- *.ps1             Windows DEV scripts
|   |-- build-linux.sh, verify-release.sh, release_manifest.py, deploy-linux.sh, health-linux.sh
|   |-- m3-validate.sh, check-ingest-token.sh
|   |-- aws/              m4-provision.sh, m4.env.example
|   |-- production/       server scripts, WildFly CLI template (public edge + internal server), systemd unit, mongo/, README.md (runbook)
|   `-- tests/            deployment test suites and static checkers
|-- .github/workflows/    ci.yml, deploy.yml, middleware-ci.yml, frontend-ci.yml
`-- DOCS/                 architecture, handoffs, P1/P3 audits, deployment/ milestone reports
```

Root files `checksums.txt`, `release-manifest.json`, `compute_checksums.py`, `test-cd-workflow.sh` and `verify-spec.ps1` are leftovers from commit `d04cec7`. They are not used by the current release process.

---

## 16. Key numbers

| Item | Value |
|---|---|
| Java / Jakarta EE / WildFly | 21 / 11 / 42.0.0.Final |
| MongoDB | 7 (database `smart_museum_prod`, user `smartmuseum`, SCRAM-SHA-256) |
| JWT lifetime | 900 s |
| BCrypt cost | 12 |
| Service tokens | ≥ 32 characters |
| History query limit | 1,000 default, 5,000 max |
| Node-RED retries | 30, 2 s → 60 s |
| Gateway offline queue | 5,000 messages |
| Internal certificate | EC P-256, 825 days |
| JVM | heap 256 MB–1 GB, Metaspace ≤ 384 MB |
| MongoDB limits | WiredTiger cache 1 GB, container 1536 MB |
| Swap | 2 GB |

---

## 17. Next step

Push `feature/m3-m4-deployment-prep`, open the PR, and merge once the `main` push run of `ci.yml` is green. In parallel, get the team's M2 approval (§10). Then run M4 with `m4-provision.sh plan` → `preflight` → `apply --confirm-cost` → `verify`.

---

## 18. Source documents

| Topic | Document |
|---|---|
| Project overview, API, local DEV | `README.md` |
| Readiness audit | `DOCS/deployment/M0_DEPLOYMENT_READINESS_AUDIT.md` |
| Architecture, decisions, roadmap, status | `DOCS/deployment/M1_DEPLOYMENT_ARCHITECTURE_AND_RESOLUTION_PLAN.md` (§16, §20) |
| M3 implementation / audit / remediation | `DOCS/deployment/M3_DEPLOYMENT_PREPARATION_REPORT.md`, `M3_INDEPENDENT_AUDIT_REPORT.md`, `M3_REMEDIATION_REPORT.md` |
| M3 + M4 execution, AWS cost | `DOCS/deployment/M3_M4_EXECUTION_REPORT.md` |
| M5 (in progress) | `DOCS/deployment/M5_IMPLEMENTATION_REPORT.md` |
| Production runbook | `deployment/production/README.md` |
| Middleware details | `middleware/README.md`, `DOCS/M2_IMPLEMENTATION_HANDOFF.md` |
| IoT (P1) | `gateway-agent/README.md`, `node-red/README.md`, `mosquitto/README.md`, `DOCS/P1_IOT_AUDIT.md` |
| Frontend (P3) | `DOCS/pwa-client.md`, `DOCS/ADMIN_PWA.md`, `DOCS/P3_FRONTEND_AUDIT.md`, `DOCS/P3_DEMO_SCRIPT.md` |
| API contract | `contracts/openapi.yaml`, `contracts/INTEGRATION-CONTRACT.md` |
