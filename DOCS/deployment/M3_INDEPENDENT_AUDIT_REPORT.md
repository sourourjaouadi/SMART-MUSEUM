# M3 — Independent Implementation Audit & Completion Assessment

Smart Museum IoT — Deployment Preparation

| Item | Value |
|---|---|
| Audit date | 2026-11-30 |
| Scope | M3 (Linux deployment preparation), P2 ownership |
| Method | Read-only inspection of the working tree, Git index and history, existing build output and logs; non-destructive local checks |
| Audited object | Working tree of `main` at `e0fba8a` plus **uncommitted** M3 changes |
| Claim under verification | `DOCS/deployment/M3_DEPLOYMENT_PREPARATION_REPORT.md` |

> Path note: the brief refers to `docs/deployment/`. The repository directory is `DOCS/deployment/`.
> This report is written there. On Linux the path is case-sensitive.

---

## 1. Executive verdict

**M3 CONDITIONALLY COMPLETE — SPECIFIC ACTIONS REQUIRED.**

The M3 engineering work exists in the working tree and is technically sound:

- The API's internal HTTPS client trusts only the internal certificate and keeps host name verification.
- CORE and IAM map all four MongoDB authentication settings, using property names checked against the JNoSQL 1.1.20 jar.
- The production WildFly 42 / Java 21 configuration is consistent and bound to loopback.
- One Linux build script produces and verifies all five WARs.
- The CI producer and the CD consumer now use the same artifact name.

Local evidence is real. A Maven build (93 tests, 0 failures) and both PWA builds ran on this machine, and the five WARs exist. I re-verified them independently.

M3 is not unconditionally complete for three reasons:

1. **None of the M3 work is committed or on GitHub.** That is 21 modified tracked files and 14 untracked files. The new `ci.yml`/`deploy.yml` artifact contract has never run on GitHub Actions, so no `smart-museum-ci-<run id>` artifact exists yet.
2. **The runtime evidence is not reproducible from the repository.** The WildFly 42 rehearsal, the RESTEasy TLS scenarios, ShellCheck, Docker Compose and actionlint results come from a "preparation environment" that left no logs here. That rehearsal used **stub** CORE/IAM WARs. Authenticated MongoDB together with the real CORE/IAM has never been exercised.
3. **Rotation of the compromised DEV `INGEST_SERVICE_TOKEN` is documented but not done.** It awaits authorization because the token is shared with P1.

None of these blocks **M4 (AWS provisioning)**. Items 1 and 2 must be closed before or during **M5**. Item 3 must be closed before **M8**.

---

## 2. Repository baseline

| Item | Value |
|---|---|
| Branch | `main` |
| HEAD | `e0fba8a61e60102a2962a734d46502672d5ffde4` ("report": adds the M0/M1 reports only) |
| Parent | `a5e02c3` (merge of `d04cec7` "feat: add deployment tooling and full-stack CI") |
| `core.autocrlf` | `true` |
| Tools available locally | JDK 11 (default on PATH) and JDK 21.0.13 (Temurin), Node 22.16.0, npm 10.9.2, Git Bash, Python 3 |
| Tools not available locally | `mvn` on PATH, `shellcheck`, `docker`, `actionlint`, `yamllint`, PyYAML/js-yaml |

### 2.1 Initial and final Git status

Identical at the start and at the end of the audit, apart from this report: 37 entries.

```text
 M .github/workflows/ci.yml
 M .github/workflows/deploy.yml
 M .gitignore
 M deployment/build-linux.sh
 M deployment/deploy-linux.sh
 M deployment/health-linux.sh
 M deployment/production/README.md
 M deployment/production/configure-wildfly.sh
 M deployment/production/create-secrets.sh
 M deployment/production/deploy-wars.sh
 M deployment/production/setup-server.sh
 M deployment/production/smart-museum-wildfly.service
 M middleware/README.md
 M middleware/api/src/main/java/tn/supcom/museum/api/config/ApiRuntimeConfiguration.java
 M middleware/api/src/main/java/tn/supcom/museum/api/service/InternalServiceClient.java
 M middleware/config/prod.env.example
 M middleware/config/prod.properties.example
 M middleware/core/src/main/java/tn/supcom/museum/core/config/RuntimeConfiguration.java
 M middleware/core/src/main/resources/META-INF/microprofile-config.properties
 M middleware/iam/src/main/java/tn/supcom/museum/iam/config/IamRuntimeConfiguration.java
 M middleware/iam/src/main/resources/META-INF/microprofile-config.properties
?? DOCS/deployment/M3_DEPLOYMENT_PREPARATION_REPORT.md
?? DOCS/deployment/M3_DEPLOYMENT_PREPARATION_REPORT.previous-20261130-114610.md
?? DOCS/deployment/M3_DEPLOYMENT_PREPARATION_REPORT.previous-20261130-114855.md
?? DOCS/deployment/M3_DEPLOYMENT_PREPARATION_REPORT.previous-20261130-114947.md
?? DOCS/deployment/M3_PRE_IMPLEMENTATION_FINDINGS-20261130-114610.md
?? DOCS/deployment/M3_PRE_IMPLEMENTATION_FINDINGS-20261130-114855.md
?? DOCS/deployment/M3_PRE_IMPLEMENTATION_FINDINGS-20261130-114947.md
?? DOCS/deployment/M3_PRE_IMPLEMENTATION_FINDINGS.md
?? deployment/.gitattributes
?? deployment/verify-release.sh
?? middleware/api/src/main/java/tn/supcom/museum/api/service/InternalTls.java
?? middleware/api/src/test/java/tn/supcom/museum/api/config/          (ApiRuntimeConfigurationTest.java)
?? middleware/api/src/test/java/tn/supcom/museum/api/service/         (InternalTlsTest.java)
?? middleware/core/src/test/java/tn/supcom/museum/core/config/MongoAuthenticationConfigTest.java
?? middleware/core/src/test/java/tn/supcom/museum/core/config/MongoAuthenticationValidationTest.java
?? middleware/iam/src/test/java/tn/supcom/museum/iam/config/          (2 test classes)
```

