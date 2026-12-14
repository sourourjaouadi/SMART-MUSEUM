/*
 * Module  : AiRun
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-14
 * Version : 1.0
 */
package tn.supcom.museum.api.ai;

import java.util.ArrayList;
import java.util.List;

/**
 * Une execution de l'assistant (un tour de chat) ou d'une explication, collection {@code ai_runs}.
 * <p>
 * Uniquement des metadonnees : <b>jamais</b> le message de l'utilisateur, la reponse, le prompt, un JWT,
 * une cle d'API ni l'identifiant brut de l'utilisateur (seulement une empreinte HMAC).
 */
public class AiRun {
    public static final String CHAT = "chat";
    public static final String EXPLAIN = "explain";

    public static final String OK = "OK";
    public static final String PROVIDER_ERROR = "PROVIDER_ERROR";
    public static final String TIMEOUT = "TIMEOUT";
    public static final String REFUSED = "REFUSED";

    public String runId;
    public String kind;
    public String createdAt;
    public String userIdHash;
    /** Zones interrogees par les outils pendant l'execution. */
    public List<String> zoneIds = new ArrayList<>();
    public String promptId;
    public int promptVersion;
    public String promptHash;
    public String mode;
    public String model;
    public String embeddingModel;
    public String corpusHash;
    public long latencyMs;
    /** Nombre d'appels au modele de langage (0 en mode mock). */
    public int llmCalls;
    public long inputTokens;
    public long outputTokens;
    public List<ToolCall> toolCalls = new ArrayList<>();
    public String retrievalMethod;
    public int retrievalResults;
    public String outcome = OK;
    /** Cout estime, seulement si AI_PRICE_INPUT_PER_MTOK et AI_PRICE_OUTPUT_PER_MTOK sont definis. */
    public Double estimatedCost;

    public AiRun() {
    }

    /** Appel d'outil MCP : nom, resultat (OK ou ERROR) et duree. */
    public static class ToolCall {
        public String name;
        public String outcome;
        public long latencyMs;

        public ToolCall() {
        }

        public ToolCall(String name, String outcome, long latencyMs) {
            this.name = name;
            this.outcome = outcome;
            this.latencyMs = latencyMs;
        }
    }
}
