# IoT simulator baseline

## Scope and source inspected

This baseline records the existing IoT implementation before Member A's simulator work. It was prepared by reading the gateway, Node-RED, and project audit files; it is not a fresh runtime or end-to-end verification.

Inspected areas:

- `gateway-agent/src/gateway_agent/simulator.py`
- `gateway-agent/src/gateway_agent/actuator.py`
- `gateway-agent/src/gateway_agent/config.py`
- `gateway-agent/src/gateway_agent/agent.py`
- `gateway-agent/src/gateway_agent/measurement.py`
- `gateway-agent/tests/test_config.py`, `test_sensor.py`, and `test_measurement.py`
- `gateway-agent/config.simulated.yaml.example`
- `node-red/flows.json` and `node-red/README.md`
- `DOCS/P1_IOT_AUDIT.md`

## Existing simulator behavior

| Area | Current behavior in source |
|---|---|
| Simulated sensor | `SimulatedSensor` starts near 21 °C, 48% relative humidity, and 1013 hPa. A seeded Python random generator adds bounded noise and pulls values toward a mutable center. |
| Physical validation bounds | Temperature −40…85 °C; humidity 0…100%; pressure 300…1100 hPa. The generator clamps to these bounds. |
| Existing environmental scenarios | `off` (default) and `heatwave`. `ClimateEnvironment` gradually raises its temperature center by `heatwave_step` per reading until `heatwave_peak`. Configuration permits peaks 18…40 °C and steps 0.01…2 °C. |
| Simulated actuator | Optional simulated HVAC, separately identified (default `sim-hvac-02`). Cooling/heating adjusts the temperature center; humidity response is deliberately simplified and documented as accelerated simulation. |
| Sampling interval | Defaults to 10 seconds; configuration requires at least 1 second. |
| Timestamp | `build_measurements` assigns one current UTC timestamp with `Z` to all properties from a sensor reading. It creates a distinct UUID `measurementId` per property. |
| Telemetry shape | `measurementId`, `deviceId`, `zoneId`, `gatewayId`, `property`, `value`, `unit`, `observedAt`, `quality`. The gateway does not send `source` or `receivedAt`; Node-RED/backend assign those. |
| Provenance protection | Simulated type requires a `gw-sim*` gateway ID or `sim-*` device ID. Conversely, a hardware type cannot use those reserved simulated names. Node-RED derives `source=simulated` from those identifiers. |
| MQTT path | Gateway publishes telemetry at QoS 1 to `museum/v1/{zoneId}/{deviceId}/telemetry`; Node-RED validates it, forwards to the ingestion API, retries transient failures with the same measurement ID, and logs permanent rejects. |

## Current automated coverage (reported, not rerun here)

`DOCS/P1_IOT_AUDIT.md` reports 39 gateway tests and 31 Node-RED flow tests. The inspected sensor tests assert physical bounds over repeated readings and plausible variation. Measurement tests assert UTC `Z` formatting, a shared timestamp across properties, distinct UUIDs, and dropping non-finite/unknown values. Config tests assert simulated identity rules.

These counts are inherited from the audit report and should be refreshed by the implementation phase's targeted test run. They do not prove the live broker/API/MongoDB/dashboard path.

## Identified simulator gap

Only the `off` and `heatwave` environmental scenarios are currently configurable. Heatwave is a gradual increase in the simulated temperature center; it does not model a calibrated physical room, and noise may mean a reading does not cross a chosen backend threshold at an exact reading count. There are no separate named humidity-drift, rapid-change, or recovery scenario modes in `SimulationConfig` at this baseline.

The simulator already has stochastic normal variation, so the planned work should add explicit reproducible scenario profiles while preserving the current default and `heatwave` configuration. Scenarios must remain separate from the real BME280 driver and must keep simulated device/gateway identity.

## Contract and safety invariants for follow-up work

1. Do not change the API telemetry schema or Node-RED ownership of `source` and `receivedAt` without an agreed cross-team contract change.
2. Preserve UTC `observedAt` and one timestamp per physical/simulated sensor sample; each property keeps its own UUID.
3. Keep simulated bounds within the backend's physical range checks. If fault injection needs an invalid value, make it an explicit invalid-message scenario that proves rejection rather than silently widening accepted sensor bounds.
4. Keep `gw-sim*` / `sim-*` identity so simulated data cannot appear as real.
5. Describe accelerated HVAC coupling as a demo model, not physical or predictive room dynamics.
6. Treat local tests, a live MQTT round trip, MongoDB persistence, dashboard display, and production evidence as separate verification levels.

## Planned scenario contract

The implementation phase will evaluate named, selectable scenarios for:

- normal bounded variation (existing `off` baseline retained);
- gradual temperature rise (`heatwave` compatibility retained);
- humidity drift;
- rapid but physically bounded change;
- gradual recovery to a configured baseline;
- optional stale/offline behavior only if it can be represented and verified without falsifying telemetry timestamps.

The scenario design should be deterministic when seeded, configurable without source edits, and compatible with the existing measurement payload and actuator path.
