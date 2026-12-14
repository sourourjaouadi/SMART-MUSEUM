/*
 * Module  : MongoControlStore
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-14
 * Version : 1.0
 */
package tn.supcom.museum.core.control;

import com.mongodb.ErrorCategory;
import com.mongodb.MongoWriteException;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.FindOneAndReplaceOptions;
import com.mongodb.client.model.FindOneAndUpdateOptions;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import com.mongodb.client.model.ReplaceOptions;
import com.mongodb.client.model.ReturnDocument;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.bson.Document;
import org.bson.conversions.Bson;
import tn.supcom.museum.core.data.MongoAccess;
import tn.supcom.museum.core.model.ActionProposal;
import tn.supcom.museum.core.model.ControlCommand;
import tn.supcom.museum.core.model.DevicePresence;
import tn.supcom.museum.core.model.ProposalDecision;
import tn.supcom.museum.core.model.ZoneControl;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static com.mongodb.client.model.Filters.and;
import static com.mongodb.client.model.Filters.eq;
import static com.mongodb.client.model.Filters.gte;
import static com.mongodb.client.model.Filters.lt;
import static com.mongodb.client.model.Filters.in;
import static com.mongodb.client.model.Updates.combine;
import static com.mongodb.client.model.Updates.set;

/**
 * Controle HITL dans MongoDB (pilote deja embarque dans le WAR CORE). Atomicite :
 * <ul>
 *   <li>transitions par findOneAndReplace filtre sur {_id, state, version} ;</li>
 *   <li>proposition active unique par index unique partiel sur {@code activeKey}, present seulement
 *       tant que la proposition est active (meme mecanisme que les alertes).</li>
 * </ul>
 */
@ApplicationScoped
public class MongoControlStore implements ControlStore {
    static final String PROPOSALS = "action_proposals";
    static final String COMMANDS = "control_commands";
    static final String ZONES = "zone_controls";
    static final String PRESENCE = "device_presence";

    @Inject
    MongoAccess mongo;

    private volatile MongoDatabase database;
    private volatile boolean indexed;

    public MongoControlStore() {
    }

    /** Pour les tests d'integration : base fournie, index crees. */
    MongoControlStore(MongoDatabase database) {
        this.database = database;
        createIndexes(database);
        this.indexed = true;
    }

    // ---- propositions ---------------------------------------------------------------------------

    @Override
    public Optional<ActionProposal> insertIfNoActive(ActionProposal p) {
        try {
            proposals().insertOne(toDocument(p));
            return Optional.of(p);
        } catch (MongoWriteException e) {
            if (e.getError().getCategory() == ErrorCategory.DUPLICATE_KEY) return Optional.empty();
            throw e;
        }
    }

    @Override
    public Optional<ActionProposal> find(String proposalId) {
        return Optional.ofNullable(proposals().find(eq("_id", proposalId)).first()).map(MongoControlStore::toProposal);
    }

    @Override
    public Optional<ActionProposal> findActive(String zoneId, String deviceId, String actionType) {
        return Optional.ofNullable(proposals().find(eq("activeKey", ControlStore.activeKey(zoneId, deviceId, actionType)))
                .first()).map(MongoControlStore::toProposal);
    }

    @Override
    public List<ActionProposal> list(String zoneId, String state, int limit) {
        List<Bson> filters = new ArrayList<>();
        if (zoneId != null) filters.add(eq("zoneId", zoneId));
        if (state != null) filters.add(eq("state", state));
        List<ActionProposal> out = new ArrayList<>();
        proposals().find(filters.isEmpty() ? new Document() : and(filters)).sort(new Document("createdAt", -1))
                .limit(limit).forEach(d -> out.add(toProposal(d)));
        return out;
    }

    @Override
    public List<ActionProposal> findByAlert(String alertId) {
        List<ActionProposal> out = new ArrayList<>();
        proposals().find(eq("alertId", alertId)).sort(new Document("createdAt", -1)).forEach(d -> out.add(toProposal(d)));
        return out;
    }

