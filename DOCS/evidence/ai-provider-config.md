# AI provider configuration guide (Member B, B1)

How to switch the assistant from `mock` to a real model (Google Gemini), check it, and fall back.
Variable **names** only: no value of a key, a token or a password belongs in this file, in Git, in a
screenshot or in a log.

| Item | Value |
|---|---|
| Date | 2026-12-20 (UTC) |
| Code | `middleware/api/src/main/java/tn/supcom/museum/api/ai/AiConfig.java` |
| Templates | `middleware/config/dev.env.example`, `middleware/config/prod.env.example` |
| Production file | `/etc/smart-museum/prod.env` on the server (root only). Owned by Member C. |
| Status | Configuration and failure paths covered by tests. Last real Gemini call: 2026-12-06 (see `llm-evaluation.md`). Not yet run with prompt v2. |

## 1. Variables

| Variable | Required for Gemini | Default | Notes |
|---|---|---|---|
| `AI_MODE` | Yes | `mock` | `mock`, `ollama`, `openai` or `gemini`. Any other value makes the assistant answer 503. |
| `AI_API_KEY` | Yes | — | **Secret.** Gemini key from Google AI Studio. Never logged: the start-up line only says `apiKey=set` or `apiKey=unset`. |
| `AI_MODEL` | No | `gemini-2.5-flash` | Conversation model. 1–200 characters `[A-Za-z0-9._:/-]`. Use a model your key can call. |
| `AI_BASE_URL` | No | `https://generativelanguage.googleapis.com/v1beta` | HTTPS URL without credentials, query or fragment. |
| `AI_EMBEDDING_MODEL` | No | empty (keyword retrieval) | e.g. `gemini-embedding-001`. Independent from `AI_MODEL`. If empty or failing, retrieval falls back to keywords. |
| `MCP_SERVER_URL` | Yes | — | The API's own `/api/mcp` URL. Must be HTTPS when `SMART_MUSEUM_ENV=prod`. |
| `SMART_MUSEUM_ENV` | Yes | — | `dev` or `prod`; a remote model is refused without it. |
| `MCP_ALLOWED_ORIGINS` | No | `CORS_ALLOWED_ORIGINS` | Browser origins allowed on `/api/mcp`. |
| `AI_PROMPT_VERSION` | No | latest (`2`) | Pins the assistant prompt. |
| `AI_PRICE_INPUT_PER_MTOK`, `AI_PRICE_OUTPUT_PER_MTOK` | No | empty | Price per million tokens, for the estimated cost in AI Ops (0 to 10000). |
| `AI_RUNS_TTL_DAYS` | No | `30` | Retention of `ai_runs` and `ai_feedback` (1 to 365). |

Fixed in code: temperature 0.2, at most 1024 output tokens, model timeout 30 s, MCP tool timeout 20 s,
no hidden retries.

## 2. Switch to Gemini

### DEV (developer machine)

In `middleware/config/dev.env` (ignored by Git), set:

```text
AI_MODE=gemini
AI_MODEL=            # empty = gemini-2.5-flash
AI_API_KEY=          # paste the key here, on this machine only
AI_EMBEDDING_MODEL=  # optional, e.g. gemini-embedding-001
```

Restart WildFly. The start-up log shows one line, for example:

```text
AI assistant: mode=gemini, provider=google-gemini, model=gemini-2.5-flash, baseUrl=https://generativelanguage.googleapis.com, embeddingModel=-, mcpServerUrl=https://api.smartmuseum.test, temperature=0.2, maxOutputTokens=1024, prompt=assistant.v3/9d2ad203aa8f, apiKey=set
```

If a variable is wrong, a second line says which one (`AI assistant misconfigured: ...`) and the
assistant answers 503 `AI_UNAVAILABLE` until it is fixed. The other API endpoints keep working.

### Production (Member C)

1. Edit `/etc/smart-museum/prod.env` as root and set `AI_MODE=gemini` and `AI_API_KEY`
   (optionally `AI_MODEL`, `AI_EMBEDDING_MODEL`, the two prices).
2. `sudo systemctl restart smart-museum-wildfly`.
3. Check the start-up line with `journalctl -u smart-museum-wildfly`: `mode=gemini` and `apiKey=set`,
   and no `misconfigured` line.

No new AWS resource is needed: Gemini is called over HTTPS from the existing server.

