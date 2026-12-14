/*
 * Module  : AiFeedback
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-14
 * Version : 1.0
 */
package tn.supcom.museum.api.ai;

/**
 * Retour humain sur une execution (collection {@code ai_feedback}, separee de {@code ai_runs} parce que le
 * motif est un texte libre). Un seul retour par execution, modifiable. Le motif n'est jamais journalise.
 */
public class AiFeedback {
    public static final String UP = "up";
    public static final String DOWN = "down";
    /** Retour donne par l'utilisateur de l'execution. */
    public static final String SOURCE_USER = "USER";
    /** Rejet HITL d'une proposition expliquee par l'agent. */
    public static final String SOURCE_HITL = "HITL_REJECTION";

    public String runId;
    public String kind;
    public String rating;
    public String reason;
    public String source;
    public String createdAt;
    public String updatedAt;

    public AiFeedback() {
    }
}
