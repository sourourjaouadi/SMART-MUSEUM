package tn.supcom.museum.api.ai;

import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.JacksonChatMessageJsonCodec;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ConversationStoreTest {
    @Test
    void persistsAcrossStoreReconstructionAndEnforcesOwnershipExpirationAndHistoryWindow() {
        AiChatServiceTest.AdjustableClock clock =
                new AiChatServiceTest.AdjustableClock(Instant.parse("2026-01-01T00:00:00Z"));
        TestConversationPersistence persistence = new TestConversationPersistence();
        ConversationStore firstInstance = new ConversationStore(persistence, clock);
        ConversationStore.Conversation conversation = firstInstance.create("user-a");
        for (int i = 0; i < 12; i++) conversation.memory().add(UserMessage.from("message-" + i));
        firstInstance.commit(conversation);
        firstInstance.release(conversation);

        ConversationStore reconstructed = new ConversationStore(persistence, clock);
        ConversationStore.Conversation restored = reconstructed.find("user-a", conversation.id()).orElseThrow();
        assertEquals(10, restored.memory().messages().size());
        assertEquals("message-2", ((UserMessage) restored.memory().messages().getFirst()).singleText());
        assertTrue(reconstructed.find("user-b", conversation.id()).isEmpty());
        assertEquals("message-2", reconstructed.list("user-a").getFirst().title());

        ConversationStore.Conversation nextTurn = reconstructed.acquire("user-a", conversation.id()).orElseThrow();
        nextTurn.memory().add(UserMessage.from("later question"));
        reconstructed.commit(nextTurn);
        reconstructed.release(nextTurn);
        assertEquals("message-2", reconstructed.list("user-a").getFirst().title());

        clock.advance(Duration.ofMinutes(31));
        assertTrue(reconstructed.find("user-a", conversation.id()).isEmpty());
        assertEquals(0, reconstructed.size());
    }

    @Test
    void failedTurnRollbackKeepsPersistedHistoryUnchanged() {
        AiChatServiceTest.AdjustableClock clock =
                new AiChatServiceTest.AdjustableClock(Instant.parse("2026-01-01T00:00:00Z"));
        TestConversationPersistence persistence = new TestConversationPersistence();
        ConversationStore store = new ConversationStore(persistence, clock);
        ConversationStore.Conversation created = store.create("user");
        created.memory().add(UserMessage.from("saved question"));
        store.commit(created);
        store.release(created);

        ConversationStore.Conversation turn = store.acquire("user", created.id()).orElseThrow();
        turn.memory().add(UserMessage.from("failed question"));
        store.release(turn);

        ConversationStore.Conversation restored = store.acquire("user", created.id()).orElseThrow();
        assertEquals(1, restored.memory().messages().size());
        assertEquals("saved question", ((UserMessage) restored.memory().messages().getFirst()).singleText());
        store.release(restored);
    }

    @Test
    void readsLegacyConversationDocumentsWithoutVisibleMetadataOrStoredTitles() {
        AiChatServiceTest.AdjustableClock clock =
                new AiChatServiceTest.AdjustableClock(Instant.parse("2026-01-01T00:00:00Z"));
        TestConversationPersistence persistence = new TestConversationPersistence();
        String legacyMessages = new JacksonChatMessageJsonCodec().messagesToJson(List.of(
                UserMessage.from("legacy question"), AiMessage.from("legacy answer")));
        Instant createdAt = clock.instant();
        persistence.seedLegacy(new ConversationStore.StoredConversation(
                "legacy-id", "owner", createdAt, createdAt, null, legacyMessages, null, null));
        ConversationStore store = new ConversationStore(persistence, clock);

        ConversationStore.Snapshot snapshot = store.snapshot("owner", "legacy-id").orElseThrow();

        assertEquals("legacy question", snapshot.messages().getFirst().content);
        assertEquals("legacy answer", snapshot.messages().get(1).content);
        assertEquals("legacy question", snapshot.metadata().title());
    }

    @Test
    void rejectsConcurrentClaimsAndAllowsAClaimAfterTheFirstTurnCommits() {
        AiChatServiceTest.AdjustableClock clock =
                new AiChatServiceTest.AdjustableClock(Instant.parse("2026-01-01T00:00:00Z"));
        TestConversationPersistence persistence = new TestConversationPersistence();
        ConversationStore first = new ConversationStore(persistence, clock);
        ConversationStore second = new ConversationStore(persistence, clock);
        ConversationStore.Conversation created = first.create("user");
        first.commit(created);
        first.release(created);

        ConversationStore.Conversation active = first.acquire("user", created.id()).orElseThrow();
        assertThrows(ConversationStore.BusyException.class, () -> second.acquire("user", created.id()));
        active.memory().add(UserMessage.from("committed turn"));
        first.commit(active);
        first.release(active);

        ConversationStore.Conversation nextTurn = second.acquire("user", created.id()).orElseThrow();
        assertEquals(1, nextTurn.memory().messages().size());
        second.release(nextTurn);
    }

    @Test
    void reclaimsAnUncommittedIdempotencyReservationAfterTheConversationLockLease() {
        AiChatServiceTest.AdjustableClock clock =
                new AiChatServiceTest.AdjustableClock(Instant.parse("2026-01-01T00:00:00Z"));
        TestConversationPersistence persistence = new TestConversationPersistence();
        ConversationStore store = new ConversationStore(persistence, clock);
        ConversationStore.Conversation interrupted = store.create("user");
        assertTrue(store.reserveIdempotency(interrupted, "retry-key", "request-hash"));
        store.release(interrupted);

        assertTrue(store.idempotencyClaimActive(store.findIdempotency("user", "retry-key").orElseThrow()));
        clock.advance(Duration.ofMinutes(6));
        ConversationStore.Conversation resumed = store.acquire("user", interrupted.id()).orElseThrow();
        assertFalse(store.idempotencyClaimActive(store.findIdempotency("user", "retry-key").orElseThrow()));
        assertTrue(store.reserveIdempotency(resumed, "retry-key", "request-hash"));
        resumed.memory().add(UserMessage.from("retried message"));
        store.commit(resumed, "retry-key", "{\"answer\":\"saved\"}");
        store.release(resumed);

        assertEquals("{\"answer\":\"saved\"}", store.findIdempotency("user", "retry-key")
                .orElseThrow().responseJson());
        ConversationStore.Conversation completed = store.acquire("user", interrupted.id()).orElseThrow();
        assertFalse(store.reserveIdempotency(completed, "retry-key", "request-hash"));
        store.release(completed);
    }

    @Test
    void capsActiveConversationsAndSurfacesDatabaseUnavailability() {
        AiChatServiceTest.AdjustableClock clock =
                new AiChatServiceTest.AdjustableClock(Instant.parse("2026-01-01T00:00:00Z"));
        TestConversationPersistence persistence = new TestConversationPersistence();
        ConversationStore store = new ConversationStore(persistence, clock);
        String oldestId = null;
        for (int i = 0; i <= ConversationStore.MAX_CONVERSATIONS; i++) {
            ConversationStore.Conversation conversation = store.create("user");
            if (i == 0) oldestId = conversation.id();
            store.commit(conversation);
            store.release(conversation);
            clock.advance(Duration.ofMillis(1));
        }
        assertEquals(ConversationStore.MAX_CONVERSATIONS, store.size());
        assertTrue(store.find("user", oldestId).isEmpty());

        persistence.setUnavailable(true);
        assertThrows(ConversationStore.StorageException.class, () -> store.create("user"));
    }
}
