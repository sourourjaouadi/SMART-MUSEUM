# Smart Museum — Cloud Deployment Decision Record and Infrastructure Readiness

**Milestone:** P2.4.2
**Owner:** P2 (backend, middleware, API, MongoDB integration, WildFly, cloud VM, Nginx, public domain/TLS, CI/CD, deployment security, rollback)
**Date:** 2026-11-22
**Repository:** `sourourjaouadi/SMART-MUSEUM`, branch `main`, HEAD `e2714b2`
**Companion document:** [`CLOUD-DEPLOYMENT-PLAN.md`](CLOUD-DEPLOYMENT-PLAN.md)
**Nature of this milestone:** decision and readiness assessment. Documentation only. No infrastructure was provisioned, no account, domain, DNS record, certificate or credential was created or changed, no service was restarted, and nothing was deployed.

---

## 0. Evidence classification used in this document

Every statement below carries one of these labels so that verified behaviour is never confused with intent.

| Label | Meaning |
|---|---|
| **VERIFIED** | Read directly from source code, configuration, scripts or Git state in this repository during this milestone. |
| **DOCUMENTED** | Asserted by an existing repository document (README, handoff, audit, architecture PDF). Not independently re-executed. |
| **PROPOSED** | Target design chosen in this document. Not implemented. |
| **ASSUMPTION** | A working assumption made explicit so it can be challenged. |
| **EXTERNAL-UNVERIFIED** | A provider or third-party fact that this milestone did not verify against current provider documentation. Must be confirmed by quote or console check before it is relied upon. |

---

## 1. Executive summary

The repository contains a working, verified **development** deployment of five independent WARs on a single local WildFly instance, plus a complete **configuration-only** production MQTT chain (Mosquitto TLS 8883, accounts, ACL) owned by P1. What does not exist is any production infrastructure artifact: there is no Nginx configuration, no cloud provisioning definition, no deployment pipeline, no Linux deployment script, no registered domain, and no production MongoDB authentication wiring.

Seven decisions were assessed. **None of D1–D7 is READY.** The blocking findings, in order of severity:

1. **The proposed production WildFly topology contradicts the application's own production guard.** `ApiRuntimeConfiguration` refuses to start when `SMART_MUSEUM_ENV=prod` unless `CORE_SERVICE_URL` and `IAM_SERVICE_URL` are `https://` URLs. The existing `internal-server` exposes only a plain HTTP listener on `127.0.0.1:8080`, and the plan currently states those URLs stay `http://`. A production deployment as documented would either fail at startup or require disabling a security check. This is a design gap that must be closed before Nginx work begins. Section 4.3 and D6.
2. **No production domain, no DNS ownership, no certificate path.** `.test` names are development-only and the production templates use `.invalid` placeholders. Every public hostname and every TLS certificate depends on a domain the team has not evidenced owning. D2 and the public-TLS row of the readiness matrix are **BLOCKED**.
3. **Production MongoDB authentication is not wired.** JNoSQL 1.1.20 supports `jnosql.mongodb.url`, `.user`, `.password` and `jnosql.mongodb.authentication.*`, but the repository maps only host and database name. Any authenticated production database — managed or self-hosted — requires a configuration change that does not exist yet. D3 is **OPEN**.
4. **No deployment path exists for Linux.** Build scripts are Windows-only (`mvn.cmd`, `npm.cmd`), artifacts are Git-ignored (`*.war`, `target/`), and the course architecture requires deployment by `git clone`/`git pull` on the VM. A build-on-VM or artifact-delivery decision is missing.
5. **Credential rotation is an unsatisfied pre-production gate.** Previously disclosed credential material must be treated as compromised. No production credential may be issued or reused until the rotation gate in Section 9 is closed.
6. **P1 has not confirmed whether TCP 8883 must be publicly reachable.** This single answer changes the firewall surface, the DNS record set, the certificate subject list, and possibly the host topology. D5 is **PENDING P1 CONFIRMATION**.

The technically defensible direction supported by repository evidence is: **one Linux IaaS VM, Nginx owning public 80/443, WildFly bound to loopback, MongoDB never publicly reachable, MQTT 8883 opened only if P1 requires it and then restricted by source address**. That direction is consistent with the course architecture document, the existing WAR/host layout, and the runtime guards in the code. It does **not** yet justify a specific cloud provider, region, MongoDB product, or secret manager — those remain OPEN pending the decisions and quotes listed in Section 7.

No decision in this record is approved. Approval authority is listed per decision in Section 7.

---

## 2. Scope and ownership boundaries

### 2.1 In scope (P2)

- Backend, middleware and API deployment topology.
- MongoDB connectivity and topology **from the backend's perspective** (driver configuration, credentials, network reachability, backup/restore requirements).
- WildFly production configuration: listeners, virtual hosts, context roots, management exposure.
- Cloud VM architecture, sizing and network perimeter.
- Nginx reverse proxy, public hostnames, HTTPS/TLS.
- CI/CD, deployment security, rollback, operational documentation.

### 2.2 Out of scope (other owners)

| Area | Owner | What P2 needs from them |
|---|---|---|
| IoT gateway agent, Node-RED flow logic, Mosquitto configuration and MQTT deployment decisions | **P1** | The D5 answer: is TCP 8883 publicly reachable, from which source ranges, and who owns the broker host? |
| Client and Admin PWAs, frontend components | **P3** | Final production origins for `CORS_ALLOWED_ORIGINS`, and confirmation that the built bundles target the production API origin rather than the `.test` default. |

This milestone **documents** those interfaces. It does not modify P1 or P3 code or configuration.

### 2.3 Explicitly not performed

No cloud resource, account, subscription, domain, DNS record, certificate, key or credential was created, changed, rotated or deleted. No service was restarted. No database was written. No P1/P3 file was touched. No Git staging, commit or push was performed.

---

## 3. Evidence inspected

