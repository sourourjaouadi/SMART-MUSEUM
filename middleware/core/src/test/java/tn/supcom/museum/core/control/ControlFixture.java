package tn.supcom.museum.core.control;

import tn.supcom.museum.core.model.ActionProposal;
import tn.supcom.museum.core.model.Alert;
import tn.supcom.museum.core.model.CommandAck;
import tn.supcom.museum.core.model.ControlCommand;
import tn.supcom.museum.core.model.Device;
import tn.supcom.museum.core.model.DevicePresence;
import tn.supcom.museum.core.model.Measurement;
import tn.supcom.museum.core.model.ProposalDecisionRequest;
import tn.supcom.museum.core.model.ZoneThreshold;
import tn.supcom.museum.core.wot.ActionSpec;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/** Zone salle-02 avec un actionneur simule sim-hvac-02 actif, en ligne, et un seuil 18-24 °C (cible 21). */
final class ControlFixture {
    static final String ZONE = "salle-02";
    static final String HVAC = "sim-hvac-02";
    static final Instant T0 = Instant.parse("2026-12-14T10:00:00Z");

    static Map<String, ActionSpec> hvacActions() {
        Map<String, ActionSpec> m = new LinkedHashMap<>();
        m.put("setMode", new ActionSpec("setMode", "string", null, null, List.of("off", "cool", "heat", "fan"), null));
        m.put("setTargetTemperature", new ActionSpec("setTargetTemperature", "number", 16.0, 26.0, List.of(), "°C"));
        return m;
    }

    static ZoneThreshold threshold() {
        return new ZoneThreshold(ZONE, "temperature", 18, 24, 21, 0.5, 1.5, 3);
    }

    /** Environnement modifiable par les tests. */
    static final class FakeEnvironment implements ControlEnvironment {
        final Map<String, ZoneThreshold> thresholds = new HashMap<>();
        final Map<String, Device> devices = new LinkedHashMap<>();
        final Map<String, Map<String, ActionSpec>> actions = new HashMap<>();
        final List<Measurement> measurements = new ArrayList<>();
        final Map<String, Alert> alerts = new HashMap<>();
        final Map<String, String> notes = new HashMap<>();

        @Override public Optional<ZoneThreshold> threshold(String zoneId, String property) {
            return Optional.ofNullable(thresholds.get(zoneId + ":" + property));
        }
        @Override public List<Device> devicesInZone(String zoneId) {
            return devices.values().stream().filter(d -> zoneId.equals(d.zoneId)).toList();
        }
        @Override public Optional<Device> device(String deviceId) { return Optional.ofNullable(devices.get(deviceId)); }
        @Override public Map<String, ActionSpec> actions(String deviceId) { return actions.getOrDefault(deviceId, Map.of()); }
        @Override public Optional<Measurement> latest(String zoneId, String property, Instant from, Instant to) {
            return measurements.stream().filter(m -> zoneId.equals(m.zoneId) && property.equals(m.property))
                    .filter(m -> { Instant t = Instant.parse(m.observedAt); return !t.isBefore(from) && !t.isAfter(to); })
                    .max(java.util.Comparator.comparing(m -> Instant.parse(m.observedAt)));
        }
        @Override public Optional<Alert> alert(String alertId) { return Optional.ofNullable(alerts.get(alertId)); }
        @Override public Optional<Alert> activeOutOfRange(String zoneId, String property) {
            return alerts.values().stream().filter(x -> zoneId.equals(x.zoneId) && property.equals(x.property)
                    && Alert.OUT_OF_RANGE.equals(x.rule) && !Alert.RESOLVED.equals(x.state)).findFirst();
        }
        @Override public void setActionNote(String alertId, String note) { notes.put(alertId, note); }
    }

    final AtomicReference<Instant> now = new AtomicReference<>(T0);
    final InMemoryControlStore store = new InMemoryControlStore();
    final FakeEnvironment env = new FakeEnvironment();
    ControlService service;

    ControlFixture() {
        this(new ControlConfig(true, true, 15, false, 16, 26, 20));
    }

    ControlFixture(ControlConfig config) {
        env.thresholds.put(ZONE + ":temperature", threshold());
        addDevice(HVAC, Device.ACTIVE, hvacActions());
        store.savePresence(new DevicePresence(HVAC, ZONE, DevicePresence.ONLINE, T0.toString()));
        service = new ControlService(store, env, config, now::get);
    }

    void addDevice(String id, String status, Map<String, ActionSpec> actions) {
        Device d = new Device();
        d.deviceId = id;
        d.zoneId = ZONE;
        d.status = status;
        env.devices.put(id, d);
        if (actions != null) env.actions.put(id, actions);
    }

    void advance(Duration d) {
        now.set(now.get().plus(d));
    }

    Measurement measure(double value) {
        Measurement m = new Measurement();
        m.measurementId = UUID.randomUUID().toString();
        m.deviceId = "sim-bme280-02";
        m.zoneId = ZONE;
        m.property = "temperature";
        m.value = value;
        m.observedAt = now.get().toString();
        env.measurements.add(m);
        return m;
    }

    Alert openAlert(double value) {
        Alert a = new Alert();
        a.alertId = UUID.randomUUID().toString();
        a.zoneId = ZONE;
        a.property = "temperature";
        a.rule = Alert.OUT_OF_RANGE;
        a.severity = Alert.CRITICAL;
        a.state = Alert.OPEN;
        a.lastValue = value;
        a.openedAt = now.get().toString();
        env.alerts.put(a.alertId, a);
        measure(value);
        return a;
    }

    /** Alerte ouverte a 27 °C et sa proposition POLICY. */
    ActionProposal pending() {
        Alert a = openAlert(27.0);
        service.opened(a, threshold());
        return store.findByAlert(a.alertId).get(0);
    }

    static ProposalDecisionRequest approval(String by, String key) {
        ProposalDecisionRequest r = new ProposalDecisionRequest();
        r.by = by;
        r.idempotencyKey = key;
        return r;
    }

    static ProposalDecisionRequest approval(String by, String key, Map<String, Object> params) {
        ProposalDecisionRequest r = approval(by, key);
        r.parameters = params;
        return r;
    }

    static ProposalDecisionRequest rejection(String by, String reason) {
        ProposalDecisionRequest r = approval(by, null);
        r.reason = reason;
        return r;
    }

    static CommandAck ack(ControlCommand c, String status) {
        return new CommandAck(c.deviceId, c.zoneId, status, null, null);
    }

    ActionProposal queued() {
        ActionProposal p = pending();
        return service.approve(p.proposalId, approval("admin-1", UUID.randomUUID().toString()));
    }
}
