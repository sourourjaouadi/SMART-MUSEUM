# Smart Museum

### A connected conservation platform for museum environments

Smart Museum helps museum teams monitor the environmental conditions around collections, investigate changes by room, and respond to potential conservation risks. Sensor readings travel through a validated IoT pipeline into a secured data platform. Staff use role-aware dashboards to review current and historical conditions, while an optional conservation assistant can combine approved guidance with authorized museum data.

> **Product principle** · Preserve measurement provenance, enforce access in the backend, and require accountable human approval before a climate-control command can execute.

<p align="center">
  <img alt="Java 21" src="https://img.shields.io/badge/Java-21-blue?logo=openjdk&logoColor=white">
  <img alt="Jakarta EE 11" src="https://img.shields.io/badge/Jakarta_EE-11-orange?logo=eclipseide&logoColor=white">
  <img alt="React 19" src="https://img.shields.io/badge/React-19-149eca?logo=react&logoColor=white">
  <img alt="MongoDB 7" src="https://img.shields.io/badge/MongoDB-7-47A248?logo=mongodb&logoColor=white">
  <img alt="IoT MQTT" src="https://img.shields.io/badge/IoT-MQTT%20QoS%201-660066?logo=eclipse-mosquitto&logoColor=white">
  <img alt="Deployment" src="https://img.shields.io/badge/Deployment-AWS-232F3E?logo=amazonaws&logoColor=white">
</p>

---

## Project at a glance

| | |
|---|---|
| **Problem** | Museum teams need reliable, room-level environmental information to support preventive conservation. |
| **Users** | CLIENT staff review assigned zones; ADMIN staff manage devices, thresholds, alerts, approvals, and operations. |
| **Telemetry** | BME280 hardware or an explicitly labelled simulator → MQTT → Node-RED → secured REST API → MongoDB. |
| **Experience** | Two installable React Progressive Web Apps: a conservation dashboard and an administration workspace. |
| **Intelligence** | Optional LangChain4j assistant, authenticated MCP tools, guide-based RAG, evaluation, feedback, and run metrics. |
| **Climate response** | Threshold and rate-of-change alerts; bounded simulated HVAC actions move through an ADMIN approval workflow. |
| **Runtime** | Java 21-compatible Jakarta EE 11 middleware on WildFly, MongoDB 7, Python gateway, Mosquitto, Node-RED. |
| **Delivery** | GitHub Actions CI builds and verifies release artifacts; protected, manually confirmed CD can deploy to AWS. |

## Architecture

```mermaid
flowchart LR
  subgraph EDGE["Museum edge"]
    BME["BME280 sensor\nor simulator"] --> GW["Python gateway agent"]
  end
  subgraph PIPE["Telemetry and commands"]
    MQTT["Mosquitto\nMQTT QoS 1"] <--> NR["Node-RED\nvalidate · label · retry"]
  end
  subgraph APP["WildFly application services"]
    API["API WAR\npublic REST · AI · MCP"]
    IAM["IAM WAR\naccounts · JWT"]
    CORE["CORE WAR\nvalidation · climate · control"]
    API <--> IAM
    API <--> CORE
  end
  DB[("MongoDB 7")]
  CLIENT["Client PWA"]
  ADMIN["Admin PWA"]
  MODEL["Optional hosted LLM\nand embedding provider"]
  GUIDES["Approved Markdown\nguides · in-memory index"]

  GW -->|"telemetry · status · Thing Description"| MQTT
  MQTT -->|"telemetry and device discovery"| NR
  NR -->|"HTTPS/HTTP + ingestion token"| API
  CLIENT <-->|"HTTPS · user JWT"| API
  ADMIN <-->|"HTTPS · ADMIN JWT"| API
  CORE <--> DB
  IAM <--> DB
  API <--> MODEL
  API <--> GUIDES
  API -. "authenticated MCP tools" .-> CORE
  CORE -. "approved commands / acknowledgements" .-> NR
  NR -. "MQTT command and acknowledgement" .-> MQTT
```

### Trust boundaries

