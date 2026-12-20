package tn.supcom.museum.api.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import tn.supcom.museum.api.error.ApiException;
import tn.supcom.museum.api.mcp.McpFixtures;
import tn.supcom.museum.api.service.ApiAuthorizationService;
import tn.supcom.museum.core.model.HitlMetrics;
import tn.supcom.museum.iam.model.AuthenticatedUser;

import java.security.Principal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Indicateurs LLMOps : calcul exact sur un jeu fixe, bornes de la periode, acces ADMIN, panne de CORE. */
class AiOpsServiceTest {
    private static final Instant FROM = Instant.parse("2026-12-10T00:00:00Z");
    private static final Instant TO = Instant.parse("2026-12-14T00:00:00Z");

    private final InMemoryAiRunStore store = new InMemoryAiRunStore();
    private final List<String> hitlCalls = new ArrayList<>();
    private final McpFixtures.FakeServices services = new McpFixtures.FakeServices() {
        @Override public HitlMetrics hitlMetrics(String from, String to) {
            hitlCalls.add(from + "/" + to);
            HitlMetrics m = new HitlMetrics();
            m.proposals = 4;
            m.rejectionRate = 0.25;
            return m;
        }
    };

    private static AiRun run(String id, String createdAt, String kind, String mode, String outcome, long latency,
                             long in, long out, Double cost, String retrieval, AiRun.ToolCall... tools) {
        AiRun r = new AiRun();
        r.runId = id;
        r.createdAt = createdAt;
        r.kind = kind;
        r.mode = mode;
        r.outcome = outcome;
        r.latencyMs = latency;
        r.inputTokens = in;
        r.outputTokens = out;
        r.estimatedCost = cost;
        r.retrievalMethod = retrieval;
        r.promptId = AiRun.EXPLAIN.equals(kind) ? "explain-action" : "assistant";
        r.promptVersion = AiRun.EXPLAIN.equals(kind) ? 1 : 2;
        r.toolCalls = new ArrayList<>(List.of(tools));
        r.userIdHash = "secret-hash-0001";
        return r;
    }

    private static AiFeedback feedback(String runId, String rating, String source) {
        AiFeedback f = new AiFeedback();
        f.runId = runId;
        f.rating = rating;
        f.source = source;
        f.reason = "motif-libre-9921";
        return f;
    }

    private void fixedDataset() {
        AiRun.ToolCall measOk = new AiRun.ToolCall("getLatestMeasurements", AiRun.OK, 10);
        AiRun.ToolCall measOk2 = new AiRun.ToolCall("getLatestMeasurements", AiRun.OK, 30);
        AiRun.ToolCall guideErr = new AiRun.ToolCall("searchApprovedGuidance", "ERROR", 5);
        store.runs.add(run("r1", "2026-12-10T08:00:00Z", AiRun.CHAT, "mock", AiRun.OK, 100, 0, 0, null, "keywords", measOk));
        store.runs.add(run("r2", "2026-12-10T09:00:00Z", AiRun.CHAT, "gemini", AiRun.OK, 400, 1000, 200, 0.001, "embeddings", measOk2, guideErr));
        store.runs.add(run("r3", "2026-12-11T09:00:00Z", AiRun.CHAT, "gemini", AiRun.PROVIDER_ERROR, 900, 500, 0, 0.0005, "keywords"));
        store.runs.add(run("r4", "2026-12-11T10:00:00Z", AiRun.CHAT, "gemini", AiRun.TIMEOUT, 20000, 0, 0, 0.0, null));
        store.runs.add(run("r5", "2026-12-12T10:00:00Z", AiRun.CHAT, "mock", AiRun.REFUSED, 50, 0, 0, null, null));
        store.runs.add(run("r6", "2026-12-13T23:59:59.999Z", AiRun.EXPLAIN, "mock", AiRun.OK, 200, 0, 0, null, "keywords"));
        store.runs.add(run("out", "2026-12-14T00:00:00Z", AiRun.CHAT, "mock", AiRun.OK, 1, 0, 0, null, null));
        store.feedback.put("r1", feedback("r1", "up", AiFeedback.SOURCE_USER));
        store.feedback.put("r2", feedback("r2", "down", AiFeedback.SOURCE_USER));
        store.feedback.put("r6", feedback("r6", "down", AiFeedback.SOURCE_HITL));
        store.feedback.put("out", feedback("out", "up", AiFeedback.SOURCE_USER));
    }