The final status adds exactly one untracked file: `DOCS/deployment/M3_INDEPENDENT_AUDIT_REPORT.md`.

Ignored, not in the status: `build/release/` (five WARs, `SHA256SUMS`, `release-manifest.json`) and `build/m3-run/` (logs of four M3 runs).

### 2.2 Attribution of local changes

- All 21 modified files and the 14 code/script/test untracked files match the M3 report's change list (§C). The diff content matches the described purposes. I attribute them to M3.
- The 8 `DOCS/deployment/M3_*` files are M3 documentation. 6 of them are timestamped duplicates from repeated runs (§7, L5).
- `report.md`, `checksums.txt`, `release-manifest.json`, `compute_checksums.py`, `test-cd-workflow.sh` and `verify-spec.ps1` at the root are **committed** in `d04cec7` and pre-date M3 (M3 finding F10). They were not touched.
- M3 modified no file under `gateway-agent/`, `node-red/`, `mosquitto/`, `pwa-client/` or `pwa-admin/`. The diff name list was checked.
- Line endings: `git diff --ignore-cr-at-eol --stat` equals `git diff --stat`. The large line counts in `ci.yml`, `deploy.yml` and `deploy-linux.sh` are real rewrites, not CRLF churn. `git ls-files --eol` shows `i/lf w/lf` for every `deployment/**/*.sh`.

### 2.3 Files inspected

All files above, plus:

- `deployment/production/{lib.sh, backup-db.sh, enable-https.sh, render-nginx.sh, wildfly-production.cli.template, server.env.example}`
- `deployment/production/mongo/{docker-compose.yml, create-app-user.js}`
- `deployment/production/nginx/*`
- `.github/workflows/{frontend-ci.yml, middleware-ci.yml}`
- The `jboss-web.xml` of all five WARs
- `middleware/pom.xml`
- The PWA sources that read `VITE_*`
- `build/m3-run/20261130-114947/*.log`
- `build/release/*`
- The JNoSQL 1.1.20 jars in `~/.m2`
- The M0 and M1 reports

**There is no M2 report in the repository.** The M2 facts used in §8 come from the M3 brief.

---

## 3. M3 implementation inventory

| File | Change | Purpose | Audit result |
|---|---|---|---|
| `middleware/api/.../service/InternalTls.java` (new) | Builds an `SSLContext` whose only trust anchors are the PEM certificate(s) in `INTERNAL_TLS_CA_CERT`. Wraps sockets and engines with `endpointIdentificationAlgorithm=HTTPS`. Caches the context per path. | Scoped internal trust | **Correct.** No trust-all, no verifier override |
| `middleware/api/.../service/InternalServiceClient.java` | `client()` applies `InternalTls` via `ClientBuilder.sslContext`. A TLS configuration error becomes a 503. | Use the trust in the JAX-RS client | **Correct.** Clients stay try-with-resources. The cause is not logged (L3) |
| `middleware/api/.../config/ApiRuntimeConfiguration.java` | `validate(Function env)`. PROD with HTTPS URLs requires a loadable `INTERNAL_TLS_CA_CERT`. | Fail at deploy time | **Correct** |
| `middleware/core/.../microprofile-config.properties`, `middleware/iam/...` (same) | Four `jnosql.mongodb.*` authentication keys bound to `${JNOSQL_…:}` | MongoDB authentication | **Correct.** Keys verified in the jar |
| `middleware/core/.../RuntimeConfiguration.java`, `middleware/iam/.../IamRuntimeConfiguration.java` | `mongoAuthentication()`: PROD requires user, password and source. A partial set is refused. The mechanism must be SCRAM. | Fail fast | **Correct.** The logic is duplicated in two modules (maintainability, not a defect) |
| 6 new test classes | 26 tests (TLS, API configuration, Mongo configuration/validation) | Evidence | **Run and passed** (build log). TLS tests do not exercise the JAX-RS client (M2) |
| `deployment/build-linux.sh` | Rewritten: tool checks; `mvn clean verify`; `npm ci`, tests and API-mode build ×2; PWA WARs; WAR content checks; `SHA256SUMS`; manifest | Single Linux build | **Correct**, run successfully (in Git Bash on Windows, §5) |
| `deployment/verify-release.sh` (new) | Five WARs, `SHA256SUMS`, manifest hash/size, API mode, tests not skipped, expected commit | Shared verification | **Correct.** Does not reject dirty-tree builds (M3) |
| `deployment/deploy-linux.sh`, `deployment/health-linux.sh` | Thin wrappers over `production/deploy-wars.sh` | Working entry points | **Correct.** Previous versions were broken (M3 F7, confirmed by the size of the diff) |
| `deployment/production/create-secrets.sh` | Removes the JVM-wide `cacerts` copy. Writes `INTERNAL_TLS_CA_CERT`. Checks `keytool` and the outputs. | Scoped trust | **Correct.** Not idempotent after a partial failure (L4) |
| `deployment/production/configure-wildfly.sh` | Removes the `standalone.conf` truststore injection. Checks `INTERNAL_TLS_CA_CERT`. | Scoped trust | **Correct** |
| `deployment/production/smart-museum-wildfly.service` | `-b 127.0.0.1 -bmanagement 127.0.0.1`, bounded `JBOSS_JAVA_SIZING`, `Wants=docker.service`, `TimeoutStopSec` | Bindings and memory | **Correct.** Heap 1 GB vs M1's 2 GB suggestion (M5) |
| `deployment/production/setup-server.sh` | Enforces Java 21. Writes a `JAVA_HOME` drop-in. | Java pinning | **Correct** |
| `deployment/production/deploy-wars.sh` | `--check` mode | Health reuse | **Correct** |
| `.github/workflows/ci.yml` | Rewritten: P1 test jobs (paths fixed), `release` job → `smart-museum-ci-${run_id}`, `verify-release` job | One deployable artifact | **Correct statically. Never executed on GitHub** (H1) |
| `.github/workflows/deploy.yml` | Rewritten: `workflow_dispatch` only, checks that the run is a successful `ci.yml` run, downloads with `run-id`, verifies. No secrets, no deploy. | Artifact consumer | **Correct statically.** No branch restriction (M4) |
| `deployment/.gitattributes` (new) | `*.sh text eol=lf` | LF scripts | **Correct.** Must be committed |
| `.gitignore` | `/build/` | Keep artifacts out of Git | **Correct** |
| `middleware/config/prod.env.example`, `prod.properties.example` | Real production non-secret values; `INTERNAL_TLS_CA_CERT` | Documentation | **Correct.** No secret values (checked with masking) |
| `deployment/production/README.md`, `middleware/README.md` | Versions, Linux build | Documentation | **Acceptable.** `middleware/README.md:58` keeps a DEV Windows path containing "41" (folder name only) |