- Browsers call only the public API. They never connect directly to MongoDB, CORE, IAM, or the MQTT broker.
- The API validates user JWTs through IAM and enforces role and zone authorization on protected operations.
- Ingestion uses a dedicated service token. API-to-CORE and API-to-IAM calls use a separate internal service token.
- New devices enter a pending state. An ADMIN must approve a device before its measurements are accepted.
- Assistant tools receive the authenticated user's identity and permissions. A model can request a climate proposal, but cannot approve or execute it.
- Provider keys and service credentials stay in server-side configuration or a secret manager, never in the browser bundle or repository.

## End-to-end workflows

### 1. Telemetry, validation, and storage

```mermaid
sequenceDiagram
  participant S as BME280 / simulator
  participant G as Gateway agent
  participant M as Mosquitto
  participant N as Node-RED
  participant A as API
  participant C as CORE
  participant DB as MongoDB

  S->>G: temperature, humidity, pressure
  G->>M: timestamped measurement · UUID · MQTT QoS 1
  M->>N: museum/v1/{zoneId}/{deviceId}/telemetry
  N->>N: validate payload and topic; assign real/simulated provenance
  alt Valid message
    N->>A: POST /api/ingest/measurements + service token
    A->>C: authenticated internal request
    C->>C: validate device, zone, range, approval, Thing Description
    C->>DB: insert once by measurementId
    C->>C: evaluate configured climate rules
    C-->>N: accepted or idempotent duplicate
  else Invalid or rejected message
    N->>N: record rejection; do not retry permanent errors
  end
```

Each measurement has a UTC `observedAt` timestamp and UUID `measurementId`. Node-RED determines `source` from the device/gateway identity so simulated readings cannot be presented as hardware readings. Transient HTTP/network failures retry using the same measurement ID; the backend treats duplicates idempotently.

### 2. Climate monitoring and human-approved control

CORE evaluates accepted readings against per-zone thresholds, including out-of-range and rate-of-change rules. Alerts are persisted, refreshed while active, and resolved when conditions recover. CLIENT users can view alerts for their assigned zones; ADMIN users can review and acknowledge them.

For eligible temperature alerts, the policy layer may create a bounded climate-action proposal. The actuator path is explicitly simulated and guarded by policy limits, proposal expiry, command acknowledgement, audit records, and a kill switch. An ADMIN reviews and approves or rejects a proposal; approval does not bypass the policy engine. Humidity and rate-of-change alerts do not imply an actuator action.

```mermaid
stateDiagram-v2
  [*] --> PENDING: policy creates bounded proposal
  PENDING --> APPROVED: ADMIN approval
  PENDING --> REJECTED: ADMIN rejection
  PENDING --> EXPIRED: proposal timeout
  APPROVED --> QUEUED: commands created
  QUEUED --> EXECUTING: MQTT dispatch / acknowledgement
  EXECUTING --> DONE: acknowledgements + effect verified
  EXECUTING --> FAILED: rejection, timeout, or failed effect
  APPROVED --> CANCELLED: kill switch / policy cancellation
  DONE --> [*]
```

The complete state machine (including `BLOCKED` on revalidation), the MQTT `cmd`/`ack` contract, the configuration, and the security analysis are in [`DOCS/CLIMATE_AGENT_HITL.md`](DOCS/CLIMATE_AGENT_HITL.md).

### 3. Conservation assistant, MCP, and RAG

The Client PWA sends chat requests to the API with the user's JWT. The assistant can retrieve relevant excerpts from the team's approved conservation guides and, when configured, call authenticated MCP tools for permitted museum data. Tools include zone/measurement lookup, approved guidance search, active alerts, thresholds, proposal lookup, and climate-action proposal requests. Each call is bounded and authorized server-side; tool activity is audited.

The RAG corpus currently consists of three team-authored Markdown guides covering temperature/humidity, light/UV, and dust/pollutants/vibrations. Embedding search is optional and falls back to keyword search. **The embedding index is held in JVM memory and rebuilt after restart; Qdrant is not currently integrated.** The assistant is a decision-support feature, not a substitute for a conservator.

### 4. LLMOps and quality feedback

The API supports versioned assistant prompts, per-run records, aggregated operational metrics, estimated token costs when configured, user feedback, and an evaluation harness. The regular evaluation path runs deterministically without a paid model; a live-provider evaluation is a separate manual workflow and requires its protected provider secret. The admin workspace exposes aggregate AI Ops and feedback views. Details, including how to run and read an evaluation, are in [`DOCS/LLMOPS.md`](DOCS/LLMOPS.md).

