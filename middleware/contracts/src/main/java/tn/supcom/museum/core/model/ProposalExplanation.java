/*
 * Module  : ProposalExplanation
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-14
 * Version : 1.0
 */
package tn.supcom.museum.core.model;

import java.util.ArrayList;
import java.util.List;

/** Explication d'une proposition pour le decideur humain : texte et titres des guides cites. */
public class ProposalExplanation {
    public String text;
    public List<String> sources = new ArrayList<>();
    /** Execution (ai_runs) qui a produit l'explication : relie un rejet HITL a cette explication. */
    public String runId;

    public ProposalExplanation() {
    }

    public ProposalExplanation(String text, List<String> sources) {
        this(text, sources, null);
    }

    public ProposalExplanation(String text, List<String> sources, String runId) {
        this.text = text;
        this.sources = sources == null ? new ArrayList<>() : new ArrayList<>(sources);
        this.runId = runId;
    }
}
