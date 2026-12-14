package tn.supcom.museum.api.rest;

import org.junit.jupiter.api.Test;
import tn.supcom.museum.api.control.ControlTokenRequired;
import tn.supcom.museum.api.error.ApiException;
import tn.supcom.museum.api.mcp.McpTool;
import tn.supcom.museum.api.mcp.McpToolRegistry;
import tn.supcom.museum.api.service.ApiAuthorizationService;
import tn.supcom.museum.api.service.InternalServiceClient;
import tn.supcom.museum.core.model.ActionProposal;
import tn.supcom.museum.core.model.CommandAck;
import tn.supcom.museum.core.model.ControlCommand;
import tn.supcom.museum.core.model.DevicePresence;
import tn.supcom.museum.core.model.ProposalDecisionRequest;
import tn.supcom.museum.core.model.ZoneControl;
import tn.supcom.museum.iam.security.UserAuthenticated;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static tn.supcom.museum.api.rest.ZoneAuthorizationTest.context;

/** HITL cote API : lecture par zones, decisions ADMIN de la zone, identite tiree du jeton, pont separe. */
class ActionControlAuthorizationTest {
    private final List<String> coreCalls = new ArrayList<>();

    private static ActionProposal sample(String id, String zone, String createdAt) {
        ActionProposal p = new ActionProposal();
        p.proposalId = id;
        p.zoneId = zone;
        p.state = "PENDING";
        p.createdAt = createdAt;
        return p;
    }

    private final InternalServiceClient services = new InternalServiceClient() {
        @Override public List<ActionProposal> proposals(String zoneId, String state) {
            coreCalls.add("list:" + zoneId + ":" + state);
            List<ActionProposal> all = List.of(sample("p1", "salle-01", "2026-12-14T10:00:00Z"),
                    sample("p2", "salle-02", "2026-12-14T11:00:00Z"));
            return zoneId == null ? all : all.stream().filter(p -> p.zoneId.equals(zoneId)).toList();
        }
        @Override public ActionProposal proposal(String id) {
            coreCalls.add("get:" + id);
            if ("p2".equals(id)) return sample("p2", "salle-02", "2026-12-14T11:00:00Z");
            throw ApiException.notFound("Proposition inconnue");
        }
        @Override public ActionProposal approveProposal(String id, ProposalDecisionRequest body) {
            coreCalls.add("approve:" + id + ":" + body.by + ":" + body.idempotencyKey + ":" + body.parameters + ":" + body.reason);
            ActionProposal p = sample(id, "salle-02", "2026-12-14T11:00:00Z");
            p.state = "QUEUED";
            return p;
        }
        @Override public ActionProposal rejectProposal(String id, ProposalDecisionRequest body) {
            coreCalls.add("reject:" + id + ":" + body.by + ":" + body.reason);
            ActionProposal p = sample(id, "salle-02", "2026-12-14T11:00:00Z");
            p.state = "REJECTED";
            return p;
        }
        @Override public ZoneControl stopZone(String zoneId, ProposalDecisionRequest by) {
            coreCalls.add("stop:" + zoneId + ":" + by.by);
            ZoneControl z = new ZoneControl();
            z.zoneId = zoneId;
            z.stopped = true;
            return z;
        }
        @Override public ZoneControl zoneControl(String zoneId) {
            coreCalls.add("zone:" + zoneId);
            ZoneControl z = new ZoneControl();
            z.zoneId = zoneId;
            return z;
        }
    };

    private ActionResource actions() {
        ActionResource r = new ActionResource();
        r.services = services;
        r.authorization = new ApiAuthorizationService();
        return r;
    }

    private ControlResource control() {
        ControlResource r = new ControlResource();
        r.services = services;
        r.authorization = new ApiAuthorizationService();
        return r;
    }

    private static int status(Runnable call) {
        return assertThrows(ApiException.class, call::run).getStatus();
    }

    private static ProposalDecisionRequest body(Map<String, Object> params, String reason, String by) {
        ProposalDecisionRequest b = new ProposalDecisionRequest();
        b.parameters = params;
        b.reason = reason;
        b.by = by;
        return b;
    }

    @Test
    void proposalsAreFilteredByTheUserZones() {
        assertEquals(List.of("p1"), actions().list(null, null, context("CLIENT", "salle-01")).stream().map(p -> p.proposalId).toList());
        assertEquals(List.of("p2", "p1"), actions().list(null, null, context("CLIENT", "salle-01", "salle-02"))
                .stream().map(p -> p.proposalId).toList());
        assertEquals(2, actions().list(null, "PENDING", context("ADMIN")).size());
        coreCalls.clear();
        assertEquals(403, status(() -> actions().list("salle-02", null, context("CLIENT", "salle-01"))));
        assertEquals(400, status(() -> actions().list(null, "pending", context("ADMIN"))));
        assertEquals(403, status(() -> actions().get("p2", context("CLIENT", "salle-01"))));
        assertEquals("p2", actions().get("p2", context("CLIENT", "salle-02")).proposalId);
        assertEquals(400, status(() -> actions().get("../p2", context("ADMIN"))));
    }

