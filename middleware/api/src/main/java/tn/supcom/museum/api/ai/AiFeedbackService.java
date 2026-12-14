/*
 * Module  : AiFeedbackService
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-14
 * Version : 1.0
 */
package tn.supcom.museum.api.ai;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import tn.supcom.museum.api.error.ApiException;
import tn.supcom.museum.iam.model.AuthenticatedUser;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * Retours humains sur les executions (POST /api/ai/feedback). Seul l'auteur de l'execution peut la noter ;
 * un retour par execution, modifiable. Le motif est stocke mais jamais journalise.
 */
@ApplicationScoped
public class AiFeedbackService {
    private static final Logger LOG = Logger.getLogger(AiFeedbackService.class.getName());
    private static final Pattern RUN_ID = Pattern.compile("[A-Za-z0-9-]{1,64}");
    static final int MAX_REASON = 500;

    /** Corps de la requete. */
    public static class FeedbackRequest {
        public String runId;
        public String rating;
        public String reason;

        public FeedbackRequest() {
        }

        public FeedbackRequest(String runId, String rating, String reason) {
            this.runId = runId;
            this.rating = rating;
            this.reason = reason;
        }
    }

    /** Reponse : sans le motif. */
    public record FeedbackReceipt(String runId, String rating, String updatedAt) { }

    @Inject AiRunStore store;

    public AiFeedbackService() {
    }

    AiFeedbackService(AiRunStore store) {
        this.store = store;
    }

    public FeedbackReceipt submit(AuthenticatedUser user, FeedbackRequest request) {
        if (user == null || user.userId() == null) throw ApiException.unauthorized("Authentication is required.");
        if (request == null) throw ApiException.badRequest("Corps JSON obligatoire : {\"runId\": \"...\", \"rating\": \"up\"}");
        if (request.runId == null || !RUN_ID.matcher(request.runId).matches()) throw ApiException.badRequest("runId invalide");
        if (!AiFeedback.UP.equals(request.rating) && !AiFeedback.DOWN.equals(request.rating))
            throw ApiException.badRequest("rating doit valoir up ou down");
        String reason = request.reason == null ? null : request.reason.strip();
        if (reason != null && reason.length() > MAX_REASON)
            throw ApiException.badRequest("reason doit contenir au plus " + MAX_REASON + " caractères");
        if (reason != null && reason.isEmpty()) reason = null;

        String bounded = reason;
        AiFeedback saved;
        try {
            AiRun run = store().find(request.runId).orElseThrow(AiFeedbackService::unknownRun);
            // Meme reponse qu'une execution inconnue : on ne revele pas l'existence des executions des autres.
            if (!RunRecorder.userHash(user.userId()).equals(run.userIdHash)) throw unknownRun();
            saved = save(run, request.rating, bounded, AiFeedback.SOURCE_USER);
        } catch (ApiException e) {
            throw e;
        } catch (RuntimeException e) {
            LOG.warning("AI feedback storage failed: " + e.getClass().getSimpleName());
            throw new ApiException(503, "AI_UNAVAILABLE", "Stockage des retours indisponible.");
        }
        LOG.info(() -> "AI feedback run=" + saved.runId + " rating=" + saved.rating + " source=" + saved.source);
        return new FeedbackReceipt(saved.runId, saved.rating, saved.updatedAt);
    }

    /**
     * Un rejet HITL d'une proposition expliquee par l'agent devient un retour negatif sur l'explication, avec
     * le motif du rejet. Jamais bloquant : la decision humaine est deja enregistree.
     */
    public void recordHitlRejection(String explanationRunId, String reason) {
        if (explanationRunId == null || !RUN_ID.matcher(explanationRunId).matches()) return;
        try {
            store().find(explanationRunId).ifPresent(run -> {
                String bounded = reason == null ? null : reason.strip();
                if (bounded != null && bounded.length() > MAX_REASON) bounded = bounded.substring(0, MAX_REASON);
                save(run, AiFeedback.DOWN, bounded, AiFeedback.SOURCE_HITL);
                LOG.info(() -> "AI feedback run=" + run.runId + " rating=down source=" + AiFeedback.SOURCE_HITL);
            });
        } catch (RuntimeException e) {
            LOG.warning("HITL rejection feedback not stored: " + e.getClass().getSimpleName());
        }
    }

    private AiFeedback save(AiRun run, String rating, String reason, String source) {
        String now = Instant.now().truncatedTo(ChronoUnit.MILLIS).toString();
        AiFeedback f = store().feedback(run.runId).orElseGet(AiFeedback::new);
        if (f.createdAt == null) f.createdAt = now;
        f.runId = run.runId;
        f.kind = run.kind;
        f.rating = rating;
        f.reason = reason;
        f.source = source;
        f.updatedAt = now;
        store().saveFeedback(f);
        return f;
    }

    private AiRunStore store() {
        if (store == null) throw new ApiException(503, "AI_UNAVAILABLE", "Stockage des retours indisponible.");
        return store;
    }

    private static ApiException unknownRun() {
        return ApiException.notFound("Exécution inconnue ou expirée.");
    }
}
