import { defaultThresholds, validateThresholds } from './thresholds.js';

// Demo-only climate supervision state (alerts, HITL proposals, kill switch, thresholds, AI metrics).
// Nothing here is sent to a server: decisions only change this in-memory copy, and every proposal
// targets a simulated actuator (sim-*), like the real control path in this project.
const copy = (value) => JSON.parse(JSON.stringify(value));
const minutesFromNow = (now, minutes) => new Date(now + minutes * 60_000).toISOString();

function notFound(what) {
  return Object.assign(new Error(`This ${what} no longer exists in the demo. Refresh the list.`), { status: 404 });
}

function conflict(message) {
  return Object.assign(new Error(message), { status: 409 });
}

export function createClimateMock({ now = () => Date.now() } = {}) {
  const t0 = now();
  const alerts = [
    {
      alertId: 'demo-alert-temp-01', zoneId: 'salle-01', property: 'temperature', rule: 'OUT_OF_RANGE',
      severity: 'WARNING', state: 'OPEN', message: 'Temperature above 24 °C for 3 consecutive readings (demo).',
      openedAt: minutesFromNow(t0, -42), lastValue: 24.8, unit: '°C', lastDeviceId: 'bme280-01',
      lastObservedAt: minutesFromNow(t0, -1),
    },
    {
      alertId: 'demo-alert-hum-02', zoneId: 'salle-02', property: 'humidity', rule: 'RATE_OF_CHANGE',
      severity: 'CRITICAL', state: 'OPEN', message: 'Relative humidity rose 7 % in one hour (demo).',
      openedAt: minutesFromNow(t0, -15), lastValue: 58, unit: '%', lastDeviceId: 'bme280-02',
      lastObservedAt: minutesFromNow(t0, -2),
    },
  ];
  const proposals = [
    {
      proposalId: 'demo-proposal-01', zoneId: 'salle-01', deviceId: 'sim-hvac-01', actionType: 'climate.setpoint',
      parameters: { mode: 'cool', targetTemperature: 22.5, rampLimitPerHour: 1.5 }, origin: 'POLICY',
      alertId: 'demo-alert-temp-01',
      rationale: 'Temperature 24.8 °C above the 24 °C maximum: cool, setpoint 22.5 °C (threshold target 21 °C), bounded to [18 ; 24] °C.',
      risks: ['Fast cooling raises relative humidity: watch the rate of change.'],
      state: 'PENDING', version: 1, createdAt: minutesFromNow(t0, -40), expiresAt: minutesFromNow(t0, 20),
      decisions: [], commands: [],
    },
    {
      proposalId: 'demo-proposal-00', zoneId: 'salle-02', deviceId: 'sim-hvac-02', actionType: 'climate.setpoint',
      parameters: { mode: 'heat', targetTemperature: 20, rampLimitPerHour: 1.5 }, origin: 'AGENT',
      requestedBy: 'demo-admin', rationale: 'Temperature 17.6 °C below the 18 °C minimum: heat, setpoint 20 °C.',
      risks: [], state: 'DONE', version: 4, createdAt: minutesFromNow(t0, -300), expiresAt: minutesFromNow(t0, -270),
      decisions: [{ by: 'demo-admin', role: 'ADMIN', decision: 'APPROVE', at: minutesFromNow(t0, -290), state: 'APPROVED' }],
      executionResult: 'Effect verified: 19.2 °C after 30 min (baseline 17.6 °C).', baselineValue: 17.6,
      executedAt: minutesFromNow(t0, -289), verifiedAt: minutesFromNow(t0, -259),
      commands: [
        { commandId: 'demo-cmd-1', action: 'setMode', input: 'heat', seq: 1, state: 'DONE', issuedAt: minutesFromNow(t0, -290), ackStatus: 'applied', appliedAt: minutesFromNow(t0, -289) },
        { commandId: 'demo-cmd-2', action: 'setTargetTemperature', input: 20, seq: 2, state: 'DONE', issuedAt: minutesFromNow(t0, -290), ackStatus: 'applied', appliedAt: minutesFromNow(t0, -289) },
      ],
    },
  ];
  const controls = {};
  const thresholds = {};
  const latest = {
    'salle-01': [
      { deviceId: 'bme280-01', zoneId: 'salle-01', property: 'temperature', value: 24.8, unit: '°C', observedAt: minutesFromNow(t0, -1), source: 'simulated' },
      { deviceId: 'bme280-01', zoneId: 'salle-01', property: 'humidity', value: 49, unit: '%', observedAt: minutesFromNow(t0, -1), source: 'simulated' },
    ],
    'salle-02': [
      { deviceId: 'bme280-02', zoneId: 'salle-02', property: 'temperature', value: 19.1, unit: '°C', observedAt: minutesFromNow(t0, -2), source: 'simulated' },
      { deviceId: 'bme280-02', zoneId: 'salle-02', property: 'humidity', value: 58, unit: '%', observedAt: minutesFromNow(t0, -2), source: 'simulated' },
    ],
  };

  const findProposal = (id) => proposals.find((p) => p.proposalId === id) ?? (() => { throw notFound('proposal'); })();
  const controlOf = (zoneId) => controls[zoneId] ?? { zoneId, stopped: false, globallyDisabled: false };
  const pendingOnly = (proposal) => {
    if (proposal.state !== 'PENDING') throw conflict('This proposal is no longer pending.');
    if (Date.parse(proposal.expiresAt) <= now()) throw conflict('This proposal has expired.');
  };

  return {
    async getAlerts({ zoneId, state } = {}) {
      return copy(alerts.filter((a) => (!zoneId || a.zoneId === zoneId) && (!state || a.state === state)));
    },
    async acknowledgeAlert(alertId) {
      const alert = alerts.find((a) => a.alertId === alertId);
      if (!alert) throw notFound('alert');
      if (alert.state !== 'OPEN') throw conflict('This alert is no longer open.');
      Object.assign(alert, { state: 'ACKNOWLEDGED', acknowledgedBy: 'demo-admin', acknowledgedAt: new Date(now()).toISOString() });
      return copy(alert);
    },
    async getProposals({ zoneId, state } = {}) {
      return copy(proposals.filter((p) => (!zoneId || p.zoneId === zoneId) && (!state || p.state === state)));
    },
    async getProposal(id) {
      return copy(findProposal(id));
    },
    async approveProposal(id, { parameters } = {}) {
      const proposal = findProposal(id);
      pendingOnly(proposal);
      if (controlOf(proposal.zoneId).stopped) throw conflict('Control is stopped for this zone.');
      const changed = parameters != null;
      Object.assign(proposal, {
        parameters: changed ? { ...proposal.parameters, ...parameters } : proposal.parameters,
        state: 'APPROVED',
        version: proposal.version + 1,
        decisions: [...proposal.decisions, {
          by: 'demo-admin', role: 'ADMIN', decision: changed ? 'MODIFY_APPROVE' : 'APPROVE',
          parameters: changed ? parameters : undefined, at: new Date(now()).toISOString(), state: 'APPROVED',
        }],
      });
      return copy(proposal);
    },
    async rejectProposal(id, { reason } = {}) {
      const proposal = findProposal(id);
      pendingOnly(proposal);
      Object.assign(proposal, {
        state: 'REJECTED',
        version: proposal.version + 1,
        decisions: [...proposal.decisions, { by: 'demo-admin', role: 'ADMIN', decision: 'REJECT', reason, at: new Date(now()).toISOString(), state: 'REJECTED' }],
      });
      return copy(proposal);
    },
    async explainProposal(id) {
      const proposal = findProposal(id);
      const explanation = `Demo explanation (no language model): ${proposal.rationale} The decision remains yours; nothing runs without approval.`;
      Object.assign(proposal, { agentExplanation: explanation, sources: ['Guide température et humidité relative'], explainedAt: new Date(now()).toISOString() });
      return { proposalId: id, explanation, sources: proposal.sources, mode: 'mock', toolsUsed: [], explainedAt: proposal.explainedAt, runId: 'demo-run' };
    },
    async getZoneControl(zoneId) {
      return copy(controlOf(zoneId));
    },
    async stopZone(zoneId) {
      controls[zoneId] = { zoneId, stopped: true, changedBy: 'demo-admin', changedAt: new Date(now()).toISOString(), globallyDisabled: false };
      return copy(controls[zoneId]);
    },
    async resumeZone(zoneId) {
      controls[zoneId] = { zoneId, stopped: false, changedBy: 'demo-admin', changedAt: new Date(now()).toISOString(), globallyDisabled: false };
      return copy(controls[zoneId]);
    },
    async getThresholds(zoneId) {
      return copy({ zoneId, thresholds: thresholds[zoneId] ?? defaultThresholds(zoneId) });
    },
    async saveThresholds(zoneId, values) {
      thresholds[zoneId] = validateThresholds(values).map((t) => ({ zoneId, ...t, updatedBy: 'demo-admin' }));
      return copy({ zoneId, thresholds: thresholds[zoneId], updatedBy: 'demo-admin' });
    },
    async getLatestMeasurements(zoneId) {
      return copy(latest[zoneId] ?? []);
    },
    async getMeasurements({ deviceId, property }) {
      const last = Object.values(latest).flat().find((m) => m.deviceId === deviceId && m.property === property);
      if (!last) return [];
      // Six readings over the last hour, ending with the latest value.
      return [60, 48, 36, 24, 12, 0].map((ago, index) => ({
        ...last,
        value: Math.round((last.value - (5 - index) * 0.2) * 10) / 10,
        observedAt: minutesFromNow(now(), -ago - 1),
      }));
    },
    async getAiMetrics() {
      return copy({
        from: minutesFromNow(t0, -7 * 24 * 60), to: new Date(t0).toISOString(), runs: 42, truncated: false,
        byKind: { chat: 36, explain: 6 }, byMode: { mock: 42 }, byOutcome: { ok: 40, error: 2 },
        byPrompt: { 'assistant.v2': 36, 'explain-action.v1': 6 }, errorRate: 0.048,
        latencyP50Ms: 820, latencyP95Ms: 2100, inputTokens: 0, outputTokens: 0, estimatedCost: 0,
        perDay: [{ day: new Date(t0).toISOString().slice(0, 10), runs: 9, errors: 0, inputTokens: 0, outputTokens: 0, estimatedCost: 0 }],
        tools: { getLatestMeasurements: { calls: 30, errors: 0, averageLatencyMs: 45 }, searchApprovedGuidance: { calls: 18, errors: 1, averageLatencyMs: 60 } },
        keywordFallbackRate: 0.1, feedbackUp: 7, feedbackDown: 2, feedbackFromHitl: 1, feedbackRate: 0.21, positiveFeedbackRate: 0.78,
        hitl: {
          proposals: 5, truncated: false, byOrigin: { POLICY: 3, AGENT: 2 }, byState: { DONE: 2, REJECTED: 1, EXPIRED: 1, PENDING: 1 },
          decided: 3, approvalRate: 0.67, modificationRate: 0.33, rejectionRate: 0.33, medianDecisionSeconds: 140,
          expired: 1, blocked: 0, rejectionReasons: [{ reason: 'Visitors in the room', count: 1 }],
        },
      });
    },
  };
}
