"""
Module  : tests.test_actuator
Auteur  : P2 (intégration HITL), relecture P1
Date    : 2026-12-14
Version : 1.0
Rôle    : actionneur simulé : TD avec actions, validation des commandes, expiration,
          idempotence, acquittements, couplage physique avec le capteur simulé, scénario.
"""
import json
import uuid
from datetime import datetime, timedelta, timezone

import pytest

from gateway_agent.actuator import (
    ClimateEnvironment,
    SimulatedHvac,
    build_actuator_announcement,
    build_actuator_td,
)
from gateway_agent.config import ConfigError, build_config
from gateway_agent.simulator import SimulatedSensor
from tests.test_thing import middleware_rules

NOW = datetime(2026, 12, 14, 10, 0, tzinfo=timezone.utc)
SIM = {"gateway": {"id": "gw-sim", "zone_id": "salle-02", "device_id": "sim-bme280-02"}, "sensor": {"type": "simulated"}}


def command(action="setTargetTemperature", value=21.0, **overrides):
    body = {
        "commandId": str(uuid.uuid4()),
        "action": action,
        "input": value,
        "issuedAt": (NOW - timedelta(seconds=5)).isoformat().replace("+00:00", "Z"),
        "expiresAt": (NOW + timedelta(minutes=5)).isoformat().replace("+00:00", "Z"),
    }
    body.update(overrides)
    return body


# ---- Thing Description -------------------------------------------------------------------------

def test_actuator_td_declares_bounded_actions_and_passes_the_middleware_rules():
    td = build_actuator_td("sim-hvac-02", "salle-02", "gw-sim", "mqtt://localhost:1883")
    assert middleware_rules(td, "sim-hvac-02") == []
    actions = td["actions"]
    assert set(actions) == {"setTargetTemperature", "setMode"}
    assert actions["setTargetTemperature"]["input"] == {"type": "number", "unit": "°C", "minimum": 16.0, "maximum": 26.0}
    assert actions["setMode"]["input"]["enum"] == ["off", "cool", "heat", "fan"]
    assert actions["setMode"]["forms"][0]["href"] == "mqtt://localhost:1883/museum/v1/salle-02/sim-hvac-02/cmd"
    assert actions["setMode"]["forms"][0]["op"] == ["invokeaction"]
    assert set(td["properties"]) == {"mode", "targetTemperature", "lastCommandId"}
    announcement = build_actuator_announcement("sim-hvac-02", "salle-02", "gw-sim", "mqtt://localhost:1883")
    assert (announcement["deviceId"], announcement["zoneId"], announcement["gatewayId"], announcement["type"]) == (
        "sim-hvac-02", "salle-02", "gw-sim", "hvac")
    json.dumps(announcement)  # sérialisable tel quel


# ---- Commandes ----------------------------------------------------------------------------------

def test_valid_commands_are_applied_and_acknowledged_done():
    hvac = SimulatedHvac("sim-hvac-02")
    mode = command("setMode", "cool")
    ack = hvac.handle(json.dumps(mode).encode(), NOW)
    assert ack["status"] == "DONE" and ack["commandId"] == mode["commandId"]
    assert ack["deviceId"] == "sim-hvac-02"
    assert ack["appliedAt"].endswith("Z")
    setpoint = command(value=22.5)
    ack = hvac.handle(setpoint, NOW)
    assert ack["status"] == "DONE"
    assert ack["state"] == {"mode": "cool", "targetTemperature": 22.5, "lastCommandId": setpoint["commandId"]}
    assert hvac.state()["targetTemperature"] == 22.5


def test_the_same_command_is_applied_only_once():
    hvac = SimulatedHvac("sim-hvac-02")
    first = command(value=20.0)
    ack1 = hvac.handle(first, NOW)
    hvac.handle(command(value=23.0), NOW)
    ack2 = hvac.handle(first, NOW + timedelta(seconds=30))  # renvoi QoS 1 du même commandId
    assert ack2 == ack1
    assert hvac.state()["targetTemperature"] == 23.0, "le renvoi ne réapplique pas l'ancienne consigne"


