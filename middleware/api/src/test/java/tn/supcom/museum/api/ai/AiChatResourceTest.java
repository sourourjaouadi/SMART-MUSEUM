package tn.supcom.museum.api.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import jakarta.json.bind.JsonbException;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.core.MultivaluedHashMap;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.UriBuilder;
import jakarta.ws.rs.core.Variant;
import jakarta.ws.rs.core.Link;
import jakarta.ws.rs.SeBootstrap;
import jakarta.ws.rs.core.EntityPart;
import jakarta.ws.rs.ext.RuntimeDelegate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeAll;
import jakarta.ws.rs.core.Application;
import tn.supcom.museum.api.error.ApiException;
import tn.supcom.museum.api.error.ApiExceptionMapper;
import tn.supcom.museum.api.error.ProcessingExceptionMapper;
import tn.supcom.museum.api.mcp.McpFixtures;
import tn.supcom.museum.api.mcp.McpService;
import tn.supcom.museum.iam.model.AuthenticatedUser;

import java.lang.reflect.Proxy;
import java.lang.annotation.Annotation;
import java.net.URI;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Date;
import java.util.Locale;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class AiChatResourceTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String TOKEN = "test-user-jwt";

    @BeforeAll
    static void installResponseBuilderForUnitTests() {
        RuntimeDelegate.setInstance(new ResourceTestRuntimeDelegate());
    }

    @Test
    void createsAndContinuesConversationWithTheCompleteJsonResponseContract() throws Exception {
        AiChatResource resource = resource(service(AiConfig.of(Map.of("AI_MODE", "mock"))));
        HttpHeaders headers = headers("Bearer " + TOKEN);
        SecurityContext security = security(McpFixtures.CLIENT_SALLE_01);

        AiChatResponse first = resource.chat(new AiChatRequest(
                "Comment est le climat en salle-01 ?", null), headers, security);
        JsonNode firstJson = JSON.readTree(JSON.writeValueAsBytes(first));
        try (Response success = Response.ok(first).type(MediaType.APPLICATION_JSON_TYPE).build()) {
            assertEquals(200, success.getStatus());
            assertSame(first, success.getEntity());
        }
        assertEquals(Set.of("answer", "conversationId", "sources", "sourceReferences", "toolsUsed", "mode", "runId"),
                fieldNames(firstJson));
        assertTrue(firstJson.path("answer").asText().contains("Mesures observées"));
        assertTrue(firstJson.path("runId").asText().matches("[0-9a-f-]{36}"), "runId LLMOps (Phase 5), champ additionnel");
        assertTrue(firstJson.path("conversationId").asText().matches("[A-Za-z0-9_-]{1,64}"));
        assertEquals("mock", firstJson.path("mode").asText());
        assertTrue(firstJson.path("toolsUsed").isArray());
        assertTrue(firstJson.path("sources").isArray());
        assertTrue(firstJson.path("sourceReferences").isArray());
        assertEquals(firstJson.path("sources").get(0).asText(),
                firstJson.path("sourceReferences").get(0).path("title").asText());
        assertEquals(Set.of("title", "reference", "text", "score"),
                fieldNames(firstJson.path("sourceReferences").get(0)));

        AiChatResponse continued = resource.chat(new AiChatRequest(
                "Et les recommandations ?", first.conversationId), headers, security);
        assertEquals(first.conversationId, continued.conversationId);

        var method = AiChatResource.class.getMethod("chat", AiChatRequest.class, HttpHeaders.class, SecurityContext.class);
        assertNotNull(method.getAnnotation(POST.class));
        assertEquals("/ai", AiChatResource.class.getAnnotation(Path.class).value());
        assertEquals("/chat", method.getAnnotation(Path.class).value());
        assertEquals(MediaType.APPLICATION_JSON, method.getAnnotation(Consumes.class).value()[0]);
        assertEquals(MediaType.APPLICATION_JSON, method.getAnnotation(Produces.class).value()[0]);
    }

    @Test
    void idempotencyReplaysCommittedTurnsAcrossServiceReconstructionAndRejectsChangedPayloads() throws Exception {
        TestConversationPersistence persistence = new TestConversationPersistence();
        AiConfig config = AiConfig.of(Map.of("AI_MODE", "mock"));
        AiChatService firstService = service(config, persistence);
        AtomicInteger toolCalls = countMcpCalls(firstService);
        AiChatResource firstResource = resource(firstService);
        HttpHeaders keyedHeaders = headers("Bearer " + TOKEN, "turn-1");

        AiChatResponse first = firstResource.chat(new AiChatRequest("Question idempotente", null),
                keyedHeaders, security(McpFixtures.CLIENT_SALLE_01));
        AiChatService restartedService = service(config, persistence);
        AiChatResponse replay = resource(restartedService).chat(
                new AiChatRequest("Question idempotente", null), keyedHeaders,
                security(McpFixtures.CLIENT_SALLE_01));

        assertEquals(JSON.readTree(JSON.writeValueAsBytes(first)), JSON.readTree(JSON.writeValueAsBytes(replay)));
        assertEquals(3, toolCalls.get(), "a replay must not call MCP tools again");
        assertEquals(2, restartedService.getConversation(McpFixtures.CLIENT_SALLE_01, first.conversationId)
                .messages().size());

        ApiException conflict = assertThrows(ApiException.class, () -> firstResource.chat(
                new AiChatRequest("Different payload", null), keyedHeaders,
                security(McpFixtures.CLIENT_SALLE_01)));
        assertError(conflict, 409, "IDEMPOTENCY_CONFLICT");
        assertEquals(3, toolCalls.get());
    }

    @Test
    void idempotencyKeysAreScopedToTheAuthenticatedUser() {
        AiChatService service = service(AiConfig.of(Map.of("AI_MODE", "mock")));
        AiChatResource resource = resource(service);
        AiChatResponse first = resource.chat(new AiChatRequest("Private user question", null),
                headers("Bearer " + TOKEN, "shared-key"), security(McpFixtures.CLIENT_SALLE_01));
        AiChatResponse otherUser = resource.chat(new AiChatRequest("Private admin question", null),
                headers("Bearer " + TOKEN, "shared-key"), security(McpFixtures.ADMIN));

        assertNotEquals(first.conversationId, otherUser.conversationId);
        assertEquals("Private user question", service.getConversation(
                McpFixtures.CLIENT_SALLE_01, first.conversationId).messages().getFirst().content);
        assertEquals("Private admin question", service.getConversation(
                McpFixtures.ADMIN, otherUser.conversationId).messages().getFirst().content);
    }

    @Test
    void concurrentRequestsWithOneIdempotencyKeyDoNotRunTheAssistantTwice() throws Exception {
        AiChatService service = service(AiConfig.of(Map.of("AI_MODE", "mock")));
        AtomicInteger toolCalls = new AtomicInteger();
        CountDownLatch firstToolEntered = new CountDownLatch(1);
        CountDownLatch allowFirstTool = new CountDownLatch(1);
        McpService delegate = McpFixtures.mcpService();
        service.mcp = new McpService() {
            @Override
            public tn.supcom.museum.api.mcp.McpServer.Reply handle(
                    String body, java.util.function.Function<String, String> header,
                    tn.supcom.museum.iam.model.AuthenticatedUser user) {
                if (toolCalls.incrementAndGet() == 1) {
                    firstToolEntered.countDown();
                    try {
                        if (!allowFirstTool.await(5, TimeUnit.SECONDS))
                            throw new IllegalStateException("Timed out waiting for the test to release the first request.");
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException("Interrupted while waiting for the test.", e);
                    }
                }
                return delegate.handle(body, header, user);
            }
        };
        AiChatResource resource = resource(service);
        HttpHeaders keyedHeaders = headers("Bearer " + TOKEN, "concurrent-key");
        CompletableFuture<AiChatResponse> first = CompletableFuture.supplyAsync(() -> resource.chat(
                new AiChatRequest("Concurrent question", null), keyedHeaders,
                security(McpFixtures.CLIENT_SALLE_01)));

        assertTrue(firstToolEntered.await(5, TimeUnit.SECONDS));
        ApiException concurrent = assertThrows(ApiException.class, () -> resource.chat(
                new AiChatRequest("Concurrent question", null), keyedHeaders,
                security(McpFixtures.CLIENT_SALLE_01)));
        assertError(concurrent, 409, "IDEMPOTENCY_IN_PROGRESS");

        allowFirstTool.countDown();
        AiChatResponse completed = first.join();
        AiChatResponse replay = resource.chat(new AiChatRequest("Concurrent question", null),
                keyedHeaders, security(McpFixtures.CLIENT_SALLE_01));
        assertEquals(completed.conversationId, replay.conversationId);
        assertEquals(3, toolCalls.get());
        assertEquals(2, service.getConversation(
                McpFixtures.CLIENT_SALLE_01, completed.conversationId).messages().size());
    }

    @Test
    void missingMalformedAndInvalidRequestsReturnTheStandardClientErrorJson() throws Exception {
        AiChatResource resource = resource(service(AiConfig.of(Map.of("AI_MODE", "mock"))));
        ApiException missing = assertThrows(ApiException.class,
                () -> resource.chat(null, headers("Bearer " + TOKEN), security(McpFixtures.CLIENT_SALLE_01)));
        assertError(missing, 400, "INVALID_SCHEMA");

        ApiException invalid = assertThrows(ApiException.class,
                () -> resource.chat(new AiChatRequest("Question", "bad id!"),
                        headers("Bearer " + TOKEN), security(McpFixtures.CLIENT_SALLE_01)));
        assertError(invalid, 400, "INVALID_SCHEMA");
        ApiException invalidIdempotencyKey = assertThrows(ApiException.class,
                () -> resource.chat(new AiChatRequest("Question", null),
                        headers("Bearer " + TOKEN, "bad key"), security(McpFixtures.CLIENT_SALLE_01)));
        assertError(invalidIdempotencyKey, 400, "INVALID_SCHEMA");

        try (Response response = new ProcessingExceptionMapper().toResponse(
                new ProcessingException("sensitive malformed input",
                        new JsonbException("secret key and parser stack")))) {
            assertEquals(400, response.getStatus());
            assertEquals(MediaType.APPLICATION_JSON_TYPE, response.getMediaType());
            JsonNode body = JSON.readTree(JSON.writeValueAsBytes(response.getEntity()));
            assertEquals("INVALID_SCHEMA", body.path("error").asText());
            assertEquals("JSON invalide", body.path("message").asText());
            assertFalse(body.toString().contains("secret"));
            assertFalse(body.toString().contains("stack"));
        }
    }

    @Test
    void unauthenticatedAndUnavailableProviderRequestsHaveStableSanitizedErrors() throws Exception {
        AiChatResource unauthenticated = resource(service(AiConfig.of(Map.of("AI_MODE", "mock"))));
        ApiException unauthorized = assertThrows(ApiException.class,
                () -> unauthenticated.chat(new AiChatRequest("Question", null),
                        headers("Bearer " + TOKEN), security(null)));
        assertError(unauthorized, 401, "UNAUTHORIZED");

        String secret = "sk-test-resource-secret";
        String providerUrl = "https://provider.internal.example/v1";
        String mcpUrl = "http://127.0.0.1:9/api/mcp";
        AiConfig config = AiConfig.of(Map.of(
                "SMART_MUSEUM_ENV", "dev",
                "AI_MODE", "openai",
                "AI_BASE_URL", providerUrl,
                "AI_MODEL", "test-model",
                "AI_API_KEY", secret,
                "MCP_SERVER_URL", mcpUrl));
        AiChatService service = service(config);
        service.modelFactory = ignored -> {
            throw new IllegalStateException("credential " + secret + " " + providerUrl + " stacktrace");
        };
        List<String> logs = new ArrayList<>();
        Logger logger = Logger.getLogger(AiChatService.class.getName());
        Handler capture = new Handler() {
            @Override public void publish(LogRecord record) {
                logs.add(record.getMessage() + (record.getThrown() == null ? "" : record.getThrown().toString()));
            }
            @Override public void flush() { }
            @Override public void close() { }
        };
        Level previousLevel = logger.getLevel();
        logger.addHandler(capture);
        logger.setLevel(Level.ALL);
        try {
            ApiException unavailable = assertThrows(ApiException.class,
                    () -> resource(service).chat(new AiChatRequest("Question", null),
                            headers("Bearer " + TOKEN), security(McpFixtures.CLIENT_SALLE_01)));
            JsonNode body = assertError(unavailable, 503, "AI_UNAVAILABLE");
            assertFalse(body.toString().contains("IllegalStateException"));
            for (String sensitive : List.of(secret, providerUrl, mcpUrl, "stacktrace")) {
                assertFalse(body.toString().contains(sensitive), "response leaked " + sensitive);
                assertTrue(logs.stream().noneMatch(line -> line.contains(sensitive)), "log leaked " + sensitive);
            }
            assertFalse(body.toString().contains("Exception"));
        } finally {
            logger.removeHandler(capture);
            logger.setLevel(previousLevel);
        }
    }

    @Test
    void unknownConversationIdsUseTheSameNonDisclosingNotFoundJson() throws Exception {
        AiChatService service = service(AiConfig.of(Map.of("AI_MODE", "mock")));
        String otherUsersId = service.conversations.create("another-user").id();
        AiChatResource resource = resource(service);
        ApiException unknown = assertThrows(ApiException.class,
                () -> resource.chat(new AiChatRequest("Question", "missing-id"),
                        headers("Bearer " + TOKEN), security(McpFixtures.CLIENT_SALLE_01)));
        ApiException ownedByAnotherUser = assertThrows(ApiException.class,
                () -> resource.chat(new AiChatRequest("Question", otherUsersId),
                        headers("Bearer " + TOKEN), security(McpFixtures.CLIENT_SALLE_01)));
        assertEquals(assertError(unknown, 404, "NOT_FOUND"),
                assertError(ownedByAnotherUser, 404, "NOT_FOUND"));
    }

    @Test
    void managesOwnedConversationHistoryAcrossServiceReconstruction() throws Exception {
        TestConversationPersistence persistence = new TestConversationPersistence();
        AiConfig config = AiConfig.of(Map.of("AI_MODE", "mock"));
        AiChatService firstService = service(config, persistence);
        AiChatResponse created = firstService.chat(McpFixtures.CLIENT_SALLE_01, TOKEN,
                new AiChatRequest("Question de conservation", null));
        String anotherUsersId = firstService.conversations.create("another-user").id();

        AiChatResource reconstructedResource = resource(service(config, persistence));
        JsonNode detail = JSON.readTree(JSON.writeValueAsBytes(reconstructedResource.getConversation(
                created.conversationId, security(McpFixtures.CLIENT_SALLE_01))));
        assertEquals(created.conversationId, detail.path("conversationId").asText());
        assertEquals("Question de conservation", detail.path("title").asText());
        assertTrue(detail.path("createdAt").isTextual());
        assertTrue(detail.path("lastActivity").isTextual());
        assertEquals(2, detail.path("messages").size());
        assertEquals("user", detail.path("messages").get(0).path("role").asText());
        assertEquals("Question de conservation", detail.path("messages").get(0).path("content").asText());
        assertEquals("assistant", detail.path("messages").get(1).path("role").asText());
        assertEquals(JSON.readTree(JSON.writeValueAsString(created.sources)),
                detail.path("messages").get(1).path("sources"));
        assertEquals(JSON.readTree(JSON.writeValueAsString(created.sourceReferences)),
                detail.path("messages").get(1).path("sourceReferences"));
        assertFalse(detail.toString().contains("Question de l'utilisateur"));
        assertFalse(detail.toString().contains("Extraits de guides récupérés"));

        JsonNode summaries = JSON.readTree(JSON.writeValueAsBytes(
                reconstructedResource.listConversations(security(McpFixtures.CLIENT_SALLE_01))));
        assertEquals(1, summaries.size());
        assertEquals(created.conversationId, summaries.get(0).path("conversationId").asText());
        assertEquals("Question de conservation", summaries.get(0).path("title").asText());
        assertEquals(Set.of("conversationId", "title", "createdAt", "lastActivity"),
                fieldNames(summaries.get(0)));

        assertError(assertThrows(ApiException.class,
                () -> reconstructedResource.getConversation(anotherUsersId, security(McpFixtures.CLIENT_SALLE_01))),
                404, "NOT_FOUND");
        assertError(assertThrows(ApiException.class,
                () -> reconstructedResource.listConversations(security(null))), 401, "UNAUTHORIZED");
        assertError(assertThrows(ApiException.class,
                () -> reconstructedResource.deleteConversation(anotherUsersId,
                        security(McpFixtures.CLIENT_SALLE_01))), 404, "NOT_FOUND");

        ConversationStore.Conversation active = reconstructedResource.assistant.conversations
                .acquire(McpFixtures.CLIENT_SALLE_01.userId(), created.conversationId).orElseThrow();
        assertError(assertThrows(ApiException.class,
                () -> reconstructedResource.deleteConversation(created.conversationId,
                        security(McpFixtures.CLIENT_SALLE_01))), 409, "CONVERSATION_BUSY");
        reconstructedResource.assistant.conversations.release(active);

        try (Response deleted = reconstructedResource.deleteConversation(
                created.conversationId, security(McpFixtures.CLIENT_SALLE_01))) {
            assertEquals(204, deleted.getStatus());
            assertFalse(deleted.hasEntity());
        }
        assertError(assertThrows(ApiException.class,
                () -> reconstructedResource.getConversation(created.conversationId,
                        security(McpFixtures.CLIENT_SALLE_01))), 404, "NOT_FOUND");
        assertTrue(reconstructedResource.listConversations(security(McpFixtures.CLIENT_SALLE_01)).isEmpty());
    }

    @Test
    void successfulResponseCollectionsSerializeAsEmptyRatherThanNull() throws Exception {
        AiChatResponse response = new AiChatResponse(null, null, null, null, null, null);
        JsonNode json = JSON.readTree(JSON.writeValueAsBytes(response));
        assertEquals("", json.path("answer").asText());
        assertEquals("", json.path("mode").asText());
        assertEquals("", json.path("conversationId").asText());
        assertTrue(json.path("toolsUsed").isArray());
        assertTrue(json.path("sources").isArray());
        assertTrue(json.path("sourceReferences").isArray());
    }

    @Test
    void conversationHistoryDoesNotExposeLegacyGroundedPrompts() throws Exception {
        TestConversationPersistence persistence = new TestConversationPersistence();
        AiChatService service = service(AiConfig.of(Map.of("AI_MODE", "mock")), persistence);
        ConversationStore.Conversation conversation =
                service.conversations.create(McpFixtures.CLIENT_SALLE_01.userId());
        conversation.memory().add(UserMessage.from("Question de l'utilisateur :\nQuestion ancienne\n\n"
                + AiChatService.retrievedContextBlock(List.of(new GuidanceIndex.Hit(
                "Guide privé", "Référence interne", "Extrait interne", 0.9)))));
        conversation.memory().add(AiMessage.from("Réponse précédente"));
        service.conversations.commit(conversation);
        service.conversations.release(conversation);

        JsonNode detail = JSON.readTree(JSON.writeValueAsBytes(resource(service).getConversation(
                conversation.id(), security(McpFixtures.CLIENT_SALLE_01))));

        assertEquals("Question ancienne", detail.path("messages").get(0).path("content").asText());
        assertFalse(detail.toString().contains("Référence interne"));
        assertFalse(detail.toString().contains("Extrait interne"));
    }

    private static JsonNode assertError(ApiException error, int status, String code) throws Exception {
        try (Response response = new ApiExceptionMapper().toResponse(error)) {
            assertEquals(status, response.getStatus());
            assertEquals(MediaType.APPLICATION_JSON_TYPE, response.getMediaType());
            JsonNode body = JSON.readTree(JSON.writeValueAsBytes(response.getEntity()));
            assertEquals(Set.of("error", "message"), fieldNames(body));
            assertEquals(code, body.path("error").asText());
            assertFalse(body.path("message").asText().isBlank());
            return body;
        }
    }

    private static Set<String> fieldNames(JsonNode object) {
        var names = new java.util.HashSet<String>();
        object.fieldNames().forEachRemaining(names::add);
        return Set.copyOf(names);
    }

    private static AiChatResource resource(AiChatService service) {
        AiChatResource resource = new AiChatResource();
        resource.assistant = service;
        return resource;
    }

    private static AiChatService service(AiConfig config) {
        return service(config, new TestConversationPersistence());
    }

    private static AiChatService service(AiConfig config, TestConversationPersistence persistence) {
        AiChatService service = new AiChatService();
        service.config = config;
        service.mcp = McpFixtures.mcpService();
        service.guidance = new GuidanceIndex(config);
        service.conversations = new ConversationStore(persistence, Clock.systemUTC());
        return service;
    }

    private static HttpHeaders headers(String authorization) {
        return headers(authorization, null);
    }

    private static HttpHeaders headers(String authorization, String idempotencyKey) {
        return (HttpHeaders) Proxy.newProxyInstance(HttpHeaders.class.getClassLoader(),
                new Class<?>[]{HttpHeaders.class}, (proxy, method, args) -> {
                    if (method.getName().equals("getHeaderString")) {
                        if ("Authorization".equals(args[0])) return authorization;
                        if ("Idempotency-Key".equals(args[0])) return idempotencyKey;
                    }
                    return null;
                });
    }

    private static AtomicInteger countMcpCalls(AiChatService service) {
        AtomicInteger calls = new AtomicInteger();
        McpService delegate = McpFixtures.mcpService();
        service.mcp = new McpService() {
            @Override
            public tn.supcom.museum.api.mcp.McpServer.Reply handle(
                    String body, java.util.function.Function<String, String> header,
                    tn.supcom.museum.iam.model.AuthenticatedUser user) {
                calls.incrementAndGet();
                return delegate.handle(body, header, user);
            }
        };
        return calls;
    }

    private static SecurityContext security(AuthenticatedUser user) {
        return (SecurityContext) Proxy.newProxyInstance(SecurityContext.class.getClassLoader(),
                new Class<?>[]{SecurityContext.class}, (proxy, method, args) ->
                        method.getName().equals("getUserPrincipal") ? user : null);
    }

    private static final class ResourceTestRuntimeDelegate extends RuntimeDelegate {
        @Override public UriBuilder createUriBuilder() { throw new UnsupportedOperationException(); }
        @Override public Response.ResponseBuilder createResponseBuilder() { return new Builder(); }
        @Override public Variant.VariantListBuilder createVariantListBuilder() { throw new UnsupportedOperationException(); }
        @Override public <T> T createEndpoint(Application application, Class<T> endpointType) {
            throw new UnsupportedOperationException();
        }
        @Override public <T> RuntimeDelegate.HeaderDelegate<T> createHeaderDelegate(Class<T> type) {
            throw new UnsupportedOperationException();
        }
        @Override public Link.Builder createLinkBuilder() { throw new UnsupportedOperationException(); }
        @Override public SeBootstrap.Configuration.Builder createConfigurationBuilder() {
            throw new UnsupportedOperationException();
        }
        @Override public CompletableFuture<SeBootstrap.Instance> bootstrap(
                Application application, SeBootstrap.Configuration configuration) {
            throw new UnsupportedOperationException();
        }
        @Override public CompletableFuture<SeBootstrap.Instance> bootstrap(
                Class<? extends Application> applicationClass, SeBootstrap.Configuration configuration) {
            throw new UnsupportedOperationException();
        }
        @Override public EntityPart.Builder createEntityPartBuilder(String name) {
            throw new UnsupportedOperationException();
        }
    }

    private static final class Builder extends Response.ResponseBuilder {
        private int status = 200;
        private Object entity;
        private MediaType mediaType;

        @Override public Response build() { return new TestResponse(status, entity, mediaType); }
        @Override public Response.ResponseBuilder clone() {
            Builder copy = new Builder();
            copy.status = status;
            copy.entity = entity;
            copy.mediaType = mediaType;
            return copy;
        }
        @Override public Response.ResponseBuilder status(int status) { this.status = status; return this; }
        @Override public Response.ResponseBuilder status(int status, String reasonPhrase) {
            return status(status);
        }
        @Override public Response.ResponseBuilder entity(Object entity) { this.entity = entity; return this; }
        @Override public Response.ResponseBuilder entity(Object entity, Annotation[] annotations) {
            return entity(entity);
        }
        @Override public Response.ResponseBuilder allow(String... methods) { return this; }
        @Override public Response.ResponseBuilder allow(Set<String> methods) { return this; }
        @Override public Response.ResponseBuilder cacheControl(jakarta.ws.rs.core.CacheControl cacheControl) { return this; }
        @Override public Response.ResponseBuilder encoding(String encoding) { return this; }
        @Override public Response.ResponseBuilder header(String name, Object value) { return this; }
        @Override public Response.ResponseBuilder replaceAll(MultivaluedMap<String, Object> headers) { return this; }
        @Override public Response.ResponseBuilder language(String language) { return this; }
        @Override public Response.ResponseBuilder language(Locale language) { return this; }
        @Override public Response.ResponseBuilder type(MediaType type) { mediaType = type; return this; }
        @Override public Response.ResponseBuilder type(String type) {
            String[] parts = type.split("/", 2);
            return type(new MediaType(parts[0], parts[1]));
        }
        @Override public Response.ResponseBuilder variant(Variant variant) { return this; }
        @Override public Response.ResponseBuilder contentLocation(URI location) { return this; }
        @Override public Response.ResponseBuilder cookie(jakarta.ws.rs.core.NewCookie... cookies) { return this; }
        @Override public Response.ResponseBuilder expires(Date expires) { return this; }
        @Override public Response.ResponseBuilder lastModified(Date lastModified) { return this; }
        @Override public Response.ResponseBuilder location(URI location) { return this; }
        @Override public Response.ResponseBuilder tag(jakarta.ws.rs.core.EntityTag tag) { return this; }
        @Override public Response.ResponseBuilder tag(String tag) { return this; }
        @Override public Response.ResponseBuilder variants(Variant... variants) { return this; }
        @Override public Response.ResponseBuilder variants(List<Variant> variants) { return this; }
        @Override public Response.ResponseBuilder links(Link... links) { return this; }
        @Override public Response.ResponseBuilder link(URI uri, String rel) { return this; }
        @Override public Response.ResponseBuilder link(String uri, String rel) { return this; }
    }

    private static final class TestResponse extends Response {
        private final int status;
        private final Object entity;
        private final MediaType mediaType;
        private final MultivaluedMap<String, Object> headers = new MultivaluedHashMap<>();

        private TestResponse(int status, Object entity, MediaType mediaType) {
            this.status = status;
            this.entity = entity;
            this.mediaType = mediaType;
        }
        @Override public int getStatus() { return status; }
        @Override public StatusType getStatusInfo() { return Status.fromStatusCode(status); }
        @Override public Object getEntity() { return entity; }
        @Override public <T> T readEntity(Class<T> type) { return entity == null ? null : type.cast(entity); }
        @Override public <T> T readEntity(jakarta.ws.rs.core.GenericType<T> type) {
            @SuppressWarnings("unchecked") T value = (T) entity;
            return value;
        }
        @Override public <T> T readEntity(Class<T> type, Annotation[] annotations) { return readEntity(type); }
        @Override public <T> T readEntity(jakarta.ws.rs.core.GenericType<T> type, Annotation[] annotations) {
            return readEntity(type);
        }
        @Override public boolean hasEntity() { return entity != null; }
        @Override public boolean bufferEntity() { return false; }
        @Override public void close() { }
        @Override public MediaType getMediaType() { return mediaType; }
        @Override public Locale getLanguage() { return null; }
        @Override public int getLength() { return -1; }
        @Override public Set<String> getAllowedMethods() { return Set.of(); }
        @Override public Map<String, jakarta.ws.rs.core.NewCookie> getCookies() { return Map.of(); }
        @Override public jakarta.ws.rs.core.EntityTag getEntityTag() { return null; }
        @Override public Date getDate() { return null; }
        @Override public Date getLastModified() { return null; }
        @Override public URI getLocation() { return null; }
        @Override public Set<Link> getLinks() { return Set.of(); }
        @Override public boolean hasLink(String rel) { return false; }
        @Override public Link getLink(String rel) { return null; }
        @Override public Link.Builder getLinkBuilder(String rel) { return null; }
        @Override public MultivaluedMap<String, Object> getMetadata() { return headers; }
        @Override public MultivaluedMap<String, String> getStringHeaders() { return new MultivaluedHashMap<>(); }
        @Override public String getHeaderString(String name) { return null; }
    }
}
