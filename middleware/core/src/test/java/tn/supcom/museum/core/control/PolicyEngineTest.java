package tn.supcom.museum.core.control;

import org.junit.jupiter.api.Test;
import tn.supcom.museum.core.error.ApiException;
import tn.supcom.museum.core.model.ZoneThreshold;
import tn.supcom.museum.core.wot.ActionSpec;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Moteur de politique : bornes absolues, TD et seuil ; rien ne les depasse. */
class PolicyEngineTest {
    private static final ControlConfig CONFIG = new ControlConfig(true, true, 15, false, 16, 26, 20);

    private static ZoneThreshold threshold(double min, double max, double target) {
        return new ZoneThreshold("salle-02", "temperature", min, max, target, 0.5, 1.5, 3);
    }

    private static Map<String, ActionSpec> actions(Double tdMin, Double tdMax) {
        Map<String, ActionSpec> m = new HashMap<>(ControlFixture.hvacActions());
        m.put("setTargetTemperature", new ActionSpec("setTargetTemperature", "number", tdMin, tdMax, List.of(), "°C"));
        return m;
    }

    @Test
    void boundsAreTheIntersectionOfAbsoluteTdAndThresholdBounds() {
        assertEquals(new PolicyEngine.Bounds(18, 24), PolicyEngine.bounds(CONFIG, threshold(18, 24, 21), actions(16.0, 26.0)
                .get("setTargetTemperature")).orElseThrow());
        assertEquals(new PolicyEngine.Bounds(19, 22), PolicyEngine.bounds(CONFIG, threshold(10, 30, 21), actions(19.0, 22.0)
                .get("setTargetTemperature")).orElseThrow());
        assertEquals(new PolicyEngine.Bounds(16, 26), PolicyEngine.bounds(CONFIG, threshold(10, 30, 21), actions(null, null)
                .get("setTargetTemperature")).orElseThrow());
        assertTrue(PolicyEngine.bounds(CONFIG, threshold(10, 15, 12), actions(16.0, 26.0).get("setTargetTemperature")).isEmpty());
    }

    @Test
    void planCoolsAboveMaxHeatsBelowMinAndNothingInRange() {
        PolicyEngine.Plan cool = PolicyEngine.plan(27, threshold(18, 24, 21), actions(16.0, 26.0), CONFIG).orElseThrow();
        assertEquals("cool", cool.parameters().get("mode"));
        assertEquals(21.0, cool.parameters().get("targetTemperature"));
        PolicyEngine.Plan heat = PolicyEngine.plan(16.5, threshold(18, 24, 21), actions(16.0, 26.0), CONFIG).orElseThrow();
        assertEquals("heat", heat.parameters().get("mode"));
        assertEquals(List.of("hausse rapide : baisse de l'humidité relative",
                "écart de 4,5 °C supérieur à la variation maximale de 1,5 °C/h : surveiller la vitesse de variation"), heat.risks());
        assertTrue(PolicyEngine.plan(21, threshold(18, 24, 21), actions(16.0, 26.0), CONFIG).isEmpty());
        assertTrue(PolicyEngine.plan(24.4, threshold(18, 24, 21), actions(16.0, 26.0), CONFIG).isPresent());
    }

    @Test
    void thresholdTargetOutsideTheBoundsIsClamped() {
        ControlConfig narrow = new ControlConfig(true, true, 15, false, 16, 20, 20);
        PolicyEngine.Plan p = PolicyEngine.plan(27, threshold(18, 24, 21), actions(16.0, 26.0), narrow).orElseThrow();
        assertEquals(20.0, p.parameters().get("targetTemperature"));
        assertTrue(p.rationale().contains("bornée à [18,0 ; 20,0]"), p.rationale());
    }

    @Test
    void smallGapHasNoRapidChangeRisk() {
        assertTrue(PolicyEngine.risks("cool", 22.0, 21.0, threshold(18, 24, 21)).isEmpty());
    }

    @Test
    void noPlanWithoutTheTwoDeclaredActionsOrWithDisjointBounds() {
        Map<String, ActionSpec> modeOnly = new HashMap<>(ControlFixture.hvacActions());
        modeOnly.remove("setTargetTemperature");
        assertTrue(PolicyEngine.plan(27, threshold(18, 24, 21), modeOnly, CONFIG).isEmpty());
        Map<String, ActionSpec> noCool = new HashMap<>(ControlFixture.hvacActions());
        noCool.put("setMode", new ActionSpec("setMode", "string", null, null, List.of("off", "fan"), null));
        assertTrue(PolicyEngine.plan(27, threshold(18, 24, 21), noCool, CONFIG).isEmpty());
        assertTrue(PolicyEngine.plan(27, threshold(10, 15, 12), actions(16.0, 26.0), CONFIG).isEmpty());
    }

    @Test
    void humanOrAgentParametersAreRejectedOutsideBoundsNeverSilentlyClamped() {
        Map<String, Object> current = Map.of("mode", "cool", "targetTemperature", 21.0, "rampLimitPerHour", 1.5);
        Map<String, Object> ok = PolicyEngine.bounded(Map.of("targetTemperature", 22.04), current, threshold(18, 24, 21),
                actions(16.0, 26.0), CONFIG);
        assertEquals(22.0, ok.get("targetTemperature"));
        assertEquals(1.5, ok.get("rampLimitPerHour"));
        for (Map<String, Object> bad : List.<Map<String, Object>>of(Map.of("targetTemperature", 30),
                Map.of("targetTemperature", 16), Map.of("mode", "COOL"), Map.of("rampLimitPerHour", 99),
                Map.of("targetTemperature", Double.POSITIVE_INFINITY))) {
            ApiException e = assertThrows(ApiException.class, () -> PolicyEngine.bounded(bad, current, threshold(18, 24, 21),
                    actions(16.0, 26.0), CONFIG), bad.toString());
            assertEquals("INVALID_PARAMETERS", e.getCode());
        }
        assertThrows(ApiException.class, () -> PolicyEngine.bounded(null, current, threshold(18, 24, 21), Map.of(), CONFIG));
    }
}