## Components and ownership

| Layer | Repository path | Responsibility |
|---|---|---|
| Edge gateway | [`gateway-agent/`](gateway-agent/) | Python service reads a BME280 or generates simulated readings; publishes telemetry, status, and W3C WoT Thing Descriptions. |
| MQTT transport | [`mosquitto/`](mosquitto/) | Local and production broker configuration, TLS options, per-device credentials, and topic ACLs. |
| Ingestion orchestration | [`node-red/`](node-red/) | Validates telemetry/discovery messages, labels provenance, forwards to the API, retries transient failures, and records rejects. Also bridges simulated control commands and acknowledgements. |
| Shared contracts | [`middleware/contracts/`](middleware/contracts/) | DTOs and shared API/domain contracts for separately deployed services. |
| Public API | [`middleware/api/`](middleware/api/) | Public REST resources, authentication bridge, ingestion boundary, assistant, MCP server, climate/alert/action endpoints, and internal-service client. |
| Identity service | [`middleware/iam/`](middleware/iam/) | User accounts, password hashing, JWT issue/validation, roles, and account authorization. |
| Domain service | [`middleware/core/`](middleware/core/) | Measurement validation and persistence, device discovery/approval, thresholds, alert evaluation, climate policy, proposals, commands, and audit data. |
| Client application | [`pwa-client/`](pwa-client/) | Zone-scoped conservation dashboard, current and historical readings, alert panel, and assistant experience. |
| Admin application | [`pwa-admin/`](pwa-admin/) | Device and zone administration, thresholds, alerts, HITL proposals, simulated control, and AI Ops. Live user listing is not available. |
| Contracts and API exploration | [`contracts/`](contracts/) · [`postman/`](postman/) | OpenAPI contract and Postman collection. |
| Build and operations | [`.github/workflows/`](.github/workflows/) · [`deployment/`](deployment/) | CI, verified release packaging, protected manual CD, local setup, AWS provisioning, TLS, backup, health, and recovery procedures. |
| Technical documentation | [`DOCS/`](DOCS/) | Architecture, IoT and AI/MCP notes, deployment evidence, audits, and handoffs. |

The middleware is a Maven multi-module project. CORE, IAM, and API are separate WARs; the shared contracts module is packaged where needed. Internal service communication is authenticated HTTP, and MongoDB access stays inside the backend services.

## Technology stack

| Concern | Technology |
|---|---|
| Edge | Raspberry Pi-compatible Python gateway, BME280, Paho MQTT |
| Messaging and flows | Eclipse Mosquitto, MQTT QoS 1, Node-RED |
| Backend | Java 21 target, Jakarta EE 11, Jakarta REST/CDI, WildFly 42, Maven |
| Persistence | MongoDB 7, Jakarta Data/JNoSQL plus MongoDB driver for atomic workflow operations |
| Web applications | React 19, Vite, Vitest, installable PWAs |
| AI | LangChain4j, configurable mock/Ollama/OpenAI-compatible/Gemini provider paths, MCP Streamable HTTP |
| Delivery | GitHub Actions, release manifests/checksums, AWS EC2, automated HTTPS certificate renewal |

## Current feature status

| Capability | Status in `main` | Notes |
|---|---|---|
| Telemetry pipeline | Implemented | Real BME280 supported; simulation is available and provenance-labelled. Production acceptance records previously used simulated readings. |
| Device discovery and approval | Implemented | W3C Thing Description announcement flows through Node-RED; ADMIN approval gates measurement acceptance. |
| Role/zone-scoped dashboards | Implemented | Backend authorization applies to protected data operations. |
| Climate thresholds and alerts | Implemented in code | Threshold and alert APIs, persisted alert state, client display, and admin acknowledgement controls exist. Verify latest deployment and browser refresh behavior before demo. |
| Human-approved climate actions | Implemented in code | Policy-bounded, simulated actuator workflow with ADMIN decision, MQTT command/ack bridge, audit, expiry, and kill switch. Verify end-to-end in the target environment. |
| Assistant and MCP | Implemented in code | Provider configuration is required for live model responses; mock mode is the default standalone mode for offline use. Provider errors do not silently fall back to mock. Tools are user-scoped. |
| RAG | Implemented with bounded corpus | Embeddings are optional; keyword fallback is available. Vector storage is in-memory. |
| Qdrant | Not integrated | Add only if persistent/shared vector storage is a project or rubric requirement. |
| LLMOps | Implemented in code and CI | Versioned prompts, run metrics, feedback, deterministic evaluation, and optional manual live evaluation. Confirm provider setup for live behavior. |
| MongoDB CRUD | Domain operations implemented | Demonstrate only the operations exposed by current APIs; this is not a claim that every collection has a public CRUD interface. |
| Production deployment | Documented and previously accepted | See [production operations and dated acceptance evidence](deployment/production/README.md). Confirm current deployed commit/health independently. |
| SSL Labs A+ | Not asserted here | TLS configuration and historical TLS checks are documented; capture a fresh external grade before claiming A+. |

