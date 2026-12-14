package tn.supcom.museum.api.ai;

import com.mongodb.AuthenticationMechanism;
import com.mongodb.ConnectionString;
import com.mongodb.MongoCredential;
import com.mongodb.MongoWriteException;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.FindOneAndUpdateOptions;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import com.mongodb.client.model.ReturnDocument;
import com.mongodb.client.result.DeleteResult;
import com.mongodb.client.result.UpdateResult;
import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import org.bson.Document;

import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import java.util.UUID;

import static com.mongodb.client.model.Filters.*;
import static com.mongodb.client.model.Updates.*;

/** MongoDB adapter for conversation storage, using the existing JNOSQL_* database settings. */
@ApplicationScoped
public class MongoConversationPersistence implements ConversationStore.Persistence {
    private static final Logger LOG = Logger.getLogger(MongoConversationPersistence.class.getName());
    private static final String COLLECTION = "ai_conversations";
    private static final String KIND = "conversation";
    private static final String CAPACITY_LOCK_ID = "__ai_conversation_capacity_lock__";
    private static final Duration CAPACITY_LOCK_LEASE = Duration.ofSeconds(30);
    private static final int CONNECT_TIMEOUT_SECONDS = 5;

    private volatile MongoClient client;
    private volatile MongoCollection<Document> conversations;
    private volatile MongoDatabase database;

    public MongoConversationPersistence() {
    }

    MongoConversationPersistence(MongoClient client, String databaseName, String collectionName, boolean createIndexes) {
        if (client == null || databaseName == null || databaseName.isBlank()
                || collectionName == null || collectionName.isBlank())
            throw new IllegalArgumentException("Mongo client, database and collection are required.");
        this.client = client;
        this.database = client.getDatabase(databaseName);
        this.conversations = database.getCollection(collectionName);
        if (createIndexes) createIndexes(this.conversations);
    }

    @Override
    public ConversationStore.StoredConversation create(String userId, String id, String lockToken, Instant now,
                                                       Instant lockUntil, Duration ttl, int maxConversations) {
        MongoCollection<Document> collection = collection();
        String capacityToken = acquireCapacityLock(collection, now);
        try {
            Date cutoff = Date.from(now.minus(ttl));
            collection.deleteMany(and(eq("kind", KIND), lte("lastActivity", cutoff)));
            long active = collection.countDocuments(and(eq("kind", KIND), gt("lastActivity", cutoff)));
            for (int attempts = 0; active >= maxConversations && attempts < maxConversations; attempts++) {
                Document oldest = collection.find(and(eq("kind", KIND), gt("lastActivity", cutoff),
                                or(exists("lockedUntil", false), lte("lockedUntil", Date.from(now)))))
                        .sort(new Document("lastActivity", 1)).first();
                if (oldest == null) throw new ConversationStore.CapacityException("No inactive conversation can be evicted.");
                DeleteResult deleted = collection.deleteOne(and(eq("_id", oldest.getString("_id")),
                        eq("kind", KIND), gt("lastActivity", cutoff),
                        or(exists("lockedUntil", false), lte("lockedUntil", Date.from(now)))));
                if (deleted.getDeletedCount() == 1) active--;
            }
            if (active >= maxConversations) throw new ConversationStore.CapacityException("Conversation capacity reached.");

            Document document = new Document("_id", id)
                    .append("kind", KIND)
                    .append("userId", userId)
                    .append("createdAt", Date.from(now))
                    .append("lastActivity", Date.from(now))
                    .append("title", "")
                    .append("messagesJson", "[]")
                    .append("visibleMessagesJson", "[]")
                    .append("lockToken", lockToken)
                    .append("lockedUntil", Date.from(lockUntil));
            collection.insertOne(document);
            return stored(document);
        } catch (ConversationStore.StorageException e) {
            throw e;
        } catch (RuntimeException e) {
            throw unavailable(e);
        } finally {
            releaseCapacityLock(collection, capacityToken);
        }
    }

    @Override
    public java.util.Optional<ConversationStore.IdempotencyRecord> findIdempotency(
            String userId, String key, Instant now, Duration ttl) {
        try {
            MongoCollection<Document> collection = collection();
            collection.deleteMany(and(eq("kind", KIND), eq("userId", userId),
                    lte("lastActivity", Date.from(now.minus(ttl)))));
            Document document = collection.find(and(eq("kind", KIND), eq("userId", userId),
                    elemMatch("idempotencyRecords", eq("key", key)))).first();
            if (document == null) return java.util.Optional.empty();
            return document.getList("idempotencyRecords", Document.class).stream()
                    .filter(record -> key.equals(record.getString("key")))
                    .findFirst()
                    .map(record -> new ConversationStore.IdempotencyRecord(
                            document.getString("_id"), record.getString("requestHash"),
                            record.getString("responseJson"), record.getDate("lockUntil").toInstant(),
                            record.getString("lockToken")));
        } catch (RuntimeException e) {
            throw unavailable(e);
        }
    }

