# M3 Remediation Report — Blocker Resolution & Implementation

Smart Museum IoT — Deployment Preparation (P2)

| Item | Value |
|---|---|
| Date | 2026-11-30 |
| Starting point | [`M3_INDEPENDENT_AUDIT_REPORT.md`](M3_INDEPENDENT_AUDIT_REPORT.md) (verdict: conditionally complete) |
| Base commit | `f6d9006` on `main` (merge of PR #17, M3 implementation `c265b2b`) |
| Final evidence | `build/m3-evidence/20261130T121737Z/summary.json` (ignored by Git; reproducible with `bash deployment/m3-validate.sh`) |
| Scope | Local only. No AWS, no deployment, no token rotation, no commit, no push |

---

## 1. Executive verdict

**M3 IMPLEMENTATION COMPLETE — EXTERNAL VALIDATION STILL REQUIRED.**

Every blocker that could be resolved locally is resolved in code, and each fix was tested.

- **Release provenance (audit M3, the main local blocker).** It is closed. A release now carries a version 2 manifest: the full commit, whether the build inputs were dirty (including untracked files), and the CI run identity. Verification fails closed on any inconsistency. **43 tests** cover valid and invalid packages. On the real local package, a dirty build is refused, and so is the pre-remediation package.
- **CI/CD gating (audit M4).** It is closed. `deploy.yml` accepts only a successful **push** run of `ci.yml` on **`main`** of this repository, whose commit is on `main`. The package must then match that run exactly.
- **Linux build (M3-08) and CI packaging (M3-12).** Both now have GitHub evidence, found during this sprint. CI run **46414743985** on `ubuntu-24.04` (push `f6d9006`) built, verified and published `smart-museum-ci-46414743985`, and re-verified it after download.
- **Storage and memory (audit M5).** MongoDB data is on a required dedicated volume. The WiredTiger cache and the container memory are capped. MQTT 8883 is closed unless enabled.

Three things remain, and none of them can be done from this workstation:

1. Commit these changes and get one green CI run, which executes ShellCheck, Compose and workflow lint for the first time.
2. Run the runtime acceptance with the real WARs on the server (M5).
3. Get authorization to rotate the DEV token (P1 and P2).

---

## 2. Blocker resolution table

| Original blocker (audit ID) | Resolution | Files changed | Validation | Status |
|---|---|---|---|---|
| **H1** M3 uncommitted, never run in CI | Merged by the team (PR #17, `f6d9006`). CI run 46414743985 on `main`: all 4 jobs succeeded, release artifact published and re-verified. | — (Git history) | GitHub API: run `46414743985` `completed/success`; artifact `smart-museum-ci-46414743985` (10.8 MB) | **Resolved** (for the M3 code; this sprint's changes need one more run, §6 R1) |
| **M3** dirty local build passes verification with a misleading commit | Manifest v2 (`source_dirty` covers tracked + untracked build inputs; full commit required; `build_origin` + CI block). Verification refuses dirty, missing or abbreviated commit, unknown state, v1 manifests, stale/extra/missing WARs, non-CI origin when required, and run/repository/ref/commit mismatch. `deploy-linux.sh` requires the manifest and a CI build (`--allow-local` for clean local builds). `deploy-wars.sh` requires `SHA256SUMS`. | `deployment/release_manifest.py` (new), `verify-release.sh`, `build-linux.sh`, `deploy-linux.sh`, `production/deploy-wars.sh` | `tests/test-verify-release.sh`: 43/43. Real packages: old `build/release` refused (3 errors); new dirty package refused; `deploy-linux.sh` refused it before touching WildFly. | **Resolved** |
| **M4** `deploy.yml` accepts any branch or PR run | Checks the workflow path, `event == push`, `head_branch == main`, `head_repository == this repository`, success, and that the commit is an ancestor of `origin/main`. Checks out `main` for the verification scripts. Runs `verify-release.sh --require-ci --ci-run-id --repository --ref refs/heads/main --expected-commit`. | `.github/workflows/deploy.yml` | `check_workflows.py` contract (runs in CI). Provenance part covered by 7 of the 43 tests (run id, fork, ref, workflow, SHA, local origin). | **Resolved**, pending the first CI run |
| PR CI failure on `c265b2b` (found this sprint) | The `release` job failed before any Surefire report, while the same code passed on `main`. The log needs GitHub authentication and was not readable here. Mitigations: Maven HTTP retries (`aether.connector.http.retryHandler.count=5`); the build log is always uploaded (`build/logs/build-linux.log`); actions moved to Node 24 majors. | `.github/workflows/ci.yml`, `build-linux.sh` | Cause **not confirmed** (most likely a transient dependency download) | **Mitigated** |
| **M3-08** Linux build not evidenced on Linux | `build-linux.sh` ran on GitHub `ubuntu-24.04` (run 46414743985). Prerequisites now include git and Python. | `build-linux.sh` | GitHub run success; local run in Git Bash: PASSED | **Resolved** |
| **M5** MongoDB not on a dedicated volume; no cache/memory caps; 8883 always open | Compose: bind mount `${MONGO_DATA_DIR}`, `--wiredTigerCacheSizeGB`, `mem_limit`, healthcheck, log rotation. `setup-server.sh` refuses data on the root file system (`findmnt`) unless `ALLOW_ROOT_DISK_MONGO=1`, sets the owner to `999:999` with mode 700, validates sizes, and opens 8883 only if `ENABLE_MQTT=1`. | `production/mongo/docker-compose.yml`, `production/setup-server.sh`, `production/server.env.example`, `production/README.md` | `check_compose.py` (CI). `bash -n` passed. **Not executed on Ubuntu** (no server). | **Implemented**, runtime gate M5 |
| **M1/M2** no runtime evidence with real CORE/IAM; no JAX-RS-level TLS test | `production/runtime-acceptance.sh`: 35+ read-only checks with the real WARs (§4.3), JSON report. TLS error causes are now logged (L3). | `production/runtime-acceptance.sh` (new), `InternalServiceClient.java`, `InternalTls.java` | `bash -n` passed. **Not executed**: no WildFly 42, MongoDB 7 or Docker on this machine (§6 R2). | **Harness ready**, runtime gate M5 |
| **M6** compromised DEV `INGEST_SERVICE_TOKEN` | **Not rotated.** Dependency map (§5.2), coordinated procedure (§5.3), checker `check-ingest-token.sh` (fingerprints only), CI secret scan `check_secrets.py`. | `deployment/check-ingest-token.sh` (new), `deployment/tests/check_secrets.py` (new), `ci.yml` | Checker tested on fixtures (compromised, partial rotation, CRLF). Scan: repository clean; planted token, JWT, key and `.env` detected. | **Ready, awaits authorization** |
| **L1** executable bits | Existing scripts are `100755` in Git (verified). The 4 new scripts are untracked; set the bit at commit time (§11). | — | `exec-bits` PASSED (tracked); untracked listed | **Resolved for tracked files** |
| **L2** `.gitattributes` | Committed in PR #17; every `.sh` is `i/lf w/lf` | — | `line-endings` PASSED | **Resolved** |
| **L3** TLS configuration error not logged; cache undocumented | `LOG.log(SEVERE, …, e)` (the cause names a path, no secret); Javadoc and README state that a restart is needed after certificate renewal | `InternalServiceClient.java`, `InternalTls.java`, `production/README.md` | Maven: API 22/22 | **Resolved** |
| **L4** `create-secrets.sh` not re-runnable after a partial failure | Leftover `internal.p12`/`.crt` (unusable without `prod.env`) are renamed `*.incomplete-<date>`, never deleted | `production/create-secrets.sh` | `bash -n` | **Resolved** |
| **L5** M3 report inaccuracies and duplicates | Vitest counts corrected (14/45). Canonical-document note added. Duplicates kept, declared non-authoritative. | `DOCS/deployment/M3_DEPLOYMENT_PREPARATION_REPORT.md` | Counts re-read in two build logs | **Resolved** |
| **L6** 8883 opened unconditionally | `ENABLE_MQTT` (default 0) | `setup-server.sh`, `server.env.example` | `bash -n` | **Resolved** |
| **L10** backups never pruned | Keep the 5 most recent plus the one `previous` points to | `production/deploy-wars.sh` | `bash -n` | **Resolved** |
| L7 Mongo root password as an argument inside the container; L8 WildFly SHA-1 | Unchanged (pre-existing, low risk; see §6 R6) | — | — | Open (LOW) |

---

## 3. Implemented changes

### 3.1 Release integrity (Phase 2)

- **`deployment/release_manifest.py`** (new, standard library only) is the single implementation, with two commands:
  - `write` records: `manifest_version: 2`, `git_commit` (40 hex), `source_dirty`, `build_origin` (`ci`/`local`), a `ci` block (repository, `workflow_ref`, `run_id`, `run_attempt`, `event`, `ref`, `sha`) taken from the GitHub runner environment, `tests_skipped`, `public_api_url`, `pwa_data_mode`, the Java and Node versions, and the size and SHA-256 of each WAR.
  - `verify` checks, failing closed:
    - The directory contains exactly the five WARs, `SHA256SUMS` and the manifest. Anything extra is refused.
    - Each WAR is a non-empty, valid ZIP with its required entries and the contracts JAR, and contains no `.env`/`.p12`/`.key`/`.pem`.
    - Each WAR's hash matches both `SHA256SUMS` and the manifest, so a stale or replaced WAR fails.
    - The manifest's provenance and build options are consistent.
    - The CI claim matches the run, the repository, the ref, `ci.yml` and the commit.
- **Trust model (documented in the module):** the manifest is not signed. A `ci` label is trusted only through `deploy.yml`, which takes the package directly from a GitHub run it has checked through the API.
- **`verify-release.sh`** is a wrapper. Options: `--expected-commit`, `--require-ci`, `--ci-run-id`, `--repository`, `--ref`, `--allow-dirty`, `--allow-skipped-tests`. The old form `<dir> [commit]` still works.
- **`build-linux.sh`:**
  - Requires a Git checkout. It records `source_dirty` before building, using `git status --porcelain --untracked-files=all` on `middleware pwa-client pwa-admin deployment`. The old version ignored untracked files, even though untracked Java sources do get compiled.
  - Writes the manifest through the module and self-verifies the package.
  - Labels dirty or test-skipped builds **NOT DEPLOYABLE**.
  - Retries Maven HTTP downloads.
- **`deploy-linux.sh`:** verification is mandatory before deployment. A CI package is required by default; `--allow-local` accepts a clean local package. `--expected-commit` and `--rollback` are supported.
- **`production/deploy-wars.sh`:** `SHA256SUMS` is mandatory; it keeps the 5 most recent backups.

### 3.2 CI/CD (Phase 3)

- **`ci.yml`:**
  - New job **`deployment-checks`**: `bash -n`, ShellCheck (`-x -S warning`), the 43 release tests, the secret scan, `docker compose config` with policy checks (`check_compose.py`), and workflow lint and contract checks (`check_workflows.py` with PyYAML 6.0.2).
  - The release is verified with `--require-ci` against its own run, before upload and after download.
  - The build log is uploaded even on failure (`!cancelled()`).
  - The run summary states whether the package is deployable (push on `main` only).
  - Actions moved to `checkout@v5`, `setup-java@v5` and `setup-node@v5`, following GitHub's Node 20 deprecation annotations. The artifact actions stay at `@v4`.
  - Permissions stay at `contents: read`.
- **`deploy.yml`:** source gating as described in §2. Still `workflow_dispatch` only, with read-only permissions, no secrets and no deployment step (M6). A check-only job does not need an `environment`; M6 must add `environment: production` with required reviewers and a branch restriction for the SSH job.

### 3.3 Linux readiness (Phase 4)

- Explicit prerequisite errors: git and Python in `build-linux.sh`; tool checks in `runtime-acceptance.sh`.
- Input validation in `setup-server.sh`: `MONGO_DATA_DIR` must be absolute; `MONGO_WT_CACHE_GB` and `MONGO_MEM_LIMIT` must have a valid format; `ENABLE_MQTT` must be 0 or 1.
- Every runnable script uses `set -euo pipefail`. Paths are computed from `BASH_SOURCE`, and every script is LF.
- New scripts: `deployment/check-ingest-token.sh`, `deployment/m3-validate.sh`, `deployment/production/runtime-acceptance.sh` and `deployment/tests/test-verify-release.sh`. They are invoked with `bash`; record the executable bit when committing (§11).

### 3.4 Runtime validation harness (Phase 5)

`deployment/production/runtime-acceptance.sh` is read-only and runs as root after `deploy-linux.sh`. It checks:

- **JVM:** Java 21; `-Xmx` and `MaxMetaspaceSize` set; no JVM-wide trust store; user `smartmuseum`.
- **Listeners:** 8180, 8443, 9990/9993 and 27017 on loopback only; public ports limited to 22/80/443 (+8883 when `ENABLE_MQTT=1`).
- **Internal TLS:**
  - CORE and IAM reachable with `internal.crt`;
  - refused with the system CAs only;
  - refused for another host name (`--connect-to`);
  - TLS 1.1 refused;
  - SAN contains `DNS:localhost`; certificate valid for more than 30 days;
  - the certificate served on 8443 is `internal.crt`;
  - `INTERNAL_TLS_CA_CERT` points to it.
- **Applications:**
  - `/api/health` returns `mongo:UP` (API → CORE over TLS → authenticated MongoDB);
  - CORE and IAM health return `mongo:UP`;
  - `/core` and `/iam` give 404 on the public listener;
  - Client and Admin are served;
  - ingestion without a token returns 401.
- **MongoDB:**
  - `prod.env` values: user `smartmuseum`, source and database `smart_museum_prod`, SCRAM-SHA-256;
  - unauthenticated access refused;
  - the application user authenticates (the password goes through the environment, never `argv`);
  - its roles are exactly `readWrite` on `smart_museum_prod`, and it cannot list databases;
  - mongod runs with `--wiredTigerCacheSizeGB` and a container memory limit;
  - data is not on `/`;
  - Docker publishes only on 127.0.0.1.
- **Files:**
  - `prod.env` and `mongo.env`: `root 600`;
  - `tls/`: `smartmuseum 700`; `internal.p12`: `smartmuseum 600`;
  - the deployed WARs match `releases/current.sha256`.

The output is PASS or FAIL per check plus a JSON report (`chmod 600`). No result is simulated, and stand-in WARs are not used.

### 3.5 Infrastructure and storage (Phase 6)

Changes are described in §2 (M5 row). The recommendation is in §8.

### 3.6 Evidence (Phase 8)

`deployment/m3-validate.sh [--no-build]` writes a new `build/m3-evidence/<UTC>/` folder containing:

- one log per check;
- `summary.json` with PASSED, FAILED or NOT_RUN plus the reason;
- `junit-summary.json`, built from the Surefire XML files of that run;
- its own `release/` folder (it never overwrites `build/release`).

A check that cannot run is **NOT_RUN**, never PASSED.

Additional checks:

- the API URL is inside the PWA bundles;
- `InternalTls.class` is in the API WAR;
- the four MongoDB properties are bound in CORE and IAM, and are cross-checked against the constants of the `jnosql-mongodb` jar packaged inside each WAR;
- the internal certificate is generated with the same `keytool` commands as `create-secrets.sh` and verified (EC P-256, SAN, 825 days).

---

## 4. Validation evidence

Machine: Windows 11, Git Bash, JDK 21.0.13, Maven 3.9.9, Node 22.16.0, Python 3.15. Not available: ShellCheck, Docker, PyYAML, WildFly, MongoDB.

| Validation | Executed now? | Result | Evidence |
|---|---|---|---|
| Git/source integrity | Yes | PASSED | Commit `f6d9006`; build inputs have this sprint's changes, so the local package is correctly marked `source_dirty=true` (`git-state.log`) |
| Release verification tests | Yes (3 runs) | **PASSED 43/43** | `release-tests.log` |
| Pre-remediation package refused | Yes | PASSED (refused, exit 1) | `verify-release.sh build/release`: manifest v1, `source_dirty` missing, `build_origin` missing |
| Dirty package refused by deployment | Yes | PASSED (refused before deployment) | `deploy-linux.sh --allow-local <dirty package>` → "nothing was deployed" |
| Maven build and tests | Yes | **PASSED**: CORE 55, IAM 16, API 22; 0 failures, errors or skipped | `junit-summary.json` (Surefire XML) |
| Frontend tests | Yes | **PASSED**: Client 46 Node + 14 Vitest; Admin 17 Node + 45 Vitest | `build.log` |
| Frontend builds (API mode) | Yes | PASSED | `build.log`; `war-content.log` (production URL present; no `localhost:8080`, demo entry or `smartmuseum.test`) |
| WAR packaging | Yes | PASSED: core 4,106,999 B, iam 6,425,829 B, api 62,073 B, client 98,782 B, admin 95,086 B | `build.log` |
| WAR verification (`verify-release.sh`) | Yes | PASSED with `--allow-dirty` (expected for an uncommitted tree); strict mode refuses it, as designed | `verify-release.log` |
| MongoDB configuration | Yes | PASSED: 4 keys × CORE/IAM bound and defined by `jnosql-mongodb-1.1.20.jar` | `mongo-config.log` |
| TLS certificate generation | Yes | PASSED: EC P-256, `DNS:localhost`, `IP:127.0.0.1`, 825 days | `tls-certificate.log` |
| TLS unit tests (trusted, untrusted, wrong host, no public CA) | Yes (in Maven) | PASSED (`InternalTlsTest` 7) | Surefire |
| Secret scan | Yes | PASSED: tracked files and the 8 new files; negative fixtures detected | `secret-scan.log` |
| Shell syntax | Yes | PASSED (all `deployment/**/*.sh`) | `bash-syntax.log` |
| Executable bits / LF | Yes | PASSED (tracked); new files listed | `exec-bits.log`, `line-endings.log` |
| Token checker | Yes (fixtures) | PASSED: detects the compromised token, a partial rotation and differing copies; CRLF-safe | Console |
| ShellCheck | No | **NOT_RUN**: not installed | CI job `deployment-checks` |
| Docker Compose validation | No | **NOT_RUN**: Docker not installed | CI job `deployment-checks` |
| Workflow YAML / contract | No (locally) | **NOT_RUN**: PyYAML not installed, and downloading packages was not permitted. Platform evidence for the M3 versions: GitHub executed `ci.yml` successfully, and `deploy.yml` stopped producing failed push runs after the merge (the invalid pre-M3 file did). | CI job `deployment-checks` |
| Linux build on Ubuntu | Historical (GitHub) | PASSED: run 46414743985, `ubuntu-24.04`, all jobs success, artifact published and re-verified | GitHub REST API |
| Runtime integration (WildFly 42 + MongoDB 7 + real WARs) | No | **NOT_RUN**: no WildFly, MongoDB or Docker here; no server exists (M4) | `runtime-acceptance.sh` ready |
| `setup-server.sh` on Ubuntu (mount check, ufw, compose) | No | **NOT_RUN**: needs a server | M5 gate |

Final summary: **12 PASSED, 0 FAILED, 4 NOT_RUN** (`build/m3-evidence/20261130T121737Z/summary.json`). An earlier run on the same day (`20261130T121523Z`, before the L3/L4/L10 edits) gave the same result.

---

## 5. Security review

### 5.1 Checks

| Area | Result |
|---|---|
| Secret values in tracked files | None. `check_secrets.py`: the 6 earlier hits were all code expressions or placeholders and are now classified correctly; a planted token, JWT, private key and tracked `.env` are detected. Values are never printed. |
| Secrets in history | Unchanged from the audit: no `.env` was ever committed; 2 historical `INGEST_SERVICE_TOKEN` literals are placeholders (`.env.example`, `backend/.env.example`). `report.md:386` assigns a 9-character literal, which cannot be a working token (the API requires 32 or more). |
| Artifact integrity | SHA-256 against `SHA256SUMS` and the manifest; exact file set; ZIP validity; no env or key files inside the WARs; provenance bound to commit and run (§3.1) |
| Deployment restrictions | `deploy.yml`: manual, read-only, no secrets, push on `main` only, same repository, commit on `main`. Server: `deploy-linux.sh` refuses non-CI or dirty packages; `deploy-wars.sh` requires checksums. |
| Permissions | Unchanged and checked by `runtime-acceptance.sh`: `prod.env` and `mongo.env` `root 600`, `tls/` `smartmuseum 700`, report `600` |
| Network exposure | 8883 closed by default; MongoDB bound to loopback only (Compose policy check) |
| Logging | The new TLS log message contains the variable name and path only |
| Residual risk | A user with write access can dispatch `deploy.yml` from a modified branch. M6 must protect the `production` environment (required reviewers, deployment branch `main`). The manifest is unsigned (signing or attestations are optional hardening for M6). |

### 5.2 Exposed DEV `INGEST_SERVICE_TOKEN`: dependency map (names only)

| Consumer | Where the value lives | Owner |
|---|---|---|
| API `ServiceTokenFilter` (ingestion, `/api/things`) | `middleware/config/dev.env`, loaded by `start-wildfly.ps1` / `Import-MuseumEnvironment.ps1` | P2 |
| CORE startup check (32+ characters) | Same environment | P2 |
| Node-RED container (`X-Service-Token`) | Root `.env`, through `docker-compose.yml` (and `mosquitto/docker-compose.prod.yml`) | P1 |
| DEV acceptance script | `deployment/test-m2-runtime.ps1` reads the environment | P2 |
| Production | **Not used.** `create-secrets.sh` generates a separate random token on the server. | — |

Neither file exists on this workstation (checked by `check-ingest-token.sh`), so the exposed value lives on another team machine. Rotating it disrupts DEV ingestion until **both** copies are updated and **both** WildFly DEV and Node-RED are restarted. An unsynchronized rotation produces HTTP 401 errors in Node-RED.

### 5.3 Rotation procedure (to run after P1 and P2 agree; **not performed**)

1. Whoever holds the old value computes its fingerprint, without sharing the value: `printf %s "$OLD" | sha256sum`. Share only the hash.
2. Agree on a time window and stop DEV ingestion (Node-RED container).
3. P2 generates a new value locally: `openssl rand -hex 32`. Never paste it into chat or Git.
4. Update `middleware/config/dev.env` and the root `.env` on each machine that runs the chain. Transfer the value through a private channel. `initialize-dev-environment.ps1 -RotateSecrets` is an alternative but rotates every DEV secret.
5. Restart WildFly DEV (`start-wildfly.ps1`) and Node-RED (`docker compose up -d`).
6. Verify: `bash deployment/check-ingest-token.sh --compromised-sha256 <hash>` must exit 0. An ingestion with the old token must return 401.
7. Record the date in the M3 documentation. No production action is needed.

---

## 6. Remaining blockers

| # | Exact issue | Impact | Owner / action | Exact next step | Blocks |
|---|---|---|---|---|---|
| R1 | This sprint's changes are uncommitted. `deployment-checks` (ShellCheck, Compose, workflow lint) and the v2 manifest have never run in GitHub Actions. The existing artifact `smart-museum-ci-46414743985` has a **v1 manifest** and will be refused by the new `deploy.yml` (intended). | No CI proof of the new checks; no deployable v2 package yet | P2: commit, PR, merge | §12, then `deploy.yml` with the new `main` run id | **M5** |
| R2 | Runtime acceptance with the real WARs on WildFly 42 with authenticated MongoDB 7 not executed (no server; no WildFly, MongoDB or Docker locally) | TLS trust through RESTEasy, MongoDB SCRAM authentication, bindings and limits unproven at runtime | P2, after M4 | On the server: `setup-server.sh` → `deploy-linux.sh` → `runtime-acceptance.sh` (all PASS) | **M5** |
| R3 | DEV token rotation needs P1 and P2 agreement | The exposed token stays valid in DEV | P2 asks P1; both execute §5.3 | Send P1 the procedure and agree on a time window | **M8** (not M4/M5; production uses separate tokens) |
| R4 | Instance type, region and EBS sizes not decided (M2) | M4 cannot start provisioning | Team / budget owner | Decide on §8 using the AWS Pricing Calculator; set budget alerts first | **M4** |
| R5 | PR-run failure of `c265b2b` not diagnosed (log requires authentication) | Possible flaky CI | P2 | If it recurs, open the uploaded `build-linux.log` artifact | — |
| R6 | L7 (root password in `mongodump` arguments inside the container) and L8 (WildFly checked with SHA-1) | Low | P2 | Optional hardening in M5 | — |

---

## 7. M3 acceptance criteria (revised)

| ID | Criterion | Audit | Now | Evidence |
|---|---|---|---|---|
| M3-01 | Internal HTTPS client trust | Complete | **Complete** | Unchanged code plus error logging; `InternalTlsTest` 7/7 |
| M3-02 | Hostname verification and certificate validation | Complete | **Complete** | Same; runtime checks `tls-hostname-checked` and `tls-untrusted-refused` prepared |
| M3-03 | CORE MongoDB authentication | Complete | **Complete** | `mongo-config.log` (WAR versus bundled JNoSQL jar) |
| M3-04 | IAM MongoDB authentication | Complete | **Complete** | Same |
| M3-05 | Credentials externalized | Complete | **Complete** | Secret scan clean |
| M3-06 | WildFly 42 / Java 21 | Complete | **Complete** | Unchanged; runtime `java-21` check prepared |
| M3-07 | Listener bindings | Complete (static) | **Complete (static)** | Runtime checks `loopback-*` and `public-ports` prepared |
| M3-08 | Linux build of the five WARs | Partial | **Complete** | GitHub `ubuntu-24.04` run 46414743985 success; local run PASSED |
| M3-09 | Five WARs verified | Complete | **Complete** | This run: five WARs, `verify-release` PASSED, content checks PASSED |
| M3-10 | Frontend production API configuration | Complete | **Complete** | `war-content.log` |
| M3-11 | Artifact naming consistent | Complete (static) | **Complete** | Upload, download and the `deploy.yml` name and run id match; contract checked by `check_workflows.py` |
| M3-12 | Artifact packaging validated | Partial | **Complete** | Run 46414743985: published and re-verified by job "Check the published release artifact"; v2 provenance tested 43/43 |
| M3-13 | Secret handling safe | Complete | **Complete** (strengthened) | `check_secrets.py` in CI |
| M3-14 | Token rotation addressed | Partial | **Partial** | Procedure and checker ready; rotation awaits authorization (R3) |
| M3-15 | Deployment scripts consistent | Complete | **Complete** (strengthened) | EBS mount enforced, memory capped, MQTT conditional |
| M3-16 | Tests and validation evidence | Partial | **Partial** | Reproducible machine-readable evidence (12 PASSED, 0 FAILED); runtime acceptance NOT_RUN (R2); CI-only checks pending (R1) |
| M3-17 | No P1/P3 work changed | Complete | **Complete** | No change under `gateway-agent/`, `node-red/`, `mosquitto/` or `pwa-*`; P1 CI jobs unchanged apart from action versions |
| M3-18 | No AWS resources | Complete | **Complete** | No AWS call in any file or command |

**16 complete, 2 partial, 0 failed** (the audit had 14 / 4 / 0).

---

## 8. M4 readiness

> **Correction (M3+M4 execution, 2026-11-30):** an AWS **Free plan** account (created after
> 2025-07-15) may only launch t3.micro, t3.small, t4g.micro, t4g.small, c7i-flex.large and
> m7i-flex.large, so the "t3.medium class" below cannot be launched there. The selected type is
> **c7i-flex.large** (2 vCPU, 4 GiB, x86_64), which keeps the same memory budget. See
> [`M3_M4_EXECUTION_REPORT.md`](M3_M4_EXECUTION_REPORT.md) §6 and `deployment/aws/m4-provision.sh`.

**M4 can proceed now with** (AWS console or CLI, after budget alerts):

- **Instance:** one Ubuntu 24.04 **x86_64** instance with 2 vCPU and **4 GB** RAM minimum (for example the t3.medium class), sized from the actual configuration:

  | Component | Memory |
  |---|---|
  | WildFly (heap 1 GB + Metaspace 384 MB + threads) | ≈ 1.6 GB |
  | MongoDB container limit (WiredTiger cache 1 GB) | 1.5 GB |
  | OS, Docker and Nginx | ≈ 0.7 GB |

  8 GB gives headroom: set `-Xmx2048m`, `MONGO_WT_CACHE_GB=2` and `MONGO_MEM_LIMIT=3g`. Burstable instances need CPU-credit monitoring.
- **Disks (gp3):**
  - root volume, 16–20 GB: OS, WildFly, Docker images, releases, logs;
  - a **separate data volume**, 20 GB or more, mounted on `/srv/smart-museum` (procedure in `deployment/production/README.md` §1), backed up with EBS snapshots on a schedule in addition to `backup-db.sh`.
- **Security group:** 22 from the team's IPs only; 80 and 443 from anywhere; 8883 only if P1 decides to run Mosquitto there. Nothing else, because WildFly and MongoDB are on loopback.
- **Monitoring:** CloudWatch basic metrics (CPU, status checks, CPU credits); disk usage of both volumes; the systemd unit; the Mongo container healthcheck; `runtime-acceptance.sh` after every deployment.
- **Elastic IP and DNS:** records for `client.`, `admin.` and `api.smartmuseum-iot.me` at Namecheap once the IP is fixed.

**Must stay gated:** no deployment until §9 passes. No credit-based assumption: the $100 credits are a budget, not proof that every service (EBS snapshots, Elastic IP when the instance is stopped, data transfer, CloudWatch beyond the free metrics) is covered. Verify prices in `eu-north-1` with the AWS Pricing Calculator.

**Open M2 decisions:**

- final instance type;
- region (`eu-north-1` is the candidate);
- EBS sizes and snapshot retention;
- budget alerts and the emergency stop procedure;
- whether MQTT runs on the server (P1).

---

## 9. M5 deployment gates (all mandatory, in order)

1. [ ] This sprint's changes are merged to `main`; `ci.yml` is green on the **push** run, including `deployment-checks` (ShellCheck, Compose, workflow contract).
2. [ ] `deploy.yml` dispatched with that run id succeeds (package v2, `build_origin=ci`, `source_dirty=false`, commit on `main`).
3. [ ] The server exists (M4); the data volume is mounted on `/srv/smart-museum` (`findmnt`); the security group matches §8.
4. [ ] `server.env` is complete (names, email, `MONGO_*`, `ENABLE_MQTT`); `setup-server.sh` succeeded; `prod.env` was created on the server and never copied elsewhere.
5. [ ] DNS for the three names resolves to the Elastic IP.
6. [ ] `sudo bash deployment/deploy-linux.sh <artifact> --expected-commit <sha>` succeeded (health checks passed).
7. [ ] `sudo bash deployment/production/runtime-acceptance.sh`: **every check PASS**; the JSON report is kept.
8. [ ] `enable-https.sh` (staging first with `DRY_RUN=1`), then the public HTTPS checks in `deployment/production/README.md` §4.
9. [ ] The first ADMIN has signed in; the `BOOTSTRAP_ADMIN_*` lines are removed and WildFly restarted.
10. [ ] `backup-db.sh` backup taken and test-restored on a non-production copy; first EBS snapshot of the data volume taken.

Before M8: DEV token rotation completed (§5.3).

---

## 10. Files changed

### Modified (tracked)

| File | Change |
|---|---|
| `.github/workflows/ci.yml` | `deployment-checks` job; `--require-ci` verification before and after upload; build log artifact; deployability summary; Node 24 action majors |
| `.github/workflows/deploy.yml` | Source gating (push, `main`, same repository, commit on `main`, `ci.yml`, success); strict provenance verification; checks out `main` |
| `deployment/build-linux.sh` | git/Python prerequisites; `source_dirty` including untracked files; Maven retries; manifest v2 through the module; self-verification; NOT DEPLOYABLE label |
| `deployment/verify-release.sh` | Wrapper over `release_manifest.py verify` with provenance options |
| `deployment/deploy-linux.sh` | Mandatory verification; CI package by default; `--allow-local`, `--expected-commit` |
| `deployment/production/deploy-wars.sh` | `SHA256SUMS` mandatory; backup pruning |
| `deployment/production/create-secrets.sh` | Leftovers of an interrupted run renamed, not deleted |
| `deployment/production/setup-server.sh` | Dedicated data volume check; data directory ownership and mode; memory variables; conditional 8883 |
| `deployment/production/mongo/docker-compose.yml` | Bind-mounted data directory, WiredTiger cache, `mem_limit`, healthcheck, log rotation |
| `deployment/production/server.env.example` | `MONGO_DATA_DIR`, `MONGO_WT_CACHE_GB`, `MONGO_MEM_LIMIT`, `ALLOW_ROOT_DISK_MONGO`, `ENABLE_MQTT` |
| `deployment/production/README.md` | Sizing, data volume procedure, CI-only deployable releases, local build versus CI, runtime acceptance, memory, certificate restart |
| `middleware/api/.../service/InternalServiceClient.java` | Logs the TLS configuration error cause |
| `middleware/api/.../service/InternalTls.java` | Javadoc: restart after certificate renewal |
| `DOCS/deployment/M3_DEPLOYMENT_PREPARATION_REPORT.md` | Canonical-document note, corrections, Vitest counts |

### New (untracked)

| File | Purpose |
|---|---|
| `deployment/release_manifest.py` | Manifest v2 writer and verifier (single implementation) |
| `deployment/tests/test-verify-release.sh` | 43 valid and invalid package scenarios |
| `deployment/tests/check_secrets.py` | Secret scan of tracked files (values never printed) |
| `deployment/tests/check_compose.py` | Production MongoDB Compose policy |
| `deployment/tests/check_workflows.py` | Workflow syntax, permissions and artifact or deployment contract |
| `deployment/m3-validate.sh` | Reproducible evidence collection (PASSED, FAILED, NOT_RUN) |
| `deployment/production/runtime-acceptance.sh` | M5 runtime acceptance with the real WARs (read-only) |
| `deployment/check-ingest-token.sh` | DEV token consistency and rotation check by fingerprint |
| `DOCS/deployment/M3_REMEDIATION_REPORT.md` | This report |

Not part of the change: the 6 untracked `DOCS/deployment/M3_*-<timestamp>.md` / `*.previous-*.md` copies (left in place and declared non-authoritative; safe to delete), plus the ignored `build/` output.

---

## 11. Git status

| Item | Value |
|---|---|
| Branch | `main` (local, up to date with `origin/main` at `f6d9006`) |
| Initial working tree | Clean except 6 untracked duplicate M3 report copies |
| Final working tree | 14 modified tracked files; 9 new untracked paths (§10) plus the same 6 duplicate copies |
| Staged | **Nothing** |
| Commit | **None made** |
| Push | **None made**; no PR opened; no branch created |
| Other | No reset, clean, restore or deletion; `.env` untouched (absent here); no token rotated; no AWS action. Generated output only under ignored paths (`build/m3-evidence/`, `target/`, `dist/`, `node_modules/` via `npm ci`). |

Suggested commit, on a new branch (to be done by the team):

```bash
git switch -c fix/m3-remediation
git add .github deployment middleware/api DOCS/deployment/M3_DEPLOYMENT_PREPARATION_REPORT.md DOCS/deployment/M3_REMEDIATION_REPORT.md
git add --chmod=+x deployment/check-ingest-token.sh deployment/m3-validate.sh \
  deployment/production/runtime-acceptance.sh deployment/tests/test-verify-release.sh
git status   # check: no M3_*-<timestamp>.md copy is staged
```

---

## 12. Recommended next action

**Commit this remediation on a branch, open a PR, and merge it only when the `push` run of `ci.yml` on `main` is green.** Then dispatch `deploy.yml` with that run id. This single step runs the CI-only checks for the first time (ShellCheck, Compose, workflow contract) and produces the first deployable v2 package. It closes R1, which is the last M3 gate that can be closed without a server.
