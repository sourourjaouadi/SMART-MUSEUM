# Production acceptance — 30 November 2026

Evidence for milestones M4 to M9 on the production server, recorded from commands actually run on
30 November 2026 (UTC). It continues the handoff of the same day. No secret value appears here: secret
files were inspected by key name and permission only.

## 1. Infrastructure (M4)

Read with the AWS CLI (IAM user `yasmine`, account 414795477811, region eu-north-1).

| Item | Result |
|---|---|
| Instance | `i-08082256c8d1f3948`, c7i-flex.large, running, eu-north-1a, tags `Name=smart-museum`, `Project=smart-museum` |
| Elastic IP | 13.50.54.130 (`eipalloc-0e3d83418b80da541`), associated with the instance; the only EIP in the region |
| Volumes | root `vol-052456091091d7577` 20 GiB gp3 **encrypted**; data `vol-03080682dc53bcc91` 20 GiB gp3 **encrypted**, DeleteOnTermination=false |
| Metadata | IMDSv2 required (`HttpTokens=required`; a request without token gets 401) |
| Termination protection | **Enabled on 30 Nov** (was disabled) |
| Security group `sg-017856c5ebc471943` | 80 and 443 from anywhere; 22 from 196.203.181.122/32, 154.108.138.92/32 (temporary, to remove), 102.152.211.231/32 |
| Other resources | One instance, two volumes, one EIP in eu-north-1; no snapshots |
| Budget | `smart-museum-monthly`, 20 USD alert |

## 2. Server and hardening (M5)

| Item | Result |
|---|---|
| OS | Ubuntu 24.04.5 LTS x86_64, 2 vCPU, 3.7 GiB RAM, 2 GiB swap |
| Data disk | `/dev/nvme1n1` ext4 on `/srv/smart-museum` (fstab by UUID, `nofail`); MongoDB data in `/srv/smart-museum/mongo` |
| WildFly | 42.0.0.Final, Java 21.0.13, systemd `smart-museum-wildfly`, user `smartmuseum`, heap 1 GiB, 0 errors in server.log |
| MongoDB | mongo:7 (7.0.48) `smart-museum-prod-mongo`, healthy, 127.0.0.1:27017 only, authentication required, 1.5 GiB limit, restart unless-stopped |
| Listening publicly | 22, 80, 443 only (8180, 8443, 9990, 27017 on loopback). Checked from the internet: 27017, 8080, 8180, 8443, 8883, 9990 closed |
| Firewall | ufw active: deny incoming except 22, 80, 443 |
| SSH | password login off; **root login disabled on 30 Nov** (`/etc/ssh/sshd_config.d/10-smart-museum.conf`) |
| Updates | rsync and rsyslog security updates applied on 30 Nov; 0 pending, no reboot required |
| Secrets | `/etc/smart-museum/prod.env` and `mongo.env` root 600; `tls/` smartmuseum 700 |

Runtime acceptance (`deployment/production/runtime-acceptance.sh`, with the corrected MongoDB check of
this branch): **42 passed, 0 failed** (report `/var/log/smart-museum/runtime-acceptance-20261130T200641Z.json`).

## 3. DNS and HTTPS (M7)

| Item | Result |
|---|---|
| DNS (Namecheap BasicDNS) | A `api`, `client`, `admin` → 13.50.54.130, checked on Namecheap, Cloudflare, Google and Quad9 resolvers; apex and `www` unchanged (GitHub Pages) |
| Certificate | Let's Encrypt (YE2), one certificate for the three names, expires 2027-02-28 |
| Issuance | `enable-https.sh`: staging dry run passed, then production issuance |
| Renewal | `certbot renew --dry-run`: all simulated renewals succeeded; `certbot.timer` enabled |
| TLS | 1.2 and 1.3 accepted, 1.1 refused, on all three names |
| HTTP | 301 to HTTPS on all three names; requests by IP are dropped |
| Headers | HSTS, X-Content-Type-Options, CSP (connect-src limited to the API) |
| Isolation | `/core/health` and `/iam/health` on the public API: 404 |
| CORS | preflight from the Client origin 200, from another origin 403 |
| Nginx backup | previous configuration saved in `/root/nginx-before-https-20261130-195332.tar.gz` |

