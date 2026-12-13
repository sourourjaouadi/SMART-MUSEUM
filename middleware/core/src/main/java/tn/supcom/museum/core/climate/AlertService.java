/*
 * Module  : AlertService
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-13
 * Version : 1.0
 */
package tn.supcom.museum.core.climate;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import tn.supcom.museum.core.error.ApiException;
import tn.supcom.museum.core.model.Alert;
import tn.supcom.museum.core.validation.SchemaHandler;

import java.time.Clock;
import java.util.List;
import java.util.Set;

/** Consultation et acquittement des alertes. L'autorisation (zone, ADMIN) est verifiee par l'API. */
@ApplicationScoped
public class AlertService {
    static final int MAX_RESULTS = 200;
    private static final Set<String> STATES = Set.of(Alert.OPEN, Alert.ACKNOWLEDGED, Alert.RESOLVED);

    @Inject
    AlertStore alerts;

    Clock clock = Clock.systemUTC();

    public List<Alert> list(String zoneId, String state) {
        if (zoneId != null && !SchemaHandler.ID.matcher(zoneId).matches())
            throw ApiException.badRequest("Identifiant invalide : zoneId");
        if (state != null && !STATES.contains(state))
            throw ApiException.badRequest("state doit valoir OPEN, ACKNOWLEDGED ou RESOLVED");
        return alerts.list(zoneId, state, MAX_RESULTS);
    }

    public Alert get(String alertId) {
        checkId(alertId);
        return alerts.find(alertId).orElseThrow(() -> ApiException.notFound("Alerte inconnue"));
    }

    public Alert acknowledge(String alertId, String by) {
        checkId(alertId);
        if (by == null || by.isBlank()) throw ApiException.badRequest("by obligatoire");
        return alerts.acknowledge(alertId, by, clock.instant()).orElseThrow(() -> ApiException.notFound("Alerte inconnue"));
    }

    private static void checkId(String alertId) {
        if (alertId == null || !SchemaHandler.ID.matcher(alertId).matches())
            throw ApiException.badRequest("Identifiant invalide : alertId");
    }
}
