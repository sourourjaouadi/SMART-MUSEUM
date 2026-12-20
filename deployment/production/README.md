# Production server

One Ubuntu 26.04 VM (24.04 also supported): WildFly (five WARs, and the public HTTPS edge itself: no reverse proxy) and
MongoDB. Only 22, 80 and 443 are public (plus 8883 if `ENABLE_MQTT=1`); WildFly owns 80 and 443.
The health listener (8180), CORE/IAM (8443), management (9990) and MongoDB (27017) listen on
loopback. Mosquitto and Node-RED: see [`mosquitto/README.md`](../../mosquitto/README.md).

## Public edge: WildFly serves 80/443 (no Nginx)

| Function | How WildFly does it (`wildfly-production.cli.template`) |
|---|---|
| HTTPS 443, HTTP 80 | `default-server` listeners on interface `external` (all IPv4 addresses); everything else on loopback. The service runs as `smartmuseum` with only `CAP_NET_BIND_SERVICE`. |
| Certificate | Let's Encrypt (`certbot --webroot`, ACME files served by WildFly from `/var/www/letsencrypt`), converted by `install-public-cert.sh` (certbot deploy hook) to `/etc/smart-museum/tls/public.p12` and reloaded **without restart**. TLS 1.2/1.3. Until the first issuance: a temporary self-signed certificate. |
| HTTP → HTTPS | Redirect filter on the three hosts (except `/.well-known/acme-challenge/`) |
| Security headers | HSTS (HTTPS only), `X-Content-Type-Options`, and on Client/Admin `Referrer-Policy` and the CSP limited to the API host |
| Routing | Undertow virtual hosts: Client, Admin, API (`/api` only); CORE/IAM only on `internal-server` 127.0.0.1:8443 |
| Unknown names / IP | 404; WildFly welcome page and EJB `http-invoker` removed |
| Login protection | `request-limit` on `/api/auth/login`: at most 5 concurrent requests, 20 queued (global, not per IP address), plus BCrypt cost 12 |
| Forwarded headers | `X-Forwarded-*` ignored on the public listeners; trusted only on the loopback 8180 listener used by the health checks |

**Migrating a running server that still has Nginx** (one time, about 1–2 minutes of downtime),
from an up-to-date checkout of `main`:

```bash
sudo bash deployment/production/migrate-nginx-to-wildfly.sh --check   # read-only preflight
sudo bash deployment/production/migrate-nginx-to-wildfly.sh           # back up, migrate, verify
sudo bash deployment/production/runtime-acceptance.sh                 # includes the edge-* checks
```

It backs up `standalone.xml`, the systemd unit, `/etc/nginx` and the certbot renewal file to
`/root/smart-museum-edge-backup-<time>/`, converts the existing Let's Encrypt certificate, applies
the configuration, stops and disables Nginx (kept installed), starts WildFly on 80/443, verifies
certificate, redirect, headers, `/core` hidden and unknown hosts, and moves certificate renewal to
WildFly. Any failure restores Nginx automatically. Manual return to Nginx:
`sudo bash deployment/production/migrate-nginx-to-wildfly.sh --rollback`.

## Status

**Live since 2026-11-30** on AWS, on Ubuntu 26.04 since 2026-12-08 (instance `i-08bfb406b871e0ba7`,
eu-north-1, Elastic IP 13.50.54.130): https://www.smartmuseum-iot.me (the old
https://client.smartmuseum-iot.me redirects there), https://admin.smartmuseum-iot.me and
https://api.smartmuseum-iot.me/api. Migration and rollback plan:
[`UBUNTU_26_04_MIGRATION.md`](../../DOCS/deployment/UBUNTU_26_04_MIGRATION.md); domains, CAA and HSTS:
[`DOMAINES_TLS_CAA_HSTS.md`](../../DOCS/deployment/DOMAINES_TLS_CAA_HSTS.md). Verified on the real server: HTTPS issuance and renewal,
runtime acceptance 42/42, deployment, rollback and redeployment, a reboot, daily backups and a
restore test. Evidence: [`DOCS/deployment/PRODUCTION_ACCEPTANCE_2026-11-30.md`](../../DOCS/deployment/PRODUCTION_ACCEPTANCE_2026-11-30.md).

