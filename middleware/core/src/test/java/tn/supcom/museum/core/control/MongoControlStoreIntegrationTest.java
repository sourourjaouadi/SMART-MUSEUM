package tn.supcom.museum.core.control;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoDatabase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import tn.supcom.museum.core.error.ApiException;
import tn.supcom.museum.core.model.ActionProposal;
import tn.supcom.museum.core.model.ControlCommand;
import tn.supcom.museum.core.model.DevicePresence;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static tn.supcom.museum.core.control.ControlFixture.*;

/**
 * Atomicite du controle HITL sur un vrai MongoDB (port 27018 du bac a sable DEV, job "mongo-integration").
 * Chaque test utilise sa propre base jetable, supprimee a la fin.
 */
@EnabledIfSystemProperty(named = "mongo.integration", matches = "true")
class MongoControlStoreIntegrationTest {
    private MongoClient client;
    private MongoDatabase database;
    private MongoControlStore store;

    @BeforeEach
    void connect() {
        String host = System.getenv().getOrDefault("JNOSQL_MONGODB_HOST", "localhost:27018");
        assertTrue(host.equals("localhost:27018") || host.equals("127.0.0.1:27018"), "bac a sable DEV uniquement");
        client = MongoClients.create("mongodb://" + host);
        database = client.getDatabase("control_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 20));
        store = new MongoControlStore(database);
    }

    @AfterEach
    void drop() {
        if (database != null) database.drop();
        if (client != null) client.close();
    }

    /** Service reel sur MongoDB, environnement de la zone simule (fixture commune aux tests unitaires). */
    private ControlService service(ControlFixture f) {
        store.savePresence(new DevicePresence(HVAC, ZONE, DevicePresence.ONLINE, T0.toString()));
        return new ControlService(store, f.env, new ControlConfig(true, true, 15, false, 16, 26, 20), f.now::get);
    }

    private ActionProposal pending(ControlFixture f, ControlService service) {
        var alert = f.openAlert(27.0);
        service.opened(alert, threshold());
        return store.findByAlert(alert.alertId).get(0);
    }

    @Test
    void concurrentApprovalsOnMongoProduceExactlyOneSetOfCommands() throws Exception {
        ControlFixture f = new ControlFixture();
        ControlService service = service(f);
        ActionProposal p = pending(f, service);
        int threads = 16;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<String>> results = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            String admin = "admin-" + i;
            results.add(pool.submit(() -> {
                start.await();
                try {
                    return service.approve(p.proposalId, approval(admin, "key-" + admin)).state;
                } catch (ApiException e) {
                    return e.getCode();
                }
            }));
        }
        start.countDown();
        List<String> outcomes = new ArrayList<>();
        for (Future<String> r : results) outcomes.add(r.get(30, TimeUnit.SECONDS));
        pool.shutdownNow();
        assertEquals(1, outcomes.stream().filter(ActionProposal.QUEUED::equals).count(), outcomes.toString());
        assertEquals(2, database.getCollection(MongoControlStore.COMMANDS).countDocuments());
        assertEquals(ActionProposal.QUEUED, store.find(p.proposalId).orElseThrow().state);
    }

    @Test
    void onlyOneActiveProposalPerZoneDeviceAndAction() throws Exception {
        int threads = 12;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            results.add(pool.submit(() -> {
                start.await();
                return store.insertIfNoActive(proposal()).isPresent();
            }));
        }
        start.countDown();
        long inserted = 0;
        for (Future<Boolean> r : results) if (r.get(30, TimeUnit.SECONDS)) inserted++;
        pool.shutdownNow();
        assertEquals(1, inserted);
        ActionProposal active = store.findActive(ZONE, HVAC, ActionProposal.CLIMATE_SET_TARGET).orElseThrow();
        active.state = ActionProposal.REJECTED;
        assertTrue(store.replace(active, ActionProposal.PENDING, active.version).isPresent());
        assertTrue(store.findActive(ZONE, HVAC, ActionProposal.CLIMATE_SET_TARGET).isEmpty(), "etat terminal : cle liberee");
        assertTrue(store.insertIfNoActive(proposal()).isPresent(), "une nouvelle proposition peut alors etre creee");
    }

    @Test
    void compareAndSetRejectsAStaleVersionAndRoundTripsEveryField() {
        ActionProposal p = proposal();
        p.risks = List.of("baisse rapide : hausse de l'humidité relative");
        p.sources = List.of("guide-climat#2");
        p.requestReason = "Température élevée signalée";
        p.agentExplanation = "Situation : 27 °C.";
        p.explainedAt = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS).toString();
        store.insertIfNoActive(p);
        ActionProposal read = store.find(p.proposalId).orElseThrow();
        assertEquals(p.requestReason, read.requestReason);
        assertEquals(p.agentExplanation, read.agentExplanation);
        assertEquals(p.explainedAt, read.explainedAt);
        assertEquals(p.parameters.get("mode"), read.parameters.get("mode"));
        assertEquals(21.0, ((Number) read.parameters.get("targetTemperature")).doubleValue());
        assertEquals(p.risks, read.risks);
        assertEquals(p.sources, read.sources);
        assertEquals(p.expiresAt, read.expiresAt);
        ActionProposal first = store.find(p.proposalId).orElseThrow(), second = store.find(p.proposalId).orElseThrow();
        first.state = ActionProposal.REJECTED;
        second.state = ActionProposal.EXPIRED;
        assertTrue(store.replace(first, ActionProposal.PENDING, first.version).isPresent());
        assertTrue(store.replace(second, ActionProposal.PENDING, second.version).isEmpty(), "version perimee : refusee");
        assertEquals(ActionProposal.REJECTED, store.find(p.proposalId).orElseThrow().state);

        ControlCommand c = new ControlCommand();
        c.commandId = UUID.randomUUID().toString();
        c.proposalId = p.proposalId;
        c.deviceId = HVAC;
        c.zoneId = ZONE;
        c.action = "setTargetTemperature";
        c.input = 21.0;
        c.seq = 1;
        c.state = ControlCommand.QUEUED;
        c.issuedAt = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS).toString();
        c.expiresAt = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS).plusSeconds(600).toString();
        store.insertCommands(List.of(c));
        assertEquals(21.0, ((Number) store.findCommand(c.commandId).orElseThrow().input).doubleValue());
        assertEquals(1, store.commandsInStates(java.util.Set.of(ControlCommand.QUEUED), 10).size());
        assertThrows(RuntimeException.class, () -> store.insertCommands(List.of(c)), "meme commande deux fois : refusee");
        assertTrue(store.setStopped(ZONE, true, "admin-1", Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS)).stopped);
        assertEquals(java.util.Set.of(ZONE), store.stoppedZones());
    }

    private static ActionProposal proposal() {
        ActionProposal p = new ActionProposal();
        p.proposalId = UUID.randomUUID().toString();
        p.zoneId = ZONE;
        p.deviceId = HVAC;
        p.actionType = ActionProposal.CLIMATE_SET_TARGET;
        p.parameters = new java.util.LinkedHashMap<>(java.util.Map.of("mode", "cool", "targetTemperature", 21.0));
        p.origin = ActionProposal.ORIGIN_POLICY;
        p.requestedBy = "system";
        p.state = ActionProposal.PENDING;
        p.createdAt = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS).toString();
        p.expiresAt = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS).plusSeconds(900).toString();
        return p;
    }
}
