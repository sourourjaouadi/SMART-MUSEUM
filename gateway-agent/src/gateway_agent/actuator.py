"""
Module  : gateway_agent.actuator
Auteur  : P2 (intégration HITL), relecture P1
Date    : 2026-12-14
Version : 1.0
Rôle    : unité de climatisation SIMULÉE (sim-hvac-02) décrite comme une Thing W3C WoT
          avec des actions, pilotée par MQTT :
            - reçoit les commandes sur museum/v1/{zoneId}/{deviceId}/cmd ;
            - répond sur museum/v1/{zoneId}/{deviceId}/ack ;
          et environnement simulé qui couple l'actionneur au capteur simulé de la zone
          (le capteur « voit » la climatisation refroidir ou chauffer la salle).
          Aucune commande n'est jamais appliquée deux fois (même commandId).
"""

from __future__ import annotations

import json
import logging
import threading
import uuid
from collections import OrderedDict
from dataclasses import dataclass
from datetime import datetime, timezone
from typing import Dict, Mapping, Optional

from .measurement import utc_now_iso

log = logging.getLogger("gateway_agent.actuator")

ACTUATOR_MODEL = "hvac"
MODES = ("off", "cool", "heat", "fan")
SETPOINT_MIN = 16.0
SETPOINT_MAX = 26.0
ACTIONS = ("setTargetTemperature", "setMode")
MAX_REMEMBERED_COMMANDS = 1000
MAX_PAYLOAD_BYTES = 4096


# ---------------------------------------------------------------------------------------------
# Thing Description
# ---------------------------------------------------------------------------------------------

def _form(href: str, op: str) -> Dict[str, object]:
    return {"href": href, "op": [op], "contentType": "application/json"}


def build_actuator_td(device_id: str, zone_id: str, gateway_id: str, broker: str, prefix: str = "museum/v1") -> Dict[str, object]:
    """TD JSON-LD 1.1 de l'unité CVC simulée (mêmes règles que ThingDescriptionValidator du middleware).

    Les propriétés sont observables sur .../ack (chaque acquittement porte l'état appliqué) ;
    les actions sont invoquées sur .../cmd.
    """
    base = f"{broker}/{prefix}/{zone_id}/{device_id}/"
    return {
        "@context": ["https://www.w3.org/2022/wot/td/v1.1", {"museum": "urn:museum:"}],
        "@type": "Thing",
        "id": f"urn:museum:device:{device_id}",
        "title": f"Climatisation simulée {device_id}",
        "description": f"Unité de climatisation SIMULÉE de la zone {zone_id} (passerelle {gateway_id})",
        "securityDefinitions": {"nosec_sc": {"scheme": "nosec"}},
        "security": "nosec_sc",
        "properties": {
            "mode": {
                "title": "Mode de fonctionnement",
                "type": "string",
                "enum": list(MODES),
                "readOnly": True,
                "observable": True,
                "forms": [_form(base + "ack", "observeproperty")],
            },
            "targetTemperature": {
                "title": "Consigne de température",
                "type": "number",
                "unit": "°C",
                "minimum": SETPOINT_MIN,
                "maximum": SETPOINT_MAX,
                "readOnly": True,
                "observable": True,
                "forms": [_form(base + "ack", "observeproperty")],
            },
            "lastCommandId": {
                "title": "Dernière commande appliquée",
                "type": "string",
                "readOnly": True,
                "observable": True,
                "forms": [_form(base + "ack", "observeproperty")],
            },
        },
        "actions": {
            "setTargetTemperature": {
                "title": "Régler la consigne de température",
                "input": {"type": "number", "unit": "°C", "minimum": SETPOINT_MIN, "maximum": SETPOINT_MAX},
                "safe": False,
                "idempotent": True,
                "forms": [_form(base + "cmd", "invokeaction")],
            },
            "setMode": {
                "title": "Choisir le mode de fonctionnement",
                "input": {"type": "string", "enum": list(MODES)},
                "safe": False,
                "idempotent": True,
                "forms": [_form(base + "cmd", "invokeaction")],
            },
        },
        "events": {
            "status": {
                "title": "Statut de l'appareil (online/offline, LWT)",
                "data": {"type": "string", "enum": ["online", "offline"]},
                "forms": [_form(base + "status", "subscribeevent")],
            }
        },
    }