| Path | What it establishes | Class |
|---|---|---|
| `deployment/CLOUD-DEPLOYMENT-PLAN.md` | Prior P2 plan: topology, port matrix, Nginx/TLS sketch, MongoDB options, secret options, sizing, cost sketch, blockers. | DOCUMENTED |
| `deployment/README.md` | DEV host/context mapping, build and deploy scripts, standard-port layout, rollback procedure and the explicit statement that no rollback drill was run. | DOCUMENTED |
| `deployment/wildfly-internal-server.cli` | `internal-server` / `internal-host`, interface `127.0.0.1`, socket `internal-http` = 8080, **HTTP listener only**. | VERIFIED |
| `deployment/wildfly-standard-ports.cli` | DEV public listeners on 80/443 with an `https-redirect` expression filter; management left on 9990. | VERIFIED |
| `deployment/wildfly-pwa-hosts.cli`, `deployment/wildfly-m2-api-host.cli` | Host resources `smartmuseum-host`, `admin-smartmuseum-host`, `api-smartmuseum-host` with `.test` aliases. | VERIFIED |
| `deployment/configure-wildfly-https.ps1`, `configure-wildfly-ports.ps1`, `prepare-local-https.ps1` | DEV-only HTTPS/port tooling; mkcert-based local CA; Windows-oriented. | VERIFIED |
| `deployment/build-all.ps1` | Windows-only build (`mvn.cmd`, `npm.cmd`), hard-coded `VITE_API_BASE_URL=https://api.smartmuseum.test/api`, produces five WARs. | VERIFIED |
| `deployment/deploy-*.ps1`, `check-deployments.ps1`, `start-wildfly.ps1`, `stop-wildfly.ps1` | Windows/`jboss-cli`-based DEV deployment and lifecycle. No Linux equivalent. | VERIFIED |
| `deployment/rollback-api.ps1` | Guarded API-only WAR rollback: requires `-WildFlyHome`, `-VerifiedApiBackup`, `-ExpectedApiBackupSha256`, `-ConfirmRollback`. | VERIFIED |
| `deployment/Import-MuseumEnvironment.ps1`, `Set-InternalServiceToken.ps1`, `set-acceptance-credentials.ps1` | Environment import and secret handling for DEV; no secret values printed. | VERIFIED |
| `middleware/api/.../config/ApiRuntimeConfiguration.java` | PROD requires **HTTPS** `CORE_SERVICE_URL`/`IAM_SERVICE_URL`, HTTPS CORS origins, and ≥32-char service tokens. | VERIFIED |
| `middleware/core/.../config/RuntimeConfiguration.java` | PROD rejects `:27018`, database `museum_m2_sandbox` and database `museum`; requires `SEED_DEVICES=false`. | VERIFIED |
| `middleware/iam/.../config/IamRuntimeConfiguration.java` | Same profile/database constraints; JWT key and issuer validation. | VERIFIED |
| `middleware/api/.../iam/security/ServiceTokenFilter.java` | `@ServiceTokenRequired` validates only `INGEST_SERVICE_TOKEN`. | VERIFIED |
| `middleware/core/.../rest/InternalTokenFilter.java` | Internal CORE endpoints validate `INTER_SERVICE_TOKEN` via `X-Internal-Service-Token`. | VERIFIED |
| `middleware/api/.../service/InternalServiceClient.java` | API calls CORE/IAM over HTTP(S) using `CORE_SERVICE_URL`/`IAM_SERVICE_URL`; JAX-RS client with timeouts. | VERIFIED |
| `middleware/api/.../config/CorsFilter.java` | CORS allowlist from `CORS_ALLOWED_ORIGINS`. | VERIFIED |
| `middleware/*/src/main/webapp/WEB-INF/jboss-web.xml` | WAR → context root + virtual host mapping (see 4.1). | VERIFIED |
| `middleware/config/prod.env.example`, `middleware/config/prod.properties.example` | Production variable contract; HTTPS internal URLs; `.invalid` placeholder hostnames. | VERIFIED |
| `middleware/config/dev.env.example`, `middleware/config/dev.properties` | DEV values only: `localhost:27018`, `museum_m2_sandbox`, plain-HTTP internal URLs. | VERIFIED |
| `middleware/core/src/main/resources/META-INF/microprofile-config.properties` | JNoSQL mapping limited to host/database. | VERIFIED |
| `middleware/pom.xml`, module `pom.xml` files | Java 21, Jakarta EE 11, JNoSQL 1.1.20, JJWT 0.12.6, five buildable modules. | VERIFIED |
| `jnosql-mongodb-1.1.20.jar` (local Maven cache, read-only inspection) | Supported keys include `jnosql.mongodb.url`, `.user`, `.password`, `.authentication.mechanism`, `.authentication.source`, `.application.name`. | VERIFIED |
| `middleware/M2_RUNTIME_ACCEPTANCE.md` | DEV acceptance: five deployments `OK`, HTTPS public contexts, internal service token enforced, Mongo `UP`; rollback drill **not run**. | DOCUMENTED |
| `middleware/docker-compose.dev.yml`, `middleware/docker-compose.m2-sandbox.yml` | DEV/sandbox MongoDB on `127.0.0.1:27018`, no authentication, throwaway volume. | VERIFIED |
| `docker-compose.yml` (root) | DEV IoT chain: Mosquitto `127.0.0.1:1883` without auth, Node-RED `127.0.0.1:1880`. | VERIFIED |
| `mosquitto/docker-compose.prod.yml` | PROD chain: only `8883` published; Node-RED editor loopback-only; mounts TLS certs, passwd, ACLs. | VERIFIED |
| `mosquitto/config/mosquitto.prod.conf`, `mosquitto/README.md` | TLS 8883, per-device accounts, per-device publish ACL, certificate generation procedure. | VERIFIED |
| `contracts/openapi.yaml` | 15 paths / 18 operations; server `https://api.smartmuseum.test`; `bearerAuth` (JWT) and `serviceToken` (`X-Service-Token`). | VERIFIED |
| `contracts/INTEGRATION-CONTRACT.md` | P1↔P2 ingestion contract and P2/P3 boundaries. Contains a token-attribution inconsistency (Section 4.6). | VERIFIED |
| `.github/workflows/middleware-ci.yml` | Only CI: `mvn -B -f middleware/pom.xml verify` on `middleware/**`. No deploy job. | VERIFIED |
| `.gitignore` | Excludes `.env`, `middleware/config/*.env`, `*.war`, `target/`, `mosquitto/config/passwd`, `mosquitto/certs/`. | VERIFIED |
| `README.md` | Component inventory, architecture diagram, Nginx/WildFly intent, statement that production Nginx/certificates are absent. | DOCUMENTED |
| `DOCS/Smart_Museum_Architecture_Technique_Contraintes.pdf` | Course architecture: **one** Linux IaaS VM hosting broker, Node-RED, WildFly, MongoDB and the PWA web server; **only TCP 443 (HTTPS/WSS) and 8883 (MQTT/TLS) exposed externally**; Nginx → WildFly HTTP 8080 internal; WildFly → MongoDB 27017 internal; GitHub → VM by `git clone`/`git pull` with a read-only deploy key; WildFly 41.0.1.Final / Java 21; budget stated as "une VM Cloud (offre gratuite ou crédits étudiants)". | DOCUMENTED |
| `DOCS/M2_IMPLEMENTATION_HANDOFF.md` | PROD HTTPS internal-service requirement, secret handling rules, secret inventory. | DOCUMENTED |
| `DOCS/P1_IOT_AUDIT.md` | P1 production broker configuration complete at config level; VM connection tests still pending. | DOCUMENTED |
| `gateway-agent/systemd/agent.env.example`, `gateway-agent/README.md` | Gateway production MQTT settings: `8883`, TLS enabled, CA path, device account. | DOCUMENTED |
| `report.md` | **Stale.** Claims a single backend WAR and no broker/Node-RED. Contradicted by `jboss-web.xml`, module POMs and Docker Compose. Not used as evidence. | REJECTED |

Tooling observed on the assessment machine (informational only, **not** a provider decision): `aws` CLI present; `gcloud`, `az`, `terraform`, `nginx`, `mongosh` absent; Java 21 and Maven present; Docker present. The presence or absence of a CLI on one workstation must not be used to select a provider.

---

## 4. Existing architecture and current-state findings

### 4.1 Deployed artifacts and host mapping — VERIFIED

| WAR | Context root | Undertow server | Virtual host | DEV alias | Public in DEV |
|---|---|---|---|---|---|
| `smart-museum-core.war` | `/core` | `internal-server` | `internal-host` | `localhost` | No |
| `smart-museum-iam.war` | `/iam` | `internal-server` | `internal-host` | `localhost` | No |
| `smart-museum.war` | `/api` | `default-server` | `api-smartmuseum-host` | `api.smartmuseum.test` | Yes |
| `smart-museum-client.war` | `/` | `default-server` | `smartmuseum-host` | `smartmuseum.test` | Yes |
| `smart-museum-admin.war` | `/` | `default-server` | `admin-smartmuseum-host` | `admin.smartmuseum.test` | Yes |

Because CORE and IAM are pinned to a separate Undertow server whose interface is `127.0.0.1`, they are not reachable through the public listeners under any `Host` header. This is a real isolation boundary, not a routing convention.

### 4.2 Current DEV listeners and ports — VERIFIED

| Listener | Bind | Port | Purpose |
|---|---|---|---|
| `default-server` HTTP | `127.0.0.1` (public interface) | 80 | Redirects to HTTPS via `https-redirect` filter |
| `default-server` HTTPS | `127.0.0.1` | 443 | DEV TLS (mkcert certificate) |
| `internal-server` HTTP | `127.0.0.1` (internal interface) | 8080 | CORE/IAM service calls only |
| Management HTTP | `127.0.0.1` | 9990 | `jboss-cli` administration |

