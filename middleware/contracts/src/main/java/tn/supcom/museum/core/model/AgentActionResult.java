/*
 * Module  : AgentActionResult
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-14
 * Version : 1.0
 */
package tn.supcom.museum.core.model;

/**
 * Resultat d'une demande de l'assistant. Seuls CREATED et UPDATED ecrivent une proposition, toujours
 * PENDING : rien n'est jamais approuve ni execute par cette voie.
 */
public class AgentActionResult {
    /** Nouvelle proposition PENDING, origine AGENT. */
    public static final String CREATED = "CREATED";
    /** Proposition PENDING encore sans decision, parametres recalcules par la politique. */
    public static final String UPDATED = "UPDATED";
    /** Une proposition deja decidee (ou en cours) existe pour cet actionneur : rien n'est cree. */
    public static final String EXISTING = "EXISTING";
    /** Temperature dans la plage, ou objectif contraire a la mesure : aucune action justifiee. */
    public static final String NOT_NEEDED = "NOT_NEEDED";

    public String outcome;
    public String message;
    public ActionProposal proposal;

    public AgentActionResult() {
    }

    public AgentActionResult(String outcome, String message, ActionProposal proposal) {
        this.outcome = outcome;
        this.message = message;
        this.proposal = proposal;
    }
}
