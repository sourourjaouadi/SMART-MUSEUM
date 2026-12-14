/*
 * Module  : MongoAiRunStore
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-14
 * Version : 1.0
 */
package tn.supcom.museum.api.ai;

import com.mongodb.MongoCommandException;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import com.mongodb.client.model.ReplaceOptions;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.bson.Document;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import static com.mongodb.client.model.Filters.and;
import static com.mongodb.client.model.Filters.eq;
import static com.mongodb.client.model.Filters.gte;
import static com.mongodb.client.model.Filters.in;
import static com.mongodb.client.model.Filters.lt;

/**
 * Executions ({@code ai_runs}) et retours ({@code ai_feedback}) dans la base de l'API, avec une expiration
 * automatique (index TTL, AI_RUNS_TTL_DAYS, 30 jours par defaut). Meme client MongoDB que les conversations.
 */
@ApplicationScoped
public class MongoAiRunStore implements AiRunStore {
    static final String RUNS = "ai_runs";
    static final String FEEDBACK = "ai_feedback";

    @Inject MongoConversationPersistence persistence;
    @Inject AiConfig config;
    private volatile MongoDatabase database;
    private final String runsName;
    private final String feedbackName;

    public MongoAiRunStore() {
        this.runsName = RUNS;
        this.feedbackName = FEEDBACK;
    }

    /** Pour les tests d'integration : base et collections explicites. */
    MongoAiRunStore(MongoDatabase database, int ttlDays, String runsName, String feedbackName) {
        this.runsName = runsName;
        this.feedbackName = feedbackName;
        this.database = database;
        createIndexes(database, ttlDays, runsName, feedbackName);
    }

    private MongoDatabase db() {
        MongoDatabase d = database;
        if (d != null) return d;
        synchronized (this) {
            if (database == null) {
                MongoDatabase created = persistence.database();
                createIndexes(created, config.runsTtlDays(), runsName, feedbackName);
                database = created;
            }
            return database;
        }
    }

    static void createIndexes(MongoDatabase db, int ttlDays, String runsName, String feedbackName) {
        long ttl = TimeUnit.DAYS.toSeconds(Math.max(1, ttlDays));
        ttlIndex(db, runsName, "ai_runs_ttl", "createdAt", ttl);
        db.getCollection(runsName).createIndex(Indexes.ascending("kind", "createdAt"), new IndexOptions().name("ai_runs_kind"));
        ttlIndex(db, feedbackName, "ai_feedback_ttl", "updatedAt", ttl);
    }

    /**
     * Cree l'index TTL ; s'il existe deja avec une autre duree (AI_RUNS_TTL_DAYS modifie), la duree est mise
     * a jour par {@code collMod} au lieu d'echouer (IndexOptionsConflict, code 85).
     */
    private static void ttlIndex(MongoDatabase db, String collection, String name, String field, long ttlSeconds) {
        try {
            db.getCollection(collection).createIndex(Indexes.ascending(field),
                    new IndexOptions().name(name).expireAfter(ttlSeconds, TimeUnit.SECONDS));
        } catch (MongoCommandException e) {
            if (e.getErrorCode() != 85) throw e;
            db.runCommand(new Document("collMod", collection)
                    .append("index", new Document("name", name).append("expireAfterSeconds", ttlSeconds)));
        }
    }

    private MongoCollection<Document> runs() {
        return db().getCollection(runsName);
    }

    private MongoCollection<Document> feedbacks() {
        return db().getCollection(feedbackName);
    }

    @Override
    public void save(AiRun run) {
        runs().insertOne(toDocument(run));
    }

    @Override
    public Optional<AiRun> find(String runId) {
        return Optional.ofNullable(runs().find(eq("_id", runId)).first()).map(MongoAiRunStore::toRun);
    }

    @Override
    public List<AiRun> between(Instant from, Instant to, int limit) {
        List<AiRun> out = new ArrayList<>();
        runs().find(and(gte("createdAt", Date.from(from)), lt("createdAt", Date.from(to))))
                .sort(new Document("createdAt", 1)).limit(limit).forEach(d -> out.add(toRun(d)));
        return out;
    }

    @Override
    public void saveFeedback(AiFeedback f) {
        feedbacks().replaceOne(eq("_id", f.runId), toDocument(f), new ReplaceOptions().upsert(true));
    }

