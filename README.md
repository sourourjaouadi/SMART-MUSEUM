# Smart Museum

### A connected conservation platform for museum environments

Smart Museum brings together IoT sensing, secure data services, and focused web applications to help museum teams monitor the environmental conditions around their collections. Temperature, humidity, and pressure readings move from devices to a protected API, where authorized staff can review current and historical conditions. An optional conservation assistant can answer questions using approved guidance and read-only museum tools.

> **Project principle:** reliable measurements, traceable sources, and access controlled by the signed-in user's role and zones.

---

## At a glance

| | |
|---|---|
| **Purpose** | Monitor environmental conditions by museum zone and support preventive conservation decisions. |
| **Data path** | Sensors or simulator → MQTT → Node-RED → Jakarta EE API → MongoDB. |
| **User experience** | Installable Client and Admin Progressive Web Apps (PWAs). |
| **Backend** | Java 25, Jakarta EE 11, WildFly, MongoDB, and Maven. |
| **Assistant** | Optional LangChain4j assistant, MCP tools, and RAG over approved Markdown guides, with versioned prompts, run tracing, and an evaluation gate in CI (LLMOps). |
| **Climate control** | Threshold alerts and climate action proposals that run only after an ADMIN approves them (Human-in-the-Loop), on simulated actuators only, with a kill switch per zone. |
| **Environments** | Isolated local development and a documented AWS production deployment. |

## How the system fits together

```text
                         SMART MUSEUM - SYSTEM CONNECTIONS

  SENSOR AND INGESTION
  +-------------------+   I2C / generated readings   +------------------+
  | BME280 or         | ----------------------------> | gateway-agent    |
  | simulator         |                               | Python           |
  +-------------------+                               +--------+---------+
                                                               |
                                                    MQTT QoS 1 |
                                                               v
  +------------------+       telemetry / Thing       +------------------+
  | Mosquitto broker | ----------------------------> | Node-RED         |
  +------------------+       Description             | validate, label, |
                                                     | retry, log      |
                                                     +--------+---------+
                                                              |
                                                HTTP + service token
                                                              v
  USERS AND SERVICES                              +---------------------+
  +------------------+  HTTPS + user JWT          |                     |
  | Client PWA       | <------------------------> |                     |
  +------------------+                            |                     |
                                                  | API WAR             |
  +------------------+  HTTPS + ADMIN JWT         | public /api routes |
  | Admin PWA        | <------------------------> |                     |
  +------------------+                            |                     |
                                                  +----+------------+---+
                                                       |            |
                                  internal HTTP/token  |            | internal HTTP/token
                                                       v            v
                                               +-----------+  +-----------+
                                               | IAM WAR   |  | CORE WAR  |
                                               | users,    |  | museum    |
                                               | JWT, ACL  |  | rules/data|
                                               +-----+-----+  +-----+-----+
                                                     |              |
                                                     +------+-------+
                                                            v
                                                    +---------------+
                                                    | MongoDB       |
                                                    | users, zones, |
                                                    | devices,      |
                                                    | measurements, |
                                                    | things        |
                                                    +---------------+

  ASSISTANT (inside the API WAR)
  +------------------+  /api/ai/chat   +------------------+  prompt/context  +----------+
  | Client PWA       | --------------> | AiChatService    | ---------------> | Chat LLM |
  +------------------+                 +----+----------+--+                  +----+-----+
                                             |          ^                         |
                                  RAG search  |          | optional MCP tool call  |
                                             v          |                         |
                                      +--------------+  |  +----------------------+
                                      | GuidanceIndex|  +--| /api/mcp + MuseumTools|
                                      +------+-------+     +-----------+----------+
                                             |                         |
                                      +------v-------+                  +-----> CORE
                                      | Approved     |
                                      | guide files  |
                                      +--------------+
```

### Two important request flows

**Measurement ingestion**

