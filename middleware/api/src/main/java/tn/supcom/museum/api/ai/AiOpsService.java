/*
 * Module  : AiOpsService
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-14
 * Version : 1.0
 */
package tn.supcom.museum.api.ai;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import tn.supcom.museum.api.error.ApiException;
import tn.supcom.museum.api.service.InternalServiceClient;
import tn.supcom.museum.core.model.HitlMetrics;

import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.logging.Logger;

/**
 * Indicateurs LLMOps (GET /api/ai/ops/metrics, ADMIN) calcules a partir des documents {@code ai_runs} et
 * {@code ai_feedback} de la periode, et des indicateurs HITL de CORE. Uniquement des agregats : aucun texte,
 * aucune empreinte d'utilisateur.
 */
@ApplicationScoped
public class AiOpsService {
    private static final Logger LOG = Logger.getLogger(AiOpsService.class.getName());
    static final int MAX_RUNS = 20_000;
    static final Duration DEFAULT_PERIOD = Duration.ofDays(7);
    static final Duration MAX_PERIOD = Duration.ofDays(92);

    @Inject AiRunStore store;
    @Inject InternalServiceClient services;

    public AiOpsService() {
    }

    AiOpsService(AiRunStore store, InternalServiceClient services) {
        this.store = store;
        this.services = services;
    }

    /** Agregats par jour (UTC). */
    public static class Day {
        public String day;
        public int runs;
        public int errors;
        public long inputTokens;
        public long outputTokens;
        public Double estimatedCost;
    }

    /** Utilisation d'un outil MCP. */
    public static class ToolUsage {
        public int calls;
        public int errors;
        public long averageLatencyMs;
    }

    /** Reponse de l'endpoint. */
    public static class Metrics {
        public String from;
        public String to;
        public int runs;
        public boolean truncated;
        public Map<String, Integer> byKind = new LinkedHashMap<>();
        public Map<String, Integer> byMode = new LinkedHashMap<>();
        public Map<String, Integer> byOutcome = new LinkedHashMap<>();
        public Map<String, Integer> byPrompt = new LinkedHashMap<>();
        /** Erreurs du fournisseur et delais depasses / executions (les refus ne sont pas des erreurs). */
        public Double errorRate;
        public Long latencyP50Ms;
        public Long latencyP95Ms;
        public long inputTokens;
        public long outputTokens;
        public Double estimatedCost;
        public List<Day> perDay = new ArrayList<>();
        public Map<String, ToolUsage> tools = new TreeMap<>();
        /** Executions avec recherche dans les guides passees par les mots-cles (sans embeddings) / avec recherche. */
        public Double keywordFallbackRate;
        public int feedbackUp;
        public int feedbackDown;
        public int feedbackFromHitl;
        /** Retours / executions. */
        public Double feedbackRate;
        /** Retours positifs / retours. */
        public Double positiveFeedbackRate;
        public HitlMetrics hitl;
        public String hitlNote;
    }

    public Metrics metrics(String fromText, String toText) {
        Instant to = toText == null || toText.isBlank() ? Instant.now() : parse(toText, "to");
        Instant from = fromText == null || fromText.isBlank() ? to.minus(DEFAULT_PERIOD) : parse(fromText, "from");
        if (!from.isBefore(to)) throw ApiException.badRequest("from doit précéder to");
        if (Duration.between(from, to).compareTo(MAX_PERIOD) > 0) throw ApiException.badRequest("période limitée à 92 jours");

        List<AiRun> runs;
        List<AiFeedback> feedback;
        try {
            runs = store.between(from, to, MAX_RUNS + 1);
            List<String> ids = runs.stream().map(r -> r.runId).limit(MAX_RUNS).toList();
            feedback = store.feedbackFor(ids);
        } catch (RuntimeException e) {
            LOG.warning("AI ops metrics unavailable: " + e.getClass().getSimpleName());
            throw new ApiException(503, "AI_UNAVAILABLE", "Stockage des exécutions indisponible.");
        }
        Metrics m = aggregate(runs, feedback, from, to);
        try {
            m.hitl = services.hitlMetrics(from.toString(), to.toString());
        } catch (RuntimeException e) {
            m.hitlNote = "Indicateurs HITL indisponibles (CORE ne répond pas).";
        }
        return m;
    }