def build_actuator_announcement(device_id: str, zone_id: str, gateway_id: str, broker: str, prefix: str = "museum/v1") -> Dict[str, object]:
    """Corps attendu par POST /api/things : l'actionneur passe par la même découverte (pending -> active)."""
    return {
        "deviceId": device_id,
        "zoneId": zone_id,
        "gatewayId": gateway_id,
        "type": ACTUATOR_MODEL,
        "td": build_actuator_td(device_id, zone_id, gateway_id, broker, prefix),
    }


# ---------------------------------------------------------------------------------------------
# Logique de l'actionneur (sans réseau, testable)
# ---------------------------------------------------------------------------------------------

def _parse_time(value: object) -> Optional[datetime]:
    if not isinstance(value, str) or not value:
        return None
    try:
        parsed = datetime.fromisoformat(value.replace("Z", "+00:00"))
    except ValueError:
        return None
    return parsed if parsed.tzinfo else None


def _iso(moment: datetime) -> str:
    return moment.astimezone(timezone.utc).isoformat(timespec="milliseconds").replace("+00:00", "Z")


class SimulatedHvac:
    """État et règles de l'unité CVC simulée. Thread-safe (callbacks MQTT)."""

    def __init__(self, device_id: str, target_temperature: float = 21.0) -> None:
        self.device_id = device_id
        self.mode = "off"
        self.target_temperature = target_temperature
        self.last_command_id: Optional[str] = None
        self._acks: "OrderedDict[str, Dict[str, object]]" = OrderedDict()
        self._lock = threading.Lock()

    def state(self) -> Dict[str, object]:
        with self._lock:
            return {"mode": self.mode, "targetTemperature": self.target_temperature, "lastCommandId": self.last_command_id}

    def handle(self, raw: object, now: Optional[datetime] = None) -> Optional[Dict[str, object]]:
        """Applique une commande et renvoie l'acquittement à publier (None si le message est inexploitable).

        - commande expirée, inconnue, mal formée ou hors des bornes de la TD -> REJECTED avec la raison ;
        - même commandId reçu deux fois -> le même acquittement, sans réappliquer la commande ;
        - sinon -> DONE (application immédiate dans la simulation).
        """
        now = now or datetime.now(timezone.utc)
        command = self._decode(raw)
        if command is None:
            log.warning("commande illisible ignorée")
            return None
        command_id = command.get("commandId")
        try:
            command_id = str(uuid.UUID(str(command_id)))
        except (ValueError, TypeError, AttributeError):
            log.warning("commande sans commandId valide ignorée")
            return None
        with self._lock:
            previous = self._acks.get(command_id)
            if previous is not None:
                log.info("commande %s déjà traitée : même acquittement, rien n'est réappliqué", command_id)
                return dict(previous)
            reason = self._reject_reason(command, now)
            if reason is not None:
                ack = self._ack(command_id, "REJECTED", now, reason)
            else:
                action, value = command["action"], command["input"]
                if action == "setTargetTemperature":
                    self.target_temperature = float(value)
                else:
                    self.mode = value
                self.last_command_id = command_id
                ack = self._ack(command_id, "DONE", now)
            self._remember(command_id, ack)
        log.info("commande %s : %s%s", command_id, ack["status"], f" ({ack['reason']})" if "reason" in ack else "")
        return dict(ack)

    @staticmethod
    def _decode(raw: object) -> Optional[Mapping[str, object]]:
        if isinstance(raw, (bytes, bytearray)):
            if len(raw) > MAX_PAYLOAD_BYTES:
                return None
            try:
                raw = json.loads(raw.decode("utf-8"))
            except (UnicodeDecodeError, json.JSONDecodeError):
                return None
        return raw if isinstance(raw, Mapping) else None

    @staticmethod
    def _reject_reason(command: Mapping[str, object], now: datetime) -> Optional[str]:
        action, value = command.get("action"), command.get("input")
        issued, expires = _parse_time(command.get("issuedAt")), _parse_time(command.get("expiresAt"))
        if issued is None or expires is None:
            return "issuedAt et expiresAt doivent être des dates ISO 8601 avec fuseau"
        if expires <= issued:
            return "expiresAt doit suivre issuedAt"
        if now >= expires:
            return "commande expirée"
        if action not in ACTIONS:
            return "action inconnue"
        if action == "setTargetTemperature":
            if isinstance(value, bool) or not isinstance(value, (int, float)) or value != value:
                return "input doit être un nombre"
            if not (SETPOINT_MIN <= float(value) <= SETPOINT_MAX):
                return f"consigne hors des bornes de la TD [{SETPOINT_MIN:g}, {SETPOINT_MAX:g}] °C"
        elif value not in MODES:
            return "mode inconnu"
        return None

    def _ack(self, command_id: str, status: str, now: datetime, reason: Optional[str] = None) -> Dict[str, object]:
        ack: Dict[str, object] = {
            "commandId": command_id,
            "deviceId": self.device_id,
            "status": status,
            "appliedAt": _iso(now),
            "state": {"mode": self.mode, "targetTemperature": self.target_temperature, "lastCommandId": self.last_command_id},
        }
        if reason:
            ack["reason"] = reason
        return ack

    def _remember(self, command_id: str, ack: Dict[str, object]) -> None:
        self._acks[command_id] = ack
        while len(self._acks) > MAX_REMEMBERED_COMMANDS:
            self._acks.popitem(last=False)