All bindings are loopback on the developer machine. This is a **DEV** layout and must not be carried to production unchanged: WildFly and Nginx cannot both own 80/443.

### 4.3 Runtime configuration contract enforced by code — VERIFIED

This is the most consequential finding in the assessment.

`ApiRuntimeConfiguration.validate()` runs at application start and, when `SMART_MUSEUM_ENV=prod`:

- requires `CORE_SERVICE_URL` and `IAM_SERVICE_URL` to be **HTTPS** URLs;
- requires every `CORS_ALLOWED_ORIGINS` entry to be an HTTP(S) origin without path, query or fragment, and **HTTPS** in `prod`;
- requires `INTER_SERVICE_TOKEN` and `INGEST_SERVICE_TOKEN` to be at least 32 characters.

`RuntimeConfiguration` (CORE) and `IamRuntimeConfiguration` (IAM) additionally, in `prod`:

- reject a host containing `:27018`;
- reject database names `museum_m2_sandbox` and `museum`;
- require `SEED_DEVICES=false`;
- validate JWT signing material and issuer.

Consequence: the plan's previous statement that `CORE_SERVICE_URL` / `IAM_SERVICE_URL` remain `http://127.0.0.1:8080/...` in production was **inconsistent with the code**; it has been corrected in `CLOUD-DEPLOYMENT-PLAN.md` (Section 3.4 and 5.3). `internal-server` has no HTTPS listener and no keystore. A production deployment therefore needs either:

- **(a)** an HTTPS listener on `internal-server`, either by replacing the plain HTTP listener on 8080 or by adding a new loopback HTTPS listener on a separate port, with a certificate the API trusts (internal CA or a certificate for a private hostname), or
- **(b)** a loopback TLS-terminating proxy in front of `internal-server`, or
- **(c)** a deliberate, reviewed code change to relax the HTTPS guard for loopback-only traffic.

Option (c) weakens a deliberate security control and is **not recommended**. Option (a) is the smallest change consistent with the existing design. A listener and an HTTPS listener cannot share the same socket binding, so the port decision must be explicit. This gap is recorded in D6 and corrected in the companion plan.

### 4.4 Repository tooling reality — VERIFIED

- **Build:** `deployment/build-all.ps1` invokes `mvn.cmd` and `npm.cmd` and hard-codes the DEV API origin into the PWA build. It is Windows-only.
- **Artifacts:** `.gitignore` excludes `*.war` and `target/`. Therefore the course's "clone/pull on the VM" deployment model cannot ship pre-built artifacts; the VM must build, or a CI artifact path must be introduced.
- **CI:** the only workflow runs `mvn verify` for `middleware/**`. It does not build the PWAs, does not produce or upload artifacts, and does not deploy.
- **Rollback:** `rollback-api.ps1` is guarded and restores only the API WAR. There is no rollback procedure for CORE, IAM, Client, Admin, Nginx configuration, or the database.
- **Deployment verification:** `check-deployments.ps1` and `test-m2-runtime.ps1` are DEV-oriented and write to the DEV sandbox.

### 4.5 P1 messaging chain — VERIFIED (configuration), DOCUMENTED (runtime)

- DEV: Mosquitto `127.0.0.1:1883`, no authentication, loopback only.
- PROD configuration: `8883` with TLS, per-device accounts, per-device publish ACL, internal listener `1883` reachable only inside the Docker network, Node-RED editor bound to loopback. Only `8883` is published.
- P1's own audit marks 8883 as "done (config)" and the gateway/Node-RED connection tests as "to verify on the VM".
- The gateway expects `MQTT_HOST`, `MQTT_PORT=8883`, `MQTT_TLS_ENABLED=true`, `MQTT_TLS_CA_CERTS`, `MQTT_USERNAME` (= `deviceId`), `MQTT_PASSWORD`.

So the broker is production-configured but never production-run. The **infrastructure** question — whether the Internet may reach 8883 — is unanswered and belongs to P1.

### 4.6 Discrepancies and documentation defects found

