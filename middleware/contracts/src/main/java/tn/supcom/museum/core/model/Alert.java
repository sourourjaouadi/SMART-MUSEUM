package tn.supcom.museum.core.model;

/** Alerte de conservation ouverte par le moniteur de climat de CORE (collection "alerts"). */
public class Alert {
    public static final String OUT_OF_RANGE = "OUT_OF_RANGE";
    public static final String RATE_OF_CHANGE = "RATE_OF_CHANGE";
    public static final String WARNING = "WARNING";
    public static final String CRITICAL = "CRITICAL";
    public static final String OPEN = "OPEN";
    public static final String ACKNOWLEDGED = "ACKNOWLEDGED";
    public static final String RESOLVED = "RESOLVED";

    public String alertId;
    public String zoneId;
    public String property;
    /** OUT_OF_RANGE ou RATE_OF_CHANGE. */
    public String rule;
    /** WARNING ou CRITICAL. */
    public String severity;
    /** OPEN, ACKNOWLEDGED ou RESOLVED. */
    public String state;
    /** Explication deterministe, en francais. */
    public String message;
    public String openedAt;
    public Double lastValue;
    public String unit;
    public String lastDeviceId;
    public String lastObservedAt;
    public String acknowledgedBy;
    public String acknowledgedAt;
    public String resolvedAt;
    /** Note sur l'action possible, par exemple "aucun actionneur disponible". */
    public String actionNote;
}
