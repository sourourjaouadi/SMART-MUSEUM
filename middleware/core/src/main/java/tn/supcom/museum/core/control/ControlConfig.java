/*
 * Module  : ControlConfig
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-14
 * Version : 1.0
 */
package tn.supcom.museum.core.control;

import java.util.Locale;
import java.util.function.Function;

/**
 * Configuration du controle HITL, lue et validee au demarrage (RuntimeConfiguration.validateCore).
 * Une valeur invalide empeche le demarrage plutot que d'etre remplacee silencieusement.
 *
 * @param enabled             CONTROL_ENABLED : interrupteur global (false par defaut, rien n'est mis en file)
 * @param simulatedOnly       CONTROL_SIMULATED_ONLY : seuls les actionneurs sim-* sont pilotables (true par defaut)
 * @param proposalTtlMinutes  HITL_PROPOSAL_TTL_MINUTES : duree de vie d'une proposition (15 par defaut, 1 a 1440)
 * @param requireTwoApprovers HITL_REQUIRE_TWO_APPROVERS : regle des quatre yeux (false par defaut)
 * @param setpointMin         CONTROL_SETPOINT_MIN : borne absolue basse de consigne (16 par defaut)
 * @param setpointMax         CONTROL_SETPOINT_MAX : borne absolue haute de consigne (26 par defaut)
 * @param effectWindowMinutes CONTROL_EFFECT_WINDOW_MINUTES : fenetre de verification de l'effet (20 par defaut, 1 a 240)
 */
public record ControlConfig(boolean enabled, boolean simulatedOnly, int proposalTtlMinutes, boolean requireTwoApprovers,
                            double setpointMin, double setpointMax, int effectWindowMinutes) {

    /** Limites physiques de la consigne : celles de la validation des mesures de temperature (RangeHandler). */
    static final double SETPOINT_FLOOR = 5;
    static final double SETPOINT_CEILING = 35;

    public ControlConfig {
        if (proposalTtlMinutes < 1 || proposalTtlMinutes > 1440)
            throw new IllegalStateException("HITL_PROPOSAL_TTL_MINUTES must be between 1 and 1440");
        if (effectWindowMinutes < 1 || effectWindowMinutes > 240)
            throw new IllegalStateException("CONTROL_EFFECT_WINDOW_MINUTES must be between 1 and 240");
        if (!Double.isFinite(setpointMin) || !Double.isFinite(setpointMax) || setpointMin < SETPOINT_FLOOR
                || setpointMax > SETPOINT_CEILING || setpointMin >= setpointMax)
            throw new IllegalStateException("CONTROL_SETPOINT_MIN and CONTROL_SETPOINT_MAX must satisfy "
                    + SETPOINT_FLOOR + " <= min < max <= " + SETPOINT_CEILING);
    }

    public static ControlConfig defaults() {
        return new ControlConfig(false, true, 15, false, 16, 26, 20);
    }

    public static ControlConfig fromEnvironment() {
        return from(System::getenv);
    }

    public static ControlConfig from(Function<String, String> env) {
        return new ControlConfig(
                bool(env, "CONTROL_ENABLED", false),
                bool(env, "CONTROL_SIMULATED_ONLY", true),
                integer(env, "HITL_PROPOSAL_TTL_MINUTES", 15),
                bool(env, "HITL_REQUIRE_TWO_APPROVERS", false),
                number(env, "CONTROL_SETPOINT_MIN", 16),
                number(env, "CONTROL_SETPOINT_MAX", 26),
                integer(env, "CONTROL_EFFECT_WINDOW_MINUTES", 20));
    }

    private static String value(Function<String, String> env, String name) {
        String v = env.apply(name);
        return v == null || v.isBlank() ? null : v.trim();
    }

    private static boolean bool(Function<String, String> env, String name, boolean def) {
        String v = value(env, name);
        if (v == null) return def;
        return switch (v.toLowerCase(Locale.ROOT)) {
            case "true" -> true;
            case "false" -> false;
            default -> throw new IllegalStateException(name + " must be true or false");
        };
    }

    private static int integer(Function<String, String> env, String name, int def) {
        String v = value(env, name);
        if (v == null) return def;
        try {
            return Integer.parseInt(v);
        } catch (NumberFormatException e) {
            throw new IllegalStateException(name + " must be an integer", e);
        }
    }

    private static double number(Function<String, String> env, String name, double def) {
        String v = value(env, name);
        if (v == null) return def;
        try {
            double d = Double.parseDouble(v);
            if (!Double.isFinite(d)) throw new NumberFormatException(v);
            return d;
        } catch (NumberFormatException e) {
            throw new IllegalStateException(name + " must be a number", e);
        }
    }
}
