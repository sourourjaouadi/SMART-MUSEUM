/*
 * Module  : McpServer
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-04
 * Version : 1.0
 */
package tn.supcom.museum.api.mcp;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * Serveur MCP minimal (outils seulement) : JSON-RPC 2.0 sur le transport "Streamable HTTP", reponses
 * {@code application/json} simples, sans flux SSE. Independant de JAX-RS pour etre teste directement.
 *
 * <p>Deux generations de la specification sont servies :
 * <ul>
 *   <li>2026-07-28 (revision stable courante) : sans etat. Chaque requete porte
 *       {@code _meta["io.modelcontextprotocol/protocolVersion"]} et les en-tetes
 *       {@code MCP-Protocol-Version}, {@code Mcp-Method} (et {@code Mcp-Name} pour tools/call), qui
 *       doivent concorder ; {@code server/discover} annonce les versions et capacites.</li>
 *   <li>2025-11-25 / 2025-06-18 / 2025-03-26 : poignee de main {@code initialize}, puis
 *       {@code notifications/initialized} ; un {@code Mcp-Session-Id} est renvoye (informatif : le
 *       serveur ne garde aucun etat, chaque requete est authentifiee par le JWT).</li>
 * </ul>
 */
public class McpServer {
    public static final String NAME = "smart-museum-mcp";
    public static final String VERSION = "1.0.0";
    public static final String LATEST = "2026-07-28";
    public static final List<String> SUPPORTED = List.of(LATEST, "2025-11-25", "2025-06-18", "2025-03-26");
    static final String META_VERSION = "io.modelcontextprotocol/protocolVersion";
    static final int MAX_RESULT_CHARS = 16_000;

    static final int PARSE_ERROR = -32700, INVALID_REQUEST = -32600, METHOD_NOT_FOUND = -32601,
            INVALID_PARAMS = -32602, HEADER_MISMATCH = -32020, UNSUPPORTED_VERSION = -32022;

    private static final Logger AUDIT = Logger.getLogger("tn.supcom.museum.api.mcp.audit");
    private static final Logger LOG = Logger.getLogger(McpServer.class.getName());
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String INSTRUCTIONS = "Outils du musée Smart Museum : zones, mesures, état des capteurs, "
            + "alertes, seuils, propositions d'action et guides de conservation approuvés, en lecture seule. "
            + "Seul requestClimateAction écrit : il crée une proposition en attente de validation humaine, bornée par "
            + "le moteur de politique ; aucun outil n'approuve ni n'exécute une action. "
            + "Le périmètre est celui de l'utilisateur authentifié.";

    private final McpToolRegistry registry;

    public McpServer(McpToolRegistry registry) {
        this.registry = registry;
    }

    public McpToolRegistry registry() {
        return registry;
    }

    /** Reponse HTTP : statut, corps JSON (null pour 202) et en-tetes supplementaires. */
    public record Reply(int status, String body, Map<String, String> headers) {
        static Reply json(int status, JsonNode body) {
            return new Reply(status, body.toString(), Map.of());
        }
    }

    /**
     * @param body   corps de la requete POST
     * @param header lecture d'un en-tete HTTP (insensible a la casse cote appelant), null si absent
     * @param tools  outils lies a l'utilisateur authentifie
     */
    public Reply handle(String body, Function<String, String> header, MuseumTools tools) {
        JsonNode request;
        try {
            request = JSON.readTree(body == null ? "" : body);
        } catch (JsonProcessingException e) {
            return Reply.json(400, error(null, PARSE_ERROR, "Parse error: invalid JSON", null));
        }
        if (request == null || request.isMissingNode()) return Reply.json(400, error(null, PARSE_ERROR, "Parse error: empty body", null));
        if (request.isArray()) return Reply.json(400, error(null, INVALID_REQUEST, "Batch requests are not supported", null));
        JsonNode id = request.get("id");
        if (!request.isObject() || !"2.0".equals(request.path("jsonrpc").asText()) || !request.path("method").isTextual())
            return Reply.json(400, error(id, INVALID_REQUEST, "Invalid Request: jsonrpc 2.0 and method are required", null));
        String method = request.get("method").asText();
        JsonNode params = request.path("params");
        boolean notification = id == null;

        // ---- protocol version and transport headers -------------------------------------------
        JsonNode metaVersion = params.path("_meta").path(META_VERSION);
        String headerVersion = header.apply("MCP-Protocol-Version");
        boolean modern = metaVersion.isTextual();
        if (modern) {
            String requested = metaVersion.asText();
            if (!SUPPORTED.contains(requested)) return unsupported(id, requested);
            if (!requested.equals(headerVersion))
                return Reply.json(400, error(id, HEADER_MISMATCH, "Header mismatch: MCP-Protocol-Version must equal _meta protocolVersion", null));
            if (!method.equals(decode(header.apply("Mcp-Method"))))
                return Reply.json(400, error(id, HEADER_MISMATCH, "Header mismatch: Mcp-Method must equal the JSON-RPC method", null));
            if ("tools/call".equals(method) && !params.path("name").asText().equals(decode(header.apply("Mcp-Name"))))
                return Reply.json(400, error(id, HEADER_MISMATCH, "Header mismatch: Mcp-Name must equal params.name", null));
        } else if (headerVersion != null && !SUPPORTED.contains(headerVersion)) {
            return unsupported(id, headerVersion);
        }

        if (notification) return new Reply(202, null, Map.of());

        return switch (method) {
            case "initialize" -> initialize(id, params);
            case "server/discover" -> Reply.json(200, result(id, discover()));
            case "ping" -> Reply.json(200, result(id, complete(JSON.createObjectNode())));
            case "tools/list" -> Reply.json(200, result(id, toolsList()));
            case "tools/call" -> callTool(id, params, tools, modern);
            default -> Reply.json(modern ? 404 : 200, error(id, METHOD_NOT_FOUND, "Method not found: " + method, null));
        };
    }

