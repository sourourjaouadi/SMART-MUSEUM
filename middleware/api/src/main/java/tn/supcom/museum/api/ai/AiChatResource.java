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
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.SecurityContext;
import tn.supcom.museum.api.error.ApiException;
import tn.supcom.museum.iam.model.AuthenticatedUser;
import tn.supcom.museum.iam.security.UserAuthenticated;

/**
 * {@code POST /api/ai/chat} : assistant de conservation (aide a la decision, lecture seule).
 * Le JWT de l'utilisateur est transmis au serveur MCP, qui le revalide pour chaque outil.
 */
@Path("/ai")
@ApplicationScoped
@UserAuthenticated
public class AiChatResource {
    @Inject AiChatService assistant;

    @POST
    @Path("/chat")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public AiChatResponse chat(AiChatRequest request, @Context HttpHeaders headers, @Context SecurityContext security) {
        if (request == null) throw ApiException.badRequest("Corps JSON obligatoire : {\"message\": \"...\"}");
        String authorization = headers.getHeaderString("Authorization");
        String token = authorization == null || authorization.length() <= 7 ? "" : authorization.substring(7).strip();
        return assistant.chat((AuthenticatedUser) security.getUserPrincipal(), token, request);
    }
}
