/*
 * Module  : AiConfig
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-04
 * Version : 1.0
 */
package tn.supcom.museum.api.ai;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.Initialized;
import jakarta.enterprise.event.Observes;

import java.net.URI;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.logging.Logger;

/**
 * Configuration de l'assistant IA, lue dans les variables d'environnement (prod.env / dev.env) :
 * AI_MODE (mock par defaut, ollama, openai, gemini), AI_BASE_URL, AI_MODEL, AI_API_KEY (secret, jamais
 * journalise), AI_EMBEDDING_MODEL, MCP_SERVER_URL. Le modele tourne a distance : le serveur de
 * production ne peut pas executer Llama.
 */
@ApplicationScoped
public class AiConfig {
    private static final Logger LOG = Logger.getLogger(AiConfig.class.getName());
    public static final Duration TIMEOUT = Duration.ofSeconds(30);

    /** Official Google AI Gemini endpoint used when AI_BASE_URL is not set. */
    public static final String GEMINI_DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com/v1beta";
    /** Initial model for AI_MODE=gemini when AI_MODEL is not set. */
    public static final String GEMINI_DEFAULT_MODEL = "gemini-2.5-flash";
    /** Low temperature keeps conservation answers factual and repeatable. */
    public static final double TEMPERATURE = 0.2;
    /** Bounded answer length for the assistant endpoint. */
    public static final int MAX_OUTPUT_TOKENS = 1024;

    public enum Mode { MOCK, OLLAMA, OPENAI, GEMINI }

    Function<String, String> env = System::getenv;

    public static AiConfig of(Map<String, String> values) {
        AiConfig config = new AiConfig();
        config.env = values::get;
        return config;
    }

    void onStart(@Observes @Initialized(ApplicationScoped.class) Object initialized) {
        LOG.info("AI assistant: " + describe());
        problem().ifPresent(p -> LOG.warning("AI assistant misconfigured: " + p + " (requests will get 503 AI_UNAVAILABLE)"));
    }

