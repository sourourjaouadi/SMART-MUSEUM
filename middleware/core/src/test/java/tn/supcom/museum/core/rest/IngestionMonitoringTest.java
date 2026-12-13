package tn.supcom.museum.core.rest;

import org.junit.jupiter.api.Test;
import tn.supcom.museum.core.climate.ClimateMonitor;
import tn.supcom.museum.core.model.IngestResult;
import tn.supcom.museum.core.model.Measurement;
import tn.supcom.museum.core.validation.ValidationChain;
import tn.supcom.museum.core.validation.ValidationHandler.Outcome;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** L'ingestion reste "accepted" (202 cote API) meme si la surveillance du climat echoue. */
class IngestionMonitoringTest {

    private static Measurement measurement() {
        Measurement m = new Measurement();
        m.measurementId = UUID.randomUUID().toString();
        m.deviceId = "sim-bme280-02";
        m.zoneId = "salle-02";
        m.property = "temperature";
        m.value = 30.0;
        m.unit = "°C";
        m.observedAt = Instant.now().toString();
        m.source = "simulated";
        return m;
    }

    private static InternalCoreResource resource(Outcome outcome, ClimateMonitor monitor) {
        InternalCoreResource resource = new InternalCoreResource();
        resource.validation = new ValidationChain() {
            @Override public Outcome process(Measurement m) { return outcome; }
        };
        resource.climate = monitor;
        return resource;
    }

    @Test
    void ingestionIsAcceptedWhenTheMonitorFails() {
        ClimateMonitor failing = new ClimateMonitor();
        // Aucune dependance (seuils, mesures, alertes) n'est disponible : l'evaluation echoue en interne.
        IngestResult result = resource(Outcome.ACCEPTED, failing).ingest(measurement());
        assertEquals("accepted", result.status());
    }

    @Test
    void onlyAcceptedMeasurementsAreMonitored() {
        List<String> seen = new ArrayList<>();
        ClimateMonitor recording = new ClimateMonitor() {
            @Override public void onAccepted(Measurement m) { seen.add(m.measurementId); }
        };
        assertEquals("duplicate", resource(Outcome.DUPLICATE, recording).ingest(measurement()).status());
        assertTrue(seen.isEmpty(), "un doublon n'est jamais evalue");
        Measurement accepted = measurement();
        assertEquals("accepted", resource(Outcome.ACCEPTED, recording).ingest(accepted).status());
        assertEquals(List.of(accepted.measurementId), seen);
    }
}
