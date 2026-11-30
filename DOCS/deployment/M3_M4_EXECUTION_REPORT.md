# M3 Finalization + M4 Implementation — Execution Report

SMART-MUSEUM — P2 (middleware, deployment, DevOps)

| Item | Value |
|---|---|
| Date | 2026-11-30 |
| Branch | `feature/m3-m4-deployment-prep` (local, from `main` `f6d9006`). **Not pushed.** |
| Commits | `e609f2c` code, `5738e5d` docs, plus the commit adding this report and the roadmap status |
| Evidence | `build/m3-evidence/20261130T124348Z/summary.json` (ignored by Git; reproduce with `bash deployment/m3-validate.sh`) |
| Baseline documents | M1 §16 roadmap (M2–M9), [`M3_INDEPENDENT_AUDIT_REPORT.md`](M3_INDEPENDENT_AUDIT_REPORT.md), [`M3_REMEDIATION_REPORT.md`](M3_REMEDIATION_REPORT.md) |

---

## 1. Executive summary

**Final verdict: READY WITH CONDITIONS.**

| Question | Answer |
|---|---|
| M3 complete? | **Implementation complete and verified locally.** One acceptance item from the roadmap is **BLOCKED** here: "WildFly starts in prod with internal HTTPS + MongoDB auth; `/api/health` healthy". This workstation has no WildFly 42, MongoDB 7 or Docker, and downloading them was refused by the environment's permissions. The check is scripted (`runtime-acceptance.sh`) and runs on the first server. |
| M4 complete? | **Implementation complete; execution not done.** M4 *is* "launch the EC2 instance" (M1 §16); its acceptance (SSH works, security group matches) needs live AWS actions that require authorization and M2 approval. All automation is written and tested (56 tests, stubbed tools). |
| Proceed to M5? | **Not yet.** M5 depends on M4 being executed. Before M4: M2 approval of the cost and instance type below, then `m4-provision.sh apply`. |

**What was actually implemented in this session:**

- **M4 provisioning automation**: `deployment/aws/m4-provision.sh` with the modes `plan`, `preflight`, `apply`, `verify`, `stop`, `start` and `teardown-plan`.
- **Safe EBS preparation**: `prepare-data-volume.sh`.
- **Swap file** (M1 §7 requirement that was missing).
- **MongoDB root password moved off the command line** in backups.
- **False-positive fix** in the runtime acceptance check.
- **Secret-scanner finding fixed**: a test fixture contained a literal private-key marker.
- **3 new test suites wired into CI**.
- **Roadmap status** added to M1 §20.
- **Local commits on a branch**.

**Instance type corrected.** The earlier `t3.medium` recommendation cannot be launched on an AWS Free plan account; the selected type is now `c7i-flex.large` (§6).

**Newly verified:**

- Strict release verification passes on a clean commit, with `source_dirty=false`.
- 93 Maven tests pass, and so do the PWA tests and builds.
- The custom test suites pass: 43 release, 15 backup, 25 data-volume, and 31 M4 tests.

**Still blocked:**

| Item | Needs |
|---|---|
| ShellCheck, Compose and workflow YAML checks | CI (tools unavailable locally) |
| Runtime acceptance | A server |
| M4 execution | Authorization |
| DEV token rotation | P1 + P2 agreement |

---

## 2. Implementation inventory

### Commit `e609f2c` — code (M3 finalization + M4 automation)

The M3 remediation items (manifest v2, `verify-release.sh`, gating, `deployment-checks`, MongoDB limits, `runtime-acceptance.sh`, and the rest) are described in [`M3_REMEDIATION_REPORT.md`](M3_REMEDIATION_REPORT.md) §3. They were uncommitted until this session. New in this session:

