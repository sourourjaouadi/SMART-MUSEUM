/*
 * Module  : InternalControlResource
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-14
 * Version : 1.0
 */
package tn.supcom.museum.core.rest;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import tn.supcom.museum.contracts.security.InternalServiceRequired;
import tn.supcom.museum.core.control.ControlService;
import tn.supcom.museum.core.geo.LocationService;
import tn.supcom.museum.core.model.ActionProposal;
import tn.supcom.museum.core.model.AgentActionRequest;
import tn.supcom.museum.core.model.AgentActionResult;
import tn.supcom.museum.core.model.CommandAck;
import tn.supcom.museum.core.model.ControlCommand;
import tn.supcom.museum.core.model.DevicePresence;
import tn.supcom.museum.core.model.ProposalDecisionRequest;
import tn.supcom.museum.core.model.ProposalExplanation;
import tn.supcom.museum.core.model.ZoneControl;

import java.util.List;

/**
 * Controle HITL cote CORE, derriere le jeton inter-services. L'API fait l'authentification des
 * utilisateurs (ADMIN, zones) et du pont Node-RED (X-Control-Token) avant d'appeler ces routes.
 */
@Path("/internal/core/control")
@ApplicationScoped
@InternalServiceRequired
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
public class InternalControlResource {
    @Inject ControlService control;
    @Inject LocationService locations;

    @GET @Path("/proposals")
    public List<ActionProposal> proposals(@QueryParam("zoneId") String zoneId, @QueryParam("state") String state) {
        return control.list(zoneId, state);
    }

    /** Indicateurs HITL sur [from, to[ (dates ISO 8601). */
    @GET @Path("/metrics")
    public tn.supcom.museum.core.model.HitlMetrics metrics(@QueryParam("from") String from, @QueryParam("to") String to) {
        try {
            return control.metrics(java.time.Instant.parse(from), java.time.Instant.parse(to));
        } catch (java.time.DateTimeException | NullPointerException e) {
            throw tn.supcom.museum.core.error.ApiException.badRequest("from et to doivent etre des dates ISO 8601");
        }
    }

    @GET @Path("/proposals/{id}")
    public ActionProposal proposal(@PathParam("id") String id) { return control.get(id); }

    @POST @Path("/proposals/{id}/approve")
    public ActionProposal approve(@PathParam("id") String id, ProposalDecisionRequest body) { return control.approve(id, body); }

    @POST @Path("/proposals/{id}/reject")
    public ActionProposal reject(@PathParam("id") String id, ProposalDecisionRequest body) { return control.reject(id, body); }

    /** Demande de l'assistant : au plus une proposition PENDING d'origine AGENT, bornee par la politique. */
    @POST @Path("/proposals/agent-requests")
    public AgentActionResult agentRequest(AgentActionRequest body) {
        if (body != null && body.zoneId != null) locations.zone(body.zoneId);
        return control.requestByAgent(body);
    }

    /** Explication pour le decideur humain (texte et sources seulement). */
    @POST @Path("/proposals/{id}/explanation")
    public ActionProposal explanation(@PathParam("id") String id, ProposalExplanation body) {
        return control.saveExplanation(id, body);
    }

    @GET @Path("/zones/{zoneId}")
    public ZoneControl zone(@PathParam("zoneId") String zoneId) {
        locations.zone(zoneId);
        return control.zoneControl(zoneId);
    }

    @POST @Path("/zones/{zoneId}/stop")
    public ZoneControl stop(@PathParam("zoneId") String zoneId, ProposalDecisionRequest body) {
        locations.zone(zoneId);
        return control.stop(zoneId, body == null ? null : body.by);
    }

    @POST @Path("/zones/{zoneId}/resume")
    public ZoneControl resume(@PathParam("zoneId") String zoneId, ProposalDecisionRequest body) {
        locations.zone(zoneId);
        return control.resume(zoneId, body == null ? null : body.by);
    }

    @GET @Path("/commands/pending")
    public List<ControlCommand> pending() { return control.pendingCommands(); }

    @POST @Path("/commands/{id}/dispatched")
    public ControlCommand dispatched(@PathParam("id") String id) { return control.dispatched(id); }

    @POST @Path("/commands/{id}/ack")
    public ControlCommand ack(@PathParam("id") String id, CommandAck body) { return control.ack(id, body); }

    @POST @Path("/devices/{id}/presence")
    public DevicePresence presence(@PathParam("id") String id, DevicePresence body) {
        control.presence(id, body);
        return body;
    }
}
