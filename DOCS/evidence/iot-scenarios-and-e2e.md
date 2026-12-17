# IoT scenario and end-to-end walkthrough

This guide prepares a repeatable **simulated** sensor demonstration. It does not claim that a Raspberry Pi/BME280, production deployment, external notifications, or every database CRUD operation has been verified. Use the isolated local MongoDB sandbox and development services; coordinate with the AWS owner before using any shared environment.

## 1. What the scenarios do

The gateway simulator emits temperature, relative humidity, and pressure. Each sensor read becomes one measurement per property, sharing one UTC `observedAt` timestamp and receiving a distinct `measurementId`. Node-RED, not the gateway, assigns `source`; the `gw-sim`/`sim-` identity means the stored source must be `simulated`.

Scenario changes are **accelerated demonstration profiles**, not a calibrated room model. `rapid_change` intentionally creates a quick, bounded temperature fault for a short presentation. Use `heatwave` when a slower rise is useful. Leave sampling at the configured interval unless there is a specific reason to change it.

| Scenario | Expected behavior | Good use |
|---|---|---|
| `off` | Small bounded variation around the normal baseline. This is the backward-compatible default. | Normal monitoring / stable baseline. |
| `heatwave` | Temperature center rises toward `heatwave_peak` by `heatwave_step` per sample. | Gradual temperature anomaly. |
| `humidity_drift` | Relative humidity rises toward `humidity_drift_peak` by `humidity_drift_step` per sample. | Humidity alert without implying a temperature-control action. |
| `rapid_change` | Temperature rises faster toward `rapid_change_peak` by `rapid_change_step` per sample. | Short, visible warning/critical alert scenario. |
| `recovery` | Starts at `recovery_start_temperature`, then lowers gradually toward `recovery_target_temperature`. | Reopen a still-active alert after restarting the simulated gateway and show recovery/resolution. |

The default values in `config.simulated.yaml.example` are chosen to exceed the development temperature/humidity warning limits during a demonstration. Actual alert timing depends on sample interval, configured zone thresholds, alert breach count, and the existing climate evaluator. Verify those settings in the selected demo environment.

To repeat a profile exactly, set `seed` under `simulation` (or `SIMULATION_SEED` in the environment). The unset default retains randomized variation. The simulator and HVAC response are accelerated and should never be described as real building physics.

## 2. Preconditions

- Use `middleware/docker-compose.m2-sandbox.yml` for an isolated local MongoDB database (`museum_m2_sandbox`, port 27018). Do not point this walkthrough at a production database.
- Start the local middleware/WildFly development deployment and the Client/Admin PWAs using [`deployment/README.md`](../../deployment/README.md). Confirm the API health endpoint is healthy before sending telemetry.
- Configure root `.env` and local middleware development settings using the documented initializer. The Node-RED ingestion token and middleware token must match. Keep all values local and ignored; do not paste them into this document or terminal screenshots.
- Start the root Mosquitto + Node-RED stack following [`node-red/README.md`](../../node-red/README.md). Confirm Node-RED can reach the API from its container.
- Use the already-approved simulated device `sim-bme280-02` in `salle-02`, or approve it as ADMIN if the demo environment has it pending. Do not use a real device ID for simulation.
- Have a CLIENT authorized for `salle-02` and an ADMIN account. Do not put credentials in the evidence report.

## 3. Start the simulated gateway

From the repository root, in PowerShell:

```powershell
Copy-Item gateway-agent\config.simulated.yaml.example gateway-agent\config.demo.yaml
Push-Location gateway-agent
python -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r requirements.txt
$env:SIMULATION_SCENARIO = 'rapid_change'
$env:SIMULATION_SEED = '42'
$env:PYTHONPATH = 'src'
.\.venv\Scripts\python.exe -m gateway_agent --config config.demo.yaml
```

`config.demo.yaml` is ignored by Git. It uses the simulated device/gateway identity and local broker settings from the example. Environment variables override the YAML. The agent log should include `[SIMULATED]` and the selected scenario; it must not print credentials. Leave the gateway running while observing the UI.

