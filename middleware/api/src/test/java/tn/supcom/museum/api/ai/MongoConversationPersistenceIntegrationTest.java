package tn.supcom.museum.api.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mongodb.ConnectionString;
import com.mongodb.MongoClientSettings;
import com.mongodb.MongoCredential;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoDatabase;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import org.bson.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import tn.supcom.museum.api.error.ApiException;
import tn.supcom.museum.api.mcp.McpFixtures;
import tn.supcom.museum.api.mcp.McpService;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named = "mongo.integration", matches = "true")
class MongoConversationPersistenceIntegrationTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private MongoClient firstClient;
    private MongoClient secondClient;
    private MongoDatabase database;
    private String collectionName;
    private boolean collectionInitialized;
    private TestClock clock;
    private ConversationStore firstStore;
    private ConversationStore secondStore;

    @BeforeEach
    void connectToDevelopmentSandbox() {
        Map<String, String> env = System.getenv();
        String profile = required(env, "SMART_MUSEUM_ENV");
        String host = required(env, "JNOSQL_MONGODB_HOST");
        String databaseName = required(env, "JNOSQL_DOCUMENT_DATABASE");
        assertEquals("dev", profile, "Mongo integration tests are restricted to the DEV profile.");
        assertTrue(host.equalsIgnoreCase("localhost:27018") || host.equals("127.0.0.1:27018"),
                "Mongo integration tests are restricted to the local DEV sandbox.");
        assertEquals("museum_m2_sandbox", databaseName,
                "Mongo integration tests must use the existing DEV sandbox database.");

        collectionName = "ai_conversations_it_" + UUID.randomUUID().toString().replace("-", "");
        firstClient = client(env, host);
        secondClient = client(env, host);
        database = firstClient.getDatabase(databaseName);
        database.runCommand(new Document("ping", 1));
        MongoConversationPersistence firstPersistence =
                new MongoConversationPersistence(firstClient, databaseName, collectionName, true);
        MongoConversationPersistence secondPersistence =
                new MongoConversationPersistence(secondClient, databaseName, collectionName, true);
        collectionInitialized = true;
        clock = new TestClock(Instant.now());
        firstStore = new ConversationStore(firstPersistence, clock);
        secondStore = new ConversationStore(secondPersistence, clock);
    }

    @AfterEach
    void cleanUpTestCollection() {
        if (collectionInitialized) database.getCollection(collectionName).drop();
        if (firstClient != null) firstClient.close();
        if (secondClient != null) secondClient.close();
    }

    @Test
    void retrievesConversationFromASecondPersistenceInstance() {
        ConversationStore.Conversation created = firstStore.create("restart-user");
        created.memory().add(UserMessage.from("question before restart"));
        created.memory().add(AiMessage.from("answer before restart"));
        GuidanceIndex.Hit source = new GuidanceIndex.Hit(
                "Approved guide", "DOC-01", "Persisted source excerpt", 0.9);
        created.recordLatestAnswerSources(java.util.List.of(source));
        firstStore.commit(created);
        firstStore.release(created);

        ConversationStore.Conversation restored =
                secondStore.acquire("restart-user", created.id()).orElseThrow();

        assertEquals(2, restored.memory().messages().size());
        assertEquals(created.id(), restored.id());
        Document stored = database.getCollection(collectionName)
                .find(new Document("_id", created.id())).first();
        assertNotNull(stored);
        assertEquals("restart-user", stored.getString("userId"));
        assertEquals("question before restart", stored.getString("title"));
        assertNotNull(stored.getDate("createdAt"));
        assertNotNull(stored.getDate("lastActivity"));
        assertEquals(source, secondStore.snapshot("restart-user", created.id()).orElseThrow()
                .messages().get(1).sourceReferences.getFirst());
        secondStore.release(restored);
    }

    @Test
    void isolatesUsersAndReturnsTheSameMissingResultForExpiredAndUnknownIds() {
        ConversationStore.Conversation created = firstStore.create("owner");
        created.memory().add(UserMessage.from("private history"));
        firstStore.commit(created);
        firstStore.release(created);

        assertTrue(secondStore.find("other-user", created.id()).isEmpty());
        assertTrue(secondStore.find("owner", "unknown-conversation").isEmpty());
        ConversationStore.Conversation ownerAccess = secondStore.acquire("owner", created.id()).orElseThrow();
        secondStore.release(ownerAccess);
    }

    @Test
    void listsOnlyOwnedConversationsAndDeletesOnlyTheOwnedConversation() {
        ConversationStore.Conversation owned = firstStore.create("owner");
        firstStore.commit(owned);
        firstStore.release(owned);
        ConversationStore.Conversation privateToAnotherUser = firstStore.create("other-owner");
        firstStore.commit(privateToAnotherUser);
        firstStore.release(privateToAnotherUser);

        assertEquals(1, secondStore.list("owner").size());
        assertEquals(owned.id(), secondStore.list("owner").getFirst().id());
        assertFalse(secondStore.delete("owner", privateToAnotherUser.id()));
        assertTrue(secondStore.find("other-owner", privateToAnotherUser.id()).isPresent());
        assertTrue(secondStore.delete("owner", owned.id()));
        assertTrue(secondStore.find("owner", owned.id()).isEmpty());
    }

    @Test
    void enforcesExpirationAndTenMessageHistoryLimitAcrossInstances() {
        ConversationStore.Conversation created = firstStore.create("owner");
        for (int i = 0; i < 12; i++) created.memory().add(UserMessage.from("message-" + i));
        firstStore.commit(created);
        firstStore.release(created);

        ConversationStore.Conversation restored = secondStore.find("owner", created.id()).orElseThrow();
        assertEquals(10, restored.memory().messages().size());
        assertEquals("message-2", ((UserMessage) restored.memory().messages().getFirst()).singleText());

        clock.advance(Duration.ofMinutes(31));
        assertTrue(secondStore.acquire("owner", created.id()).isEmpty());
    }

    @Test
    void readsLegacyMongoDocumentsWithoutTitleOrVisibleMessageMetadata() {
        Instant now = clock.instant();
        String oldMessages = new dev.langchain4j.data.message.JacksonChatMessageJsonCodec().messagesToJson(
                java.util.List.of(
                        dev.langchain4j.data.message.UserMessage.from("legacy user question"),
                        dev.langchain4j.data.message.AiMessage.from("legacy assistant answer")));
        database.getCollection(collectionName).insertOne(new Document("_id", "legacy-conversation")
                .append("kind", "conversation")
                .append("userId", "legacy-owner")
                .append("createdAt", java.util.Date.from(now))
                .append("lastActivity", java.util.Date.from(now))
                .append("messagesJson", oldMessages));

        ConversationStore.Snapshot snapshot = secondStore.snapshot("legacy-owner", "legacy-conversation")
                .orElseThrow();

        assertEquals("legacy user question", snapshot.messages().getFirst().content);
        assertEquals("legacy assistant answer", snapshot.messages().get(1).content);
        assertEquals("legacy user question", snapshot.metadata().title());
        assertTrue(secondStore.acquire("owner", "unknown-conversation").isEmpty());
    }

    @Test
    void serializesConcurrentTurnsWithoutOverwritingTheCommittedTurn() {
        ConversationStore.Conversation created = firstStore.create("owner");
        firstStore.commit(created);
        firstStore.release(created);

        ConversationStore.Conversation active = firstStore.acquire("owner", created.id()).orElseThrow();
        assertThrows(ConversationStore.BusyException.class,
                () -> secondStore.acquire("owner", created.id()));
        active.memory().add(UserMessage.from("successful first turn"));
        firstStore.commit(active);
        firstStore.release(active);

        ConversationStore.Conversation nextTurn = secondStore.acquire("owner", created.id()).orElseThrow();
        assertEquals("successful first turn",
                ((UserMessage) nextTurn.memory().messages().getFirst()).singleText());
        nextTurn.memory().add(UserMessage.from("successful second turn"));
        secondStore.commit(nextTurn);
        secondStore.release(nextTurn);

        assertEquals(2, firstStore.find("owner", created.id()).orElseThrow().memory().messages().size());
    }

    @Test
    void replaysCommittedIdempotentTurnsAcrossPersistenceInstancesAndScopesKeysByUser() throws Exception {
        AiConfig config = AiConfig.of(Map.of("AI_MODE", "mock"));
        AiChatService firstService = assistant(config, firstStore);
        AiChatRequest request = new AiChatRequest("Persisted idempotent question", null);
        AiChatResponse first = firstService.chat(McpFixtures.CLIENT_SALLE_01, "token", request, "mongo-key-1");

        AiChatService restartedService = assistant(config, secondStore);
        AiChatResponse replay = restartedService.chat(
                McpFixtures.CLIENT_SALLE_01, "token", request, "mongo-key-1");
        assertEquals(JSON.readTree(JSON.writeValueAsBytes(first)), JSON.readTree(JSON.writeValueAsBytes(replay)));
        assertEquals(2, secondStore.snapshot(McpFixtures.CLIENT_SALLE_01.userId(), first.conversationId).orElseThrow()
                .messages().size());

        AiChatResponse otherUser = restartedService.chat(
                McpFixtures.ADMIN, "token", request, "mongo-key-1");
        assertNotEquals(first.conversationId, otherUser.conversationId);
        assertEquals("Persisted idempotent question", secondStore.snapshot(
                McpFixtures.ADMIN.userId(), otherUser.conversationId).orElseThrow().messages().getFirst().content);

        List<Document> indexes = database.getCollection(collectionName).listIndexes().into(new java.util.ArrayList<>());
        assertTrue(indexes.stream().anyMatch(index ->
                "conversation_idempotency_user_key_idx".equals(index.getString("name"))));
    }

    @Test
    void enforcesIdempotencyAcrossConcurrentPersistenceInstances() throws Exception {
        AiConfig config = AiConfig.of(Map.of("AI_MODE", "mock"));
        AiChatService firstService = assistant(config, firstStore);
        AiChatService secondService = assistant(config, secondStore);
        AtomicInteger toolCalls = new AtomicInteger();
        CountDownLatch firstToolEntered = new CountDownLatch(1);
        CountDownLatch allowFirstTool = new CountDownLatch(1);
        McpService delegate = McpFixtures.mcpService();
        firstService.mcp = new McpService() {
            @Override
            public tn.supcom.museum.api.mcp.McpServer.Reply handle(
                    String body, java.util.function.Function<String, String> header,
                    tn.supcom.museum.iam.model.AuthenticatedUser user) {
                if (toolCalls.incrementAndGet() == 1) {
                    firstToolEntered.countDown();
                    try {
                        if (!allowFirstTool.await(5, TimeUnit.SECONDS))
                            throw new IllegalStateException("Timed out waiting for the integration test.");
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException("Integration test was interrupted.", e);
                    }
                }
                return delegate.handle(body, header, user);
            }
        };
        AiChatRequest request = new AiChatRequest("Concurrent persisted request", null);
        CompletableFuture<AiChatResponse> first = CompletableFuture.supplyAsync(() -> firstService.chat(
                McpFixtures.CLIENT_SALLE_01, "token", request, "mongo-concurrent-key"));

        assertTrue(firstToolEntered.await(5, TimeUnit.SECONDS));
        ApiException pending = assertThrows(ApiException.class, () -> secondService.chat(
                McpFixtures.CLIENT_SALLE_01, "token", request, "mongo-concurrent-key"));
        assertEquals("IDEMPOTENCY_IN_PROGRESS", pending.getCode());

        allowFirstTool.countDown();
        AiChatResponse committed = first.join();
        AiChatResponse replay = secondService.chat(
                McpFixtures.CLIENT_SALLE_01, "token", request, "mongo-concurrent-key");
        assertEquals(committed.conversationId, replay.conversationId);
        assertEquals(3, toolCalls.get());
        assertEquals(2, secondStore.snapshot(McpFixtures.CLIENT_SALLE_01.userId(), committed.conversationId)
                .orElseThrow().messages().size());
    }

    private static AiChatService assistant(AiConfig config, ConversationStore store) {
        AiChatService service = new AiChatService();
        service.config = config;
        service.mcp = McpFixtures.mcpService();
        service.guidance = new GuidanceIndex(config);
        service.conversations = store;
        return service;
    }

    private static MongoClient client(Map<String, String> env, String host) {
        MongoClientSettings.Builder settings = MongoClientSettings.builder()
                .applyConnectionString(new ConnectionString("mongodb://" + host))
                .applyToClusterSettings(builder -> builder.serverSelectionTimeout(3, TimeUnit.SECONDS))
                .applyToSocketSettings(builder -> builder.connectTimeout(3, TimeUnit.SECONDS)
                        .readTimeout(3, TimeUnit.SECONDS));
        String user = env.get("JNOSQL_MONGODB_USER");
        String password = env.get("JNOSQL_MONGODB_PASSWORD");
        String source = env.get("JNOSQL_MONGODB_AUTHENTICATION_SOURCE");
        if (present(user) || present(password) || present(source)) {
            assertTrue(present(user) && present(password) && present(source),
                    "DEV MongoDB authentication variables must be configured together.");
            MongoCredential credential = MongoCredential.createCredential(user, source, password.toCharArray());
            String mechanism = env.get("JNOSQL_MONGODB_AUTHENTICATION_MECHANISM");
            if (present(mechanism)) credential = credential.withMechanism(
                    com.mongodb.AuthenticationMechanism.fromMechanismName(mechanism.trim()));
            settings.credential(credential);
        }
        return MongoClients.create(settings.build());
    }

    private static String required(Map<String, String> env, String name) {
        String value = env.get(name);
        if (value == null || value.isBlank())
            throw new IllegalStateException("Set " + name + " to run the opt-in Mongo integration tests.");
        return value.trim();
    }

    private static boolean present(String value) {
        return value != null && !value.isBlank();
    }

    private static final class TestClock extends Clock {
        private Instant current;

        private TestClock(Instant current) {
            this.current = current;
        }

        void advance(Duration duration) {
            current = current.plus(duration);
        }

        @Override public ZoneId getZone() { return ZoneId.of("UTC"); }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return current; }
    }
}
