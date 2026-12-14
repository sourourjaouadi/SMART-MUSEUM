/*
 * Module  : ActionResource
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-14
 * Version : 1.0
 */
package tn.supcom.museum.api.rest;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.SecurityContext;
import tn.supcom.museum.api.ai.ActionExplainService;
import tn.supcom.museum.api.ai.AiFeedbackService;
import tn.supcom.museum.api.error.ApiException;
import tn.supcom.museum.api.service.ApiAuthorizationService;
import tn.supcom.museum.api.service.InternalServiceClient;
import tn.supcom.museum.core.model.ActionProposal;
import tn.supcom.museum.core.model.ProposalDecisionRequest;
import tn.supcom.museum.iam.model.AuthenticatedUser;
import tn.supcom.museum.iam.security.UserAuthenticated;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Propositions d'action (Human-in-the-Loop). Lecture filtree par zones ; approbation et rejet reserves
 * a un ADMIN de la zone. L'identite du decideur vient toujours du jeton, jamais du corps de la requete.
 */
@Path("/actions")
@ApplicationScoped
@Produces(MediaType.APPLICATION_JSON)
@UserAuthenticated
public class ActionResource {
    private static final Pattern ID = Pattern.compile("^[A-Za-z0-9._:-]{1,64}$");
    private static final Set<String> STATES = Set.of("PENDING", "APPROVED", "QUEUED", "EXECUTING", "DONE", "FAILED",
            "REJECTED", "EXPIRED", "CANCELLED", "BLOCKED");

    @Inject InternalServiceClient services;
    @Inject ApiAuthorizationService authorization;
    @Inject ActionExplainService explainer;
    @Inject AiFeedbackService feedback;

    @GET
    public List<ActionProposal> list(@QueryParam("zoneId") String zoneId, @QueryParam("state") String state,
                                     @Context SecurityContext security) {
        AuthenticatedUser user = currentUser(security);
        if (state != null && !STATES.contains(state)) throw ApiException.badRequest("state inconnu");
        if (zoneId != null) {
            checkId(zoneId, "zoneId");
            authorization.requireZone(user, zoneId);
            return services.proposals(zoneId, state);
        }
        if ("ADMIN".equals(user.role())) return services.proposals(null, state);
        List<ActionProposal> out = new ArrayList<>();
        for (String zone : user.zoneIds() == null ? List.<String>of() : user.zoneIds()) out.addAll(services.proposals(zone, state));
        out.sort(Comparator.comparing((ActionProposal p) -> p.createdAt == null ? "" : p.createdAt).reversed());
        return out;
    }

    @GET
    @Path("/{id}")
    public ActionProposal get(@PathParam("id") String id, @Context SecurityContext security) {
        AuthenticatedUser user = currentUser(security);
        checkId(id, "id");
        ActionProposal p = services.proposal(id);
        authorization.requireZone(user, p.zoneId);
        return p;
    }

    /** ADMIN de la zone ; Idempotency-Key obligatoire ; parametres modifies facultatifs, re-bornes par CORE. */
    @POST
    @Path("/{id}/approve")
    @Consumes(MediaType.APPLICATION_JSON)
    public ActionProposal approve(@PathParam("id") String id, @HeaderParam("Idempotency-Key") String idempotencyKey,
                                  ProposalDecisionRequest body, @Context SecurityContext security) {
        AuthenticatedUser user = currentUser(security);
        authorization.requireAdmin(user);
        checkId(id, "id");
        if (idempotencyKey == null || idempotencyKey.isBlank()) throw ApiException.badRequest("En-tete Idempotency-Key obligatoire");
        authorization.requireZone(user, services.proposal(id).zoneId);
        ProposalDecisionRequest request = new ProposalDecisionRequest();
        request.parameters = body == null ? null : body.parameters;
        request.by = user.userId();
        request.idempotencyKey = idempotencyKey;
        return services.approveProposal(id, request);
    }

    /** ADMIN de la zone ; raison obligatoire (1 a 500 caracteres). */
    @POST
    @Path("/{id}/reject")
    @Consumes(MediaType.APPLICATION_JSON)
    public ActionProposal reject(@PathParam("id") String id, @HeaderParam("Idempotency-Key") String idempotencyKey,
                                 ProposalDecisionRequest body, @Context SecurityContext security) {
        AuthenticatedUser user = currentUser(security);
        authorization.requireAdmin(user);
        checkId(id, "id");
        String reason = body == null || body.reason == null ? "" : body.reason.strip();
        if (reason.isEmpty() || reason.length() > 500) throw ApiException.badRequest("reason est obligatoire (1 a 500 caracteres)");
        authorization.requireZone(user, services.proposal(id).zoneId);
        ProposalDecisionRequest request = new ProposalDecisionRequest();
        request.reason = reason;
        request.by = user.userId();
        request.idempotencyKey = idempotencyKey;
        ActionProposal rejected = services.rejectProposal(id, request);
        // Un rejet d'une proposition expliquee par l'agent est un retour negatif sur l'explication (LLMOps).
        if (feedback != null && rejected != null && rejected.explanationRunId != null)
            feedback.recordHitlRejection(rejected.explanationRunId, reason);
        return rejected;
    }

    /**
     * ADMIN de la zone : explication de l'agent (ou deterministe en mode mock ou si le modele echoue),
     * stockee sur la proposition. Ne change ni l'etat ni les parametres ; la decision reste possible sans.
     */
    @POST
    @Path("/{id}/explain")
    public ActionExplainService.Explanation explain(@PathParam("id") String id, @Context SecurityContext security) {
        AuthenticatedUser user = currentUser(security);
        authorization.requireAdmin(user);
        checkId(id, "id");
        return explainer.explain(user, id);
    }

    private static AuthenticatedUser currentUser(SecurityContext security) {
        return (AuthenticatedUser) security.getUserPrincipal();
    }

    static void checkId(String value, String name) {
        if (value == null || !ID.matcher(value).matches()) throw ApiException.badRequest("Identifiant invalide : " + name);
    }
}
