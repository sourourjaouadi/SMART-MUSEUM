/*
 * Module  : McpResource
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-04
 * Version : 1.0
 */
package tn.supcom.museum.api.mcp;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import tn.supcom.museum.iam.model.AuthenticatedUser;
import tn.supcom.museum.iam.security.UserAuthenticated;

import java.util.Arrays;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * {@code POST /api/mcp} : serveur MCP (transport Streamable HTTP, reponses JSON simples).
 * Authentification par le JWT de l'utilisateur (filtre existant) : chaque outil est restreint a son
 * role et a ses zones, quel que soit le client MCP (assistant, MCP Inspector, Claude Desktop).
 */
@Path("/mcp")
@ApplicationScoped
@UserAuthenticated
public class McpResource {
    /** Limite de taille d'une requete JSON-RPC (les requetes legitimes font moins de 2 Ko). */
    static final int MAX_BODY_CHARS = 64 * 1024;

    @Inject McpService mcp;
    Function<String, String> env = System::getenv;

    @POST
    @Consumes(MediaType.WILDCARD)
    @jakarta.ws.rs.Produces(MediaType.APPLICATION_JSON)
    public Response post(String body, @Context HttpHeaders headers, @Context SecurityContext security) {
        int rejected = rejection(headers.getHeaderString("Origin"), body);
        if (rejected == 403) {
            return json(403, McpServer.error(null, McpServer.INVALID_REQUEST, "Origin not allowed", null).toString());
        }
        if (rejected == 413) {
            return json(413, McpServer.error(null, McpServer.INVALID_REQUEST, "Request too large", null).toString());
        }
        McpServer.Reply reply = mcp.handle(body, headers::getHeaderString, (AuthenticatedUser) security.getUserPrincipal());
        Response.ResponseBuilder response = Response.status(reply.status());
        reply.headers().forEach(response::header);
        if (reply.body() != null) response.type(MediaType.APPLICATION_JSON).entity(reply.body());
        return response.build();
    }

    /** Pas de flux SSE ni de session a fermer : seules les requetes POST sont servies. */
    @GET
    public Response get() {
        return Response.status(405).header("Allow", "POST").build();
    }

    @DELETE
    public Response delete() {
        return Response.status(405).header("Allow", "POST").build();
    }

    /**
     * Controles HTTP avant tout traitement : 403 si l'en-tete Origin n'est pas autorise (protection contre
     * le DNS rebinding demandee par la specification MCP), 413 si le corps depasse {@link #MAX_BODY_CHARS},
     * 0 sinon. Une requete sans Origin (client MCP hors navigateur) est acceptee.
     */
    int rejection(String origin, String body) {
        if (origin != null && !allowedOrigins().contains(origin.trim())) return 403;
        if (body != null && body.length() > MAX_BODY_CHARS) return 413;
        return 0;
    }

    /** MCP_ALLOWED_ORIGINS, sinon les origines CORS des PWA. */
    Set<String> allowedOrigins() {
        String configured = env.apply("MCP_ALLOWED_ORIGINS");
        if (configured == null || configured.isBlank()) configured = env.apply("CORS_ALLOWED_ORIGINS");
        if (configured == null) return Set.of();
        return Arrays.stream(configured.split(",")).map(String::trim).filter(s -> !s.isEmpty()).collect(Collectors.toSet());
    }

    private static Response json(int status, String body) {
        return Response.status(status).type(MediaType.APPLICATION_JSON).entity(body).build();
    }
}
