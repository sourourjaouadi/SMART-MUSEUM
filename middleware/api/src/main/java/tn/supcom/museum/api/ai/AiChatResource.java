/*
 * Module  : AiChatResource
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-04
 * Version : 1.0
 */
package tn.supcom.museum.api.ai;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.SecurityContext;
import tn.supcom.museum.api.error.ApiException;
import tn.supcom.museum.iam.model.AuthenticatedUser;
import tn.supcom.museum.iam.security.UserAuthenticated;

import java.util.List;

/**
 * {@code POST /api/ai/chat} : assistant de conservation (aide a la decision ; il peut seulement demander une
 * proposition, qu'un humain valide). Aussi : retours ({@code POST /api/ai/feedback}) et indicateurs ADMIN
 * ({@code GET /api/ai/ops/metrics}).
 * Le JWT de l'utilisateur est transmis au serveur MCP, qui le revalide pour chaque outil.
 */
@Path("/ai")
@ApplicationScoped
@UserAuthenticated
public class AiChatResource {
    @Inject AiChatService assistant;
    @Inject AiFeedbackService feedback;
    @Inject AiOpsService ops;
    @Inject tn.supcom.museum.api.service.ApiAuthorizationService authorization;

    @POST
    @Path("/chat")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public AiChatResponse chat(AiChatRequest request, @Context HttpHeaders headers, @Context SecurityContext security) {
        if (request == null) throw ApiException.badRequest("Corps JSON obligatoire : {\"message\": \"...\"}");
        String authorization = headers.getHeaderString("Authorization");
        String token = authorization == null || authorization.length() <= 7 ? "" : authorization.substring(7).strip();
        return assistant.chat((AuthenticatedUser) security.getUserPrincipal(), token, request,
                headers.getHeaderString("Idempotency-Key"));
    }

    /** Retour (pouce haut ou bas) de l'auteur d'une reponse ou d'une explication. */
    @POST
    @Path("/feedback")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public AiFeedbackService.FeedbackReceipt feedback(AiFeedbackService.FeedbackRequest request,
                                                      @Context SecurityContext security) {
        return feedback.submit((AuthenticatedUser) security.getUserPrincipal(), request);
    }

    /** Indicateurs LLMOps et HITL agreges (ADMIN). Periode par defaut : 7 jours ; maximum 92 jours. */
    @GET
    @Path("/ops/metrics")
    @Produces(MediaType.APPLICATION_JSON)
    public AiOpsService.Metrics metrics(@jakarta.ws.rs.QueryParam("from") String from,
                                        @jakarta.ws.rs.QueryParam("to") String to,
                                        @Context SecurityContext security) {
        authorization.requireAdmin((AuthenticatedUser) security.getUserPrincipal());
        return ops.metrics(from, to);
    }

    @GET
    @Path("/conversations")
    @Produces(MediaType.APPLICATION_JSON)
    public List<AiConversationSummary> listConversations(@Context SecurityContext security) {
        return assistant.listConversations((AuthenticatedUser) security.getUserPrincipal()).stream()
                .map(metadata -> new AiConversationSummary(metadata.id(),
                        metadata.title(),
                        metadata.createdAt().toString(), metadata.lastActivity().toString()))
                .toList();
    }

    @GET
    @Path("/conversations/{conversationId}")
    @Produces(MediaType.APPLICATION_JSON)
    public AiConversationDetail getConversation(@PathParam("conversationId") String conversationId,
                                                @Context SecurityContext security) {
        ConversationStore.Snapshot snapshot = assistant.getConversation(
                (AuthenticatedUser) security.getUserPrincipal(), conversationId);
        ConversationStore.Metadata metadata = snapshot.metadata();
        return new AiConversationDetail(metadata.id(), metadata.title(), metadata.createdAt().toString(),
                metadata.lastActivity().toString(), snapshot.messages());
    }

    @DELETE
    @Path("/conversations/{conversationId}")
    @Produces(MediaType.APPLICATION_JSON)
    public jakarta.ws.rs.core.Response deleteConversation(@PathParam("conversationId") String conversationId,
                                                          @Context SecurityContext security) {
        assistant.deleteConversation((AuthenticatedUser) security.getUserPrincipal(), conversationId);
        return jakarta.ws.rs.core.Response.noContent().build();
    }
}
