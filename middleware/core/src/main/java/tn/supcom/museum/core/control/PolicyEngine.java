/*
 * Module  : PolicyEngine
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-14
 * Version : 1.0
 */
package tn.supcom.museum.core.control;

import tn.supcom.museum.core.error.ApiException;
import tn.supcom.museum.core.model.ZoneThreshold;
import tn.supcom.museum.core.wot.ActionSpec;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Moteur de politique deterministe : il calcule les parametres d'une action climatique et les borne.
 * Ni le LLM, ni l'humain (« modifier »), ni une demande de l'assistant ne peuvent sortir de ces bornes :
 * consigne dans [max(CONTROL_SETPOINT_MIN, min TD, min seuil) ; min(CONTROL_SETPOINT_MAX, max TD, max seuil)].
 * Classe sans etat ni dependance d'infrastructure : entierement testee unitairement.
 */
public final class PolicyEngine {
    public static final String SET_MODE = "setMode";
    public static final String SET_TARGET = "setTargetTemperature";
    public static final String MODE = "mode";
    public static final String TARGET = "targetTemperature";
    public static final String RAMP = "rampLimitPerHour";
    /** Modes que la politique sait justifier : refroidir au-dessus du maximum, chauffer sous le minimum. */
    static final Set<String> CLIMATE_MODES = Set.of("cool", "heat");

    private PolicyEngine() {
    }

    /** Parametres proposes et leur justification, en francais, sans texte libre venant d'un utilisateur. */
    public record Plan(Map<String, Object> parameters, String rationale, List<String> risks) {
    }

    /** Intervalle de consigne autorise (bornes incluses). */
    public record Bounds(double min, double max) {
        public boolean contains(double v) {
            return v >= min && v <= max;
        }

        public double clamp(double v) {
            return Math.max(min, Math.min(max, v));
        }
    }

    /**
     * Bornes de consigne : la plus petite des bornes absolues, de la TD de l'actionneur et du seuil de la zone.
     * Vide (Optional.empty) si ces bornes ne se recouvrent pas : aucune consigne n'est alors possible.
     */
    public static Optional<Bounds> bounds(ControlConfig config, ZoneThreshold threshold, ActionSpec setTarget) {
        double lo = Math.max(config.setpointMin(), threshold.min);
        double hi = Math.min(config.setpointMax(), threshold.max);
        if (setTarget != null) {
            if (setTarget.minimum() != null) lo = Math.max(lo, setTarget.minimum());
            if (setTarget.maximum() != null) hi = Math.min(hi, setTarget.maximum());
        }
        return lo <= hi ? Optional.of(new Bounds(lo, hi)) : Optional.empty();
    }

    /** true si la TD declare les deux actions necessaires avec des entrees exploitables. */
    public static boolean supportsClimateControl(Map<String, ActionSpec> actions) {
        ActionSpec mode = actions.get(SET_MODE), target = actions.get(SET_TARGET);
        return mode != null && target != null && "string".equals(mode.inputType())
                && mode.enumValues().containsAll(CLIMATE_MODES)
                && ("number".equals(target.inputType()) || "integer".equals(target.inputType()));
    }

    /**
     * Plan pour une temperature hors plage. Empty si la valeur est dans la plage, ou si aucune consigne
     * ne respecte toutes les bornes.
     */
    public static Optional<Plan> plan(double value, ZoneThreshold threshold, Map<String, ActionSpec> actions,
                                      ControlConfig config) {
        String mode = value > threshold.max ? "cool" : value < threshold.min ? "heat" : null;
        if (mode == null || !supportsClimateControl(actions)) return Optional.empty();
        Optional<Bounds> b = bounds(config, threshold, actions.get(SET_TARGET));
        if (b.isEmpty()) return Optional.empty();
        double target = round(b.get().clamp(threshold.target));
        Map<String, Object> params = new LinkedHashMap<>();
        params.put(MODE, mode);
        params.put(TARGET, target);
        params.put(RAMP, threshold.maxRatePerHour);
        String side = "cool".equals(mode)
                ? "au-dessus du maximum de " + fmt(threshold.max) + " °C"
                : "en dessous du minimum de " + fmt(threshold.min) + " °C";
        String rationale = "Température de " + fmt(value) + " °C " + side + " (zone " + threshold.zoneId + ") : mode "
                + mode + ", consigne " + fmt(target) + " °C (cible du seuil " + fmt(threshold.target)
                + " °C), bornée à [" + fmt(b.get().min()) + " ; " + fmt(b.get().max()) + "] °C.";
        return Optional.of(new Plan(params, rationale, risks(mode, value, target, threshold)));
    }

