/*
 * Module  : ProposalStates
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-14
 * Version : 1.0
 */
package tn.supcom.museum.core.control;

import java.util.Map;
import java.util.Set;

import static tn.supcom.museum.core.model.ActionProposal.*;

/**
 * Machine a etats des propositions, appliquee cote serveur. Toute transition passe par
 * {@link #allowed(String, String)} ; le magasin l'applique ensuite de facon atomique (etat + version).
 *
 * <pre>
 * PENDING  -> APPROVED | REJECTED | EXPIRED | CANCELLED
 * APPROVED -> QUEUED (re-validation OK) | BLOCKED (re-validation KO)
 * QUEUED   -> EXECUTING | FAILED (arret d'urgence, commande expiree)
 * EXECUTING-> DONE (acquittements DONE + effet verifie) | FAILED (refus, delai, effet non observe)
 * </pre>
 */
public final class ProposalStates {

    private static final Map<String, Set<String>> NEXT = Map.of(
            PENDING, Set.of(APPROVED, REJECTED, EXPIRED, CANCELLED),
            APPROVED, Set.of(QUEUED, BLOCKED),
            QUEUED, Set.of(EXECUTING, FAILED),
            EXECUTING, Set.of(DONE, FAILED));

    /** Etats ou la proposition occupe la place unique (zone, appareil, type d'action). */
    public static final Set<String> ACTIVE = Set.of(PENDING, APPROVED, QUEUED, EXECUTING);
    public static final Set<String> TERMINAL = Set.of(DONE, FAILED, REJECTED, EXPIRED, CANCELLED, BLOCKED);
    public static final Set<String> ALL = Set.of(PENDING, APPROVED, QUEUED, EXECUTING, DONE, FAILED, REJECTED,
            EXPIRED, CANCELLED, BLOCKED);

    private ProposalStates() {
    }

    public static boolean allowed(String from, String to) {
        return from != null && to != null && NEXT.getOrDefault(from, Set.of()).contains(to);
    }

    public static boolean active(String state) {
        return state != null && ACTIVE.contains(state);
    }
}
