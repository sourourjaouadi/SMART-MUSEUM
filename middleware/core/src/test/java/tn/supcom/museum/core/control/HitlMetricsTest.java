package tn.supcom.museum.core.control;

import org.junit.jupiter.api.Test;
import tn.supcom.museum.core.error.ApiException;
import tn.supcom.museum.core.model.ActionProposal;
import tn.supcom.museum.core.model.HitlMetrics;
import tn.supcom.museum.core.model.ProposalDecision;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static tn.supcom.museum.core.model.ActionProposal.*;

/** Indicateurs HITL de CORE sur un jeu fixe : taux, delai median, motifs de rejet, bornes de la periode. */
class HitlMetricsTest {
    private static final Instant FROM = Instant.parse("2026-12-10T00:00:00Z");
    private static final Instant TO = Instant.parse("2026-12-14T00:00:00Z");

    private int devices;

    private ActionProposal proposal(ControlFixture f, String id, String origin, String state, String createdAt,
                                    ProposalDecision... decisions) {
        ActionProposal p = new ActionProposal();
        p.proposalId = id;
        p.zoneId = ControlFixture.ZONE;
        p.deviceId = "sim-hvac-" + (++devices);
        p.actionType = CLIMATE_SET_TARGET;
        p.origin = origin;
        p.state = state;
        p.createdAt = createdAt;
        p.expiresAt = Instant.parse(createdAt).plusSeconds(3600).toString();
        p.decisions = new java.util.ArrayList<>(List.of(decisions));
        assertTrue(f.store.insertIfNoActive(p).isPresent());
        return p;
    }

    private static ProposalDecision decision(String kind, String at, String reason) {
        ProposalDecision d = new ProposalDecision();
        d.decision = kind;
        d.by = ProposalDecision.SYSTEM.equals(kind) ? "system" : "admin-1";
        d.at = at;
        d.reason = reason;
        return d;
    }

    @Test
    void computesRatesMedianDelayAndRejectionReasonsOnAFixedDataset() {
        ControlFixture f = new ControlFixture();
        proposal(f, "p1", ORIGIN_POLICY, DONE, "2026-12-10T10:00:00Z",
                decision(ProposalDecision.APPROVE, "2026-12-10T10:01:00Z", null));
        proposal(f, "p2", ORIGIN_AGENT, DONE, "2026-12-10T11:00:00Z",
                decision(ProposalDecision.MODIFY_APPROVE, "2026-12-10T11:05:00Z", null));
        proposal(f, "p3", ORIGIN_AGENT, REJECTED, "2026-12-11T09:00:00Z",
                decision(ProposalDecision.REJECT, "2026-12-11T09:10:00Z", "  Capteur en maintenance  "));
        proposal(f, "p4", ORIGIN_POLICY, REJECTED, "2026-12-11T10:00:00Z",
                decision(ProposalDecision.REJECT, "2026-12-11T10:20:00Z", "Capteur en maintenance"));
        proposal(f, "p5", ORIGIN_POLICY, EXPIRED, "2026-12-12T10:00:00Z",
                decision(ProposalDecision.SYSTEM, "2026-12-12T11:00:00Z", "expiree"));
        proposal(f, "p6", ORIGIN_POLICY, BLOCKED, "2026-12-12T11:00:00Z",
                decision(ProposalDecision.SYSTEM, "2026-12-12T11:00:01Z", null),
                decision(ProposalDecision.REJECT, "2026-12-12T11:30:00Z", "x".repeat(200)));
        proposal(f, "p7", ORIGIN_AGENT, PENDING, "2026-12-13T08:00:00Z");
        proposal(f, "outside", ORIGIN_POLICY, DONE, "2026-12-14T00:00:00Z",
                decision(ProposalDecision.APPROVE, "2026-12-14T00:01:00Z", null));

        HitlMetrics m = f.service.metrics(FROM, TO);
        assertEquals(7, m.proposals, "to est exclu");
        assertFalse(m.truncated);
        assertEquals(Map.of("POLICY", 4, "AGENT", 3), m.byOrigin);
        assertEquals(Map.of("DONE", 2, "REJECTED", 2, "EXPIRED", 1, "BLOCKED", 1, "PENDING", 1), m.byState);
        assertEquals(5, m.decided, "les decisions SYSTEM ne sont pas des decisions humaines");
        assertEquals(0.4, m.approvalRate);
        assertEquals(0.2, m.modificationRate);
        assertEquals(0.6, m.rejectionRate);
        assertEquals(600L, m.medianDecisionSeconds, "delais 60, 300, 600, 1200, 1800 s");
        assertEquals(1, m.expired);
        assertEquals(1, m.blocked);
        assertEquals(2, m.rejectionReasons.size());
        assertEquals("Capteur en maintenance", m.rejectionReasons.getFirst().reason);
        assertEquals(2, m.rejectionReasons.getFirst().count);
        assertEquals("x".repeat(80) + "...", m.rejectionReasons.get(1).reason, "motif tronque a 80 caracteres");
    }

    @Test
    void anEmptyPeriodHasNoRatesAndAnInvalidPeriodIsRejected() {
        ControlFixture f = new ControlFixture();
        HitlMetrics m = f.service.metrics(FROM, TO);
        assertEquals(0, m.proposals);
        assertNull(m.approvalRate);
        assertNull(m.medianDecisionSeconds);
        assertEquals(400, assertThrows(ApiException.class, () -> f.service.metrics(TO, FROM)).getStatus());
        assertEquals(400, assertThrows(ApiException.class, () -> f.service.metrics(null, TO)).getStatus());
    }

    @Test
    void theMedianOfAnEvenCountIsTheMeanOfTheMiddleValues() {
        ControlFixture f = new ControlFixture();
        proposal(f, "a", ORIGIN_POLICY, DONE, "2026-12-10T10:00:00Z", decision(ProposalDecision.APPROVE, "2026-12-10T10:01:00Z", null));
        proposal(f, "b", ORIGIN_POLICY, DONE, "2026-12-10T11:00:00Z", decision(ProposalDecision.APPROVE, "2026-12-10T11:03:00Z", null));
        assertEquals(120L, f.service.metrics(FROM, TO).medianDecisionSeconds);
    }
}