1. The gateway publishes one measurement per property to `museum/v1/{zoneId}/{deviceId}/telemetry`.
2. Node-RED validates the message, assigns its `real` or `simulated` provenance, and forwards it to `POST /api/ingest/measurements`.
3. The API authenticates the ingestion service and calls CORE. CORE checks the schema, device/zone relationship, physical range, device approval, and declared Thing Description properties before storing the measurement.
4. A repeated `measurementId` is handled idempotently; new measurements are stored in MongoDB.

**Staff access and conservation assistant**

1. A user signs in through `POST /api/auth/login` and receives a short-lived JWT.
2. The PWAs send that JWT to the public API. The API asks IAM to validate the account and role, then obtains permitted museum data from CORE.
3. For assistant questions, `AiChatService` retrieves relevant guide excerpts and sends them as context to the configured chat model. The assistant can also call read-only MCP tools; each tool call is authorized for the same user and their zones.
4. RAG embeddings are optional. `GuidanceIndex` uses vector similarity when configured, otherwise it falls back to keyword retrieval. Its vector store is in memory and is rebuilt after a server restart.

### Visual request flows

The system map shows the main connections. The following plain-text flow maps make the steps and decision points easier to follow.

#### 1. Telemetry ingestion

```text
  [Gateway]       [Mosquitto]        [Node-RED]           [API]             [CORE]          [MongoDB]
      |                |                  |                  |                 |                |
      |-- MQTT QoS 1 ->|                  |                  |                 |                |
      |                |-- telemetry ---->|                  |                 |                |
      |                |                  |-- validate ------|                 |                |
      |                |                  |  and label       |                 |                |
      |                |                  |                  |                 |                |
      |                |                  |  INVALID --------+--> rejection log                 |
      |                |                  |  (do not forward)                                  |
      |                |                  |                                                   |
      |                |                  |  VALID: POST /api/ingest/measurements              |
      |                |                  |  + service token                                  |
      |                |                  |----------------->|                 |                |
      |                |                  |                  |-- internal ---->|                |
      |                |                  |                  |   HTTP/token    |                |
      |                |                  |                  |                 |-- validate     |
      |                |                  |                  |                 |   schema,      |
      |                |                  |                  |                 |   device,      |
      |                |                  |                  |                 |   range,       |
      |                |                  |                  |                 |   approval,    |
      |                |                  |                  |                 |   Thing Desc.  |
      |                |                  |                  |                 |                |
      |                |                  |                  |                 |-- insert by -->|
      |                |                  |                  |                 | measurementId |
      |                |                  |                  |                 |<-- stored -----|
      |                |                  |<-- 202 new or 200 duplicate -------|                |
      |                |                  |                  |                 |                |
      |                |                  |  Validation error: log; do not retry permanently   |
      |                |                  |  Network/5xx: retry using the same measurementId    |
```

#### 2. Sign-in and authorized dashboard data

```text
  SIGN IN
  Museum staff        Client/Admin PWA           API WAR              IAM WAR           MongoDB
       |                       |                    |                    |                 |
       |-- enter details ----->|                    |                    |                 |
       |                       |-- POST /api/auth/login ---------------->|                 |
       |                       |                    |-- verify account ->|                 |
       |                       |                    |                    |-- read user --->|
       |                       |                    |                    |<-- account -----|
       |                       |                    |<-- identity/role --|                 |
       |                       |<-- JWT + profile --|                    |                 |

  READ AN AUTHORIZED ZONE
       |                       |                    |                    |                 |
       |-- open zone --------->|                    |                    |                 |
       |                       |-- GET measurements + Bearer JWT ------->|                 |
       |                       |                    |-- revalidate JWT ->|                 |
       |                       |                    |<-- identity/role --|                 |
       |                       |                    |                    |                 |
       |                       |                    |-- check role and zone                |
       |                       |                    |-- request data ---> CORE WAR        |
       |                       |                    |                    |-- read records ->|
       |                       |                    |                    |<-- measurements -|
       |                       |<-- authorized JSON result --------------|                 |
       |<-- readings, status, and freshness -----------------------------|                 |

  The browser talks only to the public API; IAM, CORE, and MongoDB remain server-side.
```

