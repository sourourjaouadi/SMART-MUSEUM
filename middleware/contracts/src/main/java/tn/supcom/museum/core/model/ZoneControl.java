/*
 * Module  : ZoneControl
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-14
 * Version : 1.0
 */
package tn.supcom.museum.core.model;

/** Arret d'urgence d'une zone : tant que stopped est vrai, rien n'est mis en file ni envoye. */
public class ZoneControl {
    public String zoneId;
    public boolean stopped;
    public String changedBy;
    public String changedAt;
    /** Vrai si CONTROL_ENABLED=false : le controle est coupe pour toutes les zones. */
    public boolean globallyDisabled;

    public ZoneControl() {
    }
}
