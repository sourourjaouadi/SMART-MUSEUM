/*
 * Module  : McpResourceTest
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-20
 * Version : 1.0
 */
package tn.supcom.museum.api.mcp;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** Protections HTTP de {@code POST /api/mcp} : liste d'origines autorisees (403) et taille maximale (413). */
class McpResourceTest {
    private static final String PING = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}";

    private static McpResource resource(Map<String, String> env) {
        McpResource resource = new McpResource();
        resource.env = env::get;
        return resource;
    }

    @Test
    void anOriginOutsideTheAllowListIsRejectedWith403() {
        McpResource resource = resource(Map.of("MCP_ALLOWED_ORIGINS", "https://client.example"));
        assertEquals(403, resource.rejection("https://evil.example", PING));
        assertEquals(403, resource.rejection("https://client.example.evil.example", PING));
    }

    @Test
    void everyOriginIsRejectedWhenNoAllowListIsConfigured() {
        assertEquals(Set.of(), resource(Map.of()).allowedOrigins());
        assertEquals(403, resource(Map.of()).rejection("https://client.example", PING));
    }

    @Test
    void anAllowedOriginAndARequestWithoutOriginAreAccepted() {
        McpResource resource = resource(Map.of("CORS_ALLOWED_ORIGINS", "https://admin.example, https://client.example"));
        assertEquals(0, resource.rejection("https://client.example", PING));
        assertEquals(0, resource.rejection(" https://admin.example ", PING));
        assertEquals(0, resource.rejection(null, PING), "MCP client outside a browser (Inspector, assistant)");
    }

    @Test
    void mcpAllowedOriginsTakesPrecedenceOverCorsOrigins() {
        McpResource resource = resource(Map.of("MCP_ALLOWED_ORIGINS", "https://inspector.example",
                "CORS_ALLOWED_ORIGINS", "https://client.example"));
        assertEquals(Set.of("https://inspector.example"), resource.allowedOrigins());
        assertEquals(403, resource.rejection("https://client.example", PING));
    }

    @Test
    void aBodyOverTheLimitIsRejectedWith413() {
        McpResource resource = resource(Map.of());
        assertEquals(0, resource.rejection(null, "x".repeat(McpResource.MAX_BODY_CHARS)));
        assertEquals(413, resource.rejection(null, "x".repeat(McpResource.MAX_BODY_CHARS + 1)));
    }

    @Test
    void theOriginCheckRunsBeforeTheSizeCheck() {
        assertEquals(403, resource(Map.of()).rejection("https://evil.example", "x".repeat(McpResource.MAX_BODY_CHARS + 1)));
    }
}
