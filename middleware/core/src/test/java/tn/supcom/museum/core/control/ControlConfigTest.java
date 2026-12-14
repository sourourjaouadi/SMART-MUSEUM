package tn.supcom.museum.core.control;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Configuration du controle : defauts surs, valeurs invalides refusees au demarrage. */
class ControlConfigTest {

    @Test
    void defaultsAreSafe() {
        ControlConfig c = ControlConfig.from(k -> null);
        assertFalse(c.enabled(), "controle coupe par defaut");
        assertTrue(c.simulatedOnly(), "seuls les sim-* par defaut");
        assertFalse(c.requireTwoApprovers());
        assertEquals(15, c.proposalTtlMinutes());
        assertEquals(16, c.setpointMin());
        assertEquals(26, c.setpointMax());
        assertEquals(20, c.effectWindowMinutes());
        assertEquals(c, ControlConfig.defaults());
    }

    @Test
    void valuesAreParsed() {
        Map<String, String> env = Map.of("CONTROL_ENABLED", "TRUE", "CONTROL_SIMULATED_ONLY", "false",
                "HITL_PROPOSAL_TTL_MINUTES", "30", "HITL_REQUIRE_TWO_APPROVERS", "true",
                "CONTROL_SETPOINT_MIN", "17.5", "CONTROL_SETPOINT_MAX", "25", "CONTROL_EFFECT_WINDOW_MINUTES", "45");
        assertEquals(new ControlConfig(true, false, 30, true, 17.5, 25, 45), ControlConfig.from(env::get));
    }

    @Test
    void invalidValuesStopTheStartup() {
        for (Map<String, String> env : java.util.List.of(Map.of("CONTROL_ENABLED", "yes"),
                Map.of("CONTROL_SIMULATED_ONLY", "1"), Map.of("HITL_PROPOSAL_TTL_MINUTES", "0"),
                Map.of("HITL_PROPOSAL_TTL_MINUTES", "abc"), Map.of("HITL_REQUIRE_TWO_APPROVERS", "maybe"),
                Map.of("CONTROL_SETPOINT_MIN", "26", "CONTROL_SETPOINT_MAX", "16"),
                Map.of("CONTROL_SETPOINT_MIN", "2"), Map.of("CONTROL_SETPOINT_MAX", "40"),
                Map.of("CONTROL_SETPOINT_MAX", "NaN"), Map.of("CONTROL_EFFECT_WINDOW_MINUTES", "241"))) {
            assertThrows(IllegalStateException.class, () -> ControlConfig.from(env::get), env.toString());
        }
    }
}
