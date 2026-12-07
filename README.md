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
| **Assistant** | Optional LangChain4j assistant, MCP tools, and RAG over approved Markdown guides. |
| **Environments** | Isolated local development and a documented AWS production deployment. |

## How the system fits together

```mermaid
flowchart LR
    SENSOR["BME280 or simulator"] -->|"I2C / generated readings"| AGENT["gateway-agent<br/>Python"]
    AGENT -->|"MQTT QoS 1"| BROKER["Mosquitto"]
    BROKER -->|"telemetry and Thing Description"| FLOW["Node-RED<br/>validate, label, retry"]
    FLOW -->|"HTTP + service token"| API["API WAR<br/>/api"]

    CLIENT["Client PWA"] <-->|"HTTPS + user JWT"| API
    ADMIN["Admin PWA"] <-->|"HTTPS + ADMIN JWT"| API

    API <-->|"authenticated internal HTTP"| IAM["IAM WAR<br/>users, JWT, access"]
    API <-->|"authenticated internal HTTP"| CORE["CORE WAR<br/>museum rules and data"]
    CORE --> DB[("MongoDB<br/>zones, devices, measurements, things")]
    IAM --> DB

    CLIENT -->|"POST /api/ai/chat"| ASSISTANT["AiChatService"]
    ASSISTANT -->|"retrieved guide context"| RAG["GuidanceIndex<br/>RAG"]
    ASSISTANT <-->|"MCP Streamable HTTP + same user JWT"| MCP["MCP endpoint<br/>/api/mcp"]
    MCP --> TOOLS["Read-only museum tools"]
    TOOLS --> CORE
    TOOLS --> RAG
    ASSISTANT <-->|"configured provider"| LLM["Chat model<br/>Ollama, OpenAI-compatible, or Gemini"]
    RAG --> GUIDES["Approved Markdown guides"]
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

The overview shows the main connections. These sequence diagrams expand the three paths most often discussed: telemetry ingestion, signed-in data access, and an assistant question.

#### 1. Telemetry ingestion

```mermaid
sequenceDiagram
    autonumber
    participant G as Gateway agent
    participant MQTT as Mosquitto
    participant NR as Node-RED
    participant API as API WAR
    participant CORE as CORE WAR
    participant DB as MongoDB

    G->>MQTT: Publish telemetry (QoS 1)
    MQTT-->>NR: Deliver topic and payload
    NR->>NR: Validate fields and topic; label real or simulated
    alt Invalid message
        NR->>NR: Record rejection; do not forward
    else Valid message
        NR->>API: POST /api/ingest/measurements + service token
        API->>CORE: Forward over authenticated internal HTTP
        CORE->>CORE: Validate schema, device, range, approval, and Thing Description
        alt Rejected by validation
            CORE-->>API: Validation error
            API-->>NR: Permanent rejection response
            NR->>NR: Log rejection
        else Valid measurement
            CORE->>DB: Insert by measurementId
            alt New measurement
                DB-->>CORE: Inserted
                CORE-->>API: Accepted (202)
            else Duplicate measurementId
                DB-->>CORE: Already exists
                CORE-->>API: Idempotent duplicate (200)
            end
            API-->>NR: Success
        end
        opt Network error or server error
            NR->>NR: Retry with the same measurementId and backoff
        end
    end
```

#### 2. Sign-in and authorized dashboard data

```mermaid
sequenceDiagram
    autonumber
    actor Staff as Museum staff
    participant PWA as Client or Admin PWA
    participant API as API WAR
    participant IAM as IAM WAR
    participant CORE as CORE WAR
    participant DB as MongoDB

    Staff->>PWA: Enter sign-in details
    PWA->>API: POST /api/auth/login
    API->>IAM: Validate credentials and account
    IAM->>DB: Read account and password hash
    DB-->>IAM: Account record
    IAM-->>API: Authenticated identity, role, and permissions
    API-->>PWA: Access JWT and user profile

    Staff->>PWA: Open an authorized zone
    PWA->>API: GET /api/measurements/latest + Bearer JWT
    API->>IAM: Revalidate JWT and current account
    IAM-->>API: Authenticated user and role
    API->>API: Enforce role and zone permissions
    API->>CORE: Request permitted measurements
    CORE->>DB: Read measurement records
    DB-->>CORE: Measurements
    CORE-->>API: Authorized result
    API-->>PWA: JSON response
    PWA-->>Staff: Render readings and freshness