The browser never connects directly to IAM, CORE, or MongoDB. Authorization is enforced by the backend on each protected request, not by hiding controls in the UI.

#### 3. Assistant question, RAG, and optional MCP tool call

```text
  [Staff]
     |
     v
  [Client PWA] -- POST /api/ai/chat + user JWT --> [AiChatResource / AiChatService]
                                                         |
                  +--------------------------------------+-------------------+
                  |                                                          |
                  v                                                          v
          [GuidanceIndex]                                           [Configured chat LLM]
                  |                                                          |
        +---------+----------+                                  answer / optional tool request
        |                    |                                                 |
        v                    v                                                 | if requested
  [Approved guide      [Embedding model]                                       v
   Markdown files]       optional                                  [MCP Streamable HTTP]
                             |                                      POST /api/mcp + same JWT
                             +--> vectors in an in-memory index                 |
                                                                                 v
                                                              [McpServer -> registry -> MuseumTools]
                                                                                 |
                                                 +-------------------------------+----------------+
                                                 |                                                |
                                                 v                                                v
                                      [CORE: authorized live data]                    [GuidanceIndex]
                                                 |                                                |
                                                 +-------------------- tool result ---------------+
                                                                      |
                                                                      v
                                                        [AiChatService -> chat LLM]
                                                                      |
                                                                      v
                                    [PWA shows answer + used tools + source references]

  Retrieval behavior:
    embeddings configured and successful -> vector similarity search
    otherwise / no qualifying vector hit -> keyword fallback
```

The initial guide retrieval is performed by the API before the model response. MCP tool calls are optional and remain read-only; the same user's JWT is forwarded so each call uses that user's permissions.

#### 4. Device discovery and approval

```text
  Gateway publishes Thing Description
                  |
                  v
  Node-RED validates announcement
                  |
                  v
  POST /api/things (ingestion service token)
                  |
                  v
  CORE records device as PENDING
                  |
                  v
         ADMIN reviews device
             /           \
       APPROVE             REJECT
          |                   |
          v                   v
  Device becomes ACTIVE   Device becomes REJECTED
          |                   |
          v                   v
  Measurements enter      Measurements are
  validation chain        refused
```

## Project components

| Component | Location | Responsibility |
|---|---|---|
| **Gateway agent** | [`gateway-agent/`](gateway-agent/) | Python service for reading a BME280 or generating simulated readings; publishes telemetry, device status, and Thing Descriptions. Optional simulated HVAC actuator (`sim-hvac-02`) driven by approved MQTT commands. |
| **MQTT broker** | [`mosquitto/`](mosquitto/) | Carries device telemetry and announcements, plus approved commands (`cmd`) and acknowledgements (`ack`), using MQTT. |
| **Integration flow** | [`node-red/`](node-red/) | Validates inbound messages, assigns provenance, forwards them to the API, retries transient failures, and logs rejected messages. A separate tab relays approved commands to actuators and their acknowledgements to the API. |
| **Shared contracts** | [`middleware/contracts/`](middleware/contracts/) | Shared request/response types used by the separately deployed Java applications. |
| **Public API** | [`middleware/api/`](middleware/api/) | REST endpoints, authentication bridge, ingestion, assistant, MCP server, and HTTP clients for CORE and IAM. |
| **Identity and access** | [`middleware/iam/`](middleware/iam/) | User accounts, password hashing, JWT issue/validation, roles, and zone permissions. |
| **Museum core** | [`middleware/core/`](middleware/core/) | Museum business rules, measurement validation, device discovery, Thing Descriptions, zones, thresholds, alerts, action proposals, command outbox, and persistence. |
| **Client PWA** | [`pwa-client/`](pwa-client/) | CLIENT-facing conservation dashboard, readings, history, alerts, and assistant panel with answer feedback. |
| **Admin PWA** | [`pwa-admin/`](pwa-admin/) | ADMIN-facing device approval, zone/location management, CLIENT account creation, alerts, zone thresholds, action decisions (approve, modify, reject, kill switch), and AI Ops metrics. |
| **Database** | MongoDB configuration in [`middleware/`](middleware/) and [`deployment/`](deployment/) | CORE owns museum records; IAM owns user records. Assistant conversation persistence is also supported by the API. |
| **Build and operations** | [`deployment/`](deployment/) | Local setup, release build, WildFly configuration, deployment, health checks, and recovery scripts. |

