package tn.supcom.museum.core.control;

import org.junit.jupiter.api.Test;
import tn.supcom.museum.core.error.ApiException;
import tn.supcom.museum.core.model.ActionProposal;
import tn.supcom.museum.core.model.Alert;
import tn.supcom.museum.core.model.CommandAck;
import tn.supcom.museum.core.model.ControlCommand;
import tn.supcom.museum.core.model.Device;
import tn.supcom.museum.core.model.DevicePresence;
import tn.supcom.museum.core.model.ProposalDecision;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static tn.supcom.museum.core.control.ControlFixture.*;
import static tn.supcom.museum.core.model.ActionProposal.*;

/** Couche HITL : creation, decisions, re-validation, file de commandes, arret d'urgence, expiration, effet. */
class ControlServiceTest {

    private static ApiException error(Runnable call) {
        return assertThrows(ApiException.class, call::run);
    }

    // ------------------------------------------------------------------ creation par la politique

    @Test
    void openedTemperatureAlertCreatesABoundedPolicyProposal() {
        ControlFixture f = new ControlFixture();
        ActionProposal p = f.pending();
        assertEquals(PENDING, p.state);
        assertEquals(ORIGIN_POLICY, p.origin);
        assertEquals("system", p.requestedBy);
        assertEquals(HVAC, p.deviceId);
        assertEquals(CLIMATE_SET_TARGET, p.actionType);
        assertEquals("cool", p.parameters.get("mode"));
        assertEquals(21.0, ((Number) p.parameters.get("targetTemperature")).doubleValue());
        assertEquals(1.5, ((Number) p.parameters.get("rampLimitPerHour")).doubleValue());
        assertEquals(T0.plus(Duration.ofMinutes(15)).toString(), p.expiresAt);
        assertTrue(p.rationale.contains("27,0 °C au-dessus du maximum de 24,0 °C"), p.rationale);
        assertTrue(p.risks.contains("baisse rapide : hausse de l'humidité relative"), p.risks.toString());
        assertTrue(p.decisions.isEmpty());
    }

    @Test
    void newTriggerRefreshesThePendingProposalInsteadOfCreatingAnother() {
        ControlFixture f = new ControlFixture();
        ActionProposal first = f.pending();
        Alert alert = f.env.alerts.get(first.alertId);
        alert.lastValue = 25.0;
        f.service.refreshed(alert, threshold());
        List<ActionProposal> all = f.store.list(ZONE, null, 10);
        assertEquals(1, all.size());
        assertEquals(1, all.get(0).version);
        assertTrue(all.get(0).rationale.contains("25,0 °C"));
        assertFalse(all.get(0).risks.isEmpty(), "ecart de 4 °C superieur a 1,5 °C/h : risques signales");
    }

    @Test
    void noControllableActuatorLeavesTheAlertWithANote() {
        for (Consumer<ControlFixture> setup : List.<Consumer<ControlFixture>>of(
                f -> f.env.devices.get(HVAC).status = Device.PENDING,
                f -> f.env.actions.put(HVAC, Map.of()),
                f -> { f.env.devices.clear(); f.addDevice("hvac-reel-02", Device.ACTIVE, hvacActions()); })) {
            ControlFixture f = new ControlFixture();
            setup.accept(f);
            Alert a = f.openAlert(27.0);
            f.service.opened(a, threshold());
            assertTrue(f.store.findByAlert(a.alertId).isEmpty());
            assertEquals(ControlService.NO_ACTUATOR, f.env.notes.get(a.alertId));
        }
    }

    @Test
    void onlyTemperatureOutOfRangeAlertsProduceProposals() {
        ControlFixture f = new ControlFixture();
        Alert humidity = f.openAlert(80.0);
        humidity.property = "humidity";
        Alert rate = f.openAlert(27.0);
        rate.rule = Alert.RATE_OF_CHANGE;
        f.service.opened(humidity, threshold());
        f.service.opened(rate, threshold());
        assertTrue(f.store.list(null, null, 10).isEmpty());
    }

    @Test
    void anAlertAlreadyDecidedByAHumanDoesNotSpawnANewProposal() {
        ControlFixture f = new ControlFixture();
        ActionProposal p = f.pending();
        f.service.reject(p.proposalId, rejection("admin-1", "porte ouverte, pas besoin"));
        f.service.refreshed(f.env.alerts.get(p.alertId), threshold());
        assertEquals(1, f.store.list(null, null, 10).size());
    }

