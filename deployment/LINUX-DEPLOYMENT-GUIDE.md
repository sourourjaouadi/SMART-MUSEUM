# Smart Museum Linux Deployment Guide

## Overview

This guide describes the Linux deployment process for the five Smart Museum backend WAR artifacts:

- **core** — `smart-museum-core.war` (CORE service)
- **api**   — `smart-museum.war`   (public API)
- **iam**   — `smart-museum-iam.war` (IAM service)
- **client**— `smart-museum-client.war` (Client PWA reverse proxy)
- **admin** — `smart-museum-admin.war` (Admin PWA reverse proxy)

All deployment scripts are in `deployment/` and are Bash-based, requiring no
Windows-specific tools.

---

## 1. Prerequisites

| Requirement | Minimum Version | Notes |
|---|---|---|
| **Maven** | 3.9+ | `mvn` must be in `$PATH`. |
| **Java (JDK)** | 21 (Temurin/HotSpot) | `java` must be in `$PATH`. |
| **WildFly 42** | 42.x | Standalone distribution. The `bin/jboss-cli.sh` script is used for
  deployment administration. |
| **Bash** | 5.0+ | The deployment scripts use Bash features (`set -euo pipefail`,
  associative arrays, etc.). |
| **Disk space** | ~1 GB | For WAR artifacts, backups, and Maven local repository. |
| **Environment** | `SMART_MUSEUM_ENV` | Set to `dev` or `prod`. A `prod` profile requires the environment
  variables listed in `middleware/config/prod.env.example`. |

### Before first deployment

1. Build all five WARs:

   ```bash
   cd /path/to/smart-museum
   ./deployment/build-linux.sh
   ```

   This validates that all five WAR artifacts exist under their expected
   paths. The PWA WARs (`smart-museum-client.war`, `smart-museum-admin.war`)
   are expected to already be present; the script only checks them.

2. Ensure WildFly is installed and its `bin/jboss-cli.sh` is executable:

   ```bash
   chmod +x /path/to/wildfly/bin/jboss-cli.sh
   ```

3. Verify the `WILDFLY_HOME` environment variable or the default
   `./wildfly` directory exists relative to the repo root.

---

## 2. Build Commands

| Goal | Command |
|---|---|
| **Build all Java WARs** (core, iam, api) | `./deployment/build-linux.sh` |
| **Build PWA WARs** (client, admin) | See the PWA modules' own `README.md`; they require `npm` and `vite`. |
| **Re‑build after code change** | Re‑run the same `build-linux.sh` command. |
| **Clean build** | The script runs `mvn clean package`; no manual `mvn clean` needed. |

---

## 3. Environment Configuration

The deployment scripts load environment variables from one of two sources:

| Source | When used | Key variables |
|---|---|---|
| **`middleware/config/prod.env.example`** | `SMART_MUSEUM_ENV=prod` | `JNOSQL_MONGODB_HOST`, `JNOSQL_DOCUMENT_DATABASE`, `CORE_SERVICE_URL`, `IAM_SERVICE_URL`, `INGEST_SERVICE_TOKEN`, `INTER_SERVICE_TOKEN`, `JWT_SIGNING_KEY_BASE64`, `JWT_ISSUER`, `JWT_ACCESS_TOKEN_SECONDS`, `CORS_ALLOWED_ORIGINS`, `SEED_DEVICES`, `MQTT_BROKER_URI`, `TLS_KEYSTORE_PATH`, `TLS_KEYSTORE_PASSWORD` |
| **`middleware/config/dev.env.example`** | `SMART_MUSEUM_ENV=dev` (default) | `JNOSQL_MONGODB_HOST=localhost:27018`, `JNOSQL_DOCUMENT_DATABASE=museum_m2_sandbox`, and DEV‑only defaults. |

**Never commit actual secret values.** The `.env` files are git‑ignored. In
production, populate the variables via your secret‑manager or CI system; the
deployment scripts only read them from the env file or exported env vars.

To load variables for a given profile:

```bash
# Dev profile (default)
export SMART_MUSEUM_ENV=dev

# Prod profile (requires all the above vars)
export SMART_MUSEUM_ENV=prod
# Either source the env file or export each variable individually:
# source middleware/config/prod.env.example   # sets them as vars (values are placeholders)
# # or export them from your secret manager / CI system
```

---

## 3. Initial Deployment

Deploy a single WAR (or all five sequentially):

```bash
# Deploy the CORE service
./deployment/deploy-linux.sh \
    --application core \
    --mode init

# Deploy the API service
./deployment/deploy-linux.sh \
    --application api \
    --mode init

# Deploy IAM, Client, Admin similarly
./deployment/deploy-linux.sh \
    --application iam   --mode init
./deployment/deploy-linux.sh \
    --application client --mode init
./deployment/deploy-linux.sh \
    --application admin --mode init
```

**What happens:**

1. The script backs up any existing WAR in `WILDFLY_HOME/standalone/deployments/`
   (if one exists) to `WILDFLY_HOME/standalone/m2-backups/`.