    @Override
    public List<ActionProposal> findByStates(Set<String> states, int limit) {
        List<ActionProposal> out = new ArrayList<>();
        proposals().find(in("state", states)).sort(new Document("createdAt", 1)).limit(limit)
                .forEach(d -> out.add(toProposal(d)));
        return out;
    }

    @Override
    public Optional<ActionProposal> replace(ActionProposal updated, String expectedState, long expectedVersion) {
        updated.version = expectedVersion + 1;
        Document replaced = proposals().findOneAndReplace(
                and(eq("_id", updated.proposalId), eq("state", expectedState), eq("version", expectedVersion)),
                toDocument(updated), new FindOneAndReplaceOptions().returnDocument(ReturnDocument.AFTER));
        return Optional.ofNullable(replaced).map(MongoControlStore::toProposal);
    }

    @Override
    public List<ActionProposal> createdBetween(Instant from, Instant to, int limit) {
        List<ActionProposal> out = new ArrayList<>();
        proposals().find(and(gte("createdAt", Date.from(from)), lt("createdAt", Date.from(to))))
                .sort(new Document("createdAt", 1)).limit(limit).forEach(d -> out.add(toProposal(d)));
        return out;
    }

    // ---- commandes ------------------------------------------------------------------------------

    @Override
    public void insertCommands(List<ControlCommand> list) {
        List<Document> docs = new ArrayList<>();
        list.forEach(c -> docs.add(toDocument(c)));
        if (!docs.isEmpty()) commands().insertMany(docs);
    }

    @Override
    public Optional<ControlCommand> findCommand(String commandId) {
        return Optional.ofNullable(commands().find(eq("_id", commandId)).first()).map(MongoControlStore::toCommand);
    }

    @Override
    public List<ControlCommand> commandsOf(String proposalId) {
        List<ControlCommand> out = new ArrayList<>();
        commands().find(eq("proposalId", proposalId)).sort(new Document("seq", 1)).forEach(d -> out.add(toCommand(d)));
        return out;
    }

    @Override
    public List<ControlCommand> commandsInStates(Set<String> states, int limit) {
        List<ControlCommand> out = new ArrayList<>();
        commands().find(in("state", states)).sort(new Document("issuedAt", 1).append("seq", 1)).limit(limit)
                .forEach(d -> out.add(toCommand(d)));
        return out;
    }

    @Override
    public Optional<ControlCommand> replaceCommand(ControlCommand updated, String expectedState, long expectedVersion) {
        updated.version = expectedVersion + 1;
        Document replaced = commands().findOneAndReplace(
                and(eq("_id", updated.commandId), eq("state", expectedState), eq("version", expectedVersion)),
                toDocument(updated), new FindOneAndReplaceOptions().returnDocument(ReturnDocument.AFTER));
        return Optional.ofNullable(replaced).map(MongoControlStore::toCommand);
    }

    // ---- arret d'urgence et presence -------------------------------------------------------------

    @Override
    public ZoneControl zoneControl(String zoneId) {
        Document d = zones().find(eq("_id", zoneId)).first();
        ZoneControl z = new ZoneControl();
        z.zoneId = zoneId;
        if (d != null) {
            z.stopped = Boolean.TRUE.equals(d.getBoolean("stopped"));
            z.changedBy = d.getString("changedBy");
            z.changedAt = text(d.getDate("changedAt"));
        }
        return z;
    }

    @Override
    public ZoneControl setStopped(String zoneId, boolean stopped, String by, Instant at) {
        zones().findOneAndUpdate(eq("_id", zoneId),
                combine(set("stopped", stopped), set("changedBy", by), set("changedAt", Date.from(at))),
                new FindOneAndUpdateOptions().upsert(true).returnDocument(ReturnDocument.AFTER));
        return zoneControl(zoneId);
    }

    @Override
    public Set<String> stoppedZones() {
        Set<String> out = new HashSet<>();
        zones().find(eq("stopped", true)).forEach(d -> out.add(d.getString("_id")));
        return out;
    }

    @Override
    public void savePresence(DevicePresence p) {
        presenceCollection().replaceOne(eq("_id", p.deviceId), new Document("_id", p.deviceId)
                .append("zoneId", p.zoneId).append("status", p.status).append("at", date(p.at)),
                new ReplaceOptions().upsert(true));
    }

