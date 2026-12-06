package tn.supcom.museum.api.ai;

import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.MongoClientSettings;
import org.bson.BsonDocument;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class MongoConversationPersistenceTest {
    @SuppressWarnings("unchecked")
    @Test
    void createsOwnershipAndThirtyMinuteExpirationIndexes() {
        List<IndexOptions> createdIndexes = new ArrayList<>();
        List<Bson> createdKeys = new ArrayList<>();
        MongoCollection<Document> collection = (MongoCollection<Document>) Proxy.newProxyInstance(
                MongoCollection.class.getClassLoader(), new Class<?>[]{MongoCollection.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("createIndex") && args.length == 2) {
                        createdKeys.add((Bson) args[0]);
                        createdIndexes.add((IndexOptions) args[1]);
                        return ((IndexOptions) args[1]).getName();
                    }
                    if (method.getName().equals("toString")) return "test collection";
                    throw new UnsupportedOperationException(method.getName());
                });

        MongoConversationPersistence.createIndexes(collection);

        assertEquals(3, createdIndexes.size());
        assertEquals("conversation_owner_id_idx", createdIndexes.get(0).getName());
        assertNull(createdIndexes.get(0).getExpireAfter(java.util.concurrent.TimeUnit.SECONDS));
        BsonDocument ownershipKeys = createdKeys.get(0).toBsonDocument(
                Document.class, MongoClientSettings.getDefaultCodecRegistry());
        assertEquals(1, ownershipKeys.getInt32("userId").getValue());
        assertEquals(1, ownershipKeys.getInt32("_id").getValue());
        assertEquals("conversation_idempotency_user_key_idx", createdIndexes.get(1).getName());
        assertNotNull(createdIndexes.get(1).getPartialFilterExpression());
        BsonDocument idempotencyKeys = createdKeys.get(1).toBsonDocument(
                Document.class, MongoClientSettings.getDefaultCodecRegistry());
        assertEquals(1, idempotencyKeys.getInt32("userId").getValue());
        assertEquals(1, idempotencyKeys.getInt32("idempotencyRecords.key").getValue());

        assertEquals("conversation_expiration_ttl_idx", createdIndexes.get(2).getName());
        assertEquals(1800L, createdIndexes.get(2).getExpireAfter(java.util.concurrent.TimeUnit.SECONDS));
        BsonDocument expirationKeys = createdKeys.get(2).toBsonDocument(
                Document.class, MongoClientSettings.getDefaultCodecRegistry());
        assertEquals(1, expirationKeys.getInt32("lastActivity").getValue());
    }
}
