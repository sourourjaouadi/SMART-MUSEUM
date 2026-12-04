/*
 * Module  : McpTool
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-04
 * Version : 1.0
 */
package tn.supcom.museum.api.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Outil MCP en lecture seule : nom, description pour le modele, schema JSON des arguments et
 * implementation. L'implementation recoit des arguments deja valides contre {@link #inputSchema()}.
 */
public record McpTool(String name, String description, ObjectNode inputSchema, Handler handler) {

    @FunctionalInterface
    public interface Handler {
        /** @return resultat serialisable en JSON ; une {@link McpToolException} produit {@code isError: true}. */
        Object call(MuseumTools tools, JsonNode arguments);
    }
}
