/*
 * Module  : ControlCommand
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-14
 * Version : 1.0
 */
package tn.supcom.museum.core.model;

/**
 * Commande de la file sortante (outbox) relevee par le pont Node-RED et publiee sur
 * museum/v1/{zoneId}/{deviceId}/cmd. Creee uniquement par une approbation humaine re-validee.
 */
public class ControlCommand {
    public static final String QUEUED = "QUEUED";
    public static final String DISPATCHED = "DISPATCHED";
    public static final String DONE = "DONE";
    public static final String REJECTED = "REJECTED";
    public static final String EXPIRED = "EXPIRED";
    public static final String CANCELLED = "CANCELLED";

    public String commandId;
    public String proposalId;
    public String deviceId;
    public String zoneId;
    public String action;
    public Object input;
    /** Ordre dans la proposition : la commande n+1 n'est relevee qu'apres l'acquittement DONE de n. */
    public int seq;
    public String state;
    public long version;
    public String issuedAt;
    public String expiresAt;
    public String dispatchedAt;
    /** Dernier statut recu de l'appareil : ACCEPTED, REJECTED ou DONE. */
    public String ackStatus;
    public String ackReason;
    public String ackAt;
    public String appliedAt;

    public ControlCommand() {
    }
}