## Repository layout

```text
SMART-MUSEUM/
├── .github/workflows/       CI, frontend/middleware checks, LLM evaluation, protected CD
├── gateway-agent/           Python BME280 gateway and simulator
├── mosquitto/               MQTT broker, TLS, accounts, and ACLs
├── node-red/                Telemetry, discovery, retry, and command bridge flows
├── middleware/
│   ├── contracts/           Shared service contracts
│   ├── core/                Museum domain, climate, control, and persistence
│   ├── iam/                 Authentication and identity
│   ├── api/                 REST API, assistant, MCP, and guide corpus
│   └── config/              Environment examples (no live secrets)
├── pwa-client/              Client conservation PWA
├── pwa-admin/               Admin and operations PWA
├── contracts/               OpenAPI contract
├── postman/                 API request collection
├── deployment/              Local setup, AWS, CI release, TLS, backups, recovery
└── DOCS/                    Architecture, feature guidance, audits, handoffs
```

## Getting started

### Prerequisites

- Java 21 JDK and Maven
- Node.js and npm
- Docker Desktop with Compose for local MongoDB and optional IoT services
- WildFly 42 for a full local backend deployment
- Python for the gateway; Raspberry Pi hardware is optional for simulation
- mkcert/OpenSSL for the documented local HTTPS workflow

### Full local development

Use the isolated development MongoDB sandbox. Do not point local scripts at production data.

```powershell
docker compose -f middleware/docker-compose.m2-sandbox.yml up -d
.\deployment\initialize-dev-environment.ps1 -CreateBootstrapAdmin
.\deployment\prepare-local-https.ps1
.\deployment\build-all.ps1
```

Follow [`deployment/README.md`](deployment/README.md) for WildFly host/port setup, starting services, and deploying the five WARs. The initializer creates local ignored configuration and prompts for credentials; keep all generated secrets out of Git.

### Develop a PWA independently

```powershell
Push-Location pwa-client
npm ci
npm run dev
Pop-Location
```

For the admin UI, use `pwa-admin` in place of `pwa-client`. Standalone development uses mock data. To connect to an API, set the documented public API URL and data mode; never put credentials or provider keys in `VITE_*` variables.

### Run the simulator and messaging services

Configure ignored gateway settings and service credentials using [`gateway-agent/README.md`](gateway-agent/README.md), [`node-red/README.md`](node-red/README.md), and [`mosquitto/README.md`](mosquitto/README.md). The complete path requires a running API and a matching ingestion service token. Simulated devices retain the `simulated` provenance label.

### Configure the assistant

Provider configuration is server-side. See [`DOCS/AI_MCP.md`](DOCS/AI_MCP.md) and `middleware/config/*.env.example` for supported modes, model/embedding settings, MCP URL, and operational settings. `AI_MODE=mock` works without a provider and is appropriate for offline development or a demo fallback. A live provider requires valid environment configuration and protected credentials; do not commit keys.

## Build, tests, and delivery

The repository includes focused suites for middleware, both PWAs, the gateway, Node-RED, MongoDB integration stores, and deployment scripts. CI runs the checks from GitHub-hosted environments. **This README update does not imply that the current source was built or tested locally.**

From a configured development machine, the combined local build/test script is:

```powershell
.\deployment\build-all.ps1
```

Individual suite commands and runtime acceptance procedures are in [`deployment/README.md`](deployment/README.md). The CI release workflow builds the five WAR artifacts with a commit-bound manifest and checksums. The production CD workflow is manual and requires a successful CI push build on `main`, explicit deployment confirmation, and the protected production environment approval.

