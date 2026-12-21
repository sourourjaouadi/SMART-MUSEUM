# AWS and production baseline (Member C, C0)

Read-only observation of the production account and server. Nothing was changed to collect it, except
the SSH allow-list entry of the observer's own laptop (section 4). No secret value appears here: secret
variables are listed as `<set>` or `<empty>` only.

| Item | Value |
|---|---|
| Observed | 2026-12-20, 23:11–23:15 UTC |
| Observer | Member C (AWS owner), from the AWS CLI profile and SSH on the server |
| Repository `main` | `62f3b3d` (PR #36), CI run 50645717223 green |
| **Deployed release** | **`6df6054`** (CI run 47959328931), deployed 2026-12-08 01:07 UTC through the GitHub CD workflow, report status `PASS` |
| Delta | `main` is 9 merged PRs ahead of production (#28 to #36): climate agent with Human-in-the-Loop, LLMOps, IoT scenarios, evidence. See [`release-acceptance.md`](release-acceptance.md). |

**Update 2026-12-21:** `5e49458` was deployed at 10:28 UTC, which closes the delta above and finding 1
of section 6 (`release-acceptance.md`, section 3). The rest of this file is the 2026-12-20 observation.

Earlier acceptance reports (`DOCS/deployment/PRODUCTION_ACCEPTANCE_2026-11-30.md`, the Ubuntu 26.04
migration of 2026-12-08) are historical. This file is the current observation.

## 1. AWS resources (eu-north-1)

| Resource | Current state |
|---|---|
| Production instance | `i-08bfb406b871e0ba7` (`smart-museum`), running, c7i-flex.large (2 vCPU, 3.7 GiB), eu-north-1a, IMDSv2 required, AMI Canonical Ubuntu 26.04 |
| Public address | Elastic IP 13.50.54.130 (associated with the production instance) |
| Disks | Root 20 GiB gp3 encrypted (`vol-0ce35e93be916ef3a`); data 20 GiB gp3 encrypted, kept on termination (`vol-04e35d35f945fccf2`, mounted on `/srv/smart-museum`) |
| Rollback instance | `i-08082256c8d1f3948` (`smart-museum-ubuntu2404-rollback`), **stopped** since 2026-12-08, 2 encrypted volumes. Planned removal after the validation week is now due (see section 6). |
| Security group | `sg-017856c5ebc471943`: 80 and 443 from anywhere; 22 from 3 addresses (/32) only |
| CloudWatch alarms | `smart-museum-auto-recover` (system check → recover) and `smart-museum-auto-reboot` (instance check → reboot), both `OK`, both on the production instance |
| Budget | `smart-museum-monthly`, 20 USD, actual spend reported 0.0 |
| EBS snapshots | None |

## 2. DNS and certificate

| Name | Resolves to | Served by |
|---|---|---|
| `www.smartmuseum-iot.me` | 13.50.54.130 | WildFly, Client PWA |
| `admin.smartmuseum-iot.me` | 13.50.54.130 | WildFly, Admin PWA |
| `api.smartmuseum-iot.me` | 13.50.54.130 | WildFly, public API `/api` only |
| `client.smartmuseum-iot.me` | 13.50.54.130 | WildFly, 301 to `www` |
| `smartmuseum-iot.me` (apex) | GitHub Pages | not this server |
| CAA (apex) | `0 issue "letsencrypt.org"` | |

Certificate: Let's Encrypt (issuer `YE1`), subject `www.smartmuseum-iot.me`, SAN `admin`, `api`,
`client`, `www`, valid until 2027-03-07 23:14 UTC (77 days at observation). `certbot.timer` active, next
run 2026-12-21 00:50 UTC. TLS details and the fresh SSL Labs grade: [`tls-ssl-labs.md`](tls-ssl-labs.md).

## 3. Server and runtime

| Item | Value |
|---|---|
| OS | Ubuntu 26.04.1 LTS, kernel 7.0.0-1021-aws, up 12 days |
| Java | OpenJDK 21.0.13.1 |
| Application server | WildFly 42.0.0.Final, also the HTTPS edge (no reverse proxy; Nginx not installed) |
| Database | MongoDB 7 in Docker 29.1.3 (`smart-museum-prod-mongo`, healthy), loopback only, data on the encrypted data volume |
| Services | `smart-museum-wildfly`, `docker`, `ufw`, `certbot.timer`, `smart-museum-health.timer` (5 min), `smart-museum-backup.timer` (daily ~02:30 UTC): all active and enabled |
| Health (2026-12-20 23:10 UTC) | `HEALTHY`: API UP, MongoDB UP, public HTTPS 200, disks 62 % and 97 % free, certificate 77 days, newest backup 20 h old |
| Backups | Daily compressed dumps in `/srv/smart-museum/backups` (root 600), 14 days kept; latest `smart_museum_prod-20261220-023955` |
| Memory / disk | 3.7 GiB RAM, 2 GiB swap unused; root 38 % used, data 3 % used |
| Pending updates | 15 packages from `resolute-updates` (apt, gnupg, ldap, tmux); **reboot required** to load already installed security updates of `libc6` and `dbus` (see section 6) |

### Listening sockets

| Socket | Process | Exposure |
|---|---|---|
| 0.0.0.0:80, 0.0.0.0:443 | WildFly | public |
| 0.0.0.0:22, [::]:22 | sshd | public port, restricted by the security group |
| 127.0.0.1:8180 | WildFly local health listener | loopback |
| 127.0.0.1:8443 | WildFly internal HTTPS (CORE, IAM) | loopback |
| 127.0.0.1:9990 | WildFly management | loopback |
| 127.0.0.1:27017 | MongoDB (docker-proxy) | loopback |

Checked from outside: 8180, 8443, 9990, 27017, 1883, 8883 and 1880 closed; `/core/health` and
`/iam/health` on the API host return 404; the bare IP returns 404 on 80 and 443.

### MQTT, gateway, Node-RED

None of them runs on the production server: no broker on 1883/8883, no Node-RED on 1880, and
`ENABLE_MQTT=0` keeps 8883 closed. The IoT chain runs on a demo host and reaches production only
through `POST /api/ingest/measurements` with the ingest token. **Open question for Member A:** which
host runs the broker and Node-RED for the demo, and whether its readings go to production or to a
local stack.

## 4. Access control

| Control | State |
|---|---|
| SSH | Keys only (`passwordauthentication no`, `kbdinteractiveauthentication no`, root `prohibit-password`) |
| SSH sources (security group) | 3 /32 addresses: Member C's current laptop (added 2026-12-21, the two older laptop addresses removed), `154.108.138.92` and `196.203.181.122` (no description, see section 6) |
| Host firewall (ufw) | allows OpenSSH, 80, 443 only |
| GitHub CD | OIDC role `smart-museum-github-deploy-sg`, temporary SSH rule per run, `production` environment with required reviewers, host key pinned |

## 5. Production settings (names and modes only)

| Setting | Value |
|---|---|
| `SMART_MUSEUM_ENV` | `prod` |
| `CORS_ALLOWED_ORIGINS` | `https://www.smartmuseum-iot.me,https://client.smartmuseum-iot.me,https://admin.smartmuseum-iot.me` |
| `AI_MODE` | **`mock`** (no live provider) |
| `AI_API_KEY`, `AI_MODEL`, `AI_BASE_URL`, `AI_EMBEDDING_MODEL` | `<empty>` |
| `MCP_SERVER_URL` | `https://api.smartmuseum-iot.me/api/mcp` |
| `CONTROL_ENABLED`, `CONTROL_SIMULATED_ONLY`, `CONTROL_SERVICE_TOKEN` | absent: code defaults apply (control **off**, simulated only). Climate control is not in the deployed release anyway. |
| `BOOTSTRAP_ADMIN_NAME`, `BOOTSTRAP_ADMIN_EMAIL`, `BOOTSTRAP_ADMIN_PASSWORD` | still present (`<set>`), see section 6 |
| File permissions | `/etc/smart-museum` 750 root; `prod.env`, `mongo.env` 600 root; key stores 600 `smartmuseum`; `server.env` 644 (public names only) |

## 6. Deltas, risks and unknowns

| # | Finding | Severity | Proposed action | Owner |
|---|---|---|---|---|
| 1 | Production runs `6df6054`; `main` is `62f3b3d`. The demo features (climate HITL, LLMOps) are not deployed. | High for the demo | Deploy CI run 50645717223 after a backup; checklist in `release-acceptance.md` | C (approval: team) |
| 2 | Assistant in `mock` mode; no live provider configured | High for the rubric ("real LLM") | Set the Gemini key on the server (`ai-provider-config.md`), restart, run the live checks | C with B's key |
| 3 | Security updates for `libc6` and `dbus` installed but not active until a reboot | Medium | Back up, apply the 15 updates, reboot in a quiet window, check health (about 2 minutes of downtime) | C |
| 4 | `BOOTSTRAP_ADMIN_*` (including a password) still in `prod.env` although the admin account exists | Medium | Confirm the admin can sign in, then remove the three lines (takes effect at the next restart) | C |
| 5 | Two SSH sources without description (`154.108.138.92`, `196.203.181.122`) | Low | Identify them (Sourour's earlier addresses?) and remove the unused ones | C with A |
| 6 | Stopped rollback instance and its 2 volumes, past the planned validation week | Low (cost about 3 USD/month) | Snapshot the data volume, then terminate; needs team agreement | C |
| 7 | No EBS snapshot; backups are database dumps on the same data volume | Medium | Copy backups off the server (S3 or a scheduled EBS snapshot), or accept and document the limit | C |
| 8 | Where the demo IoT chain runs is not recorded | Medium for the demo | Member A states the demo host in `iot-e2e-evidence.md` | A |
