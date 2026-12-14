/*
 * Module  : ControlEnvironment
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-14
 * Version : 1.0
 */
package tn.supcom.museum.core.control;

import tn.supcom.museum.core.model.Alert;
import tn.supcom.museum.core.model.Device;
import tn.supcom.museum.core.model.Measurement;
import tn.supcom.museum.core.model.ZoneThreshold;
import tn.supcom.museum.core.wot.ActionSpec;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Ce que le controle lit du reste de CORE (seuils, appareils, TD, mesures, alertes). Remplacable en test. */
public interface ControlEnvironment {

    Optional<ZoneThreshold> threshold(String zoneId, String property);

    List<Device> devicesInZone(String zoneId);

    Optional<Device> device(String deviceId);

    /** Actions declarees par la TD enregistree de l'appareil (vide si aucune TD). */
    Map<String, ActionSpec> actions(String deviceId);

    /** Mesure la plus recente de la propriete dans la zone sur [from, to]. */
    Optional<Measurement> latest(String zoneId, String property, Instant from, Instant to);

    Optional<Alert> alert(String alertId);

    /** Alerte OUT_OF_RANGE non resolue de la zone pour la propriete (lien d'une demande de l'assistant). */
    Optional<Alert> activeOutOfRange(String zoneId, String property);

    void setActionNote(String alertId, String note);
}
