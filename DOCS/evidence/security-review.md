# Architecture and security review (Member C, C3)

Review of the production deployment and of the release candidate `62f3b3d`, on 2026-12-20/21 (UTC).
Based on observation of the server (`aws-baseline.md`), a fresh TLS assessment (`tls-ssl-labs.md`), the
source code and the CI. Features owned by Members A and B were reviewed, not changed.

## 1. Architecture as deployed

```
Internet ──443/80──► WildFly 42 (Ubuntu 26.04, EC2, Elastic IP 13.50.54.130)
                       ├─ www   → Client PWA (static)
                       ├─ admin → Admin PWA (static)
                       ├─ client → 301 to www
                       └─ api   → API WAR (/api only)  ── JWT of the user
                                     │ HTTPS 127.0.0.1:8443 + INTER_SERVICE_TOKEN
                                     ├─► CORE WAR (measurements, zones, alerts, control)
                                     └─► IAM WAR  (accounts, BCrypt, JWT HS256 signing)
                                     MongoDB 7 (Docker, 127.0.0.1:27017, SCRAM, app user readWrite on one database)
Demo host (Member A): gateway → MQTT → Node-RED ──HTTPS + INGEST_SERVICE_TOKEN──► POST /api/ingest/measurements
Assistant: API → model provider (mock today; Gemini when configured) and API → its own /api/mcp with the user's JWT
```

## 2. Controls reviewed

| Area | Observation | Verdict |
|---|---|---|
| Exposure | Only 22 (3 source addresses), 80 and 443 reachable; CORE, IAM, management, MongoDB on loopback; unknown hosts and bare IP 404 | OK |
| TLS | A+ on all four names, TLS 1.2/1.3 only, HSTS one year, CAA, automatic renewal tested | OK |
| Browser headers | CSP limited to `self` and the API host, `frame-ancestors 'none'`, `nosniff`, `no-referrer` on the PWAs | OK |
| CORS | Exact origins `www`, `client`, `admin`; HTTPS only | OK |
| Authentication | BCrypt password hashes; JWT HS256 with a 48-byte random key, 15-minute tokens; login concurrency limited at the edge (5 concurrent, queue 20) | OK, see finding 6 |
| Authorisation | Roles CLIENT/ADMIN; zone checks in API and MCP tools; MCP runs with the caller's JWT, so the model cannot exceed the user's rights (Member B, `mcp-security-matrix.md`) | OK (code and CI); live check pending |
| Service tokens | `INTER_SERVICE_TOKEN` (API → CORE/IAM), `INGEST_SERVICE_TOKEN` (Node-RED → API), `CONTROL_SERVICE_TOKEN` (control bridge): at least 32 characters, compared in constant time, must differ from each other | OK |
| Climate control (candidate release) | Off by default; `CONTROL_SIMULATED_ONLY=true` by default; only an ADMIN can approve; the model has no approval tool; kill switch per zone | OK; keep off in production except during the prepared simulated demo |
| Secrets | Root-only `prod.env` (600); key stores 600; no secret in Git (`check_secrets.py` in CI); AI key logged only as `set`/`unset` | OK, see finding 4 |
| Internal TLS | API trusts the internal certificate through `INTERNAL_TLS_CA_CERT` only; no JVM-wide trust store change | OK |
| Database | Authenticated, loopback only, application user limited to `readWrite` on its database; data on an encrypted EBS volume | OK |
| Backups | Daily dump, 14 days kept, restore tested (2026-11-30 and during the 2026-12-08 migration) | OK, see finding 5 |
| Release chain | Release built only by CI on `main`; CD downloads that artifact, checks checksums and commit, needs the `production` approval, opens SSH only for the runner, restores automatically on failure | OK |
| Recovery | CloudWatch auto-recover and auto-reboot; rollback instance kept; migration rollback plan documented | OK |
| Host | SSH keys only, ufw, unattended security updates; one reboot pending | See finding 3 |

## 3. Findings

| # | Finding | Severity | Status / mitigation | Owner |
|---|---|---|---|---|
| 1 | Production ran `6df6054`, without the demo features | High (demo) | **Closed 2026-12-21**: `5e49458` deployed, runtime acceptance 57/57 (`release-acceptance.md`, section 3) | C |
| 2 | Assistant in `mock` mode in production | High (rubric) | Waiting for the Gemini key; procedure in `ai-provider-config.md` | C with B |
| 3 | Installed `libc6`/`dbus` security updates not active until reboot; 15 other updates pending | Medium | Apply and reboot in a quiet window after a backup (about 2 minutes of downtime). Not done during this review: it needs the owner's go. | C |
| 4 | `BOOTSTRAP_ADMIN_*` (with a password) still in `prod.env` | Medium | Remove after checking the admin can sign in; the value never left the server | C |
| 5 | Backups are on the same data volume as the database; no EBS snapshot | Medium | Accepted for the MVP if documented; better: a scheduled EBS snapshot (AWS Data Lifecycle Manager) or a copy to S3 | C |
| 6 | No per-account lockout or rate limit on login (only a concurrency limit) | Low | Accepted for the MVP (BCrypt hashes, 15-minute tokens); note as a known limit | B (code) |
| 7 | No automated dependency vulnerability scan (no Dependabot or CodeQL) | Low | Add `.github/dependabot.yml` for Maven, npm, pip and GitHub Actions after the demo | C |
| 8 | Two SSH source addresses without description | Low | Identify and remove the unused ones | C with A |
| 9 | Stopped rollback instance past its validation week | Low | Snapshot then terminate with the team's agreement | C |
| 10 | TLS 1.2 still offers CBC suites | Info | Accepted, grade A+ (`tls-ssl-labs.md`) | C |

No critical finding. No secret exposure found.

## 4. Release readiness

| Gate | State |
|---|---|
| Current production healthy, A+, backed up, recoverable | **Yes** |
| Demo release deployed and accepted | **Yes**: `5e49458`, 2026-12-21; signed-in browser smoke test still to do |
| Live AI provider in production | **No**: waiting for the key (finding 2) |
| Team rehearsal (M4) | Not yet |

Sign-off: **not yet ready for the final release.** Finding 1 is closed. Readiness can be signed
after finding 2 is closed and the signed-in smoke test and team rehearsal pass. Findings 3 and 4 should be closed in the same
maintenance window.
