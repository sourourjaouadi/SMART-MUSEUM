package tn.supcom.museum.api.ai;

import org.junit.jupiter.api.Test;
import tn.supcom.museum.api.error.ApiException;
import tn.supcom.museum.api.mcp.McpFixtures;
import tn.supcom.museum.api.rest.ActionResource;
import tn.supcom.museum.api.service.ApiAuthorizationService;
import tn.supcom.museum.core.model.ActionProposal;
import tn.supcom.museum.core.model.ProposalDecisionRequest;
import tn.supcom.museum.iam.model.AuthenticatedUser;

import java.lang.reflect.Field;
import java.security.Principal;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Retours humains : seul l'auteur d'une execution la note (404 sinon, comme pour une execution inconnue),
 * un retour par execution, modifiable ; le motif n'est jamais journalise. Un rejet HITL d'une proposition
 * expliquee devient un retour negatif sur l'explication, sans jamais bloquer la decision.
 */
class AiFeedbackServiceTest {
    private static final AuthenticatedUser OWNER = new AuthenticatedUser("client-2", "CLIENT", List.of("salle-02"));
    private static final AuthenticatedUser OTHER = new AuthenticatedUser("client-3", "CLIENT", List.of("salle-02"));

    private final InMemoryAiRunStore store = new InMemoryAiRunStore();
    private final AiFeedbackService service = new AiFeedbackService(store);

    private AiRun run(String id, String userId, String kind) {
        AiRun r = new AiRun();
        r.runId = id;
        r.kind = kind;
        r.createdAt = "2026-12-14T10:00:00Z";
        r.userIdHash = RunRecorder.userHash(userId);
        store.runs.add(r);
        return r;
    }

    private static int status(Runnable call) {
        return assertThrows(ApiException.class, call::run).getStatus();
    }

    @Test
    void theOwnerRatesARunAndCanChangeTheRating() {
        run("run-1", "client-2", AiRun.CHAT);
        AiFeedbackService.FeedbackReceipt first = service.submit(OWNER, new AiFeedbackService.FeedbackRequest("run-1", "up", null));
        assertEquals("run-1", first.runId());
        assertEquals("up", first.rating());
        AiFeedback stored = store.feedback.get("run-1");
        assertEquals(AiFeedback.SOURCE_USER, stored.source);
        assertEquals(AiRun.CHAT, stored.kind);
        String created = stored.createdAt;

        service.submit(OWNER, new AiFeedbackService.FeedbackRequest("run-1", "down", "  sources hors sujet  "));
        assertEquals(1, store.feedback.size(), "un seul retour par execution");
        assertEquals("down", store.feedback.get("run-1").rating);
        assertEquals("sources hors sujet", store.feedback.get("run-1").reason);
        assertEquals(created, store.feedback.get("run-1").createdAt);
    }

    @Test
    void anotherUserOrAnUnknownRunGetsTheSame404() {
        run("run-1", "client-2", AiRun.CHAT);
        assertEquals(404, status(() -> service.submit(OTHER, new AiFeedbackService.FeedbackRequest("run-1", "up", null))));
        assertEquals(404, status(() -> service.submit(McpFixtures.ADMIN, new AiFeedbackService.FeedbackRequest("run-1", "up", null))),
                "un ADMIN ne note pas les executions des autres");
        assertEquals(404, status(() -> service.submit(OWNER, new AiFeedbackService.FeedbackRequest("run-9", "up", null))));
        assertTrue(store.feedback.isEmpty());
    }

    @Test
    void invalidRequestsAreRejectedBeforeAnyStorageAccess() {
        store.failure = new IllegalStateException("le stockage ne doit pas etre appele");
        assertEquals(400, status(() -> service.submit(OWNER, null)));
        assertEquals(400, status(() -> service.submit(OWNER, new AiFeedbackService.FeedbackRequest(null, "up", null))));
        assertEquals(400, status(() -> service.submit(OWNER, new AiFeedbackService.FeedbackRequest("../x", "up", null))));
        assertEquals(400, status(() -> service.submit(OWNER, new AiFeedbackService.FeedbackRequest("run-1", "meh", null))));
        assertEquals(400, status(() -> service.submit(OWNER, new AiFeedbackService.FeedbackRequest("run-1", "up", "x".repeat(501)))));
        assertEquals(401, status(() -> service.submit(null, new AiFeedbackService.FeedbackRequest("run-1", "up", null))));
    }

