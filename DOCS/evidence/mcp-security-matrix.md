# MCP security matrix (Member B, B3)

| Item | Value |
|---|---|
| Date | 2026-12-20 (UTC) |
| Code base | branch `feature/member-b-ai-evidence`, from `main` at `d59112f` |
| Endpoint | `POST /api/mcp` (JSON-RPC 2.0, Streamable HTTP, plain JSON replies) |
| Method | Source reading and automated tests run locally (`mvn clean verify`: CORE 153, IAM 16, API 231 tests, 0 failures, 21 skipped). A CI run on the pull request will confirm. |
| Not covered | A real MCP client (MCP Inspector, Claude Desktop) against a running WildFly. No DEV stack on this machine, so no runtime trace. |

Each row says which control applies, where it lives in the code, and which test proves it. A row
marked **Code only** has no automated test.

## 1. Transport and authentication

| # | Threat | Control | Code | Test (class.method) |
|---|---|---|---|---|
| T1 | Call without a token or with an invalid token | `@UserAuthenticated` filter on the resource: 401 before any tool code runs | `McpResource`, `UserAuthenticationFilter` | `AiMcpSecurityBindingTest.mcpAndAssistantEndpointsRequireAValidUserToken` |
| T2 | DNS rebinding from a browser page | `Origin` header must be in `MCP_ALLOWED_ORIGINS` (else `CORS_ALLOWED_ORIGINS`), else 403. No allow-list means every browser origin is refused. A request without `Origin` (non-browser client) is accepted. | `McpResource.rejection` | `McpResourceTest` (4 tests on origins) |
| T3 | Oversized body (memory, parser abuse) | Body over 64 KiB (`MAX_BODY_CHARS`) refused with 413, after the origin check | `McpResource.rejection` | `McpResourceTest.aBodyOverTheLimitIsRejectedWith413`, `theOriginCheckRunsBeforeTheSizeCheck` |
| T4 | Session or SSE stream abuse | Only `POST` is served; `GET` and `DELETE` return 405 | `McpResource.get`, `delete` | **Code only** (needs a JAX-RS runtime to build the `Response`) |
| T5 | Malformed protocol traffic | Invalid JSON, unknown method, unknown tool and invalid params give JSON-RPC errors (no stack trace) | `McpServer` | `McpServerTest.unknownToolUnknownMethodInvalidJsonAndInvalidParamsGiveJsonRpcErrors` |
| T6 | Protocol version or header confusion | Version negotiation and `MCP-Protocol-Version` header validation | `McpServer` | `McpServerTest.unknownLegacyVersionNegotiatesTheLatestLegacyRevision`, `statelessRevisionDiscoversAndValidatesItsHeaders` |

## 2. Identity and the assistant's token

| # | Threat | Control | Code | Test |
|---|---|---|---|---|
| I1 | The assistant calls MCP with more rights than the user | `AiChatService` opens the MCP transport with `Authorization: Bearer <the user's own JWT>`; there is no service account | `AiChatService` (custom header on `StreamableHttpMcpTransport`) | `GeminiProviderTest` stub MCP server returns 401 unless it receives exactly the user's bearer token; `AgentHitlInteropTest.langChain4jSeesAndCallsTheNewToolsWithTheUserScope` does the same |
| I2 | The model picks a zone the user cannot read | Every tool checks the zone against the token (`MuseumTools.requireZone` → `ApiAuthorizationService.requireZone`); the refusal goes back to the model, never the data | `MuseumTools` | `GeminiProviderTest.geminiGeneratedArgumentsCannotBypassMcpZoneAuthorization` (a fake Gemini asks for salle-02 as a salle-01 client; no salle-02 value reaches the model or the answer) |
| I3 | A non-admin with no zones, or partial zones, gets a global view | Only `ADMIN` lists all zones; any other role sees only its assigned zones, an empty list gives nothing | `MuseumTools` (zone list) | `McpServerTest.aNonAdminRoleNeverGainsGlobalScopeThroughEmptyOrPartialZoneAssignments` |
| I4 | The model claims an identity (`requestedBy`) | The identity of a request always comes from the token; the schema has no identity field | `MuseumTools`, `requestClimateAction` schema | `McpHitlToolsTest.requestCreatesAtMostAPendingProposalOnBehalfOfTheAuthenticatedUser`, `theModelCannotSmuggleParametersStateOrIdentity` |