2. The new WAR is staged, hash‑verified, and moved into the deployments directory.
3. WildFly’s deployment scanner (or CLI) picks up the new WAR.
4. A `.deployed` marker file appears in `standalone/deployments/`.
5. The script polls WildFly for up to 3 minutes, checking status every 15 seconds.
6. On success, a success message is printed and the script exits 0.

---

## 4. Updating an Existing Deployment

When you’ve rebuilt a WAR and want to replace the running version:

```bash
./deployment/deploy-linux.sh \
    --application api \
    --mode update \
    --war-path middleware/api/target/smart-museum.war
```

**What happens:**

1. If a WAR with that name already exists in `standalone/deployments/`, it is
   backed up to `m2-backups/` with a timestamp (only if `--no-backup` is omitted).
2. The new WAR is staged, verified, and replaces the old one.
3. WildFly redeploys the new version.
4. The script polls for success, the same as an initial deployment.

**Important:** For the **API** application, a verified rollback backup is
required. The first time you replace the API WAR, you must supply
`--verified-api-backup` and `--expected-api-backup-sha256` pointing to a known-good
prior API WAR and its SHA‑256 hash (the deploy script will verify the backup
before replacing).

---

## 5. Health Verification

After deployment, verify the application is running:

```bash
# General health check
./deployment/health-linux.sh --application api

# Or check via WildFly CLI directly:
# ./wildfly/bin/jboss-cli.sh --connect --command="/deployment=smart-museum.war:read-attribute(name=status)"
```

The health script checks:

- Whether the `.deployed` marker exists in `standalone/deployments/`.
- Whether the `.failed` marker exists (indicates a deployment failure).
- The WildFly CLI `status` attribute for the deployment.

---

## 5. Rollback

### Automatic rollback (on deployment failure)

If a deployment does not complete within the timeout (default 3 minutes),
the script automatically:

1. Restores the previous WAR from the backup in `m2-backups/`.
2. Creates a `.failed` marker.
3. Exits with code 1, printing the last known WildFly status.

### Manual rollback

To restore a previous version:

```bash
# List available backups:
ls /path/to/wildfly/standalone/m2-backups/

# Restore the most recent backup for a given WAR:
./deployment/deploy-linux.sh \
    --application api \
    --mode rollback
```

The rollback mode:

1. Finds the most recent backup file matching `smart-museum-api.war-*` in
   `m2-backups/`.
2. Copies it into the deployments directory, effectively restoring the prior
   version.
3. Leaves any `.deployed`/`.failed` markers as they were.

**Limitations:** Rollback restores the WAR file only. It does **not** undo
configuration changes (e.g., if you changed `standalone.xml` or Elytron
resources). Those must be managed separately.

---

## 6. Quick-Start Checklist

| ✅ | Item |
|---|---|
| ☐ | `./deployment/build-linux.sh` runs successfully (all 5 WARs present). |
| ☐ | `WILDFLY_HOME` is set or `./wildfly/` exists. |
| ☐ | `SMART_MUSEUM_ENV` is set (`dev` for initial test, `prod` when prod vars are available). |
| ☐ | `./deployment/deploy-linux.sh --application core --mode init` succeeds. |
| ☐ | `./deployment/health-linux.sh --application core` shows deployment OK. |
| ☐ | Repeat for `api`, `iam`, `client`, `admin`. |
| ☐ | `./deployment/deploy-linux.sh --application api --mode update --war-path middleware/api/target/smart-museum.war` works (with backup for first API replace). |
| ☐ | `./deployment/deploy-linux.sh --application api --mode rollback` restores the prior API WAR. |

---

## 7. Known Limitations

- **No full end‑to‑end integration test** is performed; the scripts only verify
  WildFly deployment status and marker files.
- **Rollback restores the WAR file only** — it does not undo Elytron / config
  changes to `standalone.xml`.
- **PWA WARs** (`client`, `admin`) require separate Node.js/Vite builds; the
  Linux build script only checks that the `.war` artifacts exist.
- The scripts assume a **Standalone** WildFly distribution; Domain mode is not
  supported.
- The health check is best‑effort; it does not invoke application‑level APIs
  (e.g., `/api/health`) because the server may not yet be fully initialized.

---

## 8. Commands at a Glance

```bash
# 1. Build all Java WARs
./deployment/build-linux.sh

# 2. Deploy CORE (initial)
./deployment/deploy-linux.sh --application core --mode init

# 3. Deploy API (initial)
./deployment/deploy-linux.sh --application api --mode init

# 4. Deploy IAM, Client, Admin similarly
./deployment/deploy-linux.sh --application iam   --mode init
./deployment/deploy-linux.sh --application client --mode init
./deployment/deploy-linux.sh --application admin --mode init

# 5. Update API (replace with new WAR)
./deployment/deploy-linux.sh \
    --application api \
    --mode update \
    --war-path middleware/api/target/smart-museum.war

# 6. Rollback API to prior version
./deployment/deploy-linux.sh --application api --mode rollback

# 7. Health check
./deployment/health-linux.sh --application api
```