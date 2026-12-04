/*
 * Module  : McpService
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-04
 * Version : 1.0
 */
package tn.supcom.museum.api.mcp;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import tn.supcom.museum.api.ai.GuidanceIndex;
import tn.supcom.museum.api.service.ApiAuthorizationService;
import tn.supcom.museum.api.service.InternalServiceClient;
import tn.supcom.museum.iam.model.AuthenticatedUser;

import java.time.Clock;
import java.util.function.Function;

/**
 * Point d'entree unique du serveur MCP : utilise par {@link McpResource} (HTTP) et par l'assistant en
 * mode mock (meme protocole JSON-RPC, en memoire). Les outils sont toujours lies a l'utilisateur
 * authentifie.
 */
@ApplicationScoped
public class McpService {
    @Inject InternalServiceClient services;
    @Inject ApiAuthorizationService authorization;
    @Inject GuidanceIndex guidance;
    Clock clock = Clock.systemUTC();
    private final McpServer server = new McpServer(new McpToolRegistry());

    public McpServer.Reply handle(String body, Function<String, String> header, AuthenticatedUser user) {
        return server.handle(body, header, new MuseumTools(user, services, authorization, guidance, clock));
    }

    public McpServer server() {
        return server;
    }
}