---

## 4. Technical audit

### 4.1 M3.1 — Internal HTTPS client trust → *Correct and complete in code; implemented but insufficiently validated at runtime*

| Check | Expected | Actual / evidence | Assessment |
|---|---|---|---|
| SSLContext applied to the JAX-RS client | Yes | `InternalServiceClient.java:133-141`: `InternalTls.fromEnvironment().ifPresent(builder::sslContext)` | OK |
| Trust material = generated certificate | `internal.crt` from `create-secrets.sh` | `create-secrets.sh:33-38` creates `internal.p12` and exports PEM `internal.crt`. `create-secrets.sh:57` writes `INTERNAL_TLS_CA_CERT=$CONF/tls/internal.crt`. `InternalTls.java:96-131` loads PEM into an in-memory PKCS12 trust store. | OK. Compatible formats |
| Configurable path | Environment, not hardcoded | `INTERNAL_TLS_CA_CERT` (`InternalTls.java:45,74-77`) | OK |
| Host name verification kept | Yes | No `HostnameVerifier` set anywhere (grep of `middleware/**/*.java`). TLS-layer endpoint identification is forced (`InternalTls.java:133-146,149-212`). | OK, defence in depth |
| Certificate names vs URL | SAN covers `localhost` | `CN=localhost`, `SAN=dns:localhost,ip:127.0.0.1` (`create-secrets.sh:34`); URLs `https://localhost:8443/{core,iam}` (`create-secrets.sh:55-56`) | OK |
| Untrusted certificates rejected | Yes | PKIX trust manager with only the internal anchors. `InternalTlsTest` `rejectsAnUntrustedCertificate`, `doesNotTrustPublicAuthorities`, `verifiesTheHostNameInTheTlsLayer` passed (build log line 200). | OK (unit level) |
| Trust-all present | None | None found: no custom `X509TrustManager` implementation, no `NoopHostnameVerifier`, no JVM `trustStore` property | OK |
| PROD guard | Refuse a start without trust | `ApiRuntimeConfiguration.java` `internalTrust()`: PROD + HTTPS + no path → `IllegalStateException`; the path is loaded at startup | OK |
| SSL exceptions | Handled | Configuration errors → `ApiException(503)`. Handshake failures surface as `ProcessingException` (unchanged behaviour). | Acceptable. Cause not logged (L3) |
| Resources closed | Yes | Every call uses `try (Client c = client())`; `Response.close()` in `finally` | OK |
| File access at runtime | Readable by `smartmuseum` | `setup-server.sh:33-35` runs `chown -R smartmuseum` on `$CONF/tls`. `/etc/smart-museum` is `root:smartmuseum 0750`. | OK |
| Tests sufficient | Client path covered | `InternalTlsTest` uses `java.net.http.HttpClient` and raw `SSLSocket`, **not** RESTEasy `ClientBuilder`. The RESTEasy 7.0.5 scenarios and WildFly rehearsal are reported only from the external preparation environment (no logs in the repository). | **Gap (M2, M1)** |

Severity of the remaining gap: **MEDIUM**. It must be closed during M5 with the real CORE/IAM on WildFly 42.

### 4.2 M3.2 — MongoDB authentication → *Correct and complete in configuration; runtime unverified*

| Check | Evidence | Result |
|---|---|---|
| Four keys in CORE | `middleware/core/src/main/resources/META-INF/microprofile-config.properties:9-12` | OK |
| Four keys in IAM | `middleware/iam/src/main/resources/META-INF/microprofile-config.properties:9-12` (identical) | OK |
| Names valid for the JNoSQL version | `jnosql.version=1.1.20` (`middleware/pom.xml:24`). String constants extracted from `MongoDBDocumentConfigurations.class` in `jnosql-mongodb-1.1.20.jar` include `jnosql.mongodb.user`, `.password`, `.authentication.source`, `.authentication.mechanism`. `javap` of `MongoAuthentication` shows that it reads exactly these settings and calls `MongoCredential.createCredential`. | **Verified** |
| MicroProfile Config resolution | `MicroProfileSettings` uses `Config.getOptionalValue` (`javap`). `${VAR:}` with an empty default resolves to empty, which SmallRye treats as absent. DEV stays unauthenticated. | OK by inspection. Not executed in WildFly |
| Packaged | `smart-museum-core.war` → `WEB-INF/classes/META-INF/microprofile-config.properties` contains the authentication keys (unzip check) | OK |
| Consistency with user creation | `create-app-user.js:2-7` creates `MONGO_APP_USER` in `MONGO_APP_DATABASE` with role `readWrite`. `create-secrets.sh:43-44,50-54`: database and source `smart_museum_prod`, user `smartmuseum`, mechanism `SCRAM-SHA-256`. MongoDB 7 `createUser` enables SCRAM-SHA-256 by default. | Consistent |
| Same database for CORE and IAM | Both read `JNOSQL_DOCUMENT_DATABASE` from one `prod.env` | OK |
| Externalized | Values only in `/etc/smart-museum/prod.env` (generated on the server). `MongoAuthenticationConfigTest.containsNoCredentialValue`. | OK |
| Startup guard | `RuntimeConfiguration.mongoAuthentication` (core), `IamRuntimeConfiguration.mongoAuthentication` (iam). Tests: 5 + 5 passed. | OK |
| Runtime evidence | **None.** No authenticated MongoDB with the real CORE/IAM WARs has been run anywhere (the M3 report §D limitation) | **Gap (M1)** |

