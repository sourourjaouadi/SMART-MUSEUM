# M5 Implementation Report

SMART-MUSEUM — P2 (middleware, deployment, DevOps)

| Item | Value |
|---|---|
| Date | 2026-11-30 |
| Branch | `feature/m3-m4-deployment-prep` |
| Scope | Local implementation and automated tests only |

## 1. Requirements and acceptance criteria

M5 implements reproducible Ubuntu 24.04 bootstrap and hardening, preserving M3/M4 safeguards.
Acceptance remains partly server-dependent: live package installation, disk mounts, Docker,
WildFly, UFW, Nginx and public TLS cannot be executed on this workstation.

## 2. Implementation completed

- Added `m5-bootstrap.sh` with `preflight` and `apply` modes.
- Strengthened `setup-server.sh` with Ubuntu 24.04 and x86_64 guards.
- Preserved existing setup-server idempotency: existing WildFly, secrets and MongoDB data are not
  overwritten; swap, firewall, systemd and Docker configuration are reapplied safely.
- Added `m5-readiness.sh`, a read-only consolidated verifier with `PASS`, `FAIL`, `WARN` and
  `BLOCKED` output.
- Documented exact bootstrap, rerun, secret, TLS and verification commands.
- Added M5 contracts to CI.

Existing M3/M4 controls remain authoritative for destructive disk protection, secret preservation,
MongoDB loopback/authentication, bounded resources, SSH restrictions, release provenance and
read-only runtime acceptance.

## 3. Files created or modified

| File | Change |
---|---
| `deployment/production/m5-bootstrap.sh` | New M5 preflight/application orchestrator |
| `deployment/production/m5-readiness.sh` | New read-only consolidated readiness verifier |
| `deployment/production/setup-server.sh` | Added OS/architecture and prerequisite guardrails |
| `deployment/tests/test-m5.sh` | New M5 static and contract tests |
| `.github/workflows/ci.yml` | Runs M5 tests in deployment-checks |
| `deployment/production/README.md` | Added M5 commands and recovery procedure |
| `DOCS/deployment/M1_DEPLOYMENT_ARCHITECTURE_AND_RESOLUTION_PLAN.md` | Updated M5 roadmap status |

## 4. Tests actually run

```text
bash deployment/tests/test-m5.sh
16 passed, 0 failed

bash -n deployment/production/m5-bootstrap.sh
bash -n deployment/production/m5-readiness.sh
bash -n deployment/production/setup-server.sh
```

Additional executed regressions:

```text
Node-RED flow tests: 31 passed
backup-db tests: 15 passed
prepare-data-volume tests: 25 passed
M4 provisioning tests: 31 passed
release verification tests: 43 passed
M3 no-build validation: 11 PASSED, 0 FAILED, 8 NOT_RUN
```

The gateway-agent pytest suite was not run because pytest is not installed in the available Python
environment. Docker, ShellCheck and live WildFly/MongoDB/UFW runtime checks are also not available
locally and remain blocked by the server/CI environment.

## 5. Security decisions

- MongoDB remains on loopback, authenticated, capped and persisted on a dedicated volume.
- Existing production secrets are preserved; no secret values are printed or committed.
- The bootstrap refuses unsupported OS/architecture and missing server host configuration.
- Public firewall exposure remains 22/80/443, plus optional 8883 only when explicitly enabled.
- WildFly and MongoDB management ports remain loopback-only.
- The readiness command is read-only and makes no service or resource changes.

## 6. Remaining blockers

M4 AWS execution and M5 server execution remain unperformed. Live verification requires an
authorized Ubuntu 24.04 EC2 host, the dedicated data volume and DNS/TLS inputs.

## 7. Exact server commands

```bash
sudo bash deployment/production/m5-bootstrap.sh preflight
sudo cp deployment/production/server.env.example /etc/smart-museum/server.env
sudo nano /etc/smart-museum/server.env
sudo bash deployment/production/m5-bootstrap.sh apply
sudo bash deployment/production/m5-readiness.sh
sudo bash deployment/production/runtime-acceptance.sh
```

## 8. Milestone status

| Check | Status |
|---|---|
| Bootstrap implementation | **Implemented** |
| Secret and persistence safeguards | **Implemented** |
| Local M5 tests | **Locally verified** |
| Shell syntax | **Locally verified** |
| Live OS/package/Docker/WildFly/UFW/MongoDB readiness | **Server-verified pending M4** |
| Public TLS validation | **Server-verified pending M7** |
