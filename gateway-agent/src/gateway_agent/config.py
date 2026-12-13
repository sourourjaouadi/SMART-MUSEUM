"""
Module  : gateway_agent.config
Auteur  : P1 (passerelle, MQTT, Node-RED)
Date    : 2026-11-01
Version : 1.1
Rôle    : chargement et validation de la configuration (tâche A4).
          Aucun secret dans le fichier : identifiants MQTT uniquement par
          variables d'environnement.
"""

from __future__ import annotations

import os
import re
from dataclasses import dataclass, field
from typing import Any, Mapping, Optional

import yaml

# Même règle que le contrat d'API (backend) : 1 à 64 caractères.
ID_PATTERN = re.compile(r"^[A-Za-z0-9._-]{1,64}$")
SENSOR_TYPES = ("bme280", "fake", "simulated")


class ConfigError(ValueError):
    """Configuration invalide : le message est destiné à l'utilisateur."""


@dataclass(frozen=True)
class TlsConfig:
    enabled: bool = False
    ca_certs: Optional[str] = None


@dataclass(frozen=True)
class MqttConfig:
    host: str = "localhost"
    port: int = 1883
    keepalive: int = 30
    qos: int = 1
    topic_prefix: str = "museum/v1"
    username: Optional[str] = None  # jamais lu dans le fichier
    password: Optional[str] = None  # jamais lu dans le fichier
    tls: TlsConfig = field(default_factory=TlsConfig)
    announce_td: bool = True  # publier la Thing Description sur .../td à chaque connexion


@dataclass(frozen=True)
class SensorConfig:
    type: str = "bme280"
    i2c_bus: int = 1
    i2c_address: int = 0x76
    interval_seconds: float = 10.0


@dataclass(frozen=True)
class ActuatorConfig:
    """Unité de climatisation SIMULÉE pilotée par MQTT (cmd/ack), dans la zone du capteur simulé."""

    device_id: str = "sim-hvac-02"
    rate_per_reading: float = 0.3
    humidity_per_degree: float = 1.5
    username: Optional[str] = None  # MQTT_ACTUATOR_USERNAME, jamais lu dans le fichier
    password: Optional[str] = None  # MQTT_ACTUATOR_PASSWORD, jamais lu dans le fichier


@dataclass(frozen=True)
class SimulationConfig:
    """Scénario de démonstration : off (défaut) ou heatwave (la salle monte vers heatwave_peak °C)."""

    scenario: str = "off"
    heatwave_peak: float = 27.0
    heatwave_step: float = 0.2


SCENARIOS = ("off", "heatwave")


@dataclass(frozen=True)
class Config:
    gateway_id: str
    zone_id: str
    device_id: str
    sensor: SensorConfig
    mqtt: MqttConfig
    log_level: str = "INFO"
    actuator: Optional[ActuatorConfig] = None
    simulation: SimulationConfig = field(default_factory=SimulationConfig)

    @property
    def is_simulated(self) -> bool:
        return self.sensor.type in ("fake", "simulated")

    def topic(self, suffix: str) -> str:
        """museum/v1/{zoneId}/{deviceId}/{suffix}"""
        return f"{self.mqtt.topic_prefix}/{self.zone_id}/{self.device_id}/{suffix}"


def _check_id(name: str, value: Any) -> str:
    if not isinstance(value, str) or not ID_PATTERN.match(value):
        raise ConfigError(
            f"{name} invalide ({value!r}) : 1 à 64 caractères parmi lettres, chiffres, '.', '_' et '-'."
        )
    return value


def _bool(name: str, value: Any) -> bool:
    if isinstance(value, bool):
        return value
    text = str(value).strip().lower()
    if text in ("1", "true", "yes", "on"):
        return True
    if text in ("0", "false", "no", "off"):
        return False
    raise ConfigError(f"{name} doit valoir true ou false ({value!r}).")


def _is_sim_name(gateway_id: str, device_id: str) -> bool:
    return gateway_id.startswith("gw-sim") or device_id.startswith("sim-")