    @Override
    public boolean reserveIdempotency(String userId, String id, String lockToken, String key,
                                      String requestHash, Instant now, Instant lockUntil) {
        MongoCollection<Document> collection = collection();
        try {
            var activeClaim = and(eq("_id", id), eq("kind", KIND), eq("userId", userId),
                    eq("lockToken", lockToken), gt("lockedUntil", Date.from(now)),
                    elemMatch("idempotencyRecords", and(eq("key", key), exists("responseJson", false),
                            lte("lockUntil", Date.from(now)))));
            UpdateResult reclaimed = collection.updateOne(activeClaim,
                    combine(set("idempotencyRecords.$.requestHash", requestHash),
                            set("idempotencyRecords.$.lockToken", lockToken),
                            set("idempotencyRecords.$.lockUntil", Date.from(lockUntil))));
            if (reclaimed.getMatchedCount() == 1) return true;

            Document record = new Document("key", key)
                    .append("requestHash", requestHash)
                    .append("lockToken", lockToken)
                    .append("lockUntil", Date.from(lockUntil));
            UpdateResult inserted = collection.updateOne(and(eq("_id", id), eq("kind", KIND),
                            eq("userId", userId), eq("lockToken", lockToken),
                            gt("lockedUntil", Date.from(now)),
                            not(elemMatch("idempotencyRecords", eq("key", key)))),
                    push("idempotencyRecords", record));
            return inserted.getMatchedCount() == 1;
        } catch (MongoWriteException e) {
            if (e.getError().getCode() == 11000) return false;
            throw unavailable(e);
        } catch (RuntimeException e) {
            throw unavailable(e);
        }
    }

    @Override
    public void releaseIdempotency(String userId, String id, String lockToken, String key) {
        try {
            collection().updateOne(and(eq("_id", id), eq("kind", KIND), eq("userId", userId),
                            eq("lockToken", lockToken)),
                    pull("idempotencyRecords",
                            and(eq("key", key), eq("lockToken", lockToken), exists("responseJson", false))));
        } catch (RuntimeException e) {
            throw unavailable(e);
        }
    }

    @Override
    public java.util.Optional<ConversationStore.StoredConversation> acquire(
            String userId, String id, String lockToken, Instant now, Instant lockUntil, Duration ttl) {
        MongoCollection<Document> collection = collection();
        Date nowDate = Date.from(now);
        Document document;
        try {
            document = collection.findOneAndUpdate(and(eq("_id", id), eq("kind", KIND), eq("userId", userId),
                            gt("lastActivity", Date.from(now.minus(ttl))),
                            or(exists("lockedUntil", false), lte("lockedUntil", nowDate))),
                    combine(set("lockToken", lockToken), set("lockedUntil", Date.from(lockUntil)),
                            set("lastActivity", nowDate)),
                    new FindOneAndUpdateOptions().returnDocument(ReturnDocument.AFTER));
            if (document != null) return java.util.Optional.of(stored(document));

            boolean ownedAndActive = collection.find(and(eq("_id", id), eq("kind", KIND), eq("userId", userId),
                    gt("lastActivity", Date.from(now.minus(ttl))))).projection(new Document("_id", 1)).first() != null;
            if (ownedAndActive) throw new ConversationStore.BusyException("Conversation is already being processed.");
            return java.util.Optional.empty();
        } catch (ConversationStore.StorageException e) {
            throw e;
        } catch (RuntimeException e) {
            throw unavailable(e);
        }
    }

    @Override
    public java.util.Optional<ConversationStore.StoredConversation> read(
            String userId, String id, Instant now, Duration ttl) {
        try {
            Document document = collection().find(and(eq("_id", id), eq("kind", KIND), eq("userId", userId),
                    gt("lastActivity", Date.from(now.minus(ttl))))).first();
            return document == null ? java.util.Optional.empty() : java.util.Optional.of(stored(document));
        } catch (RuntimeException e) {
            throw unavailable(e);
        }
    }

    @Override
    public List<ConversationStore.StoredConversation> list(
            String userId, Instant now, Duration ttl, int limit) {
        try {
            List<ConversationStore.StoredConversation> result = new ArrayList<>();
            collection().find(and(eq("kind", KIND), eq("userId", userId),
                            gt("lastActivity", Date.from(now.minus(ttl)))))
                    .sort(new Document("lastActivity", -1))
                    .limit(limit)
                    .forEach(document -> result.add(stored(document)));
            return List.copyOf(result);
        } catch (RuntimeException e) {
            throw unavailable(e);
        }
    }