@pytest.mark.parametrize(
    "body,reason",
    [
        (command(value=15.9), "bornes de la TD"),
        (command(value=26.1), "bornes de la TD"),
        (command(value="21"), "nombre"),
        (command(value=True), "nombre"),
        (command("setMode", "dehumidify"), "mode inconnu"),
        (command("reboot", None), "action inconnue"),
        (command(expiresAt=(NOW - timedelta(seconds=1)).isoformat()), "expirée"),
        (command(expiresAt=(NOW - timedelta(minutes=10)).isoformat(), issuedAt=(NOW - timedelta(minutes=20)).isoformat()), "expirée"),
        (command(issuedAt="hier"), "ISO 8601"),
        (command(expiresAt="2026-12-14T10:05:00"), "ISO 8601"),  # sans fuseau
        (command(expiresAt=(NOW - timedelta(minutes=1)).isoformat(), issuedAt=NOW.isoformat()), "suivre"),
    ],
)
def test_invalid_or_expired_commands_are_rejected_with_a_reason(body, reason):
    hvac = SimulatedHvac("sim-hvac-02")
    ack = hvac.handle(body, NOW)
    assert ack["status"] == "REJECTED"
    assert reason in ack["reason"]
    assert hvac.state() == {"mode": "off", "targetTemperature": 21.0, "lastCommandId": None}


@pytest.mark.parametrize("raw", [b"not json", b"[]", b"\xff\xfe", b"{}", json.dumps({"commandId": "x"}).encode(), b"x" * 5000])
def test_unreadable_messages_get_no_acknowledgement(raw):
    assert SimulatedHvac("sim-hvac-02").handle(raw, NOW) is None


# ---- Couplage physique et scénario -------------------------------------------------------------------

def test_heatwave_scenario_raises_the_simulated_room_temperature():
    sensor = SimulatedSensor(seed=3, environment=ClimateEnvironment(scenario="heatwave", heatwave_peak=27.0, heatwave_step=0.2))
    readings = [sensor.read()["temperature"] for _ in range(200)]
    assert max(readings[-20:]) > 25.5
    assert all(r < 28.5 for r in readings)


def test_cooling_brings_the_simulated_temperature_down_and_raises_humidity():
    hvac = SimulatedHvac("sim-hvac-02")
    env = ClimateEnvironment(hvac=hvac, scenario="heatwave")
    sensor = SimulatedSensor(seed=4, environment=env)
    for _ in range(200):
        sensor.read()
    hot = sensor.read()
    assert hot["temperature"] > 25.5
    hvac.handle(command("setMode", "cool"), NOW)
    hvac.handle(command(value=21.0), NOW)
    readings = [sensor.read() for _ in range(150)]
    assert readings[-1]["temperature"] < 22.0
    assert max(r["humidity"] for r in readings) > hot["humidity"]
    assert all(r["humidity"] <= 75 for r in readings)


def test_without_environment_the_simulator_behaves_as_before():
    plain, with_none = SimulatedSensor(seed=7), SimulatedSensor(seed=7, environment=None)
    assert [plain.read() for _ in range(20)] == [with_none.read() for _ in range(20)]
    off = SimulatedSensor(seed=7, environment=ClimateEnvironment(hvac=SimulatedHvac("sim-hvac-02")))
    assert [SimulatedSensor(seed=7).read() for _ in range(1)] == [off.read() for _ in range(1)]


def test_mode_off_lets_the_scenario_continue_and_heat_moves_up():
    hvac = SimulatedHvac("sim-hvac-02")
    env = ClimateEnvironment(hvac=hvac, scenario="off")
    centre = {"temperature": 18.0, "humidity": 50.0, "pressure": 1013.0}
    hvac.handle(command("setMode", "heat"), NOW)
    hvac.handle(command(value=20.0), NOW)
    for _ in range(3):
        env.adjust(centre)
    assert centre["temperature"] == pytest.approx(18.9)
    for _ in range(20):
        env.adjust(centre)
    assert centre["temperature"] == pytest.approx(20.0)


# ---- Configuration -------------------------------------------------------------------------------