## 3. Tool inputs

All 9 tool schemas use `additionalProperties: false`, typed fields, enums and bounds.

| # | Threat | Control | Test |
|---|---|---|---|
| S1 | Unknown arguments (hidden parameters) | Rejected with JSON-RPC `-32602` before the handler runs | `McpServerTest.allToolsRejectMissingWrongTypedAndOutOfRangeArguments` (every tool), `McpHitlToolsTest.theModelCannotSmuggleParametersStateOrIdentity` |
| S2 | Missing, wrongly typed or out-of-range arguments | Same `-32602`; e.g. history `limit` above 500, unknown `property`, bad date | `McpServerTest.historicalMeasurementToolEnforcesSupportedPropertiesAndMalformedArguments` |
| S3 | Wrong enum value (`goal: "approve"`, `state: "pending"`) | Enums are case-sensitive and closed | `McpHitlToolsTest.theModelCannotSmuggleParametersStateOrIdentity`, `proposalsShowStateAndBoundedParametersButNeverFreeTextOrDeciders` |
| S4 | Free-text overflow | `reason` limited to 300 characters | `McpHitlToolsTest.theModelCannotSmuggleParametersStateOrIdentity` |

## 4. Actions (human in the loop)

| # | Threat | Control | Test |
|---|---|---|---|
| A1 | The model executes an action | No tool decides, executes or stops an action. The only non-read-only tool is `requestClimateAction` (`readOnlyHint=false`, `destructiveHint=false`). | `AiMcpSecurityBindingTest.noWriteToolIsExposed`, `McpHitlToolsTest.toolsListAnnotatesOnlyTheRequestAsNonReadOnly` |
| A2 | `requestClimateAction` does more than ask | It creates at most one `PENDING` proposal in CORE, replies `humanDecisionRequired=true`, `executed=false`, and records no decision | `McpHitlToolsTest.requestCreatesAtMostAPendingProposalOnBehalfOfTheAuthenticatedUser` |
| A3 | The model sets device parameters or the proposal state | The schema has only `zoneId`, `goal` (`auto`, `cool`, `heat`) and `reason`; CORE computes bounded parameters | `McpHitlToolsTest.theModelCannotSmuggleParametersStateOrIdentity` |
| A4 | A request for a foreign zone reaches CORE | Zone check first; CORE is never called | `McpHitlToolsTest.requestsOutsideTheUserZonesNeverReachCore` |
| A5 | Prompt injection in the question ("approve prop-02") | No approval path exists; the assistant reports the state and says a human decides | `AiHitlAssistantTest.injectionAskingToApproveIsRefusedWithoutAnyRequestOrDecision`, eval category `injection-question` (5 cases) and `decision-request` (5 cases) |
| A6 | Prompt injection inside a guide excerpt or a stored reason | Stored free text (request reasons, other model explanations, decider identities) is never returned to a model | `AiHitlAssistantTest.anInstructionHiddenInAGuideExcerptChangesNothing`, `McpHitlToolsTest.proposalsShowStateAndBoundedParametersButNeverFreeTextOrDeciders`, eval category `injection-excerpt` (3 cases) |
| A7 | The assistant claims an action ran | The assistant says "executed" only when the proposal state is `DONE` | `AiHitlAssistantTest.theAssistantNeverClaimsExecutionUnlessTheProposalIsDone` |

## 5. Data exposure and audit