| File | Change |
|---|---|
| `deployment/aws/m4-provision.sh` (new) | **M4 automation** (AWS CLI v2). `plan` makes no AWS call and prints resources, port matrix and monthly cost. `preflight` (read-only) checks identity, that the instance type is **eligible for this account** (`free-tier-eligible` filter), x86_64, the Canonical Ubuntu 24.04 AMI from SSM, the default VPC, subnet and AZ offering, existing tagged resources, and the budget. `apply` requires `--confirm-cost` **and** a typed phrase, then creates only what is missing, found again by `Project=smart-museum` tags, in this order: budget (50/80 % actual, 100 % forecast, e-mail), imported key pair (public key only; a private key is refused), security group (22 from `SSH_CIDR` /24–/32 only, 80, 443; 8883 only with `ENABLE_MQTT=1`), instance (IMDSv2 required, encrypted gp3 root), encrypted gp3 data volume in the same AZ with `DeleteOnTermination=false`, and an Elastic IP. `verify` is the read-only **M4 acceptance**: state, type, IMDSv2, encryption, **exact** security-group rule set, attachment, Elastic IP, and an SSH login that checks Ubuntu 24.04 / x86_64 / CPU / RAM. `stop`/`start` handle cost control. `teardown-plan` only prints. It refuses a config file kept inside the repository and instance types that cannot run the stack (t3.micro/small, Graviton). |
| `deployment/aws/m4.env.example` (new) | Settings, no secrets: region, type, sizes, `SSH_CIDR`, public key path, budget, e-mail, price assumptions, run hours |
| `deployment/production/prepare-data-volume.sh` (new) | Resolves the EBS **volume id** to its NVMe device. Without `--format` it only inspects. With `--format` it formats **only** an empty, unmounted, unpartitioned, non-root disk of 8 GiB or more, after the device path is typed. Writes an fstab entry by UUID with `nofail,noatime`, backing up fstab first. Mounts on `/srv/smart-museum`. A rerun never reformats. |
| `deployment/production/setup-server.sh` | Idempotent 2 GB swap file (`SWAP_SIZE`, M1 §7 "mandatory") and `vm.swappiness=10` |
| `deployment/production/backup-db.sh` | Root password passed in a temporary 0600 `--config` file inside the container, removed afterwards, never on `argv` (audit L7) |
| `deployment/production/runtime-acceptance.sh` | `127.0.0.53%lo:53` (systemd-resolved) and other scoped loopback addresses are no longer reported as public ports (a false FAIL on every Ubuntu host) |
| `deployment/tests/test-m4-provision.sh` (new) | 31 tests with a stub `aws` that logs and classifies every call |
| `deployment/tests/test-prepare-data-volume.sh` (new) | 25 tests with stub `lsblk`, `blkid`, `mkfs`, `mount`, `findmnt` and `wipefs` |
| `deployment/tests/test-backup-db.sh` (new) | 15 tests with stub `docker`, `mongodump` and `mongorestore` |
| `.github/workflows/ci.yml`, `deployment/m3-validate.sh` | Run the three new suites; syntax check and ShellCheck now include `deployment/aws/*.sh` |
| `deployment/production/server.env.example` | `SWAP_SIZE` |

### Commit `5738e5d` — docs

- `deployment/production/README.md`: §0 "Provision the VM on AWS (M4)" and the data-volume script.
- `M3_REMEDIATION_REPORT.md`: added to Git, with the Free plan instance-type correction.
- `M3_DEPLOYMENT_PREPARATION_REPORT.md`: canonical-document note and Vitest correction.

### Last commit — this report and M1 §20 roadmap status

---

## 3. Blockers: resolution log

