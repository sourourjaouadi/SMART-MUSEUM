/*
 * Module  : ActionProposal
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-14
 * Version : 1.0
 */
package tn.supcom.museum.core.model;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Proposition d'action soumise a une decision humaine (HITL). Generique : le type d'action et ses
 * parametres sont bornes par le moteur de politique ; seul un ADMIN de la zone peut l'approuver.
 */
public class ActionProposal {
    public static final String CLIMATE_SET_TARGET = "CLIMATE_SET_TARGET";

    public static final String ORIGIN_POLICY = "POLICY";
    public static final String ORIGIN_AGENT = "AGENT";

    public static final String PENDING = "PENDING";
    public static final String APPROVED = "APPROVED";
    public static final String QUEUED = "QUEUED";
    public static final String EXECUTING = "EXECUTING";
    public static final String DONE = "DONE";
    public static final String FAILED = "FAILED";
    public static final String REJECTED = "REJECTED";
    public static final String EXPIRED = "EXPIRED";
    public static final String CANCELLED = "CANCELLED";
    public static final String BLOCKED = "BLOCKED";

    public String proposalId;
    public String zoneId;
    public String deviceId;
    public String actionType;
    /** Parametres bornes, ex. {mode: "cool", targetTemperature: 21.0, rampLimitPerHour: 1.5}. */
    public Map<String, Object> parameters = new LinkedHashMap<>();
    public String origin;
    /** "system" ou l'identifiant de l'utilisateur derriere la session de l'assistant. */
    public String requestedBy;
    public String alertId;
    public String rationale;
    /**
     * Motif libre transmis par l'assistant (origine AGENT), nettoye et tronque : affiche a l'humain comme
     * texte non verifie, jamais renvoye au modele par les outils MCP, jamais interprete.
     */
    public String requestReason;
    /** Explication de l'agent pour le decideur humain (POST /api/actions/{id}/explain) et ses sources. */
    public String agentExplanation;
    public List<String> sources = new ArrayList<>();
    public String explainedAt;
    /** Execution LLMOps (ai_runs) de la derniere explication. */
    public String explanationRunId;
    public List<String> risks = new ArrayList<>();
    public String state;
    public long version;
    public String createdAt;
    public String expiresAt;
    public List<ProposalDecision> decisions = new ArrayList<>();
    /** Commandes ordonnees issues de l'approbation (setMode puis setTargetTemperature). */
    public List<String> commandIds = new ArrayList<>();
    /** Raison d'un etat BLOCKED, FAILED, CANCELLED ou EXPIRED, et resultat d'une execution. */
    public String executionResult;
    /** Valeur mesuree au moment de l'acquittement DONE, point de depart de la verification d'effet. */
    public Double baselineValue;
    public String executedAt;
    public String verifiedAt;
    /** Detail seulement (GET /api/actions/{id}) : commandes de la file et leur dernier acquittement. */
    public List<ControlCommand> commands;

    public ActionProposal() {
    }
}
