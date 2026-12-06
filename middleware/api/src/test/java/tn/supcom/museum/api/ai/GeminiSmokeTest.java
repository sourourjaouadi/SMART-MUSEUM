/*
 * Module  : GeminiSmokeTest
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-06
 * Version : 1.0
 *
 * Opt-in real Gemini smoke test. It is skipped by the normal Maven suite and only runs with:
 *   mvn -pl api -am -Dtest=GeminiSmokeTest -Dgemini.smoke=true test
 * and a real AI_API_KEY (or GEMINI_API_KEY) in the process environment.
 *
 * The key is never printed. The test fails clearly if Gemini is unavailable.
 */
package tn.supcom.museum.api.ai;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.langchain4j.model.chat.ChatModel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import tn.supcom.museum.api.mcp.McpFixtures;
import tn.supcom.museum.api.mcp.McpServer;
import tn.supcom.museum.api.mcp.McpService;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@EnabledIfSystemProperty(named = "gemini.smoke", matches = "true")
class GeminiSmokeTest {
    private static final String MCP_TOKEN = "gemini-smoke-user-jwt";
    private HttpServer mcpServer;

    @AfterEach
    void stopMcp() {
        if (mcpServer != null) mcpServer.stop(0);
    }

    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    void realGeminiModelReturnsANonEmptyAnswer() {
        ChatModel model = AiChatService.buildModel(realConfig(), Duration.ofSeconds(45));

        String answer = model.chat("Réponds en une phrase courte : la conservation préventive sert à protéger les collections.");

        System.out.println("Gemini smoke: provider=google-gemini model=" + realModel());
        System.out.println("Gemini smoke: answerLength=" + answer.length());
        assertNotNull(answer);
        assertFalse(answer.isBlank(), "Gemini returned an empty answer");
    }

    @Test
    @Timeout(value = 90, unit = TimeUnit.SECONDS)
    void realGeminiAssistantFlowDoesNotReturnAMockAnswer() throws IOException {
        startMcp();
        Map<String, String> values = realValues();
        values.put("MCP_SERVER_URL", "http://127.0.0.1:" + mcpServer.getAddress().getPort() + "/api/mcp");
        AiConfig config = AiConfig.of(values);

        AiChatService service = new AiChatService();
        service.config = config;
        service.mcp = McpFixtures.mcpService();
        service.guidance = new GuidanceIndex(config);
        service.conversations = new ConversationStore(new TestConversationPersistence(), Clock.systemUTC());

        AiChatResponse response = service.chat(McpFixtures.CLIENT_SALLE_01, MCP_TOKEN,
                new AiChatRequest("Comment est l'humidité relative en salle-01 ?", null));

        System.out.println("Gemini smoke: provider=" + config.providerName() + " model=" + config.model()
                + " mode=" + response.mode + " tools=" + response.toolsUsed + " sources=" + response.sources);
        assertEquals("gemini", response.mode);
        assertFalse(response.answer.isBlank());
        assertFalse(response.answer.contains("Mode démonstration"));
        List<AiConversationMessage> history = service.getConversation(
                McpFixtures.CLIENT_SALLE_01, response.conversationId).messages();
        assertFalse(history.isEmpty(), "conversation history is preserved");
        assertEquals("user", history.getFirst().role);
    }

    private static AiConfig realConfig() {
        return AiConfig.of(realValues());
    }

    private static Map<String, String> realValues() {
        String key = firstNonBlank(System.getenv("AI_API_KEY"), System.getenv("GEMINI_API_KEY"));
        assumeTrue(key != null, "AI_API_KEY or GEMINI_API_KEY must be set for the Gemini smoke test");
        Map<String, String> values = new HashMap<>();
        values.put("SMART_MUSEUM_ENV", "dev");
        values.put("AI_MODE", "gemini");
        values.put("AI_API_KEY", key);
        String model = System.getenv("AI_MODEL");
        if (model != null && !model.isBlank()) values.put("AI_MODEL", model.trim());
        String baseUrl = System.getenv("AI_BASE_URL");
        if (baseUrl != null && !baseUrl.isBlank()) values.put("AI_BASE_URL", baseUrl.trim());
        String embeddings = System.getenv("AI_EMBEDDING_MODEL");
        if (embeddings != null && !embeddings.isBlank()) values.put("AI_EMBEDDING_MODEL", embeddings.trim());
        values.put("MCP_SERVER_URL", "http://127.0.0.1:9/api/mcp");
        return values;
    }

    private static String realModel() {
        String model = System.getenv("AI_MODEL");
        return model == null || model.isBlank() ? AiConfig.GEMINI_DEFAULT_MODEL : model.trim();
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) if (value != null && !value.isBlank()) return value.trim();
        return null;
    }

    private void startMcp() throws IOException {
        McpService mcp = McpFixtures.mcpService();
        mcpServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mcpServer.createContext("/api/mcp", exchange -> handleMcp(exchange, mcp));
        mcpServer.start();
    }

    private void handleMcp(HttpExchange exchange, McpService mcp) throws IOException {
        try (exchange) {
            if (!"POST".equals(exchange.getRequestMethod())) {
                exchange.sendResponseHeaders(405, -1);
                return;
            }
            if (!("Bearer " + MCP_TOKEN).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                exchange.sendResponseHeaders(401, -1);
                return;
            }
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            McpServer.Reply reply = mcp.handle(body, exchange.getRequestHeaders()::getFirst,
                    McpFixtures.CLIENT_SALLE_01);
            reply.headers().forEach((name, value) -> exchange.getResponseHeaders().add(name, value));
            if (reply.body() == null) {
                exchange.sendResponseHeaders(reply.status(), -1);
                return;
            }
            byte[] bytes = reply.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(reply.status(), bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        }
    }
}
