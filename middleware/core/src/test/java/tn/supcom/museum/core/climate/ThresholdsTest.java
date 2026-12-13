package tn.supcom.museum.core.climate;

import org.junit.jupiter.api.Test;
import tn.supcom.museum.core.error.ApiException;
import tn.supcom.museum.core.model.ZoneThreshold;

import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

class ThresholdsTest {

    private static ZoneThreshold valid() {
        return new ZoneThreshold("salle-01", "temperature", 18, 24, 21, 0.5, 1.5, 3);
    }

    private static String rejected(Consumer<ZoneThreshold> change) {
        ZoneThreshold t = valid();
        change.accept(t);
        ApiException e = assertThrows(ApiException.class, () -> Thresholds.validate(t));
        assertEquals(400, e.getStatus());
        assertEquals("INVALID_THRESHOLD", e.getCode());
        return e.getMessage();
    }

    @Test
    void devDefaultsAreValidForBothProperties() {
        for (ZoneThreshold t : Thresholds.devDefaults("salle-02")) assertDoesNotThrow(() -> Thresholds.validate(t));
        assertEquals(2, Thresholds.devDefaults("salle-02").size());
    }

    @Test
    void targetMustBeStrictlyBetweenMinAndMax() {
        rejected(t -> t.target = 18.0);
        rejected(t -> t.target = 24.0);
        rejected(t -> { t.min = 25.0; t.target = 26.0; });
    }

    @Test
    void boundsMustStayInsideThePhysicalRangeOfTheValidationChain() {
        assertTrue(rejected(t -> t.max = 86.0).contains("[-40.0, 85.0]"));
        rejected(t -> t.min = -41.0);
        ZoneThreshold humidity = new ZoneThreshold("salle-01", "humidity", 40, 101, 50, 2, 5, 3);
        assertThrows(ApiException.class, () -> Thresholds.validate(humidity));
    }

    @Test
    void hysteresisRateAndBreachCountAreChecked() {
        rejected(t -> t.hysteresis = -0.1);
        rejected(t -> t.hysteresis = 3.0); // 2 x 3 >= 24 - 18 : plus de bande de retour
        rejected(t -> t.maxRatePerHour = 0.0);
        rejected(t -> t.consecutiveBreaches = 0);
        rejected(t -> t.consecutiveBreaches = 11);
        ZoneThreshold one = valid();
        one.consecutiveBreaches = 1;
        assertDoesNotThrow(() -> Thresholds.validate(one));
        ZoneThreshold ten = valid();
        ten.consecutiveBreaches = 10;
        ten.hysteresis = 0.0;
        assertDoesNotThrow(() -> Thresholds.validate(ten));
    }

    @Test
    void unknownPropertyMissingOrNonFiniteValuesAreRejected() {
        rejected(t -> t.property = "pressure");
        rejected(t -> t.property = null);
        rejected(t -> t.min = null);
        rejected(t -> t.max = Double.NaN);
        rejected(t -> t.target = Double.POSITIVE_INFINITY);
        assertThrows(ApiException.class, () -> Thresholds.validate(null));
    }
}