Observation: the MicroProfile environment-variable source would map `JNOSQL_MONGODB_USER` to `jnosql.mongodb.user` even without these lines. The explicit mapping is harmless and makes the contract visible.

### 4.3 M3.3 — WildFly and Java standardization → *Correct and complete*

| Check | Evidence | Result |
|---|---|---|
| WildFly 42.0.0.Final | `setup-server.sh:7-8` (version and SHA-1 of the archive) | OK. **The checksum was not independently re-verified offline (L8)** |
| No WildFly 41 in executable production config | grep: "41" appears only in DEV Windows paths (`middleware/README.md:58`, `deployment/test-m2-runtime.ps1:352`), historical handoffs and the root `report.md` | OK (historical/DEV only) |
| Java 21 | `setup-server.sh:12` (`openjdk-21-jre-headless`), `:16-19` (version check), `:46-48` (`JAVA_HOME` drop-in); `build-linux.sh:45-47`; CI `java-version: "21"` | OK |
| systemd unit | `smart-museum-wildfly.service`: `User=smartmuseum`, `EnvironmentFile=/etc/smart-museum/prod.env`, hardening (`NoNewPrivileges`, `ProtectSystem=full`, `ProtectHome`, `PrivateTmp`) | Valid syntax by inspection. `systemd-analyze verify` not available |
| Bounded JVM | `JBOSS_JAVA_SIZING=-Xms256m -Xmx1024m -XX:MetaspaceSize=96m -XX:MaxMetaspaceSize=384m` (`service:13`) | OK. M1 suggested `-Xmx2048m` for scenario A. To be sized in M4/M5 |
| HTTP 127.0.0.1:8180 | CLI template `:8` port 8180 on the `public` interface; `-b 127.0.0.1` (`service:15`) | OK |
| Internal HTTPS 127.0.0.1:8443 | CLI template `:16-20` (`interface=internal` 127.0.0.1, `internal-server`, `museumInternalSSC` TLS 1.2/1.3) | OK |
| Management 127.0.0.1:9990 | `-bmanagement 127.0.0.1` (`service:15`) | OK |
| Five WARs mapped to servers/hosts | CORE/IAM `jboss-web.xml` → `internal-server/internal-host`. API → `api-smartmuseum-host`. Client → `smartmuseum-host`. Admin → `admin-smartmuseum-host`. All match CLI template `:10-12,18-19`. | Consistent |
| Public HTTPS listener | Removed from `default-server` (`:6`); Nginx terminates TLS | OK |

### 4.4 M3.4 — Linux build and deployment preparation → *Correct; Linux execution not evidenced locally*

- **Builds all five:** `build-linux.sh:69-101`. One reactor build (`mvn clean verify`) for contracts, CORE, IAM and API. `npm ci` from the lockfiles, tests, then `VITE_DATA_MODE=api VITE_API_BASE_URL=$PUBLIC_API_URL npm run build` for each PWA. Each PWA WAR is built through its `deployment/pom.xml`.
- **Variable names verified in the frontend:** `pwa-client/src/services/api.js:190` and `pwa-admin/src/admin/services/adminApi.js:130` read `VITE_API_BASE_URL`. `VITE_DATA_MODE` is read in `dataSource.js`, `adminDataSource.js` and the login components. `PUBLIC_API_URL` is only the script/CI input name, mapped to `VITE_API_BASE_URL`. This is correct.
- **Missing or empty detection:** `:111` checks `-s`, `:112` checks the ZIP is valid, `:113-125` check required entries and the contracts JAR and refuse `.env`/`.p12`/`.key`. `set -euo pipefail` is on. Failures exit 1 (`die`).
- **Output paths:** `build/release/` (default) or `ARTIFACT_DIR`. Only the seven files the script writes are replaced.
- **Dependencies documented:** `build-linux.sh:13`; checked at `:45-59`.
- **Ubuntu 24.04 packages:** `openjdk-21-jre-headless`, `nginx`, `certbot`, `docker.io` and `docker-compose-v2` exist in 24.04 (universe for the last). The build host also needs Maven 3.9+ and Node 20.19+/22.12+. These are not installed by `setup-server.sh`, which is correct because the server is not a build host.
- **Executable bits:** `deployment/build-linux.sh`, `deploy-linux.sh` and `health-linux.sh` are `100644` in the index. `verify-release.sh` is untracked. All documentation and workflows invoke them with `bash …`, so nothing breaks (**L1**).
- **Line endings:** index and working tree are LF for all scripts. `deployment/.gitattributes` must be committed to keep it that way on Windows checkouts.
- **No development paths in production scripts:** grep found none. DEV paths exist only in `*.ps1` and READMEs.
- **Where the build ran:** the build that produced `build/release/` ran in **Git Bash on Windows**. The `SHA256SUMS` lines use the `*` binary marker that `sha256sum` writes on Windows, and the log lines are Windows paths. No log of a run on Ubuntu exists in the repository. The first Linux evidence will be the CI `release` job.

### 4.5 M3.5 — Five-WAR artifact validation → *Verified locally, with a provenance caveat*

