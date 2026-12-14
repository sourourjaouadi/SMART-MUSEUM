/*
 * Module  : ThresholdResource
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-13
 * Version : 1.0
 */
package tn.supcom.museum.api.rest;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.SecurityContext;
import tn.supcom.museum.api.error.ApiException;
import tn.supcom.museum.api.service.ApiAuthorizationService;
import tn.supcom.museum.api.service.InternalServiceClient;
import tn.supcom.museum.core.model.ZoneThresholds;
import tn.supcom.museum.iam.model.AuthenticatedUser;
import tn.supcom.museum.iam.security.UserAuthenticated;

import java.util.regex.Pattern;

/** Seuils de conservation d'une zone : lecture pour tout utilisateur de la zone, modification ADMIN. */
@Path("/zones/{zoneId}/thresholds")
@ApplicationScoped
@Produces(MediaType.APPLICATION_JSON)
@UserAuthenticated
public class ThresholdResource {

    private static final Pattern ID = Pattern.compile("^[A-Za-z0-9._-]{1,64}$");

    @Inject
    InternalServiceClient services;
    @Inject
    ApiAuthorizationService authorization;

    /** L'autorisation est verifiee avant l'existence (403 avant 404). */
    @GET
    public ZoneThresholds get(@PathParam("zoneId") String zoneId, @Context SecurityContext security) {
        checkId(zoneId);
        authorization.requireZone(currentUser(security), zoneId);
        return services.thresholds(zoneId);
    }

    /** ADMIN : cree ou remplace les seuils donnes ; l'auteur est toujours l'ADMIN authentifie. */
    @PUT
    @Consumes(MediaType.APPLICATION_JSON)
    public ZoneThresholds put(@PathParam("zoneId") String zoneId, ZoneThresholds body, @Context SecurityContext security) {
        AuthenticatedUser user = currentUser(security);
        authorization.requireAdmin(user);
        checkId(zoneId);
        authorization.requireZone(user, zoneId);
        if (body == null) throw ApiException.badRequest("Corps de requete vide");
        body.zoneId = zoneId;
        body.updatedBy = user.userId();
        return services.saveThresholds(zoneId, body);
    }

    private static AuthenticatedUser currentUser(SecurityContext security) {
        return (AuthenticatedUser) security.getUserPrincipal();
    }

    private static void checkId(String zoneId) {
        if (zoneId == null || !ID.matcher(zoneId).matches())
            throw ApiException.badRequest("Identifiant invalide : zoneId");
    }
}