    /** Mode demande ; une valeur inconnue donne empty (configuration invalide). */
    public Optional<Mode> mode() {
        String v = value("AI_MODE");
        if (v == null) return Optional.of(Mode.MOCK);
        try {
            return Optional.of(Mode.valueOf(v.toUpperCase(Locale.ROOT)));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    public String modeName() {
        return mode().map(m -> m.name().toLowerCase(Locale.ROOT)).orElse("invalid");
    }

    /** Provider observable name, never a secret. */
    public String providerName() {
        return mode().map(m -> switch (m) {
            case MOCK -> "mock";
            case OLLAMA -> "ollama";
            case OPENAI -> "openai";
            case GEMINI -> "google-gemini";
        }).orElse("invalid");
    }

    public String baseUrl() { return value("AI_BASE_URL"); }

    /** Provider endpoint: Gemini falls back to Google's official endpoint, other modes require AI_BASE_URL. */
    public String effectiveBaseUrl() {
        if (mode().orElse(null) == Mode.GEMINI && baseUrl() == null) return GEMINI_DEFAULT_BASE_URL;
        return baseUrl();
    }

    public String model() {
        String configured = value("AI_MODEL");
        if (configured != null) return configured;
        return mode().orElse(null) == Mode.GEMINI ? GEMINI_DEFAULT_MODEL : null;
    }

    /** Secret : ne jamais le journaliser ni le renvoyer. */
    public String apiKey() { return value("AI_API_KEY"); }
    public String embeddingModel() { return value("AI_EMBEDDING_MODEL"); }
    public String mcpServerUrl() { return value("MCP_SERVER_URL"); }

    /** Version du prompt de l'assistant (AI_PROMPT_VERSION, par exemple 2 ou v2) ; null = la plus recente. */
    public String promptVersion() { return value("AI_PROMPT_VERSION"); }

    /** Prix facultatif par million de jetons d'entree (AI_PRICE_INPUT_PER_MTOK) ; empty = aucun cout affiche. */
    public Optional<Double> priceInputPerMTok() { return price("AI_PRICE_INPUT_PER_MTOK"); }

    /** Prix facultatif par million de jetons de sortie (AI_PRICE_OUTPUT_PER_MTOK). */
    public Optional<Double> priceOutputPerMTok() { return price("AI_PRICE_OUTPUT_PER_MTOK"); }

    /** Duree de conservation des executions et des retours dans MongoDB (AI_RUNS_TTL_DAYS, 1 a 365, 30 par defaut). */
    public int runsTtlDays() {
        String v = value("AI_RUNS_TTL_DAYS");
        if (v == null) return 30;
        try {
            int days = Integer.parseInt(v);
            return days >= 1 && days <= 365 ? days : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private Optional<Double> price(String name) {
        String v = value(name);
        if (v == null) return Optional.empty();
        try {
            double d = Double.parseDouble(v);
            return Double.isFinite(d) && d >= 0 && d <= 10_000 ? Optional.of(d) : Optional.of(-1.0);
        } catch (NumberFormatException e) {
            return Optional.of(-1.0);
        }
    }

    /** Problemes de configuration LLMOps, communs a tous les modes (mock compris). */
    private Optional<String> opsProblem() {
        try {
            PromptRegistry.instance().select(PromptRegistry.ASSISTANT, promptVersion());
        } catch (IllegalArgumentException e) {
            return Optional.of("AI_PROMPT_VERSION must name an existing assistant prompt version");
        }
        if (priceInputPerMTok().orElse(0.0) < 0 || priceOutputPerMTok().orElse(0.0) < 0)
            return Optional.of("AI_PRICE_INPUT_PER_MTOK and AI_PRICE_OUTPUT_PER_MTOK must be numbers between 0 and 10000");
        if (runsTtlDays() < 0) return Optional.of("AI_RUNS_TTL_DAYS must be an integer between 1 and 365");
        return Optional.empty();
    }

    /** Raison pour laquelle le mode demande ne peut pas fonctionner, ou empty. */
    public Optional<String> problem() {
        Optional<String> ops = opsProblem();
        if (ops.isPresent()) return ops;
        Optional<Mode> mode = mode();
        if (mode.isEmpty()) return Optional.of("AI_MODE must be mock, ollama, openai or gemini");
        if (mode.get() == Mode.MOCK) return Optional.empty();

        switch (mode.get()) {
            case OLLAMA -> {
                if (providerUrl() == null)
                    return Optional.of("AI_BASE_URL must be a valid HTTP(S) URL without credentials, query or fragment");
                if (value("AI_MODEL") == null) return Optional.of("AI_MODEL is required");
            }
            case OPENAI -> {
                if (providerUrl() == null)
                    return Optional.of("AI_BASE_URL must be a valid HTTP(S) URL without credentials, query or fragment");
                if (value("AI_MODEL") == null) return Optional.of("AI_MODEL is required");
                if (apiKey() == null) return Optional.of("AI_API_KEY is required in openai mode");
            }
            case GEMINI -> {
                Optional<String> modelProblem = geminiModelProblem();
                if (modelProblem.isPresent()) return modelProblem;
                if (baseUrl() != null && providerUrl() == null)
                    return Optional.of("AI_BASE_URL must be a valid HTTP(S) URL without credentials, query or fragment");
                if (apiKey() == null) return Optional.of("AI_API_KEY is required in gemini mode");
            }
            case MOCK -> { }
        }

        String profile = value("SMART_MUSEUM_ENV");
        if (profile == null) return Optional.of("SMART_MUSEUM_ENV must be dev or prod for remote AI mode");
        profile = profile.toLowerCase(Locale.ROOT);
        if (!profile.equals("dev") && !profile.equals("prod"))
            return Optional.of("SMART_MUSEUM_ENV must be dev or prod for remote AI mode");
        URI mcpUrl = mcpUrl();
        if (mcpUrl == null) return Optional.of("MCP_SERVER_URL must be a valid HTTP(S) URL without credentials, query or fragment");
        if (profile.equals("prod") && !"https".equalsIgnoreCase(mcpUrl.getScheme()))
            return Optional.of("MCP_SERVER_URL must use HTTPS in prod");
        return Optional.empty();
    }

    /** Gemini accepts a model identifier, not an arbitrary string; the documented default is used when unset. */
    private Optional<String> geminiModelProblem() {
        String configured = value("AI_MODEL");
        if (configured == null) return Optional.empty();
        if (!configured.matches("[A-Za-z0-9._:/-]{1,200}"))
            return Optional.of("AI_MODEL must be a 1-200 character Gemini model identifier");
        return Optional.empty();
    }

    /** Description sans secret, pour les journaux. */
    public String describe() {
        return "mode=" + modeName() + ", provider=" + providerName() + ", model=" + nullToDash(model())
                + ", baseUrl=" + urlOrigin(effectiveBaseUrl())
                + ", embeddingModel=" + nullToDash(embeddingModel()) + ", mcpServerUrl=" + urlOrigin(mcpServerUrl())
                + ", temperature=" + TEMPERATURE + ", maxOutputTokens=" + MAX_OUTPUT_TOKENS
                + ", prompt=" + promptReference()
                + ", apiKey=" + (apiKey() == null ? "unset" : "set");
    }

    private String promptReference() {
        try {
            PromptRegistry.Prompt p = PromptRegistry.instance().select(PromptRegistry.ASSISTANT, promptVersion());
            return p.reference() + "/" + p.sha256().substring(0, 12);
        } catch (IllegalArgumentException e) {
            return "invalid";
        }
    }

    @Override
    public String toString() {
        return "AiConfig[" + describe() + "]";
    }

    private String value(String name) {
        String v = env.apply(name);
        return v == null || v.isBlank() ? null : v.trim();
    }

    private URI providerUrl() {
        return httpUrl(baseUrl());
    }

    private URI mcpUrl() {
        return httpUrl(mcpServerUrl());
    }

    private static URI httpUrl(String value) {
        if (value == null) return null;
        try {
            URI uri = URI.create(value);
            int port = uri.getPort();
            if (uri.getHost() == null || uri.getRawAuthority() == null || uri.getRawAuthority().endsWith(":")
                    || !("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                    || uri.getRawUserInfo() != null
                    || uri.getRawQuery() != null
                    || uri.getRawFragment() != null
                    || (port != -1 && (port < 1 || port > 65535))) return null;
            return uri;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String urlOrigin(String value) {
        if (value == null) return "-";
        try {
            URI uri = URI.create(value);
            if (uri.getScheme() == null || uri.getHost() == null) return "invalid";
            return uri.getScheme() + "://" + uri.getHost() + (uri.getPort() == -1 ? "" : ":" + uri.getPort());
        } catch (IllegalArgumentException e) {
            return "invalid";
        }
    }

    private static String nullToDash(String v) {
        return v == null ? "-" : v;
    }
}
