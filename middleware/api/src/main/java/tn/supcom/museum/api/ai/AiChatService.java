/*
 * Module  : AiChatService
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-04
 * Version : 1.0
 */
package tn.supcom.museum.api.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.mcp.McpToolProvider;
import dev.langchain4j.mcp.client.DefaultMcpClient;
import dev.langchain4j.mcp.client.McpClient;
import dev.langchain4j.mcp.client.transport.http.StreamableHttpMcpTransport;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.ollama.OllamaChatModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.Result;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.tool.ToolExecution;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import tn.supcom.museum.api.error.ApiException;
import tn.supcom.museum.api.mcp.McpServer;
import tn.supcom.museum.api.mcp.McpService;
import tn.supcom.museum.iam.model.AuthenticatedUser;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Assistant de conservation preventive. Toutes les donnees passent par le serveur MCP :
 * <ul>
 *   <li>ollama / openai : LangChain4j {@link AiServices} avec un modele distant (Llama via Ollama ou une
 *       API compatible OpenAI) et les outils du client MCP LangChain4j (Streamable HTTP) pointant vers
 *       MCP_SERVER_URL, avec le JWT de l'utilisateur : le serveur MCP revalide le jeton et filtre chaque
 *       outil par role et zones ;</li>
 *   <li>mock : aucun modele ; appelle reellement listMyZones, getLatestMeasurements et
 *       searchApprovedGuidance par le protocole MCP (JSON-RPC, en memoire) et formate une reponse fixe.</li>
 * </ul>
 */
@ApplicationScoped
public class AiChatService {
    private static final Logger LOG = Logger.getLogger(AiChatService.class.getName());
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern CONVERSATION_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final Pattern ZONE_MENTION = Pattern.compile("\\b([a-z][a-z0-9]*-[0-9]{1,4})\\b");
    static final String UNAVAILABLE = "Assistant indisponible : le modèle de langage ne répond pas. Réessayez plus tard.";

    static final String SYSTEM_PROMPT = """
            Tu es l'assistant de conservation préventive de Smart Museum. Réponds en français. \
            Utilise uniquement les outils fournis et les extraits des guides approuvés. \
            Structure ta réponse en « Mesures observées » (valeurs, unités, horodatages, zone) puis \
            « Recommandations » (avec la source du guide). Si une donnée est ancienne ou manquante, dis-le. \
            Si un outil refuse l'accès, explique-le sans insister. Tu ne remplaces pas le conservateur \
            et tu ne déclenches aucune action.""";

    /** Service genere par LangChain4j. */
    interface Assistant {
        @SystemMessage(SYSTEM_PROMPT)
        Result<String> chat(@MemoryId String memoryId, @UserMessage String message);
    }

    @Inject AiConfig config;
    @Inject McpService mcp;
    final ConversationStore conversations = new ConversationStore(10, Duration.ofMinutes(30), 1000, Clock.systemUTC());
    Function<AiConfig, ChatModel> modelFactory = AiChatService::buildModel;
    private volatile ChatModel model;

    public AiChatResponse chat(AuthenticatedUser user, String bearerToken, AiChatRequest request) {
        String message = request == null || request.message == null ? "" : request.message.strip();
        if (message.isEmpty() || message.length() > 1000)
            throw ApiException.badRequest("message doit contenir entre 1 et 1000 caractères");
        String conversationId = request.conversationId == null || request.conversationId.isBlank()
                ? UUID.randomUUID().toString() : request.conversationId.strip();
        if (!CONVERSATION_ID.matcher(conversationId).matches())
            throw ApiException.badRequest("conversationId invalide (lettres, chiffres, - et _, 64 caractères au plus)");

        if (config.problem().isPresent()) throw unavailable("configuration: " + config.problem().get());
        AiConfig.Mode mode = config.mode().orElseThrow();
        if (mode == AiConfig.Mode.MOCK) return mock(user, message, conversationId);
        return llm(user, bearerToken, message, conversationId, config.modeName());
    }