| WAR | Size (bytes) | Content check (this audit) |
|---|---|---|
| `smart-museum-core.war` | 4,106,999 | contracts JAR ✓, MP config with Mongo authentication ✓, no secret files ✓ |
| `smart-museum-iam.war` | 6,425,829 | contracts JAR ✓, MP config ✓, no secret files ✓ |
| `smart-museum.war` | 61,890 | contracts JAR ✓, `InternalTls.class` ✓, no secret files ✓ |
| `smart-museum-client.war` | 98,782 | `index.html`, manifest, service worker, `jboss-web.xml` ✓; bundle contains `https://api.smartmuseum-iot.me/api` ✓; no `localhost:8080`, demo entry or `smartmuseum.test` ✓ |
| `smart-museum-admin.war` | 95,086 | same checks ✓ |

- `bash deployment/verify-release.sh build/release` → `verify-release: OK …` (exit 0).
- No source file under `.github`, `deployment`, `middleware/*/src`, `middleware/config`, `pwa-*/src` or `pwa-*/deployment` is newer than the WARs. The WARs reflect the current working tree.
- **Caveat (M3):** `release-manifest.json` records `git_commit: e0fba8a…` with `git_tracked_changes: true`. The WARs were built from uncommitted code, so they cannot be reproduced from any commit. `verify-release.sh` does not reject such a build. These local WARs **must not** be deployed. Deploy only CI-built artifacts.
- Names are consistent across `build-linux.sh:28`, `verify-release.sh`, `deploy-wars.sh:9`, `ci.yml:8-9` and `deploy.yml:10-11`.

### 4.6 M3.6 — GitHub Actions and artifact consistency → *Correct statically; never executed*

| Check | Evidence | Result |
|---|---|---|
| M1 mismatch still present? | Producer `ci.yml:96` `smart-museum-ci-${{ github.run_id }}`. Consumers `ci.yml:111` (same run) and `deploy.yml:75,77` (`name: smart-museum-ci-${{ inputs.ci_run_id }}`, `run-id: ${{ inputs.ci_run_id }}`, `actions: read`). | **Resolved** |
| All five WARs | The artifact is `build/release/` from `build-linux.sh`. `verify-release.sh` requires exactly five. | OK |
| Structure | Flat, seven files | OK |
| Checksums and manifest verified | `ci.yml:84,116`; `deploy.yml:83` (with the expected SHA from the run API) | OK |
| Manual deployment only | `deploy.yml:13-24`: `workflow_dispatch` only | OK |
| Separated from CI | `ci.yml` has no deploy step; `deploy.yml` only verifies | OK |
| Hardcoded secrets or SSH | grep of `secrets.`, `ssh`, `EC2` and keys: none (only a comment) | OK |
| YAML validity | Existing evidence: `build/m3-run/20261130-114947/workflows.log` has js-yaml JSON output for all four workflows. **This audit could not re-parse them** (no local YAML parser; a package download was declined). | Evidence exists. Not re-executed |
| Executed on GitHub | Changes uncommitted. **No run of the new `ci.yml` exists**, so no `smart-museum-ci-*` artifact exists. | **Gap (H1)** |
| Branch restriction in `deploy.yml` | Not enforced: any successful `ci.yml` run (`develop`, `pull_request`) is accepted. For PR runs, `head_sha` is not the merge commit that was built, so verification fails with a confusing error. | **M4**, to fix in M6 |

### 4.7 M3.7 — Security and secret handling

| Check | Evidence | Result |
|---|---|---|
| `.env` ignored | `.gitignore:1` (`git check-ignore -v .env`) | OK |
| `.env` tracked or in history | No `.env` file was ever added on any branch (`git log --all --diff-filter=A -- '*.env'` → none) | OK |
| Token in history | Only 2 historical literal assignments of `INGEST_SERVICE_TOKEN`, in `.env.example` (`60fa771`) and `backend/.env.example` (`6c9792a`). Both are classified as placeholders (values masked, not displayed). | OK |
| Private keys in history | 0 matches for `BEGIN … PRIVATE KEY` | OK |
| Local `.env` | **Absent on this machine** (also `middleware/config/dev.env`). The compromised value lives on another workstation or environment and cannot be verified here. | Noted |
| Hardcoded production credentials | None. Example files contain user, database and URLs only. | OK |
| Secret generation | `create-secrets.sh`: `umask 077`, refuses to overwrite `prod.env` (`:9`), `openssl rand -hex 32`, keytool password via `-storepass:env`, outputs to `/dev/null`, final message prints no value | OK |
| `prod.env` location and permissions | `/etc/smart-museum/prod.env`, root-owned `0600` (umask 077). systemd reads it as root. `/etc/smart-museum` is `root:smartmuseum 0750`. `tls/` is `0700` and owned by `smartmuseum`. | OK |
| Secrets in logs or WARs | `build-linux.sh` reads no secret. WAR check rejects `.env`/`.p12`/`.key`. `deploy.yml` gets only `github.token`. | OK |
| Token rotation | Procedure documented in the M3 report §H. **Not performed. Awaits authorization** (shared with P1 Node-RED). Production uses fresh random tokens, so production is not exposed. | **Open (M6 finding)** |
| Other | `backup-db.sh:8,18,24` passes the Mongo root password on a command line inside the container (pre-existing, L7). `ufw allow 8883` although MQTT is conditional (pre-existing, L6). | LOW |

### 4.8 M3.8 — Deployment chain consistency

