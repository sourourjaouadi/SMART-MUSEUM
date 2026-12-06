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
    private final Map<String, ConversationStore.IdempotencyRecord> idempotency = new HashMap<>();
    private boolean unavailable;

    void setUnavailable(boolean unavailable) {
        this.unavailable = unavailable;
    }

    synchronized void seedLegacy(ConversationStore.StoredConversation conversation) {
        documents.put(conversation.id(), conversation);
    }

    @Override
    public synchronized Optional<ConversationStore.IdempotencyRecord> findIdempotency(
            String userId, String key, Instant now, Duration ttl) {
        checkAvailable();
        expire(now, ttl);
        return Optional.ofNullable(idempotency.get(compositeKey(userId, key)));
    }

    @Override
    public synchronized boolean reserveIdempotency(String userId, String id, String lockToken, String key,
                                                   String requestHash, Instant now, Instant lockUntil) {
        checkAvailable();
        ConversationStore.StoredConversation document = documents.get(id);
        if (document == null || !document.userId().equals(userId) || !lockToken.equals(document.lockToken())
                || !lockExpiries.get(id).isAfter(now)) return false;
        String compositeKey = compositeKey(userId, key);
        ConversationStore.IdempotencyRecord existing = idempotency.get(compositeKey);
        if (existing == null || (existing.conversationId().equals(id) && existing.responseJson() == null
                && !existing.lockUntil().isAfter(now))) {
            idempotency.put(compositeKey, new ConversationStore.IdempotencyRecord(
                    id, requestHash, null, lockUntil, lockToken));
            return true;
        }
        return false;
    }

    @Override
    public synchronized void releaseIdempotency(String userId, String id, String lockToken, String key) {
        checkAvailable();
        String compositeKey = compositeKey(userId, key);
        ConversationStore.IdempotencyRecord record = idempotency.get(compositeKey);
        if (record != null && record.conversationId().equals(id) && record.lockToken().equals(lockToken)
                && record.responseJson() == null) idempotency.remove(compositeKey);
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
            removeIdempotencyForConversation(oldest);
        }
        ConversationStore.StoredConversation document =
                new ConversationStore.StoredConversation(id, userId, now, now, "", "[]", "[]", lockToken);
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
                id, userId, document.createdAt(), now, document.title(), document.messagesJson(),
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
                                  String visibleMessagesJson, String title,
                                  String idempotencyKey, String responseJson,
                                  Instant now, Instant lockUntil) {
        checkAvailable();
        ConversationStore.StoredConversation document = documents.get(id);
        if (document == null || !document.userId().equals(userId) || !lockToken.equals(document.lockToken())
                || !lockExpiries.get(id).isAfter(now))
            throw new ConversationStore.StorageException("claim expired");
        ConversationStore.IdempotencyRecord record = null;
        String compositeKey = null;
        if (idempotencyKey != null) {
            compositeKey = compositeKey(userId, idempotencyKey);
            record = idempotency.get(compositeKey);
            if (record == null || !record.conversationId().equals(id) || !record.lockToken().equals(lockToken)
                    || record.responseJson() != null)
                throw new ConversationStore.StorageException("Idempotency reservation is unavailable.");
        }
        documents.put(id, new ConversationStore.StoredConversation(
                id, userId, document.createdAt(), now, title, messagesJson, visibleMessagesJson, lockToken));
        lockExpiries.put(id, lockUntil);
        if (idempotencyKey != null) {
            idempotency.put(compositeKey, new ConversationStore.IdempotencyRecord(
                    id, record.requestHash(), responseJson, lockUntil, lockToken));
        }
    }

    @Override
    public synchronized void release(String userId, String id, String lockToken) {
        checkAvailable();
        ConversationStore.StoredConversation document = documents.get(id);
        if (document != null && document.userId().equals(userId) && lockToken.equals(document.lockToken())) {
            documents.put(id, new ConversationStore.StoredConversation(
                    id, userId, document.createdAt(), document.lastActivity(), document.title(), document.messagesJson(),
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
            removeIdempotencyForConversation(id);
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
        idempotency.values().removeIf(record -> !documents.containsKey(record.conversationId()));
    }

    private static String compositeKey(String userId, String key) {
        return userId + "\u0000" + key;
    }

    private void removeIdempotencyForConversation(String conversationId) {
        idempotency.entrySet().removeIf(entry -> entry.getValue().conversationId().equals(conversationId));
    }

    private void checkAvailable() {
        if (unavailable) throw new ConversationStore.StorageException("test database unavailable");
    }
}
