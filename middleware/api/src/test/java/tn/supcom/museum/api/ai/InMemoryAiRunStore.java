package tn.supcom.museum.api.ai;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/** Stockage en memoire des executions et des retours, pour les tests (meme contrat que MongoAiRunStore). */
class InMemoryAiRunStore implements AiRunStore {
    final List<AiRun> runs = new CopyOnWriteArrayList<>();
    final Map<String, AiFeedback> feedback = new ConcurrentHashMap<>();
    RuntimeException failure;

    @Override
    public void save(AiRun run) {
        if (failure != null) throw failure;
        runs.add(run);
    }

    @Override
    public Optional<AiRun> find(String runId) {
        if (failure != null) throw failure;
        return runs.stream().filter(r -> r.runId.equals(runId)).findFirst();
    }

    @Override
    public List<AiRun> between(Instant from, Instant to, int limit) {
        if (failure != null) throw failure;
        List<AiRun> out = new ArrayList<>();
        for (AiRun r : runs) {
            Instant at = Instant.parse(r.createdAt);
            if (!at.isBefore(from) && at.isBefore(to)) out.add(r);
        }
        out.sort(Comparator.comparing(r -> r.createdAt));
        return out.size() > limit ? out.subList(0, limit) : out;
    }

    @Override
    public void saveFeedback(AiFeedback f) {
        if (failure != null) throw failure;
        feedback.put(f.runId, f);
    }

    @Override
    public Optional<AiFeedback> feedback(String runId) {
        return Optional.ofNullable(feedback.get(runId));
    }

    @Override
    public List<AiFeedback> feedbackFor(List<String> runIds) {
        return runIds.stream().map(feedback::get).filter(java.util.Objects::nonNull).toList();
    }
}