GitHub CD (`deploy.yml`) verified the same night: deployment of CI run 46520161149 (run
46529838080, PASS), then rollback by redeploying the previous CI release 46517269469 (PASS), each
approved in the `production` environment; acceptance 42/42 after both.

**Not run yet:** the MQTT broker on the server (the broker and Node-RED currently run next to the
gateway and post to the public API).

## 0. Provision the VM on AWS (M4)

`deployment/aws/m4-provision.sh` (AWS CLI v2) creates the single VM of the M1 architecture in
`eu-north-1`: Ubuntu 26.04 `c7i-flex.large` (2 vCPU, 4 GiB; allowed on an AWS Free plan account,
unlike `t3.medium`), encrypted gp3 root (20 GiB) and **data** (20 GiB, kept on termination) volumes,
a security group (22 from your IP only, 80, 443; 8883 only with `ENABLE_MQTT=1`), an imported key
pair, an Elastic IP and, first of all, a monthly AWS Budget with e-mail alerts.

```bash
mkdir -p ~/.smart-museum && cp deployment/aws/m4.env.example ~/.smart-museum/m4.env   # outside the repo
bash deployment/aws/m4-provision.sh plan                  # no AWS call: resources and monthly cost
bash deployment/aws/m4-provision.sh preflight             # read-only: account, eligibility, AMI, AZ
bash deployment/aws/m4-provision.sh apply --confirm-cost  # creates what is missing; typed confirmation
bash deployment/aws/m4-provision.sh verify                # M4 acceptance, incl. SSH (SSH_PRIVATE_KEY_FILE)
bash deployment/aws/m4-provision.sh stop                  # when not working: saves the instance hours
```

Credits are spent at on-demand rates: about 74 USD/month if the instance runs all the time, about
8 USD/month when stopped (EBS and the public IPv4 are billed while stopped). Stop it when idle.

## M5 — Bootstrap and hardening

M5 starts only after M4 has provisioned the Ubuntu 26.04 server. From the repository checkout:

```bash
sudo bash deployment/production/m5-bootstrap.sh preflight
sudo cp deployment/production/server.env.example /etc/smart-museum/server.env
sudo nano /etc/smart-museum/server.env
sudo bash deployment/production/m5-bootstrap.sh apply
sudo bash deployment/production/m5-readiness.sh
```

`preflight` is fail-fast and read-only; it checks Ubuntu 26.04 or 24.04, x86_64 and required commands.
`apply` runs the idempotent `setup-server.sh`, installs packages, creates the `smartmuseum` user,
installs WildFly 42, configures the loopback listeners, enables UFW, creates swap and starts MongoDB
before WildFly. Existing `prod.env`, `mongo.env` and deployed WildFly installations are preserved.
The first setup asks for the bootstrap ADMIN account and generates secrets under
`/etc/smart-museum` only; rerunning does not rotate or overwrite existing secrets.

Prepare MongoDB storage before bootstrap:

```bash
sudo bash deployment/production/prepare-data-volume.sh --volume-id vol-...
sudo bash deployment/production/prepare-data-volume.sh --volume-id vol-... --format
```

The read-only readiness command reports `PASS`, `FAIL`, `WARN` or `BLOCKED` for OS/architecture,
packages, Docker/Compose, MongoDB, WildFly (public edge on 443, no reverse proxy), TLS key store, UFW, swap, memory, disk and public listeners.
It does not restart services, create files or repair configuration. Exit status is non-zero if a
`FAIL` or `BLOCKED` remains. A `WARN` does not change the exit status.

M5 server verification is:

```bash
sudo bash deployment/production/runtime-acceptance.sh
sudo bash deployment/production/m5-readiness.sh
```

M5 is server-verifiable only after M4; this workspace cannot verify live OS packages, disk mounts,
Docker health, WildFly or UFW.

## M6 — Manual CI/CD deployment

The normal CI build does not deploy. The protected manual `Smart Museum Production CD`
workflow accepts a successful `ci.yml` push run on `main`, downloads and re-verifies
`smart-museum-ci-<run id>`, and deploys it only after both explicit confirmation and GitHub
production environment approval.

