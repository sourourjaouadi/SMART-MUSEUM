/*
 * Module  : AiChatServiceTest
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-04
 * Version : 1.0
 */
package tn.supcom.museum.api.ai;

import org.junit.jupiter.api.Test;
import dev.langchain4j.model.ollama.OllamaChatModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import tn.supcom.museum.api.error.ApiException;
import tn.supcom.museum.api.mcp.McpFixtures;
import tn.supcom.museum.api.mcp.McpService;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;

import static org.junit.jupiter.api.Assertions.*;

class AiChatServiceTest {
    private static AiChatService service(Map<String, String> env) {
        AiChatService service = new AiChatService();
        service.config = AiConfig.of(env);
        service.mcp = McpFixtures.mcpService();
        service.guidance = new GuidanceIndex(service.config);
        service.conversations = new ConversationStore(new TestConversationPersistence(), Clock.systemUTC());
        return service;
    }

    @Test
    void selectsTheConfiguredLangChain4jProviderWithoutNetworkCalls() {
        AiConfig ollama = AiConfig.of(Map.of("SMART_MUSEUM_ENV", "dev", "AI_MODE", "ollama",
                "AI_BASE_URL", "http://localhost:11434", "AI_MODEL", "llama3.2",
                "MCP_SERVER_URL", "http://localhost:8080/api/mcp"));
        AiConfig openAi = AiConfig.of(Map.of("SMART_MUSEUM_ENV", "prod", "AI_MODE", "openai",
                "AI_BASE_URL", "https://provider.example.test/v1", "AI_MODEL", "model-id",
                "AI_API_KEY", "test-key", "MCP_SERVER_URL", "https://api.example.test/api/mcp"));

        assertInstanceOf(OllamaChatModel.class, AiChatService.buildModel(ollama));
        assertInstanceOf(OpenAiChatModel.class, AiChatService.buildModel(openAi));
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
        assertTrue(r.sourceReferences.stream().anyMatch(hit -> hit.reference().startsWith("Source")));
        assertNotNull(r.answer);
        assertNotNull(r.toolsUsed);
        assertNotNull(r.sources);
        assertNotNull(r.sourceReferences);
        assertNotNull(r.mode);
        assertNotNull(r.conversationId);
        assertTrue(r.conversationId.matches("[A-Za-z0-9_-]{1,64}"));
    }

    @Test
    void serviceReplaysSuccessfulIdempotentTurnsWithoutCallingMcpAgain() {
        TestConversationPersistence persistence = new TestConversationPersistence();
        AiChatService service = service(Map.of("AI_MODE", "mock"));
        service.conversations = new ConversationStore(persistence, Clock.systemUTC());
        AtomicInteger toolCalls = new AtomicInteger();
        McpService delegate = McpFixtures.mcpService();
        service.mcp = new McpService() {
            @Override
            public tn.supcom.museum.api.mcp.McpServer.Reply handle(
                    String body, java.util.function.Function<String, String> header,
                    tn.supcom.museum.iam.model.AuthenticatedUser user) {
                toolCalls.incrementAndGet();
                return delegate.handle(body, header, user);
            }
        };
        AiChatRequest request = new AiChatRequest("Question stable", null);

        AiChatResponse first = service.chat(McpFixtures.CLIENT_SALLE_01, "token", request, "service-key");
        AiChatResponse replay = service.chat(McpFixtures.CLIENT_SALLE_01, "token", request, "service-key");

        assertEquals(first.conversationId, replay.conversationId);
        assertEquals(first.answer, replay.answer);
        assertEquals(3, toolCalls.get());
        assertEquals(2, service.getConversation(
                McpFixtures.CLIENT_SALLE_01, first.conversationId).messages().size());

        ApiException conflict = assertThrows(ApiException.class, () -> service.chat(
                McpFixtures.CLIENT_SALLE_01, "token",
                new AiChatRequest("Changed payload", null), "service-key"));
        assertEquals("IDEMPOTENCY_CONFLICT", conflict.getCode());
        assertEquals(3, toolCalls.get());
    }

