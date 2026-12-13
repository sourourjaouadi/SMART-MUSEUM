package tn.supcom.museum.core.climate;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tn.supcom.museum.core.model.Alert;
import tn.supcom.museum.core.model.Measurement;
import tn.supcom.museum.core.model.ZoneThreshold;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ClimateMonitorTest {
    private static final Instant START = Instant.parse("2026-12-13T10:00:00Z");

    private final List<Measurement> stored = new ArrayList<>();
    private final InMemoryAlertStore alerts = new InMemoryAlertStore();
    private final List<String> events = new ArrayList<>();
    private Instant now = START;
    private ClimateMonitor monitor;

    @BeforeEach
    void setUp() {
        monitor = new ClimateMonitor();
        monitor.alerts = alerts;
        monitor.criticalFactor = 2;
        monitor.clock = new Clock() {
            @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId zone) { return this; }
            @Override public Instant instant() { return now; }
        };
        ZoneThreshold temperature = new ZoneThreshold("salle-02", "temperature", 18, 24, 21, 0.5, 1.5, 3);
        monitor.thresholdLookup = (zone, property) ->
                "salle-02".equals(zone) && "temperature".equals(property) ? Optional.of(temperature) : Optional.empty();
        monitor.window = (zone, property, from, to) -> stored.stream()
                .filter(m -> m.zoneId.equals(zone) && m.property.equals(property))
                .filter(m -> !Instant.parse(m.observedAt).isBefore(from) && !Instant.parse(m.observedAt).isAfter(to))
                .sorted(Comparator.comparing((Measurement m) -> Instant.parse(m.observedAt)).reversed())
                .toList();
        monitor.setListener(new ClimateMonitor.AlertListener() {
            @Override public void opened(Alert alert, ZoneThreshold threshold) { events.add("opened:" + alert.rule + ":" + alert.severity); }
            @Override public void resolved(Alert alert) { events.add("resolved:" + alert.rule); }
        });
    }

    /** Simule une mesure acceptee observee maintenant, puis avance l'horloge de 10 s. */
    private Measurement accept(double value) {
        Measurement m = measurement("salle-02", "temperature", value, now);
        stored.add(m);
        monitor.onAccepted(m);
        now = now.plusSeconds(10);
        return m;
    }

    static Measurement measurement(String zone, String property, double value, Instant observedAt) {
        Measurement m = new Measurement();
        m.measurementId = UUID.randomUUID().toString();
        m.deviceId = "sim-bme280-02";
        m.zoneId = zone;
        m.gatewayId = "gw-sim";
        m.property = property;
        m.value = value;
        m.unit = "temperature".equals(property) ? "°C" : "%";
        m.observedAt = observedAt.toString();
        m.source = "simulated";
        return m;
    }

    private List<Alert> active() {
        List<Alert> out = new ArrayList<>(alerts.list("salle-02", Alert.OPEN, 50));
        out.addAll(alerts.list("salle-02", Alert.ACKNOWLEDGED, 50));
        return out;
    }

    @Test
    void anAlertOpensOnlyAfterTheConfiguredNumberOfBreachesAndIsNeverDuplicated() {
        accept(21.0);
        accept(24.5);
        accept(24.6);
        assertTrue(active().isEmpty(), "deux depassements sur trois ne suffisent pas");
        accept(24.7);
        assertEquals(1, active().size());
        Alert alert = active().get(0);
        assertEquals(Alert.OUT_OF_RANGE, alert.rule);
        assertEquals(Alert.WARNING, alert.severity);
        assertEquals("sim-bme280-02", alert.lastDeviceId);
        assertEquals("°C", alert.unit);
        accept(24.8);
        accept(24.9);
        assertEquals(1, alerts.size(), "une seule alerte active par zone, propriete et regle");
        assertEquals(24.9, active().get(0).lastValue);
        assertEquals(List.of("opened:OUT_OF_RANGE:WARNING"), events);
    }

    @Test
    void severityEscalatesToCriticalButIsNeverDowngraded() {
        accept(24.5);
        accept(24.5);
        accept(24.5);
        accept(25.6); // ecart 1,6 > 2 x 0,5
        assertEquals(Alert.CRITICAL, active().get(0).severity);
        accept(24.6);
        assertEquals(Alert.CRITICAL, active().get(0).severity);
    }

    @Test
    void theAlertIsResolvedOnlyInsideTheHysteresisBandEvenWhenAcknowledged() {
        accept(24.5);
        accept(24.5);
        accept(24.5);
        String id = active().get(0).alertId;
        alerts.acknowledge(id, "admin-1", now);
        accept(23.8); // dans la plage mais pas dans la bande [18,5 ; 23,5]
        assertEquals(Alert.ACKNOWLEDGED, alerts.find(id).orElseThrow().state);
        accept(23.5);
        Alert resolved = alerts.find(id).orElseThrow();
        assertEquals(Alert.RESOLVED, resolved.state);
        assertNotNull(resolved.resolvedAt);
        assertTrue(active().isEmpty());
        assertTrue(events.contains("resolved:OUT_OF_RANGE"));
        // un nouveau depassement ouvre une NOUVELLE alerte
        accept(24.5);
        accept(24.5);
        accept(24.5);
        assertEquals(1, active().size());
        assertNotEquals(id, active().get(0).alertId);
    }

    @Test
    void staleMeasurementsAreIgnored() {
        for (int i = 0; i < 5; i++) {
            Measurement old = measurement("salle-02", "temperature", 30, now.minusSeconds(16 * 60));
            stored.add(old);
            monitor.onAccepted(old);
        }
        assertTrue(active().isEmpty());
        // Des mesures anciennes ne comptent pas comme depassements consecutifs recents (regle hors plage).
        // Elles restent dans la fenetre d'une heure de la regle de vitesse : 30 -> 24,5 en 16 min est une
        // variation rapide reelle, signalee par une alerte RATE_OF_CHANGE.
        accept(24.5);
        accept(24.5);
        assertTrue(active().stream().noneMatch(a -> Alert.OUT_OF_RANGE.equals(a.rule)));
        assertEquals(List.of(Alert.RATE_OF_CHANGE), active().stream().map(a -> a.rule).toList());
    }

    @Test
    void untrackedPropertiesAndZonesWithoutThresholdsAreIgnored() {
        Measurement pressure = measurement("salle-02", "pressure", 2000, now);
        monitor.onAccepted(pressure);
        for (int i = 0; i < 4; i++) monitor.onAccepted(measurement("salle-01", "temperature", 40, now));
        assertEquals(0, alerts.size());
    }

    @Test
    void aFastChangeOpensARateWarning() {
        for (int i = 0; i < 61; i++) accept(21.0 + i * 0.03); // +1,8 °C en 10 minutes, toujours dans la plage
        List<Alert> rate = alerts.list("salle-02", Alert.OPEN, 10).stream()
                .filter(a -> Alert.RATE_OF_CHANGE.equals(a.rule)).toList();
        assertEquals(1, rate.size());
        assertEquals(Alert.WARNING, rate.get(0).severity);
        assertTrue(rate.get(0).message.contains("variation"), rate.get(0).message);
    }

    @Test
    void aFailingMonitorNeverThrowsToTheIngestion() {
        monitor.window = (zone, property, from, to) -> { throw new IllegalStateException("MongoDB indisponible"); };
        assertDoesNotThrow(() -> monitor.onAccepted(measurement("salle-02", "temperature", 30, now)));
        monitor.thresholdLookup = (zone, property) -> { throw new RuntimeException("boom"); };
        assertDoesNotThrow(() -> monitor.onAccepted(measurement("salle-02", "temperature", 30, now)));
        Measurement broken = measurement("salle-02", "temperature", 30, now);
        broken.observedAt = "pas une date";
        assertDoesNotThrow(() -> monitor.onAccepted(broken));
        assertDoesNotThrow(() -> monitor.onAccepted(null));
    }

    @Test
    void criticalFactorConfigurationIsValidated() {
        assertEquals(2.0, ClimateMonitor.parseCriticalFactor(null));
        assertEquals(3.5, ClimateMonitor.parseCriticalFactor(" 3.5 "));
        assertThrows(IllegalStateException.class, () -> ClimateMonitor.parseCriticalFactor("0.5"));
        assertThrows(IllegalStateException.class, () -> ClimateMonitor.parseCriticalFactor("abc"));
        assertThrows(IllegalStateException.class, () -> ClimateMonitor.parseCriticalFactor("NaN"));
    }
}