**SSH from GitHub.** Port 22 stays restricted to administrator addresses. GitHub-hosted runners
change address, so the deploy job signs in to AWS with **GitHub OIDC** (no AWS key stored in
GitHub), opens port 22 for its own `/32` only, deploys, and a final `if: always()` step removes
the rule even after a failure. The AWS role `smart-museum-github-deploy-sg` may only add or remove
rules on `sg-017856c5ebc471943`, and only for this repository's `production` environment.

One-time setup:

1. **Server checkout** (done 30 Nov): `/srv/smart-museum/SMART-MUSEUM`, a clone of this repository.
   The workflow checks out the deployed commit there before running `m6-deploy.sh`.
2. **Deploy key** (done 30 Nov): a key used only by GitHub (`github-actions-deploy`) is in
   `/home/ubuntu/.ssh/authorized_keys`. Its private half goes only into the secret below.
3. **AWS role for GitHub** (once, by an AWS administrator):

   ```bash
   aws iam create-open-id-connect-provider --url https://token.actions.githubusercontent.com --client-id-list sts.amazonaws.com
   aws iam create-role --role-name smart-museum-github-deploy-sg --assume-role-policy-document file://trust.json
   aws iam put-role-policy --role-name smart-museum-github-deploy-sg --policy-name temporary-ssh-rule-only --policy-document file://policy.json
   ```

   `trust.json` allows `sts:AssumeRoleWithWebIdentity` from `token.actions.githubusercontent.com`
   with `aud = sts.amazonaws.com` and, exactly, the subject GitHub presents for this repository,
   which includes the owner and repository IDs:
   `repo:sourourjaouadi@202415765/SMART-MUSEUM@1432315297:environment:production`
   (the workflow prints it as the notice "OIDC subject"). `policy.json` allows
   `ec2:AuthorizeSecurityGroupIngress` and `ec2:RevokeSecurityGroupIngress` on
   `arn:aws:ec2:eu-north-1:414795477811:security-group/sg-017856c5ebc471943`,
   `ec2:DescribeSecurityGroups`, and `ssm:GetParameter` on the two parameters below.
   The deploy key can be kept in AWS Systems Manager Parameter Store instead of a GitHub secret
   (the workflow uses the secret when it is a valid key, otherwise the parameter):

   ```bash
   aws ssm put-parameter --name /smart-museum/deploy/ssh-private-key --type SecureString --value file://smart-museum-deploy --overwrite
   aws ssm put-parameter --name /smart-museum/deploy/ssh-known-hosts --type String --value file://known_hosts --overwrite
   ```
4. **GitHub environment `production`** (Settings → Environments → New environment): required
   reviewers, deployment branch `main` only, and:

| Name | Kind | Value |
|---|---|---|
| `SSH_DEPLOY_KEY` | secret | private half of the deploy key |
| `WILDFLY_SSH_HOST` | secret | `13.50.54.130` |
| `WILDFLY_SSH_KNOWN_HOSTS` | secret | the pinned host key line, fingerprint `SHA256:z4BxoQUvIt7d0451Iz7Wbk+lyWr5eJnejmCZYK50mNM` |
| `WILDFLY_SSH_USER` | variable | `ubuntu` |
| `AWS_DEPLOY_ROLE_ARN` | variable | `arn:aws:iam::414795477811:role/smart-museum-github-deploy-sg` |
| `SECURITY_GROUP_ID` | variable | `sg-017856c5ebc471943` |

Dispatch the workflow with the CI run ID, the exact confirmation `DEPLOY`, and the server
repository directory (default `/srv/smart-museum/SMART-MUSEUM`). The server command is:

```bash
sudo bash deployment/production/m6-deploy.sh \
  --release-dir /srv/smart-museum/incoming/<run-id> \
  --expected-commit <40-character-sha> \
  --ci-run-id <run-id> \
  --repository sourourjaouadi/SMART-MUSEUM
```

## 1. Server and names

- VM with a public IP, Ubuntu 26.04 (or 24.04) x86_64, 2 vCPU and 4 GB of RAM minimum, SSH key sign-in.
  Memory budget: WildFly about 1.6 GB (heap 1 GB + Metaspace 384 MB + threads), MongoDB 1.5 GB
  container limit (WiredTiger cache 1 GB), OS and Docker about 0.7 GB.