    /** Calcul pur, teste sur un jeu fixe. */
    static Metrics aggregate(List<AiRun> allRuns, List<AiFeedback> feedback, Instant from, Instant to) {
        Metrics m = new Metrics();
        m.from = from.toString();
        m.to = to.toString();
        m.truncated = allRuns.size() > MAX_RUNS;
        List<AiRun> runs = m.truncated ? allRuns.subList(0, MAX_RUNS) : allRuns;
        m.runs = runs.size();
        Map<String, Day> days = new TreeMap<>();
        Map<String, long[]> toolLatency = new TreeMap<>();
        List<Long> latencies = new ArrayList<>();
        int errors = 0, withRetrieval = 0, keyword = 0;
        boolean anyCost = false;
        double cost = 0;
        for (AiRun r : runs) {
            m.byKind.merge(r.kind, 1, Integer::sum);
            m.byMode.merge(r.mode, 1, Integer::sum);
            m.byOutcome.merge(r.outcome, 1, Integer::sum);
            m.byPrompt.merge(r.promptId + ".v" + r.promptVersion, 1, Integer::sum);
            boolean error = AiRun.PROVIDER_ERROR.equals(r.outcome) || AiRun.TIMEOUT.equals(r.outcome);
            if (error) errors++;
            latencies.add(r.latencyMs);
            m.inputTokens += r.inputTokens;
            m.outputTokens += r.outputTokens;
            Day d = days.computeIfAbsent(r.createdAt.substring(0, 10), k -> {
                Day x = new Day();
                x.day = k;
                return x;
            });
            d.runs++;
            if (error) d.errors++;
            d.inputTokens += r.inputTokens;
            d.outputTokens += r.outputTokens;
            if (r.estimatedCost != null) {
                anyCost = true;
                cost += r.estimatedCost;
                d.estimatedCost = round6((d.estimatedCost == null ? 0 : d.estimatedCost) + r.estimatedCost);
            }
            for (AiRun.ToolCall t : r.toolCalls) {
                ToolUsage u = m.tools.computeIfAbsent(t.name, k -> new ToolUsage());
                u.calls++;
                if (!AiRun.OK.equals(t.outcome)) u.errors++;
                long[] sum = toolLatency.computeIfAbsent(t.name, k -> new long[1]);
                sum[0] += t.latencyMs;
            }
            if (r.retrievalMethod != null) {
                withRetrieval++;
                if (GuidanceIndex.METHOD_KEYWORDS.equals(r.retrievalMethod)) keyword++;
            }
        }
        m.tools.forEach((name, u) -> u.averageLatencyMs = toolLatency.get(name)[0] / Math.max(1, u.calls));
        m.perDay.addAll(days.values());
        if (m.runs > 0) m.errorRate = ratio(errors, m.runs);
        if (anyCost) m.estimatedCost = round6(cost);
        if (!latencies.isEmpty()) {
            latencies.sort(Long::compare);
            m.latencyP50Ms = percentile(latencies, 50);
            m.latencyP95Ms = percentile(latencies, 95);
        }
        if (withRetrieval > 0) m.keywordFallbackRate = ratio(keyword, withRetrieval);
        for (AiFeedback f : feedback) {
            if (AiFeedback.UP.equals(f.rating)) m.feedbackUp++;
            else if (AiFeedback.DOWN.equals(f.rating)) m.feedbackDown++;
            if (AiFeedback.SOURCE_HITL.equals(f.source)) m.feedbackFromHitl++;
        }
        int rated = m.feedbackUp + m.feedbackDown;
        if (m.runs > 0) m.feedbackRate = ratio(rated, m.runs);
        if (rated > 0) m.positiveFeedbackRate = ratio(m.feedbackUp, rated);
        return m;
    }

    /** Rang le plus proche (nearest-rank) sur une liste triee. */
    static long percentile(List<Long> sorted, int p) {
        int rank = (int) Math.ceil(p / 100.0 * sorted.size());
        return sorted.get(Math.max(0, Math.min(sorted.size() - 1, rank - 1)));
    }

    private static double ratio(int part, int total) {
        return Math.round(part * 10_000.0 / total) / 10_000.0;
    }

    private static double round6(double v) {
        return Math.round(v * 1_000_000.0) / 1_000_000.0;
    }

    private static Instant parse(String value, String name) {
        try {
            return Instant.parse(value.strip());
        } catch (DateTimeParseException e) {
            throw ApiException.badRequest(name + " doit être une date ISO 8601 UTC, par exemple 2026-12-14T00:00:00Z");
        }
    }
}