## 4. Application and IoT (M8)

| Test | Result |
|---|---|
| `https://api.smartmuseum-iot.me/api/health` | `{"status":"UP","mongo":"UP"}` |
| Ingestion without token, devices without login | 401, 401 |
| ADMIN sign-in (bootstrap account, on the server) | OK, role ADMIN |
| Client and Admin over HTTPS in Edge | 10/10: sign-in page, installable PWA, no console/CSP/CORS error, no horizontal scroll at 375 px |
| Demo data | zones `salle-01` (Textile gallery) and `salle-02` (Manuscript room), sample WGS84 coordinates; CLIENT `demo.client@smartmuseum-iot.me` limited to `salle-02` |
| IoT chain | simulated gateway `sim-bme280-02` → Mosquitto → Node-RED → `https://api.smartmuseum-iot.me` with the production service token |
| Discovery | the device appeared as `pending`; its readings were refused with 403 until an ADMIN approved it |
| After approval | readings stored every 10 s, `source=simulated` |
| Client with the demo CLIENT | 8/8: sign-in, only `salle-02`, ADMIN zone name, 3 live cards labelled Simulated, values update without reload, history, no console error |

All production measurements so far come from the **simulated** gateway and are labelled `simulated`.
No real BME280 has sent data to production yet.

## 5. Release, deployment and rollback on the server (M6)

Built on the server from commit `7f05d5c` of branch `fix/production-readiness` with
`deployment/build-linux.sh` (Java 21, Maven 3.9.9, Node 20.20.2): middleware 93 tests, Client 14 and
Admin 45 component tests, all passing; `verify-release.sh`: commit 7f05d5c, `source_dirty=false`,
tests not skipped, API `https://api.smartmuseum-iot.me/api`. The application code is identical to the
previously deployed commit 34b9395 (only deployment scripts and tests changed).

| Step (`deployment/deploy-linux.sh`) | Time | API WAR running | Result |
|---|---|---|---|
| Before | | `3415f2452b37` (release 34b9395) | database backup taken first |
| Deploy `7f05d5c` (`--allow-local --expected-commit`) | 38 s | `66ce7bc0a22c` | 5/5 deployed, health checks passed |
| `--rollback` | 35 s | `3415f2452b37` | health checks passed |
| Deploy `7f05d5c` again | 35 s | `66ce7bc0a22c` | health checks passed; 0 errors in server.log |

The simulated gateway kept publishing during the three switches: 100 readings (300 values) sent
after the approval, **300 stored, 0 duplicates**. Node-RED retried during the short API downtime.

