/*
 * Module  : MongoAlertStore
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-13
 * Version : 1.0
 */
package tn.supcom.museum.core.climate;

import com.mongodb.ErrorCategory;
import com.mongodb.MongoWriteException;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.FindOneAndUpdateOptions;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import com.mongodb.client.model.ReturnDocument;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.bson.Document;
import org.bson.conversions.Bson;
import tn.supcom.museum.core.data.MongoAccess;
import tn.supcom.museum.core.error.ApiException;
import tn.supcom.museum.core.model.Alert;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.mongodb.client.model.Filters.and;
import static com.mongodb.client.model.Filters.eq;
import static com.mongodb.client.model.Filters.in;
import static com.mongodb.client.model.Updates.combine;
import static com.mongodb.client.model.Updates.set;
import static com.mongodb.client.model.Updates.unset;

/**
 * Alertes dans MongoDB. L'unicite de l'alerte active repose sur un index unique partiel sur
 * {@code activeKey} (zoneId|property|rule), present seulement tant que l'alerte n'est pas resolue.
 */
@ApplicationScoped
public class MongoAlertStore implements AlertStore {
    static final String COLLECTION = "alerts";
    private static final int DUPLICATE_RETRIES = 3;

    @Inject
    MongoAccess mongo;

    private volatile MongoCollection<Document> alerts;

    public MongoAlertStore() {
    }

    /** Pour les tests d'integration : collection fournie, index crees. */
    MongoAlertStore(MongoCollection<Document> collection) {
        this.alerts = collection;
        createIndexes(collection);
    }

    @Override
    public Opened openOrRefresh(Alert candidate) {
        String key = AlertStore.activeKey(candidate.zoneId, candidate.property, candidate.rule);
        for (int attempt = 0; attempt < DUPLICATE_RETRIES; attempt++) {
            Document refreshed = collection().findOneAndUpdate(eq("activeKey", key),
                    combine(set("lastValue", candidate.lastValue), set("lastDeviceId", candidate.lastDeviceId),
                            set("lastObservedAt", date(candidate.lastObservedAt)), set("message", candidate.message)),
                    new FindOneAndUpdateOptions().returnDocument(ReturnDocument.AFTER));
            if (refreshed != null) {
                if (Alert.CRITICAL.equals(candidate.severity) && Alert.WARNING.equals(refreshed.getString("severity"))) {
                    Document escalated = collection().findOneAndUpdate(
                            and(eq("_id", refreshed.getString("_id")), eq("severity", Alert.WARNING)),
                            set("severity", Alert.CRITICAL),
                            new FindOneAndUpdateOptions().returnDocument(ReturnDocument.AFTER));
                    if (escalated != null) refreshed = escalated;
                }
                return new Opened(toModel(refreshed), false);
            }
            Document created = toDocument(candidate, key);
            try {
                collection().insertOne(created);
                return new Opened(toModel(created), true);
            } catch (MongoWriteException e) {
                if (e.getError().getCategory() != ErrorCategory.DUPLICATE_KEY) throw e;
                // Une ingestion concurrente vient d'ouvrir la meme alerte : on la met a jour au tour suivant.
            }
        }
        throw ApiException.unavailable("Alerte en cours de mise a jour");
    }

    @Override
    public Optional<Alert> resolveActive(String zoneId, String property, String rule, Instant at) {
        Document resolved = collection().findOneAndUpdate(eq("activeKey", AlertStore.activeKey(zoneId, property, rule)),
                combine(set("state", Alert.RESOLVED), set("resolvedAt", Date.from(at)), unset("activeKey")),
                new FindOneAndUpdateOptions().returnDocument(ReturnDocument.AFTER));
        return Optional.ofNullable(resolved).map(MongoAlertStore::toModel);
    }

    @Override
    public Optional<Alert> acknowledge(String alertId, String by, Instant at) {
        Document updated = collection().findOneAndUpdate(and(eq("_id", alertId), eq("state", Alert.OPEN)),
                combine(set("state", Alert.ACKNOWLEDGED), set("acknowledgedBy", by), set("acknowledgedAt", Date.from(at))),
                new FindOneAndUpdateOptions().returnDocument(ReturnDocument.AFTER));
        if (updated != null) return Optional.of(toModel(updated));
        Optional<Alert> current = find(alertId);
        if (current.isPresent() && Alert.RESOLVED.equals(current.get().state))
            throw ApiException.conflict("Alerte deja resolue");
        return current;
    }