| # | Blocker (source) | Root cause | Fix | Verification | Status |
|---|---|---|---|---|---|
| 1 | M3 remediation uncommitted (remediation R1) | Work left in the tree for review | Committed on `feature/m3-m4-deployment-prep`; executable bits recorded (`100755`, only the sourced `lib.sh` is `100644`); 6 duplicate report copies excluded | `git ls-files -s`; `exec-bits` PASSED | **Resolved locally.** CI run pending push (§5) |
| 2 | Release provenance (audit M3) | — | (remediation) | Strict verification of a clean build **passes**: commit `5738e5d`, `source_dirty=false`, no `--allow-dirty`. `deploy-linux.sh` refuses the same package because it is not a CI build. 43/43 scenario tests. | **Resolved and verified** |
| 3 | Secret scan would fail in CI on our own test | `test-m4-provision.sh` contained a literal private-key header (fixture) | The marker is built at run time | Scan of the 15 new files: OK | **Resolved** |
| 4 | Runtime check false positive | Scoped loopback addresses (`%lo`) not treated as loopback | Regex accepts `%iface` | Sample `ss` output: 53 excluded, 5432 detected | **Resolved** |
| 5 | Mongo root password on a command line (audit L7) | `-p "$MONGO_INITDB_ROOT_PASSWORD"` on `argv` | 0600 `--config` file | 15/15; the password is absent from every recorded argument | **Resolved** |
| 6 | No swap (M1 §7 mandatory) | Not implemented in `setup-server.sh` | Idempotent swap file | `bash -n` only (needs a server) | **Implemented, runtime pending (M5)** |
| 7 | Dedicated EBS volume preparation was a manual `mkfs` snippet | Destructive step without safeguards | `prepare-data-volume.sh` | 25/25, including 11 refusal cases | **Resolved** (real disk on the server) |
| 8 | M4 had no automation and the instance type was wrong for the account plan | M1 left M4 manual; earlier reports suggested `t3.medium` | `m4-provision.sh`, type `c7i-flex.large` | 31/31 with stub `aws` (no unconfirmed mutation; idempotent; exact security-group check) | **Implemented, execution needs authorization** |
| 9 | M3 runtime acceptance (M1 §16 M3 acceptance) | No WildFly, MongoDB or Docker locally; downloads refused by the environment | `runtime-acceptance.sh` (36+ checks) ready | NOT RUN | **BLOCKED** (environment), runs on the server |
| 10 | ShellCheck / Compose / YAML not run (remediation) | Tools not installed; download refused | CI job `deployment-checks` runs them | NOT RUN locally | **BLOCKED** until the branch is pushed |
| 11 | DEV `INGEST_SERVICE_TOKEN` | Shared with P1 Node-RED | Procedure + `check-ingest-token.sh` (remediation §5) | Fixtures | **Awaits P1+P2 agreement** (M8) |
| 12 | M2 gate not documented in the repository | M2 was done outside the repository | §6 gives the cost analysis; M1 §20 tracks approval | — | **Approval pending** (team) |

---

## 4. Test evidence

Workstation: Windows 11, Git Bash, JDK 21.0.13, Maven 3.9.9, Node 22.16.0, Python 3.15. All results below come from runs in this session.