    // ---- language model through MCP -------------------------------------------------------------

    private AiChatResponse llm(AuthenticatedUser user, String bearerToken, String message, String conversationId, String mode) {
        ChatModel chatModel;
        try {
            chatModel = model();
        } catch (RuntimeException e) {
            throw unavailable("model: " + e.getClass().getSimpleName());
        }
        StreamableHttpMcpTransport transport = StreamableHttpMcpTransport.builder()
                .url(config.mcpServerUrl())
                .customHeaders(Map.of("Authorization", "Bearer " + bearerToken))
                .timeout(Duration.ofSeconds(20))
                .logRequests(false).logResponses(false)
                .build();
        try (McpClient client = new DefaultMcpClient.Builder().key("smart-museum").transport(transport)
                .clientName("smart-museum-assistant").clientVersion(McpServer.VERSION)
                .toolExecutionTimeout(Duration.ofSeconds(20)).build()) {
            Assistant assistant = AiServices.builder(Assistant.class)
                    .chatModel(chatModel)
                    .toolProvider(McpToolProvider.builder().mcpClients(client).failIfOneServerFails(true).build())
                    .chatMemoryProvider(id -> conversations.memory(String.valueOf(id)))
                    .build();
            Result<String> result = assistant.chat(user.userId() + ":" + conversationId, message);
            Set<String> tools = new LinkedHashSet<>();
            Set<String> sources = new LinkedHashSet<>();
            for (ToolExecution execution : result.toolExecutions()) {
                tools.add(execution.request().name());
                if ("searchApprovedGuidance".equals(execution.request().name()) && !execution.hasFailed())
                    sources.addAll(guideTitles(execution.result()));
            }
            String answer = result.content() == null || result.content().isBlank()
                    ? "Je n'ai pas pu formuler de réponse ; reformulez votre question." : result.content();
            return new AiChatResponse(answer, List.copyOf(tools), List.copyOf(sources), mode, conversationId);
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw unavailable(e.getClass().getSimpleName());
        }
    }

    private ChatModel model() {
        ChatModel m = model;
        if (m == null) {
            synchronized (this) {
                if (model == null) model = modelFactory.apply(config);
                m = model;
            }
        }
        return m;
    }

    static ChatModel buildModel(AiConfig config) {
        return switch (config.mode().orElseThrow()) {
            case OLLAMA -> OllamaChatModel.builder().baseUrl(config.baseUrl()).modelName(config.model())
                    .timeout(AiConfig.TIMEOUT).build();
            case OPENAI -> OpenAiChatModel.builder().baseUrl(config.baseUrl()).apiKey(config.apiKey())
                    .modelName(config.model()).timeout(AiConfig.TIMEOUT).build();
            case MOCK -> throw new IllegalStateException("no model in mock mode");
        };
    }

    // ---- mock mode: real MCP tool calls, fixed formatting ----------------------------------------

