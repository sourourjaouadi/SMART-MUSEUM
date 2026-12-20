# Integration matrix (shared)

One row per user-visible capability of the final demo. Status levels are kept apart, as the plan asks:
**code** (in `main`) · **CI** (automated test passes) · **deployed** (in the production release) ·
**live-demo** (observed working end to end in the demo environment, with a date).

First version: Member C, 2026-12-21, from the evidence files in this folder. Each owner updates their
own rows; a status moves only with a link to evidence.

Production release at this date: `6df6054` (see `aws-baseline.md`). Candidate: `62f3b3d`
(`release-acceptance.md`).

| ID | Capability | Evidence | Owner | Code | CI | Deployed | Live-demo | Blocker or accepted limit |
|---|---|---|---|---|---|---|---|---|
| IOT-01 | Normal timestamped simulated reading visible | `iot-baseline.md`, `iot-e2e-evidence.md` | A | Yes | Yes (gateway, Node-RED tests) | Ingest API yes; scenarios run on the demo host | No | Demo host for broker and Node-RED not recorded |
| IOT-02 | Anomaly scenario opens an alert | `iot-scenarios-and-e2e.md` | A+B | Yes | Yes (unit) | No (alerts are in `62f3b3d`) | No | Needs the `62f3b3d` deployment |
| IOT-03 | Recovery resolves the alert | `iot-scenarios-and-e2e.md` | A+B | Yes | Yes (unit) | No | No | Same |
| SEC-01 | CLIENT cannot read an unassigned zone | `mcp-security-matrix.md`, API tests | B+C | Yes | Yes | Yes (zone checks in `6df6054`) | No | Re-check on production after deployment |
| AI-01 | Configured provider answers with a source | `ai-baseline.md`, `ai-provider-config.md`, `llm-evaluation.md` | B+C | Yes | Mock 54/54; live tests skipped without a key | Mock only | Gemini on 2026-12-06 (before prompt v2) | Gemini key needed in production |
| MCP-01 | Tool creates a proposal only | `mcp-security-matrix.md` | B | Yes | Yes | No (in `62f3b3d`) | No | Needs the deployment |
| HITL-01 | ADMIN approval leads to a simulated acknowledgement | `DOCS/CLIMATE_AGENT_HITL.md`, `deployment/tests/e2e-climate-hitl.sh` | A+B | Yes | Yes | No | No | Needs the deployment, then `CONTROL_ENABLED=true` with a control token and the Node-RED bridge, for the demo only |
| DB-01 | Insert, read, idempotent ingestion, valid updates | `iot-scenarios-and-e2e.md` (CRUD matrix template) | A | Yes | Yes | Yes | No | Matrix to fill on the sandbox; no destructive test on production |
| CI-01 | Release artifact bound to a successful `main` SHA | `release-acceptance.md` | C | Yes | Yes (50645717223) | `6df6054` yes; `62f3b3d` pending | Yes (2026-12-08 CD) | — |
| TLS-01 | Fresh HTTPS/TLS scan and grade | `tls-ssl-labs.md` | C | — | — | Yes | **A+ on 4 names, 2026-12-20 23:14 UTC** | Re-scan right before the presentation |
| OPS-01 | Health, backup and rollback | `aws-baseline.md`, `release-acceptance.md` | C | Yes | Yes | Yes | Automatic restore seen 2026-12-08 | Reboot for security updates pending |