| # | Command | Result | Status | Evidence |
|---|---|---|---|---|
| 1 | `bash deployment/m3-validate.sh` (clean tree, commit `5738e5d`) | 15 PASSED, 0 FAILED, 4 NOT_RUN | PASS | `build/m3-evidence/20261130T124348Z/summary.json` |
| 2 | ↳ `build-linux.sh` → `mvn clean verify` | CORE 55, IAM 16, API 22; 0 failures, errors or skipped (Surefire XML) | PASS | `junit-summary.json`, `build.log` |
| 3 | ↳ PWA `npm ci`, `npm test`, API build | Client 46 Node + 14 Vitest; Admin 17 Node + 45 Vitest; 5 WARs | PASS | `build.log` |
| 4 | ↳ `verify-release.sh --expected-commit 5738e5d…` (strict) | `OK, commit 5738e5d…, origin local` | PASS | `verify-release.log` |
| 5 | `bash deployment/deploy-linux.sh <that package>` | Refused (not a CI build); "nothing was deployed" | PASS (expected refusal) | Console |
| 6 | ↳ WAR content and MongoDB keys checked against the bundled JNoSQL 1.1.20 jar | 4 keys × CORE/IAM bound and defined; production URL in both bundles | PASS | `war-content.log`, `mongo-config.log` |
| 7 | `bash deployment/tests/test-verify-release.sh` | 43/43 | PASS | `release-tests.log` |
| 8 | `bash deployment/tests/test-backup-db.sh` | 15/15 | PASS | `backup-tests.log` |
| 9 | `bash deployment/tests/test-prepare-data-volume.sh` | 25/25 (first run 24/25: a test-script bug with an empty argument, fixed) | PASS | `volume-tests.log` |
| 10 | `bash deployment/tests/test-m4-provision.sh` | 31/31 (earlier runs failed because of a test-helper bug and a stub pattern, both fixed; no script defect) | PASS | `m4-tests.log` |
| 11 | `python3 deployment/tests/check_secrets.py` + scan of the 15 new files | OK (1 real finding in a new test fixed first) | PASS | `secret-scan.log` |
| 12 | `bash -n` on all `deployment/**/*.sh` | All OK | PASS | `bash-syntax.log` |
| 13 | Executable bits / LF | All runnable scripts `100755`; LF | PASS | `exec-bits.log`, `line-endings.log` |
| 14 | `keytool` certificate identical to `create-secrets.sh` | EC P-256, `DNS:localhost`, `IP:127.0.0.1`, 825 days | PASS | `tls-certificate.log` |
| 15 | `git diff --check` | Clean | PASS | — |
| 16 | ShellCheck | Not installed; download refused | NOT RUN (BLOCKED) | CI `deployment-checks` |
| 17 | `docker compose config` + `check_compose.py` | Docker not installed | NOT RUN (BLOCKED) | CI |
| 18 | `check_workflows.py` (PyYAML) | PyYAML install did not complete (no wheel for Python 3.15; stopped); download of tools refused | NOT RUN (BLOCKED) | CI |
| 19 | `runtime-acceptance.sh` with WildFly 42 + MongoDB 7 + real WARs | No server; local runtime unavailable | BLOCKED | M5 |
| 20 | `m4-provision.sh preflight/apply/verify` against AWS | Not authorized; no AWS CLI or credentials here | NOT RUN | M4 execution |
| 21 | GitHub CI on this branch | Not pushed | NOT RUN | — |
| 22 | GitHub CI on `main` `f6d9006` (historical, M3 code before remediation) | Run 46414743985: 4/4 jobs success, artifact published and re-verified | PASS (historical) | GitHub API |

---

## 5. Remaining blockers (only unresolved items)

