package tn.supcom.museum.core.climate;

import org.junit.jupiter.api.Test;
import tn.supcom.museum.core.error.ApiException;
import tn.supcom.museum.core.model.Alert;
import tn.supcom.museum.core.model.Zone;
import tn.supcom.museum.core.model.ZoneThreshold;
import tn.supcom.museum.core.model.ZoneThresholds;
import tn.supcom.museum.core.repository.ThresholdRepository;
import tn.supcom.museum.core.repository.ZoneRepository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class ThresholdAndAlertServiceTest {
    private final Map<String, ZoneThreshold> saved = new LinkedHashMap<>();

    private ThresholdService thresholds() {
        ThresholdService service = new ThresholdService();
        service.zones = new ZoneRepository() {
            @Override public Optional<Zone> findById(String zoneId) {
                return List.of("salle-01", "salle-02").contains(zoneId) ? Optional.of(new Zone(zoneId, zoneId, null)) : Optional.empty();
            }
        };
        service.thresholds = new ThresholdRepository() {
            @Override public List<ZoneThreshold> findByZone(String zoneId) {
                return saved.values().stream().filter(t -> t.zoneId.equals(zoneId))
                        .sorted(Comparator.comparing(t -> t.property)).toList();
            }
            @Override public ZoneThreshold save(ZoneThreshold t) { saved.put(t.zoneId + ":" + t.property, t); return t; }
            @Override public boolean insertIfAbsent(ZoneThreshold t) { return saved.putIfAbsent(t.zoneId + ":" + t.property, t) == null; }
        };
        return service;
    }

    private static ZoneThresholds body(String by, ZoneThreshold... items) {
        ZoneThresholds b = new ZoneThresholds();
        b.updatedBy = by;
        b.thresholds = new ArrayList<>(List.of(items));
        return b;
    }

    @Test
    void putValidatesEverythingBeforeWritingAndRecordsTheAuthor() {
        ThresholdService service = thresholds();
        ZoneThreshold ok = new ZoneThreshold(null, "temperature", 18, 24, 21, 0.5, 1.5, 3);
        ZoneThreshold bad = new ZoneThreshold(null, "humidity", 40, 60, 70, 2, 5, 3);
        assertThrows(ApiException.class, () -> service.put("salle-02", body("admin-1", ok, bad)));
        assertTrue(saved.isEmpty(), "une requete invalide ne modifie rien");

        ZoneThresholds result = service.put("salle-02", body("admin-1", ok));
        assertEquals("salle-02", result.zoneId);
        assertEquals(1, result.thresholds.size());
        assertEquals("admin-1", result.thresholds.get(0).updatedBy);
        assertNotNull(result.thresholds.get(0).updatedAt);
    }

    @Test
    void putRejectsUnknownZonesDuplicatesMismatchedZoneAndMissingAuthor() {
        ThresholdService service = thresholds();
        ZoneThreshold ok = new ZoneThreshold(null, "temperature", 18, 24, 21, 0.5, 1.5, 3);
        assertEquals(404, assertThrows(ApiException.class, () -> service.put("salle-99", body("a", ok))).getStatus());
        assertEquals(400, assertThrows(ApiException.class, () -> service.put("salle/01", body("a", ok))).getStatus());
        assertEquals(400, assertThrows(ApiException.class, () -> service.put("salle-02", body(null, ok))).getStatus());
        assertEquals(400, assertThrows(ApiException.class, () -> service.put("salle-02", body("a"))).getStatus());
        ZoneThreshold again = new ZoneThreshold(null, "temperature", 17, 25, 21, 0.5, 1.5, 3);
        assertTrue(assertThrows(ApiException.class, () -> service.put("salle-02", body("a", ok, again)))
                .getMessage().contains("double"));
        ZoneThreshold other = new ZoneThreshold("salle-01", "temperature", 18, 24, 21, 0.5, 1.5, 3);
        assertThrows(ApiException.class, () -> service.put("salle-02", body("a", other)));
        assertTrue(saved.isEmpty());
    }

    @Test
    void devSeedKeepsAdminChanges() {
        ThresholdService service = thresholds();
        service.put("salle-01", body("admin-1", new ZoneThreshold(null, "temperature", 19, 23, 21, 0.5, 1.0, 2)));
        service.seedDevDefaults(List.of("salle-01", "salle-02"));
        assertEquals(4, saved.size());
        assertEquals(19.0, saved.get("salle-01:temperature").min);
        assertEquals("seed", saved.get("salle-02:humidity").updatedBy);
    }

    @Test
    void alertsCanBeFilteredAcknowledgedOnceAndNotAfterResolution() {
        InMemoryAlertStore store = new InMemoryAlertStore();
        AlertService service = new AlertService();
        service.alerts = store;
        Alert candidate = new Alert();
        candidate.zoneId = "salle-02";
        candidate.property = "temperature";
        candidate.rule = Alert.OUT_OF_RANGE;
        candidate.severity = Alert.WARNING;
        candidate.openedAt = Instant.now().toString();
        String id = store.openOrRefresh(candidate).alert().alertId;

        assertEquals(1, service.list("salle-02", "OPEN").size());
        assertEquals(0, service.list("salle-01", null).size());
        assertThrows(ApiException.class, () -> service.list("salle-02", "open"));
        assertThrows(ApiException.class, () -> service.acknowledge(id, " "));
        assertEquals(404, assertThrows(ApiException.class, () -> service.acknowledge("unknown", "admin-1")).getStatus());

        Alert acknowledged = service.acknowledge(id, "admin-1");
        assertEquals(Alert.ACKNOWLEDGED, acknowledged.state);
        assertEquals("admin-1", acknowledged.acknowledgedBy);
        assertEquals("admin-1", service.acknowledge(id, "admin-2").acknowledgedBy, "acquitter deux fois ne change rien");

        store.resolveActive("salle-02", "temperature", Alert.OUT_OF_RANGE, Instant.now());
        assertEquals(409, assertThrows(ApiException.class, () -> service.acknowledge(id, "admin-1")).getStatus());
    }
}
