/*
 * Module  : ProposalDecision
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-14
 * Version : 1.0
 */
package tn.supcom.museum.core.model;

import java.util.Map;

/** Trace d'une decision ou d'une transition d'une proposition (journal d'audit conserve avec elle). */
public class ProposalDecision {
    public static final String APPROVE = "APPROVE";
    public static final String MODIFY_APPROVE = "MODIFY_APPROVE";
    public static final String REJECT = "REJECT";
    public static final String SYSTEM = "SYSTEM";

    public String by;
    public String role;
    public String decision;
    public Map<String, Object> parameters;
    public String reason;
    public String at;
    /** Etat atteint apres cette entree (lecture du journal sans rejouer la machine a etats). */
    public String state;
    /** Cle d'idempotence de la requete HTTP de decision, pour rejouer la meme reponse. */
    public String idempotencyKey;

    public ProposalDecision() {
    }
}
