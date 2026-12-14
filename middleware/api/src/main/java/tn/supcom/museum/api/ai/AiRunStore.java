/*
 * Module  : AiRunStore
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-14
 * Version : 1.0
 */
package tn.supcom.museum.api.ai;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Stockage des executions et des retours (MongoDB en production, memoire dans les tests). */
public interface AiRunStore {
    void save(AiRun run);

    Optional<AiRun> find(String runId);

    /** Executions creees dans [from, to[, les plus anciennes d'abord, au plus {@code limit}. */
    List<AiRun> between(Instant from, Instant to, int limit);

    /** Cree ou remplace le retour de l'execution. */
    void saveFeedback(AiFeedback feedback);

    Optional<AiFeedback> feedback(String runId);

    /** Retours dont l'execution est dans la liste. */
    List<AiFeedback> feedbackFor(List<String> runIds);
}