    @Override
    public void save(String userId, String id, String lockToken, String messagesJson,
                     String visibleMessagesJson, String title, String idempotencyKey, String responseJson,
                     Instant now, Instant lockUntil) {
        try {
            var filter = and(eq("_id", id), eq("kind", KIND), eq("userId", userId),
                    eq("lockToken", lockToken), gt("lockedUntil", Date.from(now)));
            var updates = combine(set("messagesJson", messagesJson), set("visibleMessagesJson", visibleMessagesJson),
                    set("title", title), set("lastActivity", Date.from(now)),
                    set("lockedUntil", Date.from(lockUntil)));
            if (idempotencyKey != null) {
                filter = and(filter, elemMatch("idempotencyRecords", and(eq("key", idempotencyKey),
                        eq("lockToken", lockToken), exists("responseJson", false))));
                updates = combine(updates, set("idempotencyRecords.$.responseJson", responseJson));
            }
            UpdateResult result = collection().updateOne(filter, updates);
            if (result.getMatchedCount() != 1)
                throw new ConversationStore.StorageException("Conversation claim expired before it could be saved.");
        } catch (ConversationStore.StorageException e) {
            throw e;
        } catch (RuntimeException e) {
            throw unavailable(e);
        }
    }

    @Override
    public void release(String userId, String id, String lockToken) {
        try {
            collection().updateOne(and(eq("_id", id), eq("kind", KIND), eq("userId", userId),
                            eq("lockToken", lockToken)),
                    combine(unset("lockToken"), unset("lockedUntil")));
        } catch (RuntimeException e) {
            throw unavailable(e);
        }
    }

    @Override
    public void remove(String userId, String id, String lockToken) {
        try {
            collection().deleteOne(and(eq("_id", id), eq("kind", KIND), eq("userId", userId),
                    eq("lockToken", lockToken)));
        } catch (RuntimeException e) {
            throw unavailable(e);
        }
    }

    @Override
    public int count(Instant now, Duration ttl) {
        try {
            return Math.toIntExact(collection().countDocuments(and(eq("kind", KIND),
                    gt("lastActivity", Date.from(now.minus(ttl))))));
        } catch (RuntimeException e) {
            throw unavailable(e);
        }
    }

    @PreDestroy
    void close() {
        MongoClient existing = client;
        if (existing != null) existing.close();
    }

    /** Base de l'API (meme client et memes reglages) pour les executions de l'assistant (LLMOps). */
    MongoDatabase database() {
        collection();
        return database;
    }

    private MongoCollection<Document> collection() {
        MongoCollection<Document> current = conversations;
        if (current != null) return current;
        synchronized (this) {
            if (conversations == null) initializeFromEnvironment();
            return conversations;
        }
    }

    private void initializeFromEnvironment() {
        MongoClient createdClient = null;
        try {
            Map<String, String> env = System.getenv();
            String profile = required(env, "SMART_MUSEUM_ENV").toLowerCase(Locale.ROOT);
            String host = required(env, "JNOSQL_MONGODB_HOST");
            String databaseName = required(env, "JNOSQL_DOCUMENT_DATABASE");
            validateProfile(profile, host, databaseName);

            MongoCredential credential = credential(env, profile);
            com.mongodb.MongoClientSettings.Builder settings = com.mongodb.MongoClientSettings.builder()
                    .applyConnectionString(new ConnectionString("mongodb://" + host))
                    .applyToClusterSettings(builder -> builder.serverSelectionTimeout(
                            CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS))
                    .applyToSocketSettings(builder -> builder.connectTimeout(
                                    CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                            .readTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS));
            if (credential != null) settings.credential(credential);
            createdClient = MongoClients.create(settings.build());
            MongoDatabase database = createdClient.getDatabase(databaseName);
            MongoCollection<Document> collection = database.getCollection(COLLECTION);
            createIndexes(collection);
            client = createdClient;
            this.database = database;
            conversations = collection;
        } catch (ConversationStore.StorageException e) {
            if (createdClient != null) createdClient.close();
            throw e;
        } catch (RuntimeException e) {
            if (createdClient != null) createdClient.close();
            LOG.warning("MongoDB conversation storage initialization failed: " + e.getClass().getSimpleName());
            throw new ConversationStore.StorageException("Conversation storage is unavailable.");
        }
    }

    static void createIndexes(MongoCollection<Document> collection) {
        collection.createIndex(Indexes.ascending("userId", "_id"),
                new IndexOptions().name("conversation_owner_id_idx"));
        collection.createIndex(Indexes.ascending("userId", "idempotencyRecords.key"),
                new IndexOptions().name("conversation_idempotency_user_key_idx").unique(true)
                        .partialFilterExpression(new Document("kind", KIND)
                                .append("idempotencyRecords.key", new Document("$exists", true))));
        collection.createIndex(Indexes.ascending("lastActivity"),
                new IndexOptions().name("conversation_expiration_ttl_idx")
                        .expireAfter(ConversationStore.TTL.toSeconds(), TimeUnit.SECONDS));
    }

