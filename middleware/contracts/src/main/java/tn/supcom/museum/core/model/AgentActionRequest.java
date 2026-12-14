/*
 * Module  : AgentActionRequest
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-14
 * Version : 1.0
 */
package tn.supcom.museum.core.model;

/**
 * Demande de proposition par l'assistant (outil MCP requestClimateAction). Aucun parametre d'action :
 * le moteur de politique calcule et borne toujours la consigne a partir des mesures et du seuil.
 * L'API remplace {@code requestedBy} par l'utilisateur authentifie.
 */
public class AgentActionRequest {
    public static final String GOAL_AUTO = "auto";
    public static final String GOAL_COOL = "cool";
    public static final String GOAL_HEAT = "heat";

    public String zoneId;
    /** auto, cool ou heat : seulement une intention, verifiee contre la mesure. */
    public String goal;
    /** Motif libre (1 a 300 caracteres), conserve comme texte non verifie. */
    public String reason;
    public String requestedBy;

    public AgentActionRequest() {
    }

    public AgentActionRequest(String zoneId, String goal, String reason, String requestedBy) {
        this.zoneId = zoneId;
        this.goal = goal;
        this.reason = reason;
        this.requestedBy = requestedBy;
    }
}
