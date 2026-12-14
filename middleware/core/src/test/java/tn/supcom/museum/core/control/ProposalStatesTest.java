package tn.supcom.museum.core.control;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static tn.supcom.museum.core.model.ActionProposal.*;

/** Machine a etats : chaque transition autorisee, et toutes les autres interdites. */
class ProposalStatesTest {
    private static final Set<String> ALLOWED = Set.of(
            "PENDING>APPROVED", "PENDING>REJECTED", "PENDING>EXPIRED", "PENDING>CANCELLED",
            "APPROVED>QUEUED", "APPROVED>BLOCKED",
            "QUEUED>EXECUTING", "QUEUED>FAILED",
            "EXECUTING>DONE", "EXECUTING>FAILED");

    @Test
    void exactlyTheDocumentedTransitionsAreAllowed() {
        int allowed = 0;
        for (String from : ProposalStates.ALL) {
            for (String to : ProposalStates.ALL) {
                boolean expected = ALLOWED.contains(from + ">" + to);
                assertEquals(expected, ProposalStates.allowed(from, to), from + " -> " + to);
                if (expected) allowed++;
            }
        }
        assertEquals(ALLOWED.size(), allowed);
        assertEquals(10, ProposalStates.ALL.size());
    }

    @Test
    void terminalStatesHaveNoExitAndCannotSkipApproval() {
        for (String t : ProposalStates.TERMINAL) {
            for (String to : ProposalStates.ALL) assertFalse(ProposalStates.allowed(t, to), t + " -> " + to);
        }
        assertFalse(ProposalStates.allowed(PENDING, QUEUED), "jamais de commande sans approbation");
        assertFalse(ProposalStates.allowed(PENDING, EXECUTING));
        assertFalse(ProposalStates.allowed(BLOCKED, QUEUED), "un blocage ne se transforme pas en execution");
        assertFalse(ProposalStates.allowed(EXPIRED, APPROVED), "une proposition expiree ne s'approuve jamais");
        assertFalse(ProposalStates.allowed(null, PENDING));
    }

    @Test
    void activeAndTerminalStatesPartitionAllStates() {
        assertEquals(ProposalStates.ALL.size(), ProposalStates.ACTIVE.size() + ProposalStates.TERMINAL.size());
        for (String s : ProposalStates.ACTIVE) assertFalse(ProposalStates.TERMINAL.contains(s));
    }
}