    @Test
    void aggregatesTheFixedDatasetExactly() throws Exception {
        fixedDataset();
        AiOpsService.Metrics m = new AiOpsService(store, services).metrics(FROM.toString(), TO.toString());
        assertEquals(6, m.runs, "to est exclu");
        assertFalse(m.truncated);
        assertEquals(Map.of("chat", 5, "explain", 1), m.byKind);
        assertEquals(Map.of("mock", 3, "gemini", 3), m.byMode);
        assertEquals(Map.of("OK", 3, "PROVIDER_ERROR", 1, "TIMEOUT", 1, "REFUSED", 1), m.byOutcome);
        assertEquals(Map.of("assistant.v2", 5, "explain-action.v1", 1), m.byPrompt);
        assertEquals(0.3333, m.errorRate, "2 erreurs sur 6, les refus ne comptent pas");
        assertEquals(200L, m.latencyP50Ms, "rang ceil(0.5 x 6) = 3 sur [50,100,200,400,900,20000]");
        assertEquals(20000L, m.latencyP95Ms);
        assertEquals(1500, m.inputTokens);
        assertEquals(200, m.outputTokens);
        assertEquals(0.0015, m.estimatedCost, 1e-12);
        assertEquals(List.of("2026-12-10", "2026-12-11", "2026-12-12", "2026-12-13"), m.perDay.stream().map(d -> d.day).toList());
        AiOpsService.Day d11 = m.perDay.get(1);
        assertEquals(2, d11.runs);
        assertEquals(2, d11.errors);
        assertEquals(500, d11.inputTokens);
        assertEquals(0.0005, d11.estimatedCost, 1e-12);
        assertNull(m.perDay.get(2).estimatedCost, "aucun prix connu ce jour-la");
        assertEquals(2, m.tools.get("getLatestMeasurements").calls);
        assertEquals(0, m.tools.get("getLatestMeasurements").errors);
        assertEquals(20, m.tools.get("getLatestMeasurements").averageLatencyMs);
        assertEquals(1, m.tools.get("searchApprovedGuidance").errors);
        assertEquals(0.75, m.keywordFallbackRate, "3 recherches par mots-cles sur 4");
        assertEquals(1, m.feedbackUp);
        assertEquals(2, m.feedbackDown);
        assertEquals(1, m.feedbackFromHitl);
        assertEquals(0.5, m.feedbackRate);
        assertEquals(0.3333, m.positiveFeedbackRate);
        assertEquals(4, m.hitl.proposals);
        assertNull(m.hitlNote);
        assertEquals(List.of(FROM + "/" + TO), hitlCalls);

        String json = new ObjectMapper().writeValueAsString(m);
        assertFalse(json.contains("motif-libre-9921") || json.contains("secret-hash-0001"), "agregats seulement : " + json);
    }

    @Test
    void anEmptyPeriodHasNoRatesAndNoPercentiles() {
        AiOpsService.Metrics m = AiOpsService.aggregate(List.of(), List.of(), FROM, TO);
        assertEquals(0, m.runs);
        assertNull(m.errorRate);
        assertNull(m.latencyP50Ms);
        assertNull(m.estimatedCost);
        assertNull(m.keywordFallbackRate);
        assertNull(m.feedbackRate);
        assertNull(m.positiveFeedbackRate);
        assertTrue(m.perDay.isEmpty());
    }

    @Test
    void nearestRankPercentiles() {
        assertEquals(7L, AiOpsService.percentile(List.of(7L), 50));
        assertEquals(7L, AiOpsService.percentile(List.of(7L), 95));
        assertEquals(2L, AiOpsService.percentile(List.of(1L, 2L, 3L, 4L), 50));
        assertEquals(4L, AiOpsService.percentile(List.of(1L, 2L, 3L, 4L), 95));
        List<Long> hundred = new ArrayList<>();
        for (long i = 1; i <= 100; i++) hundred.add(i);
        assertEquals(95L, AiOpsService.percentile(hundred, 95));
    }

    @Test
    void theRunCountIsBoundedAndFlaggedAsTruncated() {
        List<AiRun> runs = new ArrayList<>();
        for (int i = 0; i <= AiOpsService.MAX_RUNS; i++)
            runs.add(run("r" + i, "2026-12-10T08:00:00Z", AiRun.CHAT, "mock", AiRun.OK, 1, 0, 0, null, null));
        AiOpsService.Metrics m = AiOpsService.aggregate(runs, List.of(), FROM, TO);
        assertTrue(m.truncated);
        assertEquals(AiOpsService.MAX_RUNS, m.runs);
    }

    @Test
    void thePeriodDefaultsToSevenDaysAndIsValidated() {
        AiOpsService ops = new AiOpsService(store, services);
        AiOpsService.Metrics m = ops.metrics(null, TO.toString());
        assertEquals(TO.minusSeconds(7 * 86400).toString(), m.from);
        assertEquals(400, assertThrows(ApiException.class, () -> ops.metrics("hier", null)).getStatus());
        assertEquals(400, assertThrows(ApiException.class, () -> ops.metrics(TO.toString(), FROM.toString())).getStatus());
        assertEquals(400, assertThrows(ApiException.class, () -> ops.metrics(TO.toString(), TO.toString())).getStatus());
        assertEquals(400, assertThrows(ApiException.class,
                () -> ops.metrics("2026-01-01T00:00:00Z", "2026-12-01T00:00:00Z")).getStatus(), "plus de 92 jours");
    }