    // ---- methods -------------------------------------------------------------------------------

    private Reply initialize(JsonNode id, JsonNode params) {
        String requested = params.path("protocolVersion").asText("");
        String negotiated = SUPPORTED.contains(requested) && !LATEST.equals(requested) ? requested : "2025-11-25";
        ObjectNode result = JSON.createObjectNode();
        result.put("protocolVersion", negotiated);
        result.putObject("capabilities").putObject("tools").put("listChanged", false);
        result.putObject("serverInfo").put("name", NAME).put("version", VERSION);
        result.put("instructions", INSTRUCTIONS);
        return new Reply(200, result(id, result).toString(), Map.of("Mcp-Session-Id", UUID.randomUUID().toString()));
    }

    private ObjectNode discover() {
        ObjectNode result = JSON.createObjectNode();
        ArrayNode versions = result.putArray("supportedVersions");
        SUPPORTED.forEach(versions::add);
        result.putObject("capabilities").putObject("tools");
        result.putObject("_meta").putObject("io.modelcontextprotocol/serverInfo").put("name", NAME).put("version", VERSION);
        result.put("instructions", INSTRUCTIONS);
        return complete(result);
    }

    private ObjectNode toolsList() {
        ObjectNode result = JSON.createObjectNode();
        ArrayNode list = result.putArray("tools");
        for (McpTool tool : registry.all()) {
            ObjectNode t = list.addObject();
            t.put("name", tool.name());
            t.put("description", tool.description());
            t.set("inputSchema", tool.inputSchema());
            ObjectNode annotations = t.putObject("annotations");
            annotations.put("readOnlyHint", tool.readOnly()).put("destructiveHint", false);
            // Une demande repetee met a jour la meme proposition PENDING au lieu d'en creer une autre.
            if (!tool.readOnly()) annotations.put("idempotentHint", true);
            annotations.put("openWorldHint", false);
        }
        // The list depends on nothing user-specific, but results of the tools do: never share caches.
        result.put("ttlMs", 300_000);
        result.put("cacheScope", "private");
        return complete(result);
    }

    private Reply callTool(JsonNode id, JsonNode params, MuseumTools tools, boolean modern) {
        JsonNode nameNode = params.path("name");
        if (!nameNode.isTextual()) return Reply.json(200, error(id, INVALID_PARAMS, "Invalid params: name is required", null));
        McpTool tool = registry.get(nameNode.asText());
        if (tool == null) return Reply.json(200, error(id, INVALID_PARAMS, "Unknown tool: " + nameNode.asText(), null));
        JsonNode arguments = params.has("arguments") && !params.get("arguments").isNull() ? params.get("arguments") : JSON.createObjectNode();
        List<String> problems = registry.validate(tool, arguments);
        if (!problems.isEmpty()) {
            audit(tools, tool.name(), arguments, "INVALID");
            ObjectNode data = JSON.createObjectNode();
            problems.forEach(data.putArray("errors")::add);
            return Reply.json(200, error(id, INVALID_PARAMS, "Invalid params for " + tool.name() + ": " + String.join("; ", problems), data));
        }
        ObjectNode result = JSON.createObjectNode();
        try {
            Object value = tool.handler().call(tools, arguments);
            String text = JSON.writeValueAsString(value);
            if (text.length() > MAX_RESULT_CHARS) {
                text = JSON.writeValueAsString(Map.of("truncated", true,
                        "note", "Résultat trop volumineux : précisez la zone, l'appareil ou la période."));
            } else {
                result.set("structuredContent", JSON.readTree(text));
            }
            result.putArray("content").addObject().put("type", "text").put("text", text);
            result.put("isError", false);
            audit(tools, tool.name(), arguments, "OK");
        } catch (McpToolException e) {
            result.putArray("content").addObject().put("type", "text").put("text", e.getMessage());
            result.put("isError", true);
            audit(tools, tool.name(), arguments, e.outcome());
        } catch (JsonProcessingException | RuntimeException e) {
            LOG.log(Level.WARNING, "MCP tool " + tool.name() + " failed: " + e.getClass().getSimpleName());
            result.putArray("content").addObject().put("type", "text").put("text", "Erreur interne de l'outil ; réessayez plus tard.");
            result.put("isError", true);
            audit(tools, tool.name(), arguments, "ERROR");
        }
        return Reply.json(200, result(id, complete(result)));
    }