The middleware is a Maven multi-module project. `contracts` is a shared JAR; `api`, `iam`, and `core` are separate WAR deployments. API communicates with CORE and IAM over authenticated internal HTTP; they do not share CDI services.

### Assistant, MCP, and RAG code map

| File or directory | What to look at |
|---|---|
| [`AiChatResource.java`](middleware/api/src/main/java/tn/supcom/museum/api/ai/AiChatResource.java) | Authenticated chat and conversation endpoints. |
| [`AiChatService.java`](middleware/api/src/main/java/tn/supcom/museum/api/ai/AiChatService.java) | Chat orchestration, retrieved context, language-model integration, and MCP client. |
| [`GuidanceIndex.java`](middleware/api/src/main/java/tn/supcom/museum/api/ai/GuidanceIndex.java) | Guide chunking, optional embedding index, similarity search, and keyword fallback. |
| [`McpResource.java`](middleware/api/src/main/java/tn/supcom/museum/api/mcp/McpResource.java), [`McpServer.java`](middleware/api/src/main/java/tn/supcom/museum/api/mcp/McpServer.java) | Authenticated MCP HTTP endpoint and JSON-RPC handling. |
| [`McpToolRegistry.java`](middleware/api/src/main/java/tn/supcom/museum/api/mcp/McpToolRegistry.java), [`MuseumTools.java`](middleware/api/src/main/java/tn/supcom/museum/api/mcp/MuseumTools.java) | Tool schemas and their read-only implementations, including `searchApprovedGuidance`. |
| [`guides/`](middleware/api/src/main/resources/guides/) | The approved temperature/humidity, light/UV, and dust/vibrations guide corpus. |
| [`AI_MCP.md`](DOCS/AI_MCP.md) | Detailed assistant, MCP, and RAG design and behavior. |

The chat model (`AI_MODEL`) and embedding model (`AI_EMBEDDING_MODEL`) are separate settings. Guide chunks are embedded once per application instance when vector search is enabled; query embeddings are generated at search time. If embeddings are not configured, initialization fails, or no vector result passes the threshold, keyword search is used. The current guide corpus is a bounded reference set, not a general conservation knowledge base.

## What users can access

### Public API

The API base path is `/api`. The authoritative endpoint contract is [`contracts/openapi.yaml`](contracts/openapi.yaml).

| Endpoint | Access | Purpose |
|---|---|---|
| `GET /api/health` | Public health check | API and database health. |
| `POST /api/auth/login` | Public | Sign in and receive a JWT. |
| `GET /api/zones`, `GET /api/devices` | Bearer JWT | View zones and devices permitted for the signed-in user. |
| `GET /api/measurements/latest?zoneId=...` | Bearer JWT | Read current measurements for an authorized zone. |
| `GET /api/measurements?...` | Bearer JWT | Read filtered measurement history. |
| `POST /api/ai/chat` | Bearer JWT | Ask the conservation assistant. |
| `POST /api/mcp` | Bearer JWT | MCP Streamable HTTP endpoint for compatible clients. |
| `GET /api/alerts`, `GET/PUT /api/zones/{zoneId}/thresholds` | Bearer JWT (writes: ADMIN) | Climate alerts and zone thresholds, filtered by zone. |
| `GET /api/actions`, `POST /api/actions/{id}/approve` and related | Bearer JWT (decisions: ADMIN) | Action proposals and human decisions; see [`DOCS/CLIMATE_AGENT_HITL.md`](DOCS/CLIMATE_AGENT_HITL.md). |
| `POST /api/ai/feedback`, `GET /api/ai/ops/metrics` | Bearer JWT (metrics: ADMIN) | Assistant feedback and LLMOps metrics; see [`DOCS/LLMOPS.md`](DOCS/LLMOPS.md). |
| `/api/control/commands/...`, `/api/control/devices/{id}/presence` | Control service token | Node-RED command bridge; not browser endpoints. |
| `POST /api/ingest/measurements`, `POST /api/things` | Ingestion service token | Device data and Thing Description ingestion; not browser endpoints. |

