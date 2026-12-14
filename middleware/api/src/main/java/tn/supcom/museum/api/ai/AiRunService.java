/*
 * Module  : AiRunService
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-14
 * Version : 1.0
 */
package tn.supcom.museum.api.ai;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.util.logging.Logger;
import java.util.stream.Collectors;

/**
 * Termine et enregistre une execution : document {@code ai_runs} et une ligne de journal structuree. Un
 * echec de stockage n'interrompt jamais la reponse a l'utilisateur.
 */
@ApplicationScoped
public class AiRunService {
    static final Logger RUNS = Logger.getLogger("tn.supcom.museum.api.ai.runs");
    private static final Logger LOG = Logger.getLogger(AiRunService.class.getName());

    @Inject AiRunStore store;
    @Inject AiConfig config;

    public AiRunService() {
    }

    AiRunService(AiRunStore store, AiConfig config) {
        this.store = store;
        this.config = config;
    }

    AiRun record(RunRecorder recorder) {
        AiRun run = recorder.finish(config == null ? null : config.priceInputPerMTok().orElse(null),
                config == null ? null : config.priceOutputPerMTok().orElse(null));
        RUNS.info(() -> line(run));
        if (store != null) {
            try {
                store.save(run);
            } catch (RuntimeException e) {
                LOG.warning("AI run not stored: " + e.getClass().getSimpleName());
            }
        }
        return run;
    }

    /** Ligne de journal : metadonnees seulement, aucun texte. */
    static String line(AiRun run) {
        String tools = run.toolCalls.stream().map(t -> t.name + ":" + t.outcome + ":" + t.latencyMs + "ms")
                .collect(Collectors.joining(",", "[", "]"));
        return "AI run id=" + run.runId + " kind=" + run.kind + " mode=" + run.mode + " model=" + dash(run.model)
                + " prompt=" + run.promptId + ".v" + run.promptVersion + "/" + run.promptHash.substring(0, 12)
                + " corpus=" + run.corpusHash.substring(0, Math.min(12, run.corpusHash.length()))
                + " latencyMs=" + run.latencyMs + " llmCalls=" + run.llmCalls + " inputTokens=" + run.inputTokens
                + " outputTokens=" + run.outputTokens + " tools=" + tools + " retrieval=" + dash(run.retrievalMethod)
                + "/" + run.retrievalResults + " outcome=" + run.outcome
                + (run.estimatedCost == null ? "" : " cost=" + run.estimatedCost);
    }

    private static String dash(String v) {
        return v == null ? "-" : v;
    }
}
