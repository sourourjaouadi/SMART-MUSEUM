package tn.supcom.museum.api.rest;

import org.junit.jupiter.api.Test;
import tn.supcom.museum.api.error.ApiException;
import tn.supcom.museum.api.service.ApiAuthorizationService;
import tn.supcom.museum.api.service.InternalServiceClient;
import tn.supcom.museum.core.model.Alert;
import tn.supcom.museum.core.model.ZoneThreshold;
import tn.supcom.museum.core.model.ZoneThresholds;
import tn.supcom.museum.iam.security.UserAuthenticated;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static tn.supcom.museum.api.rest.ZoneAuthorizationTest.context;

/** Seuils et alertes : lecture limitee aux zones de l'utilisateur, ecriture et acquittement ADMIN. */
class ThresholdAlertAuthorizationTest {
    private final List<String> coreCalls = new ArrayList<>();

    private static Alert sample(String id, String zone, String openedAt) {
        Alert a = new Alert();
        a.alertId = id;
        a.zoneId = zone;
        a.state = "OPEN";
        a.openedAt = openedAt;
        return a;
    }

    private final InternalServiceClient services = new InternalServiceClient() {
        @Override public ZoneThresholds thresholds(String zoneId) {
            coreCalls.add("thresholds:" + zoneId);
            return new ZoneThresholds(zoneId, List.of(new ZoneThreshold(zoneId, "temperature", 18, 24, 21, 0.5, 1.5, 3)));
        }
        @Override public ZoneThresholds saveThresholds(String zoneId, ZoneThresholds body) {
            coreCalls.add("save:" + zoneId + ":" + body.updatedBy);
            return body;
        }
        @Override public List<Alert> alerts(String zoneId, String state) {
            coreCalls.add("alerts:" + zoneId + ":" + state);
            List<Alert> all = List.of(sample("a1", "salle-01", "2026-12-13T10:00:00Z"), sample("a2", "salle-02", "2026-12-13T11:00:00Z"));
            return zoneId == null ? all : all.stream().filter(a -> a.zoneId.equals(zoneId)).toList();
        }
        @Override public Alert alert(String alertId) {
            coreCalls.add("alert:" + alertId);
            if ("a2".equals(alertId)) return sample("a2", "salle-02", "2026-12-13T11:00:00Z");
            throw ApiException.notFound("Alerte inconnue");
        }
        @Override public Alert acknowledgeAlert(String alertId, String by) {
            coreCalls.add("ack:" + alertId + ":" + by);
            Alert a = sample(alertId, "salle-02", "2026-12-13T11:00:00Z");
            a.state = "ACKNOWLEDGED";
            a.acknowledgedBy = by;
            return a;
        }
    };

    private ThresholdResource thresholds() {
        ThresholdResource r = new ThresholdResource();
        r.services = services;
        r.authorization = new ApiAuthorizationService();
        return r;
    }

    private AlertResource alerts() {
        AlertResource r = new AlertResource();
        r.services = services;
        r.authorization = new ApiAuthorizationService();
        return r;
    }

    private static int status(Runnable call) {
        return assertThrows(ApiException.class, call::run).getStatus();
    }

    @Test
    void resourcesRequireAnAuthenticatedUser() {
        assertNotNull(ThresholdResource.class.getAnnotation(UserAuthenticated.class));
        assertNotNull(AlertResource.class.getAnnotation(UserAuthenticated.class));
    }

    @Test
    void aClientReadsOnlyTheThresholdsOfItsZones() {
        assertEquals("salle-01", thresholds().get("salle-01", context("CLIENT", "salle-01")).zoneId);
        assertEquals(403, status(() -> thresholds().get("salle-02", context("CLIENT", "salle-01"))));
        assertEquals(400, status(() -> thresholds().get("bad/zone", context("ADMIN"))));
        assertEquals(List.of("thresholds:salle-01"), coreCalls, "un refus ne consulte jamais CORE");
    }

    @Test
    void onlyAnAdminWritesThresholdsAndTheAuthorIsAlwaysTheAuthenticatedAdmin() {
        ZoneThresholds body = new ZoneThresholds();
        body.updatedBy = "someone-else";
        body.thresholds = List.of(new ZoneThreshold(null, "temperature", 18, 24, 21, 0.5, 1.5, 3));
        assertEquals(403, status(() -> thresholds().put("salle-01", body, context("CLIENT", "salle-01"))));
        assertTrue(coreCalls.isEmpty());
        ZoneThresholds saved = thresholds().put("salle-01", body, context("ADMIN"));
        assertEquals("user-id", saved.updatedBy);
        assertEquals(List.of("save:salle-01:user-id"), coreCalls);
        assertEquals(400, status(() -> thresholds().put("salle-01", null, context("ADMIN"))));
    }

    @Test
    void alertsAreFilteredByTheUserZones() {
        assertEquals(List.of("a1"), alerts().list(null, null, context("CLIENT", "salle-01")).stream().map(a -> a.alertId).toList());
        assertEquals(List.of(), alerts().list(null, null, context("CLIENT")));
        assertEquals(2, alerts().list(null, "OPEN", context("ADMIN")).size());
        coreCalls.clear();
        assertEquals(403, status(() -> alerts().list("salle-02", null, context("CLIENT", "salle-01"))));
        assertEquals(400, status(() -> alerts().list(null, "open", context("ADMIN"))));
        assertTrue(coreCalls.isEmpty());
        // plusieurs zones : fusion triee de la plus recente a la plus ancienne
        assertEquals(List.of("a2", "a1"), alerts().list(null, null, context("CLIENT", "salle-01", "salle-02"))
                .stream().map(a -> a.alertId).toList());
    }

    @Test
    void onlyAnAdminAcknowledgesAndTheAuthorIsRecorded() {
        assertEquals(403, status(() -> alerts().acknowledge("a2", context("CLIENT", "salle-02"))));
        assertTrue(coreCalls.isEmpty());
        Alert ack = alerts().acknowledge("a2", context("ADMIN"));
        assertEquals("ACKNOWLEDGED", ack.state);
        assertEquals("user-id", ack.acknowledgedBy);
        assertEquals(404, status(() -> alerts().acknowledge("missing", context("ADMIN"))));
        assertEquals(400, status(() -> alerts().acknowledge("../x", context("ADMIN"))));
    }
}