    @Override
    public Optional<DevicePresence> presence(String deviceId) {
        Document d = presenceCollection().find(eq("_id", deviceId)).first();
        return d == null ? Optional.empty() : Optional.of(new DevicePresence(d.getString("_id"), d.getString("zoneId"),
                d.getString("status"), text(d.getDate("at"))));
    }

    // ---- collections et index ------------------------------------------------------------------

    private MongoDatabase db() {
        MongoDatabase current = database;
        if (current == null) {
            synchronized (this) {
                if (database == null) database = mongo.database();
                current = database;
            }
        }
        if (!indexed) {
            synchronized (this) {
                if (!indexed) {
                    createIndexes(current);
                    indexed = true;
                }
            }
        }
        return current;
    }

    private MongoCollection<Document> proposals() { return db().getCollection(PROPOSALS); }
    private MongoCollection<Document> commands() { return db().getCollection(COMMANDS); }
    private MongoCollection<Document> zones() { return db().getCollection(ZONES); }
    private MongoCollection<Document> presenceCollection() { return db().getCollection(PRESENCE); }

    static void createIndexes(MongoDatabase db) {
        MongoCollection<Document> p = db.getCollection(PROPOSALS);
        p.createIndex(Indexes.ascending("activeKey"), new IndexOptions().name("proposal_active_key_unique").unique(true)
                .partialFilterExpression(new Document("activeKey", new Document("$exists", true))));
        p.createIndex(Indexes.compoundIndex(Indexes.ascending("zoneId", "state"), Indexes.descending("createdAt")),
                new IndexOptions().name("proposal_zone_state_created"));
        p.createIndex(Indexes.ascending("alertId"), new IndexOptions().name("proposal_alert"));
        MongoCollection<Document> c = db.getCollection(COMMANDS);
        c.createIndex(Indexes.ascending("state", "issuedAt", "seq"), new IndexOptions().name("command_state_issued"));
        c.createIndex(Indexes.ascending("proposalId", "seq"), new IndexOptions().name("command_proposal_seq").unique(true));
    }

    // ---- correspondance document <-> modele ------------------------------------------------------

    static Document toDocument(ActionProposal p) {
        Document d = new Document("_id", p.proposalId)
                .append("zoneId", p.zoneId).append("deviceId", p.deviceId).append("actionType", p.actionType)
                .append("parameters", new Document(p.parameters == null ? Map.of() : p.parameters))
                .append("origin", p.origin).append("requestedBy", p.requestedBy).append("alertId", p.alertId)
                .append("rationale", p.rationale).append("requestReason", p.requestReason)
                .append("agentExplanation", p.agentExplanation)
                .append("sources", p.sources == null ? List.of() : p.sources).append("explainedAt", date(p.explainedAt))
                .append("explanationRunId", p.explanationRunId)
                .append("risks", p.risks == null ? List.of() : p.risks)
                .append("state", p.state).append("version", p.version)
                .append("createdAt", date(p.createdAt)).append("expiresAt", date(p.expiresAt))
                .append("commandIds", p.commandIds == null ? List.of() : p.commandIds)
                .append("executionResult", p.executionResult).append("baselineValue", p.baselineValue)
                .append("executedAt", date(p.executedAt)).append("verifiedAt", date(p.verifiedAt));
        List<Document> decisions = new ArrayList<>();
        if (p.decisions != null) for (ProposalDecision x : p.decisions) {
            decisions.add(new Document("by", x.by).append("role", x.role).append("decision", x.decision)
                    .append("parameters", x.parameters == null ? null : new Document(x.parameters))
                    .append("reason", x.reason).append("at", date(x.at)).append("state", x.state)
                    .append("idempotencyKey", x.idempotencyKey));
        }
        d.append("decisions", decisions);
        if (ProposalStates.active(p.state)) d.append("activeKey", ControlStore.activeKey(p.zoneId, p.deviceId, p.actionType));
        return d;
    }

