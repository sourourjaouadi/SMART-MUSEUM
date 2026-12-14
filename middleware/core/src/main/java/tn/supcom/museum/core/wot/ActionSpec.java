package tn.supcom.museum.core.wot;

import java.util.List;

/**
 * Action declaree dans une Thing Description (section "actions") et contrainte de son entree.
 * Sert au CORE a verifier une commande avant de la mettre en file : une valeur que la TD de
 * l'actionneur n'accepte pas n'est jamais envoyee.
 *
 * @param name       nom de l'action (ex. setTargetTemperature)
 * @param inputType  type JSON de l'entree (number, integer, string, boolean) ou null si absent
 * @param minimum    borne basse incluse (entrees numeriques) ou null
 * @param maximum    borne haute incluse (entrees numeriques) ou null
 * @param enumValues valeurs autorisees (entrees chaine) ou liste vide
 * @param unit       unite de l'entree ou null
 */
public record ActionSpec(String name, String inputType, Double minimum, Double maximum,
                         List<String> enumValues, String unit) {

    public ActionSpec {
        enumValues = enumValues == null ? List.of() : List.copyOf(enumValues);
    }

    /** true si l'entree respecte le type, les bornes et l'enum declares. */
    public boolean accepts(Object input) {
        if (inputType == null) return input == null;
        return switch (inputType) {
            case "number" -> input instanceof Number n && Double.isFinite(n.doubleValue()) && inBounds(n.doubleValue());
            case "integer" -> input instanceof Number n && Double.isFinite(n.doubleValue())
                    && n.doubleValue() == Math.rint(n.doubleValue()) && inBounds(n.doubleValue());
            case "string" -> input instanceof String s && (enumValues.isEmpty() || enumValues.contains(s));
            case "boolean" -> input instanceof Boolean;
            default -> false;
        };
    }

    /** Ramene une valeur numerique dans les bornes declarees (les bornes absentes ne limitent rien). */
    public double clamp(double value) {
        double v = value;
        if (minimum != null) v = Math.max(minimum, v);
        if (maximum != null) v = Math.min(maximum, v);
        return v;
    }

    private boolean inBounds(double v) {
        return (minimum == null || v >= minimum) && (maximum == null || v <= maximum);
    }
}