    private static String acquireCapacityLock(MongoCollection<Document> collection, Instant now) {
        String token = UUID.randomUUID().toString();
        try {
            Document lock = collection.findOneAndUpdate(
                    and(eq("_id", CAPACITY_LOCK_ID),
                            or(exists("lockedUntil", false), lte("lockedUntil", Date.from(now)))),
                    combine(set("kind", "capacity-lock"), set("lockToken", token),
                            set("lockedUntil", Date.from(now.plus(CAPACITY_LOCK_LEASE)))),
                    new FindOneAndUpdateOptions().upsert(true).returnDocument(ReturnDocument.AFTER));
            if (lock == null || !token.equals(lock.getString("lockToken")))
                throw new ConversationStore.StorageException("Conversation capacity is being updated.");
            return token;
        } catch (MongoWriteException e) {
            if (e.getError().getCode() == 11000)
                throw new ConversationStore.StorageException("Conversation capacity is being updated.");
            throw unavailable(e);
        } catch (ConversationStore.StorageException e) {
            throw e;
        } catch (RuntimeException e) {
            throw unavailable(e);
        }
    }

    private static void releaseCapacityLock(MongoCollection<Document> collection, String token) {
        try {
            collection.updateOne(and(eq("_id", CAPACITY_LOCK_ID), eq("lockToken", token)),
                    combine(unset("lockToken"), unset("lockedUntil")));
        } catch (RuntimeException e) {
            LOG.warning("MongoDB conversation capacity lock release failed: " + e.getClass().getSimpleName());
        }
    }

    private static MongoCredential credential(Map<String, String> env, String profile) {
        String user = env.get("JNOSQL_MONGODB_USER");
        String password = env.get("JNOSQL_MONGODB_PASSWORD");
        String source = env.get("JNOSQL_MONGODB_AUTHENTICATION_SOURCE");
        boolean hasUser = present(user), hasPassword = present(password), hasSource = present(source);
        if (profile.equals("prod") && !(hasUser && hasPassword && hasSource))
            throw new ConversationStore.StorageException("Production MongoDB authentication is required.");
        if ((hasUser || hasPassword || hasSource) && !(hasUser && hasPassword && hasSource))
            throw new ConversationStore.StorageException("MongoDB authentication configuration is incomplete.");
        if (!hasUser) return null;

        MongoCredential credential = MongoCredential.createCredential(user, source, password.toCharArray());
        String mechanism = env.get("JNOSQL_MONGODB_AUTHENTICATION_MECHANISM");
        if (present(mechanism)) {
            if (!Set.of("SCRAM-SHA-256", "SCRAM-SHA-1").contains(mechanism.trim()))
                throw new ConversationStore.StorageException("MongoDB authentication mechanism is invalid.");
            credential = credential.withMechanism(AuthenticationMechanism.fromMechanismName(mechanism.trim()));
        }
        return credential;
    }

    private static void validateProfile(String profile, String host, String database) {
        if (!Set.of("dev", "prod").contains(profile))
            throw new ConversationStore.StorageException("SMART_MUSEUM_ENV must be dev or prod.");
        if (profile.equals("dev") && (!(host.equalsIgnoreCase("localhost:27018") || host.equals("127.0.0.1:27018"))
                || !database.equals("museum_m2_sandbox")))
            throw new ConversationStore.StorageException("Development must use the configured isolated MongoDB sandbox.");
        if (profile.equals("prod") && (host.toLowerCase(Locale.ROOT).contains("museum-m2-sandbox")
                || host.toLowerCase(Locale.ROOT).contains(":27018")
                || database.equalsIgnoreCase("museum_m2_sandbox") || database.equalsIgnoreCase("museum")))
            throw new ConversationStore.StorageException("Production cannot use the development MongoDB sandbox.");
    }

    private static String required(Map<String, String> env, String name) {
        String value = env.get(name);
        if (!present(value)) throw new ConversationStore.StorageException("MongoDB conversation configuration is incomplete.");
        return value.trim();
    }

    private static boolean present(String value) {
        return value != null && !value.isBlank();
    }

    private static ConversationStore.StoredConversation stored(Document document) {
        return new ConversationStore.StoredConversation(document.getString("_id"), document.getString("userId"),
                document.getDate("createdAt").toInstant(), document.getDate("lastActivity").toInstant(),
                document.getString("title"),
                document.getString("messagesJson"), document.getString("visibleMessagesJson"),
                document.getString("lockToken"));
    }

    private static ConversationStore.StorageException unavailable(RuntimeException cause) {
        LOG.warning("MongoDB conversation operation failed: " + cause.getClass().getSimpleName());
        return new ConversationStore.StorageException("Conversation storage is unavailable.");
    }

}