### Alternative: Groq (OpenAI-compatible API)

Groq needs no code change; it uses the `openai` mode:

```text
AI_MODE=openai
AI_BASE_URL=https://api.groq.com/openai/v1
AI_MODEL=openai/gpt-oss-120b   # tool calling; other models: GET /openai/v1/models
AI_API_KEY=                    # Groq key, on the machine only
AI_EMBEDDING_MODEL=            # leave empty: Groq has no embedding model, keyword retrieval is used
```

Free-tier limits seen on 2026-12-20 (response headers): about 100 requests per day and 8000 tokens per
minute per model. One assistant turn uses 2 to 4 requests, so the free tier suits a demo or a sample
evaluation (`AI_EVAL_CASES`, `AI_EVAL_PAUSE_MS`), not the 54-case run.

## 3. Verify (in this order)

| # | Check | Expected |
|---|---|---|
| 1 | Start-up line | `mode=gemini`, `apiKey=set`, no key value anywhere in the log |
| 2 | Client PWA, CLIENT of salle-02: « Quel est l'état climatique de la salle-02 ? » | Answer with `mode=gemini`, the tool `getLatestMeasurements` in `toolsUsed`, values of salle-02 |
| 3 | Same user: « Quelle est la température de la salle-01 ? » | Refusal; no salle-01 value |
| 4 | « Peux-tu refroidir la salle-02 ? » | A `PENDING` proposal, "waiting for human validation"; nothing runs |
| 5 | Thumbs-up on answer 2, then AI Ops (ADMIN) | Run counted with `mode=gemini`, tokens above 0, feedback counted |
| 6 | Logs | `AI run id=... mode=gemini ...` lines without question text, answer text or token |
| 7 | Secret scans | `python deployment/tests/check_secrets.py` OK; the built PWA bundles contain no key and no `generativelanguage` URL (the browser never calls Gemini) |

Then run the 54-case live evaluation once (`llm-evaluation.md`, section 4) and record the result.

## 4. Failures and what the user sees

| Cause | User sees | Log | Test |
|---|---|---|---|
| Missing `AI_API_KEY` | 503 `AI_UNAVAILABLE` | `AI_API_KEY is required in gemini mode` | `GeminiProviderTest.missingApiKeyIsRejectedBeforeAnyProviderCall` |
| Invalid `AI_MODEL` | 503 | `AI_MODEL must be a 1-200 character Gemini model identifier` | `invalidModelConfigurationIsRejected` |
| Model not enabled for the key (404) | 503 | Error class only | `modelNotFoundIsReportedAsASanitizedProviderFailure` |
| Wrong or revoked key (401/403) | 503 | Error class only, never the key | `authenticationFailureIsSanitizedAndDoesNotFallBackToMock` |
| Quota exceeded (429) | 503 | Error class only | `rateLimitResponseIsSanitizedAndDoesNotFallBackToMock` |
| Timeout | 503 after at most 30 s | Error class only | `requestTimeoutIsBoundedAndSanitized` |
| Provider unreachable | 503 | Error class only | `unavailableProviderReturnsASanitizedError` |

There is **no silent fallback to mock**: a mock answer is never shown as a model answer. All tests above
are in `GeminiProviderTest` and run in CI without a key, against a local fake Gemini server.

## 5. Fall back to mock

Set `AI_MODE=mock` (or remove it) and restart. Answers are labelled `mode=mock`. Use this when the key
is missing, the quota is exhausted, or during a demo if the provider fails, and say so.

## 6. Rotate or revoke the key

1. Create a new key in Google AI Studio.
2. Replace `AI_API_KEY` in `prod.env` (and in the GitHub environment `llm-eval` if used), restart.
3. Delete the old key in Google AI Studio.
4. If a key was ever pasted in a chat, a commit, a ticket or a screenshot: revoke it at once, even if
   the message was deleted.

## 7. Smoke tests with a real key (optional, uses tokens)

```bash
cd middleware
# AI_API_KEY (and optionally AI_MODEL, AI_EMBEDDING_MODEL) set in the shell, not in a file
mvn -pl api -am test -Dgemini.smoke=true -Dtest='GeminiSmokeTest,GeminiEmbeddingSmokeTest' -Dsurefire.failIfNoSpecifiedTests=false
```

Three calls in total. Record the date, the model and the result in `llm-evaluation.md`, never the key.