- Two disks: the root disk (16 GB or more) and a **separate data volume for MongoDB** (20 GB or
  more), prepared and mounted on `/srv/smart-museum` before `setup-server.sh`:

  ```bash
  sudo bash deployment/production/prepare-data-volume.sh --volume-id vol-...           # inspect only
  sudo bash deployment/production/prepare-data-volume.sh --volume-id vol-... --format  # empty disk only
  ```

  It formats only an empty, unmounted, unpartitioned non-root disk after you type its path, adds
  it to `/etc/fstab` by UUID (`nofail`) and mounts it; a rerun never reformats. `setup-server.sh`
  refuses to put MongoDB data on the root disk and creates a 2 GB swap file (`SWAP_SIZE`). Back up
  the data volume with snapshots in addition to `backup-db.sh`.
- Open 22 (your IP only), 80 and 443 in the **cloud provider** firewall too; 8883 only if
  Mosquitto runs on the server.
- Three names pointing to that IP. A bought domain is not required:
  - **DuckDNS** (free): create three names, for example `<team>-client`, `<team>-admin` and
    `<team>-api` under `duckdns.org`. It is on the Public Suffix List, so the Let's Encrypt
    limit is not shared with other users.
  - **sslip.io** (no account): `client.<ip-with-dashes>.sslip.io` and so on. Use it as a
    fallback only: its Let's Encrypt limit is shared.

## 2. Install

```bash
git clone https://github.com/sourourjaouadi/SMART-MUSEUM.git && cd SMART-MUSEUM
sudo mkdir -p /etc/smart-museum
sudo cp deployment/production/server.env.example /etc/smart-museum/server.env
sudo nano /etc/smart-museum/server.env          # names, email, MONGO_DATA_DIR, ENABLE_MQTT
sudo deployment/production/setup-server.sh      # asks for the first ADMIN account
```

Secrets are generated on the server in `/etc/smart-museum/prod.env` (root only) and are never
printed. Do not copy them to Git, chat or Vite variables.

## 3. Build and deploy

Versions: Ubuntu 26.04 (24.04 supported), Java 21 (`openjdk-21-jre-headless` on the server, a JDK 21 to build),
WildFly 42.0.0.Final (checked by SHA-1 in `setup-server.sh`), MongoDB 7.

**Deployable releases come from CI.** GitHub Actions (`ci.yml`) runs `deployment/build-linux.sh`
on a clean checkout (all tests, PWAs in API mode, five verified WARs) and publishes the artifact
`smart-museum-ci-<run id>`: five WARs, `SHA256SUMS` and `release-manifest.json` (version 2: commit,
`source_dirty`, `build_origin=ci` with the run id, workflow, event and ref). Only a **push run on
`main`** is deployable; check it with the manual `deploy.yml` workflow (input `ci_run_id`), then
copy the artifact to the server and run:

```bash
sudo bash deployment/deploy-linux.sh ~/release --expected-commit <sha>  # verifies, then deploy-wars.sh
sudo bash deployment/production/runtime-acceptance.sh                   # M5 acceptance (read-only)
sudo bash deployment/health-linux.sh                                    # health checks only
sudo DRY_RUN=1 deployment/production/enable-https.sh                    # Let's Encrypt staging check
sudo deployment/production/enable-https.sh
```

`deploy-linux.sh` refuses (before touching WildFly) a package with a missing, extra, stale or
tampered WAR, a missing manifest, uncommitted sources, skipped tests or a non-CI origin.
`--allow-local` accepts a `build-linux.sh` package made outside CI, still only from committed
sources with tests. `deploy-wars.sh` deploys CORE, IAM, API, Client, Admin, checks their health,
and restores the previous release if anything fails. Undo a release with `deploy-linux.sh --rollback`.

Local build (Linux, Git Bash or WSL; Java 21, Maven 3.9+, Node.js 20.19+/22.12+, git, Python 3.8+):