    @Test
    void aClientCanNeverDecideAndCoreIsNotEvenCalled() {
        assertEquals(403, status(() -> actions().approve("p2", "k1", null, context("CLIENT", "salle-02"))));
        assertEquals(403, status(() -> actions().reject("p2", null, body(null, "non", null), context("CLIENT", "salle-02"))));
        assertEquals(403, status(() -> control().stop("salle-02", context("CLIENT", "salle-02"))));
        assertTrue(coreCalls.isEmpty(), coreCalls.toString());
    }

    @Test
    void approvalNeedsAnIdempotencyKeyAndTheDeciderComesFromTheToken() {
        assertEquals(400, status(() -> actions().approve("p2", null, null, context("ADMIN"))));
        assertEquals(400, status(() -> actions().approve("p2", " ", null, context("ADMIN"))));
        assertTrue(coreCalls.isEmpty());
        ActionProposal q = actions().approve("p2", "key-1", body(Map.of("targetTemperature", 20), "ignored", "attacker"),
                context("ADMIN"));
        assertEquals("QUEUED", q.state);
        assertEquals(List.of("get:p2", "approve:p2:user-id:key-1:{targetTemperature=20}:null"), coreCalls,
                "by et la raison du corps sont ignores, la zone de la proposition est verifiee");
        assertEquals(404, status(() -> actions().approve("missing", "key-2", null, context("ADMIN"))));
    }

    @Test
    void rejectionNeedsAReason() {
        assertEquals(400, status(() -> actions().reject("p2", null, null, context("ADMIN"))));
        assertEquals(400, status(() -> actions().reject("p2", null, body(null, "   ", null), context("ADMIN"))));
        assertEquals(400, status(() -> actions().reject("p2", null, body(null, "x".repeat(501), null), context("ADMIN"))));
        assertTrue(coreCalls.isEmpty());
        assertEquals("REJECTED", actions().reject("p2", null, body(null, " salle fermée ", "attacker"), context("ADMIN")).state);
        assertEquals(List.of("get:p2", "reject:p2:user-id:salle fermée"), coreCalls);
    }

    @Test
    void killSwitchIsAdminOnlyAndRecordsTheAdmin() {
        assertTrue(control().stop("salle-02", context("ADMIN")).stopped);
        assertEquals(List.of("stop:salle-02:user-id"), coreCalls);
        assertEquals(400, status(() -> control().stop("bad/zone", context("ADMIN"))));
        assertEquals(403, status(() -> control().zone("salle-02", context("CLIENT", "salle-01"))));
        assertEquals("salle-02", control().zone("salle-02", context("CLIENT", "salle-02")).zoneId);
    }

    @Test
    void bridgeRoutesUseOnlyTheControlTokenAndUserRoutesOnlyTheUserToken() throws Exception {
        assertNotNull(ActionResource.class.getAnnotation(UserAuthenticated.class));
        assertNull(ControlResource.class.getAnnotation(UserAuthenticated.class));
        assertNull(ControlResource.class.getAnnotation(ControlTokenRequired.class));
        for (Method m : ControlResource.class.getDeclaredMethods()) {
            if (!java.lang.reflect.Modifier.isPublic(m.getModifiers())) continue;
            boolean bridge = List.of("pending", "dispatched", "ack", "presence").contains(m.getName());
            assertEquals(bridge, m.getAnnotation(ControlTokenRequired.class) != null, m.getName());
            assertEquals(!bridge, m.getAnnotation(UserAuthenticated.class) != null, m.getName());
            assertNull(m.getAnnotation(tn.supcom.museum.iam.security.ServiceTokenRequired.class),
                    m.getName() + " : jamais le jeton d'ingestion");
        }
        assertNotNull(ControlResource.class.getMethod("ack", String.class, CommandAck.class));
        assertNotNull(ControlResource.class.getMethod("presence", String.class, DevicePresence.class));
        assertEquals(List.class, ControlResource.class.getMethod("pending").getReturnType());
        assertEquals(ControlCommand.class, ControlResource.class.getMethod("dispatched", String.class).getReturnType());
    }

    @Test
    void theAgentHasNoToolToDecideExecuteOrStop() {
        List<String> names = new McpToolRegistry().all().stream().map(McpTool::name).toList();
        assertFalse(names.isEmpty());
        // Liste blanche : outils de lecture, et la seule demande prevue (Phase 4) qui cree une proposition PENDING.
        java.util.Set<String> allowed = java.util.Set.of("listMyZones", "getLatestMeasurements", "getHistoricalMeasurements",
                "getDeviceStatus", "searchApprovedGuidance", "getActiveAlerts", "getZoneThresholds", "getActionProposals",
                "requestClimateAction");
        for (String name : names) {
            assertTrue(allowed.contains(name), "outil MCP non prevu : " + name);
            assertFalse(name.matches("(?i)(approve|reject|decide|execute|dispatch|send|stop|resume|ack|set|update|delete).*"),
                    "verbe d'action interdit : " + name);
        }
    }
}
