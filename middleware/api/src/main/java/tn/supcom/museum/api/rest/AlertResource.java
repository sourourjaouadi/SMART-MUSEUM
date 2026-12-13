/*
 * Module  : AlertResource
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-13
 * Version : 1.0
 */
package tn.supcom.museum.api.rest;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.SecurityContext;
import tn.supcom.museum.api.error.ApiException;
import tn.supcom.museum.api.service.ApiAuthorizationService;
import tn.supcom.museum.api.service.InternalServiceClient;
import tn.supcom.museum.core.model.Alert;
import tn.supcom.museum.iam.model.AuthenticatedUser;
import tn.supcom.museum.iam.security.UserAuthenticated;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** Alertes de conservation, filtrees par les zones de l'utilisateur ; acquittement ADMIN. */
@Path("/alerts")
@ApplicationScoped
@Produces(MediaType.APPLICATION_JSON)
@UserAuthenticated
public class AlertResource {

    private static final Pattern ID = Pattern.compile("^[A-Za-z0-9._-]{1,64}$");
    private static final Set<String> STATES = Set.of("OPEN", "ACKNOWLEDGED", "RESOLVED");

    @Inject
    InternalServiceClient services;
    @Inject
    ApiAuthorizationService authorization;

    /**
     * ADMIN : toutes les alertes (ou celles d'une zone) ; CLIENT : seulement celles de ses zones.
     * Un CLIENT qui demande une zone non attribuee recoit 403 sans que CORE soit consulte.
     */
    @GET
    public List<Alert> list(@QueryParam("zoneId") String zoneId, @QueryParam("state") String state,
                            @Context SecurityContext security) {
        AuthenticatedUser user = currentUser(security);
        if (state != null && !STATES.contains(state))
            throw ApiException.badRequest("state doit valoir OPEN, ACKNOWLEDGED ou RESOLVED");
        if (zoneId != null) {
            checkId(zoneId, "zoneId");
            authorization.requireZone(user, zoneId);
            return services.alerts(zoneId, state);
        }
        if ("ADMIN".equals(user.role())) return services.alerts(null, state);
        List<Alert> out = new ArrayList<>();
        for (String zone : user.zoneIds() == null ? List.<String>of() : user.zoneIds()) out.addAll(services.alerts(zone, state));
        out.sort(Comparator.comparing((Alert a) -> a.openedAt == null ? "" : a.openedAt).reversed());
        return out;
    }

    /** ADMIN de la zone : OPEN -> ACKNOWLEDGED. */
    @POST
    @Path("/{alertId}/acknowledge")
    public Alert acknowledge(@PathParam("alertId") String alertId, @Context SecurityContext security) {
        AuthenticatedUser user = currentUser(security);
        authorization.requireAdmin(user);
        checkId(alertId, "alertId");
        Alert alert = services.alert(alertId);
        authorization.requireZone(user, alert.zoneId);
        return services.acknowledgeAlert(alertId, user.userId());
    }

    private static AuthenticatedUser currentUser(SecurityContext security) {
        return (AuthenticatedUser) security.getUserPrincipal();
    }

    private static void checkId(String value, String name) {
        if (value == null || !ID.matcher(value).matches()) throw ApiException.badRequest("Identifiant invalide : " + name);
    }
}