    // ---- JSON-RPC helpers ----------------------------------------------------------------------

    private static ObjectNode complete(ObjectNode result) {
        result.put("resultType", "complete");
        return result;
    }

    private static ObjectNode result(JsonNode id, JsonNode result) {
        ObjectNode response = JSON.createObjectNode();
        response.put("jsonrpc", "2.0");
        response.set("id", id);
        response.set("result", result);
        return response;
    }

    static ObjectNode error(JsonNode id, int code, String message, JsonNode data) {
        ObjectNode response = JSON.createObjectNode();
        response.put("jsonrpc", "2.0");
        if (id != null) response.set("id", id); else response.putNull("id");
        ObjectNode error = response.putObject("error");
        error.put("code", code);
        error.put("message", message);
        if (data != null) error.set("data", data);
        return response;
    }

    private static Reply unsupported(JsonNode id, String requested) {
        ObjectNode data = JSON.createObjectNode();
        SUPPORTED.forEach(data.putArray("supported")::add);
        data.put("requested", requested);
        return Reply.json(400, error(id, UNSUPPORTED_VERSION, "Unsupported protocol version", data));
    }

    /** En-tetes non ASCII encodes {@code =?base64?...?=} (specification 2026-07-28). */
    static String decode(String value) {
        if (value == null) return null;
        String v = value.trim();
        if (v.startsWith("=?base64?") && v.endsWith("?=")) {
            try {
                return new String(Base64.getDecoder().decode(v.substring(9, v.length() - 2)), StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
        return v;
    }

    // ---- audit trail ---------------------------------------------------------------------------

    /** Une ligne par appel d'outil : utilisateur, outil, arguments (sans secret, tronques), resultat. */
    private static void audit(MuseumTools tools, String tool, JsonNode arguments, String outcome) {
        var user = tools.user();
        AUDIT.info(() -> "MCP tool call user=" + clean(user == null ? "?" : user.userId(), 64)
                + " role=" + clean(user == null ? "?" : user.role(), 16) + " tool=" + tool
                + " args=" + summarize(arguments) + " outcome=" + outcome);
    }

    static String summarize(JsonNode arguments) {
        if (arguments == null || !arguments.isObject()) return "{}";
        StringBuilder sb = new StringBuilder("{");
        for (Map.Entry<String, JsonNode> field : arguments.properties()) {
            if (sb.length() > 1) sb.append(", ");
            String name = clean(field.getKey(), 32);
            String value = secretName(name) ? "***"
                    : cleanValue(field.getValue().asText(field.getValue().toString()));
            sb.append(name).append('=').append(value);
            if (sb.length() > 300) {
                sb.append("...");
                break;
            }
        }
        return sb.append('}').toString();
    }

    /** Noms d'arguments qui ne doivent jamais apparaitre en clair dans la piste d'audit. */
    private static boolean secretName(String name) {
        String normalized = name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
        return normalized.endsWith("key") || normalized.contains("apikey")
                || normalized.contains("authorization") || normalized.contains("token")
                || normalized.contains("secret") || normalized.contains("password")
                || normalized.contains("credential") || normalized.contains("jwt")
                || normalized.contains("cookie") || normalized.equals("query")
                // Texte libre redige par l'utilisateur ou le modele : jamais dans la piste d'audit.
                || normalized.equals("reason");
    }

    /** Valeurs ressemblant a un secret (jeton Bearer, cle Google, JWT) : masquees meme sous un nom anodin. */
    private static String cleanValue(String value) {
        String raw = value == null ? "" : value;
        if (BEARER.matcher(raw).find() || GOOGLE_KEY.matcher(raw).find() || JWT.matcher(raw).find()) return "***";
        return clean(raw, 80);
    }

    private static final Pattern BEARER = Pattern.compile("(?i)bearer\\s+[a-z0-9._~+/=-]{8,}");
    private static final Pattern GOOGLE_KEY = Pattern.compile("AIza[0-9A-Za-z_-]{16,}");
    private static final Pattern JWT = Pattern.compile("eyJ[A-Za-z0-9_-]{5,}\\.[A-Za-z0-9_-]{5,}\\.[A-Za-z0-9_-]*");

    private static String clean(String value, int max) {
        String v = value == null ? "" : value.replaceAll("[\\p{Cntrl}]", " ");
        return v.length() > max ? v.substring(0, max) + "..." : v;
    }
}
