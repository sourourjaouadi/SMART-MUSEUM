/*
 * Module  : CommandAck
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-14
 * Version : 1.0
 */
package tn.supcom.museum.core.model;

/** Acquittement relaye par Node-RED depuis museum/v1/{zoneId}/{deviceId}/ack. */
public class CommandAck {
    public static final String ACCEPTED = "ACCEPTED";
    public static final String REJECTED = "REJECTED";
    public static final String DONE = "DONE";

    public String deviceId;
    public String zoneId;
    public String status;
    public String reason;
    public String appliedAt;

    public CommandAck() {
    }

    public CommandAck(String deviceId, String zoneId, String status, String reason, String appliedAt) {
        this.deviceId = deviceId;
        this.zoneId = zoneId;
        this.status = status;
        this.reason = reason;
        this.appliedAt = appliedAt;
    }
}