    @Test
    void resolvedAlertCancelsItsPendingProposal() {
        ControlFixture f = new ControlFixture();
        ActionProposal p = f.pending();
        f.service.resolved(f.env.alerts.get(p.alertId));
        ActionProposal after = f.store.find(p.proposalId).orElseThrow();
        assertEquals(CANCELLED, after.state);
        assertEquals("situation résolue avant décision", after.executionResult);
    }

    // ------------------------------------------------------------------ approbation et re-validation

    @Test
    void approvalRevalidatesAndQueuesTwoOrderedCommands() {
        ControlFixture f = new ControlFixture();
        ActionProposal q = f.queued();
        assertEquals(QUEUED, q.state);
        assertEquals(2, q.commandIds.size());
        List<ControlCommand> cmds = f.store.commandsOf(q.proposalId);
        assertEquals(List.of("setMode", "setTargetTemperature"), cmds.stream().map(c -> c.action).toList());
        assertEquals("cool", cmds.get(0).input);
        assertEquals(21.0, ((Number) cmds.get(1).input).doubleValue());
        assertTrue(cmds.stream().allMatch(c -> ControlCommand.QUEUED.equals(c.state) && HVAC.equals(c.deviceId)));
        assertEquals(List.of(ProposalDecision.APPROVE, ProposalDecision.SYSTEM), q.decisions.stream().map(d -> d.decision).toList());
        assertEquals("admin-1", q.decisions.get(0).by);
        assertEquals("ADMIN", q.decisions.get(0).role);
    }

    @Test
    void modifiedParametersStayInsideEveryBound() {
        ControlFixture f = new ControlFixture();
        ActionProposal p = f.pending();
        for (Map<String, Object> bad : List.<Map<String, Object>>of(Map.of("targetTemperature", 24.5),
                Map.of("targetTemperature", 17.9), Map.of("targetTemperature", Double.NaN), Map.of("mode", "fan"),
                Map.of("mode", "off"), Map.of("rampLimitPerHour", 10), Map.of("deviceId", "sim-autre"),
                Map.of("targetTemperature", "20"))) {
            ApiException e = error(() -> f.service.approve(p.proposalId, approval("admin-1", UUID.randomUUID().toString(), bad)));
            assertEquals(400, e.getStatus(), bad.toString());
            assertEquals("INVALID_PARAMETERS", e.getCode(), bad.toString());
        }
        assertEquals(PENDING, f.store.find(p.proposalId).orElseThrow().state, "un refus 400 ne change pas l'etat");
        ActionProposal q = f.service.approve(p.proposalId, approval("admin-1", "k-mod", Map.of("targetTemperature", 20)));
        assertEquals(QUEUED, q.state);
        assertEquals(20.0, ((Number) q.parameters.get("targetTemperature")).doubleValue());
        assertEquals(ProposalDecision.MODIFY_APPROVE, q.decisions.get(0).decision);
        assertEquals(20.0, ((Number) f.store.commandsOf(q.proposalId).get(1).input).doubleValue());
    }

    private static void assertBlocked(ControlFixture f, Consumer<ControlFixture> breakIt, String reasonPart) {
        ActionProposal p = f.pending();
        breakIt.accept(f);
        ApiException e = error(() -> f.service.approve(p.proposalId, approval("admin-1", "k-" + UUID.randomUUID())));
        assertEquals(409, e.getStatus());
        assertEquals("BLOCKED", e.getCode());
        assertTrue(e.getMessage().contains(reasonPart), e.getMessage());
        ActionProposal after = f.store.find(p.proposalId).orElseThrow();
        assertEquals(BLOCKED, after.state);
        assertEquals(e.getMessage(), after.executionResult);
        assertTrue(f.store.commandsOf(p.proposalId).isEmpty(), "aucune commande pour une proposition bloquee");
    }

    @Test
    void revalidationBlocksStaleData() {
        assertBlocked(new ControlFixture(), f -> f.env.measurements.forEach(m -> m.observedAt = T0.minus(Duration.ofMinutes(16)).toString()), "données périmées");
    }

    @Test
    void revalidationBlocksOfflineDevice() {
        assertBlocked(new ControlFixture(), f -> f.store.savePresence(new DevicePresence(HVAC, ZONE, DevicePresence.OFFLINE,
                T0.toString())), "hors ligne");
    }