## Deployment and operations

Production setup, public endpoints, AWS provisioning, WildFly edge/TLS configuration, certificate renewal, backup/restore, health checks, and recovery steps are documented in [`deployment/production/README.md`](deployment/production/README.md). Dated acceptance evidence is available under [`DOCS/deployment/`](DOCS/deployment/); read the report date and deployed commit when using it as evidence. Production credentials and provider keys are managed outside the repository.

## Security model

- Short-lived user JWTs; role-based access for `ADMIN` and `CLIENT`; zone-level checks for client data.
- Separate ingestion and internal-service credentials; no client-facing database or internal-service access.
- BCrypt password hashing and server-side provider credentials.
- Device approval before ingestion is trusted; explicit `real`/`simulated` source provenance.
- MCP request/origin/size bounds, user-scoped tools, result limits, and redacted audit records. The climate-action request tool can create a bounded proposal; approval and execution remain outside the model.
- Human approval and policy validation for control proposals; bounded commands, expiry, acknowledgements, and kill-switch support.
- Production scripts configure HTTPS/TLS, security headers, constrained listener exposure, and certificate renewal. Verify the live endpoint and current SSL Labs rating before making a grade claim.

## Known boundaries

- Production readings recorded in the available acceptance report came from a simulator; do not label them as real BME280 measurements.
- Device MQTT status topics exist, but complete backend ingestion/availability status should be verified before relying on dashboard freshness.
- RAG currently has a small approved guide corpus and an in-memory vector index; it is neither Qdrant-backed nor intended as a general conservation knowledge base.
- Live model behavior depends on provider configuration. Mock mode is a separate explicit operating mode; provider errors do not silently become live model responses.
- The simulated HVAC workflow demonstrates controlled decision-making, not a deployed physical climate-control system. Command dispatch is disabled by default (`CONTROL_ENABLED=false`) and restricted to simulated actuators by default.
- The Admin UI does not expose a live account-list endpoint.
- Production acceptance documents describe the state observed on their recorded dates. Confirm current AWS state, CI run, and deployed release before a presentation.

## Documentation index

| Guide | What it covers |
|---|---|
| [Architecture and project context](DOCS/PROJECT_ARCHITECTURE_AND_CONTEXT.md) | System structure, boundaries, roles, and subsystem context. |
| [AI, MCP, and RAG](DOCS/AI_MCP.md) | Assistant operation, tools, provider setup, guide retrieval, and limitations. |
| [Climate monitoring and HITL control](DOCS/CLIMATE_AGENT_HITL.md) | Alert rules, proposal state machine, policy bounds, MQTT command contract, kill switch, and security analysis. |
| [LLMOps](DOCS/LLMOPS.md) | Prompt registry, run tracing and privacy, metrics, feedback, evaluation dataset, CI gate, and live evaluation. |
| [RAG validation report](DOCS/RAG_TEST_REPORT.md) | Retrieval validation evidence. |
| [Client PWA](DOCS/pwa-client.md) | Client UI and integration behavior. |
| [Admin PWA](DOCS/ADMIN_PWA.md) | Admin UI, APIs, and mock/live behavior. |
| [IoT audit](DOCS/P1_IOT_AUDIT.md) | Gateway, Node-RED, broker, test evidence, and hardware caveats. |
| [IoT scenarios and end-to-end walkthrough](DOCS/evidence/iot-scenarios-and-e2e.md) | Simulator scenarios, telemetry tracing, sandbox inspection, alert/recovery flow, and safe CRUD scope. |
| [IoT demo operator card](DOCS/evidence/iot-demo-operator-card.md) | Short presentation runbook and fallback steps. |
| [IoT verification evidence](DOCS/evidence/iot-e2e-evidence.md) | Checks completed locally and end-to-end environment limits. |
| [OpenAPI contract](contracts/openapi.yaml) | API request/response contract. |
| [Local deployment](deployment/README.md) | Development environment and local deployment workflow. |
| [Production operations](deployment/production/README.md) | AWS setup, release, TLS, recovery, and operations. |
| [Production acceptance reports](DOCS/deployment/) | Dated deployment and runtime evidence. |

---

<p align="center"><sub>Smart Museum · Reliable observations, responsible decisions, accountable control.</sub></p>
