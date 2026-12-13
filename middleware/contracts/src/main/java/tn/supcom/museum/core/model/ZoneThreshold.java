package tn.supcom.museum.core.model;

/**
 * Seuil de conservation d'une propriete (temperature ou humidity) pour une zone.
 * Collection "zone_thresholds" de CORE, un document par couple (zoneId, property).
 */
public class ZoneThreshold {
    public String zoneId;
    /** temperature ou humidity. */
    public String property;
    public Double min;
    public Double max;
    /** Valeur visee, strictement entre min et max. */
    public Double target;
    /** Marge de retour a la normale : l'alerte se resout dans [min + hysteresis, max - hysteresis]. */
    public Double hysteresis;
    /** Variation maximale admise sur une heure (meme unite que la propriete). */
    public Double maxRatePerHour;
    /** Nombre de mesures acceptees consecutives hors plage avant d'ouvrir une alerte (1 a 10). */
    public Integer consecutiveBreaches;
    public String updatedBy;
    public String updatedAt;

    public ZoneThreshold() {
    }

    public ZoneThreshold(String zoneId, String property, double min, double max, double target, double hysteresis,
                         double maxRatePerHour, int consecutiveBreaches) {
        this.zoneId = zoneId;
        this.property = property;
        this.min = min;
        this.max = max;
        this.target = target;
        this.hysteresis = hysteresis;
        this.maxRatePerHour = maxRatePerHour;
        this.consecutiveBreaches = consecutiveBreaches;
    }
}
