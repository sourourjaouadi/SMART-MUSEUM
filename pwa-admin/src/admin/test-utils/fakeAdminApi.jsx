import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { expect, vi } from 'vitest';
import AdminApp from '../AdminApp.jsx';
import { createApiDataSource } from '../services/adminDataSource.js';

// API-mode rendering with a fake middleware client (no network).
const session = { accessToken: 't', user: { name: 'Test Admin', role: 'ADMIN' } };

export function fakeApi(overrides = {}) {
  let devices = [
    { deviceId: 'bme280-01', type: 'bme280', zoneId: 'salle-01', gatewayId: 'gw-01', status: 'active', thingId: 'urn:museum:device:bme280-01', location: { latitude: 36.8065, longitude: 10.1815, floor: 0 }, locationSource: 'zone' },
    { deviceId: 'test-admin-pending-01', type: 'bme280', zoneId: 'salle-01', gatewayId: 'gw-test', status: 'pending' },
    { deviceId: 'test-admin-offline-01', type: 'bme280', zoneId: 'salle-02', gatewayId: 'gw-test', status: 'offline' },
  ];
  let zones = [
    { zoneId: 'salle-01', name: 'Textile gallery', location: { latitude: 36.8065, longitude: 10.1815, floor: 0 } },
    { zoneId: 'salle-02', name: 'Manuscript room', location: { latitude: 36.80662, longitude: 10.18172, floor: 1 } },
  ];
  const setStatus = (id, status) => { devices = devices.map((d) => (d.deviceId === id ? { ...d, status } : d)); };
  return {
    getDevices: vi.fn(async () => devices),
    getZones: vi.fn(async () => zones),
    getThingDescription: vi.fn(async (id) => ({
      '@context': 'https://www.w3.org/2022/wot/td/v1.1',
      id: `urn:museum:device:${id}`,
      title: `BME280 ${id}`,
      security: 'nosec_sc',
      securityDefinitions: { nosec_sc: { scheme: 'nosec' } },
      properties: { temperature: { type: 'number', unit: 'Cel' }, humidity: { type: 'number', unit: '%' } },
      events: { alarm: {} },
    })),
    approveDevice: vi.fn(async (id) => setStatus(id, 'active')),
    rejectDevice: vi.fn(async (id) => setStatus(id, 'rejected')),
    saveZone: vi.fn(async (id, body) => {
      const saved = { zoneId: id, ...body };
      zones = zones.some((z) => z.zoneId === id) ? zones.map((z) => (z.zoneId === id ? saved : z)) : [...zones, saved];
      devices = devices.map((d) => (d.zoneId === id && d.locationSource !== 'device' ? { ...d, location: body.location, locationSource: 'zone' } : d));
      return saved;
    }),
    assignDeviceLocation: vi.fn(async (id, location) => {
      devices = devices.map((d) => (d.deviceId === id ? { ...d, location, locationSource: 'device' } : d));
      return devices.find((d) => d.deviceId === id);
    }),
    clearDeviceLocation: vi.fn(async (id) => {
      const zone = zones.find((z) => z.zoneId === devices.find((d) => d.deviceId === id).zoneId);
      devices = devices.map((d) => (d.deviceId === id ? { ...d, location: zone?.location, locationSource: zone?.location ? 'zone' : undefined } : d));
      return devices.find((d) => d.deviceId === id);
    }),
    provisionClient: vi.fn(async (account) => ({ userId: 'u-9', role: 'CLIENT', status: 'active', ...account })),
    ...fakeClimateApi(),
    ...overrides,
  };
}

export function renderApi(api = fakeApi()) {
  render(<AdminApp dataSource={createApiDataSource(api)} session={session} onLogout={vi.fn()} />);
  return api;
}

export async function openPage(label) {
  fireEvent.click(screen.getByRole('link', { name: new RegExp(label) }));
  await waitFor(() => expect(screen.getByRole('link', { name: new RegExp(label) }).getAttribute('aria-current')).toBe('page'));
}

// Climate supervision endpoints (alerts, HITL proposals, kill switch, thresholds, AI metrics).
const iso = (minutes) => new Date(Date.now() + minutes * 60_000).toISOString();

export function climateFixtures() {
  return {
    alerts: [
      { alertId: 'alert-1', zoneId: 'salle-01', property: 'temperature', rule: 'OUT_OF_RANGE', severity: 'WARNING', state: 'OPEN', message: 'Temperature above 24 °C', openedAt: iso(-30), lastValue: 24.9, unit: '°C', lastDeviceId: 'bme280-01' },
      { alertId: 'alert-2', zoneId: 'salle-02', property: 'humidity', rule: 'RATE_OF_CHANGE', severity: 'CRITICAL', state: 'OPEN', openedAt: iso(-10), lastValue: 61, unit: '%' },
    ],
    proposals: [
      { proposalId: 'prop-1', zoneId: 'salle-01', deviceId: 'sim-hvac-01', actionType: 'climate.setpoint', parameters: { mode: 'cool', targetTemperature: 22.5, rampLimitPerHour: 1.5 }, origin: 'POLICY', alertId: 'alert-1', rationale: 'Temperature 24.9 °C above the maximum.', risks: ['Fast cooling raises humidity'], state: 'PENDING', version: 1, createdAt: iso(-29), expiresAt: iso(20), decisions: [], commands: [] },
      { proposalId: 'prop-0', zoneId: 'salle-02', deviceId: 'sim-hvac-02', parameters: { mode: 'heat', targetTemperature: 20, rampLimitPerHour: 1.5 }, origin: 'AGENT', state: 'DONE', version: 4, createdAt: iso(-300), expiresAt: iso(-270), decisions: [{ by: 'admin-1', decision: 'APPROVE', at: iso(-290), state: 'APPROVED' }], commands: [{ commandId: 'c1', action: 'setMode', input: 'heat', seq: 1, state: 'DONE', ackStatus: 'applied' }], executionResult: 'Effect verified: 19.2 °C', verifiedAt: iso(-260) },
    ],
  };
}