    @Override
    public Optional<AiFeedback> feedback(String runId) {
        return Optional.ofNullable(feedbacks().find(eq("_id", runId)).first()).map(MongoAiRunStore::toFeedback);
    }

    @Override
    public List<AiFeedback> feedbackFor(List<String> runIds) {
        List<AiFeedback> out = new ArrayList<>();
        if (runIds.isEmpty()) return out;
        feedbacks().find(in("_id", runIds)).forEach(d -> out.add(toFeedback(d)));
        return out;
    }

    // ---- correspondance -----------------------------------------------------------------------------

    static Document toDocument(AiRun r) {
        List<Document> tools = new ArrayList<>();
        for (AiRun.ToolCall t : r.toolCalls) tools.add(new Document("name", t.name).append("outcome", t.outcome).append("latencyMs", t.latencyMs));
        return new Document("_id", r.runId).append("kind", r.kind).append("createdAt", date(r.createdAt))
                .append("userIdHash", r.userIdHash).append("zoneIds", r.zoneIds)
                .append("promptId", r.promptId).append("promptVersion", r.promptVersion).append("promptHash", r.promptHash)
                .append("mode", r.mode).append("model", r.model).append("embeddingModel", r.embeddingModel)
                .append("corpusHash", r.corpusHash).append("latencyMs", r.latencyMs).append("llmCalls", r.llmCalls)
                .append("inputTokens", r.inputTokens).append("outputTokens", r.outputTokens).append("toolCalls", tools)
                .append("retrievalMethod", r.retrievalMethod).append("retrievalResults", r.retrievalResults)
                .append("outcome", r.outcome).append("estimatedCost", r.estimatedCost);
    }

    static AiRun toRun(Document d) {
        AiRun r = new AiRun();
        r.runId = d.getString("_id");
        r.kind = d.getString("kind");
        r.createdAt = text(d.getDate("createdAt"));
        r.userIdHash = d.getString("userIdHash");
        List<String> zones = d.getList("zoneIds", String.class);
        r.zoneIds = zones == null ? new ArrayList<>() : new ArrayList<>(zones);
        r.promptId = d.getString("promptId");
        r.promptVersion = number(d.get("promptVersion")).intValue();
        r.promptHash = d.getString("promptHash");
        r.mode = d.getString("mode");
        r.model = d.getString("model");
        r.embeddingModel = d.getString("embeddingModel");
        r.corpusHash = d.getString("corpusHash");
        r.latencyMs = number(d.get("latencyMs")).longValue();
        r.llmCalls = number(d.get("llmCalls")).intValue();
        r.inputTokens = number(d.get("inputTokens")).longValue();
        r.outputTokens = number(d.get("outputTokens")).longValue();
        List<Document> tools = d.getList("toolCalls", Document.class);
        if (tools != null) for (Document t : tools)
            r.toolCalls.add(new AiRun.ToolCall(t.getString("name"), t.getString("outcome"), number(t.get("latencyMs")).longValue()));
        r.retrievalMethod = d.getString("retrievalMethod");
        r.retrievalResults = number(d.get("retrievalResults")).intValue();
        r.outcome = d.getString("outcome");
        Object cost = d.get("estimatedCost");
        r.estimatedCost = cost instanceof Number n ? n.doubleValue() : null;
        return r;
    }

    static Document toDocument(AiFeedback f) {
        return new Document("_id", f.runId).append("kind", f.kind).append("rating", f.rating).append("reason", f.reason)
                .append("source", f.source).append("createdAt", date(f.createdAt)).append("updatedAt", date(f.updatedAt));
    }

    static AiFeedback toFeedback(Document d) {
        AiFeedback f = new AiFeedback();
        f.runId = d.getString("_id");
        f.kind = d.getString("kind");
        f.rating = d.getString("rating");
        f.reason = d.getString("reason");
        f.source = d.getString("source");
        f.createdAt = text(d.getDate("createdAt"));
        f.updatedAt = text(d.getDate("updatedAt"));
        return f;
    }

    private static Number number(Object v) {
        return v instanceof Number n ? n : 0;
    }

    private static Date date(String iso) {
        return iso == null ? null : Date.from(Instant.parse(iso));
    }

    private static String text(Date d) {
        return d == null ? null : d.toInstant().toString();
    }
}
