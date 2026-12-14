/*
 * Module  : RunRecorder
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-14
 * Version : 1.0
 */
package tn.supcom.museum.api.ai;

import java.io.InterruptedIOException;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.TimeoutException;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Collecte d'une execution pendant son deroulement. Les appels au modele sont comptes par
 * {@link AiRunListener}, sur le fil qui execute le tour (les appels LangChain4j synchrones restent sur ce fil).
 */
final class RunRecorder {
    /** Execution en cours sur ce fil, lue par l'ecouteur du modele. */
    static final ThreadLocal<RunRecorder> CURRENT = new ThreadLocal<>();

    private final AiRun run = new AiRun();
    private final long started = System.nanoTime();

    private RunRecorder() {
    }

    static RunRecorder start(String kind, String userId, PromptRegistry.Prompt prompt, String mode, String model,
                             String embeddingModel) {
        RunRecorder r = new RunRecorder();
        r.run.runId = UUID.randomUUID().toString();
        r.run.kind = kind;
        r.run.createdAt = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS).toString();
        r.run.userIdHash = userHash(userId);
        r.run.promptId = prompt.id();
        r.run.promptVersion = prompt.version();
        r.run.promptHash = prompt.sha256();
        r.run.mode = mode;
        r.run.model = model;
        r.run.embeddingModel = embeddingModel;
        r.run.corpusHash = GuidanceIndex.corpusHash();
        return r;
    }

    String runId() {
        return run.runId;
    }

    AiRun run() {
        return run;
    }

    synchronized void llmCall(Integer inputTokens, Integer outputTokens, boolean contentFiltered) {
        run.llmCalls++;
        if (inputTokens != null) run.inputTokens += inputTokens;
        if (outputTokens != null) run.outputTokens += outputTokens;
        if (contentFiltered) run.outcome = AiRun.REFUSED;
    }

    synchronized void llmError(Throwable error) {
        run.llmCalls++;
        failed(error);
    }

    synchronized void tool(String name, boolean ok, long latencyMs, String zoneId) {
        run.toolCalls.add(new AiRun.ToolCall(name, ok ? AiRun.OK : "ERROR", Math.max(0, latencyMs)));
        if (zoneId != null && !zoneId.isBlank() && zoneId.length() <= 64 && !run.zoneIds.contains(zoneId)) run.zoneIds.add(zoneId);
    }

    synchronized void retrieval(String method, int results) {
        run.retrievalMethod = method;
        run.retrievalResults = Math.max(0, results);
    }

    synchronized void refused() {
        run.outcome = AiRun.REFUSED;
    }

    /** Echec du fournisseur : TIMEOUT si une cause est un delai depasse, sinon PROVIDER_ERROR. */
    synchronized void failed(Throwable error) {
        run.outcome = timeout(error) ? AiRun.TIMEOUT : AiRun.PROVIDER_ERROR;
    }

    /** Fige la duree et le cout ; prix par million de jetons, null = pas de cout. */
    synchronized AiRun finish(Double pricePerMTokIn, Double pricePerMTokOut) {
        run.latencyMs = (System.nanoTime() - started) / 1_000_000;
        run.estimatedCost = cost(run.inputTokens, run.outputTokens, pricePerMTokIn, pricePerMTokOut);
        return run;
    }

    static Double cost(long inputTokens, long outputTokens, Double pricePerMTokIn, Double pricePerMTokOut) {
        if (pricePerMTokIn == null || pricePerMTokOut == null) return null;
        double c = inputTokens / 1_000_000.0 * pricePerMTokIn + outputTokens / 1_000_000.0 * pricePerMTokOut;
        return Math.round(c * 1_000_000.0) / 1_000_000.0;
    }

    static boolean timeout(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (t instanceof TimeoutException || t instanceof HttpTimeoutException || t instanceof InterruptedIOException
                    || t.getClass().getSimpleName().contains("Timeout")) return true;
            if (t.getCause() == t) break;
        }
        return false;
    }

    /**
     * Empreinte HMAC-SHA256 de l'identifiant : la cle derive du jeton inter-services (secret deja present cote
     * API, jamais stocke), pour qu'une simple table d'identifiants ne suffise pas a retrouver l'utilisateur.
     */
    static String userHash(String userId) {
        try {
            String secret = System.getenv("INTER_SERVICE_TOKEN");
            byte[] key = ("smart-museum/ai-runs/" + (secret == null ? "" : secret)).getBytes(StandardCharsets.UTF_8);
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            byte[] digest = mac.doFinal((userId == null ? "" : userId).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest).substring(0, 32);
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 indisponible", e);
        }
    }
}
