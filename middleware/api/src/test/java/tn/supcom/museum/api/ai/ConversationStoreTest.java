package tn.supcom.museum.api.ai;

import dev.langchain4j.data.message.UserMessage;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class ConversationStoreTest {
    @Test
    void isolatesUsersBoundsMessageHistoryAndExpiresInactiveConversations() {
        AiChatServiceTest.AdjustableClock clock =
                new AiChatServiceTest.AdjustableClock(Instant.parse("2026-01-01T00:00:00Z"));
        ConversationStore store = new ConversationStore(2, Duration.ofMinutes(30), 3, clock);

        ConversationStore.Conversation conversation = store.create("user-a");
        conversation.memory().add(UserMessage.from("one"));
        conversation.memory().add(UserMessage.from("two"));
        conversation.memory().add(UserMessage.from("three"));

        ConversationStore.Conversation continued = store.find("user-a", conversation.id()).orElseThrow();
        assertSame(conversation.memory(), continued.memory());
        assertEquals(2, continued.memory().messages().size());
        assertTrue(store.find("user-b", conversation.id()).isEmpty());

        clock.advance(Duration.ofMinutes(31));
        assertTrue(store.find("user-a", conversation.id()).isEmpty());
        assertEquals(0, store.size());
    }

    @Test
    void evictsLeastRecentlyUsedConversationWhenAtCapacity() {
        AiChatServiceTest.AdjustableClock clock =
                new AiChatServiceTest.AdjustableClock(Instant.parse("2026-01-01T00:00:00Z"));
        ConversationStore store = new ConversationStore(4, Duration.ofHours(1), 2, clock);
        ConversationStore.Conversation first = store.create("user");
        clock.advance(Duration.ofSeconds(1));
        ConversationStore.Conversation second = store.create("user");
        clock.advance(Duration.ofSeconds(1));
        assertTrue(store.find("user", second.id()).isPresent());
        store.create("user");

        assertTrue(store.find("user", first.id()).isEmpty());
        assertTrue(store.find("user", second.id()).isPresent());
        assertEquals(2, store.size());
    }
}
