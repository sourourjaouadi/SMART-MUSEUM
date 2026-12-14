/*
 * Module  : HitlMetrics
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
 * Indicateurs Human-in-the-Loop sur les propositions creees dans une periode : origines, etats finaux,
 * taux de decision et delai median. Aucune identite de decideur.
 */
public class HitlMetrics {
    public String from;
    public String to;
    public int proposals;
    /** Vrai si la periode contient plus de propositions que la limite de calcul. */
    public boolean truncated;
    public Map<String, Integer> byOrigin = new LinkedHashMap<>();
    public Map<String, Integer> byState = new LinkedHashMap<>();
    /** Propositions avec une decision humaine (approbation, modification ou rejet). */
    public int decided;
    /** Approbations (avec ou sans modification) / decisions humaines. */
    public Double approvalRate;
    public Double modificationRate;
    public Double rejectionRate;
    /** Delai median entre la creation et la premiere decision humaine, en secondes. */
    public Long medianDecisionSeconds;
    public int expired;
    public int blocked;
    /** Motifs de rejet (tronques a 80 caracteres) et nombre, les plus frequents d'abord, au plus 10. */
    public List<ReasonCount> rejectionReasons = new ArrayList<>();

    public HitlMetrics() {
    }

    public static class ReasonCount {
        public String reason;
        public int count;

        public ReasonCount() {
        }

        public ReasonCount(String reason, int count) {
            this.reason = reason;
            this.count = count;
        }
    }
}
