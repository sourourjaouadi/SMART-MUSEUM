# Release acceptance (Member C, C2)

Status on 2026-12-21 10:30 UTC: **`5e49458` is deployed and accepted (section 3).** Sections 1 and 2 keep
the state recorded before that deployment, on 2026-12-20 23:20 UTC. A production deployment needs the `production` environment approval in GitHub, given by a
person (Member C or the team), never by an automated agent.

## 1. Previous production release (until 2026-12-21 10:27 UTC)

| Item | Value |
|---|---|
| Commit | `6df60540eb1bfcf1fef4d1024bec4c1b3541bb88` (PR #27) |
| CI run | 47959328931, Smart Museum Full-Project CI, success |
| CD run | 47959662497, Smart Museum Production CD, success, approved in the `production` environment |
| Deployed | 2026-12-08 01:07 UTC; server report `m6-deploy-*.json`: `PASS`, `completed` |
| Release on the server | `/opt/smart-museum/releases/current` → `/srv/smart-museum/incoming/47959328931` (5 WARs + `SHA256SUMS` + `release-manifest.json`, commit checked by `verify-release.sh`) |
| Runtime acceptance after deployment | 57/57 (`runtime-acceptance.sh`, 2026-12-08) |
| Health today | `HEALTHY` (2026-12-20 23:10 UTC, see `aws-baseline.md`) |
| Previous release kept | `/opt/smart-museum/releases/previous` (automatic restore on a failed health check) |

### Deployment history worth knowing

- 2026-12-08, CD run 47955150567, commit `cd256c7`: failed and was **restored automatically**. Cause:
  the API WAR had no JSON writer after Jackson was excluded (WildFly turned off JSON-B because of
  LangChain4j's Jackson annotations, `WFLYRS0018`). Fixed in PR #27 (`resteasy.preferJacksonOverJsonB=false`),
  reproduced and verified on a clean WildFly 42 before the merge.
- 2026-12-08, Ubuntu 26.04 migration: same release moved to the new instance, about 1 minute of downtime
  (`DOCS/deployment/UBUNTU_26_04_MIGRATION.md`).

## 2. Release candidate as prepared

The commit finally deployed is `5e49458`: `62f3b3d` plus five evidence documents, no code change. Its own CI
run, 50779512610, was used.

| Item | Value |
|---|---|
| Commit | `62f3b3db7d26d14fad259698b48884d960080928` (`main`, PR #36) |
| Content since production | PRs #28 to #36: climate monitoring and Human-in-the-Loop control (off by default), LLMOps (prompt versions, runs, feedback, cost), IoT simulation scenarios, evidence documents |
| CI run | **50645717223**, Smart Museum Full-Project CI, success. Jobs: build and verify the five WARs, deployment scripts and secrets checks, gateway agent tests, Node-RED flow tests, published artifact check |
| Release artifact | `smart-museum-ci-50645717223`, 22.7 MB, digest `sha256:6ff94cc852688a8e45978a956faf7a13d75ccc637be99a39c27bc90d9c60e72d`, kept until 2027-01-19 |
| Other workflows | Middleware CI (MongoDB integration) 50617261225 and offline LLM evaluation 50617063992 passed on the same code (`0f1208c`; `62f3b3d` only adds documents) |
| New production settings required | **None.** New variables are optional. `CONTROL_SERVICE_TOKEN` is required only if `CONTROL_ENABLED=true`, which stays off. |

### Deployment checklist

1. [x] CI green on the exact commit, artifact present and not expired.
2. [x] No new required variable; `CONTROL_ENABLED` absent (off) and `CONTROL_SIMULATED_ONLY` default `true`.
3. [ ] Backup just before: `sudo /srv/smart-museum/SMART-MUSEUM/deployment/production/backup-db.sh /srv/smart-museum/backups/before-62f3b3d.archive.gz`
   (the daily backup also exists; the CD workflow does not take one itself).
4. [ ] GitHub → Actions → **Smart Museum Production CD** → Run workflow, `ci_run_id` = `50645717223`, confirm, approve.
5. [ ] Check: CD run green, `/var/log/smart-museum/m6-deploy-*.json` = `PASS` with commit `62f3b3d`.
6. [ ] `sudo bash deployment/production/runtime-acceptance.sh` → all checks pass; `healthcheck.sh` → `HEALTHY`.
7. [ ] Smoke test in a browser: sign in on www and admin, latest measurements, alerts page, assistant answer labelled `mock` (or the live model once configured), control page shows control disabled.
8. [ ] Record the CD run ID, the time and the result in section 3 of this file.

### If it fails

`deploy-wars.sh` restores the previous release by itself when the health check fails (seen on
2026-12-08). To return to `6df6054` later by hand: `sudo deployment/production/deploy-wars.sh --rollback`,
or run the CD workflow again with CI run 47959328931. The database is not migrated by this release (new
collections only: `ai_runs`, `ai_feedback`, control and proposal collections), so the previous release
can run on the same data.

## 3. Results of the next deployment

| Item | Result |
|---|---|
| Commit | `5e4945852c5cb3258b89bed170bb2c40cf827c42` (PR #37) |
| CI run | 50779512610, success, 5 jobs of 5 |
| CD run | 50780174720, success, approved in the `production` environment |
| Deployed | 2026-12-21, 10:27:28 to 10:28:05 UTC; server report `m6-deploy-20261221T102728Z.json`: `PASS` |
| Release on the server | `current` → `/srv/smart-museum/incoming/50779512610`; `previous` → `backup-20261221-102728` (`6df6054`) |
| Backup | Daily dump of 2026-12-21 02:35 UTC, about 8 hours old, archive integrity checked. No separate dump was taken just before the deployment (checklist step 3). |
| Runtime acceptance | **57 passed, 0 failed** (`runtime-acceptance-20261221T102836Z.json`) |
| Health | `HEALTHY` at 10:28:40 UTC |
| Public addresses | `www`, `admin`, `/api/health`: 200; `client`: 301 to `www` |
| New endpoints without a token | `/alerts`, `/actions`, `/ai/ops/metrics`, `/ai/conversations`: 401 |
| Modes logged at start-up | Control `enabled=false simulatedOnly=true`; assistant `mode=mock`, prompt `assistant.v2` |
| Server log since the deployment | 0 error. 2 deployment warnings, both harmless; `WFLYRS0018` was also logged with `6df6054`, and `resteasy.preferJacksonOverJsonB=false` is in the deployed WAR |

**Not verified yet:** the signed-in smoke test in a browser (checklist step 7): measurements, alerts page,
assistant answer and control page with a CLIENT and an ADMIN account.