| Link | Producer | Consumer | Consistent? |
|---|---|---|---|
| Certificate | `create-secrets.sh` → `$CONF/tls/internal.p12` and `internal.crt` | CLI `museumInternalKS` path `${env.TLS_KEYSTORE_PATH}` (= `internal.p12`); API `INTERNAL_TLS_CA_CERT` (= `internal.crt`); `deploy-wars.sh:39` `--cacert $CONF/tls/internal.crt` | ✓ |
| Mongo user | `mongo.env` `MONGO_APP_USER=smartmuseum`, `MONGO_APP_DATABASE=smart_museum_prod` → `create-app-user.js` | `prod.env` `JNOSQL_MONGODB_USER=smartmuseum`, source and database `smart_museum_prod` | ✓ |
| Mongo port | Compose `127.0.0.1:27017:27017` | `JNOSQL_MONGODB_HOST=localhost:27017`; `RuntimeConfiguration` rejects `:27018` in PROD | ✓ |
| WAR names | `build-linux.sh` | `deploy-wars.sh`, `verify-release.sh`, workflows | ✓ |
| Nginx → WildFly | `https.conf.template:31,46,62,66` `proxy_pass http://127.0.0.1:8180` | WildFly HTTP 8180 on 127.0.0.1 | ✓ |
| systemd env | `EnvironmentFile=/etc/smart-museum/prod.env` | written by `create-secrets.sh` at `$CONF/prod.env` (`CONF=/etc/smart-museum`) | ✓ |
| Frontend variables | `build-linux.sh:90` `VITE_API_BASE_URL`, `VITE_DATA_MODE` | PWA sources (§4.4) | ✓ |
| CORS | `prod.env` `https://$CLIENT_HOST,https://$ADMIN_HOST` | `ApiRuntimeConfiguration` CORS validation | ✓ |
| Deploy/rollback | `deploy-wars.sh` backs up current WARs with `SHA256SUMS` → `releases/previous`; restores on failure; `--rollback` | ✓ (backups accumulate without pruning, LOW) |
| Persistent storage | Docker named volume `smart-museum-prod-mongo-data` (Docker data root on the root disk) | M1 requires a **dedicated EBS volume** for MongoDB | **Not wired. M4 task (M5)** |
| Memory | No WiredTiger cache cap in compose | M1 scenario A: cap ≈ 1 GB on a 4–6 GB VM | **Open (M5)** |

No contradiction found between components in the M3-touched chain.

---

## 5. Test and validation results

### 5.1 Executed by this audit (read-only)

| # | Command | Status | Exit | Output | Validates |
|---|---|---|---|---|---|
| A1 | `git status --porcelain`, `git diff --stat`, `git diff --ignore-cr-at-eol --stat`, `git ls-files --eol …` | PASSED | 0 | 37 entries; real rewrites; LF everywhere | Baseline, line endings |
| A2 | `for f in deployment/*.sh deployment/production/*.sh; do bash -n "$f"; done` | PASSED | 0 | 12/12 OK | Bash syntax only |
| A3 | `bash deployment/verify-release.sh build/release` | PASSED | 0 | `verify-release: OK, commit e0fba8a…, API https://api.smartmuseum-iot.me/api, built 2026-11-30T10:51:38Z` | Package integrity, manifest, API mode |
| A4 | `unzip -Z1` / `unzip -p` of the five WARs (entries, API URL, forbidden strings, contracts JAR, Mongo keys, `InternalTls.class`, secret files) | PASSED | 0 | See §4.5 | WAR content, frontend configuration |
| A5 | `find … -newer build/release/smart-museum.war` | PASSED | 0 | No newer sources | Artifacts match the current tree |
| A6 | Extract JNoSQL 1.1.20 classes and run `javap -c` on `MongoAuthentication` and `MicroProfileSettings`; grep property constants | PASSED | 0 | Four keys present; `getOptionalValue` used | M3.2 property names |
| A7 | `git log --all` history checks (`.env` additions, `INGEST_SERVICE_TOKEN` literals masked, private keys) | PASSED | 0 | No `.env`; 2 placeholders; 0 keys | Secret history |
| A8 | `git check-ignore -v .env` | PASSED | 0 | `.gitignore:1` | `.env` protection |
| A9 | grep for trust-all / `HostnameVerifier` / `trustStore` / `ClientBuilder` | PASSED | 0 | Only the scoped implementation | No insecure TLS |
| A10 | `npx js-yaml` on the four workflows | NOT RUN | — | Package download declined | YAML validity (existing log used instead) |
| A11 | `mvn clean verify`, `npm ci`/build | NOT RUN | — | Would rewrite `target/`, `node_modules/`, `dist/`; `mvn` not on PATH | Avoided to keep the tree untouched; existing log used |
| A12 | ShellCheck, `docker compose config`, actionlint, `systemd-analyze verify`, `jboss-cli` | BLOCKED | — | Tools not installed | — |

### 5.2 Existing evidence produced by the M3 run (`build/m3-run/20261130-114947/`), inspected

| Test | Status | Evidence |
|---|---|---|
| Java compilation and Maven reactor (contracts, CORE, IAM, API) | PASSED | `build.log` lines 214-222: `BUILD SUCCESS`; Java 21, Maven 3.9.9, Node 22.16.0 (line 1) |
| Java unit tests | PASSED | CORE 55, IAM 16, API 22, all `Failures: 0, Errors: 0, Skipped: 0` (lines 100, 152, 204), including `InternalTlsTest` 7, `ApiRuntimeConfigurationTest` 5, Mongo tests 2+5 per module |
| Client PWA tests and build | PASSED | Node tests 46/46 (line 514-519), Vitest 14/14 (530-531), WAR built (584-586) |
| Admin PWA tests and build | PASSED | Node tests 17/17 (704-709), Vitest 45/45 (742-743), WAR built (796-798) |
| Five-WAR validation | PASSED | Lines 803-813 |
| `verify-release.sh` | PASSED | `verify-release.log` |
| Bash syntax | PASSED | `bash-syntax.log` 12/12 |
| ShellCheck | NOT RUN | `shellcheck.log`: `SHELLCHECK-MISSING` |
| Workflow YAML parse | PASSED | `workflows.log` (JSON of four workflows) |
| Docker Compose validation | NOT RUN on this machine | Docker absent |

### 5.3 Claimed in the M3 report, not reproducible here

The M3 report §D, §F and §I.2 describe a "preparation environment" (Linux, WildFly 42.0.0.Final) with these results:

- RESTEasy 7.0.5 TLS scenarios
- A full WildFly deployment and rollback rehearsal **with stub CORE/IAM WARs**
- ShellCheck 0.11.0
- Docker Compose `config`
- actionlint and yamllint

No log, script (`M3-run.ps1` is not in the repository) or artifact of that environment is available. **Status: UNVERIFIED by this audit.** They are treated as claims, not evidence.

