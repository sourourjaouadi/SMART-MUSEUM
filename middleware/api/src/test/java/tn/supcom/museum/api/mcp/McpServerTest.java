/*
 * Module  : McpServerTest
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-04
 * Version : 1.0
 */
package tn.supcom.museum.api.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tn.supcom.museum.iam.model.AuthenticatedUser;
import tn.supcom.museum.core.model.Device;
import tn.supcom.museum.core.model.Measurement;
import tn.supcom.museum.api.service.InternalServiceClient;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class McpServerTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final McpService mcp = McpFixtures.mcpService();
    private final List<String> audit = new ArrayList<>();
    private final Handler capture = new Handler() {
        @Override public void publish(LogRecord r) { audit.add(r.getMessage()); }
        @Override public void flush() { }
        @Override public void close() { }
    };
    private final Logger auditLogger = Logger.getLogger("tn.supcom.museum.api.mcp.audit");

    @BeforeEach void captureAudit() { auditLogger.addHandler(capture); }
    @AfterEach void releaseAudit() { auditLogger.removeHandler(capture); }

    private McpServer.Reply call(AuthenticatedUser user, String body, Map<String, String> headers) {
        Map<String, String> lower = new HashMap<>();
        headers.forEach((k, v) -> lower.put(k.toLowerCase(), v));
        return mcp.handle(body, name -> lower.get(name.toLowerCase()), user);
    }

    private McpServer.Reply call(AuthenticatedUser user, String body) {
        return call(user, body, Map.of());
    }

    private static JsonNode json(McpServer.Reply reply) throws Exception {
        return JSON.readTree(reply.body());
    }

    private static String toolCall(String name, String arguments) {
        return "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"tools/call\",\"params\":{\"name\":\"" + name + "\",\"arguments\":" + arguments + "}}";
    }

    // 1. initialize then tools/list --------------------------------------------------------------

    @Test
    void initializeThenToolsListReturnsTheReadOnlyToolsWithSchemas() throws Exception {
        McpServer.Reply init = call(McpFixtures.CLIENT_SALLE_01,
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-06-18\","
                        + "\"capabilities\":{},\"clientInfo\":{\"name\":\"test\",\"version\":\"1\"}}}");
        assertEquals(200, init.status());
        JsonNode result = json(init).path("result");
        assertEquals("2025-06-18", result.path("protocolVersion").asText());
        assertEquals("smart-museum-mcp", result.path("serverInfo").path("name").asText());
        assertEquals("1.0.0", result.path("serverInfo").path("version").asText());
        assertTrue(result.path("capabilities").has("tools"));
        assertFalse(init.headers().getOrDefault("Mcp-Session-Id", "").isBlank());

        McpServer.Reply initialized = call(McpFixtures.CLIENT_SALLE_01, "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
        assertEquals(202, initialized.status());
        assertNull(initialized.body());

        JsonNode tools = json(call(McpFixtures.CLIENT_SALLE_01, "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}"))
                .path("result").path("tools");
        List<String> names = new ArrayList<>();
        tools.forEach(t -> names.add(t.path("name").asText()));
        assertEquals(List.of("listMyZones", "getLatestMeasurements", "getHistoricalMeasurements", "getDeviceStatus",
                "searchApprovedGuidance", "getActiveAlerts", "getZoneThresholds", "getActionProposals",
                "requestClimateAction"), names);
        for (JsonNode t : tools) {
            String name = t.path("name").asText();
            assertEquals("object", t.path("inputSchema").path("type").asText(), name);
            assertFalse(t.path("description").asText().isBlank());
            // Phase 4 : seul requestClimateAction n'est pas en lecture seule (il cree une proposition PENDING).
            assertEquals(!"requestClimateAction".equals(name), t.path("annotations").path("readOnlyHint").asBoolean(), name);
            assertFalse(t.path("annotations").path("destructiveHint").asBoolean(true), name);
        }
        assertEquals("zoneId", tools.get(1).path("inputSchema").path("required").get(0).asText());
        assertEquals(500, tools.get(2).path("inputSchema").path("properties").path("limit").path("maximum").asInt());
    }

    @Test
    void unknownLegacyVersionNegotiatesTheLatestLegacyRevision() throws Exception {
        JsonNode r = json(call(McpFixtures.ADMIN, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2024-11-05\"}}"));
        assertEquals("2025-11-25", r.path("result").path("protocolVersion").asText());
    }

    // 2. tools/call authorization (EF-12) ----------------------------------------------------------

    @Test
    void clientReadsAuthorizedZoneAndIsRefusedOtherZonesWithAuditTrail() throws Exception {
        JsonNode ok = json(call(McpFixtures.CLIENT_SALLE_01, toolCall("getLatestMeasurements", "{\"zoneId\":\"salle-01\"}"))).path("result");
        assertFalse(ok.path("isError").asBoolean());
        JsonNode data = JSON.readTree(ok.path("content").get(0).path("text").asText());
        assertEquals("salle-01", data.path("zoneId").asText());
        assertEquals(21.4, data.path("measurements").get(0).path("value").asDouble());
        assertEquals("récent", data.path("measurements").get(0).path("freshness").asText());
        assertEquals(data, ok.path("structuredContent"));

        JsonNode denied = json(call(McpFixtures.CLIENT_SALLE_01, toolCall("getLatestMeasurements", "{\"zoneId\":\"salle-02\"}"))).path("result");
        assertTrue(denied.path("isError").asBoolean());
        assertEquals("Accès à cette zone non autorisé.", denied.path("content").get(0).path("text").asText());
        assertFalse(denied.toString().contains("Exception"), "no Java trace");

        assertTrue(audit.stream().anyMatch(l -> l.contains("user=client-1") && l.contains("tool=getLatestMeasurements")
                && l.contains("zoneId=salle-01") && l.endsWith("outcome=OK")), audit.toString());
        assertTrue(audit.stream().anyMatch(l -> l.contains("user=client-1") && l.contains("zoneId=salle-02")
                && l.endsWith("outcome=DENIED")), audit.toString());
    }

    @Test
    void otherToolsStayWithinTheUserScope() throws Exception {
        JsonNode zones = json(call(McpFixtures.CLIENT_SALLE_01, toolCall("listMyZones", "{}"))).path("result").path("structuredContent");
        assertEquals(1, zones.path("zones").size());
        assertEquals("salle-01", zones.path("zones").get(0).path("zoneId").asText());
        assertEquals(2, json(call(McpFixtures.ADMIN, toolCall("listMyZones", "{}"))).path("result").path("structuredContent").path("zones").size());

        JsonNode status = json(call(McpFixtures.CLIENT_SALLE_01, toolCall("getDeviceStatus", "{}"))).path("result").path("structuredContent");
        assertEquals(1, status.path("devices").size());
        assertEquals("bme280-01", status.path("devices").get(0).path("deviceId").asText());
        assertTrue(json(call(McpFixtures.CLIENT_SALLE_01, toolCall("getDeviceStatus", "{\"zoneId\":\"salle-02\"}"))).path("result").path("isError").asBoolean());
        JsonNode adminStatus = json(call(McpFixtures.ADMIN, toolCall("getDeviceStatus", "{\"zoneId\":\"salle-02\"}"))).path("result").path("structuredContent");
        assertEquals("ancien", adminStatus.path("devices").get(0).path("freshness").asText());

        JsonNode history = json(call(McpFixtures.CLIENT_SALLE_01, toolCall("getHistoricalMeasurements",
                "{\"deviceId\":\"bme280-01\",\"property\":\"temperature\",\"limit\":100}"))).path("result").path("structuredContent");
        assertEquals(3, history.path("count").asInt());
        assertEquals(20.0, history.path("min").asDouble());
        assertEquals(22.0, history.path("max").asDouble());
        assertEquals(21.0, history.path("mean").asDouble());
        assertEquals(21.0, history.path("lastValue").asDouble());
        JsonNode hiddenExisting = json(call(McpFixtures.CLIENT_SALLE_01, toolCall("getHistoricalMeasurements",
                "{\"deviceId\":\"sim-bme280-02\",\"property\":\"humidity\"}"))).path("result");
        JsonNode missing = json(call(McpFixtures.CLIENT_SALLE_01, toolCall("getHistoricalMeasurements",
                "{\"deviceId\":\"nope\",\"property\":\"humidity\"}"))).path("result");
        assertTrue(hiddenExisting.path("isError").asBoolean());
        assertTrue(missing.path("isError").asBoolean());
        assertEquals(hiddenExisting.path("content").get(0).path("text").asText(),
                missing.path("content").get(0).path("text").asText());
        assertEquals("Appareil introuvable.", missing.path("content").get(0).path("text").asText());

        JsonNode adminHistory = json(call(McpFixtures.ADMIN, toolCall("getHistoricalMeasurements",
                "{\"deviceId\":\"sim-bme280-02\",\"property\":\"humidity\"}"))).path("result");
        assertFalse(adminHistory.path("isError").asBoolean());
        assertEquals("salle-02", adminHistory.path("structuredContent").path("zoneId").asText());
        JsonNode missingAdmin = json(call(McpFixtures.ADMIN, toolCall("getHistoricalMeasurements",
                "{\"deviceId\":\"nope\",\"property\":\"humidity\"}"))).path("result");
        assertTrue(missingAdmin.path("isError").asBoolean());
        assertEquals("Appareil introuvable.", missingAdmin.path("content").get(0).path("text").asText());
    }

    @Test
    void historicalMeasurementToolEnforcesSupportedPropertiesAndMalformedArguments() throws Exception {
        JsonNode supported = json(call(McpFixtures.CLIENT_SALLE_01, toolCall("getHistoricalMeasurements",
                "{\"deviceId\":\"bme280-01\",\"property\":\"temperature\"}"))).path("result");
        assertFalse(supported.path("isError").asBoolean());

        JsonNode schema = json(call(McpFixtures.ADMIN, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}"))
                .path("result").path("tools").get(2).path("inputSchema").path("properties").path("property");
        assertEquals(List.of("temperature", "humidity", "pressure", "illuminance"),
                JSON.convertValue(schema.path("enum"), JSON.getTypeFactory().constructCollectionType(List.class, String.class)));

        JsonNode unsupported = json(call(McpFixtures.CLIENT_SALLE_01, toolCall("getHistoricalMeasurements",
                "{\"deviceId\":\"bme280-01\",\"property\":\"radiation\"}")));
        assertEquals(-32602, unsupported.path("error").path("code").asInt());
        assertTrue(unsupported.path("error").path("message").asText().contains("property n'est pas une valeur autorisée"));

        JsonNode wrongType = json(call(McpFixtures.CLIENT_SALLE_01, toolCall("getHistoricalMeasurements",
                "{\"deviceId\":\"bme280-01\",\"property\":42}")));
        assertEquals(-32602, wrongType.path("error").path("code").asInt());

        JsonNode missingProperty = json(call(McpFixtures.CLIENT_SALLE_01, toolCall("getHistoricalMeasurements",
                "{\"deviceId\":\"bme280-01\"}")));
        assertEquals(-32602, missingProperty.path("error").path("code").asInt());

        MuseumTools tools = new MuseumTools(McpFixtures.CLIENT_SALLE_01, McpFixtures.services(),
                new tn.supcom.museum.api.service.ApiAuthorizationService(),
                new tn.supcom.museum.api.ai.GuidanceIndex(tn.supcom.museum.api.ai.AiConfig.of(Map.of())),
                java.time.Clock.fixed(McpFixtures.NOW, java.time.ZoneOffset.UTC));
        assertEquals("INVALID", assertThrows(McpToolException.class,
                () -> tools.getHistoricalMeasurements("bme280-01", "radiation", null, null, 10)).outcome());
    }

    @Test
    void unauthorizedHistoryRequestDoesNotFetchMeasurements() throws Exception {
        InternalServiceClient delegate = McpFixtures.services();
        AtomicInteger historyReads = new AtomicInteger();
        InternalServiceClient services = new InternalServiceClient() {
            @Override public Device device(String id) { return delegate.device(id); }
            @Override public java.util.List<Measurement> history(String device, String property, String from, String to, int limit) {
                historyReads.incrementAndGet();
                return delegate.history(device, property, from, to, limit);
            }
        };
        McpService service = McpFixtures.mcpService();
        service.services = services;

        String request = toolCall("getHistoricalMeasurements",
                "{\"deviceId\":\"sim-bme280-02\",\"property\":\"humidity\"}");
        JsonNode denied = json(service.handle(request, header -> null, McpFixtures.CLIENT_SALLE_01));

        assertTrue(denied.path("result").path("isError").asBoolean());
        assertEquals(0, historyReads.get());
    }

    @Test
    void aNonAdminRoleNeverGainsGlobalScopeThroughEmptyOrPartialZoneAssignments() throws Exception {
        AuthenticatedUser noZones = new AuthenticatedUser("client-no-zone", "CLIENT", List.of());
        JsonNode empty = json(call(noZones, toolCall("listMyZones", "{}"))).path("result").path("structuredContent");
        assertEquals("CLIENT", empty.path("role").asText());
        assertEquals(0, empty.path("zones").size());

        JsonNode latest = json(call(noZones, toolCall("getLatestMeasurements", "{\"zoneId\":\"salle-01\"}"))).path("result");
        assertTrue(latest.path("isError").asBoolean());
        assertEquals("Accès à cette zone non autorisé.", latest.path("content").get(0).path("text").asText());
        JsonNode status = json(call(noZones, toolCall("getDeviceStatus", "{}"))).path("result").path("structuredContent");
        assertEquals(0, status.path("devices").size());
        JsonNode history = json(call(noZones, toolCall("getHistoricalMeasurements",
                "{\"deviceId\":\"bme280-01\",\"property\":\"temperature\"}"))).path("result");
        assertTrue(history.path("isError").asBoolean());
        assertEquals("Appareil introuvable.", history.path("content").get(0).path("text").asText());

        // Only the exact ADMIN role bypasses zones; an unknown role with one zone stays restricted.
        AuthenticatedUser nearAdmin = new AuthenticatedUser("near-admin", "SUPERADMIN", List.of("salle-01"));
        JsonNode restricted = json(call(nearAdmin, toolCall("listMyZones", "{}"))).path("result").path("structuredContent");
        assertEquals(1, restricted.path("zones").size());
        assertEquals("salle-01", restricted.path("zones").get(0).path("zoneId").asText());
        JsonNode denied = json(call(nearAdmin, toolCall("getLatestMeasurements", "{\"zoneId\":\"salle-02\"}"))).path("result");
        assertTrue(denied.path("isError").asBoolean());
        assertEquals("Accès à cette zone non autorisé.", denied.path("content").get(0).path("text").asText());
    }

    @Test
    void allToolsRejectMissingWrongTypedAndOutOfRangeArguments() throws Exception {
        assertInvalid(call(McpFixtures.ADMIN, toolCall("listMyZones", "{\"x\":1}")), "argument inconnu : x");
        assertInvalid(call(McpFixtures.ADMIN, toolCall("getLatestMeasurements", "{\"zoneId\":\"   \"}")),
                "zoneId est obligatoire");
        assertInvalid(call(McpFixtures.ADMIN, toolCall("getLatestMeasurements", "[]")),
                "arguments doit être un objet JSON");
        assertInvalid(call(McpFixtures.ADMIN, toolCall("getDeviceStatus", "{\"zoneId\":42}")),
                "zoneId doit être une chaîne");
        assertInvalid(call(McpFixtures.ADMIN, toolCall("searchApprovedGuidance", "{}")),
                "query est obligatoire");
        assertInvalid(call(McpFixtures.ADMIN, toolCall("searchApprovedGuidance", "{\"query\":42}")),
                "query doit être une chaîne");
        assertInvalid(call(McpFixtures.ADMIN, toolCall("searchApprovedGuidance",
                "{\"query\":\"humidité\",\"topK\":0}")), "topK doit être entre 1 et 5");
        assertInvalid(call(McpFixtures.ADMIN, toolCall("searchApprovedGuidance",
                "{\"query\":\"humidité\",\"topK\":6}")), "topK doit être entre 1 et 5");
    }

    @Test
    void auditRedactsSecretLikeArgumentsAndFreeTextQuestions() throws Exception {
        String apiKey = "AIzaSyD-fake-secret-0123456789";
        String jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJjbGllbnQifQ.c2lnbmF0dXJl";
        String body = toolCall("getLatestMeasurements", "{\"zoneId\":\"" + jwt + "\",\"apiKey\":\"" + apiKey
                + "\",\"authorization\":\"Bearer " + jwt + "\",\"password\":\"hunter2\",\"secret\":\"s3cr3t\"}");

        JsonNode rejected = json(call(McpFixtures.ADMIN, body));
        assertEquals(-32602, rejected.path("error").path("code").asInt());
        String invalidAudit = audit.getLast();
        assertTrue(invalidAudit.contains("apiKey=***"), invalidAudit);
        assertTrue(invalidAudit.contains("authorization=***"), invalidAudit);
        assertTrue(invalidAudit.contains("password=***"), invalidAudit);
        assertTrue(invalidAudit.contains("secret=***"), invalidAudit);
        assertTrue(invalidAudit.contains("zoneId=***"), invalidAudit);
        for (String secret : List.of(apiKey, jwt, "hunter2", "s3cr3t", "Bearer ")) {
            assertFalse(invalidAudit.contains(secret), invalidAudit);
        }

        String question = "Mon traitement médical confidentiel pour la salle-01";
        JsonNode ok = json(call(McpFixtures.CLIENT_SALLE_01, toolCall("searchApprovedGuidance",
                "{\"query\":\"" + question + "\",\"topK\":1}"))).path("result");
        assertFalse(ok.path("isError").asBoolean(), ok.toString());
        String successAudit = audit.getLast();
        assertTrue(successAudit.contains("query=***"), successAudit);
        assertFalse(successAudit.contains(question), successAudit);
    }

    private static void assertInvalid(McpServer.Reply reply, String expected) throws Exception {
        JsonNode error = json(reply).path("error");
        assertEquals(-32602, error.path("code").asInt(), reply.body());
        assertTrue(error.path("message").asText().contains(expected), error.toString());
    }

    // 3. JSON-RPC errors ---------------------------------------------------------------------------

    @Test
    void unknownToolUnknownMethodInvalidJsonAndInvalidParamsGiveJsonRpcErrors() throws Exception {
        assertEquals(-32602, json(call(McpFixtures.ADMIN, toolCall("deleteEverything", "{}"))).path("error").path("code").asInt());
        assertEquals(-32601, json(call(McpFixtures.ADMIN, "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"resources/list\"}")).path("error").path("code").asInt());
        McpServer.Reply invalid = call(McpFixtures.ADMIN, "{not json");
        assertEquals(400, invalid.status());
        assertEquals(-32700, json(invalid).path("error").path("code").asInt());
        assertTrue(json(invalid).path("id").isNull());
        assertEquals(-32600, json(call(McpFixtures.ADMIN, "{\"id\":4,\"method\":\"tools/list\"}")).path("error").path("code").asInt());
        assertEquals(-32600, json(call(McpFixtures.ADMIN, "[]")).path("error").path("code").asInt());

        JsonNode missingZone = json(call(McpFixtures.ADMIN, toolCall("getLatestMeasurements", "{}")));
        assertEquals(-32602, missingZone.path("error").path("code").asInt());
        assertTrue(missingZone.path("error").path("message").asText().contains("zoneId est obligatoire"));
        assertEquals(-32602, json(call(McpFixtures.ADMIN, toolCall("getLatestMeasurements", "{\"zoneId\":5}"))).path("error").path("code").asInt());
        assertEquals(-32602, json(call(McpFixtures.ADMIN, toolCall("getLatestMeasurements", "{\"zoneId\":\"salle-01\",\"x\":1}"))).path("error").path("code").asInt());
        assertEquals(-32602, json(call(McpFixtures.ADMIN, toolCall("getHistoricalMeasurements",
                "{\"deviceId\":\"bme280-01\",\"property\":\"temperature\",\"limit\":501}"))).path("error").path("code").asInt());
        JsonNode badDate = json(call(McpFixtures.ADMIN, toolCall("getHistoricalMeasurements",
                "{\"deviceId\":\"bme280-01\",\"property\":\"temperature\",\"from\":\"hier\"}"))).path("result");
        assertTrue(badDate.path("isError").asBoolean());
        assertTrue(audit.stream().anyMatch(l -> l.endsWith("outcome=INVALID")));
    }

    // Revision 2026-07-28 ----------------------------------------------------------------------------

    private static String modern(String method, String params) {
        return "{\"jsonrpc\":\"2.0\",\"id\":9,\"method\":\"" + method + "\",\"params\":{" + params
                + (params.isEmpty() ? "" : ",") + "\"_meta\":{\"io.modelcontextprotocol/protocolVersion\":\"2026-07-28\","
                + "\"io.modelcontextprotocol/clientCapabilities\":{}}}}";
    }

    @Test
    void statelessRevisionDiscoversAndValidatesItsHeaders() throws Exception {
        McpServer.Reply discover = call(McpFixtures.ADMIN, modern("server/discover", ""),
                Map.of("MCP-Protocol-Version", "2026-07-28", "Mcp-Method", "server/discover"));
        JsonNode r = json(discover).path("result");
        assertEquals("2026-07-28", r.path("supportedVersions").get(0).asText());
        assertEquals("smart-museum-mcp", r.path("_meta").path("io.modelcontextprotocol/serverInfo").path("name").asText());
        assertEquals("complete", r.path("resultType").asText());
        assertTrue(discover.headers().isEmpty(), "no session id in the stateless revision");

        JsonNode list = json(call(McpFixtures.ADMIN, modern("tools/list", ""),
                Map.of("MCP-Protocol-Version", "2026-07-28", "Mcp-Method", "tools/list"))).path("result");
        assertEquals("private", list.path("cacheScope").asText());
        assertEquals(9, list.path("tools").size(), "5 outils de lecture + 4 outils HITL de la Phase 4");

        String call = modern("tools/call", "\"name\":\"getLatestMeasurements\",\"arguments\":{\"zoneId\":\"salle-01\"}");
        assertFalse(json(call(McpFixtures.CLIENT_SALLE_01, call, Map.of("MCP-Protocol-Version", "2026-07-28",
                "Mcp-Method", "tools/call", "Mcp-Name", "getLatestMeasurements"))).path("result").path("isError").asBoolean());
        String encodedName = "=?base64?" + java.util.Base64.getEncoder().encodeToString("getLatestMeasurements".getBytes()) + "?=";
        assertFalse(json(call(McpFixtures.CLIENT_SALLE_01, call, Map.of("MCP-Protocol-Version", "2026-07-28",
                "Mcp-Method", "tools/call", "Mcp-Name", encodedName))).path("result").path("isError").asBoolean());

        McpServer.Reply mismatch = call(McpFixtures.CLIENT_SALLE_01, call, Map.of("MCP-Protocol-Version", "2026-07-28",
                "Mcp-Method", "tools/call", "Mcp-Name", "listMyZones"));
        assertEquals(400, mismatch.status());
        assertEquals(-32020, json(mismatch).path("error").path("code").asInt());
        assertEquals(-32020, json(call(McpFixtures.ADMIN, modern("tools/list", ""), Map.of("Mcp-Method", "tools/list"))).path("error").path("code").asInt());

        McpServer.Reply unsupported = call(McpFixtures.ADMIN, modern("tools/list", "").replace("2026-07-28", "2030-01-01"),
                Map.of("MCP-Protocol-Version", "2030-01-01", "Mcp-Method", "tools/list"));
        assertEquals(400, unsupported.status());
        JsonNode error = json(unsupported).path("error");
        assertEquals(-32022, error.path("code").asInt());
        assertEquals("2030-01-01", error.path("data").path("requested").asText());
        assertEquals("2026-07-28", error.path("data").path("supported").get(0).asText());

        McpServer.Reply notFound = call(McpFixtures.ADMIN, modern("prompts/list", ""), Map.of("MCP-Protocol-Version", "2026-07-28", "Mcp-Method", "prompts/list"));
        assertEquals(404, notFound.status());
        assertEquals(-32601, json(notFound).path("error").path("code").asInt());
    }

    @Test
    void auditLineNeverExceedsItsBoundsOrCarriesControlCharacters() {
        String summary = McpServer.summarize(JSON.createObjectNode().put("query", "x".repeat(500) + "\nforged line"));
        assertTrue(summary.length() < 140, summary);
        assertFalse(summary.contains("\n"));
    }
}