    @Test
    void coreUnavailableKeepsTheLlmMetricsWithANoteAndStorageFailureIsA503() {
        McpFixtures.FakeServices down = new McpFixtures.FakeServices() {
            @Override public HitlMetrics hitlMetrics(String from, String to) {
                throw new IllegalStateException("core down");
            }
        };
        fixedDataset();
        AiOpsService.Metrics m = new AiOpsService(store, down).metrics(FROM.toString(), TO.toString());
        assertEquals(6, m.runs);
        assertNull(m.hitl);
        assertNotNull(m.hitlNote);
        store.failure = new IllegalStateException("mongo down");
        assertEquals(503, assertThrows(ApiException.class,
                () -> new AiOpsService(store, services).metrics(FROM.toString(), TO.toString())).getStatus());
    }

    @Test
    void theEndpointIsAdminOnly() {
        AiChatResource resource = new AiChatResource();
        resource.authorization = new ApiAuthorizationService();
        resource.ops = new AiOpsService(store, services);
        assertEquals(403, assertThrows(ApiException.class,
                () -> resource.metrics(null, null, context(new AuthenticatedUser("c", "CLIENT", List.of("salle-02"))))).getStatus());
        assertTrue(hitlCalls.isEmpty());
        assertEquals(0, resource.metrics(null, null, context(McpFixtures.ADMIN)).runs);
    }

    @Test
    void theMetricsMoveForAKnownRunAndThenForItsFeedback() {
        AiOpsService ops = new AiOpsService(store, services);
        AiOpsService.Metrics before = ops.metrics(FROM.toString(), TO.toString());
        assertEquals(0, before.runs);
        assertEquals(0, before.feedbackUp + before.feedbackDown);

        AiRun known = run("known-run", "2026-12-11T12:00:00Z", AiRun.CHAT, "gemini", AiRun.OK, 300, 800, 120, 0.0004, "embeddings",
                new AiRun.ToolCall("getLatestMeasurements", AiRun.OK, 15));
        known.userIdHash = RunRecorder.userHash(McpFixtures.CLIENT_SALLE_01.userId());
        store.runs.add(known);
        AiOpsService.Metrics afterRun = ops.metrics(FROM.toString(), TO.toString());
        assertEquals(1, afterRun.runs);
        assertEquals(Map.of("gemini", 1), afterRun.byMode);
        assertEquals(800, afterRun.inputTokens);
        assertEquals(1, afterRun.tools.get("getLatestMeasurements").calls);
        assertEquals(0, afterRun.feedbackUp + afterRun.feedbackDown);

        AiFeedbackService feedback = new AiFeedbackService(store);
        feedback.submit(McpFixtures.CLIENT_SALLE_01, new AiFeedbackService.FeedbackRequest("known-run", "up", null));
        AiOpsService.Metrics afterUp = ops.metrics(FROM.toString(), TO.toString());
        assertEquals(1, afterUp.feedbackUp);
        assertEquals(1.0, afterUp.feedbackRate);

        feedback.submit(McpFixtures.CLIENT_SALLE_01, new AiFeedbackService.FeedbackRequest("known-run", "down", null));
        AiOpsService.Metrics afterDown = ops.metrics(FROM.toString(), TO.toString());
        assertEquals(0, afterDown.feedbackUp, "a new rating replaces the previous one");
        assertEquals(1, afterDown.feedbackDown);
    }

    @Test
    void theFeedbackEndpointUsesTheAuthenticatedUser() {
        AiRun r = run("run-1", "2026-12-10T08:00:00Z", AiRun.CHAT, "mock", AiRun.OK, 1, 0, 0, null, null);
        r.userIdHash = RunRecorder.userHash("admin-1");
        store.runs.add(r);
        AiChatResource resource = new AiChatResource();
        resource.feedback = new AiFeedbackService(store);
        assertEquals("up", resource.feedback(new AiFeedbackService.FeedbackRequest("run-1", "up", null), context(McpFixtures.ADMIN)).rating());
        assertEquals(404, assertThrows(ApiException.class, () -> resource.feedback(new AiFeedbackService.FeedbackRequest("run-1", "up", null),
                context(new AuthenticatedUser("c", "CLIENT", List.of())))).getStatus());
    }

    static jakarta.ws.rs.core.SecurityContext context(AuthenticatedUser user) {
        return new jakarta.ws.rs.core.SecurityContext() {
            @Override public Principal getUserPrincipal() { return user; }
            @Override public boolean isUserInRole(String role) { return role.equals(user.role()); }
            @Override public boolean isSecure() { return true; }
            @Override public String getAuthenticationScheme() { return "Bearer"; }
        };
    }
}
