/*
 * Module  : AiChatServiceTest
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-04
 * Version : 1.0
 */
package tn.supcom.museum.api.ai;

import org.junit.jupiter.api.Test;
import tn.supcom.museum.api.error.ApiException;
import tn.supcom.museum.api.mcp.McpFixtures;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class AiChatServiceTest {
    private static AiChatService service(Map<String, String> env) {
        AiChatService service = new AiChatService();
        service.config = AiConfig.of(env);
        service.mcp = McpFixtures.mcpService();
        return service;
    }

    // 5. mock mode -----------------------------------------------------------------------------------

    @Test
    void mockModeAnswersThroughMcpToolsWithObservedMeasurementsAndSourcedRecommendations() {
        AiChatResponse r = service(Map.of("AI_MODE", "mock")).chat(McpFixtures.CLIENT_SALLE_01, "token",
                new AiChatRequest("Comment est l'humidité relative en salle-01 ?", null));
        assertEquals("mock", r.mode);
        assertFalse(r.answer.isBlank());
        assertTrue(r.answer.startsWith("Mesures observées"), r.answer);
        assertTrue(r.answer.contains("Recommandations"), r.answer);
        assertTrue(r.answer.contains("humidité relative 48.0 %"), r.answer);
        assertEquals(List.of("listMyZones", "getLatestMeasurements", "searchApprovedGuidance"), r.toolsUsed);
        assertTrue(r.sources.contains("Guide température et humidité relative"), r.sources.toString());
        assertNotNull(r.conversationId);
    }

    @Test
    void mockModeExplainsTheRefusalForAZoneOutsideTheUserScope() {
        AiChatResponse r = service(Map.of()).chat(McpFixtures.CLIENT_SALLE_01, "token",
                new AiChatRequest("Quelle est l'humidité en salle-02 ?", "conv-1"));
        assertTrue(r.answer.contains("Accès à cette zone non autorisé"), r.answer);
        assertFalse(r.answer.contains("71.0"), "no data from the refused zone");
        assertEquals("conv-1", r.conversationId);
    }

    @Test
    void invalidMessagesAndConfigurationAreRejectedClearly() {
        AiChatService mock = service(Map.of("AI_MODE", "mock"));
        assertEquals(400, assertThrows(ApiException.class, () -> mock.chat(McpFixtures.ADMIN, "t", new AiChatRequest(" ", null))).getStatus());
        assertEquals(400, assertThrows(ApiException.class, () -> mock.chat(McpFixtures.ADMIN, "t", new AiChatRequest("x".repeat(1001), null))).getStatus());
        assertEquals(400, assertThrows(ApiException.class, () -> mock.chat(McpFixtures.ADMIN, "t", new AiChatRequest("ok", "bad id!"))).getStatus());
        ApiException e = assertThrows(ApiException.class, () -> service(Map.of("AI_MODE", "ollama")).chat(McpFixtures.ADMIN, "t", new AiChatRequest("ok", null)));
        assertEquals(503, e.getStatus());
        assertEquals("AI_UNAVAILABLE", e.getCode());
        assertEquals(503, assertThrows(ApiException.class, () -> service(Map.of("AI_MODE", "gpt")).chat(McpFixtures.ADMIN, "t", new AiChatRequest("ok", null))).getStatus());
    }

    // 7. the API key never reaches the logs ------------------------------------------------------------

    @Test
    void apiKeyNeverAppearsInLogsOrResponsesWhenTheModelFails() {
        String key = "sk-test-SECRET-1234567890";
        List<String> logs = new ArrayList<>();
        Handler capture = new Handler() {
            @Override public void publish(LogRecord r) {
                logs.add(r.getMessage() + (r.getThrown() == null ? "" : " " + r.getThrown()));
            }
            @Override public void flush() { }
            @Override public void close() { }
        };
        Logger root = Logger.getLogger("");
        Level previous = root.getLevel();
        root.addHandler(capture);
        root.setLevel(Level.ALL);
        try {
            AiChatService failing = service(Map.of("AI_MODE", "openai", "AI_BASE_URL", "http://127.0.0.1:9/v1", "AI_MODEL", "llama",
                    "AI_API_KEY", key, "MCP_SERVER_URL", "http://127.0.0.1:9/api/mcp"));
            failing.modelFactory = c -> { throw new IllegalStateException("cannot reach model with key " + c.apiKey()); };
            ApiException e = assertThrows(ApiException.class, () -> failing.chat(McpFixtures.ADMIN, "t", new AiChatRequest("Bonjour", null)));
            assertEquals(503, e.getStatus());
            assertFalse(e.getMessage().contains(key));

            AiChatService real = service(Map.of("AI_MODE", "openai", "AI_BASE_URL", "http://127.0.0.1:9/v1", "AI_MODEL", "llama",
                    "AI_API_KEY", key, "MCP_SERVER_URL", "http://127.0.0.1:9/api/mcp"));
            assertEquals(503, assertThrows(ApiException.class, () -> real.chat(McpFixtures.ADMIN, "t", new AiChatRequest("Bonjour", null))).getStatus());

            AiConfig config = AiConfig.of(Map.of("AI_MODE", "openai", "AI_API_KEY", key));
            config.onStart(null);
            assertFalse(config.toString().contains(key));
            assertTrue(config.describe().contains("apiKey=set"));
        } finally {
            root.removeHandler(capture);
            root.setLevel(previous);
        }
        assertFalse(logs.isEmpty(), "the failures were logged");
        for (String line : logs) assertFalse(line.contains(key), "key leaked in: " + line);
    }
}