    private AiChatResponse mock(AuthenticatedUser user, String message, String conversationId) {
        List<String> used = new ArrayList<>();
        ToolCall zones = callTool(user, "listMyZones", Map.of(), used);
        List<String> allowed = new ArrayList<>();
        for (JsonNode z : zones.structured().path("zones")) allowed.add(z.path("zoneId").asText());

        Matcher mention = ZONE_MENTION.matcher(message.toLowerCase(java.util.Locale.ROOT));
        String target = mention.find() ? mention.group(1) : (allowed.isEmpty() ? null : allowed.getFirst());

        StringBuilder answer = new StringBuilder("Mesures observées\n");
        if (target == null) {
            answer.append("- Aucune zone n'est autorisée pour votre compte.\n");
        } else {
            ToolCall latest = callTool(user, "getLatestMeasurements", Map.of("zoneId", target), used);
            if (latest.error()) {
                answer.append("- Zone ").append(target).append(" : ").append(latest.text())
                        .append(" Je ne peux pas consulter cette zone avec votre compte.\n");
            } else {
                JsonNode rows = latest.structured().path("measurements");
                if (rows.isEmpty()) answer.append("- Zone ").append(target).append(" : aucune mesure disponible.\n");
                boolean stale = false;
                for (JsonNode m : rows) {
                    answer.append("- Zone ").append(target).append(", capteur ").append(m.path("deviceId").asText())
                            .append(" : ").append(label(m.path("property").asText())).append(' ')
                            .append(m.path("value").asText()).append(' ').append(m.path("unit").asText(""))
                            .append(" (").append(m.path("observedAt").asText("date inconnue")).append(", ")
                            .append(m.path("freshness").asText()).append(")\n");
                    stale |= !"récent".equals(m.path("freshness").asText());
                }
                if (stale) answer.append("- Attention : certaines mesures sont anciennes ou sans date ; vérifiez les capteurs.\n");
            }
        }

        answer.append("\nRecommandations\n");
        ToolCall guidance = callTool(user, "searchApprovedGuidance",
                Map.of("query", message.length() > 300 ? message.substring(0, 300) : message, "topK", 2), used);
        Set<String> sources = new LinkedHashSet<>();
        JsonNode results = guidance.structured().path("results");
        if (guidance.error() || results.isEmpty()) {
            answer.append("- Aucun extrait de guide pertinent pour cette question.\n");
        } else {
            for (JsonNode r : results) {
                String excerpt = r.path("excerpt").asText();
                if (excerpt.length() > 280) excerpt = excerpt.substring(0, 277) + "...";
                answer.append("- ").append(excerpt).append(" (Source : ").append(r.path("source").asText()).append(")\n");
                sources.add(r.path("source").asText());
            }
        }
        answer.append("\nMode démonstration : réponse construite sans modèle de langage, à partir des outils MCP. ")
                .append("Aide à la décision, elle ne remplace pas l'avis du conservateur.");
        return new AiChatResponse(answer.toString(), List.copyOf(new LinkedHashSet<>(used)), List.copyOf(sources), "mock", conversationId);
    }

    private record ToolCall(String text, boolean error, JsonNode structured) { }

    /** Appel d'outil par le protocole MCP (JSON-RPC tools/call), en memoire, au nom de l'utilisateur. */
    private ToolCall callTool(AuthenticatedUser user, String name, Map<String, Object> arguments, List<String> used) {
        used.add(name);
        try {
            Map<String, Object> request = new LinkedHashMap<>();
            request.put("jsonrpc", "2.0");
            request.put("id", UUID.randomUUID().toString());
            request.put("method", "tools/call");
            request.put("params", Map.of("name", name, "arguments", arguments));
            McpServer.Reply reply = mcp.handle(JSON.writeValueAsString(request), header -> null, user);
            JsonNode result = JSON.readTree(reply.body()).path("result");
            return new ToolCall(result.path("content").path(0).path("text").asText(),
                    result.path("isError").asBoolean(true), result.path("structuredContent"));
        } catch (Exception e) {
            return new ToolCall("Outil indisponible.", true, JSON.createObjectNode());
        }
    }

    private static String label(String property) {
        return switch (property) {
            case "temperature" -> "température";
            case "humidity" -> "humidité relative";
            case "pressure" -> "pression";
            case "illuminance" -> "éclairement";
            default -> property;
        };
    }

    static List<String> guideTitles(String toolResult) {
        List<String> titles = new ArrayList<>();
        try {
            for (JsonNode r : JSON.readTree(toolResult).path("results")) {
                if (r.hasNonNull("source")) titles.add(r.get("source").asText());
            }
        } catch (Exception e) {
            // Not JSON (error text): no source.
        }
        return titles;
    }

    private static ApiException unavailable(String reason) {
        // Only the class name or the configuration problem: never the key, never the full exception message.
        LOG.warning("AI assistant unavailable: " + reason);
        return new ApiException(503, "AI_UNAVAILABLE", UNAVAILABLE);
    }
}