    /** Risques calcules (jamais rediges par le LLM). */
    public static List<String> risks(String mode, double value, double target, ZoneThreshold threshold) {
        List<String> risks = new ArrayList<>();
        double gap = Math.abs(value - target);
        if (gap > threshold.maxRatePerHour) {
            risks.add("cool".equals(mode)
                    ? "baisse rapide : hausse de l'humidité relative"
                    : "hausse rapide : baisse de l'humidité relative");
            risks.add("écart de " + fmt(gap) + " °C supérieur à la variation maximale de "
                    + fmt(threshold.maxRatePerHour) + " °C/h : surveiller la vitesse de variation");
        }
        return risks;
    }

    /**
     * Parametres choisis par un humain (« modifier ») ou demandes par l'assistant : uniquement mode et
     * targetTemperature, chacun dans les bornes. Les valeurs absentes reprennent celles de la proposition ;
     * rampLimitPerHour reste celui de la politique. Toute violation : 400 INVALID_PARAMETERS (pas de bornage
     * silencieux d'une valeur humaine).
     */
    public static Map<String, Object> bounded(Map<String, Object> requested, Map<String, Object> current,
                                              ZoneThreshold threshold, Map<String, ActionSpec> actions,
                                              ControlConfig config) {
        Map<String, Object> out = new LinkedHashMap<>(current == null ? Map.of() : current);
        if (requested != null) {
            for (String key : requested.keySet()) {
                if (!MODE.equals(key) && !TARGET.equals(key))
                    throw ApiException.invalidParameters("Parametre non modifiable : " + clean(key));
            }
            if (requested.containsKey(MODE)) out.put(MODE, requested.get(MODE));
            if (requested.containsKey(TARGET)) out.put(TARGET, requested.get(TARGET));
        }
        if (!supportsClimateControl(actions))
            throw ApiException.invalidParameters("La TD de l'actionneur ne declare pas setMode et setTargetTemperature");
        Object mode = out.get(MODE);
        if (!(mode instanceof String m) || !CLIMATE_MODES.contains(m) || !actions.get(SET_MODE).accepts(m))
            throw ApiException.invalidParameters("mode doit valoir cool ou heat");
        Object target = out.get(TARGET);
        if (!(target instanceof Number n) || !Double.isFinite(n.doubleValue()))
            throw ApiException.invalidParameters("targetTemperature doit etre un nombre");
        double t = n.doubleValue();
        Bounds b = bounds(config, threshold, actions.get(SET_TARGET))
                .orElseThrow(() -> ApiException.invalidParameters("Aucune consigne possible : bornes incompatibles"));
        if (!b.contains(t) || !actions.get(SET_TARGET).accepts(t))
            throw ApiException.invalidParameters("targetTemperature hors des bornes autorisees [" + fmt(b.min()) + " ; "
                    + fmt(b.max()) + "] °C");
        out.put(TARGET, round(t));
        out.put(RAMP, threshold.maxRatePerHour);
        return out;
    }

    static double round(double v) {
        return Math.round(v * 10) / 10.0;
    }

    static String fmt(double v) {
        return String.format(Locale.FRANCE, "%.1f", v);
    }

    private static String clean(String s) {
        String v = s == null ? "" : s.replaceAll("[\\p{Cntrl}]", " ");
        return v.length() > 40 ? v.substring(0, 40) + "..." : v;
    }
}