    @Test
    void revalidationBlocksInactiveDevice() {
        assertBlocked(new ControlFixture(), f -> f.env.devices.get(HVAC).status = Device.REJECTED, "non actif");
    }

    @Test
    void revalidationBlocksStoppedZone() {
        assertBlocked(new ControlFixture(), f -> f.service.stop(ZONE, "admin-2"), "arrêt d'urgence");
    }

    @Test
    void revalidationBlocksResolvedAlert() {
        assertBlocked(new ControlFixture(), f -> f.env.alerts.values().forEach(a -> a.state = Alert.RESOLVED), "alerte résolue");
    }

    @Test
    void revalidationBlocksWhenTheConditionIsGone() {
        assertBlocked(new ControlFixture(), f -> { f.advance(Duration.ofSeconds(30)); f.measure(20.5); }, "condition disparue");
    }

    @Test
    void revalidationBlocksWhenControlIsGloballyDisabled() {
        ControlFixture f = new ControlFixture(new ControlConfig(false, true, 15, false, 16, 26, 20));
        assertBlocked(f, x -> { }, "CONTROL_ENABLED=false");
    }

    @Test
    void revalidationBlocksASecondCommandForTheSameDevice() {
        ControlFixture f = new ControlFixture();
        ActionProposal first = f.queued();
        ActionProposal other = new ActionProposal();
        other.proposalId = UUID.randomUUID().toString();
        other.zoneId = ZONE;
        other.deviceId = HVAC;
        other.actionType = "CLIMATE_OTHER";
        other.parameters = new java.util.LinkedHashMap<>(first.parameters);
        other.origin = ORIGIN_AGENT;
        other.requestedBy = "client-7";
        other.state = PENDING;
        other.createdAt = f.now.get().toString();
        other.expiresAt = f.now.get().plus(Duration.ofMinutes(15)).toString();
        f.store.insertIfNoActive(other);
        ApiException e = error(() -> f.service.approve(other.proposalId, approval("admin-1", "k-other")));
        assertEquals("BLOCKED", e.getCode());
        assertTrue(e.getMessage().contains("autre commande"));
    }

    @Test
    void nonSimulatedActuatorsAreRefusedEvenIfAProposalExists() {
        ControlFixture f = new ControlFixture();
        f.addDevice("hvac-reel-02", Device.ACTIVE, hvacActions());
        f.store.savePresence(new DevicePresence("hvac-reel-02", ZONE, DevicePresence.ONLINE, T0.toString()));
        ActionProposal p = f.pending();
        p.deviceId = "hvac-reel-02";
        // Proposition forgee (ex. donnees anciennes) : la re-validation la refuse quand meme.
        f.store.replace(p, PENDING, p.version);
        ApiException e = error(() -> f.service.approve(p.proposalId, approval("admin-1", "k-real")));
        assertEquals("BLOCKED", e.getCode());
        assertTrue(e.getMessage().contains("sim-*"));
    }

    // ------------------------------------------------------------------ idempotence et concurrence

    @Test
    void decisionsAreIdempotentPerKey() {
        ControlFixture f = new ControlFixture();
        ActionProposal p = f.pending();
        ActionProposal first = f.service.approve(p.proposalId, approval("admin-1", "same-key"));
        ActionProposal again = f.service.approve(p.proposalId, approval("admin-1", "same-key"));
        assertEquals(first.state, again.state);
        assertEquals(first.commandIds, again.commandIds);
        assertEquals(2, f.store.allCommands().size(), "le rejeu ne cree aucune commande");
        assertEquals("IDEMPOTENCY_CONFLICT", error(() -> f.service.reject(p.proposalId,
                withKey(rejection("admin-1", "x"), "same-key"))).getCode());
        assertEquals(400, error(() -> f.service.approve(p.proposalId, approval("admin-1", null))).getStatus());
        assertEquals(400, error(() -> f.service.approve(p.proposalId, approval("admin-1", "bad key!"))).getStatus());
        assertEquals("INVALID_STATE", error(() -> f.service.approve(p.proposalId, approval("admin-2", "other-key"))).getCode());
    }

    private static tn.supcom.museum.core.model.ProposalDecisionRequest withKey(
            tn.supcom.museum.core.model.ProposalDecisionRequest r, String key) {
        r.idempotencyKey = key;
        return r;
    }