    @Test
    void failedProviderTurnReleasesItsIdempotencyKeyForANewAttempt() {
        TestConversationPersistence persistence = new TestConversationPersistence();
        AiConfig providerConfig = AiConfig.of(Map.of(
                "SMART_MUSEUM_ENV", "dev",
                "AI_MODE", "ollama",
                "AI_BASE_URL", "http://localhost:11434",
                "AI_MODEL", "llama3.2",
                "MCP_SERVER_URL", "http://localhost:8080/api/mcp"));
        AiChatService service = service(Map.of("AI_MODE", "mock"));
        service.config = providerConfig;
        service.guidance = new GuidanceIndex(providerConfig) {
            @Override public List<Hit> search(String query, int k) { return List.of(); }
        };
        service.conversations = new ConversationStore(persistence, Clock.systemUTC());
        service.modelFactory = ignored -> { throw new IllegalStateException("provider unavailable"); };
        AiChatRequest request = new AiChatRequest("Retry after unavailable provider", null);

        ApiException unavailable = assertThrows(ApiException.class, () -> service.chat(
                McpFixtures.CLIENT_SALLE_01, "token", request, "retry-provider-key"));
        assertEquals(503, unavailable.getStatus());

        service.config = AiConfig.of(Map.of("AI_MODE", "mock"));
        AiChatResponse retried = service.chat(
                McpFixtures.CLIENT_SALLE_01, "token", request, "retry-provider-key");
        assertEquals("mock", retried.mode);
        assertEquals(2, service.getConversation(
                McpFixtures.CLIENT_SALLE_01, retried.conversationId).messages().size());
    }

    @Test
    void mockModeExplainsTheRefusalForAZoneOutsideTheUserScope() {
        AiChatService service = service(Map.of());
        AiChatResponse first = service.chat(McpFixtures.CLIENT_SALLE_01, "token",
                new AiChatRequest("Comment est l'humidité en salle-01 ?", null));
        AiChatResponse r = service.chat(McpFixtures.CLIENT_SALLE_01, "token",
                new AiChatRequest("Quelle est l'humidité en salle-02 ?", first.conversationId));
        assertTrue(r.answer.contains("Accès à cette zone non autorisé"), r.answer);
        assertFalse(r.answer.contains("71.0"), "no data from the refused zone");
        assertEquals(first.conversationId, r.conversationId);
        assertTrue(service.conversations.find(McpFixtures.CLIENT_SALLE_01.userId(), r.conversationId)
                .orElseThrow().memory().messages().size() >= 4);
    }

    @Test
    void mockModeKeepsItsMcpRetrievalAndSourceMetadataIndependent() {
        AiChatService service = service(Map.of("AI_MODE", "mock"));
        service.guidance = new GuidanceIndex(AiConfig.of(Map.of("AI_MODE", "mock"))) {
            @Override public List<Hit> search(String query, int k) {
                throw new IllegalStateException("RAG integration unavailable");
            }
        };

        AiChatResponse response = service.chat(McpFixtures.CLIENT_SALLE_01, "token",
                new AiChatRequest("humidité relative salle-01", null));

        assertEquals("mock", response.mode);
        assertTrue(response.sources.contains("Guide température et humidité relative"));
        assertTrue(response.sourceReferences.stream().anyMatch(hit -> hit.reference().startsWith("Source")));
    }

