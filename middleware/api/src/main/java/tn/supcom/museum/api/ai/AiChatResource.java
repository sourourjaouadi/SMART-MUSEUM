/*
 * Module  : AiChatResource
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-04
 * Version : 1.0
 */
package tn.supcom.museum.api.ai;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.UserMessage;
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

import java.util.ArrayList;
import java.util.List;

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

    @GET
    @Path("/conversations")
    @Produces(MediaType.APPLICATION_JSON)
    public List<AiConversationSummary> listConversations(@Context SecurityContext security) {
        return assistant.listConversations((AuthenticatedUser) security.getUserPrincipal()).stream()
                .map(metadata -> new AiConversationSummary(metadata.id(),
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
        List<AiConversationMessage> messages = new ArrayList<>();
        for (ChatMessage message : snapshot.messages()) {
            if (message instanceof UserMessage userMessage) {
                String content = AiChatService.visibleUserMessage(userMessage.singleText());
                if (content != null && !content.isBlank()) messages.add(new AiConversationMessage("user", content));
            } else if (message instanceof AiMessage assistantMessage
                    && assistantMessage.text() != null && !assistantMessage.text().isBlank()) {
                messages.add(new AiConversationMessage("assistant", assistantMessage.text()));
            }
        }
        ConversationStore.Metadata metadata = snapshot.metadata();
        return new AiConversationDetail(metadata.id(), metadata.createdAt().toString(),
                metadata.lastActivity().toString(), messages);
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