| # | Finding | Impact | Action taken |
|---|---|---|---|
| 1 | Plan states `CORE_SERVICE_URL`/`IAM_SERVICE_URL` stay `http://127.0.0.1:8080` in production, but `ApiRuntimeConfiguration` requires HTTPS in `prod`. | Production startup failure or a weakened security guard. | **Corrected** in `CLOUD-DEPLOYMENT-PLAN.md` (minimal factual edit, Section 3.4 and 5.3). |
| 2 | `contracts/INTEGRATION-CONTRACT.md` states that `POST /api/things` uses `INTER_SERVICE_TOKEN`, but `ThingResource` is annotated `@ServiceTokenRequired` and `ServiceTokenFilter` validates only `INGEST_SERVICE_TOKEN`. The same contract also says `ServiceTokenFilter` protects `/api/devices/{id}/approve`, `/reject` and `/location`, but `DeviceResource` is annotated `@UserAuthenticated` (JWT bearer) at class level. | Contract misdescribes which credential a caller must present, on a public endpoint and on three admin endpoints; risk of a wrong credential being provisioned, rotated or documented for P1/P3. | **Not edited** (out of this milestone's edit scope). Recorded as an open defect for the contract owner. |
| 3 | Repository documents and `M2_RUNTIME_ACCEPTANCE.md` state "WildFly 42"; the installed server on the assessment machine is `wildfly-41.0.1.Final`, and the architecture PDF also names 41.0.1.Final. | Version ambiguity in runbooks; no `standalone.xml` was readable at the assumed path, so the installed configuration could not be re-inspected. | Recorded as a documentation defect. Production runbook must pin an explicit, verified WildFly version. |
| 4 | `report.md` describes a single-WAR backend with no broker. | Misleading if used as a planning input. | Rejected as evidence; not modified. |
| 5 | Production JNoSQL authentication keys are supported by the driver but not mapped in `microprofile-config.properties`. | Any authenticated production MongoDB needs a configuration change not yet written. | Recorded in D3 and Section 12. |

---

## 5. Decision analysis D1–D7

### D1 — Cloud provider and region

**Status: OPEN.** No provider or region is specified anywhere in the repository. The architecture document requires only "Cloud IaaS". The presence of one provider's CLI on a workstation is not a requirement.

Repository-derived requirements that any candidate must satisfy:

| Requirement | Source | Class |
|---|---|---|
| Linux VM, Java 21 capable, ≥4 GB RAM, ≥2 vCPU, ≥50 GB SSD | `deployment/CLOUD-DEPLOYMENT-PLAN.md` §11 | DOCUMENTED |
| Static public IPv4 address | DNS + TLS depend on a stable address | PROPOSED |
| Security groups / firewall able to deny all inbound except 80/443 (+22 restricted, +8883 conditional) | Plan §3.5, architecture PDF | DOCUMENTED |
| Ability to keep 8080/8081/8443/9990/27017/1883/1880 unreachable from the Internet | Plan §3.5 | DOCUMENTED |
| Outbound 443 (package updates, ACME, optional managed MongoDB TLS) | Plan §3.5 | DOCUMENTED |
| Persistent block storage + snapshot/backup capability | Backup requirement | PROPOSED |
| Basic monitoring and log access | Operational requirement | PROPOSED |
| Secret storage with access control and audit | D4 | PROPOSED |
| Single-VM billing model acceptable to the team | Architecture PDF | DOCUMENTED |
| Budget expressed as free tier or student credits | Architecture PDF: "une VM Cloud (offre gratuite ou crédits étudiants)" | DOCUMENTED as a **requirement**; eligibility itself **NOT VERIFIED** |

Comparison, restricted to what can be stated without asserting unverified prices or eligibility:

| Criterion | GCP | AWS | Azure | Evidence status |
|---|---|---|---|---|
| General-purpose VM service | Compute Engine | EC2 | Virtual Machines | EXTERNAL-UNVERIFIED product names; all three offer the capability |
| 4 GB / 2 vCPU class shape | A medium general-purpose machine type exists in this class | A `*.medium` general-purpose instance exists in this class | A `*2*s`-class general-purpose size exists in this class | **NOT VERIFIED** against current provider sizing docs |
| Free tier adequate for the full stack | Not adequate (entry shapes are ~1 GB) | Not adequate | Not adequate | **NOT VERIFIED**; treat any free-tier claim as requiring a console check |
| Static public IP | Reserved/static external address | Elastic IP | Public IP resource | EXTERNAL-UNVERIFIED |
| Firewall model | VPC firewall rules | Security groups + NACL | Network security groups | EXTERNAL-UNVERIFIED |
| Block storage + snapshots | Persistent Disk + snapshots | EBS + snapshots | Managed Disks + snapshots | EXTERNAL-UNVERIFIED |
| Monitoring / logging | Cloud Monitoring / Logging | CloudWatch | Azure Monitor | EXTERNAL-UNVERIFIED |
| Native secret manager | Secret Manager | Secrets Manager | Key Vault | EXTERNAL-UNVERIFIED |
| Estimated monthly cost | **Requires provider quote** | **Requires provider quote** | **Requires provider quote** | No price is asserted in this record |

Region: the repository gives no region constraint. The project's institutional context (Tunisia) makes a nearby European region a plausible latency choice, but this is an **ASSUMPTION** and a team decision, not a finding.

Budget: the architecture document states the VM must come from a free tier or student credits. That is a **requirement** from the project owner, not a verified eligibility. Whether a free tier or student credit actually covers a 4 GB / 2 vCPU shape — and for how long — was **not** verified and must be checked in the provider console before any selection. A free-tier-only constraint would materially narrow D1 and may force the separation trade-offs discussed in D7.

**Recommendation:** keep **OPEN**. Do not select a provider on the basis of a free tier, a locally installed CLI, or an unquoted price estimate. Select on: quoted monthly cost for the exact shape and region, verified free-tier/credit coverage and expiry, static-IP and egress terms, snapshot/restore behaviour, secret-manager integration effort, and the team's operational familiarity. Decision owner: P2 lead + project owner (budget).

---

### D2 — Production domain and DNS

**Status: BLOCKED.** No production domain is evidenced. The only hostnames in the repository are `.test` (DEV) and `.invalid` (explicit non-resolvable placeholders in `prod.env.example` / `prod.properties.example`). There is no registrar record, no DNS zone file, no ACME configuration, and no production certificate. The only certificate in the repository is `deployment/smartmuseum-dev.crt`, the public half of a local mkcert CA, which is DEV-only.

**Required hostname set (PROPOSED, pending domain choice):**

| Hostname | Purpose | Backend |
|---|---|---|
| `<apex>` | Client PWA | `smartmuseum-host`, context `/` |
| `admin.<apex>` | Admin PWA | `admin-smartmuseum-host`, context `/` |
| `api.<apex>` | Public API | `api-smartmuseum-host`, context `/api` |
| `mqtt.<apex>` (conditional) | MQTT TLS 8883 | Only if P1 confirms public exposure |

**Required DNS records (PROPOSED, not created):**

- `A` (and `AAAA` only if the VM has a stable IPv6 address) for apex, `api`, `admin`, and conditionally `mqtt`, each pointing at the VM's static public address.
- No wildcard record unless a wildcard certificate is deliberately chosen.
- A `CAA` record if the chosen CA should be constrained.
- TTL low enough (e.g. 300 s) during cutover, raised afterwards.

**TLS requirements (PROPOSED):**

- One certificate covering apex, `api`, `admin` (and `mqtt` if used), or a wildcard.
- ACME HTTP-01 requires inbound TCP 80 to remain open for validation; DNS-01 avoids that but needs API credentials for the DNS provider, which then become a secret (D4).
- Automated renewal with a systemd timer or equivalent, plus a renewal test and a documented reload step for Nginx.
- Private key stored with restrictive permissions and never committed; keystore password handled as a secret.
- `.test` certificates must never be installed on the production host.

**Recommendation:** **BLOCKED** until the team registers or designates a domain and evidences control of its DNS. No DNS record, certificate or renewal job was created. Decision owner: project owner (domain acquisition and cost); P2 (record set, ACME, renewal).

---

### D3 — MongoDB topology

**Status: OPEN.**

**What the application actually requires — VERIFIED:**

- MongoDB 7-compatible server; JNoSQL 1.1.20 with the MongoDB driver.
- A single endpoint in `JNOSQL_MONGODB_HOST` (`host` or `host:port`) and a database name in `JNOSQL_DOCUMENT_DATABASE`.
- In `prod`, the host must not contain `:27018` and the database must not be `museum_m2_sandbox` or `museum`. `SEED_DEVICES` must be `false`.
- The driver supports `jnosql.mongodb.url`, `.user`, `.password`, `.authentication.mechanism`, `.authentication.source`, `.application.name`.
- The repository's `microprofile-config.properties` maps **only** host and database. **No production authentication wiring exists.** This is a gap, not a preference.

**Comparison:**

| Criterion | Managed (e.g. MongoDB Atlas) | Self-hosted on the same VM | Self-hosted on a separate private host |
|---|---|---|---|
| Operational complexity | Lower: provider runs replication, patching, failover | Highest: patching, backups, disk, monitoring are P2's | Medium: same work, better isolation |
| Authentication | Built in (SCRAM / X.509); must be enabled and wired in app config | Must be created and enforced manually | Must be created and enforced manually |
| Network isolation | Requires an IP access list and TLS; the VM's egress IP must be allowlisted | Loopback only — strongest isolation | Private network / VPC only |
| Backup | Automated snapshots on paid tiers; retention varies by tier | `mongodump`/filesystem snapshots must be scripted and tested | Same, but survives VM loss |
| Restore testing | Still P2's responsibility; no drill exists | No drill exists | No drill exists |
| Monitoring | Provider metrics + alerts | Must be built | Must be built |
| Cost | Tier-dependent; **requires quote** | Included in VM cost, but consumes RAM/CPU/disk | Extra host cost |
| Connectivity from the VM | Outbound 27017 over TLS | Loopback | Private network |
| Failure domain | Independent of the VM | Same VM as the application | Separate |

**Hard requirements either way (PROPOSED):** authentication enabled; network path private (loopback or private network, never a public 27017); TLS if the path leaves the host; automated backups with a documented retention; a **restore drill that has actually been executed**; disk-usage and connection monitoring; credentials issued through the chosen secret manager.

**Recommendation:** keep **OPEN**. Neither option is production-ready, because authentication is not wired, no backup exists, and no restore has been tested. Choose on: quoted cost at the required retention, whether the team wants to own database operations, and whether the VM's RAM budget can absorb MongoDB. The configuration change to add credentials is a prerequisite for either option and is **not** part of this milestone. Decision owner: P2 lead + project owner (cost/operations).

---

### D4 — Secret management

**Status: OPEN.**

**Secret inventory (names only, no values) — VERIFIED from `prod.env.example`, `M2_IMPLEMENTATION_HANDOFF.md`, `mosquitto/README.md`:**

| Secret | Consumer | Notes |
|---|---|---|
| `INGEST_SERVICE_TOKEN` | API (`ServiceTokenFilter`), Node-RED | ≥32 chars; also the credential for `POST /api/things` today |
| `INTER_SERVICE_TOKEN` | API → CORE/IAM, CORE/IAM filters | ≥32 chars |
| `JWT_SIGNING_KEY_BASE64` | IAM | ≥32 random bytes, Base64-encoded |
| `BOOTSTRAP_ADMIN_PASSWORD` | IAM bootstrap | Must not survive into steady state unchanged |
| MongoDB user password / connection URI | CORE, IAM | Not yet wired |
| TLS keystore path + password | WildFly (if internal HTTPS is adopted) | Not yet created |
| Nginx/ACME private keys, DNS-01 credentials | Nginx, ACME client | Not yet created |
| MQTT device passwords | Mosquitto `passwd`, gateway `agent.env` | P1-owned |
| CI/CD deployment credential (SSH key or deploy token) | Pipeline | Not yet created |

**Options:**

| Option | Strengths | Costs / risks | Fit |
|---|---|---|---|
| Provider-native secret manager (GCP Secret Manager / AWS Secrets Manager / Azure Key Vault) | Access control, audit trail, rotation hooks, versioning | Ties the deployment to D1; needs an instance identity or a bootstrap credential on the VM; per-secret/API pricing **requires quote** | Strong once D1 is fixed |
| HashiCorp Vault (self-hosted) | Provider-neutral, rich policy model | Another service to run, unseal procedure, backup; heavy for one VM | Poor fit at this scale |
| SOPS + age/KMS with secrets in Git | Simple, auditable diffs, no extra service | Requires disciplined key custody; plaintext exists on disk at deploy time | Viable fallback if no managed option is chosen |
| systemd `EnvironmentFile` / `LoadCredential` with root-only files | No new dependency | No audit, no rotation tooling, manual distribution | Acceptable only as an interim step, never as the end state |
| Container/Kubernetes secrets | — | No orchestrator in this architecture | Not applicable |

**Requirements (PROPOSED):**

- No secret in Git, in a WAR, in an image layer, in a shell history, or in a process listing.
- Secrets injected at deploy time from the manager into the WildFly process environment (the existing `Import-MuseumEnvironment.ps1` model, ported to Linux).
- Distinct secrets per environment; DEV values must never be promotable to production.
- Access control: only the deployment identity and the runtime identity can read each secret.
- Auditability: every read of a production secret is attributable.
- Rotation: documented procedure per secret, with a defined interval and a tested rollback if rotation breaks a consumer.
- JWT signing keys rotated with an overlap window so live tokens are not all invalidated at once.

**Recommendation:** **OPEN**, contingent on D1. Choose the provider-native manager if D1 lands on a hyperscaler; otherwise SOPS + age. Decision owner: P2 lead (security) with project owner sign-off.

---

### D5 — MQTT public exposure

**Status: PENDING P1 CONFIRMATION.** This is a P1 decision; P2 documents the infrastructure consequences only.

**What the repository shows — VERIFIED:** the production Compose file publishes only `8883`, with TLS, per-device accounts and per-device publish ACLs; the internal listener stays inside the Docker network; the Node-RED editor is loopback-only; the gateway is configured for `mqtts` on 8883 with a CA file. P1's audit states the broker configuration is complete but that VM connection tests are still pending.

**The question P1 must answer:** must TCP 8883 be reachable from the public Internet?

**Options and infrastructure consequences:**

| Option | Firewall rule | DNS | Certificate | Residual risk |
|---|---|---|---|---|
| **A. Public 8883, restricted by source** | Inbound 8883 from the gateway egress range(s) only; default deny elsewhere | `mqtt.<apex>` (or gateways connect by IP) | Broker server certificate valid for the name the gateways use; CA distributed to gateways | Source-IP spoofing is impractical over TCP, but gateway egress IPs may be dynamic |
| **B. Public 8883, open to all** | Inbound 8883 from `0.0.0.0/0` | `mqtt.<apex>` required | Same | Internet-wide credential-stuffing and DoS surface; **not recommended** |
| **C. Private connectivity** (WireGuard/VPN, or gateways on the museum LAN reaching the VM over a private link) | No public 8883; VPN port only | Not required | Broker cert still required inside the tunnel | Added operational complexity for gateway onboarding |
| **D. Broker on a separate host** | 8883 on the broker host only | `mqtt.<apex>` → broker host | Same | Extra host and cost; better blast-radius isolation |
| **E. No remote MQTT** (gateways co-located with the broker) | No inbound 8883 | Not required | Internal only | Only viable if gateways are physically on the same network |

**P2 requirements regardless of option:** 8883 must never be open "temporarily"; the rule must exist in both the cloud firewall and the host firewall; the broker must not share a public listener with Nginx; if option A or B is chosen, the certificate for the broker name must be added to the certificate plan in D2; and the host firewall must not be relaxed to make gateway onboarding easier.

**Ownership:** P1 decides and owns broker exposure, accounts and ACLs. P2 owns the firewall rule, the DNS record and the certificate once P1 decides. No Mosquitto or Node-RED file was modified.

---

### D6 — Production WildFly and Nginx topology

**Status: PARTIAL.** The DEV configuration is verified and coherent. The production target is supportable, but three concrete gaps prevent it from being READY.

**Current configuration (VERIFIED):**

| Item | Current value |
|---|---|
| Public HTTP/HTTPS listeners | `default-server` on 80/443, bound to `127.0.0.1`, DEV certificate |
| Undertow listeners | `default-server` (http + https), `internal-server` (http only) |
| Virtual hosts | `default-host`, `api-smartmuseum-host`, `smartmuseum-host`, `admin-smartmuseum-host`, `internal-host` |
| WAR → hostname mapping | API `/api` → `api-smartmuseum-host`; Client `/` → `smartmuseum-host`; Admin `/` → `admin-smartmuseum-host`; CORE `/core` and IAM `/iam` → `internal-server`/`internal-host` |
| Management | `127.0.0.1:9990`, no public binding |
| Context isolation of CORE/IAM | Enforced by `server-instance`, not by a URL rewrite |

**Proposed production target (PROPOSED), evaluated against evidence:**

The course architecture document specifies the same shape: Nginx (TLS) on 443, Nginx → WildFly over HTTP 8080 **internal only, WildFly not exposed**, MongoDB 27017 internal, and only 443/8883 exposed externally. That matches the proposal below, with one exception: the PDF's internal WildFly hop is plain HTTP on 8080, which does **not** satisfy the API's PROD requirement for HTTPS `CORE_SERVICE_URL`/`IAM_SERVICE_URL`. The internal-server therefore needs its own HTTPS listener regardless of what Nginx → WildFly does for the public WARs.

| Element | Proposal | Verdict |
|---|---|---|
| Nginx owns public `0.0.0.0:80` and `0.0.0.0:443` | Consistent with the architecture PDF and with the port-conflict analysis | Supported |
| WildFly public HTTP listener rebinds to `127.0.0.1:8081` | Necessary; two processes cannot own 443 | Supported |
| WildFly public HTTPS listener removed or moved to `127.0.0.1:8443` | Necessary to free 443 | Supported |
| Nginx preserves the `Host` header | **Mandatory**: Undertow selects the WAR by virtual host, so a rewritten `Host` serves the wrong application or 404 | Supported, and a hard requirement |
| `/api/` routed only to `api-smartmuseum-host` | Matches `JaxRsApplication` `@ApplicationPath("/")` under context `/api` | Supported |
| `/core` and `/iam` **not** exposed publicly | Matches `server-instance` isolation and the internal-token model; the OpenAPI contract exposes neither | Supported |
| Management reachable only via SSH tunnel or an explicit admin allowlist | Matches current loopback binding | Supported |
| MongoDB never publicly reachable | Matches D3 requirements | Supported |
| CORE/IAM stay plain HTTP on `127.0.0.1:8080` | **Contradicted** by `ApiRuntimeConfiguration`, which requires HTTPS in `prod` | **Not supported — gap** |
| Undertow aliases updated from `.test` to production names | Currently hard-coded `.test` in the CLI files | **Missing — gap** |
| Nginx configuration exists in the repository | Does not exist | **Missing** |

**Gap resolution for the internal HTTPS requirement (PROPOSED, recommended):** add an `https-listener` to `internal-server` using a keystore whose certificate the API trusts (a private CA or a certificate for an internal name), and set `CORE_SERVICE_URL=https://<internal-name>:<port>/core` and `IAM_SERVICE_URL=https://<internal-name>:<port>/iam`. This keeps the security guard intact and keeps CORE/IAM off the public listeners. The alternative — a loopback TLS-terminating proxy — is acceptable but adds a moving part. Relaxing the guard is **not recommended**.

**Additional Nginx requirements (PROPOSED):**

- Separate `server` blocks per hostname; no default catch-all serving an application.
- `client_max_body_size` set explicitly; request timeouts aligned with the API's client timeouts.
- Security headers (`HSTS` only after HTTPS is proven stable, `X-Content-Type-Options`, `Referrer-Policy`, a restrictive `Content-Security-Policy` compatible with the PWAs).
- `proxy_set_header Host $host;` and `X-Forwarded-Proto`/`X-Forwarded-For` set correctly.
- No proxy route to `/core`, `/iam`, `:9990`, `:8081`, or the database.
- PWA caching rules that do not cache `index.html` or API responses indefinitely.
- Configuration validated with `nginx -t` before reload; reload, never restart, on certificate renewal.

**Recommendation:** adopt the target with the internal-HTTPS amendment, and treat "no Nginx config, no production alias set, no internal TLS listener" as the remaining work. Decision owner: P2.

### D6a — WildFly as the public edge, without Nginx (2026-12-04, supersedes the Nginx part of D6)

**Status: DECIDED by P2 (team decision of 2026-12-04); IMPLEMENTED in the repository; live server
migration pending** (`deployment/production/migrate-nginx-to-wildfly.sh`, run by the operator).

**Decision.** WildFly serves HTTP 80 and HTTPS 443 directly. Nginx is removed from the production
scripts. Everything else in D6 stays: the internal HTTPS `internal-server` for CORE/IAM on
127.0.0.1:8443, management on loopback, MongoDB never public.

**Deviation to note:** the course architecture document draws Nginx (TLS) in front of an internal
WildFly. With this decision, WildFly is itself the TLS endpoint exposed on 443. If the course
requires a reverse proxy, revert with `migrate-nginx-to-wildfly.sh --rollback` on the server and
revert the repository change.

| Former Nginx role | WildFly implementation (`wildfly-production.cli.template`) | Difference |
|---|---|---|
| Owns 0.0.0.0:80/443 | `default-server` listeners on interface `external`; the service runs as `smartmuseum` with only `CAP_NET_BIND_SERVICE` | — |
| TLS with Let's Encrypt | Elytron key store `public.p12`, written by `install-public-cert.sh` (certbot deploy hook) and reloaded with `key-store:load` + `key-manager:init` (no restart); TLS 1.2/1.3 | Certificate converted to PKCS12 |
| ACME HTTP-01 | `/.well-known/acme-challenge` file handler on the three hosts (`/var/www/letsencrypt`) | — |
| HTTP → HTTPS 301 | Expression filter `redirect(...)` | Status **302** instead of 301 (HSTS then pins HTTPS) |
| Host routing, `/api` only on the API host | Undertow virtual hosts (unchanged); CORE/IAM on `internal-server` | — |
| Unknown host or IP: 444 / TLS handshake refused | 404 on `default-host`; welcome page and EJB `http-invoker` removed | HTTPS by IP completes a handshake (certificate name mismatch), then 404 |
| HSTS, nosniff, Referrer-Policy, CSP | `response-header` filters (HSTS only on HTTPS) | — |
| `client_max_body_size 1m` | `max-post-size=1048576` on the HTTPS listener | Applies to all three hosts |
| `limit_req` 30/min per IP on `/api/auth/login` | `request-limit` filter: 5 concurrent, 20 queued | **Global, not per IP address**; BCrypt cost 12 still slows each attempt |
| `X-Forwarded-*` set by the proxy | No proxy: `proxy-address-forwarding=false` on public listeners (forged headers ignored); `true` only on the loopback 8180 health listener | — |

Verification: `deployment/tests/test-wildfly-edge.sh` (CI) and the `edge-*` checks of
`runtime-acceptance.sh` on the server.

---

### D7 — VM sizing and budget

**Status: NOT VERIFIED.** 4 GB / 2 vCPU / 50 GB SSD is a reasonable planning baseline and is consistent with the plan's rejection of 1 GB. It is **not** a measured capacity claim.

**Co-location analysis (PROPOSED):**

| Co-located workload | Memory driver | Notes |
|---|---|---|
| WildFly (5 WARs, Java 21) | JVM heap + metaspace + Undertow + Jakarta EE subsystems | The dominant consumer; heap must be bounded explicitly |
| MongoDB (if self-hosted) | WiredTiger cache + working set | Default cache sizing assumes a dedicated host and must be capped |
| Nginx | Small | Not a driver |
| Node-RED | Node.js runtime + flow state | Small but non-trivial |
| Mosquitto | Small per-connection | Small |
| OS, logs, package cache | — | Grows with retention |

4 GB is credible **only** if MongoDB is managed externally or its cache is capped, and if the JVM heap is bounded. If MongoDB, WildFly, Nginx, Node-RED and Mosquitto all share one 4 GB host without tuning, memory pressure and OOM kills are likely; 8 GB is the safer baseline in that case. 2 GB swap is an emergency cushion, not capacity.

Budget constraint: the architecture document states the VM must come from a free tier or student credits. If that constraint holds, it interacts directly with sizing — free tiers are commonly in the 1 GB class, which this project has already rejected. A free-tier VM may therefore be unusable as-is, and the realistic options are: (a) student credits on a paid shape, (b) an externalised managed MongoDB to fit a smaller VM, or (c) splitting the broker onto a second host. Eligibility and limits were **not** verified.

**Separation options (PROPOSED):**

| Option | Effect |
|---|---|
| Managed MongoDB | Removes the largest co-tenant and its backup burden; adds recurring cost |
| Separate broker host | Isolates P1's Internet-facing surface; adds a host and cost |
| Keep everything on one VM | Cheapest; concentrates failure domains and couples P1 and P2 release cycles |

**Measurements required before any capacity claim (none performed):**

1. Steady-state RSS of the WildFly JVM with all five WARs deployed, under representative request load.
2. Peak RSS during deployment and during a PWA rebuild on the VM.
3. MongoDB resident memory and cache hit ratio under representative read/write volume.
4. Sustained CPU during login, ingest, and dashboard query bursts.
5. Disk growth per day for logs, MongoDB data, and backups; projected 90-day usage.
6. Backup and restore duration and the disk headroom they require.
7. Network egress per month for PWA assets, API traffic, and MQTT.
8. Behaviour at the chosen swap size under memory pressure.

**Recommendation:** plan on **4 GB / 2 vCPU / 50 GB SSD with a documented scale-up trigger to 8 GB**, and treat 8 GB as the baseline if MongoDB is co-located and untuned. Budget must come from a provider quote, not from this document. Decision owner: P2 lead + project owner (budget).

---

## 6. Recommended target architecture

Supported by repository evidence and the course architecture document. Everything here is **PROPOSED** and unimplemented.

```
                        Internet
                           |
        +------------------+------------------+
        |                                     |
   TCP 443 (and 80 for ACME/redirect)     TCP 8883 (conditional, P1)
        |                                     |
+-------v--------+                   +--------v---------+
|    Nginx       |                   |    Mosquitto     |
|  public 80/443 |                   |  TLS, accounts,  |
|  Host-aware    |                   |  per-device ACL  |
+-------+--------+                   +--------+---------+
        |                                     |
        | proxy_pass 127.0.0.1:8081           | 1883 internal only
        | Host header preserved               |
+-------v-------------------------+   +--------v---------+
| WildFly (loopback only)         |   |   Node-RED       |
|  default-server 127.0.0.1:8081  |   |  editor on       |
|   /api  -> api host             |   |  127.0.0.1 only  |
|   /     -> client host          |   +------------------+
|   /     -> admin host           |
|  internal-server 127.0.0.1:8080 |
|   /core, /iam (HTTPS listener)  |
|  management 127.0.0.1:9990      |
+----------------+----------------+
                 |
        +--------v---------+
        |     MongoDB      |
        | loopback or      |
        | private network  |
        | auth + TLS       |
        +------------------+
```

Invariants:

- Exactly one process owns public 80/443.
- WildFly is never directly reachable from the Internet.
- CORE and IAM are never routed by Nginx.
- MongoDB is never reachable from the Internet.
- Management is reachable only through an SSH tunnel or an explicit allowlist.
- 8883 exists only if P1 requires it, and then only from the agreed source ranges.

---

## 7. Open decisions and owners

| ID | Decision | Status | Owner | Blocking prerequisite |
|---|---|---|---|---|
| D1 | Cloud provider and region | OPEN | P2 lead + project owner | Written quotes for the exact shape/region; static-IP and egress terms |
| D2 | Production domain, DNS, TLS | BLOCKED | Project owner (domain) / P2 (DNS, TLS) | A registered or institutionally owned domain and evidenced DNS control |
| D3 | MongoDB topology | OPEN | P2 lead + project owner | Cost/operations choice; credential wiring; restore drill |
| D4 | Secret manager | OPEN | P2 lead (security) | D1 outcome |
| D5 | MQTT 8883 public exposure | PENDING P1 CONFIRMATION | **P1** | P1's written answer on exposure and source ranges |
| D6 | WildFly/Nginx production topology | PARTIAL | P2 | Nginx config, production aliases, internal HTTPS listener |
| D7 | VM sizing and budget | NOT VERIFIED | P2 lead + project owner | The eight measurements in D7; provider quote |

Additional open items that are not D1–D7:

| Item | Status | Owner |
|---|---|---|
| Fix the credential attribution in `contracts/INTEGRATION-CONTRACT.md` (`POST /api/things` uses `INGEST_SERVICE_TOKEN`; device approve/reject/location use JWT bearer, not the service token) | OPEN | Contract owner (P2) |
| Pin one verified WildFly version in runbooks | OPEN | P2 |
| Add production JNoSQL credential mapping | OPEN | P2 |
| Provide a Linux build/deploy path or a CI artifact path | OPEN | P2 |
| Confirm P3's final production origins for CORS | OPEN | P3 |

**No decision above is approved.** Nothing in this record should be cited as team approval.

---

## 8. Readiness matrix

Statuses are limited to READY, PARTIAL, OPEN, BLOCKED, NOT VERIFIED.

| Area | Status | Basis |
|---|---|---|
| Cloud provider | **OPEN** | No provider or region in the repository; prices, free-tier/student-credit eligibility and limits unverified |
| Production domain | **BLOCKED** | No registered domain or ownership evidence; `.test` is DEV-only, templates use `.invalid` |
| DNS ownership | **BLOCKED** | No zone, no registrar record, no DNS credentials |
| VM sizing and budget | **NOT VERIFIED** | 4 GB/2 vCPU/50 GB is a provisional baseline; no measurements, no quote |
| MongoDB topology | **OPEN** | Managed vs self-hosted undecided; authentication not wired; no backup or restore drill |
| Secret manager | **OPEN** | Provider-dependent; no manager configured |
| P1 MQTT exposure | **OPEN** | Pending P1 confirmation (documented as PENDING P1 CONFIRMATION) |
| WildFly production configuration | **PARTIAL** | DEV layout verified and coherent; production aliases, internal HTTPS listener and production CLI missing |
| Nginx configuration | **OPEN** | No configuration exists anywhere in the repository |
| Linux deployment procedure | **OPEN** | Build/deploy scripts are Windows-only; no Linux runbook |
| Public TLS | **BLOCKED** | Depends on the domain; only a DEV mkcert certificate exists |
| Backup and restore | **OPEN** | No production backup job; no restore drill |
| Rollback | **PARTIAL** | Guarded API-WAR rollback exists; no rollback for other WARs, Nginx or data; drill not run |
| CI/CD deployment | **OPEN** | CI runs `mvn verify` only; no artifact publishing, no deployment job |
| Monitoring and alerting | **OPEN** | `/api/health`, `/core/health`, `/iam/health` exist; no metrics, logs, or alerts |
| Credential rotation | **BLOCKED** | Rotation gate not satisfied; disclosed material treated as compromised |

**Distinguishing the four categories:**

- **Existing implementation (VERIFIED):** five WARs with host/context mapping; loopback-only CORE/IAM; DEV 80/443/8080/9990 layout; runtime configuration guards; internal service token; JWT authentication; Mosquitto production configuration; health endpoints; guarded API rollback; Maven CI.
- **Proposed architecture (PROPOSED):** Nginx as sole public listener; WildFly on 8081 loopback; internal HTTPS listener; managed or private MongoDB; provider-native or SOPS secret injection; Linux deployment runbook; CD pipeline.
- **Verified behaviour:** DEV acceptance results in `M2_RUNTIME_ACCEPTANCE.md`; code-level guards read directly; Compose port mappings read directly.
- **Unverified assumptions:** VM capacity; provider costs and eligibility; that P1 wants 8883 public; that P3's build will target a production origin; that a restore works.

---

## 9. Security and credential-remediation prerequisites

These are **gates**, not recommendations. Production must not begin until each is closed and evidenced.

### 9.1 Mandatory credential rotation gate

Previously disclosed credential material must be treated as **compromised**. No exposed value is reproduced, retrieved, printed or reused anywhere in this document. The gate is:

| # | Action | Evidence required |
|---|---|---|
| 1 | Generate new `INGEST_SERVICE_TOKEN` (≥32 chars) | New value stored only in the secret manager; old value revoked |
| 2 | Generate new `INTER_SERVICE_TOKEN` (≥32 chars) | Same |
| 3 | Generate a new `JWT_SIGNING_KEY_BASE64` (≥32 random bytes) | Old tokens invalidated deliberately; overlap window documented |
| 4 | Set a new `BOOTSTRAP_ADMIN_PASSWORD`; confirm it is changed after first login | Rotation record |
| 5 | Create new MongoDB credentials once D3 is decided | Secret-manager entry; access list updated |
| 6 | Create new TLS keystore and key material | Keystore password in the secret manager; file permissions restricted |
| 7 | Re-issue MQTT device passwords (P1) | `mosquitto/config/passwd` regenerated; old accounts removed |
| 8 | Create a dedicated CI/CD deployment credential | Least-privilege, scoped to the deploy path only |
| 9 | Confirm no secret exists in Git history reachable from `main` | History scan recorded (not performed in this milestone) |
| 10 | Confirm no secret exists in shell history, logs, tickets or chat exports used for the deployment | Attestation from each operator |

**Verified now:** `.env`, `middleware/config/*.env`, `mosquitto/config/passwd` and `mosquitto/certs/` are ignored and untracked at HEAD. That prevents *future* leakage; it does not undo a prior disclosure.

### 9.2 Additional production security prerequisites

- TLS 1.2+ only; no CBC-only suites; HSTS enabled only after HTTPS is proven.
- Nginx must not forward `Host` from an untrusted source to a default application; unknown hosts get a 444/404.
- Management (`9990`) never exposed publicly; SSH key-based only; password SSH disabled; root login disabled.
- Host firewall (ufw/nftables) **and** cloud security group both enforce the port matrix; neither alone is sufficient.
- MongoDB authentication enabled; no unauthenticated listener on any interface.
- Service tokens compared in constant time (already implemented) and never logged (already implemented).
- Log retention and access control defined; no secret in logs.
- Time synchronisation (NTP) enabled — TLS and JWT validation depend on it.
- Automatic security updates for the OS; a documented patch window.
- A defined incident path for a leaked credential: revoke, rotate, redeploy, review logs.

---

## 10. Risks and mitigations

| # | Risk | Likelihood | Impact | Mitigation |
|---|---|---|---|---|
| 1 | Production deployment fails at startup because `CORE_SERVICE_URL`/`IAM_SERVICE_URL` are not HTTPS | High if the plan is followed unchanged | High | Add an internal HTTPS listener (D6); corrected in the companion plan; verify at startup in a staging run |
| 2 | A security guard is disabled to "make it work" | Medium | High | Treat the guard as immutable; any relaxation requires a written P2 decision and review |
| 3 | Nginx rewrites `Host`, serving the wrong WAR | Medium | High | `proxy_set_header Host $host`; per-host `server` blocks; smoke test each hostname |
| 4 | `.test` hostnames or DEV certificates leak into production | Medium | High | Production alias set and production certificate are explicit gates; `.test` certificate never installed on the VM |
| 5 | Domain not obtained in time, blocking TLS and DNS | High | High | Start the domain decision first; it gates the most downstream work |
| 6 | Disclosed credentials reused in production | Medium | Critical | Section 9.1 gate; no production start without evidence |
| 7 | 4 GB VM exhausts memory with everything co-located | Medium | High | Cap JVM heap and WiredTiger cache; measure; scale to 8 GB or externalise MongoDB |
| 8 | MongoDB has no tested restore | High | Critical | Restore drill before production; documented RPO/RTO |
| 9 | 8883 opened broadly to unblock a demo | Medium | High | D5 must be answered in writing; source-restricted rule only; both firewall layers |
| 10 | Deployment is a manual Windows-only process | High | Medium | Linux runbook or CI artifact delivery; no production deploy from a developer workstation |
| 11 | Rollback covers only the API WAR | High | Medium | Extend rollback to all five WARs and Nginx config; run a drill |
| 12 | No monitoring, so failures are discovered by users | High | Medium | Health checks plus external uptime probe and log/metric collection before go-live |
| 13 | Cost overrun from unquoted assumptions | Medium | Medium | Provider quote before provisioning; budget alert on the account |
| 14 | P1 and P2 release cycles collide on one VM | Medium | Medium | Define a deploy window and a shared change log, or separate hosts |
| 15 | Stale documents (`report.md`, WildFly 42 vs 41) mislead operators | Medium | Low | Mark stale docs; pin versions in the production runbook |

---

## 11. Cost methodology and assumptions

**No price in this document is a quote, and none should be used for budgeting.** The companion plan contains approximate ranges explicitly labelled as unverified; they are retained as order-of-magnitude context only.

**Methodology — compute the monthly total as:**

```
monthly = VM(shape, region)
        + block storage(GB, tier)
        + snapshots(retained GB)
        + static IP (attached / unattached)
        + egress(GB out)
        + managed MongoDB (tier, storage, backup retention)   [if D3 = managed]
        + secret manager (secrets, API calls)                  [if D4 = managed]
        + DNS zone and query volume                            [D2]
        + certificate authority                                [normally zero for ACME]
        + monitoring/log retention                             [if beyond free allowance]
        + backup storage off-host
```

**Inputs that must come from a provider quote or console, not from this record:**

1. Hourly or monthly price of the exact 4 GB / 2 vCPU shape in the chosen region.
2. Price of the 8 GB alternative shape.
3. Block-storage price per GB-month and snapshot price per GB-month.
4. Static IP price, including the unattached-address charge.
5. Outbound egress price per GB and any included allowance.
6. Managed MongoDB tier price at the required retention, plus backup storage.
7. Secret-manager price per secret and per 10k API calls.
8. Whether the free tier or student credits named by the architecture document actually cover the required 4 GB shape — the amount, the expiry date, and what happens on expiry. This is the project's stated budget model, so it gates D1.
9. Tax/VAT treatment for the billing entity.
10. Currency and exchange-rate assumption used in the budget.

**Assumptions to state explicitly in any budget:** one VM; one static IPv4; 50 GB block storage; snapshots retained 7–30 days; low traffic (a demonstration/pilot, not a public launch); MongoDB either self-hosted on the VM or on the smallest managed tier that supports backups; a single domain; ACME certificates at no monetary cost.

**Excluded from the cost model:** engineering time, domain purchase price, hardware for gateways, LLM inference, and any P3 hosting.

---

## 12. Implementation sequence after approval

Each phase lists its exit evidence. No phase starts before the previous gate is met. Nothing in this sequence was executed.

| Phase | Work | Exit evidence | Gate |
|---|---|---|---|
| 0 | Close the rotation gate (Section 9.1) | Rotation record; no exposed value in use | Mandatory before any production secret exists |
| 1 | Decide D1 (provider/region) and D2 (domain/DNS owner) | Written decision; quote attached; free-tier/student-credit coverage and expiry verified in the console | Unblocks everything below |
| 2 | Decide D3 (MongoDB) and D4 (secret manager) | Written decision | Unblocks configuration work |
| 3 | Obtain P1's D5 answer | Written P1 confirmation of exposure and source ranges | Unblocks firewall and certificate scope |
| 4 | Fix the production configuration contract: internal HTTPS listener, production aliases, JNoSQL credential mapping | CLI/config files reviewed; startup succeeds in a non-production environment with `SMART_MUSEUM_ENV=prod` | Depends on 1–3 |
| 5 | Author the Nginx configuration and TLS/ACME procedure | `nginx -t` passes; a staging handshake succeeds; renewal tested | Depends on 2 |
| 6 | Provision the VM and harden it (SSH, firewall, NTP, updates, non-root deploy user) | Port scan from the Internet shows only the approved ports | Depends on 1 |
| 7 | Establish backup and restore for MongoDB and for WAR/config state | A restore drill has been executed and timed | Depends on 2, 6 |
| 8 | Produce the Linux deployment runbook (build-on-VM or CI artifacts) | A clean deployment from a fresh checkout succeeds on the VM | Depends on 6 |
| 9 | Add monitoring and alerting (uptime, disk, memory, certificate expiry, Mongo health) | An induced failure produces an alert | Depends on 6 |
| 10 | Extend rollback to all five WARs and Nginx config; run a rollback drill | Drill record with timings | Depends on 8 |
| 11 | Add a CD job (build → artifact → deploy) with the least-privilege credential | Pipeline deploys to staging and is manually approved for production | Depends on 8, 9 |
| 12 | Production acceptance: all hostnames, TLS, auth, ingest, isolation, rollback | Signed acceptance checklist | Depends on all |

---

## 13. Items explicitly excluded from this milestone

- Any cloud resource, account, subscription, billing relationship, or quota request.
- Domain registration, DNS record creation, zone transfer, or registrar configuration.
- Certificate issuance, renewal, replacement, or installation.
- Credential generation, rotation, revocation, or retrieval.
- Changes to WildFly, Nginx, Docker, MongoDB, Mosquitto, Node-RED, or any runtime configuration.
- Application deployment, undeployment, restart, or health-check execution against a live service.
- Database writes, migrations, seeding, or restore execution.
- Any modification to P1 code/configuration (gateway agent, Node-RED, Mosquitto) or P3 code/configuration (Client and Admin PWAs).
- Any modification to `contracts/` content, including the credential-attribution defect in `contracts/INTEGRATION-CONTRACT.md` (recorded, not edited).
- Fixing `report.md`, the WildFly 41/42 discrepancy, or any other stale document.
- Load testing, capacity benchmarking, or cost quoting.
- Git staging, committing, or pushing.

---

## 14. Change log for the companion plan

One factual inconsistency was found and corrected in `deployment/CLOUD-DEPLOYMENT-PLAN.md`. The edit is minimal and limited to the two places where the plan asserted that `CORE_SERVICE_URL` and `IAM_SERVICE_URL` remain plain HTTP in production, plus the internal-server row of the proposed layout table.

**Reason:** `ApiRuntimeConfiguration` enforces HTTPS for both URLs when `SMART_MUSEUM_ENV=prod`. Leaving the plan as written would either fail production startup or invite an operator to disable the guard. The correction states that an internal HTTPS listener (or an equivalent loopback TLS terminator) is required, and that CORE/IAM remain off the public listeners either way.

No other content of the plan was altered.