export function fakeClimateApi() {
  const fixtures = climateFixtures();
  let { alerts, proposals } = fixtures;
  const controls = {};
  let thresholds = [
    { zoneId: 'salle-01', property: 'temperature', min: 18, max: 24, target: 21, hysteresis: 0.5, maxRatePerHour: 1.5, consecutiveBreaches: 3 },
  ];
  return {
    getAlerts: vi.fn(async ({ zoneId, state } = {}) => alerts.filter((a) => (!zoneId || a.zoneId === zoneId) && (!state || a.state === state))),
    acknowledgeAlert: vi.fn(async (id) => {
      alerts = alerts.map((a) => (a.alertId === id ? { ...a, state: 'ACKNOWLEDGED', acknowledgedBy: 'admin-1' } : a));
      return alerts.find((a) => a.alertId === id);
    }),
    getProposals: vi.fn(async ({ zoneId, state } = {}) => proposals.filter((p) => (!zoneId || p.zoneId === zoneId) && (!state || p.state === state))),
    getProposal: vi.fn(async (id) => proposals.find((p) => p.proposalId === id)),
    approveProposal: vi.fn(async (id, { parameters } = {}) => {
      proposals = proposals.map((p) => (p.proposalId === id ? { ...p, state: 'QUEUED', parameters: parameters ? { ...p.parameters, ...parameters } : p.parameters, decisions: [{ by: 'admin-1', decision: parameters ? 'MODIFY_APPROVE' : 'APPROVE', at: iso(0), state: 'APPROVED' }] } : p));
      return proposals.find((p) => p.proposalId === id);
    }),
    rejectProposal: vi.fn(async (id, { reason }) => {
      proposals = proposals.map((p) => (p.proposalId === id ? { ...p, state: 'REJECTED', decisions: [{ by: 'admin-1', decision: 'REJECT', reason, at: iso(0), state: 'REJECTED' }] } : p));
      return proposals.find((p) => p.proposalId === id);
    }),
    explainProposal: vi.fn(async (id) => ({ proposalId: id, explanation: 'Cooling brings the room back within its range.', sources: ['Guide climat'], mode: 'mock', toolsUsed: [], explainedAt: iso(0), runId: 'run-1' })),
    getZoneControl: vi.fn(async (zoneId) => controls[zoneId] ?? { zoneId, stopped: false, globallyDisabled: false }),
    stopZone: vi.fn(async (zoneId) => { controls[zoneId] = { zoneId, stopped: true }; return controls[zoneId]; }),
    resumeZone: vi.fn(async (zoneId) => { controls[zoneId] = { zoneId, stopped: false }; return controls[zoneId]; }),
    getThresholds: vi.fn(async (zoneId) => ({ zoneId, thresholds: thresholds.filter((t) => t.zoneId === zoneId) })),
    saveThresholds: vi.fn(async (zoneId, values) => {
      thresholds = [...thresholds.filter((t) => t.zoneId !== zoneId), ...values.map((v) => ({ zoneId, ...v, updatedBy: 'admin-1', updatedAt: iso(0) }))];
      return { zoneId, thresholds: thresholds.filter((t) => t.zoneId === zoneId) };
    }),
    getLatestMeasurements: vi.fn(async (zoneId) => (zoneId === 'salle-01'
      ? [{ deviceId: 'bme280-01', zoneId, property: 'temperature', value: 24.9, unit: '°C', observedAt: iso(-1) }]
      : [])),
    getMeasurements: vi.fn(async () => [
      { property: 'temperature', value: 24.1, observedAt: iso(-61) },
      { property: 'temperature', value: 24.9, observedAt: iso(-1) },
    ]),
    getAiMetrics: vi.fn(async ({ from, to }) => ({
      from, to, runs: 12, truncated: false, byKind: { chat: 10, explain: 2 }, byMode: { gemini: 12 }, byOutcome: { ok: 11, error: 1 },
      byPrompt: { 'assistant.v2': 10 }, errorRate: 1 / 12, latencyP50Ms: 900, latencyP95Ms: 2400, inputTokens: 5400, outputTokens: 1200,
      estimatedCost: 0.0031, perDay: [{ day: '2026-12-14', runs: 12, errors: 1, inputTokens: 5400, outputTokens: 1200, estimatedCost: 0.0031 }],
      tools: { getLatestMeasurements: { calls: 9, errors: 0, averageLatencyMs: 40 } }, keywordFallbackRate: 0, feedbackUp: 3, feedbackDown: 1,
      feedbackFromHitl: 1, feedbackRate: 0.33, positiveFeedbackRate: 0.75,
      hitl: { proposals: 4, truncated: false, byOrigin: { POLICY: 3, AGENT: 1 }, byState: { DONE: 2, REJECTED: 1, PENDING: 1 }, decided: 3, approvalRate: 0.67, modificationRate: 0.33, rejectionRate: 0.33, medianDecisionSeconds: 95, expired: 0, blocked: 0, rejectionReasons: [{ reason: 'Visitors present', count: 1 }] },
    })),
  };
}
