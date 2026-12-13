package tn.supcom.museum.core.climate;

import tn.supcom.museum.core.error.ApiException;
import tn.supcom.museum.core.model.Alert;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Implementation en memoire de {@link AlertStore}, avec la meme semantique que MongoAlertStore. */
public class InMemoryAlertStore implements AlertStore {
    private final Map<String, Alert> byId = new LinkedHashMap<>();
    private final Map<String, String> activeKeys = new LinkedHashMap<>();

    @Override
    public synchronized Opened openOrRefresh(Alert candidate) {
        String key = AlertStore.activeKey(candidate.zoneId, candidate.property, candidate.rule);
        String existingId = activeKeys.get(key);
        if (existingId != null) {
            Alert a = byId.get(existingId);
            a.lastValue = candidate.lastValue;
            a.lastDeviceId = candidate.lastDeviceId;
            a.lastObservedAt = candidate.lastObservedAt;
            a.message = candidate.message;
            if (Alert.CRITICAL.equals(candidate.severity)) a.severity = Alert.CRITICAL;
            return new Opened(copy(a), false);
        }
        Alert a = copy(candidate);
        a.alertId = a.alertId != null ? a.alertId : UUID.randomUUID().toString();
        a.state = Alert.OPEN;
        byId.put(a.alertId, a);
        activeKeys.put(key, a.alertId);
        return new Opened(copy(a), true);
    }

    @Override
    public synchronized Optional<Alert> resolveActive(String zoneId, String property, String rule, Instant at) {
        String id = activeKeys.remove(AlertStore.activeKey(zoneId, property, rule));
        if (id == null) return Optional.empty();
        Alert a = byId.get(id);
        a.state = Alert.RESOLVED;
        a.resolvedAt = at.toString();
        return Optional.of(copy(a));
    }

    @Override
    public synchronized Optional<Alert> acknowledge(String alertId, String by, Instant at) {
        Alert a = byId.get(alertId);
        if (a == null) return Optional.empty();
        if (Alert.RESOLVED.equals(a.state)) throw ApiException.conflict("Alerte deja resolue");
        if (Alert.OPEN.equals(a.state)) {
            a.state = Alert.ACKNOWLEDGED;
            a.acknowledgedBy = by;
            a.acknowledgedAt = at.toString();
        }
        return Optional.of(copy(a));
    }

    @Override
    public synchronized Optional<Alert> find(String alertId) {
        return Optional.ofNullable(byId.get(alertId)).map(InMemoryAlertStore::copy);
    }

    @Override
    public synchronized Optional<Alert> findActive(String zoneId, String property, String rule) {
        return Optional.ofNullable(activeKeys.get(AlertStore.activeKey(zoneId, property, rule))).map(byId::get)
                .map(InMemoryAlertStore::copy);
    }

    @Override
    public synchronized List<Alert> list(String zoneId, String state, int limit) {
        List<Alert> out = new ArrayList<>();
        byId.values().stream()
                .filter(a -> zoneId == null || zoneId.equals(a.zoneId))
                .filter(a -> state == null || state.equals(a.state))
                .sorted(Comparator.comparing((Alert a) -> a.openedAt).reversed())
                .limit(limit).forEach(a -> out.add(copy(a)));
        return out;
    }

    @Override
    public synchronized void setActionNote(String alertId, String note) {
        Alert a = byId.get(alertId);
        if (a != null && !Alert.RESOLVED.equals(a.state)) a.actionNote = note;
    }

    public synchronized int size() {
        return byId.size();
    }

    static Alert copy(Alert s) {
        Alert a = new Alert();
        a.alertId = s.alertId; a.zoneId = s.zoneId; a.property = s.property; a.rule = s.rule;
        a.severity = s.severity; a.state = s.state; a.message = s.message; a.openedAt = s.openedAt;
        a.lastValue = s.lastValue; a.unit = s.unit; a.lastDeviceId = s.lastDeviceId; a.lastObservedAt = s.lastObservedAt;
        a.acknowledgedBy = s.acknowledgedBy; a.acknowledgedAt = s.acknowledgedAt; a.resolvedAt = s.resolvedAt;
        a.actionNote = s.actionNote;
        return a;
    }
}
