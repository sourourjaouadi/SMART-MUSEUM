/*
 * Module  : McpToolRegistry
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-04
 * Version : 1.0
 */
package tn.supcom.museum.api.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Registre des outils MCP du musee : tous en LECTURE SEULE. Valide les arguments contre le schema
 * JSON de chaque outil (sous-ensemble utilise : object, string, integer, required, maxLength,
 * minimum, maximum, format date-time, additionalProperties false) avant d'appeler {@link MuseumTools}.
 *
 * <p>TODO getActiveAlerts : a enregistrer quand un module d'alertes existera dans
 * InternalServiceClient (aucun endpoint d'alertes dans CORE aujourd'hui).
 */
public class McpToolRegistry {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final Map<String, McpTool> tools = new LinkedHashMap<>();

    public McpToolRegistry() {
        register("listMyZones",
                "Liste les zones (salles) que l'utilisateur a le droit de consulter, avec leur nom. ADMIN : toutes les zones.",
                schema(), (t, a) -> t.listMyZones());
        register("getLatestMeasurements",
                "Dernières mesures (température, humidité relative, pression...) d'une zone autorisée, avec unité, horodatage et fraîcheur.",
                schema(string("zoneId", "Identifiant de la zone, par exemple salle-01", 64)).set("required", array("zoneId")),
                (t, a) -> t.getLatestMeasurements(a.get("zoneId").asText()));
        ObjectNode property = string("property", "Propriété mesurée : temperature, humidity, pressure ou illuminance", 32);
        ArrayNode supportedProperties = JSON.createArrayNode();
        MuseumTools.SUPPORTED_PROPERTIES.forEach(supportedProperties::add);
        property.set("enum", supportedProperties);
        register("getHistoricalMeasurements",
                "Résumé de l'historique d'un capteur pour une propriété : nombre de points, min, max, moyenne et dernière valeur.",
                schema(string("deviceId", "Identifiant de l'appareil", 64),
                        property,
                        dateTime("from", "Début de période, ISO 8601 UTC (facultatif)"),
                        dateTime("to", "Fin de période, ISO 8601 UTC (facultatif)"),
                        integer("limit", "Nombre maximal de points lus (1 à 500, 200 par défaut)", 1, MuseumTools.MAX_HISTORY))
                        .set("required", array("deviceId", "property")),
                (t, a) -> t.getHistoricalMeasurements(a.get("deviceId").asText(), a.get("property").asText(),
                        text(a, "from"), text(a, "to"), a.has("limit") ? a.get("limit").asInt() : 200));
        register("getDeviceStatus",
                "État des appareils des zones autorisées : statut, dernier contact et fraîcheur (récent, ancien, indisponible).",
                schema(string("zoneId", "Limiter à une zone autorisée (facultatif)", 64)),
                (t, a) -> t.getDeviceStatus(text(a, "zoneId")));
        register("searchApprovedGuidance",
                "Recherche dans les guides de conservation préventive approuvés par l'équipe ; renvoie des extraits et le titre de la source.",
                schema(string("query", "Question ou mots-clés, par exemple humidité relative", 300),
                        integer("topK", "Nombre d'extraits (1 à 5, 3 par défaut)", 1, 5))
                        .set("required", array("query")),
                (t, a) -> t.searchApprovedGuidance(a.get("query").asText(), a.has("topK") ? a.get("topK").asInt() : 3));
    }

    public Collection<McpTool> all() {
        return tools.values();
    }

    public McpTool get(String name) {
        return tools.get(name);
    }

    /** @return la liste des erreurs de validation (vide si les arguments sont valides). */
    public List<String> validate(McpTool tool, JsonNode arguments) {
        List<String> errors = new ArrayList<>();
        if (arguments == null || !arguments.isObject()) {
            errors.add("arguments doit être un objet JSON");
            return errors;
        }
        JsonNode properties = tool.inputSchema().get("properties");
        for (JsonNode required : tool.inputSchema().path("required")) {
            JsonNode v = arguments.get(required.asText());
            if (v == null || v.isNull() || (v.isTextual() && v.asText().isBlank()))
                errors.add(required.asText() + " est obligatoire");
        }
        for (Map.Entry<String, JsonNode> field : arguments.properties()) {
            JsonNode spec = properties.get(field.getKey());
            JsonNode value = field.getValue();
            if (spec == null) {
                errors.add("argument inconnu : " + field.getKey());
                continue;
            }
            if (value.isNull()) continue;
            switch (spec.path("type").asText()) {
                case "string" -> {
                    if (!value.isTextual()) errors.add(field.getKey() + " doit être une chaîne");
                    else if (spec.has("maxLength") && value.asText().length() > spec.get("maxLength").asInt())
                        errors.add(field.getKey() + " dépasse " + spec.get("maxLength").asInt() + " caractères");
                    else if (spec.has("enum") && !contains(spec.get("enum"), value))
                        errors.add(field.getKey() + " n'est pas une valeur autorisée");
                }
                case "integer" -> {
                    if (!value.canConvertToInt() || !value.isIntegralNumber()) errors.add(field.getKey() + " doit être un entier");
                    else if ((spec.has("minimum") && value.asInt() < spec.get("minimum").asInt())
                            || (spec.has("maximum") && value.asInt() > spec.get("maximum").asInt()))
                        errors.add(field.getKey() + " doit être entre " + spec.path("minimum").asInt() + " et " + spec.path("maximum").asInt());
                }
                default -> { }
            }
        }
        return errors;
    }

    private static boolean contains(JsonNode values, JsonNode value) {
        for (JsonNode candidate : values) if (candidate.equals(value)) return true;
        return false;
    }

    // ---- schema helpers ----------------------------------------------------------------------------

    private void register(String name, String description, ObjectNode schema, McpTool.Handler handler) {
        tools.put(name, new McpTool(name, description, schema, handler));
    }

    private static ObjectNode schema(ObjectNode... properties) {
        ObjectNode schema = JSON.createObjectNode();
        schema.put("type", "object");
        ObjectNode props = schema.putObject("properties");
        for (ObjectNode p : properties) props.set(p.get("$name").asText(), p.without("$name"));
        schema.put("additionalProperties", false);
        return schema;
    }

    private static ObjectNode string(String name, String description, int maxLength) {
        return JSON.createObjectNode().put("$name", name).put("type", "string").put("description", description)
                .put("minLength", 1).put("maxLength", maxLength);
    }

    private static ObjectNode dateTime(String name, String description) {
        return string(name, description, 40).put("format", "date-time");
    }

    private static ObjectNode integer(String name, String description, int min, int max) {
        return JSON.createObjectNode().put("$name", name).put("type", "integer").put("description", description)
                .put("minimum", min).put("maximum", max);
    }

    private static ArrayNode array(String... values) {
        ArrayNode array = JSON.createArrayNode();
        for (String v : values) array.add(v);
        return array;
    }

    private static String text(JsonNode args, String name) {
        JsonNode v = args.get(name);
        return v == null || v.isNull() || v.asText().isBlank() ? null : v.asText();
    }
}
