package tn.supcom.museum.api.ai;

import org.bson.Document;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** Correspondance document des executions et des retours (sans MongoDB) : aller-retour et champs autorises. */
class MongoAiRunStoreTest {
    static AiRun sample(String id, String createdAt) {
        AiRun r = new AiRun();
        r.runId = id;
        r.kind = AiRun.CHAT;
        r.createdAt = createdAt;
        r.userIdHash = RunRecorder.userHash("client-2");
        r.zoneIds = new ArrayList<>(List.of("salle-02"));
        r.promptId = "assistant";
        r.promptVersion = 2;
        r.promptHash = "a".repeat(64);
        r.mode = "gemini";
        r.model = "gemini-2.5-flash";
        r.embeddingModel = "gemini-embedding-001";
        r.corpusHash = "b".repeat(64);
        r.latencyMs = 1234;
        r.llmCalls = 2;
        r.inputTokens = 1500;
        r.outputTokens = 300;
        r.toolCalls = new ArrayList<>(List.of(new AiRun.ToolCall("getLatestMeasurements", AiRun.OK, 12),
                new AiRun.ToolCall("searchApprovedGuidance", "ERROR", 40)));
        r.retrievalMethod = "embeddings";
        r.retrievalResults = 3;
        r.outcome = AiRun.OK;
        r.estimatedCost = 0.0021;
        return r;
    }

    static void assertSameRun(AiRun expected, AiRun actual) {
        assertEquals(new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(expected),
                new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(actual));
    }

    @Test
    void aRunRoundTripsThroughItsDocument() {
        AiRun run = sample("run-1", "2026-12-14T10:00:00.123Z");
        Document d = MongoAiRunStore.toDocument(run);
        assertInstanceOf(java.util.Date.class, d.get("createdAt"), "date BSON pour l'index TTL");
        assertSameRun(run, MongoAiRunStore.toRun(d));

        AiRun minimal = sample("run-2", "2026-12-14T10:00:00Z");
        minimal.estimatedCost = null;
        minimal.retrievalMethod = null;
        minimal.embeddingModel = null;
        minimal.toolCalls = new ArrayList<>();
        assertSameRun(minimal, MongoAiRunStore.toRun(MongoAiRunStore.toDocument(minimal)));
    }

    @Test
    void theRunDocumentHasOnlyMetadataFields() {
        Set<String> allowed = Set.of("_id", "kind", "createdAt", "userIdHash", "zoneIds", "promptId", "promptVersion",
                "promptHash", "mode", "model", "embeddingModel", "corpusHash", "latencyMs", "llmCalls", "inputTokens",
                "outputTokens", "toolCalls", "retrievalMethod", "retrievalResults", "outcome", "estimatedCost");
        assertEquals(allowed, MongoAiRunStore.toDocument(sample("run-1", "2026-12-14T10:00:00Z")).keySet());
        Document tool = MongoAiRunStore.toDocument(sample("run-1", "2026-12-14T10:00:00Z")).getList("toolCalls", Document.class).getFirst();
        assertEquals(Set.of("name", "outcome", "latencyMs"), tool.keySet(), "ni arguments ni resultats d'outil");
    }

    @Test
    void feedbackRoundTripsWithTheRunIdAsKey() {
        AiFeedback f = new AiFeedback();
        f.runId = "run-1";
        f.kind = AiRun.EXPLAIN;
        f.rating = AiFeedback.DOWN;
        f.reason = "motif";
        f.source = AiFeedback.SOURCE_HITL;
        f.createdAt = "2026-12-14T10:00:00Z";
        f.updatedAt = "2026-12-14T11:00:00.5Z";
        Document d = MongoAiRunStore.toDocument(f);
        assertEquals("run-1", d.getString("_id"));
        AiFeedback back = MongoAiRunStore.toFeedback(d);
        assertEquals(new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(f).toString().replace("11:00:00.5Z", "11:00:00.500Z"),
                new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(back).toString());
    }
}