```bash
PUBLIC_API_URL=https://<API_HOST>/api bash deployment/build-linux.sh   # default https://api.smartmuseum-iot.me/api
bash deployment/m3-validate.sh                                         # build + all checks, evidence in build/m3-evidence/
```

A local build from a working tree with changes is marked `source_dirty=true` and can never be
deployed. `.\deployment\build-all.ps1` (Windows) is for DEV only: its WARs have no provenance
manifest and `deploy-linux.sh` refuses them.

After the first ADMIN sign-in, remove the three `BOOTSTRAP_ADMIN_*` lines from
`/etc/smart-museum/prod.env` and run `sudo systemctl restart smart-museum-wildfly`.

## 4. Check

```bash
curl -fsS https://<API_HOST>/api/health            # "UP" for status and mongo
curl -s -o /dev/null -w '%{http_code}\n' https://<API_HOST>/core/health   # must be 404
sudo ss -ltn                                       # only 22, 80, 443 (+8883) off loopback
sudo bash deployment/production/runtime-acceptance.sh   # every check PASS; JSON in /var/log/smart-museum/
sudo journalctl -u smart-museum-wildfly -n 50
```

Then follow [`DOCS/P3_DEMO_SCRIPT.md`](../../DOCS/P3_DEMO_SCRIPT.md) with the public URLs. It is
added by branch `feature/p3-demo-workflow`.

## Operations

- Backup: `sudo deployment/production/backup-db.sh /root/museum-$(date +%F).gz`. Keep it private.
- Daily backup: `sudo bash deployment/production/install-backup-timer.sh` once. Every day at 02:30 UTC
  it writes `/srv/smart-museum/backups/smart_museum_prod-<time>.archive.gz` (root only) and removes
  copies older than 14 days. Check with `systemctl list-timers smart-museum-backup.timer`.
- Restore: `sudo deployment/production/backup-db.sh --restore <file>` (asks for confirmation).
- Host name change: edit `server.env` and `CORS_ALLOWED_ORIGINS` in `prod.env`, run
  `setup-server.sh`, rebuild the PWAs with the new API URL, deploy, then request a new certificate.
- The internal certificate is valid for 825 days. The API trusts only this certificate for its HTTPS
  calls to CORE and IAM (`INTERNAL_TLS_CA_CERT=/etc/smart-museum/tls/internal.crt` in `prod.env`),
  with host name verification; no JVM-wide trust store is changed.
- WildFly memory is bounded in `smart-museum-wildfly.service` (`-Xmx1024m`, Metaspace 384 MB);
  change it with `systemctl edit smart-museum-wildfly` on a smaller or larger server.
- MongoDB memory is bounded by `MONGO_WT_CACHE_GB` (WiredTiger cache, default 1) and
  `MONGO_MEM_LIMIT` (container, default 1536m) in `server.env`; on 8 GB, use `-Xmx2048m`, 2 and 3g.
- The internal certificate is read once per WildFly start: after renewing it, restart WildFly.
- Human-in-the-Loop climate control ([`DOCS/CLIMATE_AGENT_HITL.md`](../../DOCS/CLIMATE_AGENT_HITL.md)) is
  **off** in production. A new `prod.env` from `create-secrets.sh` contains `CONTROL_ENABLED=false`,
  `CONTROL_SIMULATED_ONLY=true` and a random `CONTROL_SERVICE_TOKEN`.
  - An existing `prod.env` is never rewritten. Without these lines the defaults apply: control is off and
    the bridge is inactive.
  - To enable control for a demonstration with simulated actuators only:
    1. add the three lines yourself, with a token from `openssl rand -base64 48`;
    2. put the same token in `CONTROL_SERVICE_TOKEN` of the Node-RED `.env`;
    3. restart WildFly and Node-RED.
  - Never set `CONTROL_SIMULATED_ONLY=false`. The ADMIN kill switch (`POST /api/control/zones/{zoneId}/stop`)
    stops a zone at once.
- Optional LLMOps settings (`AI_PROMPT_VERSION`, `AI_PRICE_*_PER_MTOK`, `AI_RUNS_TTL_DAYS`) also go in
  `prod.env`. See [`DOCS/LLMOPS.md`](../../DOCS/LLMOPS.md).
