/*
 * Module  : ProposalDecisionRequest
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-14
 * Version : 1.0
 */
package tn.supcom.museum.core.model;

import java.util.Map;

/**
 * Corps de POST /api/actions/{id}/approve et /reject. L'API remplace toujours {@code by} et
 * {@code idempotencyKey} par l'utilisateur authentifie et l'en-tete Idempotency-Key avant d'appeler CORE.
 */
public class ProposalDecisionRequest {
    /** Approbation : parametres modifies (facultatif), toujours re-bornes par CORE. */
    public Map<String, Object> parameters;
    /** Rejet : raison obligatoire (1 a 500 caracteres). */
    public String reason;
    public String by;
    public String idempotencyKey;

    public ProposalDecisionRequest() {
    }
}