To change scenario, stop the agent with Ctrl+C, set the new `SIMULATION_SCENARIO`, and restart it. Examples: `humidity_drift`, `heatwave`, and `recovery`. Recovery deliberately starts at the configured elevated temperature each time it starts. Allow enough readings for the configured breach count and hysteresis to take effect.

To smoke-check only the sensor without publishing, stop the full agent and run:

```powershell
$env:SIMULATION_SCENARIO = 'off'
$env:PYTHONPATH = 'src'
.\.venv\Scripts\python.exe -m gateway_agent --config config.demo.yaml --once --no-mqtt
```

## 4. Observe each hop

### Gateway and MQTT

Record a UTC wall-clock observation and the chosen scenario/seed. Confirm the agent logs values under `[SIMULATED]`. The telemetry topic is:

```text
museum/v1/salle-02/sim-bme280-02/telemetry
```

The payload contains `measurementId`, `observedAt`, device/zone/gateway IDs, property, value, unit, and quality. The gateway intentionally does not set `source` or `receivedAt`.

### Node-RED

In the Node-RED debug sidebar or container logs, confirm each valid event passes validation and is sent to the API. Confirm rejected payloads, if deliberately tested, are logged and not forwarded. Transient network/5xx retries use the same measurement ID; permanent validation/authorization errors are not retried indefinitely.

```powershell
docker compose logs --tail 100 nodered
```

For the malformed-message case, use the documented `TEST JSON casse` inject node. Expected result: a rejection log entry, no successful API insertion, and the rest of the flow remains available.

### API and dashboard

In a signed-in Client PWA session authorized for `salle-02`:

- Confirm the three latest sensor cards update without refreshing the page (if polling/live refresh is enabled in that build).
- Confirm the sensor/device is labelled simulated.
- Open history for `sim-bme280-02` and observe the sample timestamps and scenario trend.
- Verify a CLIENT scoped to another zone cannot read `salle-02` by requesting the zone through the UI/API in that test session; expect authorization denial.
- In Admin, inspect device approval, threshold, and alert state. Do not approve an unknown device solely to make a demo pass without checking its zone and simulated identity.

### MongoDB sandbox

From the repository root, inspect only the isolated sandbox. This read-only query shows recent measurements for the demo device:

```powershell
docker exec museum-m2-sandbox-mongo mongosh museum_m2_sandbox --quiet --eval 'db.measurements.find({deviceId:"sim-bme280-02"},{_id:0,measurementId:1,deviceId:1,zoneId:1,gatewayId:1,property:1,value:1,unit:1,observedAt:1,receivedAt:1,source:1,quality:1}).sort({observedAt:-1}).limit(9).forEach(printjson)'
```

For at least one returned measurement, match its `measurementId` and `observedAt` to the Node-RED/API evidence and dashboard history. Expected stored source is `simulated`; `receivedAt` is backend-assigned. Confirm measurements from a single sensor read have the same `observedAt` and distinct IDs by comparing their nearby records.

## 5. Alert and recovery demonstration

1. Confirm the `salle-02` temperature threshold and breach-count setting in Admin. Record the configured limits in the evidence notes.
2. Start `rapid_change` with seed `42`; wait for new measurement IDs and the breach count. Show the alert in the Client/Admin UI and record its ID, state, zone, property, severity, and timestamps.
3. Stop the gateway cleanly. Start a fresh process with `SIMULATION_SCENARIO=recovery` and seed `42`. The recovery profile begins at the configured elevated temperature and trends toward the normal target.
4. Keep observing until readings are below the configured recovery/hysteresis boundary and the backend resolves the alert. Record resolution time and final state.
5. As ADMIN, acknowledge an alert only if the demo specifically needs to show acknowledgement. Acknowledgement and resolution are distinct states; do not describe an acknowledged alert as resolved.