    @Test
    void mockModeRejectsUnknownExpiredAndOtherUsersConversations() {
        AiChatService service = service(Map.of("AI_MODE", "mock"));
        ApiException unknown = assertThrows(ApiException.class, () -> service.chat(McpFixtures.CLIENT_SALLE_01, "token",
                new AiChatRequest("Question", "unknown-id")));
        assertEquals(404, unknown.getStatus());

        AiChatResponse created = service.chat(McpFixtures.CLIENT_SALLE_01, "token", new AiChatRequest("Question", null));
        assertEquals(created.conversationId, service.chat(McpFixtures.CLIENT_SALLE_01, "token",
                new AiChatRequest("Suite", created.conversationId)).conversationId);
        assertEquals(404, assertThrows(ApiException.class, () -> service.chat(McpFixtures.ADMIN, "token",
                new AiChatRequest("Question", created.conversationId))).getStatus());

        AdjustableClock clock = new AdjustableClock(Instant.parse("2026-01-01T00:00:00Z"));
        service.conversations = new ConversationStore(new TestConversationPersistence(), clock);
        ConversationStore.Conversation expiring = service.conversations.create(McpFixtures.CLIENT_SALLE_01.userId());
        clock.advance(Duration.ofMinutes(31));
        ApiException expired = assertThrows(ApiException.class, () -> service.chat(McpFixtures.CLIENT_SALLE_01, "token",
                new AiChatRequest("Question", expiring.id())));
        assertEquals(404, expired.getStatus());
        assertEquals(unknown.getMessage(), expired.getMessage());
    }

    @Test
    void unauthenticatedServiceCallsAreRejected() {
        ApiException error = assertThrows(ApiException.class, () -> service(Map.of("AI_MODE", "mock"))
                .chat(null, null, new AiChatRequest("Question", null)));
        assertEquals(401, error.getStatus());
    }

    @Test
    void databaseFailuresReturnTheSanitizedAssistantUnavailableResponse() {
        TestConversationPersistence persistence = new TestConversationPersistence();
        persistence.setUnavailable(true);
        AiChatService service = service(Map.of("AI_MODE", "mock"));
        service.conversations = new ConversationStore(persistence, Clock.systemUTC());

        ApiException error = assertThrows(ApiException.class, () -> service.chat(McpFixtures.ADMIN, "token",
                new AiChatRequest("Question", null)));

        assertEquals(503, error.getStatus());
        assertEquals("AI_UNAVAILABLE", error.getCode());
        assertFalse(error.getMessage().contains("database"));
        assertFalse(error.getMessage().contains("unavailable"));
    }

    @Test
    void invalidMessagesAndConfigurationAreRejectedClearly() {
        AiChatService mock = service(Map.of("AI_MODE", "mock"));
        assertEquals(400, assertThrows(ApiException.class, () -> mock.chat(McpFixtures.ADMIN, "t", new AiChatRequest(" ", null))).getStatus());
        assertEquals(400, assertThrows(ApiException.class, () -> mock.chat(McpFixtures.ADMIN, "t", new AiChatRequest("x".repeat(1001), null))).getStatus());
        assertEquals(400, assertThrows(ApiException.class, () -> mock.chat(McpFixtures.ADMIN, "t", new AiChatRequest("ok", "bad id!"))).getStatus());
        assertEquals(400, assertThrows(ApiException.class, () -> mock.chat(McpFixtures.ADMIN, "t",
                new AiChatRequest("ok", null), "bad key")).getStatus());
        ApiException e = assertThrows(ApiException.class, () -> service(Map.of("AI_MODE", "ollama")).chat(McpFixtures.ADMIN, "t", new AiChatRequest("ok", null)));
        assertEquals(503, e.getStatus());
        assertEquals("AI_UNAVAILABLE", e.getCode());
        assertEquals(503, assertThrows(ApiException.class, () -> service(Map.of("AI_MODE", "gpt")).chat(McpFixtures.ADMIN, "t", new AiChatRequest("ok", null))).getStatus());
    }