# ---------------------------------------------------------------------------------------------
# Environnement simulé : scénario de démonstration et couplage physique
# ---------------------------------------------------------------------------------------------

@dataclass
class ClimateEnvironment:
    """Déplace les valeurs « centrales » du capteur simulé à chaque lecture.

    - heatwave / rapid_change : la température centrale monte progressivement vers sa cible ;
    - humidity_drift : l'humidité centrale monte vers humidity_drift_peak ;
    - recovery : la température centrale revient graduellement vers recovery_target_temperature ;
    - climatisation en cool/heat : la température centrale va vers la consigne d'au plus rate_per_reading,
      et l'emporte sur le scénario ;
    - couplage d'humidité (documenté, simplifié) : refroidir de 1 °C augmente l'humidité relative centrale
      de humidity_per_degree %, plafonnée à humidity_cap.
    Simulation ACCÉLÉRÉE pour la démonstration : ce n'est pas un modèle thermique réel.
    """

    hvac: Optional[SimulatedHvac] = None
    scenario: str = "off"
    heatwave_peak: float = 27.0
    heatwave_step: float = 0.2
    humidity_drift_peak: float = 68.0
    humidity_drift_step: float = 1.0
    rapid_change_peak: float = 27.0
    rapid_change_step: float = 0.8
    recovery_target_temperature: float = 21.0
    recovery_step: float = 0.4
    rate_per_reading: float = 0.3
    humidity_per_degree: float = 1.5
    humidity_cap: float = 70.0

    def adjust(self, centre: Dict[str, float]) -> None:
        state = self.hvac.state() if self.hvac is not None else None
        active = state is not None and state["mode"] in ("cool", "heat")
        if active:
            target = float(state["targetTemperature"])
            current = centre["temperature"]
            if state["mode"] == "cool" and current > target:
                step = min(self.rate_per_reading, current - target)
                centre["temperature"] = current - step
                centre["humidity"] = min(self.humidity_cap, centre["humidity"] + step * self.humidity_per_degree)
            elif state["mode"] == "heat" and current < target:
                centre["temperature"] = current + min(self.rate_per_reading, target - current)
        elif self.scenario == "heatwave" and centre["temperature"] < self.heatwave_peak:
            centre["temperature"] = min(self.heatwave_peak, centre["temperature"] + self.heatwave_step)
        elif self.scenario == "humidity_drift" and centre["humidity"] < self.humidity_drift_peak:
            centre["humidity"] = min(self.humidity_drift_peak, centre["humidity"] + self.humidity_drift_step)
        elif self.scenario == "rapid_change" and centre["temperature"] < self.rapid_change_peak:
            centre["temperature"] = min(self.rapid_change_peak, centre["temperature"] + self.rapid_change_step)
        elif self.scenario == "recovery" and centre["temperature"] > self.recovery_target_temperature:
            centre["temperature"] = max(
                self.recovery_target_temperature, centre["temperature"] - self.recovery_step
            )