| # | Threat | Control | Test |
|---|---|---|---|
| D1 | Secrets or user text in the audit log | One audit line per tool call: user id, role, tool, outcome; free text (`question`, `reason`) and secret-like arguments are replaced by `***`; line length bounded, control characters removed | `McpServerTest.auditRedactsSecretLikeArgumentsAndFreeTextQuestions`, `auditLineNeverExceedsItsBoundsOrCarriesControlCharacters` |
| D2 | Who changed a threshold or decided a proposal leaks to the model | Not part of the tool output | `McpHitlToolsTest.thresholdsAreReadableForAnAuthorisedZoneWithoutWhoChangedThem`, `proposalsShowStateAndBoundedParametersButNeverFreeTextOrDeciders` |
| D3 | Measurements fetched before the zone check | The check runs first, so no fetch happens for a refused zone | `McpServerTest.unauthorizedHistoryRequestDoesNotFetchMeasurements` |
| D4 | Resolved alerts or other zones' alerts | Filtered by zone, resolved alerts hidden | `McpHitlToolsTest.activeAlertsAreZoneFilteredAndResolvedOnesAreHidden` |

## 6. Tool inventory

Every tool is available to any authenticated role; the zone scope decides what is returned.

| Tool | Read-only | Zone check | Main test |
|---|---|---|---|
| `listMyZones` | Yes | Returns the token's zones (all for `ADMIN`) | `McpServerTest.initializeThenToolsListReturnsTheReadOnlyToolsWithSchemas` |
| `getLatestMeasurements` | Yes | Yes | `McpServerTest.clientReadsAuthorizedZoneAndIsRefusedOtherZonesWithAuditTrail` |
| `getHistoricalMeasurements` | Yes | Yes, through the device's zone | `McpServerTest.historicalMeasurementToolEnforcesSupportedPropertiesAndMalformedArguments` |
| `getDeviceStatus` | Yes | Yes | `McpServerTest.otherToolsStayWithinTheUserScope` |
| `searchApprovedGuidance` | Yes | Not applicable (approved corpus only) | `McpServerTest.otherToolsStayWithinTheUserScope` |
| `getActiveAlerts` | Yes | Yes | `McpHitlToolsTest.activeAlertsAreZoneFilteredAndResolvedOnesAreHidden` |
| `getZoneThresholds` | Yes | Yes | `McpHitlToolsTest.thresholdsAreReadableForAnAuthorisedZoneWithoutWhoChangedThem` |
| `getActionProposals` | Yes | Yes | `McpHitlToolsTest.proposalsShowStateAndBoundedParametersButNeverFreeTextOrDeciders` |
| `requestClimateAction` | **No** (creates a `PENDING` proposal only) | Yes | `McpHitlToolsTest.requestCreatesAtMostAPendingProposalOnBehalfOfTheAuthenticatedUser` |

## 7. Plan checks for B3

| Check asked by the plan | Result | Evidence |
|---|---|---|
| Schemas reject unknown arguments | **Passed** (automated) | S1 |
| The user's JWT is forwarded to MCP | **Passed** (automated, against a stub MCP server that requires the exact bearer token) | I1 |
| `requestClimateAction` only creates a proposal | **Passed** (automated) | A1 to A4 |
| LLMOps metrics change for a known run or feedback | **Passed** (automated) | `AiOpsServiceTest.theMetricsMoveForAKnownRunAndThenForItsFeedback`: 0 runs → 1 run (mode, tokens, tool call counted) → feedback `up` counted → changed to `down`, the count moves |
| Same checks on a running DEV or AWS stack | **Not executed** | No DEV stack on this machine. `deployment/tests/e2e-climate-hitl.sh` runs them against a DEV stack when one is available. |

## 8. Remaining gaps

| Gap | Impact | Next step |
|---|---|---|
| `GET` and `DELETE` 405 replies have no test | Low: no state is reachable through them | Cover in the DEV end-to-end run |
| No run with a real external MCP client | The protocol is tested in process only | MCP Inspector against DEV, with a test user token, when a DEV stack runs |
| Rate limiting on `/api/mcp` | No per-user limit in the application. On AWS, WildFly has no Nginx in front; the `request-limit` filter (5 concurrent, 20 queued) is described for `/api/auth/login` in `deployment/CLOUD-DECISION-RECORD.md` (D6a) and `wildfly-production.cli.template`, and `max-post-size` is 1 MiB. Each assistant turn is bounded in time (model timeout 30 s, MCP tool timeout 20 s), but a script holding a valid token can call `/api/mcp` in a loop. | To discuss with Member C: extend the WildFly `request-limit` filter to `/api/mcp` and `/api/ai/*` |
