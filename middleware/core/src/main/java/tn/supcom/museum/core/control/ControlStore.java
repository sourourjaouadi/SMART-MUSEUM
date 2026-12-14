/*
 * Module  : ControlStore
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-14
 * Version : 1.0
 */
package tn.supcom.museum.core.control;

import tn.supcom.museum.core.model.ActionProposal;
import tn.supcom.museum.core.model.ControlCommand;
import tn.supcom.museum.core.model.DevicePresence;
import tn.supcom.museum.core.model.ZoneControl;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Persistance du controle HITL. Chaque transition est un « compare-and-set » : elle ne s'applique que
 * si l'etat ET la version lus sont encore ceux de la base ; la version est alors incrementee. Deux
 * approbations simultanees ne peuvent donc produire qu'une seule transition, donc une seule commande.
 */
public interface ControlStore {

    /** Cle d'unicite de la proposition active : une seule par zone, appareil et type d'action. */
    static String activeKey(String zoneId, String deviceId, String actionType) {
        return zoneId + "|" + deviceId + "|" + actionType;
    }

    /** Insere la proposition si aucune proposition active n'occupe sa cle ; sinon empty. */
    Optional<ActionProposal> insertIfNoActive(ActionProposal proposal);

    Optional<ActionProposal> find(String proposalId);

    Optional<ActionProposal> findActive(String zoneId, String deviceId, String actionType);

    /** Plus recentes d'abord ; zoneId et state facultatifs. */
    List<ActionProposal> list(String zoneId, String state, int limit);

    List<ActionProposal> findByAlert(String alertId);

    List<ActionProposal> findByStates(Set<String> states, int limit);

    /**
     * Remplace la proposition si son etat vaut {@code expectedState} et sa version {@code expectedVersion}.
     * La version enregistree devient expectedVersion + 1. Empty si une autre ecriture est passee avant.
     */
    Optional<ActionProposal> replace(ActionProposal updated, String expectedState, long expectedVersion);

    /** Propositions creees dans [from, to[, les plus anciennes d'abord (metriques HITL). */
    List<ActionProposal> createdBetween(java.time.Instant from, java.time.Instant to, int limit);

    void insertCommands(List<ControlCommand> commands);

    Optional<ControlCommand> findCommand(String commandId);

    /** Commandes d'une proposition, par seq croissant. */
    List<ControlCommand> commandsOf(String proposalId);

    /** Par issuedAt puis seq croissants. */
    List<ControlCommand> commandsInStates(Set<String> states, int limit);

    Optional<ControlCommand> replaceCommand(ControlCommand updated, String expectedState, long expectedVersion);

    ZoneControl zoneControl(String zoneId);

    ZoneControl setStopped(String zoneId, boolean stopped, String by, Instant at);

    Set<String> stoppedZones();

    void savePresence(DevicePresence presence);

    Optional<DevicePresence> presence(String deviceId);
}