    @Override
    public Optional<Alert> find(String alertId) {
        return Optional.ofNullable(collection().find(eq("_id", alertId)).first()).map(MongoAlertStore::toModel);
    }

    @Override
    public Optional<Alert> findActive(String zoneId, String property, String rule) {
        return Optional.ofNullable(collection().find(eq("activeKey", AlertStore.activeKey(zoneId, property, rule))).first())
                .map(MongoAlertStore::toModel);
    }

    @Override
    public List<Alert> list(String zoneId, String state, int limit) {
        List<Bson> filters = new ArrayList<>();
        if (zoneId != null) filters.add(eq("zoneId", zoneId));
        if (state != null) filters.add(eq("state", state));
        Bson filter = filters.isEmpty() ? new Document() : and(filters);
        List<Alert> out = new ArrayList<>();
        collection().find(filter).sort(new Document("openedAt", -1)).limit(limit)
                .forEach(d -> out.add(toModel(d)));
        return out;
    }

    @Override
    public void setActionNote(String alertId, String note) {
        collection().updateOne(and(eq("_id", alertId), in("state", Alert.OPEN, Alert.ACKNOWLEDGED)),
                set("actionNote", note));
    }

    private MongoCollection<Document> collection() {
        MongoCollection<Document> current = alerts;
        if (current != null) return current;
        synchronized (this) {
            if (alerts == null) {
                MongoCollection<Document> created = mongo.database().getCollection(COLLECTION);
                createIndexes(created);
                alerts = created;
            }
            return alerts;
        }
    }

    static void createIndexes(MongoCollection<Document> collection) {
        collection.createIndex(Indexes.ascending("activeKey"), new IndexOptions().name("alert_active_key_unique")
                .unique(true).partialFilterExpression(new Document("activeKey", new Document("$exists", true))));
        collection.createIndex(Indexes.compoundIndex(Indexes.ascending("zoneId", "state"), Indexes.descending("openedAt")),
                new IndexOptions().name("alert_zone_state_opened"));
    }

    private static Document toDocument(Alert a, String key) {
        String id = a.alertId != null ? a.alertId : UUID.randomUUID().toString();
        a.alertId = id;
        Document d = new Document("_id", id)
                .append("activeKey", key)
                .append("zoneId", a.zoneId)
                .append("property", a.property)
                .append("rule", a.rule)
                .append("severity", a.severity)
                .append("state", Alert.OPEN)
                .append("message", a.message)
                .append("openedAt", date(a.openedAt))
                .append("lastValue", a.lastValue)
                .append("unit", a.unit)
                .append("lastDeviceId", a.lastDeviceId)
                .append("lastObservedAt", date(a.lastObservedAt));
        if (a.actionNote != null) d.append("actionNote", a.actionNote);
        return d;
    }

    static Alert toModel(Document d) {
        Alert a = new Alert();
        a.alertId = d.getString("_id");
        a.zoneId = d.getString("zoneId");
        a.property = d.getString("property");
        a.rule = d.getString("rule");
        a.severity = d.getString("severity");
        a.state = d.getString("state");
        a.message = d.getString("message");
        a.openedAt = text(d.getDate("openedAt"));
        Object value = d.get("lastValue");
        a.lastValue = value instanceof Number n ? n.doubleValue() : null;
        a.unit = d.getString("unit");
        a.lastDeviceId = d.getString("lastDeviceId");
        a.lastObservedAt = text(d.getDate("lastObservedAt"));
        a.acknowledgedBy = d.getString("acknowledgedBy");
        a.acknowledgedAt = text(d.getDate("acknowledgedAt"));
        a.resolvedAt = text(d.getDate("resolvedAt"));
        a.actionNote = d.getString("actionNote");
        return a;
    }

    private static Date date(String iso) {
        return iso == null ? null : Date.from(Instant.parse(iso));
    }

    private static String text(Date date) {
        return date == null ? null : date.toInstant().toString();
    }
}