    @Test
    void aStorageFailureIsA503AndTheReasonIsNeverLogged() {
        run("run-1", "client-2", AiRun.CHAT);
        List<String> logs = new ArrayList<>();
        Handler capture = new Handler() {
            @Override public void publish(LogRecord r) { logs.add(r.getMessage()); }
            @Override public void flush() { }
            @Override public void close() { }
        };
        Logger logger = Logger.getLogger(AiFeedbackService.class.getName());
        Level previous = logger.getLevel();
        logger.addHandler(capture);
        logger.setLevel(Level.ALL);
        try {
            service.submit(OWNER, new AiFeedbackService.FeedbackRequest("run-1", "down", "motif-prive-4411"));
            store.failure = new IllegalStateException("mongo down");
            assertEquals(503, status(() -> service.submit(OWNER, new AiFeedbackService.FeedbackRequest("run-1", "up", "motif-prive-4411"))));
        } finally {
            logger.removeHandler(capture);
            logger.setLevel(previous);
        }
        assertFalse(logs.isEmpty());
        for (String line : logs) assertFalse(line.contains("motif-prive-4411") || line.contains("client-2"), line);
    }

    @Test
    void aHitlRejectionBecomesANegativeFeedbackOnTheExplanationAndNeverThrows() {
        run("run-explain", "admin-1", AiRun.EXPLAIN);
        service.recordHitlRejection("run-explain", "Capteur en maintenance, mesure non fiable");
        AiFeedback f = store.feedback.get("run-explain");
        assertEquals("down", f.rating);
        assertEquals(AiFeedback.SOURCE_HITL, f.source);
        assertEquals(AiRun.EXPLAIN, f.kind);
        assertEquals("Capteur en maintenance, mesure non fiable", f.reason);

        assertDoesNotThrow(() -> service.recordHitlRejection(null, "x"));
        assertDoesNotThrow(() -> service.recordHitlRejection("../bad", "x"));
        assertDoesNotThrow(() -> service.recordHitlRejection("run-unknown", "x"));
        store.failure = new IllegalStateException("mongo down");
        assertDoesNotThrow(() -> service.recordHitlRejection("run-explain", "x"));
        assertDoesNotThrow(() -> new AiFeedbackService().recordHitlRejection("run-explain", "x"), "sans stockage");
    }

    @Test
    void rejectingAnExplainedProposalThroughTheApiRecordsTheFeedback() throws Exception {
        run("run-explain", "admin-1", AiRun.EXPLAIN);
        McpFixtures.FakeServices services = new McpFixtures.FakeServices() {
            @Override public ActionProposal rejectProposal(String id, ProposalDecisionRequest body) {
                decisions.add("reject:" + id + ":" + body.by);
                ActionProposal p = proposal(id);
                p.state = "REJECTED";
                p.explanationRunId = "prop-02".equals(id) ? "run-explain" : null;
                return p;
            }
        };
        ActionResource resource = new ActionResource();
        set(resource, "services", services);
        set(resource, "authorization", new ApiAuthorizationService());
        set(resource, "feedback", service);
        ProposalDecisionRequest body = new ProposalDecisionRequest();
        body.reason = "Pas maintenant, visite en cours";
        ActionProposal rejected = resource.reject("prop-02", "idem-1", body, admin());
        assertEquals("REJECTED", rejected.state);
        assertEquals(List.of("reject:prop-02:admin-1"), services.decisions);
        assertEquals(AiFeedback.SOURCE_HITL, store.feedback.get("run-explain").source);
        assertEquals("Pas maintenant, visite en cours", store.feedback.get("run-explain").reason);

        store.failure = new IllegalStateException("mongo down");
        services.proposal("prop-02").state = "PENDING";
        assertEquals("REJECTED", resource.reject("prop-02", "idem-2", body, admin()).state,
                "la decision humaine ne depend pas du stockage des retours");
    }

    private static void set(Object target, String field, Object value) throws Exception {
        Field f = target.getClass().getDeclaredField(field);
        f.setAccessible(true);
        f.set(target, value);
    }

    private static jakarta.ws.rs.core.SecurityContext admin() {
        return new jakarta.ws.rs.core.SecurityContext() {
            @Override public Principal getUserPrincipal() { return McpFixtures.ADMIN; }
            @Override public boolean isUserInRole(String role) { return "ADMIN".equals(role); }
            @Override public boolean isSecure() { return true; }
            @Override public String getAuthenticationScheme() { return "Bearer"; }
        };
    }
}
