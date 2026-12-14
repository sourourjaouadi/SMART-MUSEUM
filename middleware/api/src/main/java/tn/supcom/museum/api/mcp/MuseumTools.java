/*
 * Module  : MuseumTools
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-04
 * Version : 1.0
 */
package tn.supcom.museum.api.mcp;

import tn.supcom.museum.api.ai.GuidanceIndex;
import tn.supcom.museum.api.error.ApiException;
import tn.supcom.museum.api.service.ApiAuthorizationService;
import tn.supcom.museum.api.service.InternalServiceClient;
import tn.supcom.museum.core.model.ActionProposal;
import tn.supcom.museum.core.model.AgentActionRequest;
import tn.supcom.museum.core.model.AgentActionResult;
import tn.supcom.museum.core.model.Alert;
import tn.supcom.museum.core.model.Device;
import tn.supcom.museum.core.model.Measurement;
import tn.supcom.museum.core.model.ProposalDecision;
import tn.supcom.museum.core.model.Zone;
import tn.supcom.museum.core.model.ZoneThreshold;
import tn.supcom.museum.core.model.ZoneThresholds;
import tn.supcom.museum.iam.model.AuthenticatedUser;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Outils MCP du musee pour un utilisateur donne (un objet par requete). Tous en LECTURE SEULE sauf
 * {@link #requestClimateAction}, qui demande au plus une proposition PENDING a CORE.
 * Le perimetre est toujours celui de l'utilisateur authentifie : chaque acces a une zone passe par
 * {@link ApiAuthorizationService#requireZone}, quoi que demande le modele.
 *
 * <p>Les textes libres rediges par un modele ou un utilisateur (motif d'une demande, explication de
 * l'agent) ne sont jamais renvoyes par ces outils : un modele ne relit pas ce qu'un autre a ecrit.
 */
public class MuseumTools {
    /** Au-dela, une mesure ou un dernier contact est "ancien". */
    static final Duration FRESH = Duration.ofMinutes(15);
    static final int MAX_ITEMS = 50;
    static final int MAX_HISTORY = 500;
    static final List<String> SUPPORTED_PROPERTIES = List.of("temperature", "humidity", "pressure", "illuminance");
    static final List<String> PROPOSAL_STATES = List.of("PENDING", "APPROVED", "QUEUED", "EXECUTING", "DONE", "FAILED",
            "REJECTED", "EXPIRED", "CANCELLED", "BLOCKED");
    static final int MAX_PROPOSALS = 20;
    static final int MAX_REASON = 300;
    static final String HUMAN_DECISION = "Proposition créée, en attente de validation humaine : seul un administrateur "
            + "peut l'approuver ou la rejeter depuis l'écran Actions. Aucune action n'a été exécutée.";

    private final AuthenticatedUser user;
    private final InternalServiceClient services;
    private final ApiAuthorizationService authorization;
    private final GuidanceIndex guidance;
    private final Clock clock;

    public MuseumTools(AuthenticatedUser user, InternalServiceClient services, ApiAuthorizationService authorization,
                       GuidanceIndex guidance, Clock clock) {
        this.user = user;
        this.services = services;
        this.authorization = authorization;
        this.guidance = guidance;
        this.clock = clock;
    }

    public AuthenticatedUser user() {
        return user;
    }

    /** Zones autorisees (ADMIN : toutes). */
    public Map<String, Object> listMyZones() {
        List<Map<String, Object>> zones = new ArrayList<>();
        for (Zone zone : call(services::zones)) {
            if (!allowed(zone.zoneId)) continue;
            Map<String, Object> z = new LinkedHashMap<>();
            z.put("zoneId", zone.zoneId);
            z.put("name", zone.name);
            if (zone.location != null) z.put("location", zone.location);
            zones.add(z);
        }
        return Map.of("role", user.role(), "zones", zones);
    }

    /** Dernieres mesures d'une zone autorisee, avec leur fraicheur. */
    public Map<String, Object> getLatestMeasurements(String zoneId) {
        requireZone(zoneId);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Measurement m : call(() -> services.latest(zoneId))) {
            if (rows.size() >= MAX_ITEMS) break;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("deviceId", m.deviceId);
            row.put("property", m.property);
            row.put("value", m.value);
            row.put("unit", m.unit);
            row.put("observedAt", m.observedAt);
            row.put("freshness", freshness(m.observedAt));
            row.put("source", m.source);
            row.put("quality", m.quality);
            rows.add(row);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("zoneId", zoneId);
        result.put("checkedAt", Instant.now(clock).toString());
        result.put("measurements", rows);
        if (rows.isEmpty()) result.put("note", "Aucune mesure disponible pour cette zone.");
        return result;
    }

    /** Resume (min, max, moyenne, nombre de points, derniere valeur) de l'historique d'un appareil. */
    public Map<String, Object> getHistoricalMeasurements(String deviceId, String property, String from, String to, int limit) {
        if (!SUPPORTED_PROPERTIES.contains(property))
            throw new McpToolException("INVALID", "property doit être temperature, humidity, pressure ou illuminance.");
        Device device;
        try {
            device = call(() -> services.device(deviceId));
        } catch (McpToolException e) {
            if ("NOT_FOUND".equals(e.outcome()) || "DENIED".equals(e.outcome())) throw notFoundDevice();
            throw e;
        }
        if (device == null) throw notFoundDevice();
        try {
            requireZone(device.zoneId);
        } catch (McpToolException e) {
            throw notFoundDevice();
        }
        String parsedFrom = instant(from, "from"), parsedTo = instant(to, "to");
        int capped = Math.max(1, Math.min(limit, MAX_HISTORY));
        List<Measurement> points = call(() -> services.history(deviceId, property, parsedFrom, parsedTo, capped));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("deviceId", deviceId);
        result.put("zoneId", device.zoneId);
        result.put("property", property);
        result.put("from", parsedFrom);
        result.put("to", parsedTo);
        double min = Double.POSITIVE_INFINITY, max = Double.NEGATIVE_INFINITY, sum = 0;
        int count = 0;
        Measurement last = null;
        for (Measurement m : points) {
            if (m.value == null) continue;
            min = Math.min(min, m.value);
            max = Math.max(max, m.value);
            sum += m.value;
            count++;
            if (last == null || compareTime(m.observedAt, last.observedAt) > 0) last = m;
        }
        result.put("count", count);
        if (count == 0) {
            result.put("note", "Aucune mesure sur cette periode.");
            return result;
        }
        result.put("unit", last.unit);
        result.put("min", round(min));
        result.put("max", round(max));
        result.put("mean", round(sum / count));
        result.put("lastValue", last.value);
        result.put("lastObservedAt", last.observedAt);
        result.put("lastFreshness", freshness(last.observedAt));
        return result;
    }

    /** Appareils des zones autorisees : statut, dernier contact et fraicheur. */
    public Map<String, Object> getDeviceStatus(String zoneId) {
        if (zoneId != null) requireZone(zoneId);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Device d : call(() -> services.devices(null))) {
            if (!allowed(d.zoneId) || (zoneId != null && !zoneId.equals(d.zoneId))) continue;
            if (rows.size() >= MAX_ITEMS) break;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("deviceId", d.deviceId);
            row.put("zoneId", d.zoneId);
            row.put("type", d.type);
            row.put("status", d.status);
            row.put("lastSeenAt", d.lastSeenAt);
            row.put("freshness", freshness(d.lastSeenAt));
            rows.add(row);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("checkedAt", Instant.now(clock).toString());
        result.put("devices", rows);
        return result;
    }

    /** Extraits des guides de conservation approuves (RAG), avec le titre de la source. */
    public Map<String, Object> searchApprovedGuidance(String query, int topK) {
        int k = Math.max(1, Math.min(topK, 5));
        List<Map<String, Object>> hits = new ArrayList<>();
        for (GuidanceIndex.Hit hit : guidance.search(query, k)) {
            Map<String, Object> h = new LinkedHashMap<>();
            h.put("source", hit.title());
            h.put("reference", hit.reference());
            h.put("excerpt", hit.text());
            h.put("score", round(hit.score()));
            hits.add(h);
        }
        return Map.of("query", query, "method", guidance.method(), "results", hits);
    }

    /** Alertes non resolues des zones autorisees, les plus recentes d'abord. */
    public Map<String, Object> getActiveAlerts(String zoneId) {
        List<Alert> alerts = new ArrayList<>();
        for (String zone : scope(zoneId)) {
            alerts.addAll(call(() -> services.alerts(zone, null)));
        }
        alerts.sort(Comparator.comparing((Alert a) -> a.openedAt == null ? "" : a.openedAt).reversed());
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Alert a : alerts) {
            if (Alert.RESOLVED.equals(a.state) || !allowed(a.zoneId)) continue;
            if (rows.size() >= MAX_ITEMS) break;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("alertId", a.alertId);
            row.put("zoneId", a.zoneId);
            row.put("property", a.property);
            row.put("rule", a.rule);
            row.put("severity", a.severity);
            row.put("state", a.state);
            row.put("message", a.message);
            row.put("lastValue", a.lastValue);
            row.put("unit", a.unit);
            row.put("lastObservedAt", a.lastObservedAt);
            row.put("freshness", freshness(a.lastObservedAt));
            row.put("openedAt", a.openedAt);
            if (a.actionNote != null) row.put("actionNote", a.actionNote);
            rows.add(row);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("checkedAt", Instant.now(clock).toString());
        result.put("alerts", rows);
        if (rows.isEmpty()) result.put("note", "Aucune alerte active.");
        return result;
    }

    /** Seuils d'une zone autorisee. */
    public Map<String, Object> getZoneThresholds(String zoneId) {
        requireZone(zoneId);
        ZoneThresholds thresholds;
        try {
            thresholds = call(() -> services.thresholds(zoneId));
        } catch (McpToolException e) {
            if (!"NOT_FOUND".equals(e.outcome())) throw e;
            thresholds = null;
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        if (thresholds != null && thresholds.thresholds != null) {
            for (ZoneThreshold t : thresholds.thresholds) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("property", t.property);
                row.put("min", t.min);
                row.put("max", t.max);
                row.put("target", t.target);
                row.put("hysteresis", t.hysteresis);
                row.put("maxRatePerHour", t.maxRatePerHour);
                row.put("consecutiveBreaches", t.consecutiveBreaches);
                row.put("updatedAt", t.updatedAt);
                rows.add(row);
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("zoneId", zoneId);
        result.put("thresholds", rows);
        if (rows.isEmpty()) result.put("note", "Aucun seuil défini pour cette zone.");
        return result;
    }

    /** Propositions d'action des zones autorisees, les plus recentes d'abord, sans identite des decideurs. */
    public Map<String, Object> getActionProposals(String zoneId, String state) {
        if (state != null && !PROPOSAL_STATES.contains(state))
            throw new McpToolException("INVALID", "state n'est pas un état de proposition connu.");
        List<ActionProposal> proposals = new ArrayList<>();
        for (String zone : scope(zoneId)) {
            proposals.addAll(call(() -> services.proposals(zone, state)));
        }
        proposals.sort(Comparator.comparing((ActionProposal p) -> p.createdAt == null ? "" : p.createdAt).reversed());
        List<Map<String, Object>> rows = new ArrayList<>();
        for (ActionProposal p : proposals) {
            if (!allowed(p.zoneId)) continue;
            if (rows.size() >= MAX_PROPOSALS) break;
            rows.add(summary(p));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("checkedAt", Instant.now(clock).toString());
        result.put("proposals", rows);
        result.put("note", "Seul un administrateur décide (approuver, modifier, rejeter). Une action n'est exécutée "
                + "et vérifiée que si l'état est DONE.");
        return result;
    }

    /**
     * Demande d'une proposition : le modele ne choisit ni l'actionneur ni la consigne. CORE calcule et borne
     * les parametres avec le moteur de politique et cree au plus une proposition PENDING d'origine AGENT,
     * au nom de l'utilisateur authentifie.
     */
    public Map<String, Object> requestClimateAction(String zoneId, String goal, String reason) {
        requireZone(zoneId);
        if (!List.of(AgentActionRequest.GOAL_AUTO, AgentActionRequest.GOAL_COOL, AgentActionRequest.GOAL_HEAT).contains(goal))
            throw new McpToolException("INVALID", "goal doit valoir auto, cool ou heat.");
        if (reason == null || reason.isBlank() || reason.length() > MAX_REASON)
            throw new McpToolException("INVALID", "reason est obligatoire (1 à " + MAX_REASON + " caractères).");
        AgentActionResult r;
        try {
            r = services.requestAgentAction(new AgentActionRequest(zoneId, goal, reason, user.userId()));
        } catch (ApiException e) {
            if (e.getStatus() == 409) throw new McpToolException("INVALID", "Demande impossible : " + e.getMessage());
            throw translate(e);
        } catch (RuntimeException e) {
            throw new McpToolException("UNAVAILABLE", "Service de données indisponible pour le moment.");
        }
        if (r == null) throw new McpToolException("UNAVAILABLE", "Service de données indisponible pour le moment.");
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("outcome", r.outcome);
        boolean written = AgentActionResult.CREATED.equals(r.outcome) || AgentActionResult.UPDATED.equals(r.outcome);
        result.put("message", written ? HUMAN_DECISION : r.message);
        result.put("humanDecisionRequired", r.proposal != null);
        result.put("executed", false);
        if (r.proposal != null) result.put("proposal", summary(r.proposal));
        return result;
    }

    /** Vue d'une proposition pour le modele : etat, parametres bornes et raisons calculees par le code. */
    private static Map<String, Object> summary(ActionProposal p) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("proposalId", p.proposalId);
        row.put("zoneId", p.zoneId);
        row.put("deviceId", p.deviceId);
        row.put("actionType", p.actionType);
        row.put("origin", p.origin);
        row.put("state", p.state);
        row.put("parameters", p.parameters);
        row.put("rationale", p.rationale);
        row.put("risks", p.risks);
        row.put("alertId", p.alertId);
        row.put("createdAt", p.createdAt);
        row.put("expiresAt", p.expiresAt);
        if (p.executionResult != null) row.put("executionResult", p.executionResult);
        if (p.executedAt != null) row.put("executedAt", p.executedAt);
        if (p.verifiedAt != null) row.put("verifiedAt", p.verifiedAt);
        row.put("explained", p.agentExplanation != null);
        int decisions = p.decisions == null ? 0 : p.decisions.size();
        row.put("decisionCount", decisions);
        if (decisions > 0) {
            ProposalDecision last = p.decisions.get(decisions - 1);
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("decision", last.decision);
            d.put("state", last.state);
            d.put("at", last.at);
            row.put("lastDecision", d);
        }
        return row;
    }

    /** Zones a interroger : la zone demandee (autorisee), sinon toutes (ADMIN) ou celles de l'utilisateur. */
    private List<String> scope(String zoneId) {
        if (zoneId != null) {
            requireZone(zoneId);
            return List.of(zoneId);
        }
        if ("ADMIN".equals(user.role())) {
            List<String> all = new ArrayList<>();
            all.add(null);
            return all;
        }
        return user.zoneIds() == null ? List.of() : user.zoneIds();
    }

    // ---- helpers ------------------------------------------------------------------------------------

    private boolean allowed(String zoneId) {
        try {
            authorization.requireZone(user, zoneId);
            return true;
        } catch (ApiException e) {
            return false;
        }
    }

    private void requireZone(String zoneId) {
        try {
            authorization.requireZone(user, zoneId);
        } catch (ApiException e) {
            throw McpToolException.denied();
        }
    }

    private static McpToolException notFoundDevice() {
        return new McpToolException("NOT_FOUND", "Appareil introuvable.");
    }

    /** Traduit les erreurs des services internes en refus clairs, sans trace Java. */
    private static <T> T call(Supplier<T> action) {
        try {
            return action.get();
        } catch (ApiException e) {
            throw translate(e);
        } catch (RuntimeException e) {
            throw new McpToolException("UNAVAILABLE", "Service de données indisponible pour le moment.");
        }
    }

    private static McpToolException translate(ApiException e) {
        if (e.getStatus() == 403) return McpToolException.denied();
        if (e.getStatus() == 404) return new McpToolException("NOT_FOUND", "Élément introuvable : " + e.getMessage());
        if (e.getStatus() == 400 || e.getStatus() == 422) return new McpToolException("INVALID", "Requête refusée : " + e.getMessage());
        return new McpToolException("UNAVAILABLE", "Service de données indisponible pour le moment.");
    }

    String freshness(String timestamp) {
        if (timestamp == null || timestamp.isBlank()) return "indisponible";
        try {
            Duration age = Duration.between(Instant.parse(timestamp), Instant.now(clock));
            return age.compareTo(FRESH) <= 0 ? "récent" : "ancien";
        } catch (DateTimeParseException e) {
            return "indisponible";
        }
    }

    private static String instant(String value, String name) {
        if (value == null || value.isBlank()) return null;
        try {
            return Instant.parse(value).toString();
        } catch (DateTimeParseException e) {
            throw new McpToolException("INVALID", name + " doit être une date ISO 8601 UTC, par exemple 2026-12-01T08:00:00Z.");
        }
    }

    private static int compareTime(String a, String b) {
        try {
            return Instant.parse(a).compareTo(Instant.parse(b));
        } catch (RuntimeException e) {
            return a == null ? -1 : (b == null ? 1 : a.compareTo(b));
        }
    }

    private static double round(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