def test_actuator_and_scenario_configuration():
    cfg = build_config({**SIM, "actuator": {"device_id": "sim-hvac-02"}, "simulation": {"scenario": "heatwave"}},
                       {"MQTT_ACTUATOR_USERNAME": "sim-hvac-02", "MQTT_ACTUATOR_PASSWORD": "secret-from-env"})
    assert cfg.actuator.device_id == "sim-hvac-02"
    assert cfg.actuator.username == "sim-hvac-02" and cfg.actuator.password == "secret-from-env"
    assert cfg.simulation.scenario == "heatwave"
    plain = build_config(SIM, {})
    assert plain.actuator is None and plain.simulation.scenario == "off"
    assert build_config({**SIM, "actuator": {"enabled": False}}, {}).actuator is None
    assert build_config(SIM, {"SIMULATION_SCENARIO": "heatwave"}).simulation.scenario == "heatwave"


@pytest.mark.parametrize(
    "extra",
    [
        {"actuator": {"device_id": "hvac-02"}},  # pas de préfixe sim-
        {"actuator": {"device_id": "sim hvac"}},
        {"actuator": {"rate_per_reading": 0}},
        {"simulation": {"scenario": "storm"}},
        {"simulation": {"heatwave_peak": 60}},
    ],
)
def test_invalid_actuator_or_scenario_settings_are_rejected(extra):
    with pytest.raises(ConfigError):
        build_config({**SIM, **extra}, {})


def test_a_real_gateway_cannot_drive_a_simulated_actuator_or_scenario():
    real = {"gateway": {"id": "gw-01", "zone_id": "salle-01", "device_id": "bme280-01"}, "sensor": {"type": "bme280"}}
    with pytest.raises(ConfigError):
        build_config({**real, "actuator": {"device_id": "sim-hvac-01"}}, {})
    with pytest.raises(ConfigError):
        build_config({**real, "simulation": {"scenario": "heatwave"}}, {})


# ---- Client MQTT (sans broker) -------------------------------------------------------------------

class _FakeClient:
    def __init__(self):
        self.published, self.subscribed = [], []

    def publish(self, topic, payload, qos=0, retain=False):
        self.published.append((topic, payload, qos, retain))

    def subscribe(self, topic, qos=0):
        self.subscribed.append((topic, qos))


class _Message:
    def __init__(self, payload):
        self.payload = payload


class _Ok:
    is_failure = False


def test_actuator_client_uses_its_own_topics_and_publishes_acknowledgements():
    from gateway_agent.actuator import ActuatorClient

    cfg = build_config({**SIM, "actuator": {"device_id": "sim-hvac-02"}}, {})
    hvac = SimulatedHvac("sim-hvac-02")
    client = ActuatorClient(cfg, hvac)
    assert client.cmd_topic == "museum/v1/salle-02/sim-hvac-02/cmd"
    assert client.ack_topic == "museum/v1/salle-02/sim-hvac-02/ack"

    fake = _FakeClient()
    client._on_connect(fake, None, None, _Ok())
    assert fake.subscribed == [("museum/v1/salle-02/sim-hvac-02/cmd", 1)]
    topics = [p[0] for p in fake.published]
    assert topics == ["museum/v1/salle-02/sim-hvac-02/status", "museum/v1/salle-02/sim-hvac-02/td"]
    announcement = json.loads(fake.published[1][1])
    assert announcement["deviceId"] == "sim-hvac-02" and "actions" in announcement["td"]

    fake.published.clear()
    real_now = datetime.now(timezone.utc)
    body = command("setMode", "cool", issuedAt=real_now.isoformat(), expiresAt=(real_now + timedelta(minutes=5)).isoformat())
    client._on_message(fake, None, _Message(json.dumps(body).encode()))
    topic, payload, qos, retain = fake.published[0]
    assert (topic, qos, retain) == ("museum/v1/salle-02/sim-hvac-02/ack", 1, False)
    assert json.loads(payload)["status"] == "DONE"

    fake.published.clear()
    client._on_message(fake, None, _Message(b"garbage"))
    assert fake.published == [], "aucun acquittement pour un message illisible"
