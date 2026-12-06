package tn.supcom.museum.api.ai;

import com.mongodb.ConnectionString;
import com.mongodb.MongoClientSettings;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import tn.supcom.museum.api.error.ApiException;
import tn.supcom.museum.api.mcp.McpFixtures;

import java.time.Clock;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named = "mongo.integration", matches = "true")
class MongoConversationFailureIntegrationTest {
    @Test
    void translatesMongoDriverOutageIntoSanitizedAssistantUnavailableError() {
        MongoClient client = MongoClients.create(MongoClientSettings.builder()
                .applyConnectionString(new ConnectionString(
                        "mongodb://127.0.0.1:9/?serverSelectionTimeoutMS=500"))
                .applyToClusterSettings(builder -> builder.serverSelectionTimeout(500, TimeUnit.MILLISECONDS))
                .applyToSocketSettings(builder -> builder.connectTimeout(500, TimeUnit.MILLISECONDS)
                        .readTimeout(500, TimeUnit.MILLISECONDS))
                .build());
        MongoConversationPersistence persistence =
                new MongoConversationPersistence(client, "museum_m2_sandbox", "ai_conversations_failure_it", false);
        try {
            AiChatService service = new AiChatService();
            service.config = AiConfig.of(Map.of("AI_MODE", "mock"));
            service.conversations = new ConversationStore(persistence, Clock.systemUTC());

            ApiException error = assertThrows(ApiException.class, () -> service.chat(McpFixtures.ADMIN, "token",
                    new AiChatRequest("Question", null)));

            assertEquals(503, error.getStatus());
            assertEquals("AI_UNAVAILABLE", error.getCode());
            assertFalse(error.getMessage().contains("127.0.0.1"));
            assertFalse(error.getMessage().contains("Mongo"));
            assertFalse(error.getMessage().contains("Exception"));
        } finally {
            persistence.close();
        }
    }
}
