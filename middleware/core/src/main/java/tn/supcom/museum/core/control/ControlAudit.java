/*
 * Module  : ControlAudit
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-14
 * Version : 1.0
 */
package tn.supcom.museum.core.control;

import java.util.logging.Logger;

/**
 * Journal d'audit du controle (logger {@code tn.supcom.museum.control.audit}), une ligne par transition.
 * Memes regles que l'audit MCP : caracteres de controle neutralises, textes libres tronques, jamais de jeton.
 */
final class ControlAudit {
    static final Logger LOG = Logger.getLogger("tn.supcom.museum.control.audit");

    private ControlAudit() {
    }

    static void proposal(String proposalId, String zoneId, String from, String to, String by, String detail) {
        LOG.info(() -> "HITL proposal=" + clean(proposalId, 64) + " zone=" + clean(zoneId, 64) + " " + clean(from, 16)
                + "->" + clean(to, 16) + " by=" + clean(by, 64) + (detail == null ? "" : " detail=" + clean(detail, 160)));
    }

    static void command(String commandId, String deviceId, String from, String to, String detail) {
        LOG.info(() -> "HITL command=" + clean(commandId, 64) + " device=" + clean(deviceId, 64) + " " + clean(from, 16)
                + "->" + clean(to, 16) + (detail == null ? "" : " detail=" + clean(detail, 160)));
    }

    static void zone(String zoneId, boolean stopped, String by) {
        LOG.info(() -> "HITL zone=" + clean(zoneId, 64) + (stopped ? " STOP" : " RESUME") + " by=" + clean(by, 64));
    }

    static String clean(String value, int max) {
        String v = value == null ? "" : value.replaceAll("[\\p{Cntrl}]", " ");
        return v.length() > max ? v.substring(0, max) + "..." : v;
    }
}