    @Test
    void invalidInputUsesTheStandardClientErrorAndNeverStartsRetrievalOrModel() {
        AiChatService service = service(Map.of("SMART_MUSEUM_ENV", "dev", "AI_MODE", "ollama",
                "AI_BASE_URL", "http://localhost:11434", "AI_MODEL", "llama3.2",
                "MCP_SERVER_URL", "http://localhost:8080/api/mcp"));
        AtomicInteger retrievalCalls = new AtomicInteger();
        AtomicInteger modelCalls = new AtomicInteger();
        service.guidance = new GuidanceIndex(service.config) {
            @Override public List<Hit> search(String query, int k) {
                retrievalCalls.incrementAndGet();
                return List.of();
            }
        };
        service.modelFactory = config -> {
            modelCalls.incrementAndGet();
            return new McpLangChain4jInteropTest.CapturingModel();
        };

        List<AiChatRequest> invalidRequests = List.of(
                new AiChatRequest(null, null),
                new AiChatRequest("  ", null),
                new AiChatRequest("x".repeat(1001), null),
                new AiChatRequest("valid message", "bad id!"));
        for (AiChatRequest request : invalidRequests) {
            ApiException error = assertThrows(ApiException.class,
                    () -> service.chat(McpFixtures.CLIENT_SALLE_01, "token", request));
            assertEquals(400, error.getStatus());
            assertEquals("INVALID_SCHEMA", error.getCode());
            assertNotNull(error.getMessage());
        }

        AiChatResource resource = new AiChatResource();
        ApiException missingBody = assertThrows(ApiException.class, () -> resource.chat(null, null, null));
        assertEquals(400, missingBody.getStatus());
        assertEquals("INVALID_SCHEMA", missingBody.getCode());

        ConversationStore.Conversation anotherUsersConversation = service.conversations.create("another-user");
        ApiException unknown = assertThrows(ApiException.class, () -> service.chat(McpFixtures.CLIENT_SALLE_01, "token",
                new AiChatRequest("valid message", "unknown-id")));
        ApiException unauthorized = assertThrows(ApiException.class, () -> service.chat(McpFixtures.CLIENT_SALLE_01, "token",
                new AiChatRequest("valid message", anotherUsersConversation.id())));
        assertEquals(404, unknown.getStatus());
        assertEquals("NOT_FOUND", unknown.getCode());
        assertEquals(unknown.getMessage(), unauthorized.getMessage());

        AdjustableClock clock = new AdjustableClock(Instant.parse("2026-01-01T00:00:00Z"));
        service.conversations = new ConversationStore(new TestConversationPersistence(), clock);
        ConversationStore.Conversation expired = service.conversations.create(McpFixtures.CLIENT_SALLE_01.userId());
        clock.advance(Duration.ofMinutes(31));
        ApiException expiredError = assertThrows(ApiException.class, () -> service.chat(McpFixtures.CLIENT_SALLE_01, "token",
                new AiChatRequest("valid message", expired.id())));
        assertEquals(404, expiredError.getStatus());
        assertEquals(unknown.getMessage(), expiredError.getMessage());
        assertEquals(0, retrievalCalls.get());
        assertEquals(0, modelCalls.get());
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
            AiChatService failing = service(Map.of("SMART_MUSEUM_ENV", "dev", "AI_MODE", "openai", "AI_BASE_URL", "http://127.0.0.1:9/v1", "AI_MODEL", "llama",
                    "AI_API_KEY", key, "MCP_SERVER_URL", "http://127.0.0.1:9/api/mcp"));
            failing.modelFactory = c -> { throw new IllegalStateException("cannot reach model with key " + c.apiKey()); };
            ApiException e = assertThrows(ApiException.class, () -> failing.chat(McpFixtures.ADMIN, "t", new AiChatRequest("Bonjour", null)));
            assertEquals(503, e.getStatus());
            assertFalse(e.getMessage().contains(key));

            AiChatService real = service(Map.of("SMART_MUSEUM_ENV", "dev", "AI_MODE", "openai", "AI_BASE_URL", "http://127.0.0.1:9/v1", "AI_MODEL", "llama",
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

    static final class AdjustableClock extends Clock {
        private Instant current;

        AdjustableClock(Instant current) { this.current = current; }
        void advance(Duration duration) { current = current.plus(duration); }
        @Override public ZoneId getZone() { return ZoneId.of("UTC"); }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return current; }
    }
}
