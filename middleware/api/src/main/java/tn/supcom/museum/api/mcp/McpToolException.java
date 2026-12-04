/*
 * Module  : McpToolException
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-04
 * Version : 1.0
 */
package tn.supcom.museum.api.mcp;

/**
 * Refus ou erreur metier d'un outil MCP : renvoye au client comme resultat {@code isError: true}
 * avec un message clair, jamais comme trace Java.
 */
public class McpToolException extends RuntimeException {
    private final String outcome;

    public McpToolException(String outcome, String message) {
        super(message);
        this.outcome = outcome;
    }

    /** DENIED (autorisation), NOT_FOUND, UNAVAILABLE ou INVALID, pour la piste d'audit. */
    public String outcome() {
        return outcome;
    }

    public static McpToolException denied() {
        return new McpToolException("DENIED", "Accès à cette zone non autorisé.");
    }
}
