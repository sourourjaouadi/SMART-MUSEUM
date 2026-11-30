# M6 Implementation Report

SMART-MUSEUM — P2 (middleware, deployment, DevOps)

| Item | Value |
|---|---|
| Date | 2026-11-30 |
| Branch | `feature/m3-m4-deployment-prep` |
| Scope | Local implementation and automated tests only |

## 1. M6 objectives

M6 prepares CI/CD and release-to-deployment automation without provisioning AWS, SSHing to a
server, changing DNS or deploying an application.

## 2. Implementation completed

- Preserved the existing CI five-WAR build and version-2 provenance manifest.
- Preserved strict artifact verification in `verify-release.sh` and `release_manifest.py`.
- Strengthened `deploy-wars.sh` with `current` release tracking and existing `previous` rollback.
- Added `m6-deploy.sh` as the server-side verify-before-deploy entrypoint.
- Added explicit manual confirmation and the protected GitHub `production` environment to CD.
- Added SSH host-key validation, least-privilege read permissions and artifact provenance checks.
- Added CI coverage for M6 workflow and rollback contracts.

## 3. Files changed

| File | Change |
|---|---|
| `.github/workflows/deploy.yml` | Added protected manual deployment job |
| `.github/workflows/ci.yml` | Added M6 tests to deployment checks |
| `deployment/production/m6-deploy.sh` | Added strict server verify/deploy/report entrypoint |
| `deployment/production/deploy-wars.sh` | Added `current` release tracking |
| `deployment/production/README.md` | Documented M6 workflow and server setup |
| `deployment/tests/test-m6.sh` | Added M6 static/mock-contract tests |
| `deployment/tests/check_workflows.py` | Updated workflow security and artifact contract checks |
| `deployment/m3-validate.sh` | Added M5/M6 contract suites to validation |
| `DOCS/deployment/M1_DEPLOYMENT_ARCHITECTURE_AND_RESOLUTION_PLAN.md` | Updated M6 roadmap status |

## 4. Architecture

Build CI remains unprivileged and deploy-free. A successful push on `main` publishes a verified
five-WAR artifact. The manual CD workflow checks the CI run and artifact provenance again,
downloads the exact run artifact twice (verification and deployment), requires `DEPLOY`
confirmation and protected-environment approval, stages the release on the server and invokes
`m6-deploy.sh`.

The server entrypoint verifies the package with CI provenance, calls `deploy-linux.sh`, and writes
a secret-free JSON deployment report. `deploy-wars.sh` deploys CORE, IAM, API, Client and Admin,
checks health and restores the prior known verified backup when deployment fails.

## 5. Release and deployment security

- Workflow trigger is `workflow_dispatch` only.
- Deployable CI runs must be successful push runs on `main` in this repository.
- Artifact and manifest commits, run ID, repository and ref must agree.
- Production deployment is separated from normal CI.
- GitHub environment protection and required reviewers are required account configuration.
- SSH uses a dedicated key and a pinned `known_hosts` entry.
- Deployment permissions remain read-only in GitHub.
- Release verification rejects missing, extra, empty, tampered or mismatched WARs and secrets.
- Deployment report permissions are root-only.

## 6. Test commands and actual results

```text
bash deployment/tests/test-m6.sh
11 passed, 0 failed

bash deployment/tests/test-m5.sh
16 passed, 0 failed

bash deployment/tests/test-verify-release.sh
43 passed, 0 failed

bash deployment/production/m6-deploy.sh
Shell syntax passed.

bash deployment/production/deploy-wars.sh
Shell syntax passed.

python3 deployment/tests/check_workflows.py
check-workflows: OK

python3 -I deployment/tests/check_secrets.py
check-secrets: OK
```

Workflow YAML contract:

```text
python3 deployment/tests/check_workflows.py
check-workflows: OK (ci.yml, deploy.yml, frontend-ci.yml, middleware-ci.yml)
```

## 7. Tests NOT RUN

- Live SSH deployment.
- AWS resource operations.
- Real EC2 server provisioning or access.
- WildFly deployment and live health checks.
- Public Nginx/TLS validation.
- MongoDB live health validation.
- Docker Compose rendering in the available local shell.

## 8. Remaining server-dependent work

M4 must create the EC2 server. M5 must be server-accepted. The GitHub `production` environment
must be configured with required reviewers, `SSH_DEPLOY_KEY`, `WILDFLY_SSH_HOST`,
`WILDFLY_SSH_KNOWN_HOSTS`, and the `WILDFLY_SSH_USER` variable.

The server repository must exist at the configured safe `/srv/smart-museum/...` directory.
The first real workflow dispatch should verify, stage and deploy the current main release.

## 9. Milestone status

| Area | Status |
|---|---|
| CI build and release package | Implemented |
| Artifact verification | Locally verified |
| Manual protected CD workflow | Implemented locally |
| Server deployment entrypoint | Implemented locally |
| Deployment and rollback test contracts | Locally verified |
| Live SSH/server deployment | BLOCKED pending M4/M5 |
