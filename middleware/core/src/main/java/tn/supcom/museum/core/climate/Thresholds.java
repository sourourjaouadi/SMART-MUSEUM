/*
 * Module  : Thresholds
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-13
 * Version : 1.0
 */
package tn.supcom.museum.core.climate;

import tn.supcom.museum.core.error.ApiException;
import tn.supcom.museum.core.model.ZoneThreshold;
import tn.supcom.museum.core.validation.RangeHandler;

import java.util.List;
import java.util.Set;

/** Validation des seuils de conservation et valeurs d'exemple du DEV. */
public final class Thresholds {

    /** Proprietes surveillees par le moniteur de climat. */
    public static final Set<String> PROPERTIES = Set.of("temperature", "humidity");
    static final int MIN_BREACHES = 1;
    static final int MAX_BREACHES = 10;

    private Thresholds() {
    }

    /**
     * Verifie un seuil : propriete surveillee, valeurs finies, min &lt; target &lt; max dans la plage physique
     * de {@link RangeHandler}, hysteresis &ge; 0 et assez petite pour laisser une bande de retour a la normale,
     * vitesse maximale &gt; 0, consecutiveBreaches entre 1 et 10.
     *
     * @throws ApiException 400 INVALID_THRESHOLD avec un message en francais
     */
    public static void validate(ZoneThreshold t) {
        if (t == null) throw ApiException.invalidThreshold("Seuil absent");
        if (t.property == null || !PROPERTIES.contains(t.property))
            throw ApiException.invalidThreshold("property doit valoir temperature ou humidity");
        double min = finite(t.min, "min"), max = finite(t.max, "max"), target = finite(t.target, "target");
        double hysteresis = finite(t.hysteresis, "hysteresis"), rate = finite(t.maxRatePerHour, "maxRatePerHour");
        if (!(min < target && target < max))
            throw ApiException.invalidThreshold(t.property + " : il faut min < target < max");
        double[] physical = RangeHandler.limits(t.property);
        if (min < physical[0] || max > physical[1])
            throw ApiException.invalidThreshold(t.property + " : min et max doivent rester dans ["
                    + physical[0] + ", " + physical[1] + "]");
        if (hysteresis < 0) throw ApiException.invalidThreshold(t.property + " : hysteresis doit etre >= 0");
        if (2 * hysteresis >= max - min)
            throw ApiException.invalidThreshold(t.property + " : hysteresis trop grande pour la plage [min, max]");
        if (rate <= 0) throw ApiException.invalidThreshold(t.property + " : maxRatePerHour doit etre > 0");
        if (t.consecutiveBreaches == null || t.consecutiveBreaches < MIN_BREACHES || t.consecutiveBreaches > MAX_BREACHES)
            throw ApiException.invalidThreshold(t.property + " : consecutiveBreaches doit etre entre 1 et 10");
    }

    /** Unite d'une propriete surveillee. */
    public static String unit(String property) {
        return "temperature".equals(property) ? "°C" : "%";
    }

    /**
     * Valeurs d'exemple du DEV (salle-01 et salle-02) : temperature 18 a 24 °C, cible 21 °C, hysteresis 0,5 °C,
     * 1,5 °C/h au plus ; humidite relative 40 a 60 %, cible 50 %, hysteresis 2 %, 5 %/h au plus ; 3 mesures.
     */
    public static List<ZoneThreshold> devDefaults(String zoneId) {
        return List.of(
                new ZoneThreshold(zoneId, "temperature", 18, 24, 21, 0.5, 1.5, 3),
                new ZoneThreshold(zoneId, "humidity", 40, 60, 50, 2, 5, 3));
    }

    private static double finite(Double v, String name) {
        if (v == null || v.isNaN() || v.isInfinite())
            throw ApiException.invalidThreshold(name + " doit etre un nombre fini");
        return v;
    }
}