Minor report inaccuracy: the M3 report §I.1 states "0 Vitest" for both PWAs. The log shows 14 (client) and 45 (admin) Vitest tests passed.

---

## 6. M3 acceptance matrix

| ID | Criterion | Status | Evidence | Remaining gap | Severity |
|---|---|---|---|---|---|
| M3-01 | Secure internal HTTPS client trust implemented | **COMPLETE** | `InternalTls.java:85-131`, `InternalServiceClient.java:133-141`, `create-secrets.sh:33-38,57` | Runtime with real CORE/IAM (M5) | MEDIUM |
| M3-02 | Hostname verification and certificate validation enabled | **COMPLETE** | `InternalTls.java:133-212`; no verifier override; `InternalTlsTest` (7 passed) | JAX-RS-level test missing | MEDIUM |
| M3-03 | CORE MongoDB authentication configuration complete | **COMPLETE** | core `microprofile-config.properties:9-12`; jar-verified keys; `RuntimeConfiguration.mongoAuthentication` | Authenticated runtime (M5) | MEDIUM |
| M3-04 | IAM MongoDB authentication configuration complete | **COMPLETE** | iam `microprofile-config.properties:9-12`; `IamRuntimeConfiguration.mongoAuthentication` | Same | MEDIUM |
| M3-05 | MongoDB credentials externalized | **COMPLETE** | `${VAR:}` only; `create-secrets.sh:40-71`; config test | — | — |
| M3-06 | WildFly 42 and Java 21 consistent | **COMPLETE** | `setup-server.sh:7-19,46-48`; `build-linux.sh:45-47`; CI Java 21 | SHA-1 not re-verified by audit | LOW |
| M3-07 | Production listener bindings correct | **COMPLETE** (static) | `service:15`; CLI template `:8,16-20` | Runtime `ss -ltnp` check in M5 | LOW |
| M3-08 | Linux build supports all five WARs | **PARTIAL** | `build-linux.sh` builds and verifies all five; ran successfully in Git Bash on Windows | No evidence of a run on Linux/Ubuntu (first CI run) | MEDIUM |
| M3-09 | Five expected WAR artifacts verified | **COMPLETE** | `build/release/` + A3/A4/A5 | Built from a dirty tree; must not be deployed | LOW |
| M3-10 | Frontend production API configuration correct | **COMPLETE** | `VITE_API_BASE_URL`/`VITE_DATA_MODE` consumed; bundles contain the production URL, no demo/localhost (A4) | — | — |
| M3-11 | GitHub Actions artifact naming consistent | **COMPLETE** (static) | `ci.yml:96,111`; `deploy.yml:75,77` | — | — |
| M3-12 | Deployment artifact packaging validated | **PARTIAL** | Validated locally (A3). CI packaging never executed on GitHub. | Commit and obtain one green `ci.yml` run | HIGH |
| M3-13 | Secret handling safe | **COMPLETE** | §4.7 | Pre-existing LOW items L6/L7 | LOW |
| M3-14 | Token rotation requirements addressed | **PARTIAL** | Procedure documented (M3 report §H) | Rotation awaits P1/P2 authorization | MEDIUM |
| M3-15 | Deployment scripts internally consistent | **COMPLETE** | §4.8 | EBS and Mongo cache sizing are M4/M5 items | MEDIUM (M4/M5) |
| M3-16 | Appropriate tests and validation evidence | **PARTIAL** | Strong unit and build evidence (§5.2) | No reproducible WildFly/Mongo runtime evidence; no JAX-RS TLS test; ShellCheck/Compose/actionlint not reproducible | MEDIUM |
| M3-17 | No unrelated P1/P3 work changed | **COMPLETE** | No file under `gateway-agent/`, `node-red/`, `mosquitto/`, `pwa-*` changed. `ci.yml` P1 test jobs only had their paths corrected. | Inform P1 of the CI job change | LOW |
| M3-18 | No AWS resources created | **COMPLETE** | No AWS CLI/SDK calls in any changed file or workflow; no secrets; M3 report states none | — | — |

**Totals: 14 complete, 4 partial, 0 failed.**

---

## 7. Defects and remaining work

| ID | Severity | Finding | Blocks |
|---|---|---|---|
| **H1** | HIGH | All M3 work is uncommitted (21 modified + 14 untracked files). It can be lost and is unreviewed. The new `ci.yml`/`deploy.yml` have never run, so the artifact contract (M3-12) is unproven on GitHub. | M5, M6 (not M4) |
| **M1** | MEDIUM | No reproducible runtime evidence of real CORE/IAM on WildFly 42 with authenticated MongoDB 7 and internal HTTPS. The rehearsal used stub WARs in an environment with no retained logs. | M5 acceptance |
| **M2** | MEDIUM | `InternalTlsTest` exercises `java.net.http.HttpClient` and raw sockets, not RESTEasy `ClientBuilder.sslContext(...)` as used in production. Add a test through `InternalServiceClient`/JAX-RS, or treat the M5 runtime check as the acceptance test. | M5 |
| **M3** | MEDIUM | `verify-release.sh` accepts `git_tracked_changes: true`. A locally built dirty release (such as the current `build/release/`) carries a misleading commit and would pass `deploy-linux.sh`. Reject it in production verification. | M5 (before the first deployment) |
| **M4** | MEDIUM | `deploy.yml` accepts any successful `ci.yml` run (any branch, PR). Restrict to `push` on `main` (`head_branch`/`event`). | M6 |
| **M5** | MEDIUM | M1 storage and sizing not wired: MongoDB data is on a Docker named volume (root disk), not a dedicated EBS mount; no WiredTiger cache cap; WildFly `-Xmx1024m` vs M1's `-Xmx2048m` suggestion. | M4 (decide), M5 (implement) |
| **M6** | MEDIUM | Compromised DEV `INGEST_SERVICE_TOKEN` not rotated (authorization pending; shared with P1 Node-RED). Production is unaffected because `create-secrets.sh` generates new tokens. | M8 (and any further sharing of the DEV environment) |
| L1 | LOW | `build-linux.sh`, `deploy-linux.sh` and `health-linux.sh` are tracked `100644`; `verify-release.sh` is untracked. Invocations use `bash`, so nothing breaks. Set `+x` when committing. | — |
| L2 | LOW | `deployment/.gitattributes` is untracked. It must be committed with the scripts. | M5 |
| L3 | LOW | `InternalServiceClient.client()` converts TLS configuration errors to 503 without logging the cause. The SSLContext is cached per path, so certificate renewal needs a WildFly restart (undocumented). | — |
| L4 | LOW | `create-secrets.sh` is not idempotent after a partial failure: an existing `internal.p12` makes a rerun of `keytool -genkeypair` fail. | — |
| L5 | LOW | M3 report hygiene: 6 timestamped duplicate `M3_*` files in `DOCS/deployment/`; "0 Vitest" misreported; it cites `M3-run.ps1` and a preparation environment that are not in the repository. | — |
| L6 | LOW (pre-existing) | `ufw allow 8883/tcp` although Mosquitto is conditional and not deployed. | M5 decision |
| L7 | LOW (pre-existing) | `backup-db.sh` passes the Mongo root password as a command-line argument inside the container. | — |
| L8 | LOW | WildFly archive integrity uses SHA-1 (`setup-server.sh:8`), not re-verified by this audit. Prefer SHA-256 or GPG. | — |
| L9 | LOW | No M2 report in the repository; `docs/` vs `DOCS/` naming. | — |
| L10 | LOW | `deploy-wars.sh` never prunes `releases/backup-*` (disk growth over time). | — |