def build_config(raw: Mapping[str, Any], env: Mapping[str, str]) -> Config:
    """Construit la configuration à partir du YAML (raw) et de l'environnement (env).

    L'environnement l'emporte sur le fichier.
    """
    gw = dict(raw.get("gateway") or {})
    sn = dict(raw.get("sensor") or {})
    mq = dict(raw.get("mqtt") or {})
    tl = dict(mq.get("tls") or {})
    lg = dict(raw.get("logging") or {})

    gateway_id = _check_id("gateway.id", env.get("GATEWAY_ID", gw.get("id", "gw-01")))
    zone_id = _check_id("gateway.zone_id", env.get("ZONE_ID", gw.get("zone_id", "salle-01")))
    device_id = _check_id("gateway.device_id", env.get("DEVICE_ID", gw.get("device_id", "bme280-01")))

    sensor_type = str(env.get("SENSOR_TYPE", sn.get("type", "bme280")))
    if sensor_type not in SENSOR_TYPES:
        raise ConfigError(f"sensor.type invalide ({sensor_type!r}) : {', '.join(SENSOR_TYPES)}.")
    try:
        interval = float(env.get("INTERVAL_SECONDS", sn.get("interval_seconds", 10)))
        i2c_bus = int(sn.get("i2c_bus", 1))
        i2c_address = int(sn.get("i2c_address", 0x76))
        port = int(env.get("MQTT_PORT", mq.get("port", 1883)))
        keepalive = int(mq.get("keepalive", 30))
        qos = int(mq.get("qos", 1))
    except (TypeError, ValueError) as exc:
        raise ConfigError(f"valeur numérique invalide dans la configuration : {exc}") from exc
    if interval < 1:
        raise ConfigError("sensor.interval_seconds doit être au moins 1.")
    if qos not in (0, 1, 2):
        raise ConfigError("mqtt.qos doit valoir 0, 1 ou 2.")
    if not (1 <= port <= 65535):
        raise ConfigError("mqtt.port invalide.")
    if keepalive < 5:
        raise ConfigError("mqtt.keepalive doit être au moins 5 secondes.")

    host = str(env.get("MQTT_HOST", mq.get("host", "localhost")))
    if not host:
        raise ConfigError("mqtt.host ne peut pas être vide.")
    prefix = str(mq.get("topic_prefix", "museum/v1")).strip("/")
    if not prefix or "+" in prefix or "#" in prefix:
        raise ConfigError("mqtt.topic_prefix invalide (caractères génériques interdits).")

    tls_enabled = _bool("mqtt.tls.enabled", env.get("MQTT_TLS_ENABLED", tl.get("enabled", False)))
    ca_certs = env.get("MQTT_TLS_CA_CERTS") or tl.get("ca_certs") or None
    announce_td = _bool("mqtt.announce_td", env.get("ANNOUNCE_TD", mq.get("announce_td", True)))

    # Garde-fou d'honnêteté : une mesure simulée ne doit jamais passer pour réelle.
    simulated_type = sensor_type in ("fake", "simulated")
    simulated_name = _is_sim_name(gateway_id, device_id)
    if simulated_type and not simulated_name:
        raise ConfigError(
            "Un capteur simulé doit utiliser un gateway.id 'gw-sim...' ou un device_id 'sim-...' "
            "pour que Node-RED l'étiquette 'simulated'."
        )
    if not simulated_type and simulated_name:
        raise ConfigError(
            "Un identifiant simulé ('gw-sim...' ou 'sim-...') est réservé à un capteur de type "
            "'fake' ou 'simulated'."
        )

    actuator, simulation = _simulation(raw, env, simulated_type, zone_id)

    return Config(
        gateway_id=gateway_id,
        zone_id=zone_id,
        device_id=device_id,
        sensor=SensorConfig(type=sensor_type, i2c_bus=i2c_bus, i2c_address=i2c_address, interval_seconds=interval),
        mqtt=MqttConfig(
            host=host,
            port=port,
            keepalive=keepalive,
            qos=qos,
            topic_prefix=prefix,
            username=env.get("MQTT_USERNAME") or None,
            password=env.get("MQTT_PASSWORD") or None,
            tls=TlsConfig(enabled=tls_enabled, ca_certs=ca_certs),
            announce_td=announce_td,
        ),
        log_level=str(env.get("LOG_LEVEL", lg.get("level", "INFO"))).upper(),
        actuator=actuator,
        simulation=simulation,
    )


def _number(name: str, value: Any, low: float, high: float) -> float:
    try:
        number = float(value)
    except (TypeError, ValueError) as exc:
        raise ConfigError(f"{name} doit être un nombre.") from exc
    if not (low <= number <= high):
        raise ConfigError(f"{name} doit être entre {low:g} et {high:g}.")
    return number


def _simulation(raw: Mapping[str, Any], env: Mapping[str, str], simulated_type: bool, zone_id: str):
    """Sections facultatives « actuator » et « simulation » : réservées à un capteur simulé."""
    ac = raw.get("actuator")
    sm = dict(raw.get("simulation") or {})
    scenario = str(env.get("SIMULATION_SCENARIO", sm.get("scenario", "off")))
    if scenario not in SCENARIOS:
        raise ConfigError(f"simulation.scenario invalide ({scenario!r}) : {', '.join(SCENARIOS)}.")
    simulation = SimulationConfig(
        scenario=scenario,
        heatwave_peak=_number("simulation.heatwave_peak", sm.get("heatwave_peak", 27.0), 18.0, 40.0),
        heatwave_step=_number("simulation.heatwave_step", sm.get("heatwave_step", 0.2), 0.01, 2.0),
    )
    if scenario != "off" and not simulated_type:
        raise ConfigError("simulation.scenario est réservé à un capteur simulé.")
    if not ac:
        return None, simulation
    ac = dict(ac)
    if not _bool("actuator.enabled", ac.get("enabled", True)):
        return None, simulation
    if not simulated_type:
        raise ConfigError("L'actionneur simulé est réservé à une passerelle simulée (capteur 'simulated').")
    device_id = _check_id("actuator.device_id", ac.get("device_id", "sim-hvac-02"))
    if not device_id.startswith("sim-"):
        raise ConfigError("actuator.device_id doit commencer par 'sim-' : seuls des actionneurs simulés sont pilotés.")
    actuator = ActuatorConfig(
        device_id=device_id,
        rate_per_reading=_number("actuator.rate_per_reading", ac.get("rate_per_reading", 0.3), 0.01, 2.0),
        humidity_per_degree=_number("actuator.humidity_per_degree", ac.get("humidity_per_degree", 1.5), 0.0, 10.0),
        username=env.get("MQTT_ACTUATOR_USERNAME") or None,
        password=env.get("MQTT_ACTUATOR_PASSWORD") or None,
    )
    return actuator, simulation


def load_config(path: Optional[str], env: Optional[Mapping[str, str]] = None) -> Config:
    env = os.environ if env is None else env
    raw: Mapping[str, Any] = {}
    if path:
        try:
            with open(path, "r", encoding="utf-8") as handle:
                raw = yaml.safe_load(handle) or {}
        except FileNotFoundError as exc:
            raise ConfigError(f"fichier de configuration introuvable : {path}") from exc
        except yaml.YAMLError as exc:
            raise ConfigError(f"YAML invalide dans {path} : {exc}") from exc
        if not isinstance(raw, dict):
            raise ConfigError(f"{path} doit contenir un objet YAML.")
    return build_config(raw, env)