Humidity scenario: use `humidity_drift` and show a humidity alert. Current policy does not imply a simulated HVAC proposal for humidity alerts. A rapid-change alert may have a rate-of-change explanation depending on the configured rate threshold; record the rule actually returned rather than assuming one.

## 6. Safe persistence operation matrix

Do not use raw MongoDB writes/deletes as a public CRUD demonstration. Use the backend APIs/UI and the isolated sandbox. Identify the actual allowed operation for each entity:

| Entity | Supported path to demonstrate | Restriction / evidence |
|---|---|---|
| Measurements | Create by authenticated service ingestion; read latest/history by authorized user. Duplicate `measurementId` is idempotent. | No general user-facing measurement update/delete endpoint is part of the documented API. Do not mutate measurement records to manufacture a scenario. |
| Zone thresholds | Admin read and update through the thresholds API/UI. | Show the ADMIN action and resulting threshold readback. Use the demo zone only. |
| Alerts | Read for authorized zones; ADMIN acknowledgement; backend resolves an active alert when the monitored value recovers. | Acknowledgement is a state transition, not arbitrary edit/delete. Preserve IDs/timestamps in evidence. |
| Action proposals/commands | Read; ADMIN approve/reject; command state changes through the control path and device acknowledgement. | Never directly edit/delete records; simulated control only and must remain policy-gated. |
| Conversations / AI feedback | Owner-scoped conversation operations and feedback APIs where enabled by the current contract. | Use a test account and disposable demo conversation; do not use production user data. |
| Users/devices/zones | Use their documented admin/discovery/approval operations. | There is no live Admin user-list endpoint. Avoid claiming generic CRUD completeness. |

For a class presentation, “MongoDB insertion, reading, update, and deletion verified” should be stated only with a collection-by-collection operation, API, role, environment, and before/after evidence. If delete is not exposed for the measurement path, report that as intentionally unsupported rather than deleting directly from production MongoDB.

## 7. Evidence record template

Copy this table to the team evidence report; do not include passwords, tokens, JWTs, or personal data.

| Field | Value |
|---|---|
| Date/time and timezone | |
| Git commit / branch | |
| Environment (sandbox/dev/demo/prod) | |
| Scenario / seed / sample interval | |
| Device ID / zone / expected provenance | |
| Example measurement ID(s) | |
| `observedAt` and `receivedAt` | |
| API result / duplicate behavior | |
| MongoDB sandbox result | |
| Dashboard result / account role and allowed zone | |
| Alert ID, rule, state, opened/resolved time | |
| Rejected-message result (if tested) | |
| Screenshots/log references (sanitized) | |
| Unverified steps / limitations | |

## 8. Troubleshooting and cleanup

- **Config rejects simulation:** check `sensor.type: simulated` and the required `gw-sim*`/`sim-*` identifiers. Check scenario name and seed syntax.
- **No MQTT messages:** verify local Mosquitto is healthy, `MQTT_HOST` points to the broker as seen from the gateway process, and credentials/TLS match the selected environment.
- **Node-RED rejects valid-looking data:** inspect topic/body consistency, UTC clock, UUID, required properties/units, and the service token wiring. Do not disable validation to make the demo pass.
- **API returns unauthorized:** confirm the local Node-RED ingestion token matches middleware config without printing either value.
- **No database record:** follow the same measurement ID through Node-RED response and API/CORE logs; check device approval and zone assignment.
- **No alert:** verify the configured threshold, breach count, active alert state, sampling interval, and scenario trend. Use `rapid_change` for the short demo; do not change production thresholds to force an alert.
- **Recovery does not resolve:** confirm the alert's rule and recovery/hysteresis conditions, then wait for enough fresh readings. An acknowledged alert may remain active until resolved.
- **Cleanup:** stop the gateway with Ctrl+C. Stop only the local IoT compose services when done. Keep the MongoDB sandbox data unless the team explicitly resets it through the documented sandbox procedure; never clean production data for a demo.
