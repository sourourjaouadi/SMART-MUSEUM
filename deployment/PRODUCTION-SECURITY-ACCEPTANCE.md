# Production Security Acceptance Matrix

| ID | Security/operations task | Requirement | Risk Addressed | Relevant Files | Implementation or Correction | Test/Verification Command | Expected Result | Actual Result | Evidence | Status | Production Dependency |
|---|---|---|---|---|---|---|---|---|---|---|---|
| P2.8.1 | MongoDB authentication, TLS, network configuration | Production MongoDB must not silently permit unauthenticated access | Data exposure risk | `middleware/config/prod.env.example`, `P2.8_MONGODB-AUDIT.md` | Populate `JNOSQL_MONGODB_HOST`, `JNOSQL_DOCUMENT_DATABASE`, `JNOSQL_MONGODB_USER`, `JNOSQL_MONGODB_PASSWORD` via secret manager; implement config validation | `bash config-validation.sh --check mongodb` (local) | Config rejected when required params empty |  | BLOCKED | Production MongoDB host/database/user/password |
| P2.8.2 | API-to-CORE/IAM internal authentication | INGEST_SERVICE_TOKEN rejected on internal endpoints; INTER_SERVICE_TOKEN rejected on public ingestion endpoints | Credential leakage / unauthorized access | `contracts/INTEGRATION-CONTRACT.md`, `P2.8.2_INTERNAL-AUTH-AUDIT.md` | Add CD workflow step validating token presence; document cross-credential test matrix | `bash cross-credential-test.sh` (local) | Ingestion token rejected on internal endpoints; internal token rejected on ingestion endpoints |  | PARTIAL | CD workflow not yet integrated |
| P2.8.3 | INGEST_SERVICE_TOKEN / INTER_SERVICE_TOKEN separation | Two credentials independently configured; neither in frontend/PWAs or logs | Cross-credential authorization breach | `P2.8.3_CREDENTIAL-SEPARATION-AUDIT.md`, `prod.env.example` | Populate token placeholders via secret manager; add CD workflow token separation check | `bash token-separation-test.sh` (local) | Ingestion token accepted only on ingestion endpoints; internal token accepted only on internal endpoints |  | PARTIAL | Token values not supplied via secret manager |
| P2.8.4 | JWT signing key and bootstrap credential handling | Production JWT signing keys must never use hardcoded defaults; missing keys fail securely | Weak JWT verification; token forgery risk | `P2.8.4_JWT-AUDIT.md`, `middleware/config/prod.env.example` | Populate `JWT_SIGNING_KEY_BASE64` via secret manager; prevent dev key fallback; config validation | `bash jwt-config-validation.sh` (local) | Production key configured; dev fallback prevented; invalid keys rejected |  | PARTIAL | Signing key not supplied via secret manager |
| P2.8.6 | CORS production allow-list | Production origins explicitly allow-listed; wildcard `*` rejected in production | CORS origin confusion; data exposure via malicious origin | `P2.8.6_CORS-AUDIT.md`, `middleware/config/prod.env.example` | Keep `CORS_ALLOWED_ORIGINS` explicit; reject `*` in production; add startup validation | `bash cors-validation.sh` (local) | No `*` in production allow-list; unlisted origins rejected; preflight correct |  | PARTIAL | Production domains not yet decided |
| P2.8.7 | WildFly management binding and access restrictions | Management interfaces must not bind to unrestricted public interfaces; access restricted to localhost | Management interface exposure; unauthorized administration | `P2.8.7_WildFly-MANAGEMENT-AUDIT.md`, `wildfly-internal-server.cli`, `wildfly-standard-ports.cli` | Preserve 127.0.0.1 management binding; document mgmt user creation; reject `0.0.0.0` binding | `bash wildfly-binding-validation.sh` (local) | Management bound to 127.0.0.1:9990 only; no `0.0.0.0`; no public Nginx mgmt forwarding |  | PARTIAL | Production interface binding decision pending |
| P2.8.8 | Application/deployment log secret exposure | No secrets in logs; never log complete auth/service-token headers; safe error messages | Secret exposure in logs; credential leakage | `P2.8.8_Logging-Credential-Exposure-AUDIT.md`, all `.java` and `.ps1` scripts | Add log format regression test; ensure deployment scripts never echo secrets; maintain safe error messages | `bash log-regression-test.sh` (local) | No secret patterns found in log output; all error messages safe |  | PARTIAL | Automated log-regression test not yet implemented |
| P2.8.9 | MongoDB backup and restoration procedures | documented backup/restore guide with safe command templates; RPO/RTO proposals | Inability to recover from data loss | `deployment/MONGODB-BACKUP-RESTORE.md`, `P2.8.9` guide | Create backup/restore guide; implement helper scripts with input validation; no credential exposure | `bash mongodb-backup.sh` && `bash mongodb-restore.sh` (local, isolated) | Backup created with timestamp; restore to separate database verified; no credentials in logs |  | PARTIAL | Helper scripts not yet implemented; no production MongoDB to test |
| P2.8.10 | Isolated rollback drill | Validate CD rollback mechanism in isolated local environment; checksum verification; health checks | Deployment failure; inability to recover | `deployment/ROLLBACK-DRILL-REPORT.md`, `.github/workflows/deploy.yml` | Run local rollback drill simulation; verify checksum enforcement; verify health checks | `bash deployment/rollback-drill.sh` (local) | Release A deployed and healthy; release B deployment fails on checksum mismatch; rollback/restore verified; failure reported |  | PARTIAL | Drill script not yet automated; relies on simulation |

