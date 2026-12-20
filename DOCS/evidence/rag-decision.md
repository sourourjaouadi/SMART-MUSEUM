# RAG storage decision: Qdrant or in-memory (Member B, B2)

| Item | Value |
|---|---|
| Date | 2026-12-20 (UTC) |
| Status | **Proposed, waiting for the team.** The deciding fact is unknown: whether the professor's rubric requires Qdrant (or any persistent vector database). |
| Proposed by | Member B |
| Must agree | Sourour (project owner), Member C (AWS server, if option A) |

## 1. Context

The assistant answers conservation questions from an **approved corpus** of 3 team-written guides
(`middleware/api/src/main/resources/guides/`): temperature and humidity, light and UV, dust and
vibrations. They are cut into **13 excerpts**.

Today:

- With `AI_EMBEDDING_MODEL` set (e.g. `gemini-embedding-001`), the 13 excerpts are embedded once per
  WildFly start into a LangChain4j `InMemoryEmbeddingStore`; each question is embedded and the
  5 closest excerpts (score ≥ 0.3, at most 8000 characters) go to the model.
- Without it, or if the embedding call fails, a **keyword search** is used. The run records which
  method served (`retrieval=embeddings` or `retrieval=keywords`), and AI Ops shows the keyword fallback rate.
- The vectors are not stored anywhere: they are rebuilt after a restart (13 embedding calls).
- Evidence: `DOCS/RAG_TEST_REPORT.md` (real embeddings, 13 excerpts, 2026-12-06),
  offline evaluation `retrievalHitAtK = 1.0` on 54 cases (keyword mode).

## 2. Options

| | **A. Qdrant required** | **B. Keep in-memory + keyword fallback** |
|---|---|---|
| What changes | New Qdrant service; a `QdrantEmbeddingStore` behind `GuidanceIndex`; an ingestion step; health check; backup | Nothing in code. Document the limit and the reason. |
| Infrastructure | One more container or process on the AWS server (memory, disk, port kept internal), or a hosted Qdrant (new external service, possibly paid) | None |
| Owner work | Member B (code, tests), Member C (server, firewall, backup) | Member B (this document) |
| Rough effort | 2 to 4 days with tests and deployment | Done |
| Benefit at our size | Vectors survive a restart; shared between instances; ready for a large corpus | 13 excerpts re-embed in seconds; one WildFly instance; nothing to operate |
| New risks | Another service to secure and monitor; another failure point for the assistant; one more secret (Qdrant API key) | A larger corpus or several instances would need a store later |
| Plan rules | Needs Member C's agreement; no new paid service allowed in this task | Fits all rules |

## 3. Recommendation

**Option B**, unless the rubric explicitly requires Qdrant.

Reasons:

1. The corpus is 13 excerpts. A vector database adds operations work without measurable gain at this
   size; the retrieval quality comes from the approved guides and the embedding model, not from the store.
2. The keyword fallback keeps the assistant working with no embedding key, during quota limits, and in CI.
3. The project runs a single WildFly instance on AWS; there is nothing to share between instances.
4. It keeps to the plan's rules: no new paid service, no new AWS resource.

**If the rubric requires Qdrant**, option A is done this way to limit risk:

- Qdrant on the same server, bound to localhost only (no public port), a Qdrant API key in
  `prod.env`, a new `RAG_STORE=qdrant` switch, and `inmemory` kept as default and fallback;
- the same `GuidanceIndex` interface, so tools, prompts and the evaluation do not change;
- tests: an ingestion test, a retrieval test against Qdrant in CI (service container), and the
  existing 54-case evaluation unchanged;
- Member C agrees on memory, disk and backup before anything is deployed.

## 4. When to revisit option B

- The corpus grows beyond a few hundred excerpts, or documents are added by users.
- The API runs on more than one instance.
- Start-up embedding cost or time becomes visible in AI Ops.

## 5. Decision record

| Question | Answer | Date | Who |
|---|---|---|---|
| Does the rubric require Qdrant or a persistent vector database? | *pending* | | |
| Chosen option | *pending* | | |
