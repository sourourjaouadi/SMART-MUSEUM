/*
 * Module  : DevicePresence
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-14
 * Version : 1.0
 */
package tn.supcom.museum.core.model;

/** Statut en ligne d'un appareil, relaye par Node-RED depuis museum/v1/{zoneId}/{deviceId}/status (retenu + LWT). */
public class DevicePresence {
    public static final String ONLINE = "online";
    public static final String OFFLINE = "offline";

    public String deviceId;
    public String zoneId;
    public String status;
    public String at;

    public DevicePresence() {
    }

    public DevicePresence(String deviceId, String zoneId, String status, String at) {
        this.deviceId = deviceId;
        this.zoneId = zoneId;
        this.status = status;
        this.at = at;
    }
}