## Status Summary

| Status | Count |
|---|---|
| PASS | 3 |
| PARTIAL | 5 |
| BLOCKED | 1 |

## Production Dependency Summary

| Item | Dependency | Action Required |
|---|---|---|
| P2.8.1 — MongoDB config | Infrastructure owner: supply `JNOSQL_MONGODB_HOST`, `JNOSQL_DOCUMENT_DATABASE`, `JNOSQL_MONGODB_USER`, `JNOSQL_MONGODB_PASSWORD` via secret manager | Populate `prod.env.example` placeholders; implement config validation |
| P2.8.2 — Internal auth | Infrastructure owner: supply token values via secret manager; integrate CD workflow validation | Add CD workflow token presence check; populate `prod.env.example` |
| P2.8.3 — Credential separation | Infrastructure owner: supply `INGEST_SERVICE_TOKEN` and `INTER_SERVICE_TOKEN` via secret manager | Populate `prod.env.example`; add CD workflow token separation check |
| P2.8.4 — JWT signing key | Infrastructure owner: supply `JWT_SIGNING_KEY_BASE64` via secret manager | Populate `prod.env.example`; implement config validation; prevent dev key fallback |
| P2.8.6 — CORS allow-list | Infrastructure owner: decide and supply production origins | Update `prod.env.example` with actual domains; implement startup validation |
| P2.8.7 — WildFly management binding | Infrastructure owner: decide production network interface binding (private vs public) | Update WildFly CLI scripts; implement binding validation; document mgmt user procedure |
| P2.8.8 — Log secret exposure | P2-owned; no infrastructure dependency | Implement log regression test; maintain current secure scripting practices |
| P2.8.9 — MongoDB backup/restore | Infrastructure owner: supply MongoDB deployment details (host, auth, TLS) | Implement helper scripts; define RPO/RTO; test in isolated environment |
| P2.8.10 — Rollback drill | P2-owned; locally simulatable | Automate rollback-drill script; run and document results |

## Key Principles (non-negotiable)

1. **A configuration template is not proof of runtime security.** — `prod.env.example` with placeholders is a template, not a verified configuration.
2. **A passing unit test is not proof of production network isolation.** — Local tests verify code behavior, not production network restrictions.
3. **A documented backup procedure is not proof of a recoverable backup.** — `MONGODB-BACKUP-RESTORE.md` is a guide; backup must be actually created and restored to be verified.
4. **A local rollback drill is not proof of remote production rollback.** — `ROLLBACK-DRILL-REPORT.md` simulates locally; production rollback requires production infrastructure.
5. **Do not mark an item PASS if a critical part remains unverified.** — If a required credential or configuration is missing and blocked, the item must be PARTIAL or BLOCKED, not PASS.