No CRITICAL finding: no security defect and no deployment-blocking defect in the M3 code or configuration.

---

## 8. M4 readiness

**Is the project ready for AWS provisioning?** **Yes, conditionally.** M4 creates and prepares infrastructure (EC2, EBS, security group, Elastic IP, DNS). Nothing in M4 depends on the uncommitted code. The repository already describes everything M4 needs: ports 22/80/443 (8883 optional), Ubuntu 24.04, a dedicated MongoDB volume, and loopback-only services.

**Must be done before M4 starts:**

1. Commit the M3 changes on a feature branch with `+x` on the scripts (`git add --chmod=+x`), including `deployment/.gitattributes` and `deployment/verify-release.sh`. Open a PR. *(H1, L1, L2)*
2. Decide the M4 sizing inputs: instance type and RAM (drives `JBOSS_JAVA_SIZING` and the WiredTiger cap), dedicated EBS volume size, and how it is mounted for MongoDB. *(M5)*

**Before the first deployment in M5:**

3. Merge after a green `ci.yml` run that produces `smart-museum-ci-<run id>`, then run `deploy.yml` once to prove retrieval and verification. *(H1, M3-12)*
4. Make `verify-release.sh` (or `deploy-linux.sh`) refuse `git_tracked_changes: true`. *(M3)*
5. Wire the dedicated EBS mount for MongoDB and cap the WiredTiger cache. *(M5)*
6. On the server, run the runtime acceptance with the real WARs: `/api/health` `mongo:UP` via internal HTTPS; a wrong certificate is rejected; `ss -ltnp` shows only 127.0.0.1 for 8180/8443/9990/27017. *(M1, M2, M3-07)*

**Can wait until M6:** branch/event restriction in `deploy.yml` (M4), SSH job, `production` environment, secrets and host-key pinning.

**Can wait until M8, but must be authorized now:** DEV `INGEST_SERVICE_TOKEN` rotation with P1. *(M6)*

**Open cost and AWS decisions from M2:**

- EC2 instance type and pricing are not finalized (M1 D13: 2 vCPU / 4–6 GB minimum; 6–8 GB safer).
- Region `eu-north-1` is still a candidate.
- Exact EBS Free Tier coverage (root + dedicated volume, snapshots) is unverified.
- Spend alerts and the emergency shutdown procedure must exist before creation.
- Credits ($100) and the Free plan period (until 2027-05-29; credits until 2027-11-29) set the budget envelope.
- Whether public MQTT 8883 and Mosquitto/Node-RED are hosted is still undecided (P1).

---

## 9. Final recommendation

Priority order (smallest practical set):

1. **Commit M3 on a branch and open a PR** (scripts `+x`, `.gitattributes`, new files; remove the 6 duplicate `M3_*` report copies).
2. **Obtain one green `ci.yml` run, then one `deploy.yml` dry run** on its `run_id`. This closes M3-08/M3-12.
3. **Make release verification reject dirty builds** and delete or ignore the current local `build/release/`.
4. **Fix the M4 sizing and storage decisions** (instance RAM, EBS layout, WildFly heap, WiredTiger cap). Then start M4.
5. **Request P1/P2 authorization and rotate the DEV `INGEST_SERVICE_TOKEN`** using the documented procedure.
6. **During M5**, run the runtime acceptance with the real CORE/IAM and authenticated MongoDB. Optionally add a JAX-RS-level TLS test.

---

## 10. Audit safety confirmation

- No source code was changed during the audit.
- No configuration, script or workflow was changed during the audit.
- No Git commit, push, branch, tag, issue, release or pull request was created. No history was rewritten. No `reset`, `clean`, `checkout --` or `restore` was run.
- No user file or untracked file was deleted or overwritten. Git status is identical to the initial state, plus this single report.
- No build was run. Existing `target/`, `node_modules/`, `dist/` and `build/` contents were only read. Temporary class extractions went to a system temp directory outside the repository.
- `.env` was not read, overwritten or exposed. It is absent on this machine. No secret value is reproduced in this report; historical token literals were inspected only in masked form.
- No AWS resource was created, no AWS command was run, and no paid service was activated. No DNS change was made.
- One attempted network action (downloading `js-yaml` via `npx` to re-parse workflows) was declined by the environment and not performed.
