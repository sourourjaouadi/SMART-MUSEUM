# M3 - Pre-implementation findings

Written by `M3-run.ps1` on 2026-11-30 11:48 before any file was changed.

- Branch `main`, commit `e0fba8a61e60102a2962a734d46502672d5ffde4`; 21 tracked change(s) and 13 untracked file(s), all preserved.
- M3 target files: 0 match the audited version and will be updated, 0 will be created, 30 already contain the M3 version, 0 conflict.

- `DOCS/deployment/M0_DEPLOYMENT_READINESS_AUDIT.md` - present (read by the team; its findings are cross-checked in B.3)
- `DOCS/deployment/M1_DEPLOYMENT_ARCHITECTURE_AND_RESOLUTION_PLAN.md` - present (read by the team; its findings are cross-checked in B.3)

### B.3 Verified pre-implementation findings (code at `a5e02c3`)

| # | Finding | Still applies? | Evidence |
|---|---|---|---|
| F1 | The API internal client builds a plain JAX-RS client with no trust configuration | Yes | `InternalServiceClient.client()`; trust only came from a JVM-wide `-Djavax.net.ssl.trustStore` appended to `standalone.conf` by `configure-wildfly.sh` (a copy of the JDK `cacerts` plus the internal certificate) |
| F2 | CORE/IAM MicroProfile Config does not map the MongoDB credentials | Yes | Only `jnosql.mongodb.host` and `jnosql.document.database` were declared |
| F3 | WildFly 41 references | Partly | Production scripts already use 42.0.0.Final (SHA-1 verified against the official archive); `middleware/README.md` still said "WildFly 41/42"; historical handoff docs and a DEV folder name keep "41" |
| F4 | Linux build does not build the PWA WARs | Yes, and worse | `build-linux.sh` did not build the PWAs, built `core/iam/api` one by one without installing `contracts` (fails on a clean machine), and tested `$?` after a pipeline (a failed build was not detected) |
| F5 | `deploy.yml` expects `smart-museum-ci-<id>`, no job produces it | Yes, and worse | `deploy.yml` was invalid YAML (`description 'CI run…'`, steps without `run:`), downloaded without `run-id`, and "deployed" by touching marker files |
| F6 | `ci.yml` broken | Yes (new finding) | `npm ci` at the repository root (no `package.json`), `pytest gateway-agent/test/` (folder is `tests/`), PWA WAR expected from `npm run build`, `actions/cache@v3` deprecated |
| F7 | `deploy-linux.sh`, `health-linux.sh` unusable | Yes (new finding) | `deploy-linux.sh` has a Bash syntax error (line 258) and deploys `*.m2-staging` names; `health-linux.sh` fails at line 15 (`REPO_ROOT: unbound variable`) |
| F8 | Exposed DEV `INGEST_SERVICE_TOKEN` in a local `.env` | Yes (local file) | `.env` is ignored and was never tracked on any branch; the token is shared by `middleware/config/dev.env` and the P1 Node-RED container (`docker-compose.yml`) |
| F9 | Unbounded JVM memory | Partly | WildFly 42 `standalone.conf` defaults to `-Xms64m -Xmx512m` with **no** `MaxMetaspaceSize` |
| F10 | Build leftovers committed at the root | Yes (new finding) | `checksums.txt`, `release-manifest.json` (Windows paths, 2026-11-22), `compute_checksums.py`, `test-cd-workflow.sh`, `verify-spec.ps1` from commit `d04cec7` |

