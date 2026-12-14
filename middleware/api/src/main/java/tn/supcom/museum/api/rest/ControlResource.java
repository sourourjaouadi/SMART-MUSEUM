/*
 * Module  : ControlResource
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-14
 * Version : 1.0
 */
package tn.supcom.museum.api.rest;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.SecurityContext;
import tn.supcom.museum.api.control.ControlTokenRequired;
import tn.supcom.museum.api.service.ApiAuthorizationService;
import tn.supcom.museum.api.service.InternalServiceClient;
import tn.supcom.museum.core.model.CommandAck;
import tn.supcom.museum.core.model.ControlCommand;
import tn.supcom.museum.core.model.DevicePresence;
import tn.supcom.museum.core.model.ProposalDecisionRequest;
import tn.supcom.museum.core.model.ZoneControl;
import tn.supcom.museum.iam.model.AuthenticatedUser;
import tn.supcom.museum.iam.security.UserAuthenticated;

import java.util.List;

/**
 * Controle : arret d'urgence par zone (ADMIN de la zone) et routes du pont de commandes Node-RED
 * (X-Control-Token). Aucune route ne permet de creer ou d'approuver une commande.
 */
@Path("/control")
@ApplicationScoped
@Produces(MediaType.APPLICATION_JSON)
public class ControlResource {
    @Inject InternalServiceClient services;
    @Inject ApiAuthorizationService authorization;

    @GET
    @Path("/zones/{zoneId}")
    @UserAuthenticated
    public ZoneControl zone(@PathParam("zoneId") String zoneId, @Context SecurityContext security) {
        ActionResource.checkId(zoneId, "zoneId");
        authorization.requireZone(currentUser(security), zoneId);
        return services.zoneControl(zoneId);
    }

    @POST
    @Path("/zones/{zoneId}/stop")
    @UserAuthenticated
    public ZoneControl stop(@PathParam("zoneId") String zoneId, @Context SecurityContext security) {
        return services.stopZone(zoneId, actor(zoneId, security));
    }

    @POST
    @Path("/zones/{zoneId}/resume")
    @UserAuthenticated
    public ZoneControl resume(@PathParam("zoneId") String zoneId, @Context SecurityContext security) {
        return services.resumeZone(zoneId, actor(zoneId, security));
    }

    @GET
    @Path("/commands/pending")
    @ControlTokenRequired
    public List<ControlCommand> pending() {
        return services.pendingCommands();
    }

    @POST
    @Path("/commands/{id}/dispatched")
    @ControlTokenRequired
    public ControlCommand dispatched(@PathParam("id") String id) {
        ActionResource.checkId(id, "id");
        return services.commandDispatched(id);
    }

    @POST
    @Path("/commands/{id}/ack")
    @Consumes(MediaType.APPLICATION_JSON)
    @ControlTokenRequired
    public ControlCommand ack(@PathParam("id") String id, CommandAck ack) {
        ActionResource.checkId(id, "id");
        return services.commandAck(id, ack);
    }

    @POST
    @Path("/devices/{id}/presence")
    @Consumes(MediaType.APPLICATION_JSON)
    @ControlTokenRequired
    public DevicePresence presence(@PathParam("id") String id, DevicePresence presence) {
        ActionResource.checkId(id, "id");
        return services.presence(id, presence);
    }

    private ProposalDecisionRequest actor(String zoneId, SecurityContext security) {
        AuthenticatedUser user = currentUser(security);
        authorization.requireAdmin(user);
        ActionResource.checkId(zoneId, "zoneId");
        authorization.requireZone(user, zoneId);
        ProposalDecisionRequest by = new ProposalDecisionRequest();
        by.by = user.userId();
        return by;
    }

    private static AuthenticatedUser currentUser(SecurityContext security) {
        return (AuthenticatedUser) security.getUserPrincipal();
    }
}