Found during this test and fixed on the branch (commit "version en cours enregistree apres un retour
arriere"): `--rollback` did not update `releases/current` and `current.sha256`, so the acceptance
check `release-recorded` would fail after a rollback. The server runs `7f05d5c`, before this fix;
the next deployment brings it.

### GitHub CD (`deploy.yml`)

| Run | CI release | Result |
|---|---|---|
| 46529838080 (22:43 UTC) | 46520161149, commit `e1dd4c4` | PASS: verified, approved in `production`, deployed, health checks passed |
| rollback (22:49 UTC) | 46517269469, commit `83fe0db` (previous release) | PASS: redeployed, running WARs equal the recorded release |

How it reaches the server: the job signs in to AWS with GitHub OIDC (role
`smart-museum-github-deploy-sg`, trusted only for this repository's `production` environment),
reads the deploy key from Parameter Store, opens port 22 for the runner's `/32` only, deploys with
`m6-deploy.sh`, and a final `if: always()` step removes the rule. After both runs the security
group allowed SSH only from the administrator addresses; acceptance 42/42; live data still flowing.

Fixed while setting it up: `m6-deploy.sh` called its helpers at a wrong path; the release upload
wrote as `ubuntu` into a root-only folder; the trust condition needed GitHub's subject with IDs
(`repo:sourourjaouadi@202415765/SMART-MUSEUM@1432315297:environment:production`).

### Reboot test

`systemctl reboot` at 20:58 UTC. API answering 31 s after boot; WildFly, Nginx, Docker,
`certbot.timer` and `smart-museum-backup.timer` active; data volume mounted on `/srv/smart-museum`;
MongoDB healthy; 5 WARs deployed; runtime acceptance **42 passed, 0 failed**; public HTTPS 200.
The gateway kept publishing: 156 readings (468 values) sent after the approval, **468 stored,
0 duplicates** (readings sent while the server was down were retried by Node-RED).

### Accounts

A second production ADMIN was created for the incoming operator through IAM's bootstrap mechanism
(one WildFly restart with a temporary root-only environment file, removed afterwards). Passwords are
kept outside Git and outside this report.

## 6. Backup and restore (M9)

| Item | Result |
|---|---|
| Manual backup | `backup-db.sh` → `/srv/smart-museum/backups/` (root 700) |
| Restore test | archive restored into a throwaway mongo:7 container without network: collections and counts identical, container removed, production untouched |
| Daily backup | `install-backup-timer.sh`: `smart-museum-backup.timer` daily at 02:30 UTC, keeps 14 days; first run by the service succeeded |

## 7. Repository changes (branch `fix/production-readiness`)

| Commit | Change |
|---|---|
| CI: test du port DNS local corrige pour ShellCheck | The scoped-loopback test passed `%lo` as a printf format, so it tested `127.0.0.530:53`; this made the main CI fail |
| Deploiement: verification MongoDB adaptee au filtrage de listDatabases | MongoDB 7 filters `listDatabases` instead of refusing it: check that only the application database is visible and that the full list is refused |
| Deploiement: retour arriere vers la vraie version precedente apres un echec | After a failed release that was restored, `--rollback` returned the running release; `previous` now moves only after a successful release. New test `test-deploy-wars-rollback.sh` fails on the old script and passes on the new one |
| Deploiement: sauvegarde quotidienne de la base avec conservation de 14 jours | `backup-daily.sh`, systemd service and timer, installer, test |
| Deploiement: version en cours enregistree apres un retour arriere | `--rollback` updates `releases/current` and `current.sha256`; test added |

CI deployment checks run locally in an Ubuntu 24.04 container on this branch: ShellCheck 0.9.0 clean,
all suites passing (verify-release 43, backup 15, daily backup 8, data volume 25, M4 31, M5 16,
M5 readiness 10, M6 11, rollback 7), secret scan and workflow checks OK.

## 8. Milestone status

| Milestone | Status on 30 Nov | Evidence / remaining |
|---|---|---|
| M4 Provisioning | Verified | section 1; remove the temporary SSH rule |
| M5 Bootstrap and hardening | Verified on the server | section 2, acceptance 42/42, reboot test passed |
| M6 CI/CD and release | **Verified**: GitHub deployment and rollback | section 5 |
| M7 DNS and HTTPS | Verified | section 3 |
| M8 Application and IoT | Verified with the simulated gateway | section 4; real BME280 pending (P1) |
| M9 Acceptance and demo | Mostly verified | backup/restore and reboot done; real-device test and demo rehearsal remain |

## 9. Remaining

- The GitHub secret `SSH_DEPLOY_KEY` does not hold a valid key (the workflow falls back to
  Parameter Store): delete or correct it.
- Real BME280 on the Raspberry Pi sending to production (P1), and a production MQTT broker if the
  gateway must connect over the internet (8883 is closed by design today).
- GitHub `production` environment (reviewers, SSH key, pinned host key) for the protected `deploy.yml`.
- Remove the temporary SSH rule 154.108.138.92/32; remove the `BOOTSTRAP_ADMIN_*` lines from
  `prod.env` once the team has its own ADMIN; change the AWS root password shared during the handoff.
- The client history test reported as unstable could not be reproduced (6 normal and 5 slow-CPU runs
  on Node 20.20.2, all passing). Vitest 5 officially needs Node 22.12+; the server builds with Node 20.