    @Test
    void replayOfABlockedApprovalAnswersBlockedAgain() {
        ControlFixture f = new ControlFixture();
        ActionProposal p = f.pending();
        f.store.savePresence(new DevicePresence(HVAC, ZONE, DevicePresence.OFFLINE, T0.toString()));
        assertEquals("BLOCKED", error(() -> f.service.approve(p.proposalId, approval("admin-1", "k1"))).getCode());
        assertEquals("BLOCKED", error(() -> f.service.approve(p.proposalId, approval("admin-1", "k1"))).getCode());
    }

    @Test
    void concurrentApprovalsProduceExactlyOneSetOfCommands() throws Exception {
        ControlFixture f = new ControlFixture();
        ActionProposal p = f.pending();
        int threads = 16;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<String>> results = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            String admin = "admin-" + i;
            results.add(pool.submit(() -> {
                start.await();
                try {
                    return f.service.approve(p.proposalId, approval(admin, "key-" + admin)).state;
                } catch (ApiException e) {
                    return e.getCode();
                }
            }));
        }
        start.countDown();
        List<String> outcomes = new ArrayList<>();
        for (Future<String> r : results) outcomes.add(r.get(20, TimeUnit.SECONDS));
        pool.shutdownNow();
        assertEquals(1, outcomes.stream().filter(QUEUED::equals).count(), outcomes.toString());
        assertEquals(threads - 1, outcomes.stream().filter("INVALID_STATE"::equals).count(), outcomes.toString());
        assertEquals(2, f.store.allCommands().size());
        ActionProposal after = f.store.find(p.proposalId).orElseThrow();
        assertEquals(1, after.decisions.stream().filter(d -> ProposalDecision.APPROVE.equals(d.decision)).count());
    }

    // ------------------------------------------------------------------ rejet, expiration, quatre yeux

    @Test
    void rejectionNeedsAReasonAndIsFinal() {
        ControlFixture f = new ControlFixture();
        ActionProposal p = f.pending();
        assertEquals(400, error(() -> f.service.reject(p.proposalId, rejection("admin-1", "  "))).getStatus());
        assertEquals(400, error(() -> f.service.reject(p.proposalId, rejection("admin-1", "x".repeat(501)))).getStatus());
        assertEquals(400, error(() -> f.service.reject(p.proposalId, rejection(null, "ok"))).getStatus());
        ActionProposal r = f.service.reject(p.proposalId, rejection("admin-1", "salle fermée au public"));
        assertEquals(REJECTED, r.state);
        assertEquals("salle fermée au public", r.decisions.get(0).reason);
        assertEquals("INVALID_STATE", error(() -> f.service.approve(p.proposalId, approval("admin-1", "k"))).getCode());
        assertEquals("INVALID_STATE", error(() -> f.service.reject(p.proposalId, rejection("admin-1", "encore"))).getCode());
    }

    @Test
    void expiredProposalsCanNeverBeExecuted() {
        ControlFixture f = new ControlFixture();
        ActionProposal p = f.pending();
        f.advance(Duration.ofMinutes(15));
        f.measure(27.0);
        ApiException e = error(() -> f.service.approve(p.proposalId, approval("admin-1", "late")));
        assertEquals("EXPIRED", e.getCode());
        assertEquals(EXPIRED, f.store.find(p.proposalId).orElseThrow().state);
        assertTrue(f.store.allCommands().isEmpty());

        ControlFixture g = new ControlFixture();
        ActionProposal q = g.pending();
        g.advance(Duration.ofMinutes(16));
        g.service.tick();
        assertEquals(EXPIRED, g.store.find(q.proposalId).orElseThrow().state, "la tache periodique expire aussi");
    }

    @Test
    void fourEyesRuleNeedsTwoDifferentAdmins() {
        ControlFixture f = new ControlFixture(new ControlConfig(true, true, 15, true, 16, 26, 20));
        ActionProposal p = f.pending();
        ActionProposal one = f.service.approve(p.proposalId, approval("admin-1", "k1"));
        assertEquals(PENDING, one.state);
        assertTrue(f.store.allCommands().isEmpty());
        assertEquals("INVALID_STATE", error(() -> f.service.approve(p.proposalId, approval("admin-1", "k2"))).getCode());
        ActionProposal two = f.service.approve(p.proposalId, approval("admin-2", "k3"));
        assertEquals(QUEUED, two.state);
        assertEquals(2, f.store.allCommands().size());
    }

    @Test
    void fourEyesChangedParametersNeedTwoApprovalsAgainAndRequesterCannotApprove() {
        ControlFixture f = new ControlFixture(new ControlConfig(true, true, 15, true, 16, 26, 20));
        ActionProposal p = f.pending();
        f.service.approve(p.proposalId, approval("admin-1", "k1"));
        ActionProposal changed = f.service.approve(p.proposalId, approval("admin-2", "k2", Map.of("targetTemperature", 20)));
        assertEquals(PENDING, changed.state, "nouveaux parametres : premiere approbation de nouveau");
        assertEquals(QUEUED, f.service.approve(p.proposalId, approval("admin-1", "k3")).state);

        ControlFixture g = new ControlFixture(new ControlConfig(true, true, 15, true, 16, 26, 20));
        ActionProposal agent = g.pending();
        agent.requestedBy = "admin-9";
        agent.origin = ORIGIN_AGENT;
        g.store.replace(agent, PENDING, agent.version);
        assertEquals(403, error(() -> g.service.approve(agent.proposalId, approval("admin-9", "k"))).getStatus());
    }

    // ------------------------------------------------------------------ pont Node-RED et boucle complete

    @Test
    void fullLoopFromAlertToVerifiedEffect() {
        ControlFixture f = new ControlFixture();
        ActionProposal q = f.queued();

        List<ControlCommand> first = f.service.pendingCommands();
        assertEquals(List.of("setMode"), first.stream().map(c -> c.action).toList(), "setTargetTemperature attend le DONE de setMode");
        f.service.dispatched(first.get(0).commandId);
        assertEquals(EXECUTING, f.store.find(q.proposalId).orElseThrow().state);
        assertEquals(ControlCommand.DISPATCHED, f.service.dispatched(first.get(0).commandId).state, "rappel repete : idempotent");
        assertTrue(f.service.pendingCommands().isEmpty());
        f.service.ack(first.get(0).commandId, ack(first.get(0), CommandAck.ACCEPTED));
        f.service.ack(first.get(0).commandId, ack(first.get(0), CommandAck.DONE));

        List<ControlCommand> second = f.service.pendingCommands();
        assertEquals(List.of("setTargetTemperature"), second.stream().map(c -> c.action).toList());
        f.service.dispatched(second.get(0).commandId);
        f.advance(Duration.ofSeconds(20));
        f.service.ack(second.get(0).commandId, ack(second.get(0), CommandAck.DONE));
        ActionProposal executing = f.store.find(q.proposalId).orElseThrow();
        assertEquals(EXECUTING, executing.state, "DONE seulement apres verification de l'effet");
        assertEquals(27.0, executing.baselineValue);

        f.advance(Duration.ofMinutes(3));
        f.service.tick();
        assertEquals(EXECUTING, f.store.find(q.proposalId).orElseThrow().state, "aucune nouvelle mesure : on attend");
        f.measure(26.6);
        f.service.tick();
        ActionProposal done = f.store.find(q.proposalId).orElseThrow();
        assertEquals(DONE, done.state);
        assertNotNull(done.verifiedAt);
        assertEquals("effet vérifié : 27,0 °C -> 26,6 °C", done.executionResult);
        assertTrue(f.service.pendingCommands().isEmpty());
    }

    private ControlFixture executed() {
        ControlFixture f = new ControlFixture();
        f.queued();
        for (int i = 0; i < 2; i++) {
            ControlCommand c = f.service.pendingCommands().get(0);
            f.service.dispatched(c.commandId);
            f.service.ack(c.commandId, ack(c, CommandAck.DONE));
        }
        return f;
    }

    @Test
    void noObservedEffectFailsAfterTheWindowWithoutRetry() {
        ControlFixture f = executed();
        ActionProposal p = f.store.findByStates(java.util.Set.of(EXECUTING), 10).get(0);
        f.advance(Duration.ofMinutes(10));
        f.measure(27.1);
        f.service.tick();
        assertEquals(EXECUTING, f.store.find(p.proposalId).orElseThrow().state);
        f.advance(Duration.ofMinutes(11));
        f.service.tick();
        ActionProposal failed = f.store.find(p.proposalId).orElseThrow();
        assertEquals(FAILED, failed.state);
        assertEquals("effet non observé", failed.executionResult);
        assertEquals(Alert.OPEN, f.env.alerts.get(p.alertId).state, "l'alerte reste ouverte");
        assertTrue(f.service.pendingCommands().isEmpty(), "aucun nouvel essai automatique");
        assertEquals(2, f.store.allCommands().size());
    }

    @Test
    void deviceRejectionFailsTheProposalAndCancelsTheNextCommand() {
        ControlFixture f = new ControlFixture();
        ActionProposal q = f.queued();
        ControlCommand c = f.service.pendingCommands().get(0);
        f.service.dispatched(c.commandId);
        CommandAck no = new CommandAck(HVAC, ZONE, CommandAck.REJECTED, "mode non supporté", null);
        assertEquals(ControlCommand.REJECTED, f.service.ack(c.commandId, no).state);
        ActionProposal failed = f.store.find(q.proposalId).orElseThrow();
        assertEquals(FAILED, failed.state);
        assertEquals("refusée par l'appareil : mode non supporté", failed.executionResult);
        assertEquals(ControlCommand.CANCELLED, f.store.commandsOf(q.proposalId).get(1).state);
        assertTrue(f.service.pendingCommands().isEmpty());
    }

    @Test
    void acknowledgementBeforeTheDispatchedCallbackIsAcceptedAndTheCallbackStaysQuiet() {
        ControlFixture f = new ControlFixture();
        ActionProposal q = f.queued();
        ControlCommand c = f.service.pendingCommands().get(0);
        assertEquals(ControlCommand.DONE, f.service.ack(c.commandId, ack(c, CommandAck.DONE)).state);
        assertEquals(EXECUTING, f.store.find(q.proposalId).orElseThrow().state);
        assertEquals(ControlCommand.DONE, f.service.dispatched(c.commandId).state, "pas de 409 parasite pour le pont");
        f.service.stop(ZONE, "admin-2");
        ControlCommand cancelled = f.store.commandsOf(q.proposalId).get(1);
        assertEquals(ControlCommand.CANCELLED, cancelled.state);
        assertEquals("INVALID_STATE", error(() -> f.service.dispatched(cancelled.commandId)).getCode());
    }

    @Test
    void acknowledgementsAreCheckedAgainstTheCommand() {
        ControlFixture f = new ControlFixture();
        f.queued();
        ControlCommand c = f.service.pendingCommands().get(0);
        assertEquals(404, error(() -> f.service.ack(UUID.randomUUID().toString(), ack(c, CommandAck.DONE))).getStatus());
        assertEquals(409, error(() -> f.service.ack(c.commandId, new CommandAck("sim-hvac-99", ZONE, CommandAck.DONE, null, null))).getStatus());
        assertEquals(409, error(() -> f.service.ack(c.commandId, new CommandAck(HVAC, "salle-01", CommandAck.DONE, null, null))).getStatus());
        assertEquals(400, error(() -> f.service.ack(c.commandId, new CommandAck(HVAC, ZONE, "OK", null, null))).getStatus());
        assertEquals(400, error(() -> f.service.ack("../x", ack(c, CommandAck.DONE))).getStatus());
        f.service.ack(c.commandId, ack(c, CommandAck.DONE));
        assertEquals(ControlCommand.DONE, f.service.ack(c.commandId, ack(c, CommandAck.DONE)).state, "doublon QoS 1 accepte");
        assertEquals(409, error(() -> f.service.ack(c.commandId, ack(c, CommandAck.REJECTED))).getStatus());
    }

    @Test
    void expiredCommandsAreRefusedAndFailTheProposal() {
        ControlFixture f = new ControlFixture();
        ActionProposal q = f.queued();
        ControlCommand c = f.service.pendingCommands().get(0);
        f.service.dispatched(c.commandId);
        f.advance(Duration.ofMinutes(10));
        ApiException e = error(() -> f.service.ack(c.commandId, ack(c, CommandAck.DONE)));
        assertEquals("EXPIRED", e.getCode());
        assertEquals(FAILED, f.store.find(q.proposalId).orElseThrow().state);
        assertEquals(409, error(() -> f.service.ack(c.commandId, ack(c, CommandAck.DONE))).getStatus(), "commande expiree : toujours refusee");

        ControlFixture g = new ControlFixture();
        ActionProposal r = g.queued();
        g.advance(Duration.ofMinutes(11));
        assertTrue(g.service.pendingCommands().isEmpty(), "une commande expiree n'est jamais relevee");
        g.service.tick();
        assertEquals(FAILED, g.store.find(r.proposalId).orElseThrow().state);
        assertTrue(g.store.commandsOf(r.proposalId).stream().noneMatch(x -> ControlCommand.QUEUED.equals(x.state)));
    }

    @Test
    void killSwitchCancelsQueuedCommandsAndStopsDispatch() {
        ControlFixture f = new ControlFixture();
        ActionProposal q = f.queued();
        assertTrue(f.service.zoneControl(ZONE).stopped == false);
        f.service.stop(ZONE, "admin-2");
        assertTrue(f.service.zoneControl(ZONE).stopped);
        assertTrue(f.service.pendingCommands().isEmpty());
        assertEquals(FAILED, f.store.find(q.proposalId).orElseThrow().state);
        assertEquals("arrêt d'urgence de la zone", f.store.find(q.proposalId).orElseThrow().executionResult);
        f.service.resume(ZONE, "admin-2");
        assertTrue(f.service.pendingCommands().isEmpty(), "la reprise ne relance pas les commandes annulees");
        assertEquals(400, error(() -> f.service.stop(ZONE, " ")).getStatus());
    }

    @Test
    void globalSwitchAndSimulatedOnlyGateTheOutbox() {
        ControlFixture f = new ControlFixture();
        f.queued();
        ControlService off = new ControlService(f.store, f.env, new ControlConfig(false, true, 15, false, 16, 26, 20), f.now::get);
        assertTrue(off.pendingCommands().isEmpty());
        assertTrue(off.zoneControl(ZONE).globallyDisabled);

        ControlCommand forged = f.store.allCommands().get(0);
        forged.commandId = UUID.randomUUID().toString();
        forged.proposalId = UUID.randomUUID().toString();
        forged.deviceId = "hvac-reel-02";
        forged.seq = 1;
        f.store.insertCommands(List.of(forged));
        assertTrue(f.service.pendingCommands().stream().noneMatch(c -> c.deviceId.equals("hvac-reel-02")));
    }

    @Test
    void presenceIsRecordedOnlyForKnownDevicesOfTheRightZone() {
        ControlFixture f = new ControlFixture();
        f.service.presence(HVAC, new DevicePresence(HVAC, ZONE, DevicePresence.OFFLINE, null));
        assertEquals(DevicePresence.OFFLINE, f.store.presence(HVAC).orElseThrow().status);
        assertEquals(404, error(() -> f.service.presence("sim-x", new DevicePresence("sim-x", ZONE, "online", null))).getStatus());
        assertEquals(409, error(() -> f.service.presence(HVAC, new DevicePresence(HVAC, "salle-01", "online", null))).getStatus());
        assertEquals(400, error(() -> f.service.presence(HVAC, new DevicePresence(HVAC, ZONE, "up", null))).getStatus());
    }

    @Test
    void stalledApprovalIsBlockedByThePeriodicTask() {
        ControlFixture f = new ControlFixture();
        ActionProposal p = f.pending();
        p.state = APPROVED;
        ProposalDecision d = new ProposalDecision();
        d.by = "admin-1";
        d.decision = ProposalDecision.APPROVE;
        d.at = f.now.get().toString();
        p.decisions.add(d);
        f.store.replace(p, PENDING, p.version);
        f.advance(Duration.ofMinutes(3));
        f.service.tick();
        ActionProposal after = f.store.find(p.proposalId).orElseThrow();
        assertEquals(BLOCKED, after.state);
        assertTrue(f.store.allCommands().isEmpty());
    }

    @Test
    void listingValidatesTheStateAndDetailIncludesCommands() {
        ControlFixture f = new ControlFixture();
        ActionProposal q = f.queued();
        assertEquals(400, error(() -> f.service.list(null, "WHATEVER")).getStatus());
        assertEquals(1, f.service.list(ZONE, QUEUED).size());
        assertEquals(0, f.service.list(ZONE, PENDING).size());
        assertEquals(2, f.service.get(q.proposalId).commands.size());
        assertEquals(404, error(() -> f.service.get(UUID.randomUUID().toString())).getStatus());
        assertEquals(400, error(() -> f.service.get("a/b")).getStatus());
    }
}