    static ActionProposal toProposal(Document d) {
        ActionProposal p = new ActionProposal();
        p.proposalId = d.getString("_id");
        p.zoneId = d.getString("zoneId");
        p.deviceId = d.getString("deviceId");
        p.actionType = d.getString("actionType");
        p.parameters = map(d.get("parameters", Document.class));
        p.origin = d.getString("origin");
        p.requestedBy = d.getString("requestedBy");
        p.alertId = d.getString("alertId");
        p.rationale = d.getString("rationale");
        p.requestReason = d.getString("requestReason");
        p.agentExplanation = d.getString("agentExplanation");
        p.sources = strings(d.getList("sources", String.class));
        p.explainedAt = text(d.getDate("explainedAt"));
        p.explanationRunId = d.getString("explanationRunId");
        p.risks = strings(d.getList("risks", String.class));
        p.state = d.getString("state");
        Number version = d.get("version", Number.class);
        p.version = version == null ? 0 : version.longValue();
        p.createdAt = text(d.getDate("createdAt"));
        p.expiresAt = text(d.getDate("expiresAt"));
        p.commandIds = strings(d.getList("commandIds", String.class));
        p.executionResult = d.getString("executionResult");
        Object baseline = d.get("baselineValue");
        p.baselineValue = baseline instanceof Number n ? n.doubleValue() : null;
        p.executedAt = text(d.getDate("executedAt"));
        p.verifiedAt = text(d.getDate("verifiedAt"));
        List<ProposalDecision> decisions = new ArrayList<>();
        List<Document> raw = d.getList("decisions", Document.class);
        if (raw != null) for (Document x : raw) {
            ProposalDecision pd = new ProposalDecision();
            pd.by = x.getString("by");
            pd.role = x.getString("role");
            pd.decision = x.getString("decision");
            Document params = x.get("parameters", Document.class);
            pd.parameters = params == null ? null : map(params);
            pd.reason = x.getString("reason");
            pd.at = text(x.getDate("at"));
            pd.state = x.getString("state");
            pd.idempotencyKey = x.getString("idempotencyKey");
            decisions.add(pd);
        }
        p.decisions = decisions;
        return p;
    }

    static Document toDocument(ControlCommand c) {
        return new Document("_id", c.commandId).append("proposalId", c.proposalId).append("deviceId", c.deviceId)
                .append("zoneId", c.zoneId).append("action", c.action).append("input", c.input).append("seq", c.seq)
                .append("state", c.state).append("version", c.version)
                .append("issuedAt", date(c.issuedAt)).append("expiresAt", date(c.expiresAt))
                .append("dispatchedAt", date(c.dispatchedAt)).append("ackStatus", c.ackStatus)
                .append("ackReason", c.ackReason).append("ackAt", date(c.ackAt)).append("appliedAt", date(c.appliedAt));
    }

    static ControlCommand toCommand(Document d) {
        ControlCommand c = new ControlCommand();
        c.commandId = d.getString("_id");
        c.proposalId = d.getString("proposalId");
        c.deviceId = d.getString("deviceId");
        c.zoneId = d.getString("zoneId");
        c.action = d.getString("action");
        c.input = d.get("input");
        Number seq = d.get("seq", Number.class);
        c.seq = seq == null ? 0 : seq.intValue();
        c.state = d.getString("state");
        Number version = d.get("version", Number.class);
        c.version = version == null ? 0 : version.longValue();
        c.issuedAt = text(d.getDate("issuedAt"));
        c.expiresAt = text(d.getDate("expiresAt"));
        c.dispatchedAt = text(d.getDate("dispatchedAt"));
        c.ackStatus = d.getString("ackStatus");
        c.ackReason = d.getString("ackReason");
        c.ackAt = text(d.getDate("ackAt"));
        c.appliedAt = text(d.getDate("appliedAt"));
        return c;
    }

    private static Map<String, Object> map(Document d) {
        return d == null ? new LinkedHashMap<>() : new LinkedHashMap<>(d);
    }

    private static List<String> strings(List<String> list) {
        return list == null ? new ArrayList<>() : new ArrayList<>(list);
    }

    private static Date date(String iso) {
        return iso == null ? null : Date.from(Instant.parse(iso));
    }

    private static String text(Date date) {
        return date == null ? null : date.toInstant().toString();
    }
}
