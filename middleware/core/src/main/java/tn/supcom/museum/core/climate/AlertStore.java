/*
 * Module  : AlertStore
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-13
 * Version : 1.0
 */
package tn.supcom.museum.core.climate;

import tn.supcom.museum.core.model.Alert;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Stockage des alertes (collection "alerts"). Garantit au plus UNE alerte active (OPEN ou ACKNOWLEDGED)
 * par zone, propriete et regle, meme en cas d'ingestions concurrentes.
 */
public interface AlertStore {

    /** Alerte enregistree et indicateur de creation (false : une alerte active existait deja et a ete mise a jour). */
    record Opened(Alert alert, boolean created) {
    }

    /**
     * Cree l'alerte s'il n'existe aucune alerte active pour (zoneId, property, rule) ; sinon met a jour la derniere
     * valeur de l'alerte active et n'augmente que la severite (WARNING vers CRITICAL, jamais l'inverse).
     */
    Opened openOrRefresh(Alert candidate);

    /** Resout l'alerte active de (zoneId, property, rule), si elle existe. */
    Optional<Alert> resolveActive(String zoneId, String property, String rule, Instant at);

    /**
     * OPEN -&gt; ACKNOWLEDGED (une alerte deja acquittee est renvoyee telle quelle).
     *
     * @return vide si l'alerte n'existe pas
     * @throws tn.supcom.museum.core.error.ApiException 409 si l'alerte est deja resolue
     */
    Optional<Alert> acknowledge(String alertId, String by, Instant at);

    Optional<Alert> find(String alertId);

    /** Alerte active (OPEN ou ACKNOWLEDGED) de (zoneId, property, rule). */
    Optional<Alert> findActive(String zoneId, String property, String rule);

    /** Alertes filtrees (zoneId et state facultatifs), les plus recentes d'abord, au plus {@code limit}. */
    List<Alert> list(String zoneId, String state, int limit);

    /** Note sur l'action possible (par exemple "aucun actionneur disponible"). */
    void setActionNote(String alertId, String note);

    static String activeKey(String zoneId, String property, String rule) {
        return zoneId + "|" + property + "|" + rule;
    }
}
