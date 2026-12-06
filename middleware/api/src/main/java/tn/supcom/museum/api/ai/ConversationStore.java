/*
 * Module  : ConversationStore
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-04
 * Version : 1.0
 */
package tn.supcom.museum.api.ai;

import dev.langchain4j.memory.ChatMemory;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * In-memory conversation state keyed by authenticated user and server-issued conversation ID.
 * Messages are windowed, inactive entries expire, and the number of conversations is capped.
 */
public class ConversationStore {
    private record Key(String userId, String conversationId) { }
    private record Slot(ChatMemory memory, Instant lastUse) { }

    public record Conversation(String id, ChatMemory memory) { }

    private final Map<Key, Slot> slots = new HashMap<>();
    private final int maxMessages;
    private final Duration ttl;
    private final int maxConversations;
    private final Clock clock;

    public ConversationStore(int maxMessages, Duration ttl, int maxConversations, Clock clock) {
        if (maxMessages < 1 || ttl == null || ttl.isNegative() || ttl.isZero() || maxConversations < 1 || clock == null)
            throw new IllegalArgumentException("Conversation limits must be positive.");
        this.maxMessages = maxMessages;
        this.ttl = ttl;
        this.maxConversations = maxConversations;
        this.clock = clock;
    }

    public synchronized Conversation create(String userId) {
        if (userId == null || userId.isBlank()) throw new IllegalArgumentException("userId is required");
        Instant now = Instant.now(clock);
        evictExpired(now);
        Key key;
        do {
            key = new Key(userId, UUID.randomUUID().toString());
        } while (slots.containsKey(key));
        if (slots.size() >= maxConversations) evictOldest();
        ChatMemory memory = MessageWindowChatMemory.builder()
                .id(userId + ":" + key.conversationId())
                .maxMessages(maxMessages)
                .build();
        slots.put(key, new Slot(memory, now));
        return new Conversation(key.conversationId(), memory);
    }

    public synchronized Optional<Conversation> find(String userId, String conversationId) {
        if (userId == null || userId.isBlank() || conversationId == null || conversationId.isBlank())
            return Optional.empty();
        Instant now = Instant.now(clock);
        evictExpired(now);
        Key key = new Key(userId, conversationId);
        Slot slot = slots.get(key);
        if (slot == null) return Optional.empty();
        slots.put(key, new Slot(slot.memory(), now));
        return Optional.of(new Conversation(conversationId, slot.memory()));
    }

    public synchronized void remove(String userId, String conversationId) {
        slots.remove(new Key(userId, conversationId));
    }

    public synchronized int size() {
        evictExpired(Instant.now(clock));
        return slots.size();
    }

    private void evictExpired(Instant now) {
        slots.entrySet().removeIf(entry -> !entry.getValue().lastUse().plus(ttl).isAfter(now));
    }

    private void evictOldest() {
        slots.entrySet().stream()
                .min(Map.Entry.comparingByValue((left, right) -> left.lastUse().compareTo(right.lastUse())))
                .ifPresent(oldest -> slots.remove(oldest.getKey()));
    }
}