The MCP tools are read-only except one:

- read-only: `listMyZones`, `getLatestMeasurements`, `getHistoricalMeasurements`, `getDeviceStatus`, `searchApprovedGuidance`, `getActiveAlerts`, `getZoneThresholds` and `getActionProposals`;
- `requestClimateAction` only creates a `PENDING` proposal that an ADMIN must approve. There is no tool to approve or execute an action.

Authorization is checked server-side; an AI model cannot grant itself access to another zone.

### Application URLs

**Production**

- Client PWA: <https://www.smartmuseum-iot.me/> (the old <https://client.smartmuseum-iot.me/> redirects there)
- Admin PWA: <https://admin.smartmuseum-iot.me/>
- API health: <https://api.smartmuseum-iot.me/api/health>

Sign in with an account provisioned for the environment. No credentials are included in this repository.

**Local WildFly development**

- Client PWA: <https://smartmuseum.test/>
- Admin PWA: <https://admin.smartmuseum.test/>
- API: <https://api.smartmuseum.test/api>
- API health: <https://api.smartmuseum.test/api/health>
- CORE/IAM health probes: `http://localhost:8080/core/health` and `http://localhost:8080/iam/health` (local/internal only)

The local host aliases and trusted development certificate must be configured first. See [`deployment/README.md`](deployment/README.md) for the complete Windows/PowerShell procedure.

## Run and develop locally

### Prerequisites

- Java 25 JDK and Maven. The middleware currently compiles with Java 21 compatibility (`maven.compiler.release=21` in `middleware/pom.xml`).
- WildFly 42 for the full backend deployment
- Node.js and npm for the PWAs
- Docker Desktop with Compose for the isolated MongoDB sandbox and optional IoT services
- Python for gateway-agent tests; a Raspberry Pi is not required for simulated mode
- mkcert and OpenSSL for local HTTPS

### Full-stack development

The safe local profile uses a dedicated MongoDB sandbox. From the repository root in PowerShell:

```powershell
docker compose -f middleware/docker-compose.m2-sandbox.yml up -d
```

If local configuration has not been initialized, create your own ignored development configuration and sandbox administrator through the documented initializer. It prompts for credentials and generates local secrets; do not copy credentials into source files or commit environment files.

```powershell
.\deployment\initialize-dev-environment.ps1 -CreateBootstrapAdmin
```

Prepare the local certificate and WildFly configuration, then build, start, and deploy using the guarded scripts described in [`deployment/README.md`](deployment/README.md):

```powershell
.\deployment\prepare-local-https.ps1
.\deployment\build-all.ps1
```

The full procedure also configures WildFly ports and hosts, starts the server, and deploys the WARs. Do not point local testing at a production database or place secrets in Git.

### Run a PWA on its own

Each PWA can run with mock data for UI development:

```powershell
Push-Location pwa-client
npm ci
npm run dev
Pop-Location
```

Use the URL printed by Vite. Start the Admin PWA similarly from `pwa-admin`. To connect a PWA to a backend, configure its public `VITE_API_BASE_URL` and API data mode as described in that PWA's README and ensure the backend CORS allowlist includes the exact browser origin. Never put secrets in `VITE_*` variables.

### Run the IoT chain

The gateway can be configured for a simulator when hardware is unavailable. For local Mosquitto and Node-RED, follow [`node-red/README.md`](node-red/README.md) and [`mosquitto/README.md`](mosquitto/README.md). Configure service credentials outside tracked files. A complete simulator-to-API demonstration also requires the backend to be running and its ingestion token to match the Node-RED configuration.

## Build and test

Build the PWAs and middleware, run their tests, and package the five deployable WARs:

