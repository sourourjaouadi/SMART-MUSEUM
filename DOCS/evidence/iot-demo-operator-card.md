# IoT demo operator card

**Story:** timestamped simulated BME280 reading → persisted dashboard data → temperature alert → recovery.

## Before the demo

- [ ] Use local DEV/demo services and isolated MongoDB sandbox; do not use production data for setup or cleanup.
- [ ] Confirm API health, Node-RED connectivity, broker health, and approved `sim-bme280-02` in `salle-02`.
- [ ] Confirm a CLIENT can access `salle-02`, an ADMIN can view thresholds/alerts, and the demo zone threshold is recorded.
- [ ] Confirm client/admin pages are connected to the API (not mock UI mode).
- [ ] Record commit SHA and time. Keep tokens, accounts, and personal data out of screenshots.
- [ ] Make sure the gateway configuration and `SIMULATION_SCENARIO` have simulated identity. Keep the control system simulated and policy-gated.

## Run the telemetry story

From PowerShell, after local backend and Docker services are ready:

```powershell
docker compose up -d
Push-Location gateway-agent
$env:PYTHONPATH = 'src'
$env:SIMULATION_SEED = '42'
$env:SIMULATION_SCENARIO = 'rapid_change'
.\.venv\Scripts\python.exe -m gateway_agent --config config.demo.yaml
```

1. Point out `[SIMULATED]`, UTC `observedAt`, zone/device, and changing values.
2. In Node-RED, show accepted messages and successful API forwarding.
3. In the Client PWA, show the simulated zone’s latest values and history.
4. In the DEV MongoDB sandbox, match a recent `measurementId`, `observedAt`, and `source=simulated` using the read-only query in [`iot-scenarios-and-e2e.md`](iot-scenarios-and-e2e.md).
5. Wait for the configured alert breach count. With seed 42 the simulator first crosses the DEV temperature max of 24 °C on sample 17; alert timing also depends on the active threshold and rule configuration.
6. Show the alert in Client/Admin and explain its rule/state. If showing acknowledgement, call it “acknowledged,” not “resolved.”

## Show recovery

Stop the gateway with Ctrl+C. In a new gateway process:

```powershell
$env:SIMULATION_SCENARIO = 'recovery'
.\.venv\Scripts\python.exe -m gateway_agent --config config.demo.yaml
```

With seed 42 the recovery profile starts above the threshold and first crosses below the DEV 23.5 °C hysteresis boundary on sample 27. Keep it running until the API resolves the active alert, then show final state and timestamps. Exact alert transitions depend on the environment’s configured thresholds and monitor rules.

## Fallback and cleanup

- If Docker/API cannot start, use only previously captured sanitized evidence and say the live path is unavailable; do not describe screenshots as live.
- If the hosted assistant is unavailable, the AI owner may show the explicitly labelled mock mode.
- Stop the gateway with Ctrl+C. Stop local containers only after the demo. Do not delete measurements or reset any shared/production database.
- Full steps, troubleshooting, validation, and operation boundaries: [`iot-scenarios-and-e2e.md`](iot-scenarios-and-e2e.md).
