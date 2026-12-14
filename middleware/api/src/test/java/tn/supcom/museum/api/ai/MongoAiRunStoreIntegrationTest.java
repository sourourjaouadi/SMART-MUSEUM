package tn.supcom.museum.api.ai;

import com.mongodb.ConnectionString;
import com.mongodb.MongoClientSettings;
import com.mongodb.MongoCredential;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoDatabase;
import org.bson.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * MongoAiRunStore sur le bac a sable MongoDB de DEV (-Dmongo.integration=true) : collections temporaires,
 * index TTL, requete par periode, upsert des retours, modification de la duree de conservation.
 */
@EnabledIfSystemProperty(named = "mongo.integration", matches = "true")
class MongoAiRunStoreIntegrationTest {
    private MongoClient client;
    private MongoDatabase database;
    private String runs;
    private String feedback;
    private MongoAiRunStore store;

    @BeforeEach
    void connect() {
        Map<String, String> env = System.getenv();
        assertEquals("dev", required(env, "SMART_MUSEUM_ENV"), "Mongo integration tests are restricted to the DEV profile.");
        String host = required(env, "JNOSQL_MONGODB_HOST");
        assertTrue(host.equalsIgnoreCase("localhost:27018") || host.equals("127.0.0.1:27018"),
                "Mongo integration tests are restricted to the local DEV sandbox.");
        String databaseName = required(env, "JNOSQL_DOCUMENT_DATABASE");
        assertEquals("museum_m2_sandbox", databaseName, "Mongo integration tests must use the DEV sandbox database.");
        client = client(env, host);
        database = client.getDatabase(databaseName);
        database.runCommand(new Document("ping", 1));
        String suffix = UUID.randomUUID().toString().replace("-", "");
        runs = "ai_runs_it_" + suffix;
        feedback = "ai_feedback_it_" + suffix;
        store = new MongoAiRunStore(database, 30, runs, feedback);
    }

    @AfterEach
    void cleanUp() {
        if (database != null) {
            database.getCollection(runs).drop();
            database.getCollection(feedback).drop();
        }
        if (client != null) client.close();
    }

    private long ttlSeconds(String collection, String index) {
        for (Document d : database.getCollection(collection).listIndexes())
            if (index.equals(d.getString("name"))) return ((Number) d.get("expireAfterSeconds")).longValue();
        throw new AssertionError("index absent : " + index);
    }

    @Test
    void savesFindsAndQueriesRunsByHalfOpenPeriod() {
        store.save(MongoAiRunStoreTest.sample("r1", "2026-12-10T08:00:00Z"));
        store.save(MongoAiRunStoreTest.sample("r2", "2026-12-11T08:00:00.250Z"));
        store.save(MongoAiRunStoreTest.sample("r3", "2026-12-14T00:00:00Z"));
        MongoAiRunStoreTest.assertSameRun(MongoAiRunStoreTest.sample("r2", "2026-12-11T08:00:00.250Z"), store.find("r2").orElseThrow());
        assertTrue(store.find("unknown").isEmpty());
        List<AiRun> period = store.between(Instant.parse("2026-12-10T00:00:00Z"), Instant.parse("2026-12-14T00:00:00Z"), 10);
        assertEquals(List.of("r1", "r2"), period.stream().map(r -> r.runId).toList());
        assertEquals(List.of("r1"), store.between(Instant.parse("2026-12-10T00:00:00Z"), Instant.parse("2026-12-14T00:00:00Z"), 1)
                .stream().map(r -> r.runId).toList());
    }

    @Test
    void feedbackIsUpsertedPerRunAndListedByRunIds() {
        AiFeedback f = new AiFeedback();
        f.runId = "r1";
        f.kind = AiRun.CHAT;
        f.rating = AiFeedback.UP;
        f.source = AiFeedback.SOURCE_USER;
        f.createdAt = "2026-12-14T10:00:00Z";
        f.updatedAt = "2026-12-14T10:00:00Z";
        store.saveFeedback(f);
        f.rating = AiFeedback.DOWN;
        f.updatedAt = "2026-12-14T10:05:00Z";
        store.saveFeedback(f);
        assertEquals(1, database.getCollection(feedback).countDocuments());
        assertEquals("down", store.feedback("r1").orElseThrow().rating);
        assertEquals(List.of("r1"), store.feedbackFor(List.of("r1", "r9")).stream().map(x -> x.runId).toList());
        assertTrue(store.feedbackFor(List.of()).isEmpty());
    }

    @Test
    void ttlIndexesExistAndAChangedRetentionIsAppliedInsteadOfFailing() {
        assertEquals(TimeUnit.DAYS.toSeconds(30), ttlSeconds(runs, "ai_runs_ttl"));
        assertEquals(TimeUnit.DAYS.toSeconds(30), ttlSeconds(feedback, "ai_feedback_ttl"));
        new MongoAiRunStore(database, 7, runs, feedback);
        assertEquals(TimeUnit.DAYS.toSeconds(7), ttlSeconds(runs, "ai_runs_ttl"));
        assertEquals(TimeUnit.DAYS.toSeconds(7), ttlSeconds(feedback, "ai_feedback_ttl"));
    }

    private static MongoClient client(Map<String, String> env, String host) {
        MongoClientSettings.Builder settings = MongoClientSettings.builder()
                .applyConnectionString(new ConnectionString("mongodb://" + host))
                .applyToClusterSettings(b -> b.serverSelectionTimeout(3, TimeUnit.SECONDS))
                .applyToSocketSettings(b -> b.connectTimeout(3, TimeUnit.SECONDS).readTimeout(3, TimeUnit.SECONDS));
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
}
