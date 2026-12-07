/*
 * Module  : GeminiProviderTest
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-06
 * Version : 1.0
 *
 * Gemini provider tests against a local mock HTTP endpoint. No real Google API key and no Internet
 * access are used by the normal Maven suite. The full assistant path (LangChain4j AiServices + the
 * real MCP transport) is exercised with scripted Gemini responses.
 */
package tn.supcom.museum.api.ai;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.googleai.GoogleAiGeminiChatModel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tn.supcom.museum.api.error.ApiException;
import tn.supcom.museum.api.mcp.McpFixtures;
import tn.supcom.museum.api.mcp.McpServer;
import tn.supcom.museum.api.mcp.McpService;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class GeminiProviderTest {
    private static final String API_KEY = "gemini-test-key-not-a-real-secret";
    private static final String MCP_TOKEN = "test-user-jwt";
    private static final String MODEL = "gemini-2.5-flash";

    private HttpServer mcpServer;
    private String mcpUrl;
    private HttpServer geminiServer;
    private final AtomicInteger geminiCalls = new AtomicInteger();
    private final AtomicReference<String> lastGeminiRequest = new AtomicReference<>();

    @BeforeEach
    void startMcp() throws IOException {
        McpService mcp = McpFixtures.mcpService();
        mcpServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mcpServer.createContext("/api/mcp", exchange -> handleMcp(exchange, mcp));
        mcpServer.start();
        mcpUrl = "http://127.0.0.1:" + mcpServer.getAddress().getPort() + "/api/mcp";
    }

    @AfterEach
    void stopServers() {
        if (geminiServer != null) geminiServer.stop(0);
        if (mcpServer != null) mcpServer.stop(0);
    }

    @Test
    void validGeminiConfigurationAndModelFactoryAreObservableWithoutSecrets() {
        AiConfig config = geminiConfig("http://127.0.0.1:1234", MODEL, API_KEY);

        assertTrue(config.problem().isEmpty(), config.problem().orElse(""));
        assertEquals(AiConfig.Mode.GEMINI, config.mode().orElseThrow());
        assertEquals("gemini", config.modeName());
        assertEquals("google-gemini", config.providerName());
        assertEquals(MODEL, config.model());
        assertEquals("http://127.0.0.1:1234", config.effectiveBaseUrl());
        assertTrue(config.describe().contains("provider=google-gemini"));
        assertTrue(config.describe().contains("model=" + MODEL));
        assertTrue(config.describe().contains("apiKey=set"));
        assertFalse(config.describe().contains(API_KEY));

        assertInstanceOf(GoogleAiGeminiChatModel.class, AiChatService.buildModel(config));

        AiConfig defaults = AiConfig.of(Map.of(
                "SMART_MUSEUM_ENV", "dev",
                "AI_MODE", "gemini",
                "AI_API_KEY", API_KEY,
                "MCP_SERVER_URL", mcpUrl));
        assertTrue(defaults.problem().isEmpty(), defaults.problem().orElse(""));
        assertEquals(AiConfig.GEMINI_DEFAULT_MODEL, defaults.model());
        assertEquals(AiConfig.GEMINI_DEFAULT_BASE_URL, defaults.effectiveBaseUrl());
    }

    @Test
    void missingApiKeyIsRejectedBeforeAnyProviderCall() {
        AiConfig config = geminiConfig("http://127.0.0.1:1234", MODEL, null);
        assertTrue(config.problem().orElseThrow().contains("AI_API_KEY"));

        AtomicInteger modelBuilds = new AtomicInteger();
        AiChatService service = service(config, Duration.ofSeconds(2));
        service.modelFactory = ignored -> {
            modelBuilds.incrementAndGet();
            throw new IllegalStateException("must not be called");
        };

        ApiException error = assertThrows(ApiException.class, () -> service.chat(
                McpFixtures.CLIENT_SALLE_01, MCP_TOKEN, new AiChatRequest("Bonjour", null)));
        assertEquals(503, error.getStatus());
        assertEquals("AI_UNAVAILABLE", error.getCode());
        assertFalse(error.getMessage().contains("AI_API_KEY"));
        assertEquals(0, modelBuilds.get());
    }

    @Test
    void invalidModelConfigurationIsRejected() {
        for (String invalid : List.of("gemini 2.5 flash", "x".repeat(201), "gemini\nflash")) {
            AiConfig config = geminiConfig("http://127.0.0.1:1234", invalid, API_KEY);
            assertTrue(config.problem().orElseThrow().contains("AI_MODEL"), invalid);
        }
    }

    @Test
    void modelNotFoundIsReportedAsASanitizedProviderFailure() throws IOException {
        String baseUrl = startGemini((call, request) -> new Response(404, errorBody(
                404, "model not found: " + MODEL, "NOT_FOUND")));
        AiChatService service = service(geminiConfig(baseUrl, MODEL, API_KEY), Duration.ofSeconds(2));

        ApiException error = assertThrows(ApiException.class, () -> service.chat(
                McpFixtures.CLIENT_SALLE_01, MCP_TOKEN, new AiChatRequest("Bonjour", null)));

        assertEquals(503, error.getStatus());
        assertEquals("AI_UNAVAILABLE", error.getCode());
        assertEquals(AiChatService.UNAVAILABLE, error.getMessage());
        assertFalse(error.getMessage().contains(MODEL));
        assertFalse(error.getMessage().contains(API_KEY));
    }

    @Test
    void authenticationFailureIsSanitizedAndDoesNotFallBackToMock() throws IOException {
        String baseUrl = startGemini((call, request) -> new Response(401, errorBody(
                401, "API key not valid. Please pass a valid API key.", "UNAUTHENTICATED")));
        AiChatService service = service(geminiConfig(baseUrl, MODEL, API_KEY), Duration.ofSeconds(2));

        ApiException error;
        try (LogCapture logs = new LogCapture()) {
            error = assertThrows(ApiException.class, () -> service.chat(
                    McpFixtures.CLIENT_SALLE_01, MCP_TOKEN, new AiChatRequest("Bonjour", null)));
            for (String line : logs.lines) assertFalse(line.contains(API_KEY), line);
        }

        assertEquals(503, error.getStatus());
        assertEquals("AI_UNAVAILABLE", error.getCode());
        assertEquals(AiChatService.UNAVAILABLE, error.getMessage());
        assertFalse(error.getMessage().contains("mock"));
        assertFalse(error.getMessage().contains(API_KEY));
        assertEquals(1, geminiCalls.get(), "no hidden retry and no mock fallback");
    }

    @Test
    void rateLimitResponseIsSanitizedAndDoesNotFallBackToMock() throws IOException {
        String baseUrl = startGemini((call, request) -> new Response(429, errorBody(
                429, "Quota exceeded for metric generate_content_free_tier", "RESOURCE_EXHAUSTED")));
        AiChatService service = service(geminiConfig(baseUrl, MODEL, API_KEY), Duration.ofSeconds(2));

        ApiException error = assertThrows(ApiException.class, () -> service.chat(
                McpFixtures.CLIENT_SALLE_01, MCP_TOKEN, new AiChatRequest("Bonjour", null)));

        assertEquals(503, error.getStatus());
        assertEquals("AI_UNAVAILABLE", error.getCode());
        assertFalse(error.getMessage().contains("quota"));
        assertFalse(error.getMessage().contains("mock"));
        assertEquals(1, geminiCalls.get(), "no hidden retry");
    }

    @Test
    void requestTimeoutIsBoundedAndSanitized() throws IOException {
        String baseUrl = startGemini((call, request) -> {
            try {
                Thread.sleep(1500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return new Response(200, textBody("late answer"));
        });
        AiChatService service = service(geminiConfig(baseUrl, MODEL, API_KEY), Duration.ofMillis(400));

        long started = System.nanoTime();
        ApiException error = assertThrows(ApiException.class, () -> service.chat(
                McpFixtures.CLIENT_SALLE_01, MCP_TOKEN, new AiChatRequest("Bonjour", null)));
        long elapsedMillis = Duration.ofNanos(System.nanoTime() - started).toMillis();

        assertEquals(503, error.getStatus());
        assertEquals("AI_UNAVAILABLE", error.getCode());
        assertTrue(elapsedMillis < 5000, "timeout must be bounded, took " + elapsedMillis + " ms");
    }

    @Test
    void unavailableProviderReturnsASanitizedError() {
        AiChatService service = service(geminiConfig("http://127.0.0.1:9", MODEL, API_KEY),
                Duration.ofSeconds(2));

        ApiException error = assertThrows(ApiException.class, () -> service.chat(
                McpFixtures.CLIENT_SALLE_01, MCP_TOKEN, new AiChatRequest("Bonjour", null)));

        assertEquals(503, error.getStatus());
        assertEquals("AI_UNAVAILABLE", error.getCode());
        assertEquals(AiChatService.UNAVAILABLE, error.getMessage());
    }

    @Test
    void successfulModelResponseIsNonEmpty() throws IOException {
        String baseUrl = startGemini((call, request) -> new Response(200, textBody("Réponse Gemini de test.")));
        ChatModel model = AiChatService.buildModel(geminiConfig(baseUrl, MODEL, API_KEY), Duration.ofSeconds(2));

        String answer = model.chat("Réponds en une phrase.");

        assertEquals("Réponse Gemini de test.", answer);
        assertEquals(1, geminiCalls.get());
        assertTrue(lastGeminiRequest.get().contains("Réponds en une phrase."));
    }

    @Test
    void assistantFlowKeepsRagContextAndMcpToolOrchestrationWithGemini() throws IOException {
        String baseUrl = startGemini((call, request) -> call == 1
                ? new Response(200, functionCallBody("getLatestMeasurements",
                        "{\"zoneId\":\"salle-01\"}"))
                : new Response(200, textBody("Mesures observées : température 21.4 °C en salle-01.\n"
                        + "Recommandations : conserver une humidité relative stable (Source : Guide température et humidité relative).")));
        AiConfig config = geminiConfig(baseUrl, MODEL, API_KEY);
        AiChatService service = service(config, Duration.ofSeconds(3));

        AiChatResponse response = service.chat(McpFixtures.CLIENT_SALLE_01, MCP_TOKEN,
                new AiChatRequest("Comment est l'humidité relative en salle-01 ?", null));

        assertEquals("gemini", response.mode);
        assertFalse(response.answer.isBlank());
        assertFalse(response.answer.contains("Mode démonstration"), response.answer);
        assertTrue(response.toolsUsed.contains("getLatestMeasurements"), response.toolsUsed.toString());
        assertTrue(response.sources.contains("Guide température et humidité relative"), response.sources.toString());
        assertFalse(response.sourceReferences.isEmpty());

        String sentPrompt = lastGeminiRequest.get();
        assertTrue(sentPrompt.contains("Guide température et humidité relative"),
                "the retrieved RAG context is sent to Gemini");
        assertTrue(sentPrompt.contains("21.4") || sentPrompt.contains("functionResponse"),
                "the MCP tool result is sent back to Gemini");
        assertTrue(sentPrompt.contains("sig-gemini-test"),
                "Gemini 3 requires the returned thought_signature to be replayed with the function call");

        List<AiConversationMessage> history = service.getConversation(
                McpFixtures.CLIENT_SALLE_01, response.conversationId).messages();
        assertFalse(history.isEmpty());
        assertEquals("user", history.getFirst().role);
        assertTrue(history.stream().anyMatch(message -> message.role.equals("assistant")
                && message.content.contains("Mesures observées")));
    }

    @Test
    void geminiGeneratedArgumentsCannotBypassMcpZoneAuthorization() throws IOException {
        String baseUrl = startGemini((call, request) -> call == 1
                ? new Response(200, functionCallBody("getLatestMeasurements", "{\"zoneId\":\"salle-02\"}"))
                : new Response(200, textBody("Accès refusé : la zone demandée n'est pas autorisée.")));
        AiChatService service = service(geminiConfig(baseUrl, MODEL, API_KEY), Duration.ofSeconds(3));

        AiChatResponse response = service.chat(McpFixtures.CLIENT_SALLE_01, MCP_TOKEN,
                new AiChatRequest("Donne les mesures de la salle-02.", null));

        assertEquals("gemini", response.mode);
        assertTrue(response.toolsUsed.contains("getLatestMeasurements"), response.toolsUsed.toString());
        String secondRequest = lastGeminiRequest.get();
        assertTrue(secondRequest.contains("non autoris"), "the refusal is returned to Gemini: " + secondRequest);
        assertFalse(secondRequest.contains("71.0"), "salle-02 measurement reached the model");
        assertFalse(secondRequest.contains("sim-bme280-02"), "salle-02 device reached the model");
        assertFalse(response.answer.contains("71.0"), response.answer);
    }

    @Test
    void mockModeRemainsUsableWithoutAnyGeminiCredential() {
        AiChatService service = service(AiConfig.of(Map.of("AI_MODE", "mock")), Duration.ofSeconds(2));

        AiChatResponse response = service.chat(McpFixtures.CLIENT_SALLE_01, MCP_TOKEN,
                new AiChatRequest("Comment est l'humidité relative en salle-01 ?", null));

        assertEquals("mock", response.mode);
        assertFalse(response.answer.isBlank());
        assertTrue(response.answer.contains("Mode démonstration"));
        assertEquals(0, geminiCalls.get());
    }

    // ---- helpers ---------------------------------------------------------------------------------

    private AiConfig geminiConfig(String baseUrl, String model, String key) {
        Map<String, String> values = new HashMap<>();
        values.put("SMART_MUSEUM_ENV", "dev");
        values.put("AI_MODE", "gemini");
        if (model != null) values.put("AI_MODEL", model);
        if (key != null) values.put("AI_API_KEY", key);
        if (baseUrl != null) values.put("AI_BASE_URL", baseUrl);
        values.put("MCP_SERVER_URL", mcpUrl);
        return AiConfig.of(values);
    }

    private AiChatService service(AiConfig config, Duration timeout) {
        AiChatService service = new AiChatService();
        service.config = config;
        service.mcp = McpFixtures.mcpService();
        service.guidance = new GuidanceIndex(config);
        service.conversations = new ConversationStore(new TestConversationPersistence(), Clock.systemUTC());
        service.modelFactory = c -> AiChatService.buildModel(c, timeout);
        return service;
    }

    private String startGemini(GeminiResponder responder) throws IOException {
        geminiServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        geminiServer.createContext("/", exchange -> {
            try (exchange) {
                lastGeminiRequest.set(new String(exchange.getRequestBody().readAllBytes(),
                        StandardCharsets.UTF_8));
                int call = geminiCalls.incrementAndGet();
                Response response = responder.respond(call, lastGeminiRequest.get());
                byte[] bytes = response.body().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(response.status(), bytes.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(bytes);
                }
            } catch (Exception e) {
                // A timeout test closes the connection before the delayed response is written.
            }
        });
        geminiServer.start();
        return "http://127.0.0.1:" + geminiServer.getAddress().getPort();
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

    private static String textBody(String text) {
        return "{\"candidates\":[{\"content\":{\"role\":\"model\",\"parts\":[{\"text\":"
                + jsonString(text) + "}]},\"finishReason\":\"STOP\",\"index\":0}],"
                + "\"usageMetadata\":{\"promptTokenCount\":5,\"candidatesTokenCount\":10,"
                + "\"totalTokenCount\":15},\"modelVersion\":\"" + MODEL + "\",\"responseId\":\"test-response\"}";
    }

    private static String functionCallBody(String name, String argumentsJson) {
        return "{\"candidates\":[{\"content\":{\"role\":\"model\",\"parts\":[{\"functionCall\":{"
                + "\"name\":" + jsonString(name) + ",\"args\":" + argumentsJson + "},"
                + "\"thoughtSignature\":\"sig-gemini-test\"}]},"
                + "\"finishReason\":\"STOP\",\"index\":0}],"
                + "\"usageMetadata\":{\"promptTokenCount\":5,\"candidatesTokenCount\":5,"
                + "\"totalTokenCount\":10},\"modelVersion\":\"" + MODEL
                + "\",\"responseId\":\"test-function-call\"}";
    }

    private static String errorBody(int code, String message, String status) {
        return "{\"error\":{\"code\":" + code + ",\"message\":" + jsonString(message)
                + ",\"status\":" + jsonString(status) + "}}";
    }

    private static String jsonString(String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", "\\n").replace("\r", "\\r") + "\"";
    }

    private static final class LogCapture implements AutoCloseable {
        private final List<String> lines = new ArrayList<>();
        private final Logger logger = Logger.getLogger(AiChatService.class.getName());
        private final Level previousLevel = logger.getLevel();
        private final Handler handler = new Handler() {
            @Override public void publish(LogRecord record) {
                lines.add(record.getMessage() + (record.getThrown() == null ? "" : " " + record.getThrown()));
            }
            @Override public void flush() { }
            @Override public void close() { }
        };

        private LogCapture() {
            logger.addHandler(handler);
            logger.setLevel(Level.ALL);
        }

        @Override public void close() {
            logger.removeHandler(handler);
            logger.setLevel(previousLevel);
        }
    }

    @FunctionalInterface
    private interface GeminiResponder {
        Response respond(int call, String requestBody) throws Exception;
    }

    private record Response(int status, String body) { }
}
