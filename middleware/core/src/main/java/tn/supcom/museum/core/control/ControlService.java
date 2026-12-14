/*
 * Module  : ControlService
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-14
 * Version : 1.0
 */
package tn.supcom.museum.core.control;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import tn.supcom.museum.core.climate.ClimateMonitor;
import tn.supcom.museum.core.error.ApiException;
import tn.supcom.museum.core.model.ActionProposal;
import tn.supcom.museum.core.model.AgentActionRequest;
import tn.supcom.museum.core.model.AgentActionResult;
import tn.supcom.museum.core.model.Alert;
import tn.supcom.museum.core.model.CommandAck;
import tn.supcom.museum.core.model.ControlCommand;
import tn.supcom.museum.core.model.Device;
import tn.supcom.museum.core.model.DevicePresence;
import tn.supcom.museum.core.model.HitlMetrics;
import tn.supcom.museum.core.model.Measurement;
import tn.supcom.museum.core.model.ProposalDecision;
import tn.supcom.museum.core.model.ProposalDecisionRequest;
import tn.supcom.museum.core.model.ProposalExplanation;
import tn.supcom.museum.core.model.ZoneControl;
import tn.supcom.museum.core.model.ZoneThreshold;
import tn.supcom.museum.core.wot.ActionSpec;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;

import static tn.supcom.museum.core.model.ActionProposal.*;

/**
 * Couche Human-in-the-Loop : propositions, decisions humaines, re-validation, file de commandes,
 * acquittements, arret d'urgence, expiration et verification de l'effet.
 * <p>
 * Principe : aucune commande n'existe sans une approbation ADMIN re-validee au moment de l'approbation.
 * Toutes les transitions passent par {@link ProposalStates} puis par un compare-and-set du magasin.
 */
@ApplicationScoped
public class ControlService implements ClimateMonitor.AlertListener {
    private static final Logger LOG = Logger.getLogger(ControlService.class.getName());

