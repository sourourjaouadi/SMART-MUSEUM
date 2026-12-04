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
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Memoire courte des conversations, en memoire : les N derniers messages par cle
 * (utilisateur + conversationId), expiree apres une periode d'inactivite. Rien n'est persiste.
 */
public class ConversationStore {
    private record Slot(ChatMemory memory, Instant lastUse) { }

    private final Map<String, Slot> slots = new ConcurrentHashMap<>();
    private final int maxMessages;
    private final Duration ttl;
    private final int maxConversations;
    private final Clock clock;

    public ConversationStore(int maxMessages, Duration ttl, int maxConversations, Clock clock) {
        this.maxMessages = maxMessages;
        this.ttl = ttl;
        this.maxConversations = maxConversations;
        this.clock = clock;
    }

    public ChatMemory memory(String key) {
        Instant now = Instant.now(clock);
        evict(now);
        Slot slot = slots.compute(key, (k, existing) -> existing == null
                ? new Slot(MessageWindowChatMemory.builder().id(k).maxMessages(maxMessages).build(), now)
                : new Slot(existing.memory(), now));
        return slot.memory();
    }

    public int size() {
        return slots.size();
    }

    private void evict(Instant now) {
        slots.entrySet().removeIf(e -> e.getValue().lastUse().plus(ttl).isBefore(now));
        if (slots.size() >= maxConversations) {
            slots.entrySet().stream().min(Map.Entry.comparingByValue((a, b) -> a.lastUse().compareTo(b.lastUse())))
                    .ifPresent(oldest -> slots.remove(oldest.getKey()));
        }
    }
}