```powershell
.\deployment\build-all.ps1
```

Focused test commands:

```powershell
mvn -f middleware/pom.xml clean verify

Push-Location pwa-client
npm test
Pop-Location

Push-Location pwa-admin
npm test
Pop-Location

Push-Location gateway-agent
python -m pytest -q
Pop-Location

node --test node-red/test/flows.test.mjs
```

Deployment, release verification, and runtime acceptance checks are documented under [`deployment/`](deployment/). Runtime acceptance tests write test data to the isolated local sandbox; read the script's confirmation requirements before running them.

## Security and data boundaries

- People authenticate with a short-lived JWT; Node-RED ingestion uses a separate service token.
- API-to-CORE/IAM calls use a distinct internal service token. CORE, IAM, MongoDB, and WildFly management are not public client interfaces.
- ADMIN/CLIENT roles and CLIENT zone permissions are enforced by the backend on each request.
- Newly discovered devices require ADMIN approval before their measurements are trusted.
- Passwords are stored as BCrypt hashes. Secrets belong in local/server environment configuration or a secret manager, never in Git, browser bundles, logs, or this README.
- MCP tools are scoped to the authenticated user, bounded in request/result size, and audited; the only writing tool creates a proposal, never a command. The AI provider key is server-side configuration.
- No actuator command is sent without an explicit ADMIN approval, revalidated just before sending. Only simulated `sim-*` actuators can be controlled (`CONTROL_SIMULATED_ONLY=true`). The Node-RED bridge uses its own control token.
- `ai_runs` traces contain no question, answer, or prompt text and no raw user id (HMAC hash only).
- Development and production databases/configuration are separate. Use the isolated DEV MongoDB sandbox for local testing.

## Current scope and known limitations

- Real BME280 hardware is supported by the gateway, but deployed demonstration readings may be simulated; provenance is represented explicitly.
- The MQTT device-status topic is relayed to the middleware only as device presence for HITL revalidation (control bridge); general status ingestion is not connected.
- Alerts are shown in the PWAs, but no e-mail or push notification is sent.
- Climate control drives simulated actuators only; no real HVAC is controlled. Control is off by default in production.
- The Admin user-list page is not backed by an endpoint.
- The assistant only has the approved guides in [`guides/`](middleware/api/src/main/resources/guides/); it should not be presented as covering topics outside them. The vector index is in memory, not a persistent vector database.

## Repository map

```text
SMART-MUSEUM/
├── gateway-agent/          Python device gateway and tests
├── mosquitto/              MQTT broker configuration
├── node-red/               Ingestion flow and tests
├── middleware/
│   ├── contracts/           Shared Java contracts
│   ├── core/                Museum domain, validation, and persistence
│   ├── iam/                 Authentication and authorization
│   ├── api/                 REST, assistant, MCP, and guide corpus
│   └── config/              Example configuration templates
├── pwa-client/              Client React/Vite PWA
├── pwa-admin/               Admin React/Vite PWA
├── contracts/               Public OpenAPI contract
├── postman/                 API request collection
├── deployment/              Build, local setup, release, and operations
└── DOCS/                    Architecture, feature guides, and handoffs
```

## Further reading

- [Project architecture and context](DOCS/PROJECT_ARCHITECTURE_AND_CONTEXT.md)
- [Assistant, MCP, and RAG guide](DOCS/AI_MCP.md)
- [Climate monitoring and Human-in-the-Loop control](DOCS/CLIMATE_AGENT_HITL.md)
- [LLMOps: prompts, tracing, metrics, and evaluation](DOCS/LLMOPS.md)
- [RAG test report](DOCS/RAG_TEST_REPORT.md)
- [Client PWA guide](DOCS/pwa-client.md)
- [Admin PWA guide](DOCS/ADMIN_PWA.md)
- [Local deployment guide](deployment/README.md)
- [Production deployment guide](deployment/production/README.md)
- [OpenAPI contract](contracts/openapi.yaml)
- [Attribution](ATTRIBUTION.md)
