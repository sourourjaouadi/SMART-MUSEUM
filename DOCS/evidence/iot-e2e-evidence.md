# IoT implementation and verification evidence

**Evidence date:** 2026-12-17
**Code revision reviewed:** `ac27b43` (`docs(iot): add end-to-end telemetry walkthrough`)
**Work branch:** `codex/member-a-iot-mvp`
**Verification scope:** gateway simulator and tests only; no live infrastructure path was available.

## Completed and verified locally

| Check | Result | Evidence |
|---|---|---|
| Existing gateway regression suite | **85 passed** | `python -m pytest -q` from `gateway-agent/` using Python 3.13.3. |
| Focused scenario suite | **12 passed** | `python -m pytest -q tests/test_simulation_scenarios.py`. |
| Heatwave profile | Temperature trend rose from 21.05 °C to 25.98 °C in 45 samples with seed 42; first crossed 24 °C on sample 30. | Direct, in-process deterministic profile smoke check. |
| Humidity drift profile | Relative humidity rose from 47.48% to 63.93% in 45 samples; first crossed 60% on sample 37. | Direct, in-process deterministic profile smoke check. |
| Rapid-change profile | Temperature rose from 21.08 °C to 26.65 °C in 45 samples; first crossed 24 °C on sample 17. | Direct, in-process deterministic profile smoke check. |
| Recovery profile | Temperature began at 27.02 °C, fell to 22.24 °C in 45 samples, and first crossed below 23.5 °C on sample 27. | Direct, in-process deterministic profile smoke check. |
| Physical bounds | All values in the four 45-sample smoke sequences remained within the backend sensor ranges. | Direct profile smoke check and focused tests. |
| Telemetry payload boundary | Focused test confirms shared UTC `observedAt`, unique measurement IDs, simulated device/gateway identity, and no gateway-supplied `source`/`receivedAt`. | `test_scenario_measurements_preserve_timestamp_ids_and_simulated_provenance_boundary`. |
| Diff hygiene | `git diff --check` clean for committed project changes. | Local check before phase commits. |

The pytest run emitted two cache permission warnings because pytest could not write its cache beneath the workspace. The test suites still completed successfully. The warning is about local test-cache writes, not a test failure.

## Not verified in this environment

Docker CLI is installed, but the Docker Desktop Linux engine was unavailable (`docker ps` could not connect to the Docker API pipe). Therefore this work did **not** verify:

- a live BME280 sensor or Raspberry Pi;
- broker-to-Node-RED message transport;
- API/CORE ingestion and live MongoDB persistence;
- dashboard rendering of newly ingested readings;
- live alert creation/resolution in a running backend;
- production AWS deployment, provider configuration, or SSL/TLS state.

Use [`iot-scenarios-and-e2e.md`](iot-scenarios-and-e2e.md) on the local demo host or an approved DEV environment to capture those results. Existing dated production acceptance reports are separate historical evidence and should not be substituted for a current run.

## Commit sequence

| Commit | Scope |
|---|---|
| `9711fc3` | Record the existing simulator and telemetry baseline. |
| `3bd2368` | Add seeded, configurable environmental scenarios while preserving `off` and `heatwave`. |
| `e8c1d40` | Add scenario/configuration and telemetry-boundary regression tests. |
| `ac27b43` | Add the end-to-end walkthrough and safe persistence operation matrix. |

All commits are local and have not been pushed.
