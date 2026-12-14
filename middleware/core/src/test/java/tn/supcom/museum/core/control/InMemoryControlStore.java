package tn.supcom.museum.core.control;

import tn.supcom.museum.core.model.ActionProposal;
import tn.supcom.museum.core.model.ControlCommand;
import tn.supcom.museum.core.model.DevicePresence;
import tn.supcom.museum.core.model.ZoneControl;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Magasin en memoire aux memes garanties que MongoControlStore : copies a chaque lecture et ecriture
 * (via la correspondance document de MongoControlStore, ce qui la teste aussi), compare-and-set
 * synchronise sur {state, version}, unicite de la proposition active par cle.
 */
class InMemoryControlStore implements ControlStore {
    private final Map<String, org.bson.Document> proposals = new LinkedHashMap<>();
    private final Map<String, org.bson.Document> commands = new LinkedHashMap<>();
    private final Map<String, ZoneControl> zones = new HashMap<>();
    private final Map<String, DevicePresence> presence = new HashMap<>();

    private static ActionProposal copy(org.bson.Document d) { return MongoControlStore.toProposal(d); }
    private static ControlCommand copyCommand(org.bson.Document d) { return MongoControlStore.toCommand(d); }

    @Override
    public synchronized Optional<ActionProposal> insertIfNoActive(ActionProposal p) {
        org.bson.Document d = MongoControlStore.toDocument(p);
        String key = d.getString("activeKey");
        if (key != null && proposals.values().stream().anyMatch(x -> key.equals(x.getString("activeKey")))) return Optional.empty();
        proposals.put(p.proposalId, d);
        return Optional.of(copy(d));
    }

    @Override
    public synchronized Optional<ActionProposal> find(String id) {
        return Optional.ofNullable(proposals.get(id)).map(InMemoryControlStore::copy);
    }

    @Override
    public synchronized Optional<ActionProposal> findActive(String zoneId, String deviceId, String actionType) {
        String key = ControlStore.activeKey(zoneId, deviceId, actionType);
        return proposals.values().stream().filter(d -> key.equals(d.getString("activeKey"))).findFirst().map(InMemoryControlStore::copy);
    }

    @Override
    public synchronized List<ActionProposal> list(String zoneId, String state, int limit) {
        return proposals.values().stream().map(InMemoryControlStore::copy)
                .filter(p -> zoneId == null || zoneId.equals(p.zoneId)).filter(p -> state == null || state.equals(p.state))
                .sorted(Comparator.comparing((ActionProposal p) -> Instant.parse(p.createdAt)).reversed()).limit(limit).toList();
    }

    @Override
    public synchronized List<ActionProposal> createdBetween(Instant from, Instant to, int limit) {
        return proposals.values().stream().map(InMemoryControlStore::copy)
                .filter(p -> !Instant.parse(p.createdAt).isBefore(from) && Instant.parse(p.createdAt).isBefore(to))
                .sorted(Comparator.comparing((ActionProposal p) -> Instant.parse(p.createdAt))).limit(limit).toList();
    }

    @Override
    public synchronized List<ActionProposal> findByAlert(String alertId) {
        return proposals.values().stream().map(InMemoryControlStore::copy).filter(p -> alertId.equals(p.alertId)).toList();
    }

    @Override
    public synchronized List<ActionProposal> findByStates(Set<String> states, int limit) {
        return proposals.values().stream().map(InMemoryControlStore::copy).filter(p -> states.contains(p.state)).limit(limit).toList();
    }

    @Override
    public synchronized Optional<ActionProposal> replace(ActionProposal updated, String expectedState, long expectedVersion) {
        org.bson.Document current = proposals.get(updated.proposalId);
        if (current == null || !expectedState.equals(current.getString("state"))
                || ((Number) current.get("version")).longValue() != expectedVersion) return Optional.empty();
        updated.version = expectedVersion + 1;
        org.bson.Document d = MongoControlStore.toDocument(updated);
        String key = d.getString("activeKey");
        if (key != null && proposals.entrySet().stream().anyMatch(e -> !e.getKey().equals(updated.proposalId)
                && key.equals(e.getValue().getString("activeKey")))) throw new IllegalStateException("duplicate activeKey");
        proposals.put(updated.proposalId, d);
        return Optional.of(copy(d));
    }

    @Override
    public synchronized void insertCommands(List<ControlCommand> list) {
        for (ControlCommand c : list) {
            if (commands.values().stream().anyMatch(d -> c.proposalId.equals(d.getString("proposalId"))
                    && ((Number) d.get("seq")).intValue() == c.seq)) throw new IllegalStateException("duplicate seq");
            commands.put(c.commandId, MongoControlStore.toDocument(c));
        }
    }

    @Override
    public synchronized Optional<ControlCommand> findCommand(String id) {
        return Optional.ofNullable(commands.get(id)).map(InMemoryControlStore::copyCommand);
    }

    @Override
    public synchronized List<ControlCommand> commandsOf(String proposalId) {
        return commands.values().stream().map(InMemoryControlStore::copyCommand).filter(c -> proposalId.equals(c.proposalId))
                .sorted(Comparator.comparingInt(c -> c.seq)).toList();
    }

    @Override
    public synchronized List<ControlCommand> commandsInStates(Set<String> states, int limit) {
        return commands.values().stream().map(InMemoryControlStore::copyCommand).filter(c -> states.contains(c.state))
                .sorted(Comparator.comparing((ControlCommand c) -> Instant.parse(c.issuedAt)).thenComparingInt(c -> c.seq))
                .limit(limit).toList();
    }

    @Override
    public synchronized Optional<ControlCommand> replaceCommand(ControlCommand updated, String expectedState, long expectedVersion) {
        org.bson.Document current = commands.get(updated.commandId);
        if (current == null || !expectedState.equals(current.getString("state"))
                || ((Number) current.get("version")).longValue() != expectedVersion) return Optional.empty();
        updated.version = expectedVersion + 1;
        commands.put(updated.commandId, MongoControlStore.toDocument(updated));
        return Optional.of(copyCommand(commands.get(updated.commandId)));
    }

    @Override
    public synchronized ZoneControl zoneControl(String zoneId) {
        ZoneControl stored = zones.get(zoneId);
        ZoneControl z = new ZoneControl();
        z.zoneId = zoneId;
        if (stored != null) {
            z.stopped = stored.stopped;
            z.changedBy = stored.changedBy;
            z.changedAt = stored.changedAt;
        }
        return z;
    }

    @Override
    public synchronized ZoneControl setStopped(String zoneId, boolean stopped, String by, Instant at) {
        ZoneControl z = new ZoneControl();
        z.zoneId = zoneId;
        z.stopped = stopped;
        z.changedBy = by;
        z.changedAt = at.toString();
        zones.put(zoneId, z);
        return zoneControl(zoneId);
    }

    @Override
    public synchronized Set<String> stoppedZones() {
        Set<String> out = new HashSet<>();
        zones.forEach((k, v) -> { if (v.stopped) out.add(k); });
        return out;
    }

    @Override
    public synchronized void savePresence(DevicePresence p) {
        presence.put(p.deviceId, new DevicePresence(p.deviceId, p.zoneId, p.status, p.at));
    }

    @Override
    public synchronized Optional<DevicePresence> presence(String deviceId) {
        return Optional.ofNullable(presence.get(deviceId)).map(p -> new DevicePresence(p.deviceId, p.zoneId, p.status, p.at));
    }

    synchronized List<ControlCommand> allCommands() {
        return new ArrayList<>(commands.values().stream().map(InMemoryControlStore::copyCommand).toList());
    }
}
