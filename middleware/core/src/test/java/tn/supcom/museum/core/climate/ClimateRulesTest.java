package tn.supcom.museum.core.climate;

import org.junit.jupiter.api.Test;
import tn.supcom.museum.core.climate.ClimateRules.Point;
import tn.supcom.museum.core.climate.ClimateRules.Status;
import tn.supcom.museum.core.model.Alert;
import tn.supcom.museum.core.model.ZoneThreshold;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ClimateRulesTest {
    private static final Instant NOW = Instant.parse("2026-12-13T10:00:00Z");
    private final ZoneThreshold t = new ZoneThreshold("salle-02", "temperature", 18, 24, 21, 0.5, 1.5, 3);

    /** Points espaces de {@code stepSeconds}, le premier etant le plus recent. */
    private static List<Point> desc(int stepSeconds, double... values) {
        List<Point> out = new ArrayList<>();
        for (int i = 0; i < values.length; i++) out.add(new Point(values[i], NOW.minusSeconds((long) i * stepSeconds), "sim-bme280-02"));
        return out;
    }

    @Test
    void oneBreachLessThanRequiredDoesNotOpenAnAlert() {
        assertEquals(Status.HOLD, ClimateRules.range(t, desc(10, 24.4, 24.3, 23.9), 2).status());
        assertEquals(Status.HOLD, ClimateRules.range(t, desc(10, 24.4, 24.3), 2).status());
    }

    @Test
    void exactlyTheRequiredNumberOfConsecutiveBreachesOpensAWarning() {
        ClimateRules.Result r = ClimateRules.range(t, desc(10, 24.4, 24.3, 24.2, 23.0), 2);
        assertEquals(Status.BREACH, r.status());
        assertEquals(Alert.WARNING, r.severity());
        assertEquals(24.4, r.value());
        assertTrue(r.message().contains("trop elevee"), r.message());
        assertEquals(Status.BREACH, ClimateRules.range(t, desc(10, 17.0, 17.5, 17.9), 2).status());
    }

    @Test
    void valuesExactlyOnTheBoundsAreInsideTheRange() {
        assertEquals(Status.HOLD, ClimateRules.range(t, desc(10, 24.0, 24.0, 24.0), 2).status());
        assertEquals(Status.HOLD, ClimateRules.range(t, desc(10, 18.0, 18.0, 18.0), 2).status());
    }

    @Test
    void criticalWhenOutsideByMoreThanTheFactorTimesTheHysteresis() {
        assertEquals(Alert.WARNING, ClimateRules.range(t, desc(10, 25.0, 25.0, 25.0), 2).severity()); // ecart 1 = 2 x 0,5
        assertEquals(Alert.CRITICAL, ClimateRules.range(t, desc(10, 25.01, 25.0, 25.0), 2).severity());
        assertEquals(Alert.WARNING, ClimateRules.range(t, desc(10, 25.01, 25.0, 25.0), 3).severity());
        assertEquals(Alert.CRITICAL, ClimateRules.range(t, desc(10, 16.9, 17.5, 17.5), 2).severity());
    }

    @Test
    void recoveryRequiresTheHysteresisBand() {
        assertEquals(Status.HOLD, ClimateRules.range(t, desc(10, 23.8, 24.5, 24.6), 2).status()); // dans la plage, pas dans la bande
        assertEquals(Status.RECOVERED, ClimateRules.range(t, desc(10, 23.5, 24.5, 24.6), 2).status());
        assertEquals(Status.HOLD, ClimateRules.range(t, desc(10, 18.2), 2).status());
        assertEquals(Status.RECOVERED, ClimateRules.range(t, desc(10, 18.5), 2).status());
        assertEquals(Status.INSUFFICIENT, ClimateRules.range(t, List.of(), 2).status());
    }

    @Test
    void rateRuleNeedsTenMinutesOfHistory() {
        assertEquals(Status.INSUFFICIENT, ClimateRules.rate(t, desc(60, 23.0)).status());
        assertEquals(Status.INSUFFICIENT, ClimateRules.rate(t, desc(60, 23.0, 21.0)).status()); // 1 minute
        assertEquals(Status.INSUFFICIENT, ClimateRules.rate(t, desc(299, 23.0, 22.0, 21.0)).status()); // 9 min 58 s
    }

    @Test
    void rateAboveTheLimitIsAWarningAndRecoveryUsesTheHysteresis() {
        ClimateRules.Result fast = ClimateRules.rate(t, desc(300, 23.0, 22.0, 21.4)); // 1,6 °C en 10 min
        assertEquals(Status.BREACH, fast.status());
        assertEquals(Alert.WARNING, fast.severity());
        assertEquals(1.6, fast.value(), 1e-9);
        assertEquals(Status.HOLD, ClimateRules.rate(t, desc(300, 22.5, 22.0, 21.4)).status()); // 1,1 > 1,5 - 0,5
        assertEquals(Status.RECOVERED, ClimateRules.rate(t, desc(300, 22.4, 22.0, 21.4)).status()); // 1,0
        assertEquals(Status.HOLD, ClimateRules.rate(t, desc(300, 22.9, 22.0, 21.4)).status()); // 1,5 : pas au-dessus
        assertEquals(Status.BREACH, ClimateRules.rate(t, desc(300, 19.8, 20.5, 21.4)).status()); // baisse de 1,6
    }
}
