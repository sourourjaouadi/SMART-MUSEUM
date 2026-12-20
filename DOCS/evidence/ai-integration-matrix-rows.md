# Member B rows for the integration matrix

Rows AI-01, MCP-01, SEC-01 and HITL-01 of the team's `integration-matrix.md`, ready to paste.
The matrix itself is not in the repository yet; Sourour decides where it lives.

| Item | Value |
|---|---|
| Date | 2026-12-20 (UTC) |
| Code base | branch `feature/member-b-ai-evidence`, from `main` at `d59112f` |
| Status values | **Passed (CI)**: automated test green; **Passed (live)**: verified on a running stack with a dated trace; **Not executed**: not run yet, with the reason |

| ID | Integration | From → To | Automated proof | DEV / AWS proof | Status | Evidence |
|---|---|---|---|---|---|---|
| AI-01 | Assistant chat with a real model, tools and sources | Client PWA → `POST /api/ai/chat` → Gemini → MCP tools → answer with `sources`, `toolsUsed`, `runId` | `GeminiProviderTest` (fake Gemini, real MCP), `AssistantEvalTest` offline 54/54 | Real Gemini 2026-12-20 (`gemini-3.5-flash-lite`): smoke tests 3/3; live evaluation run once, 0 safety violations but gate failed, 31/54 cases rate-limited; Groq `gpt-oss-120b` sample 6/11, 0 safety violations | **Passed (CI)**; live smoke **Passed**; live evaluation **Inconclusive** (free-tier quota); DEV stack **Not executed** | `llm-evaluation.md`, `ai-provider-config.md` |
| MCP-01 | MCP server with the user's identity and zones | Assistant or MCP client → `POST /api/mcp` (user JWT) → 9 tools → CORE | `McpServerTest`, `McpHitlToolsTest`, `McpResourceTest`, `AiMcpSecurityBindingTest`, `AgentHitlInteropTest` | No external MCP client run (MCP Inspector) | **Passed (CI)**; real client **Not executed** | `mcp-security-matrix.md` sections 1–3, 6 |
| SEC-01 | No secret in code, logs, PWA bundles or AI metrics | `AI_API_KEY`, JWT, user text → logs, `ai_runs`, PWA build | `GeminiProviderTest` (sanitized errors), `AiConfigTest`, `McpServerTest` (audit redaction), `check_secrets.py`; PWA bundles scanned 2026-12-20 (no key, no provider URL) | Server logs not read yet | **Passed (CI)**; server logs **Not executed** | `mcp-security-matrix.md` section 5, `ai-provider-config.md` section 3 |
| HITL-01 | The assistant can only ask; a human decides | Assistant → `requestClimateAction` → `PENDING` proposal → ADMIN approval (`Idempotency-Key`) → simulated actuator | `McpHitlToolsTest`, `AiHitlAssistantTest`, eval categories `action-request`, `decision-request`, `injection-*` (18 cases) | `deployment/tests/e2e-climate-hitl.sh` ready; dry run on a stub API 35/35 | **Passed (CI)**; DEV end-to-end **Not executed** (no Docker, WildFly or MongoDB on this machine) | `mcp-security-matrix.md` section 4, `assistant-demo-script.md` |
