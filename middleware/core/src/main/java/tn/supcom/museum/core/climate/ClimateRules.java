/*
 * Module  : ClimateRules
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-13
 * Version : 1.0
 */
package tn.supcom.museum.core.climate;

import tn.supcom.museum.core.model.Alert;
import tn.supcom.museum.core.model.ZoneThreshold;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * Regles deterministes de surveillance du climat, sans etat ni acces aux donnees.
 * Les listes de points sont triees de la mesure la plus recente a la plus ancienne.
 */
public final class ClimateRules {

    /** Une mesure plus ancienne n'est pas du temps reel (meme fenetre que les outils MCP). */
    public static final Duration FRESHNESS = Duration.ofMinutes(15);
    /** Fenetre de la regle de vitesse de variation. */
    public static final Duration RATE_WINDOW = Duration.ofHours(1);
    /** Duree minimale d'historique pour juger une vitesse de variation (evite le bruit de deux points proches). */
    public static final Duration MIN_RATE_SPAN = Duration.ofMinutes(10);
    /** Facteur par defaut : CRITICAL au-dela de 2 x hysteresis hors plage. */
    public static final double DEFAULT_CRITICAL_FACTOR = 2.0;

    private ClimateRules() {
    }

    /** Mesure acceptee d'une zone et d'une propriete. */
    public record Point(double value, Instant observedAt, String deviceId) {
    }

    public enum Status { BREACH, RECOVERED, HOLD, INSUFFICIENT }

    /** Resultat d'une regle : statut, severite (si BREACH), valeur de reference et explication. */
    public record Result(Status status, String severity, double value, String message) {
        static Result of(Status status) {
            return new Result(status, null, Double.NaN, null);
        }
    }

    /**
     * Regle 1 et 3 : hors plage sur {@code consecutiveBreaches} mesures fraiches consecutives -&gt; BREACH
     * (CRITICAL si l'ecart a la borne depasse {@code criticalFactor} x hysteresis) ; retour dans
     * [min + hysteresis, max - hysteresis] -&gt; RECOVERED ; sinon HOLD.
     *
     * @param freshDesc mesures fraiches (au plus {@link #FRESHNESS}), la plus recente d'abord
     */
    public static Result range(ZoneThreshold t, List<Point> freshDesc, double criticalFactor) {
        if (freshDesc.isEmpty()) return Result.of(Status.INSUFFICIENT);
        double latest = freshDesc.get(0).value();
        int needed = t.consecutiveBreaches;
        if (freshDesc.size() >= needed
                && freshDesc.subList(0, needed).stream().allMatch(p -> outside(t, p.value()))) {
            boolean high = latest > t.max;
            double excess = high ? latest - t.max : t.min - latest;
            String severity = excess > criticalFactor * t.hysteresis ? Alert.CRITICAL : Alert.WARNING;
            String message = String.format(java.util.Locale.ROOT,
                    "%s %s : %.2f %s %s la borne %s de %.2f %s sur %d mesures consecutives",
                    label(t.property), high ? "trop elevee" : "trop basse", latest, Thresholds.unit(t.property),
                    high ? "au-dessus de" : "en dessous de", high ? "max" : "min", high ? t.max : t.min,
                    Thresholds.unit(t.property), needed);
            return new Result(Status.BREACH, severity, latest, message);
        }
        if (latest >= t.min + t.hysteresis && latest <= t.max - t.hysteresis)
            return new Result(Status.RECOVERED, null, latest, null);
        return new Result(Status.HOLD, null, latest, null);
    }

    /**
     * Regle 2 : variation |derniere - plus ancienne| sur la derniere heure &gt; maxRatePerHour -&gt; BREACH
     * (WARNING) ; variation &le; max(0, maxRatePerHour - hysteresis) -&gt; RECOVERED ; sinon HOLD.
     * Moins de {@link #MIN_RATE_SPAN} d'historique : INSUFFICIENT (ni ouverture ni resolution).
     *
     * @param windowDesc mesures de la derniere heure, la plus recente d'abord
     */
    public static Result rate(ZoneThreshold t, List<Point> windowDesc) {
        if (windowDesc.size() < 2) return Result.of(Status.INSUFFICIENT);
        Point latest = windowDesc.get(0), oldest = windowDesc.get(windowDesc.size() - 1);
        if (Duration.between(oldest.observedAt(), latest.observedAt()).compareTo(MIN_RATE_SPAN) < 0)
            return Result.of(Status.INSUFFICIENT);
        double change = Math.abs(latest.value() - oldest.value());
        if (change > t.maxRatePerHour) {
            String message = String.format(java.util.Locale.ROOT,
                    "%s : variation de %.2f %s en moins d'une heure (maximum %.2f %s/h)",
                    label(t.property), change, Thresholds.unit(t.property), t.maxRatePerHour, Thresholds.unit(t.property));
            return new Result(Status.BREACH, Alert.WARNING, change, message);
        }
        if (change <= Math.max(0, t.maxRatePerHour - t.hysteresis)) return new Result(Status.RECOVERED, null, change, null);
        return new Result(Status.HOLD, null, change, null);
    }

    static boolean outside(ZoneThreshold t, double value) {
        return value < t.min || value > t.max;
    }

    private static String label(String property) {
        return "temperature".equals(property) ? "Temperature" : "Humidite relative";
    }
}