```

The browser never connects directly to IAM, CORE, or MongoDB. Authorization is enforced by the backend on each protected request, not by hiding controls in the UI.

#### 3. Assistant question, RAG, and optional MCP tool call

```mermaid
sequenceDiagram
    autonumber
    actor Staff as Signed-in staff
    participant PWA as Client PWA
    participant CHAT as AiChatResource / AiChatService
    participant INDEX as GuidanceIndex
    participant EMB as Embedding provider
    participant LLM as Chat model
    participant MCP as MCP endpoint /api/mcp
    participant TOOLS as MuseumTools
    participant CORE as CORE data services

    Staff->>PWA: Ask a conservation question
    PWA->>CHAT: POST /api/ai/chat + user JWT
    CHAT->>INDEX: Search approved guide chunks
    opt Embeddings configured and available
        INDEX->>EMB: Embed guides on first search, then the query
        EMB-->>INDEX: Vectors
        INDEX->>INDEX: Similarity search in in-memory store
    end
    opt No vector results or embeddings unavailable
        INDEX->>INDEX: Accent-insensitive keyword fallback
    end
    INDEX-->>CHAT: Ranked excerpts with titles and references
    CHAT->>LLM: User question plus retrieved context

    opt Model requests a museum tool
        LLM-->>CHAT: Tool request
        CHAT->>MCP: tools/call + forwarded user JWT
        MCP->>TOOLS: Validate and execute read-only tool
        opt Tool needs live museum data
            TOOLS->>CORE: Read authorized zones, devices, or measurements
            CORE-->>TOOLS: Museum data
        end
        TOOLS-->>MCP: Tool result
        MCP-->>CHAT: MCP result
        CHAT->>LLM: Continue with tool result
    end

    LLM-->>CHAT: Answer
    CHAT-->>PWA: Answer, used tools, and source references
    PWA-->>Staff: Display answer and citations
```

The initial guide retrieval is performed by the API before the model response. MCP tool calls are optional and remain read-only; the same user's JWT is forwarded so each call uses that user's permissions.

#### 4. Device discovery and approval

```mermaid
flowchart LR
    A["Gateway publishes<br/>Thing Description"] --> B["Node-RED validates<br/>announcement"]
    B --> C["POST /api/things<br/>service token"]
    C --> D["CORE registers device<br/>as pending"]
    D --> E{"ADMIN reviews<br/>device and description"}
    E -->|"Approve"| F["Device becomes active"]
    E -->|"Reject"| G["Device becomes rejected"]
    F --> H["Measurements may enter<br/>the validation chain"]
    G --> I["Measurements are refused"]
```

## Project components

| Component | Location | Responsibility |
|---|---|---|
| **Gateway agent** | [`gateway-agent/`](gateway-agent/) | Python service for reading a BME280 or generating simulated readings; publishes telemetry, device status, and Thing Descriptions. |
| **MQTT broker** | [`mosquitto/`](mosquitto/) | Carries device telemetry and announcements using MQTT. |
| **Integration flow** | [`node-red/`](node-red/) | Validates inbound messages, assigns provenance, forwards them to the API, retries transient failures, and logs rejected messages. |
| **Shared contracts** | [`middleware/contracts/`](middleware/contracts/) | Shared request/response types used by the separately deployed Java applications. |
| **Public API** | [`middleware/api/`](middleware/api/) | REST endpoints, authentication bridge, ingestion, assistant, MCP server, and HTTP clients for CORE and IAM. |
| **Identity and access** | [`middleware/iam/`](middleware/iam/) | User accounts, password hashing, JWT issue/validation, roles, and zone permissions. |
| **Museum core** | [`middleware/core/`](middleware/core/) | Museum business rules, measurement validation, device discovery, Thing Descriptions, zones, and persistence. |
| **Client PWA** | [`pwa-client/`](pwa-client/) | CLIENT-facing conservation dashboard, readings, history, and assistant panel. |
| **Admin PWA** | [`pwa-admin/`](pwa-admin/) | ADMIN-facing device approval, zone/location management, and CLIENT account creation. |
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
| `POST /api/ingest/measurements`, `POST /api/things` | Ingestion service token | Device data and Thing Description ingestion; not browser endpoints. |

All MCP tools are read-only: `listMyZones`, `getLatestMeasurements`, `getHistoricalMeasurements`, `getDeviceStatus`, and `searchApprovedGuidance`. Authorization is checked server-side; an AI model cannot grant itself access to another zone.

### Application URLs

**Production**

- Client PWA: <https://client.smartmuseum-iot.me/>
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

- Java 25 and Maven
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
- MCP tools are read-only, scoped to the authenticated user, bounded in request/result size, and audited. The AI provider key is server-side configuration.
- Development and production databases/configuration are separate. Use the isolated DEV MongoDB sandbox for local testing.

## Current scope and known limitations

- Real BME280 hardware is supported by the gateway, but deployed demonstration readings may be simulated; provenance is represented explicitly.
- The MQTT device-status topic is published, but middleware status ingestion is not yet connected.
- Alerts and threshold-triggered notifications are not implemented; the Client alerts panel is a placeholder.
- The Admin user-list and threshold pages are not backed by endpoints.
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
- [RAG test report](DOCS/RAG_TEST_REPORT.md)
- [Client PWA guide](DOCS/pwa-client.md)
- [Admin PWA guide](DOCS/ADMIN_PWA.md)
- [Local deployment guide](deployment/README.md)
- [Production deployment guide](deployment/production/README.md)
- [OpenAPI contract](contracts/openapi.yaml)
- [Attribution](ATTRIBUTION.md)
