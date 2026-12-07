/*
 * Module  : ConversationStore
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-04
 * Version : 1.0
 */
package tn.supcom.museum.api.ai;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.JacksonChatMessageJsonCodec;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.memory.ChatMemory;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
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

    record StoredConversation(String id, String userId, Instant createdAt, Instant lastActivity, String title,
                              String messagesJson, String visibleMessagesJson, String lockToken) { }
    record IdempotencyRecord(String conversationId, String requestHash, String responseJson,
                             Instant lockUntil, String lockToken) { }
    record Metadata(String id, Instant createdAt, Instant lastActivity, String title) { }
    record Snapshot(Metadata metadata, List<AiConversationMessage> messages) { }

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
        Optional<IdempotencyRecord> findIdempotency(String userId, String key, Instant now, Duration ttl);
        boolean reserveIdempotency(String userId, String id, String lockToken, String key,
                                   String requestHash, Instant now, Instant lockUntil);
        void releaseIdempotency(String userId, String id, String lockToken, String key);
        Optional<StoredConversation> acquire(String userId, String id, String lockToken,
                                             Instant now, Instant lockUntil, Duration ttl);
        Optional<StoredConversation> read(String userId, String id, Instant now, Duration ttl);
        List<StoredConversation> list(String userId, Instant now, Duration ttl, int limit);
        void save(String userId, String id, String lockToken, String messagesJson,
                  String visibleMessagesJson, String title, String idempotencyKey, String responseJson,
                  Instant now, Instant lockUntil);
        void release(String userId, String id, String lockToken);
        void remove(String userId, String id, String lockToken);
        int count(Instant now, Duration ttl);
    }

    public static final class Conversation {
        private final String id;
        private final ChatMemory memory;
        private final String userId;
        private final String lockToken;
        private final List<AiConversationMessage> visibleMessages;
        private String title;
        private List<GuidanceIndex.Hit> latestSourceReferences = List.of();
        private boolean latestAnswerRecorded;

        private Conversation(String id, ChatMemory memory, String userId, String lockToken,
                             List<AiConversationMessage> visibleMessages, String title) {
            this.id = id;
            this.memory = memory;
            this.userId = userId;
            this.lockToken = lockToken;
            this.visibleMessages = new ArrayList<>(visibleMessages);
            this.title = title == null ? "" : title;
        }

        public String id() { return id; }
        public ChatMemory memory() { return memory; }
        public String userId() { return userId; }
        public String lockToken() { return lockToken; }

        void recordLatestAnswerSources(List<GuidanceIndex.Hit> sourceReferences) {
            latestSourceReferences = sourceReferences == null ? List.of() : List.copyOf(sourceReferences);
            latestAnswerRecorded = true;
        }
    }

    private static final ObjectMapper DISPLAY_JSON = new ObjectMapper();

    private final JacksonChatMessageJsonCodec codec = new JacksonChatMessageJsonCodec();
    private final Clock clock;
    private final Persistence persistence;

    @Inject
    public ConversationStore(MongoConversationPersistence persistence) {
        this(persistence, Clock.systemUTC());
    }

    public ConversationStore() {
        this.clock = Clock.systemUTC();
        this.persistence = null;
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

    Optional<IdempotencyRecord> findIdempotency(String userId, String key) {
        return persistence.findIdempotency(userId, key, clock.instant(), TTL);
    }

    boolean reserveIdempotency(Conversation conversation, String key, String requestHash) {
        requireLock(conversation);
        Instant now = clock.instant();
        return persistence.reserveIdempotency(conversation.userId(), conversation.id(), conversation.lockToken(),
                key, requestHash, now, now.plus(LOCK_LEASE));
    }

    boolean idempotencyClaimActive(IdempotencyRecord record) {
        return record.responseJson() == null && record.lockUntil().isAfter(clock.instant());
    }

    void releaseIdempotency(Conversation conversation, String key) {
        requireLock(conversation);
        persistence.releaseIdempotency(conversation.userId(), conversation.id(), conversation.lockToken(), key);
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
                .map(stored -> new Metadata(stored.id(), stored.createdAt(), stored.lastActivity(),
                        conversationTitle(stored)))
                .toList();
    }

    public Optional<Snapshot> snapshot(String userId, String conversationId) {
        if (blank(userId) || blank(conversationId)) return Optional.empty();
        return persistence.read(userId, conversationId, clock.instant(), TTL)
                .map(stored -> {
                    Conversation restored = conversation(stored, null);
                    return new Snapshot(new Metadata(stored.id(), stored.createdAt(), stored.lastActivity(),
                            conversationTitle(stored)),
                            List.copyOf(restored.visibleMessages));
                });
    }

    private String conversationTitle(StoredConversation stored) {
        if (stored.title() != null && !stored.title().isBlank()) return stored.title();
        List<AiConversationMessage> messages = deserializeVisibleMessages(stored.visibleMessagesJson());
        if (messages.isEmpty() && stored.messagesJson() != null)
            messages = visibleMessages(codec.messagesFromJson(stored.messagesJson()));
        return conversationTitle(messages);
    }

    private static String conversationTitle(List<AiConversationMessage> messages) {
        for (AiConversationMessage message : messages) {
            if ("user".equals(message.role) && message.content != null && !message.content.isBlank()) {
                String title = message.content.replaceAll("\\s+", " ").strip();
                int characters = title.codePointCount(0, title.length());
                return characters <= 80 ? title
                        : title.substring(0, title.offsetByCodePoints(0, 77)) + "...";
            }
        }
        return "";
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
        commit(conversation, null, null);
    }

    void commit(Conversation conversation, String idempotencyKey, String responseJson) {
        requireLock(conversation);
        Instant now = clock.instant();
        String messages;
        try {
            messages = codec.messagesToJson(window(conversation.memory().messages()));
        } catch (RuntimeException e) {
            throw new StorageException("Conversation history cannot be saved.");
        }
        List<AiConversationMessage> visibleMessages = visibleMessages(conversation);
        String title = conversation.title.isBlank() ? conversationTitle(visibleMessages) : conversation.title;
        String visibleMessagesJson;
        try {
            visibleMessagesJson = DISPLAY_JSON.writeValueAsString(visibleMessages);
        } catch (RuntimeException e) {
            throw new StorageException("Conversation history cannot be saved.");
        } catch (java.io.IOException e) {
            throw new StorageException("Conversation history cannot be saved.");
        }
        persistence.save(conversation.userId(), conversation.id(), conversation.lockToken(),
                messages, visibleMessagesJson, title, idempotencyKey, responseJson, now, now.plus(LOCK_LEASE));
        conversation.visibleMessages.clear();
        conversation.visibleMessages.addAll(visibleMessages);
        conversation.title = title;
        conversation.latestSourceReferences = List.of();
        conversation.latestAnswerRecorded = false;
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
            List<AiConversationMessage> visibleMessages = deserializeVisibleMessages(stored.visibleMessagesJson());
            if (visibleMessages.isEmpty() && !messages.isEmpty())
                visibleMessages = visibleMessages(messages);
            return new Conversation(stored.id(), memory, stored.userId(), lockToken, visibleMessages,
                    conversationTitle(stored));
        } catch (RuntimeException e) {
            throw new StorageException("Conversation history cannot be read.");
        }
    }

    private static List<AiConversationMessage> deserializeVisibleMessages(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            List<AiConversationMessage> messages = DISPLAY_JSON.readValue(json, new TypeReference<>() { });
            if (messages == null) throw new StorageException("Conversation history cannot be read.");
            for (AiConversationMessage message : messages) {
                if (message == null || message.content == null ||
                        !List.of("user", "assistant").contains(message.role))
                    throw new StorageException("Conversation history cannot be read.");
                if ("user".equals(message.role)) {
                    message.sources = List.of();
                    message.sourceReferences = List.of();
                    continue;
                }
                if (message.sourceReferences == null ||
                        message.sourceReferences.stream().anyMatch(hit -> hit == null || hit.title() == null ||
                                hit.reference() == null || hit.text() == null || !Double.isFinite(hit.score())))
                    throw new StorageException("Conversation history cannot be read.");
                message.sourceReferences = List.copyOf(message.sourceReferences);
                message.sources = message.sourceReferences.stream()
                        .map(GuidanceIndex.Hit::title).distinct().toList();
            }
            return List.copyOf(messages);
        } catch (java.io.IOException e) {
            throw new StorageException("Conversation history cannot be read.");
        }
    }

    private static List<AiConversationMessage> visibleMessages(Conversation conversation) {
        List<AiConversationMessage> current = visibleMessages(conversation.memory().messages());
        int previousIndex = conversation.visibleMessages.size() - 1;
        for (int currentIndex = current.size() - 1; currentIndex >= 0; currentIndex--) {
            AiConversationMessage message = current.get(currentIndex);
            while (previousIndex >= 0) {
                AiConversationMessage previous = conversation.visibleMessages.get(previousIndex--);
                if (previous.role.equals(message.role) && previous.content.equals(message.content)) {
                    current.set(currentIndex, new AiConversationMessage(message.role, message.content,
                            previous.sources, previous.sourceReferences));
                    break;
                }
            }
        }
        if (conversation.latestAnswerRecorded) {
            for (int i = current.size() - 1; i >= 0; i--) {
                AiConversationMessage message = current.get(i);
                if ("assistant".equals(message.role)) {
                    List<String> sources = conversation.latestSourceReferences.stream()
                            .map(GuidanceIndex.Hit::title).distinct().toList();
                    current.set(i, new AiConversationMessage(message.role, message.content, sources,
                            conversation.latestSourceReferences));
                    break;
                }
            }
        }
        return current.size() <= MAX_MESSAGES ? List.copyOf(current)
                : List.copyOf(current.subList(current.size() - MAX_MESSAGES, current.size()));
    }

    private static List<AiConversationMessage> visibleMessages(List<ChatMessage> messages) {
        List<AiConversationMessage> visible = new ArrayList<>();
        for (ChatMessage message : messages) {
            if (message instanceof UserMessage userMessage) {
                String content = AiChatService.visibleUserMessage(userMessage.singleText());
                if (content != null && !content.isBlank())
                    visible.add(new AiConversationMessage("user", content));
            } else if (message instanceof AiMessage assistantMessage
                    && assistantMessage.text() != null && !assistantMessage.text().isBlank()) {
                visible.add(new AiConversationMessage("assistant", assistantMessage.text()));
            }
        }
        return visible;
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
