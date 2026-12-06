package tn.supcom.museum.api.ai;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

final class TestConversationPersistence implements ConversationStore.Persistence {
    private final Map<String, ConversationStore.StoredConversation> documents = new HashMap<>();
    private final Map<String, Instant> lockExpiries = new HashMap<>();
    private boolean unavailable;

    void setUnavailable(boolean unavailable) {
        this.unavailable = unavailable;
    }

    @Override
    public synchronized ConversationStore.StoredConversation create(
            String userId, String id, String lockToken, Instant now, Instant lockUntil,
            Duration ttl, int maxConversations) {
        checkAvailable();
        expire(now, ttl);
        while (documents.size() >= maxConversations) {
            String oldest = documents.values().stream()
                    .filter(document -> !lockExpiries.containsKey(document.id())
                            || !lockExpiries.get(document.id()).isAfter(now))
                    .min(Comparator.comparing(ConversationStore.StoredConversation::lastActivity))
                    .map(ConversationStore.StoredConversation::id)
                    .orElseThrow(() -> new ConversationStore.CapacityException("No inactive conversation can be evicted."));
            documents.remove(oldest);
            lockExpiries.remove(oldest);
        }
        ConversationStore.StoredConversation document =
                new ConversationStore.StoredConversation(id, userId, now, now, "[]", "[]", lockToken);
        documents.put(id, document);
        lockExpiries.put(id, lockUntil);
        return document;
    }

    @Override
    public synchronized Optional<ConversationStore.StoredConversation> acquire(
            String userId, String id, String lockToken, Instant now, Instant lockUntil, Duration ttl) {
        checkAvailable();
        expire(now, ttl);
        ConversationStore.StoredConversation document = documents.get(id);
        if (document == null || !document.userId().equals(userId)) return Optional.empty();
        Instant currentLock = lockExpiries.get(id);
        if (currentLock != null && currentLock.isAfter(now)) throw new ConversationStore.BusyException("busy");
        ConversationStore.StoredConversation acquired = new ConversationStore.StoredConversation(
                id, userId, document.createdAt(), now, document.messagesJson(),
                document.visibleMessagesJson(), lockToken);
        documents.put(id, acquired);
        lockExpiries.put(id, lockUntil);
        return Optional.of(acquired);
    }

    @Override
    public synchronized Optional<ConversationStore.StoredConversation> read(
            String userId, String id, Instant now, Duration ttl) {
        checkAvailable();
        expire(now, ttl);
        ConversationStore.StoredConversation document = documents.get(id);
        return document == null || !document.userId().equals(userId)
                ? Optional.empty() : Optional.of(document);
    }

    @Override
    public synchronized List<ConversationStore.StoredConversation> list(
            String userId, Instant now, Duration ttl, int limit) {
        checkAvailable();
        expire(now, ttl);
        return documents.values().stream()
                .filter(document -> document.userId().equals(userId))
                .sorted(Comparator.comparing(ConversationStore.StoredConversation::lastActivity).reversed())
                .limit(limit)
                .toList();
    }

    @Override
    public synchronized void save(String userId, String id, String lockToken, String messagesJson,
                                  String visibleMessagesJson, Instant now, Instant lockUntil) {
        checkAvailable();
        ConversationStore.StoredConversation document = documents.get(id);
        if (document == null || !document.userId().equals(userId) || !lockToken.equals(document.lockToken())
                || !lockExpiries.get(id).isAfter(now))
            throw new ConversationStore.StorageException("claim expired");
        documents.put(id, new ConversationStore.StoredConversation(
                id, userId, document.createdAt(), now, messagesJson, visibleMessagesJson, lockToken));
        lockExpiries.put(id, lockUntil);
    }

    @Override
    public synchronized void release(String userId, String id, String lockToken) {
        checkAvailable();
        ConversationStore.StoredConversation document = documents.get(id);
        if (document != null && document.userId().equals(userId) && lockToken.equals(document.lockToken())) {
            documents.put(id, new ConversationStore.StoredConversation(
                    id, userId, document.createdAt(), document.lastActivity(), document.messagesJson(),
                    document.visibleMessagesJson(), null));
            lockExpiries.remove(id);
        }
    }

    @Override
    public synchronized void remove(String userId, String id, String lockToken) {
        checkAvailable();
        ConversationStore.StoredConversation document = documents.get(id);
        if (document != null && document.userId().equals(userId) && lockToken.equals(document.lockToken())) {
            documents.remove(id);
            lockExpiries.remove(id);
        }
    }

    @Override
    public synchronized int count(Instant now, Duration ttl) {
        checkAvailable();
        expire(now, ttl);
        return documents.size();
    }

    private void expire(Instant now, Duration ttl) {
        documents.values().removeIf(document -> !document.lastActivity().plus(ttl).isAfter(now));
        lockExpiries.keySet().removeIf(id -> !documents.containsKey(id));
    }

    private void checkAvailable() {
        if (unavailable) throw new ConversationStore.StorageException("test database unavailable");
    }
}