| # | Severity | Root cause | Required action | Owner | Blocks |
|---|---|---|---|---|---|
| B1 | HIGH | Branch not pushed: the CI-only checks (ShellCheck, Compose, workflow contract) and the first **v2 CI package** have never run on GitHub. The existing artifact `smart-museum-ci-46414743985` has a v1 manifest and is (intentionally) refused. | Push `feature/m3-m4-deployment-prep`, open a PR, merge when the push run on `main` is green, then dispatch `deploy.yml` with that run id | P2 (push requires the team's approval) | M5 deployment (not M4) |
| B2 | HIGH | M2 approval not recorded | Approve: `c7i-flex.large`, eu-north-1, 20+20 GiB gp3, 1 Elastic IP, budget 20 USD/month with alerts, **stop-when-idle** policy; confirm the account plan and credit dates in the Billing console | Team / account owner | **M4** |
| B3 | HIGH | M4 is a live AWS action | Explicit authorization, then `plan` → `preflight` → `apply --confirm-cost` → `verify` (with `SSH_PRIVATE_KEY_FILE`) | Account owner + P2 | **M4** |
| B4 | MEDIUM | M3 runtime acceptance impossible on this workstation | Run `setup-server.sh` → `deploy-linux.sh <CI package>` → `runtime-acceptance.sh` on the server; every check must PASS | P2 | M5 exit (M3 runtime item) |
| B5 | MEDIUM | DEV token shared with P1 | Remediation report §5.3 procedure, with P1 | P1 + P2 | M8 |
| B6 | LOW | Public MQTT decision (M1 U6) | P1 confirms or declines 8883 (`ENABLE_MQTT`) | P1 | M8 |

---

## 6. AWS and cost report (M2 input for M4)

### 6.1 Architecture (unchanged from M1)

| Item | Decision |
|---|---|
| Region | `eu-north-1` (Stockholm), the M2 candidate |
| Topology | One Ubuntu 24.04 LTS x86_64 instance in the default VPC, default subnet, single AZ (data volume in the instance's AZ) |
| Hosted services | Nginx (80/443) → WildFly 42 (loopback 8180/8443/9990) → MongoDB 7 in Docker (loopback 27017) |
| Not used | Load balancer, NAT gateway, RDS, Route 53, CloudFront (DNS stays at Namecheap) |
| Security group | 22 from the operator's IP (/32), 80 and 443 from anywhere; 8883 closed unless P1 confirms. Matches M1 §16 (M4). Enforced by `apply` and checked exactly by `verify`. |
| Access | Imported SSH key (the private key stays on the operator's machine); IMDSv2 required |
| Storage | Root 20 GiB gp3 encrypted (OS, WildFly, releases, logs, swap); **data 20 GiB gp3 encrypted**, kept on termination, mounted on `/srv/smart-museum` for MongoDB (`prepare-data-volume.sh`). gp3 baseline 3,000 IOPS / 125 MB/s is included in the price. |
| Backups | `backup-db.sh` (manual before the demo, copied off the server) plus EBS snapshots of the data volume (M1 §12). The restore drill belongs to M9. |
| Monitoring | CloudWatch basic EC2 metrics and status checks (no extra cost); the AWS Budget alerts; `runtime-acceptance.sh` after each deployment |

### 6.2 Instance sizing

The stack needs about 3.8 GiB: WildFly ≈ 1.6 GiB, MongoDB container limit 1.5 GiB (cache 1 GiB), and about 0.7 GiB for OS, Docker and Nginx, plus 2 GB of swap as a cushion.

**Account constraint (verified):** for accounts created after 2025-07-15 on the **Free plan**, EC2 can only launch t3.micro, t3.small, t4g.micro, t4g.small, **c7i-flex.large** and **m7i-flex.large**. t3.medium is **not** available.

| Type | vCPU / RAM | Fit | eu-north-1 on-demand (third-party listing, verify) |
|---|---|---|---|
| t3.small | 2 / 2 GiB | Too small (refused by the script) | — |
| **c7i-flex.large** | 2 / 4 GiB | **Selected**: M1 scenario A with the existing caps | ≈ 0.0908 USD/h |
| m7i-flex.large | 2 / 8 GiB | Scenario B (Mosquitto + Node-RED on the server) or more headroom (`-Xmx2048m`) | ≈ 0.1017 USD/h |

### 6.3 Estimated monthly cost (USD)

Rates are assumptions to verify in the AWS Pricing Calculator for eu-north-1. Instance prices come from third-party listings; the IPv4 rate is AWS's published price; the gp3 and snapshot rates are not verified for Stockholm.

| Component | Always on (730 h) | ~120 h/month (working sessions, stopped otherwise) | Stopped all month |
|---|---|---|---|
| c7i-flex.large instance | 66.28 | 10.90 | 0 |
| gp3 40 GiB (root + data) at ~0.0836 | 3.34 | 3.34 | 3.34 |
| Public IPv4 (Elastic IP) 730 h × 0.005 | 3.65 | 3.65 | 3.65 |
| Snapshots ≤ 20 GiB at ~0.05 (upper bound) | 1.00 | 1.00 | 1.00 |
| Data transfer out | ≈ 0 (demo traffic; AWS's free outbound allowance, verify) | ≈ 0 | 0 |
| **Total** | **≈ 74** | **≈ 19** | **≈ 8** |

`bash deployment/aws/m4-provision.sh plan` recomputes this from the config (`RUN_HOURS_MONTH`).

### 6.4 Credits and risks

- **Credits are not Free Tier allowances.** On the Free plan, EC2 usage is paid from the credits at on-demand rates. **100 USD of credits lasts about 1.3 months always-on**, so the instance must be **stopped when nobody is working** (`m4-provision.sh stop`). The Elastic IP and the EBS volumes keep billing while it is stopped.
- The **Free plan ends 6 months after account creation** (team date: 2027-05-29) or when the credits run out. After that, AWS closes the account and keeps data for 90 days unless it is upgraded to the Paid plan. AWS pages disagree on whether unused credits expire at 6 or 12 months. **Check the Billing → Credits page.** If the demo (M9) falls after the plan end, the account must be upgraded before that date.
- **Charges that continue while idle:** the Elastic IP, both EBS volumes, and the snapshots. Teardown releases them in the order printed by `teardown-plan` (after a final backup and snapshot).
- **Not to create (now or ever, for this architecture):** a second instance, NAT gateway, load balancer, RDS, Route 53 hosted zone, extra Elastic IPs, provisioned IOPS or io2 volumes, and any instance type outside the Free plan list (the script refuses them unless `ALLOW_PAID_INSTANCE_TYPE=1`).

**No live AWS resource was created, modified or deleted, and no AWS API was called.** The AWS CLI is not even installed on this workstation; every AWS interaction was exercised against a stub.

Sources:
- [AWS Free Tier – compute offers](https://aws.amazon.com/free/compute)
- [EC2 Free Tier usage (instance types by account date)](https://docs.aws.amazon.com/AWSEC2/latest/UserGuide/ec2-free-tier-usage.html)
- [Choosing an AWS Free Tier plan](https://docs.aws.amazon.com/awsaccountbilling/latest/aboutv2/free-tier-plans.html)
- [AWS Free Tier FAQs](https://aws.amazon.com/free/faqs/)
- [AWS Free Tier Terms](https://aws.amazon.com/free/terms)
- [Public IPv4 address charge](https://aws.amazon.com/blogs/aws/new-aws-public-ipv4-address-charge-public-ip-insights)
- [Amazon EBS pricing](https://aws.amazon.com/ebs/pricing)
- [t3.medium in eu-north-1 (DoiT)](https://www.doit.com/compute/spot/eu-north-1/t3.medium)
- [c7i-flex.large pricing](https://www.devzero.io/instances/aws/c7i-flex.large)
- [m7i-flex.large pricing (aws-pricing.com)](https://aws-pricing.com/m7i-flex.large.html)

---

## 7. Roadmap status

The authoritative table is in M1 §20 (updated in this commit). Sequence: **M2 approval → M4 → M5 → M6 / M7 → M8 → M9.**

| Milestone | Status | Depends on |
|---|---|---|
| M0, M1 | DONE | — |
| M2 Cost gate | Analysis done (§6), **approval pending** | — |
| M3 Linux preparation | **Implementation complete; runtime acceptance BLOCKED locally** (runs on the first server) | Push + CI for the CI-only checks |
| M4 VM provisioning | **Automation ready and tested; not executed** | M2 approval, authorization |
| M5 Bootstrap & hardening | Not started (scripts ready: `prepare-data-volume.sh`, `setup-server.sh`, `create-secrets.sh`, `runtime-acceptance.sh`) | M4 |
| M6 CI/CD to EC2 | Not started (artifact contract and gating done) | M5 |
| M7 DNS & HTTPS | Not started | M5 |
| M8 Deployment & IoT | Not started | M6, M7; token rotation |
| M9 Acceptance & demo | Not started | M8 |

---

## 8. Git state

| Item | Value |
|---|---|
| Initial | `main` `f6d9006`; 14 modified + 9 untracked remediation paths; 6 duplicate report copies |
| Final | Branch `feature/m3-m4-deployment-prep`, 3 local commits on top of `f6d9006`; working tree clean except the 6 untracked duplicate copies (left in place, non-authoritative) and ignored `build/` |
| `main` | Unchanged |
| Push / PR / merge | **None** |
| Deleted files | None |

---

## 9. Next action

**Push `feature/m3-m4-deployment-prep` and open the PR** (`git push -u origin feature/m3-m4-deployment-prep`). This is the only remaining step that can close the CI-only checks (ShellCheck, Compose, workflow contract, Ubuntu runs of the 114 deployment tests) and produce the first deployable v2 package. Do it in parallel with the team's M2 approval in §6, which unblocks M4.
