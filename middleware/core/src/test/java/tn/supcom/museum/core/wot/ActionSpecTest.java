package tn.supcom.museum.core.wot;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Actions declarees par la TD de l'actionneur simule (meme forme que gateway_agent/actuator.py). */
class ActionSpecTest {

    static Map<String, Object> hvacTd() {
        String base = "museum/v1/salle-02/sim-hvac-02/";
        Map<String, Object> cmdForm = Map.of("href", "mqtt://mosquitto:1883", "mqv:topic", base + "cmd", "op", "invokeaction");
        Map<String, Object> td = new HashMap<>();
        td.put("@context", ThingDescriptionValidator.TD_CONTEXT_V11);
        td.put("id", "urn:museum:device:sim-hvac-02");
        td.put("title", "HVAC simule");
        td.put("securityDefinitions", Map.of("basic_sc", Map.of("scheme", "basic")));
        td.put("security", "basic_sc");
        td.put("properties", Map.of("mode", Map.of("type", "string",
                "forms", List.of(Map.of("href", "mqtt://mosquitto:1883", "op", "observeproperty")))));
        td.put("actions", Map.of(
                "setTargetTemperature", Map.of("input", Map.of("type", "number", "unit", "°C",
                        "minimum", new BigDecimal("16"), "maximum", new BigDecimal("26")), "forms", List.of(cmdForm)),
                "setMode", Map.of("input", Map.of("type", "string", "enum", List.of("off", "cool", "heat", "fan")),
                        "forms", List.of(cmdForm)),
                "reset", Map.of("forms", List.of(cmdForm))));
        return td;
    }

    @Test
    void actuatorTdIsValidAndDeclaresItsActions() {
        assertEquals(List.of(), ThingDescriptionValidator.validate(hvacTd(), "sim-hvac-02"));
        Map<String, ActionSpec> actions = ThingDescriptionValidator.declaredActions(hvacTd());
        assertEquals(java.util.Set.of("setTargetTemperature", "setMode", "reset"), actions.keySet());
        ActionSpec setpoint = actions.get("setTargetTemperature");
        assertEquals("number", setpoint.inputType());
        assertEquals(16.0, setpoint.minimum());
        assertEquals(26.0, setpoint.maximum());
        assertEquals("°C", setpoint.unit());
        assertEquals(List.of("off", "cool", "heat", "fan"), actions.get("setMode").enumValues());
        assertNull(actions.get("reset").inputType());
    }

    @Test
    void numericInputMustBeFiniteAndInsideDeclaredBounds() {
        ActionSpec s = ThingDescriptionValidator.declaredActions(hvacTd()).get("setTargetTemperature");
        assertTrue(s.accepts(21));
        assertTrue(s.accepts(new BigDecimal("16")));
        assertTrue(s.accepts(26.0));
        assertFalse(s.accepts(15.9));
        assertFalse(s.accepts(26.01));
        assertFalse(s.accepts(Double.NaN));
        assertFalse(s.accepts(Double.POSITIVE_INFINITY));
        assertFalse(s.accepts("21"));
        assertFalse(s.accepts(null));
        assertEquals(16.0, s.clamp(10));
        assertEquals(26.0, s.clamp(30));
        assertEquals(21.5, s.clamp(21.5));
    }

    @Test
    void stringInputMustBelongToTheEnum() {
        ActionSpec s = ThingDescriptionValidator.declaredActions(hvacTd()).get("setMode");
        assertTrue(s.accepts("cool"));
        assertFalse(s.accepts("COOL"));
        assertFalse(s.accepts("turbo"));
        assertFalse(s.accepts(1));
    }

    @Test
    void actionWithoutInputAcceptsOnlyNoValue() {
        ActionSpec s = ThingDescriptionValidator.declaredActions(hvacTd()).get("reset");
        assertTrue(s.accepts(null));
        assertFalse(s.accepts(1));
    }

    @Test
    void integerInputRejectsFractions() {
        ActionSpec s = new ActionSpec("fanSpeed", "integer", 0.0, 3.0, null, null);
        assertTrue(s.accepts(2));
        assertFalse(s.accepts(2.5));
        assertFalse(s.accepts(4));
        assertEquals(List.of(), s.enumValues());
    }

    @Test
    void malformedOrMissingActionsNeverAcceptAnything() {
        assertTrue(ThingDescriptionValidator.declaredActions(null).isEmpty());
        assertTrue(ThingDescriptionValidator.declaredActions(ThingDescriptionValidatorTest.valid()).isEmpty());
        Map<String, Object> td = hvacTd();
        td.put("actions", Map.of("a", Map.of("input", "pas un objet", "forms", List.of()),
                "b", Map.of("input", Map.of("minimum", 1), "forms", List.of()),
                "c", "pas un objet"));
        Map<String, ActionSpec> actions = ThingDescriptionValidator.declaredActions(td);
        assertEquals(java.util.Set.of("a", "b"), actions.keySet());
        for (ActionSpec s : actions.values()) {
            assertFalse(s.accepts(1));
            assertFalse(s.accepts("x"));
            assertFalse(s.accepts(null));
        }
    }
}