# ---------------------------------------------------------------------------------------------
# Client MQTT de l'actionneur (seconde connexion, compte de l'actionneur)
# ---------------------------------------------------------------------------------------------

class ActuatorClient:
    """Connexion MQTT propre à l'actionneur : son propre compte (ACL %u), son statut et son LWT,
    l'annonce de sa TD, l'abonnement à SON topic cmd et la publication des acquittements."""

    def __init__(self, cfg, hvac: SimulatedHvac) -> None:
        import paho.mqtt.client as mqtt  # importé ici : la logique ci-dessus se teste sans paho

        from .thing import broker_uri

        self.cfg = cfg
        self.hvac = hvac
        act = cfg.actuator
        prefix = cfg.mqtt.topic_prefix
        self.cmd_topic = f"{prefix}/{cfg.zone_id}/{act.device_id}/cmd"
        self.ack_topic = f"{prefix}/{cfg.zone_id}/{act.device_id}/ack"
        self.status_topic = f"{prefix}/{cfg.zone_id}/{act.device_id}/status"
        self.td_topic = f"{prefix}/{cfg.zone_id}/{act.device_id}/td"
        self._announcement = build_actuator_announcement(act.device_id, cfg.zone_id, cfg.gateway_id, broker_uri(cfg), prefix)
        self._client = mqtt.Client(
            callback_api_version=mqtt.CallbackAPIVersion.VERSION2,
            client_id=f"{cfg.gateway_id}-{act.device_id}",
            protocol=mqtt.MQTTv311,
        )
        if act.username:
            self._client.username_pw_set(act.username, act.password)
        if cfg.mqtt.tls.enabled:
            self._client.tls_set(ca_certs=cfg.mqtt.tls.ca_certs)
        self._client.will_set(self.status_topic, payload=self._status("offline", reason="lwt"), qos=1, retain=True)
        self._client.reconnect_delay_set(min_delay=1, max_delay=30)
        self._client.on_connect = self._on_connect
        self._client.on_message = self._on_message

    def _status(self, status: str, **extra) -> str:
        body = {"status": status, "gatewayId": self.cfg.gateway_id, "deviceId": self.cfg.actuator.device_id}
        body.update(extra)
        return json.dumps(body, separators=(",", ":"))

    def _on_connect(self, client, userdata, flags, reason_code, properties=None):
        if reason_code.is_failure:
            log.error("connexion MQTT de l'actionneur refusée : %s", reason_code)
            return
        client.publish(self.status_topic, self._status("online", at=utc_now_iso()), qos=1, retain=True)
        if self.cfg.mqtt.announce_td:
            client.publish(self.td_topic, json.dumps(self._announcement, separators=(",", ":"), ensure_ascii=False),
                           qos=1, retain=True)
        client.subscribe(self.cmd_topic, qos=1)
        log.info("actionneur %s abonné à %s", self.cfg.actuator.device_id, self.cmd_topic)

    def _on_message(self, client, userdata, message):
        ack = self.hvac.handle(message.payload)
        if ack is not None:
            client.publish(self.ack_topic, json.dumps(ack, separators=(",", ":"), ensure_ascii=False), qos=1, retain=False)

    def start(self) -> None:
        self._client.connect_async(self.cfg.mqtt.host, self.cfg.mqtt.port, keepalive=self.cfg.mqtt.keepalive)
        self._client.loop_start()

    def stop(self) -> None:
        self._client.publish(self.status_topic, self._status("offline", reason="shutdown", at=utc_now_iso()), qos=1, retain=True)
        self._client.disconnect()
        self._client.loop_stop()
