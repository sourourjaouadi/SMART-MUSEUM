/*
 * Module  : ConversationStore
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-04
 * Version : 1.0
 */
package tn.supcom.museum.api.ai;

import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.JacksonChatMessageJsonCodec;
import dev.langchain4j.memory.ChatMemory;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Conversation lifecycle and memory serialization. MongoDB owns durable state; each request
 * works against a local memory snapshot and persists it only after the assistant turn succeeds.
 */
@ApplicationScoped
public class ConversationStore {
    static final int MAX_MESSAGES = 10;
    static final int MAX_CONVERSATIONS = 1000;
    static final Duration TTL = Duration.ofMinutes(30);
    static final Duration LOCK_LEASE = Duration.ofMinutes(5);

    record StoredConversation(String id, String userId, Instant createdAt, Instant lastActivity,
                              String messagesJson, String lockToken) { }
    record Metadata(String id, Instant createdAt, Instant lastActivity) { }
    record Snapshot(Metadata metadata, List<ChatMessage> messages) { }

    static class StorageException extends RuntimeException {
        StorageException(String message) { super(message); }
        StorageException(String message, Throwable cause) { super(message, cause); }
    }

    static final class BusyException extends StorageException {
        BusyException(String message) { super(message); }
    }

    static final class CapacityException extends StorageException {
        CapacityException(String message) { super(message); }
    }

    interface Persistence {
        StoredConversation create(String userId, String id, String lockToken, Instant now,
                                  Instant lockUntil, Duration ttl, int maxConversations);
        Optional<StoredConversation> acquire(String userId, String id, String lockToken,
                                             Instant now, Instant lockUntil, Duration ttl);
        Optional<StoredConversation> read(String userId, String id, Instant now, Duration ttl);
        List<StoredConversation> list(String userId, Instant now, Duration ttl, int limit);
        void save(String userId, String id, String lockToken, String messagesJson,
                  Instant now, Instant lockUntil);
        void release(String userId, String id, String lockToken);
        void remove(String userId, String id, String lockToken);
        int count(Instant now, Duration ttl);
    }

    public record Conversation(String id, ChatMemory memory, String userId, String lockToken) { }

    private final JacksonChatMessageJsonCodec codec = new JacksonChatMessageJsonCodec();
    private final Clock clock;
    private final Persistence persistence;

    @Inject
    public ConversationStore(MongoConversationPersistence persistence) {
        this(persistence, Clock.systemUTC());
    }

    ConversationStore(Persistence persistence, Clock clock) {
        if (persistence == null || clock == null) throw new IllegalArgumentException("Persistence and clock are required.");
        this.persistence = persistence;
        this.clock = clock;
    }

    public Conversation create(String userId) {
        requireUser(userId);
        Instant now = clock.instant();
        String id = UUID.randomUUID().toString();
        String token = UUID.randomUUID().toString();
        StoredConversation stored = persistence.create(userId, id, token, now, now.plus(LOCK_LEASE),
                TTL, MAX_CONVERSATIONS);
        return conversation(stored, token);
    }

    /** Claims a conversation for one request; concurrent turns are rejected instead of overwriting history. */
    public Optional<Conversation> acquire(String userId, String conversationId) {
        if (blank(userId) || blank(conversationId)) return Optional.empty();
        Instant now = clock.instant();
        String token = UUID.randomUUID().toString();
        return persistence.acquire(userId, conversationId, token, now, now.plus(LOCK_LEASE), TTL)
                .map(stored -> conversation(stored, token));
    }

    /** Read-only snapshot for status and tests; application requests should use acquire(). */
    public Optional<Conversation> find(String userId, String conversationId) {
        if (blank(userId) || blank(conversationId)) return Optional.empty();
        return persistence.read(userId, conversationId, clock.instant(), TTL)
                .map(stored -> conversation(stored, null));
    }

    public List<Metadata> list(String userId) {
        requireUser(userId);
        return persistence.list(userId, clock.instant(), TTL, MAX_CONVERSATIONS).stream()
                .map(stored -> new Metadata(stored.id(), stored.createdAt(), stored.lastActivity()))
                .toList();
    }

    public Optional<Snapshot> snapshot(String userId, String conversationId) {
        if (blank(userId) || blank(conversationId)) return Optional.empty();
        return persistence.read(userId, conversationId, clock.instant(), TTL)
                .map(stored -> {
                    Conversation restored = conversation(stored, null);
                    return new Snapshot(new Metadata(stored.id(), stored.createdAt(), stored.lastActivity()),
                            List.copyOf(restored.memory().messages()));
                });
    }

    public boolean delete(String userId, String conversationId) {
        Optional<Conversation> claimed = acquire(userId, conversationId);
        if (claimed.isEmpty()) return false;
        Conversation conversation = claimed.get();
        boolean removed = false;
        try {
            remove(conversation);
            removed = true;
            return true;
        } finally {
            if (!removed) release(conversation);
        }
    }

    public void commit(Conversation conversation) {
        requireLock(conversation);
        Instant now = clock.instant();
        String messages;
        try {
            messages = codec.messagesToJson(window(conversation.memory().messages()));
        } catch (RuntimeException e) {
            throw new StorageException("Conversation history cannot be saved.");
        }
        persistence.save(conversation.userId(), conversation.id(), conversation.lockToken(),
                messages, now, now.plus(LOCK_LEASE));
    }

    public void release(Conversation conversation) {
        if (conversation == null || blank(conversation.lockToken())) return;
        persistence.release(conversation.userId(), conversation.id(), conversation.lockToken());
    }

    public void remove(Conversation conversation) {
        requireLock(conversation);
        persistence.remove(conversation.userId(), conversation.id(), conversation.lockToken());
    }

    public int size() {
        return persistence.count(clock.instant(), TTL);
    }

    private Conversation conversation(StoredConversation stored, String lockToken) {
        try {
            ChatMemory memory = MessageWindowChatMemory.builder()
                    .id(stored.userId() + ":" + stored.id())
                    .maxMessages(MAX_MESSAGES)
                    .build();
            List<ChatMessage> messages = codec.messagesFromJson(stored.messagesJson());
            messages.forEach(memory::add);
            return new Conversation(stored.id(), memory, stored.userId(), lockToken);
        } catch (RuntimeException e) {
            throw new StorageException("Conversation history cannot be read.");
        }
    }

    private static List<ChatMessage> window(List<ChatMessage> messages) {
        return messages.size() <= MAX_MESSAGES ? List.copyOf(messages)
                : List.copyOf(messages.subList(messages.size() - MAX_MESSAGES, messages.size()));
    }

    private static void requireUser(String userId) {
        if (blank(userId)) throw new IllegalArgumentException("userId is required");
    }

    private static void requireLock(Conversation conversation) {
        if (conversation == null || blank(conversation.lockToken()))
            throw new IllegalArgumentException("A claimed conversation is required.");
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
