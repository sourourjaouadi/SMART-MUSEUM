package tn.supcom.museum.core.climate;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoCollection;
import org.bson.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import tn.supcom.museum.core.error.ApiException;
import tn.supcom.museum.core.model.Alert;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Semantique atomique de {@link MongoAlertStore} sur un vrai MongoDB (bac a sable DEV, port 27018).
 * Active par -Dmongo.integration=true (job "mongo-integration" du CI). Chaque test utilise sa propre collection.
 */
@EnabledIfSystemProperty(named = "mongo.integration", matches = "true")
class MongoAlertStoreIntegrationTest {
    private MongoClient client;
    private MongoCollection<Document> collection;
    private MongoAlertStore store;

    @BeforeEach
    void connect() {
        String host = System.getenv().getOrDefault("JNOSQL_MONGODB_HOST", "localhost:27018");
        assertTrue(host.equals("localhost:27018") || host.equals("127.0.0.1:27018"), "bac a sable DEV uniquement");
        client = MongoClients.create("mongodb://" + host);
        collection = client.getDatabase("museum_m2_sandbox")
                .getCollection("alerts_it_" + UUID.randomUUID().toString().replace("-", ""));
        store = new MongoAlertStore(collection);
    }

    @AfterEach
    void drop() {
        if (collection != null) collection.drop();
        if (client != null) client.close();
    }

    private static Alert candidate(String severity, double value) {
        Alert a = new Alert();
        a.zoneId = "salle-02";
        a.property = "temperature";
        a.rule = Alert.OUT_OF_RANGE;
        a.severity = severity;
        a.message = "test";
        a.openedAt = Instant.now().toString();
        a.lastValue = value;
        a.unit = "°C";
        a.lastDeviceId = "sim-bme280-02";
        a.lastObservedAt = Instant.now().toString();
        return a;
    }

    @Test
    void concurrentOpeningsCreateExactlyOneActiveAlert() throws Exception {
        int threads = 16;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            double value = 24.5 + i / 100.0;
            Callable<Boolean> open = () -> {
                start.await();
                return store.openOrRefresh(candidate(Alert.WARNING, value)).created();
            };
            results.add(pool.submit(open));
        }
        start.countDown();
        int created = 0;
        for (Future<Boolean> r : results) if (r.get()) created++;
        pool.shutdown();
        assertEquals(1, created);
        assertEquals(1, collection.countDocuments());
    }

    @Test
    void severityOnlyEscalatesAndResolutionFreesTheActiveSlot() {
        String id = store.openOrRefresh(candidate(Alert.WARNING, 24.5)).alert().alertId;
        assertEquals(Alert.CRITICAL, store.openOrRefresh(candidate(Alert.CRITICAL, 26)).alert().severity);
        assertEquals(Alert.CRITICAL, store.openOrRefresh(candidate(Alert.WARNING, 24.6)).alert().severity);
        assertEquals(24.6, store.find(id).orElseThrow().lastValue);

        Alert ack = store.acknowledge(id, "admin-1", Instant.now()).orElseThrow();
        assertEquals(Alert.ACKNOWLEDGED, ack.state);
        assertEquals(id, store.findActive("salle-02", "temperature", Alert.OUT_OF_RANGE).orElseThrow().alertId);

        assertTrue(store.resolveActive("salle-02", "temperature", Alert.OUT_OF_RANGE, Instant.now()).isPresent());
        assertTrue(store.findActive("salle-02", "temperature", Alert.OUT_OF_RANGE).isEmpty());
        assertEquals(409, assertThrows(ApiException.class, () -> store.acknowledge(id, "admin-1", Instant.now())).getStatus());

        AlertStore.Opened next = store.openOrRefresh(candidate(Alert.WARNING, 24.5));
        assertTrue(next.created());
        assertNotEquals(id, next.alert().alertId);
        assertEquals(2, store.list("salle-02", null, 10).size());
        assertEquals(1, store.list("salle-02", Alert.RESOLVED, 10).size());
    }
}
