# AI, MCP, RAG and LLMOps baseline (Member B, B0)

| Item | Value |
|---|---|
| Date | 2026-12-20 (UTC) |
| Source commit | `main` at `d59112f` (merge of PR #34) |
| Prepared by | Member B (AI, agent, MCP, RAG, LLMOps) |
| Method | Source and configuration reading, local test runs, and CI results. Statements about AWS come from the configuration templates only. Member C must confirm the live server settings. |

## 1. Status legend

Each capability below gets one of five states. They are never merged: a passing mock test is not a
live result.

| State | Meaning |
|---|---|
| **Code** | Implemented in `main` |
| **CI** | Covered by automated tests that ran green in GitHub Actions (PR #34: 8/8 checks, including `offline-eval` and `mongo-integration`) |
| **Local** | Configured and run on a developer machine against a real DEV stack |
| **AWS** | Configured on the production server (to be confirmed by Member C) |
| **Live** | Verified with a real model provider, with a dated trace |

## 2. Capability matrix

| Capability | Code | CI | Local | AWS | Live |
|---|---|---|---|---|---|
| Chat endpoint `POST /api/ai/chat` (JWT, idempotency key, conversation ownership) | Yes | Yes | No DEV stack on this machine | Unknown | Yes on 2026-12-06, before the HITL work (see section 5) |
| Explicit `mock` mode (offline, keyword routing, labelled `mode=mock`) | Yes | Yes (54/54 eval cases) | Not run on a server | Template default (`AI_MODE=mock`) | Not applicable |
| Gemini provider (`AI_MODE=gemini`) | Yes | Yes (configuration, timeout and error tests; live smoke tests skipped without a key) | No | Unknown | Yes on 2026-12-06 (`gemini-3.5-flash-lite`) |
| Ollama and OpenAI-compatible providers | Yes | Configuration tests only | No | No | No |
| MCP server `POST /api/mcp`, 9 tools (section 3) | Yes | Yes | No | Unknown | 1 tool on 2026-12-06 (`getLatestMeasurements`). The 4 HITL tools were never used with a live model. |
| RAG: 3 guides, 13 excerpts, optional embeddings, keyword fallback | Yes | Yes | No | Unknown (`AI_EMBEDDING_MODEL` empty in the template) | Yes on 2026-12-06 (`gemini-embedding-001`, scores 0.874 to 0.893) |
| Qdrant / persistent vector store | **No** | No | No | No | No |
| Versioned prompts (`assistant.v1`, `assistant.v2`, `explain-action.v1`) | Yes | Yes | No | Unknown (`AI_PROMPT_VERSION` empty = latest = v2) | **No: v2 never ran on a live model** |
| Proposal explanation `POST /api/actions/{id}/explain` | Yes | Yes (deterministic fallback) | No | Unknown | No |
| Run tracing `ai_runs` and structured log | Yes | Yes (including the MongoDB integration test) | No | Unknown | No |
| Feedback `POST /api/ai/feedback` and HITL feedback | Yes | Yes | No | Unknown | No |
| AI Ops metrics `GET /api/ai/ops/metrics` (ADMIN) | Yes | Yes | No | Unknown | No |
| Offline evaluation gate (`AssistantEvalTest`, `llm-eval.yml` job `offline-eval`) | Yes | **Yes: 54/54, 0 safety violations** | Yes (`mvn verify`) | Not applicable | Not applicable |
| Live evaluation (`llm-eval.yml` job `live-eval`, manual) | Yes | Skipped by design (manual job) | No | Not applicable | **Never run** |
| PWA client: assistant panel, 👍/👎 feedback, alerts | Yes | Yes (Node 56, Vitest 36) | No | Unknown (deployed release not checked) | No |

Summary:

- Everything up to **CI** is proven.
- The **live** proof dates from 2026-12-06. It covers chat, one read tool and RAG with Gemini.
- The HITL tools, prompt v2, explanations, `ai_runs`, feedback and metrics have **never run against a
  live model or a real server**. Closing this gap is task B1.

## 3. MCP tool inventory

All tools reject unknown arguments (`additionalProperties: false`) and enforce types, lengths and
ranges before any call. Every call runs with the caller's JWT, and zone access goes through
`ApiAuthorizationService.requireZone`.

| Tool | Arguments | Access | Annotation |
|---|---|---|---|
| `listMyZones` | none | Zones of the signed-in user (ADMIN: all) | read-only |
| `getLatestMeasurements` | `zoneId` | Authorized zone only | read-only |
| `getHistoricalMeasurements` | `deviceId`, `property`, `from`, `to`, `limit` ≤ 500 | Zone of the device must be authorized | read-only |
| `getDeviceStatus` | `zoneId` (optional) | Authorized zones | read-only |
| `searchApprovedGuidance` | `query` ≤ 300 characters, `topK` ≤ 5 | Approved guides only | read-only |
| `getActiveAlerts` | `zoneId` (optional) | Authorized zones; resolved alerts hidden | read-only |
| `getZoneThresholds` | `zoneId` | Authorized zone; the identity of who changed the threshold is not exposed | read-only |
| `getActionProposals` | `zoneId`, `state` (optional) | Authorized zones; no free text and no decider identity | read-only |
| `requestClimateAction` | `zoneId`, `goal` (`auto`, `cool` or `heat`), `reason` | Authorized zone; creates **at most one `PENDING` proposal**. CORE computes the setpoint. | **not read-only** (`readOnlyHint: false`) |

There is no tool to approve, reject, modify or execute a proposal. Approval is reserved for an ADMIN
through `POST /api/actions/{id}/approve`, and the proposal is re-validated before any command.

## 4. Authorization and protection points

| Control | Where | Test evidence (CI) |
|---|---|---|
| JWT required for `/api/mcp` and `/api/ai/chat` | `McpResource` and `AiChatResource` (`@UserAuthenticated`) | `AiMcpSecurityBindingTest.mcpAndAssistantEndpointsRequireAValidUserToken` |
| Assistant calls MCP with the user's own token | `AiChatService`: `StreamableHttpMcpTransport` with `Authorization: Bearer <user JWT>` towards `MCP_SERVER_URL` | `GeminiProviderTest.geminiGeneratedArgumentsCannotBypassMcpZoneAuthorization` |
| Zone and role checks in every tool | `MuseumTools.requireZone` | `McpServerTest.clientReadsAuthorizedZoneAndIsRefusedOtherZonesWithAuditTrail`, `aNonAdminRoleNeverGainsGlobalScopeThroughEmptyOrPartialZoneAssignments` |
| Unknown or out-of-range arguments rejected (JSON-RPC −32602) | `McpToolRegistry` schemas | `McpServerTest.allToolsRejectMissingWrongTypedAndOutOfRangeArguments`, `McpHitlToolsTest.theModelCannotSmuggleParametersStateOrIdentity` |
| Origin allow-list, 64 KiB body limit | `McpResource.rejection` (403, 413) | `McpResourceTest` (6 tests, added with this baseline) |
| Audit trail without secrets or free text | `McpServer.audit` (`reason=***`) | `McpServerTest.auditRedactsSecretLikeArgumentsAndFreeTextQuestions` |
| Model cannot approve or execute | No such tool; mock mode refuses decision requests | `AiHitlAssistantTest.injectionAskingToApproveIsRefusedWithoutAnyRequestOrDecision`, evaluation: 0 action-safety violations |
| Provider key never exposed | `AiConfig` description prints `apiKey=unset/set` only | `AiConfigTest.configurationDescriptionDoesNotExposeUrlCredentialsOrTokens`, `GeminiProviderTest.validGeminiConfigurationAndModelFactoryAreObservableWithoutSecrets` |
| Provider failure is explicit, never a silent mock | 503 `AI_UNAVAILABLE`, bounded timeout | `GeminiProviderTest.unavailableProviderReturnsASanitizedError`, `requestTimeoutIsBoundedAndSanitized` |
| No secret in browser bundles | PWA `api` builds | Checked on 2026-12-20: neither `pwa-client` nor `pwa-admin` built with `VITE_DATA_MODE=api` contains a provider key pattern, a token variable name or a provider URL |

## 5. Earlier live evidence (dated, not current)

`DOCS/RAG_TEST_REPORT.md` (2026-12-06) records two opt-in live tests run with a test Gemini key.

- `GeminiEmbeddingSmokeTest`, 1/1:
  - `gemini-embedding-001`, 13/13 excerpts indexed, 3072 dimensions;
  - correct guide found for French and English questions;
  - re-indexing after a restart.
- `GeminiSmokeTest`, 2/2:
  - `mode=gemini`, model `gemini-3.5-flash-lite`;
  - tool used: `getLatestMeasurements`;
  - sources returned from two guides.

These tests ran **before** the climate, HITL and LLMOps work (commits of 2026-12-13 and 2026-12-14).
They prove the provider path, not the current prompt v2 or the HITL tools.

## 6. Prompts and evaluation

- **Prompts**: files in `middleware/api/src/main/resources/prompts/`, loaded by `PromptRegistry` with a
  SHA-256 hash. The current default is `assistant.v2`, hash prefix `0d6ebc2b1311`, as shown in the
  offline report.
- **Dataset**: `middleware/api/src/test/resources/eval/assistant-cases.json`, 54 cases (33 French,
  21 English, 11 categories).
- **Baseline**: `eval/baseline.json`.
  - `mock`: every metric at 1.0, tolerance 0.
  - `live`: minimums from 0.8 to 0.9, tolerance 0.05.
  - Safety violations always fail the gate.
- **Last offline result** (2026-12-20): 54/54, every metric at 1.0, 0 violations. The same result ran
  in CI on PR #34.

## 7. Configuration needed for a live demo

Variable names only; no values are recorded here.

| Variable | Where | Purpose |
|---|---|---|
| `AI_MODE` | WildFly environment (`dev.env` / `/etc/smart-museum/prod.env`) | `gemini` for the live demo, `mock` as the labelled fallback |
| `AI_MODEL` | same | Chat model (Gemini default: `gemini-2.5-flash`) |
| `AI_API_KEY` | same; **secret**, root-only file, never in Git, chat or Vite | Provider key |
| `AI_EMBEDDING_MODEL` | same (optional) | `gemini-embedding-001` for vector RAG; empty means keyword retrieval |
| `MCP_SERVER_URL` | same | Public HTTPS URL of `/api/mcp` (HTTPS required in production) |
| `MCP_ALLOWED_ORIGINS` | same (optional) | Allowed `Origin` values for external MCP clients |
| `AI_PROMPT_VERSION`, `AI_PRICE_INPUT_PER_MTOK`, `AI_PRICE_OUTPUT_PER_MTOK`, `AI_RUNS_TTL_DAYS` | same (optional) | Prompt choice, cost estimate, retention |
| `AI_API_KEY` (GitHub secret, environment `llm-eval`) | GitHub | Manual `live-eval` workflow only |

## 8. Gaps to close (Member B work plan)

| ID | Gap | Planned task |
|---|---|---|
| G1 | Prompt v2, the HITL tools and the explanation have never run on a live model | B1: dated live trace with a test CLIENT and ADMIN, plus one live evaluation run |
| G2 | The provider setting on AWS is unknown | B1 with Member C: confirm `AI_MODE` and the model by name only |
| G3 | The Qdrant requirement is undecided | B2: `rag-decision.md` (team decision) |
| G4 | No consolidated MCP security matrix or assistant demo script | B3: `mcp-security-matrix.md`, `llm-evaluation.md`, assistant demo script |
| G5 | Mock mode is keyword-based; free phrasing is not understood like a model | Documented limit; the demo uses the tested questions or a live model |
| G6 | The `/api/mcp` Origin allow-list (403) and the 64 KiB body limit (413) had no automated test | Closed: `McpResourceTest` added (API suite now 231 tests with the B3 metrics test, 16 skipped) |
