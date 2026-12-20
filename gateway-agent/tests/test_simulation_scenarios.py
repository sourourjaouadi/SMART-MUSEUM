"""Regression coverage for deterministic, bounded museum climate scenarios."""

import re

import pytest

from gateway_agent.actuator import ClimateEnvironment
from gateway_agent.config import ConfigError, build_config
from gateway_agent.measurement import build_measurements
from gateway_agent.sensor import open_sensor

SIMULATED_CONFIG = {
    "gateway": {"id": "gw-sim", "zone_id": "salle-02", "device_id": "sim-bme280-02"},
    "sensor": {"type": "simulated", "interval_seconds": 10},
}
PHYSICAL_BOUNDS = {"temperature": (-40.0, 85.0), "humidity": (0.0, 100.0), "pressure": (300.0, 1100.0)}


def scenario_sensor(scenario, seed=42, extra=None, env=None):
    raw = {**SIMULATED_CONFIG, "simulation": {"scenario": scenario, "seed": seed, **(extra or {})}}
    cfg = build_config(raw, env or {})
    sim = cfg.simulation
    environment = ClimateEnvironment(
        scenario=sim.scenario,
        heatwave_peak=sim.heatwave_peak,
        heatwave_step=sim.heatwave_step,
        humidity_drift_peak=sim.humidity_drift_peak,
        humidity_drift_step=sim.humidity_drift_step,
        rapid_change_peak=sim.rapid_change_peak,
        rapid_change_step=sim.rapid_change_step,
        recovery_target_temperature=sim.recovery_target_temperature,
        recovery_step=sim.recovery_step,
    )
    return cfg, open_sensor(cfg, environment)


def test_new_scenarios_trend_toward_their_expected_outcome_and_stay_in_physical_ranges():
    cases = [
        ("heatwave", "temperature", False),
        ("humidity_drift", "humidity", False),
        ("rapid_change", "temperature", False),
        ("recovery", "temperature", True),
    ]
    for scenario, property_name, descending in cases:
        _, sensor = scenario_sensor(scenario)
        readings = [sensor.read() for _ in range(45)]
        series = [reading[property_name] for reading in readings]
        assert (series[-1] < series[0]) if descending else (series[-1] > series[0])
        for reading in readings:
            for prop, (low, high) in PHYSICAL_BOUNDS.items():
                assert low <= reading[prop] <= high


def test_seeded_scenarios_are_repeatable_and_rapid_change_is_faster_than_heatwave():
    def temperature_series(scenario):
        _, sensor = scenario_sensor(scenario, seed=17)
        return [sensor.read()["temperature"] for _ in range(45)]

    heat_a, heat_b = temperature_series("heatwave"), temperature_series("heatwave")
    rapid_a, rapid_b = temperature_series("rapid_change"), temperature_series("rapid_change")
    assert heat_a == heat_b
    assert rapid_a == rapid_b
    assert rapid_a[-1] > heat_a[-1]


def test_humidity_drift_crosses_the_development_warning_boundary():
    _, sensor = scenario_sensor("humidity_drift")
    humidity = [sensor.read()["humidity"] for _ in range(45)]
    assert max(humidity) > 60.0


def test_recovery_profile_starts_above_threshold_then_returns_below_hysteresis():
    _, sensor = scenario_sensor("recovery")
    temperatures = [sensor.read()["temperature"] for _ in range(45)]
    assert temperatures[0] > 24.0
    assert temperatures[-1] < 23.5


def test_seed_from_environment_overrides_file_value_and_unseeded_default_is_randomized():
    cfg, _ = scenario_sensor("off", seed=7, env={"SIMULATION_SEED": "42"})
    assert cfg.simulation.seed == 42
    assert build_config(SIMULATED_CONFIG, {}).simulation.seed is None


@pytest.mark.parametrize("seed", [True, 1.5, "not-a-seed"])
def test_invalid_simulation_seeds_are_rejected(seed):
    raw = {**SIMULATED_CONFIG, "simulation": {"scenario": "off", "seed": seed}}
    with pytest.raises(ConfigError, match="simulation.seed"):
        build_config(raw, {})


@pytest.mark.parametrize(
    ("scenario", "settings"),
    [
        ("humidity_drift", {"humidity_drift_peak": 48.0}),
        ("rapid_change", {"rapid_change_peak": 21.0}),
        ("recovery", {"recovery_start_temperature": 21.0, "recovery_target_temperature": 21.0}),
    ],
)
def test_scenario_targets_must_move_away_from_their_initial_conditions(scenario, settings):
    raw = {**SIMULATED_CONFIG, "simulation": {"scenario": scenario, **settings}}
    with pytest.raises(ConfigError):
        build_config(raw, {})


def test_scenario_measurements_preserve_timestamp_ids_and_simulated_provenance_boundary():
    cfg, sensor = scenario_sensor("heatwave")
    measurements = build_measurements(
        sensor.read(), device_id=cfg.device_id, zone_id=cfg.zone_id, gateway_id=cfg.gateway_id
    )
    assert {m["deviceId"] for m in measurements} == {"sim-bme280-02"}
    assert {m["gatewayId"] for m in measurements} == {"gw-sim"}
    assert len({m["observedAt"] for m in measurements}) == 1
    assert re.fullmatch(r"\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z", measurements[0]["observedAt"])
    assert len({m["measurementId"] for m in measurements}) == len(measurements)
    assert all("source" not in m and "receivedAt" not in m for m in measurements)