    public static final String SYSTEM = "system";
    public static final String NO_ACTUATOR = "aucun actionneur disponible";
    static final String TEMPERATURE = "temperature";
    static final Duration FRESHNESS = Duration.ofMinutes(15);
    /** Duree de validite d'une commande ; l'actionneur refuse lui-meme une commande expiree. */
    static final Duration COMMAND_TTL = Duration.ofMinutes(10);
    /** Une proposition restee APPROVED plus longtemps a ete interrompue (arret du serveur entre deux ecritures). */
    static final Duration APPROVAL_STALL = Duration.ofMinutes(2);
    /** Variation minimale dans le sens attendu pour considerer l'effet comme observe. */
    static final double EFFECT_MIN_DELTA = 0.2;
    static final int MAX_LIST = 200;
    static final int MAX_PENDING = 50;
    static final int MAX_REASON = 300;
    static final int MAX_EXPLANATION = 4000;
    static final int MAX_SOURCES = 10;
    /** Tentatives d'une decision perdue au profit d'une ecriture sans decision (explication, mise a jour). */
    static final int DECISION_ATTEMPTS = 3;
    static final String CREATED_MESSAGE = "Proposition créée, en attente de validation humaine.";
    private static final Set<String> GOALS = Set.of(AgentActionRequest.GOAL_AUTO, AgentActionRequest.GOAL_COOL,
            AgentActionRequest.GOAL_HEAT);
    private static final Pattern IDEMPOTENCY_KEY = Pattern.compile("[A-Za-z0-9._:-]{1,128}");
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9._:-]{1,64}");

    @Inject ControlStore store;
    @Inject ControlEnvironment env;

    ControlConfig config = ControlConfig.fromEnvironment();
    /** Arrondie a la milliseconde : la precision des dates MongoDB, pour que les valeurs relues soient identiques. */
    Supplier<Instant> clock = () -> Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS);

    public ControlService() {
    }

    /** Pour les tests : dependances explicites. */
    ControlService(ControlStore store, ControlEnvironment env, ControlConfig config, Supplier<Instant> clock) {
        this.store = store;
        this.env = env;
        this.config = config;
        this.clock = clock;
    }

    public ControlConfig config() {
        return config;
    }

    // =============================================================================================
    // Creation par la politique (ecouteur de ClimateMonitor)
    // =============================================================================================

    @Override
    public void opened(Alert alert, ZoneThreshold threshold) {
        proposeForAlert(alert, threshold);
    }

    @Override
    public void refreshed(Alert alert, ZoneThreshold threshold) {
        proposeForAlert(alert, threshold);
    }

    @Override
    public void resolved(Alert alert) {
        Instant now = clock.get();
        for (ActionProposal p : store.findByAlert(alert.alertId)) {
            if (PENDING.equals(p.state)) {
                transition(p, CANCELLED, SYSTEM, ProposalDecision.SYSTEM, "situation résolue avant décision", now,
                        q -> q.executionResult = "situation résolue avant décision");
            }
        }
    }

    /**
     * Proposition POLICY pour une alerte de temperature hors plage (decision D4). Une seule proposition
     * active par zone, appareil et type d'action : un nouveau declenchement met a jour la proposition
     * PENDING encore sans decision au lieu d'en creer une autre.
     */
    void proposeForAlert(Alert alert, ZoneThreshold threshold) {
        if (alert == null || threshold == null || !TEMPERATURE.equals(alert.property)
                || !Alert.OUT_OF_RANGE.equals(alert.rule) || Alert.RESOLVED.equals(alert.state) || alert.lastValue == null)
            return;
        Instant now = clock.get();
        Optional<Device> actuator = actuator(alert.zoneId);
        if (actuator.isEmpty()) {
            env.setActionNote(alert.alertId, NO_ACTUATOR);
            return;
        }
        Device device = actuator.get();
        Optional<PolicyEngine.Plan> plan = PolicyEngine.plan(alert.lastValue, threshold, env.actions(device.deviceId), config);
        if (plan.isEmpty()) {
            env.setActionNote(alert.alertId, "aucune consigne possible dans les bornes de sécurité");
            return;
        }
        Optional<ActionProposal> active = store.findActive(alert.zoneId, device.deviceId, CLIMATE_SET_TARGET);
        if (active.isPresent()) {
            ActionProposal p = active.get();
            if (PENDING.equals(p.state) && p.decisions.isEmpty() && ORIGIN_POLICY.equals(p.origin)
                    && !expired(p, now)) {
                long version = p.version;
                p.parameters = plan.get().parameters();
                p.rationale = plan.get().rationale();
                p.risks = new ArrayList<>(plan.get().risks());
                p.alertId = alert.alertId;
                store.replace(p, PENDING, version); // perdu au profit d'une decision : rien a faire
            }
            return;
        }
        // Une alerte deja traitee par un humain (rejet, blocage, echec...) ne relance pas de proposition :
        // l'humain peut toujours en demander une par l'assistant.
        boolean handled = store.findByAlert(alert.alertId).stream().anyMatch(p -> !EXPIRED.equals(p.state));
        if (handled) return;
        ActionProposal p = new ActionProposal();
        p.proposalId = UUID.randomUUID().toString();
        p.zoneId = alert.zoneId;
        p.deviceId = device.deviceId;
        p.actionType = CLIMATE_SET_TARGET;
        p.parameters = plan.get().parameters();
        p.origin = ORIGIN_POLICY;
        p.requestedBy = SYSTEM;
        p.alertId = alert.alertId;
        p.rationale = plan.get().rationale();
        p.risks = new ArrayList<>(plan.get().risks());
        p.state = PENDING;
        p.version = 0;
        p.createdAt = now.toString();
        p.expiresAt = now.plus(Duration.ofMinutes(config.proposalTtlMinutes())).toString();
        if (store.insertIfNoActive(p).isPresent())
            ControlAudit.proposal(p.proposalId, p.zoneId, "-", PENDING, SYSTEM, "origin=POLICY alert=" + alert.alertId);
    }

    /** Actionneur pilotable de la zone : actif, sim-* si CONTROL_SIMULATED_ONLY, TD avec setMode et setTargetTemperature. */
    Optional<Device> actuator(String zoneId) {
        return env.devicesInZone(zoneId).stream()
                .filter(d -> Device.ACTIVE.equals(d.status))
                .filter(d -> !config.simulatedOnly() || simulated(d.deviceId))
                .filter(d -> PolicyEngine.supportsClimateControl(env.actions(d.deviceId)))
                .min(Comparator.comparing(d -> d.deviceId));
    }

    static boolean simulated(String deviceId) {
        return deviceId != null && deviceId.startsWith("sim-");
    }

    // =============================================================================================
    // Demande de l'assistant (outil MCP requestClimateAction)
    // =============================================================================================

    /**
     * Demande de l'assistant au nom d'un utilisateur de la zone. Le modele ne fournit qu'une intention
     * (auto, cool, heat) et un motif libre : la consigne est toujours calculee et bornee par
     * {@link PolicyEngine#plan} a partir de la derniere mesure fraiche et du seuil. Le resultat est au plus
     * une proposition PENDING d'origine AGENT ; rien n'est approuve ni mis en file par cette voie.
     */
    public AgentActionResult requestByAgent(AgentActionRequest request) {
        if (request == null) throw ApiException.badRequest("Corps JSON obligatoire");
        String zoneId = request.zoneId;
        if (zoneId == null || !ID.matcher(zoneId).matches()) throw ApiException.badRequest("zoneId invalide");
        String goal = request.goal == null ? AgentActionRequest.GOAL_AUTO : request.goal;
        if (!GOALS.contains(goal)) throw ApiException.badRequest("goal doit valoir auto, cool ou heat");
        String reason = request.reason == null ? "" : ControlAudit.clean(request.reason.strip(), MAX_REASON);
        if (reason.isBlank()) throw ApiException.badRequest("reason est obligatoire (1 a 300 caracteres)");
        String by = request.requestedBy;
        checkActor(by);
        Instant now = clock.get();

        ZoneThreshold threshold = env.threshold(zoneId, TEMPERATURE)
                .orElseThrow(() -> ApiException.notActionable("Aucun seuil de temperature pour la zone"));
        Optional<Measurement> latest = env.latest(zoneId, TEMPERATURE, now.minus(FRESHNESS), now);
        if (latest.isEmpty() || latest.get().value == null)
            throw ApiException.notActionable("Donnees perimees : aucune mesure de temperature de moins de 15 min");
        double value = latest.get().value;
        Device device = actuator(zoneId).orElseThrow(() -> ApiException.notActionable(NO_ACTUATOR));

        Optional<PolicyEngine.Plan> plan = PolicyEngine.plan(value, threshold, env.actions(device.deviceId), config);
        if (plan.isEmpty()) {
            boolean inRange = value >= threshold.min && value <= threshold.max;
            return new AgentActionResult(AgentActionResult.NOT_NEEDED, inRange
                    ? "Température de " + PolicyEngine.fmt(value) + " °C dans la plage [" + PolicyEngine.fmt(threshold.min)
                      + " ; " + PolicyEngine.fmt(threshold.max) + "] °C : aucune action justifiée."
                    : "Aucune consigne possible dans les bornes de sécurité : aucune proposition créée.", null);
        }
        String mode = String.valueOf(plan.get().parameters().get(PolicyEngine.MODE));
        if (!AgentActionRequest.GOAL_AUTO.equals(goal) && !goal.equals(mode)) {
            return new AgentActionResult(AgentActionResult.NOT_NEEDED, "L'objectif « " + goal + " » contredit la mesure ("
                    + PolicyEngine.fmt(value) + " °C, plage [" + PolicyEngine.fmt(threshold.min) + " ; "
                    + PolicyEngine.fmt(threshold.max) + "] °C) : aucune proposition créée.", null);
        }
        String alertId = env.activeOutOfRange(zoneId, TEMPERATURE).map(a -> a.alertId).orElse(null);

        Optional<ActionProposal> active = store.findActive(zoneId, device.deviceId, CLIMATE_SET_TARGET);
        if (active.isPresent()) {
            ActionProposal p = expireIfDue(active.get(), now);
            if (ProposalStates.active(p.state)) return existingOrUpdated(p, plan.get(), reason, by, alertId);
        }

        ActionProposal p = new ActionProposal();
        p.proposalId = UUID.randomUUID().toString();
        p.zoneId = zoneId;
        p.deviceId = device.deviceId;
        p.actionType = CLIMATE_SET_TARGET;
        p.parameters = plan.get().parameters();
        p.origin = ORIGIN_AGENT;
        p.requestedBy = by;
        p.requestReason = reason;
        p.alertId = alertId;
        p.rationale = plan.get().rationale();
        p.risks = new ArrayList<>(plan.get().risks());
        p.state = PENDING;
        p.version = 0;
        p.createdAt = now.toString();
        p.expiresAt = now.plus(Duration.ofMinutes(config.proposalTtlMinutes())).toString();
        Optional<ActionProposal> inserted = store.insertIfNoActive(p);
        if (inserted.isEmpty()) {
            // Une autre proposition active est apparue entre la lecture et l'insertion.
            return store.findActive(zoneId, device.deviceId, CLIMATE_SET_TARGET)
                    .map(x -> new AgentActionResult(AgentActionResult.EXISTING, existingMessage(x), x))
                    .orElseThrow(() -> ApiException.conflict("Proposition concurrente : reessayez"));
        }
        ControlAudit.proposal(p.proposalId, p.zoneId, "-", PENDING, by, "origin=AGENT goal=" + goal
                + (alertId == null ? "" : " alert=" + alertId));
        return new AgentActionResult(AgentActionResult.CREATED, CREATED_MESSAGE, inserted.get());
    }

    /**
     * Une proposition active existe deja pour l'actionneur. Une proposition AGENT encore PENDING et sans
     * decision est recalculee ; toute autre (POLICY, ou deja decidee, ou en cours) reste telle quelle.
     */
    private AgentActionResult existingOrUpdated(ActionProposal p, PolicyEngine.Plan plan, String reason, String by,
                                                String alertId) {
        if (PENDING.equals(p.state) && p.decisions.isEmpty() && ORIGIN_AGENT.equals(p.origin)) {
            long version = p.version;
            p.parameters = plan.parameters();
            p.rationale = plan.rationale();
            p.risks = new ArrayList<>(plan.risks());
            // Le motif reste celui du demandeur initial ; seul ce demandeur peut le remplacer.
            if (by.equals(p.requestedBy)) p.requestReason = reason;
            if (alertId != null) p.alertId = alertId;
            Optional<ActionProposal> saved = store.replace(p, PENDING, version);
            if (saved.isPresent())
                return new AgentActionResult(AgentActionResult.UPDATED,
                        "Proposition mise à jour, toujours en attente de validation humaine.", saved.get());
            p = store.find(p.proposalId).orElse(p);
        }
        return new AgentActionResult(AgentActionResult.EXISTING, existingMessage(p), p);
    }

    private static String existingMessage(ActionProposal p) {
        return PENDING.equals(p.state)
                ? "Une proposition attend déjà une décision humaine pour cet actionneur : aucune nouvelle proposition."
                : "Une action est déjà en cours pour cet actionneur (état " + p.state + ") : aucune nouvelle proposition.";
    }

    /**
     * Explication de l'agent pour le decideur : texte et sources seulement, jamais l'etat ni les parametres.
     * Ecrite par compare-and-set ; une decision humaine concurrente reste prioritaire (elle est rejouee
     * automatiquement, voir {@link #approve}).
     */
    public ActionProposal saveExplanation(String proposalId, ProposalExplanation explanation) {
        String text = explanation == null || explanation.text == null ? "" : explanation.text.strip();
        if (text.isEmpty() || text.length() > MAX_EXPLANATION)
            throw ApiException.badRequest("text est obligatoire (1 a " + MAX_EXPLANATION + " caracteres)");
        List<String> sources = new ArrayList<>();
        if (explanation.sources != null) {
            for (String source : explanation.sources) {
                if (source == null || source.isBlank()) continue;
                String cleaned = ControlAudit.clean(source.strip(), 200);
                if (!sources.contains(cleaned)) sources.add(cleaned);
                if (sources.size() == MAX_SOURCES) break;
            }
        }
        for (int attempt = 0; attempt < DECISION_ATTEMPTS; attempt++) {
            ActionProposal p = require(proposalId);
            String state = p.state;
            long version = p.version;
            p.agentExplanation = text;
            p.sources = sources;
            p.explainedAt = clock.get().toString();
            p.explanationRunId = explanation.runId != null && ID.matcher(explanation.runId).matches() ? explanation.runId : null;
            Optional<ActionProposal> saved = store.replace(p, state, version);
            if (saved.isPresent()) return saved.get();
        }
        throw ApiException.conflict("Proposition modifiee pendant l'enregistrement de l'explication");
    }

    // =============================================================================================
    // Lecture
    // =============================================================================================

    public List<ActionProposal> list(String zoneId, String state) {
        if (state != null && !ProposalStates.ALL.contains(state))
            throw ApiException.badRequest("state inconnu : " + ControlAudit.clean(state, 20));
        return store.list(zoneId, state, MAX_LIST);
    }

    /** Detail : la proposition, son journal de decisions et ses commandes. */
    public ActionProposal get(String proposalId) {
        ActionProposal p = require(proposalId);
        p.commands = store.commandsOf(p.proposalId);
        return p;
    }

    private ActionProposal require(String proposalId) {
        if (proposalId == null || !ID.matcher(proposalId).matches()) throw ApiException.badRequest("proposalId invalide");
        return store.find(proposalId).orElseThrow(() -> ApiException.notFound("Proposition inconnue : " + proposalId));
    }

    static final int METRICS_LIMIT = 5000;

    /** Indicateurs HITL des propositions creees dans [from, to[ (aucune identite de decideur). */
    public HitlMetrics metrics(Instant from, Instant to) {
        if (from == null || to == null || !from.isBefore(to)) throw ApiException.badRequest("periode invalide : from < to");
        List<ActionProposal> proposals = store.createdBetween(from, to, METRICS_LIMIT + 1);
        HitlMetrics m = new HitlMetrics();
        m.from = from.toString();
        m.to = to.toString();
        m.truncated = proposals.size() > METRICS_LIMIT;
        if (m.truncated) proposals = proposals.subList(0, METRICS_LIMIT);
        m.proposals = proposals.size();
        int approved = 0, modified = 0, rejected = 0;
        List<Long> delays = new ArrayList<>();
        Map<String, Integer> reasons = new HashMap<>();
        for (ActionProposal p : proposals) {
            m.byOrigin.merge(p.origin == null ? "?" : p.origin, 1, Integer::sum);
            m.byState.merge(p.state == null ? "?" : p.state, 1, Integer::sum);
            if (EXPIRED.equals(p.state)) m.expired++;
            if (BLOCKED.equals(p.state)) m.blocked++;
            ProposalDecision first = null;
            boolean wasModified = false, wasApproved = false, wasRejected = false;
            for (ProposalDecision d : p.decisions) {
                if (ProposalDecision.SYSTEM.equals(d.decision)) continue;
                if (first == null) first = d;
                if (ProposalDecision.MODIFY_APPROVE.equals(d.decision)) wasModified = true;
                if (ProposalDecision.APPROVE.equals(d.decision) || ProposalDecision.MODIFY_APPROVE.equals(d.decision))
                    wasApproved = true;
                if (ProposalDecision.REJECT.equals(d.decision)) {
                    wasRejected = true;
                    if (d.reason != null) reasons.merge(ControlAudit.clean(d.reason.strip(), 80), 1, Integer::sum);
                }
            }
            if (first == null) continue;
            m.decided++;
            if (wasRejected) rejected++;
            else if (wasApproved) approved++;
            if (wasModified && !wasRejected) modified++;
            try {
                delays.add(Math.max(0, Duration.between(Instant.parse(p.createdAt), Instant.parse(first.at)).toSeconds()));
            } catch (RuntimeException ignored) {
                // date illisible : la proposition n'entre pas dans le delai median
            }
        }
        if (m.decided > 0) {
            m.approvalRate = ratio(approved, m.decided);
            m.modificationRate = ratio(modified, m.decided);
            m.rejectionRate = ratio(rejected, m.decided);
        }
        if (!delays.isEmpty()) {
            delays.sort(Long::compare);
            int n = delays.size();
            m.medianDecisionSeconds = n % 2 == 1 ? delays.get(n / 2) : (delays.get(n / 2 - 1) + delays.get(n / 2)) / 2;
        }
        reasons.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
                .limit(10).forEach(e -> m.rejectionReasons.add(new HitlMetrics.ReasonCount(e.getKey(), e.getValue())));
        return m;
    }

    private static double ratio(int part, int total) {
        return Math.round(part * 10_000.0 / total) / 10_000.0;
    }

    // =============================================================================================
    // Decisions humaines
    // =============================================================================================

    /**
     * Approbation (eventuellement avec parametres modifies, toujours re-bornes) par un ADMIN de la zone,
     * controle fait par l'API. Re-validation immediate : QUEUED avec ses commandes, ou BLOCKED (409).
     */
    public ActionProposal approve(String proposalId, ProposalDecisionRequest request) {
        for (int attempt = 1; ; attempt++) {
            try {
                return approveOnce(proposalId, request);
            } catch (RetryDecision retry) {
                if (attempt >= DECISION_ATTEMPTS) throw ApiException.conflict("Decision concurrente : reessayez");
            }
        }
    }

    private ActionProposal approveOnce(String proposalId, ProposalDecisionRequest request) {
        String by = actor(request);
        String key = idempotencyKey(request, true);
        Instant now = clock.get();
        ActionProposal p = require(proposalId);

        Optional<ActionProposal> replay = replay(p, by, key, true);
        if (replay.isPresent()) return replay.get();
        p = expireIfDue(p, now);
        if (EXPIRED.equals(p.state)) throw ApiException.expired("Proposition expiree : elle ne peut plus etre executee");
        if (!PENDING.equals(p.state)) throw ApiException.conflict("Proposition dans l'etat " + p.state);

        ZoneThreshold threshold = env.threshold(p.zoneId, TEMPERATURE)
                .orElseThrow(() -> ApiException.conflict("Aucun seuil de temperature pour la zone"));
        Map<String, Object> params = PolicyEngine.bounded(request == null ? null : request.parameters, p.parameters,
                threshold, env.actions(p.deviceId), config);
        boolean modified = request != null && request.parameters != null && !sameParameters(params, p.parameters);

        ProposalDecision decision = decision(by, modified ? ProposalDecision.MODIFY_APPROVE : ProposalDecision.APPROVE,
                modified ? params : null, null, now, key);
        int decisionsBefore = p.decisions.size();

        if (config.requireTwoApprovers()) {
            if (by.equals(p.requestedBy))
                throw ApiException.accessDenied("Le demandeur ne peut pas approuver sa propre demande");
            List<String> approvers = approversSinceLastChange(p);
            if (!modified && approvers.contains(by))
                throw ApiException.conflict("Cet administrateur a deja approuve : un second ADMIN doit approuver");
            if (modified || approvers.isEmpty()) {
                // Premiere approbation (ou parametres changes : les approbations precedentes ne valent plus).
                long version = p.version;
                p.parameters = params;
                decision.state = PENDING;
                p.decisions.add(decision);
                Optional<ActionProposal> first = store.replace(p, PENDING, version);
                if (first.isEmpty()) return lost(proposalId, decisionsBefore, by, key, true);
                ActionProposal saved = first.get();
                ControlAudit.proposal(saved.proposalId, saved.zoneId, PENDING, PENDING, by,
                        (modified ? "modify+approve" : "approve") + " 1/2");
                return saved;
            }
        }

        long version = p.version;
        p.parameters = params;
        p.state = APPROVED;
        decision.state = APPROVED;
        p.decisions.add(decision);
        Optional<ActionProposal> approvedOpt = store.replace(p, PENDING, version);
        if (approvedOpt.isEmpty()) {
            // Une autre decision est passee entre la lecture et l'ecriture : une seule gagne.
            return lost(proposalId, decisionsBefore, by, key, true);
        }
        ActionProposal approved = approvedOpt.get();
        ControlAudit.proposal(approved.proposalId, approved.zoneId, PENDING, APPROVED, by, modified ? "modify+approve" : "approve");

        String reason = revalidate(approved, now);
        if (reason != null) {
            String why = reason;
            transition(approved, BLOCKED, SYSTEM, ProposalDecision.SYSTEM, why, now, q -> q.executionResult = why);
            throw ApiException.blocked(why);
        }
        return enqueue(approved, now);
    }

    /** Rejet par un ADMIN de la zone, raison obligatoire (1 a 500 caracteres). */
    public ActionProposal reject(String proposalId, ProposalDecisionRequest request) {
        for (int attempt = 1; ; attempt++) {
            try {
                return rejectOnce(proposalId, request);
            } catch (RetryDecision retry) {
                if (attempt >= DECISION_ATTEMPTS) throw ApiException.conflict("Decision concurrente : reessayez");
            }
        }
    }

    private ActionProposal rejectOnce(String proposalId, ProposalDecisionRequest request) {
        String by = actor(request);
        String key = idempotencyKey(request, false);
        String reason = request == null || request.reason == null ? "" : request.reason.strip();
        if (reason.isEmpty() || reason.length() > 500)
            throw ApiException.badRequest("reason est obligatoire (1 a 500 caracteres)");
        Instant now = clock.get();
        ActionProposal p = require(proposalId);
        if (key != null) {
            Optional<ActionProposal> replay = replay(p, by, key, false);
            if (replay.isPresent()) return replay.get();
        }
        p = expireIfDue(p, now);
        if (EXPIRED.equals(p.state)) throw ApiException.expired("Proposition expiree : elle ne peut plus etre executee");
        if (!PENDING.equals(p.state)) throw ApiException.conflict("Proposition dans l'etat " + p.state);
        long version = p.version;
        int decisionsBefore = p.decisions.size();
        p.state = REJECTED;
        p.executionResult = "rejetée : " + reason;
        ProposalDecision d = decision(by, ProposalDecision.REJECT, null, reason, now, key);
        d.state = REJECTED;
        p.decisions.add(d);
        Optional<ActionProposal> rejected = store.replace(p, PENDING, version);
        if (rejected.isEmpty()) return lost(proposalId, decisionsBefore, by, key, false);
        ActionProposal saved = rejected.get();
        ControlAudit.proposal(saved.proposalId, saved.zoneId, PENDING, REJECTED, by, reason);
        return saved;
    }

    private Optional<ActionProposal> replay(ActionProposal p, String by, String key, boolean approval) {
        if (key == null) return Optional.empty();
        for (ProposalDecision d : p.decisions) {
            if (!key.equals(d.idempotencyKey) || !by.equals(d.by)) continue;
            boolean wasApproval = ProposalDecision.APPROVE.equals(d.decision) || ProposalDecision.MODIFY_APPROVE.equals(d.decision);
            if (wasApproval != approval) throw ApiException.idempotencyConflict("Idempotency-Key deja utilisee pour une autre decision");
            if (BLOCKED.equals(p.state)) throw ApiException.blocked(p.executionResult);
            return Optional.of(p);
        }
        return Optional.empty();
    }

    /** Compare-and-set perdu : la proposition a change entre la lecture et l'ecriture. */
    private static final class RetryDecision extends RuntimeException {
        RetryDecision() {
            super(null, null, false, false);
        }
    }

    /**
     * Apres un compare-and-set perdu : rejeu idempotent si cette decision est deja enregistree ; nouvelle
     * tentative si la proposition est toujours PENDING sans nouvelle decision (seule une explication ou un
     * recalcul de la politique est passe entre-temps) ; sinon 409, une seule decision gagne.
     */
    private ActionProposal lost(String proposalId, int decisionsBefore, String by, String key, boolean approval) {
        ActionProposal current = require(proposalId);
        Optional<ActionProposal> replay = replay(current, by, key, approval);
        if (replay.isPresent()) return replay.get();
        if (PENDING.equals(current.state) && current.decisions.size() == decisionsBefore) throw new RetryDecision();
        throw ApiException.conflict("Decision concurrente : la proposition a deja change d'etat");
    }

    private static List<String> approversSinceLastChange(ActionProposal p) {
        List<String> approvers = new ArrayList<>();
        for (ProposalDecision d : p.decisions) {
            if (ProposalDecision.MODIFY_APPROVE.equals(d.decision)) approvers.clear();
            if (ProposalDecision.APPROVE.equals(d.decision) || ProposalDecision.MODIFY_APPROVE.equals(d.decision))
                approvers.add(d.by);
        }
        return approvers;
    }

    static boolean sameParameters(Map<String, Object> a, Map<String, Object> b) {
        return Objects.equals(normalize(a), normalize(b));
    }

    private static Map<String, Object> normalize(Map<String, Object> m) {
        Map<String, Object> out = new HashMap<>();
        if (m != null) m.forEach((k, v) -> out.put(k, v instanceof Number n ? (Object) n.doubleValue() : v));
        return out;
    }

    private static String actor(ProposalDecisionRequest request) {
        String by = request == null ? null : request.by;
        if (by == null || by.isBlank() || by.length() > 128) throw ApiException.badRequest("by est obligatoire");
        return by;
    }

    private static String idempotencyKey(ProposalDecisionRequest request, boolean required) {
        String key = request == null || request.idempotencyKey == null ? null : request.idempotencyKey.strip();
        if (key == null || key.isEmpty()) {
            if (required) throw ApiException.badRequest("En-tete Idempotency-Key obligatoire");
            return null;
        }
        if (!IDEMPOTENCY_KEY.matcher(key).matches()) throw ApiException.badRequest("Idempotency-Key invalide");
        return key;
    }

    private static ProposalDecision decision(String by, String kind, Map<String, Object> params, String reason,
                                             Instant at, String key) {
        ProposalDecision d = new ProposalDecision();
        d.by = by;
        d.role = SYSTEM.equals(by) ? SYSTEM : "ADMIN";
        d.decision = kind;
        d.parameters = params == null ? null : new LinkedHashMap<>(params);
        d.reason = reason;
        d.at = at.toString();
        d.idempotencyKey = key;
        return d;
    }

    // =============================================================================================
    // Re-validation et mise en file
    // =============================================================================================

    /**
     * Re-validation au moment de l'approbation. Rend la raison du blocage, ou null si tout est valide :
     * controle actif, zone non arretee, actionneur simule actif et en ligne declarant les actions, parametres
     * dans les bornes politique + TD, donnees fraiches, alerte ouverte et condition encore vraie, aucune
     * autre commande active pour l'appareil.
     */
    String revalidate(ActionProposal p, Instant now) {
        if (!config.enabled()) return "contrôle désactivé (CONTROL_ENABLED=false)";
        if (store.zoneControl(p.zoneId).stopped) return "zone arrêtée par l'arrêt d'urgence";
        if (config.simulatedOnly() && !simulated(p.deviceId))
            return "seuls les actionneurs simulés (sim-*) sont pilotables (CONTROL_SIMULATED_ONLY=true)";
        Optional<Device> device = env.device(p.deviceId);
        if (device.isEmpty() || !Device.ACTIVE.equals(device.get().status)) return "appareil non actif";
        if (!p.zoneId.equals(device.get().zoneId)) return "appareil hors de la zone de la proposition";
        Optional<DevicePresence> presence = store.presence(p.deviceId);
        if (presence.isEmpty() || !DevicePresence.ONLINE.equals(presence.get().status)) return "appareil hors ligne";
        Map<String, ActionSpec> actions = env.actions(p.deviceId);
        if (!PolicyEngine.supportsClimateControl(actions))
            return "la TD de l'appareil ne déclare pas setMode et setTargetTemperature";
        Optional<ZoneThreshold> threshold = env.threshold(p.zoneId, TEMPERATURE);
        if (threshold.isEmpty()) return "aucun seuil de température pour la zone";
        try {
            PolicyEngine.bounded(null, p.parameters, threshold.get(), actions, config);
        } catch (ApiException e) {
            return "paramètres hors bornes : " + e.getMessage();
        }
        Optional<Measurement> latest = env.latest(p.zoneId, TEMPERATURE, now.minus(FRESHNESS), now);
        if (latest.isEmpty() || latest.get().value == null) return "données périmées (aucune mesure de moins de 15 min)";
        if (p.alertId != null) {
            Optional<Alert> alert = env.alert(p.alertId);
            if (alert.isEmpty() || Alert.RESOLVED.equals(alert.get().state)) return "alerte résolue";
        }
        double value = latest.get().value;
        String mode = String.valueOf(p.parameters.get(PolicyEngine.MODE));
        double target = ((Number) p.parameters.get(PolicyEngine.TARGET)).doubleValue();
        if ("cool".equals(mode) && !(value > target)) return "condition disparue : la température n'est plus au-dessus de la consigne";
        if ("heat".equals(mode) && !(value < target)) return "condition disparue : la température n'est plus en dessous de la consigne";
        boolean busy = store.commandsInStates(Set.of(ControlCommand.QUEUED, ControlCommand.DISPATCHED), MAX_LIST).stream()
                .anyMatch(c -> c.deviceId.equals(p.deviceId) && !c.proposalId.equals(p.proposalId));
        if (busy) return "une autre commande est en cours pour cet appareil";
        return null;
    }

    /** APPROVED -> QUEUED avec deux commandes ordonnees : setMode puis setTargetTemperature (decision D5). */
    private ActionProposal enqueue(ActionProposal approved, Instant now) {
        List<ControlCommand> commands = List.of(
                command(approved, 1, PolicyEngine.SET_MODE, approved.parameters.get(PolicyEngine.MODE), now),
                command(approved, 2, PolicyEngine.SET_TARGET,
                        ((Number) approved.parameters.get(PolicyEngine.TARGET)).doubleValue(), now));
        store.insertCommands(commands);
        long version = approved.version;
        approved.state = QUEUED;
        approved.commandIds = new ArrayList<>(commands.stream().map(c -> c.commandId).toList());
        approved.decisions.add(systemEntry("re-validation réussie, commandes en file", QUEUED, now));
        Optional<ActionProposal> queued = store.replace(approved, APPROVED, version);
        if (queued.isEmpty()) {
            for (ControlCommand c : commands) cancelCommand(c, "proposition modifiée pendant la mise en file");
            throw ApiException.conflict("Proposition modifiee pendant la mise en file");
        }
        ControlAudit.proposal(approved.proposalId, approved.zoneId, APPROVED, QUEUED, SYSTEM,
                "commands=" + String.join(",", approved.commandIds));
        return queued.get();
    }

    private ControlCommand command(ActionProposal p, int seq, String action, Object input, Instant now) {
        ControlCommand c = new ControlCommand();
        c.commandId = UUID.randomUUID().toString();
        c.proposalId = p.proposalId;
        c.deviceId = p.deviceId;
        c.zoneId = p.zoneId;
        c.action = action;
        c.input = input;
        c.seq = seq;
        c.state = ControlCommand.QUEUED;
        c.version = 0;
        c.issuedAt = now.toString();
        c.expiresAt = now.plus(COMMAND_TTL).toString();
        return c;
    }

    // =============================================================================================
    // Arret d'urgence
    // =============================================================================================

    public ZoneControl zoneControl(String zoneId) {
        ZoneControl z = store.zoneControl(zoneId);
        z.globallyDisabled = !config.enabled();
        return z;
    }

    /** Arret : plus rien n'est mis en file ni envoye ; les commandes encore en file sont annulees. */
    public ZoneControl stop(String zoneId, String by) {
        checkActor(by);
        Instant now = clock.get();
        ZoneControl z = store.setStopped(zoneId, true, by, now);
        ControlAudit.zone(zoneId, true, by);
        for (ControlCommand c : store.commandsInStates(Set.of(ControlCommand.QUEUED), MAX_LIST)) {
            if (!zoneId.equals(c.zoneId)) continue;
            if (cancelCommand(c, "arrêt d'urgence")) failProposal(c.proposalId, "arrêt d'urgence de la zone", now);
        }
        z.globallyDisabled = !config.enabled();
        return z;
    }

    public ZoneControl resume(String zoneId, String by) {
        checkActor(by);
        ZoneControl z = store.setStopped(zoneId, false, by, clock.get());
        ControlAudit.zone(zoneId, false, by);
        z.globallyDisabled = !config.enabled();
        return z;
    }

    private static void checkActor(String by) {
        if (by == null || by.isBlank() || by.length() > 128) throw ApiException.badRequest("by est obligatoire");
    }

    // =============================================================================================
    // Pont Node-RED : file sortante, envoi, acquittements, presence
    // =============================================================================================

    /**
     * Commandes a publier : QUEUED, non expirees, zone non arretee, controle actif, et seulement apres
     * l'acquittement DONE de la commande precedente de la meme proposition.
     */
    public List<ControlCommand> pendingCommands() {
        if (!config.enabled()) return List.of();
        Instant now = clock.get();
        Set<String> stopped = store.stoppedZones();
        List<ControlCommand> out = new ArrayList<>();
        for (ControlCommand c : store.commandsInStates(Set.of(ControlCommand.QUEUED), MAX_LIST)) {
            if (stopped.contains(c.zoneId) || !now.isBefore(Instant.parse(c.expiresAt))) continue;
            if (config.simulatedOnly() && !simulated(c.deviceId)) continue;
            if (c.seq > 1) {
                boolean previousDone = store.commandsOf(c.proposalId).stream()
                        .filter(o -> o.seq < c.seq).allMatch(o -> ControlCommand.DONE.equals(o.state));
                if (!previousDone) continue;
            }
            out.add(c);
            if (out.size() >= MAX_PENDING) break;
        }
        return out;
    }

    /**
     * Le pont a publie la commande : QUEUED -> DISPATCHED, et la proposition passe EXECUTING. Idempotent si la
     * commande est deja DISPATCHED ou DONE (l'actionneur peut acquitter avant ce rappel) ; 409 si elle est
     * annulee, expiree ou refusee.
     */
    public ControlCommand dispatched(String commandId) {
        ControlCommand c = requireCommand(commandId);
        if (ControlCommand.DISPATCHED.equals(c.state) || ControlCommand.DONE.equals(c.state)) return c;
        if (!ControlCommand.QUEUED.equals(c.state)) throw ApiException.conflict("Commande dans l'etat " + c.state);
        Instant now = clock.get();
        long version = c.version;
        c.state = ControlCommand.DISPATCHED;
        c.dispatchedAt = now.toString();
        ControlCommand saved = store.replaceCommand(c, ControlCommand.QUEUED, version)
                .orElseThrow(() -> ApiException.conflict("Commande modifiee entre-temps"));
        ControlAudit.command(saved.commandId, saved.deviceId, ControlCommand.QUEUED, ControlCommand.DISPATCHED, null);
        startExecution(saved.proposalId, now);
        return saved;
    }

    /**
     * Acquittement de l'actionneur. 404 commande inconnue ; 409 appareil ou zone incoherents, commande expiree
     * ou deja terminee avec un autre statut. Un doublon exact est accepte sans effet (QoS 1 = au moins une fois).
     */
    public ControlCommand ack(String commandId, CommandAck ack) {
        ControlCommand c = requireCommand(commandId);
        if (ack == null || ack.status == null
                || !Set.of(CommandAck.ACCEPTED, CommandAck.REJECTED, CommandAck.DONE).contains(ack.status))
            throw ApiException.badRequest("status doit valoir ACCEPTED, REJECTED ou DONE");
        if (!c.deviceId.equals(ack.deviceId) || !c.zoneId.equals(ack.zoneId))
            throw ApiException.conflict("Acquittement d'un autre appareil ou d'une autre zone");
        Instant now = clock.get();
        store.savePresence(new DevicePresence(c.deviceId, c.zoneId, DevicePresence.ONLINE, now.toString()));

        Set<String> finished = Set.of(ControlCommand.DONE, ControlCommand.REJECTED, ControlCommand.EXPIRED, ControlCommand.CANCELLED);
        if (finished.contains(c.state)) {
            if (ack.status.equals(c.ackStatus) && !ControlCommand.EXPIRED.equals(c.state)
                    && !ControlCommand.CANCELLED.equals(c.state)) return c;
            throw ApiException.conflict("Commande deja terminee (" + c.state + ")");
        }
        if (!now.isBefore(Instant.parse(c.expiresAt))) {
            expireCommand(c, now);
            throw ApiException.expired("Commande expiree");
        }
        String from = c.state;
        long version = c.version;
        c.ackStatus = ack.status;
        c.ackReason = ack.reason == null ? null : ControlAudit.clean(ack.reason, 500);
        c.ackAt = now.toString();
        if (ControlCommand.QUEUED.equals(c.state) && c.dispatchedAt == null) c.dispatchedAt = now.toString();
        switch (ack.status) {
            case CommandAck.ACCEPTED -> c.state = ControlCommand.DISPATCHED;
            case CommandAck.REJECTED -> c.state = ControlCommand.REJECTED;
            default -> {
                c.state = ControlCommand.DONE;
                c.appliedAt = ack.appliedAt;
            }
        }
        ControlCommand saved = store.replaceCommand(c, from, version)
                .orElseThrow(() -> ApiException.conflict("Commande modifiee entre-temps"));
        ControlAudit.command(saved.commandId, saved.deviceId, from, saved.state, saved.ackReason);
        startExecution(saved.proposalId, now);
        if (ControlCommand.REJECTED.equals(saved.state)) {
            cancelRemaining(saved.proposalId, "commande précédente refusée");
            failProposal(saved.proposalId, "refusée par l'appareil : " + (saved.ackReason == null ? "sans raison" : saved.ackReason), now);
        } else if (ControlCommand.DONE.equals(saved.state)) {
            completeIfAllDone(saved.proposalId, now);
        }
        return saved;
    }

    /** Statut relaye depuis museum/v1/{zone}/{device}/status : seul un appareil connu est enregistre. */
    public void presence(String deviceId, DevicePresence presence) {
        if (presence == null || !Set.of(DevicePresence.ONLINE, DevicePresence.OFFLINE).contains(presence.status))
            throw ApiException.badRequest("status doit valoir online ou offline");
        Device device = env.device(deviceId).orElseThrow(() -> ApiException.notFound("Appareil inconnu : " + deviceId));
        if (presence.zoneId == null || !presence.zoneId.equals(device.zoneId))
            throw ApiException.conflict("Zone incoherente avec l'appareil");
        store.savePresence(new DevicePresence(deviceId, device.zoneId, presence.status, clock.get().toString()));
    }

    private ControlCommand requireCommand(String commandId) {
        if (commandId == null || !ID.matcher(commandId).matches()) throw ApiException.badRequest("commandId invalide");
        return store.findCommand(commandId).orElseThrow(() -> ApiException.notFound("Commande inconnue : " + commandId));
    }

    private void startExecution(String proposalId, Instant now) {
        store.find(proposalId).filter(p -> QUEUED.equals(p.state))
                .ifPresent(p -> transition(p, EXECUTING, SYSTEM, ProposalDecision.SYSTEM, "commande envoyée", now, q -> { }));
    }

    /** Tous les acquittements DONE recus : la proposition attend la verification de l'effet (reste EXECUTING). */
    private void completeIfAllDone(String proposalId, Instant now) {
        List<ControlCommand> commands = store.commandsOf(proposalId);
        if (commands.isEmpty() || !commands.stream().allMatch(c -> ControlCommand.DONE.equals(c.state))) return;
        Optional<ActionProposal> current = store.find(proposalId);
        if (current.isEmpty() || !EXECUTING.equals(current.get().state) || current.get().executedAt != null) return;
        ActionProposal p = current.get();
        long version = p.version;
        p.executedAt = now.toString();
        p.baselineValue = env.latest(p.zoneId, TEMPERATURE, now.minus(FRESHNESS), now).map(m -> m.value).orElse(null);
        p.decisions.add(systemEntry("acquittements DONE reçus, vérification de l'effet en cours", EXECUTING, now));
        store.replace(p, EXECUTING, version);
    }

    // =============================================================================================
    // Tache periodique : expiration, delais, verification de l'effet
    // =============================================================================================

    /** Appelee periodiquement (ControlScheduler) ; chaque etape est independante et ne leve jamais. */
    public void tick() {
        Instant now = clock.get();
        safely("expiration des propositions", () -> expireProposals(now));
        safely("delais des commandes", () -> expireCommands(now));
        safely("verification de l'effet", () -> verifyEffects(now));
    }

    private void safely(String step, Runnable r) {
        try {
            r.run();
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "Controle HITL : echec de l'etape " + step + " (" + e.getClass().getSimpleName() + ")");
        }
    }

    void expireProposals(Instant now) {
        for (ActionProposal p : store.findByStates(Set.of(PENDING, APPROVED), MAX_LIST)) {
            if (PENDING.equals(p.state)) {
                expireIfDue(p, now);
            } else {
                Instant last = p.decisions.isEmpty() ? Instant.parse(p.createdAt)
                        : Instant.parse(p.decisions.get(p.decisions.size() - 1).at);
                if (now.isAfter(last.plus(APPROVAL_STALL))) {
                    transition(p, BLOCKED, SYSTEM, ProposalDecision.SYSTEM, "approbation interrompue avant la mise en file", now,
                            q -> q.executionResult = "approbation interrompue avant la mise en file");
                }
            }
        }
    }

    void expireCommands(Instant now) {
        for (ControlCommand c : store.commandsInStates(Set.of(ControlCommand.QUEUED, ControlCommand.DISPATCHED), MAX_LIST)) {
            if (!now.isBefore(Instant.parse(c.expiresAt))) expireCommand(c, now);
        }
    }

    private void expireCommand(ControlCommand c, Instant now) {
        String from = c.state;
        long version = c.version;
        c.state = ControlCommand.EXPIRED;
        if (store.replaceCommand(c, from, version).isPresent()) {
            ControlAudit.command(c.commandId, c.deviceId, from, ControlCommand.EXPIRED, "délai dépassé");
            cancelRemaining(c.proposalId, "commande précédente expirée");
            failProposal(c.proposalId, "délai d'exécution dépassé", now);
        }
    }

    /**
     * Effet attendu : refroidir fait baisser la temperature, chauffer la fait monter, d'au moins 0,2 °C
     * depuis la valeur de depart, ou la mesure revient dans la plage. Sinon FAILED « effet non observé »
     * a la fin de la fenetre (aucun nouvel essai automatique ; l'alerte reste ouverte).
     */
    void verifyEffects(Instant now) {
        for (ActionProposal p : store.findByStates(Set.of(EXECUTING), MAX_LIST)) {
            if (p.executedAt == null) continue;
            Instant executedAt = Instant.parse(p.executedAt);
            Optional<Measurement> after = env.latest(p.zoneId, TEMPERATURE, executedAt, now);
            Optional<ZoneThreshold> threshold = env.threshold(p.zoneId, TEMPERATURE);
            String mode = String.valueOf(p.parameters.get(PolicyEngine.MODE));
            if (after.isPresent() && after.get().value != null && threshold.isPresent()
                    && effectObserved(mode, p.baselineValue, after.get().value, threshold.get())) {
                double value = after.get().value;
                transition(p, DONE, SYSTEM, ProposalDecision.SYSTEM, "effet vérifié", now, q -> {
                    q.verifiedAt = now.toString();
                    q.executionResult = "effet vérifié : " + (q.baselineValue == null ? "?" : PolicyEngine.fmt(q.baselineValue))
                            + " °C -> " + PolicyEngine.fmt(value) + " °C";
                });
            } else if (now.isAfter(executedAt.plus(Duration.ofMinutes(config.effectWindowMinutes())))) {
                transition(p, FAILED, SYSTEM, ProposalDecision.SYSTEM, "effet non observé", now,
                        q -> q.executionResult = "effet non observé");
            }
        }
    }

    static boolean effectObserved(String mode, Double baseline, double value, ZoneThreshold t) {
        if ("cool".equals(mode))
            return value <= t.max || (baseline != null && value <= baseline - EFFECT_MIN_DELTA);
        if ("heat".equals(mode))
            return value >= t.min || (baseline != null && value >= baseline + EFFECT_MIN_DELTA);
        return false;
    }

    // =============================================================================================
    // Outils de transition
    // =============================================================================================

    private ActionProposal expireIfDue(ActionProposal p, Instant now) {
        if (PENDING.equals(p.state) && expired(p, now)) {
            return transition(p, EXPIRED, SYSTEM, ProposalDecision.SYSTEM, "durée de vie écoulée", now,
                    q -> q.executionResult = "expirée sans décision").orElseGet(() -> store.find(p.proposalId).orElse(p));
        }
        return p;
    }

    private static boolean expired(ActionProposal p, Instant now) {
        return p.expiresAt != null && !now.isBefore(Instant.parse(p.expiresAt));
    }

    private void failProposal(String proposalId, String reason, Instant now) {
        store.find(proposalId).ifPresent(p -> {
            if (QUEUED.equals(p.state) || EXECUTING.equals(p.state))
                transition(p, FAILED, SYSTEM, ProposalDecision.SYSTEM, reason, now, q -> q.executionResult = reason);
        });
    }

    private void cancelRemaining(String proposalId, String reason) {
        for (ControlCommand c : store.commandsOf(proposalId)) {
            if (ControlCommand.QUEUED.equals(c.state)) cancelCommand(c, reason);
        }
    }

    private boolean cancelCommand(ControlCommand c, String reason) {
        String from = c.state;
        long version = c.version;
        c.state = ControlCommand.CANCELLED;
        c.ackReason = reason;
        boolean done = store.replaceCommand(c, from, version).isPresent();
        if (done) ControlAudit.command(c.commandId, c.deviceId, from, ControlCommand.CANCELLED, reason);
        return done;
    }

    /** Transition verifiee par la machine a etats puis appliquee par compare-and-set ; empty si perdue. */
    private Optional<ActionProposal> transition(ActionProposal p, String to, String by, String kind, String reason, Instant now,
                                                java.util.function.Consumer<ActionProposal> change) {
        String from = p.state;
        if (!ProposalStates.allowed(from, to))
            throw new IllegalStateException("Transition interdite " + from + " -> " + to);
        long version = p.version;
        p.state = to;
        change.accept(p);
        ProposalDecision d = decision(by, kind, null, reason, now, null);
        d.state = to;
        p.decisions.add(d);
        Optional<ActionProposal> saved = store.replace(p, from, version);
        saved.ifPresent(s -> ControlAudit.proposal(s.proposalId, s.zoneId, from, to, by, reason));
        return saved;
    }

    private static ProposalDecision systemEntry(String reason, String state, Instant now) {
        ProposalDecision d = decision(SYSTEM, ProposalDecision.SYSTEM, null, reason, now, null);
        d.state = state;
        return d;
    }
}
