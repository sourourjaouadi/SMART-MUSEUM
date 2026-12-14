import assert from 'node:assert/strict';
import test from 'node:test';
import { createAdminApiClient } from './adminApi.js';
import { createApiDataSource, createMockDataSource } from './adminDataSource.js';
import { defaultThresholds, validateThreshold, validateThresholds } from './thresholds.js';

const BASE = 'https://api.smartmuseum.test/api';
const proposal = { proposalId: 'prop-1', zoneId: 'salle-01', state: 'PENDING', parameters: { mode: 'cool', targetTemperature: 22 }, decisions: [], commands: [] };

function response(status, payload) {
  return { ok: status >= 200 && status < 300, status, async text() { return payload === undefined ? '' : JSON.stringify(payload); } };
}

function client(handler) {
  const calls = [];
  const api = createAdminApiClient({
    baseUrl: BASE,
    timeoutMs: 50,
    getToken: () => 'admin-token',
    fetchImpl: async (url, init) => {
      calls.push({ url, method: init.method, headers: init.headers, body: init.body && JSON.parse(init.body) });
      return handler(url, init);
    },
  });
  return { api, calls };
}

test('HITL decisions use the right endpoints, the Idempotency-Key header and bounded bodies', async () => {
  const { api, calls } = client(() => response(200, proposal));
  await api.approveProposal('prop-1', { idempotencyKey: 'approve-prop-1:abc' });
  await api.approveProposal('prop-1', { idempotencyKey: 'modify-prop-1:def', parameters: { mode: 'heat', targetTemperature: 20 } });
  await api.rejectProposal('prop-1', { reason: '  Visitors present  ', idempotencyKey: 'reject-prop-1:x' });
  assert.deepEqual(calls.map((c) => [c.method, c.url, c.headers['Idempotency-Key'], c.body]), [
    ['POST', `${BASE}/actions/prop-1/approve`, 'approve-prop-1:abc', {}],
    ['POST', `${BASE}/actions/prop-1/approve`, 'modify-prop-1:def', { parameters: { mode: 'heat', targetTemperature: 20 } }],
    ['POST', `${BASE}/actions/prop-1/reject`, 'reject-prop-1:x', { reason: 'Visitors present' }],
  ]);
  assert.ok(calls.every((c) => c.headers.Authorization === 'Bearer admin-token'));
  await assert.rejects(api.approveProposal('prop-1', {}), TypeError);
  await assert.rejects(api.approveProposal('prop-1', { idempotencyKey: 'bad key' }), TypeError);
  await assert.rejects(api.rejectProposal('prop-1', { reason: '   ' }), TypeError);
  await assert.rejects(api.rejectProposal('prop-1', { reason: 'x'.repeat(501) }), TypeError);
  await assert.rejects(api.getProposal('../admin'), TypeError);
  assert.equal(calls.length, 3);
});

test('read endpoints build their queries and validate the payloads', async () => {
  const alert = { alertId: 'a1', zoneId: 'salle-01', property: 'humidity', severity: 'WARNING', state: 'OPEN' };
  const { api, calls } = client((url) => {
    if (url.includes('/alerts/a1/acknowledge')) return response(200, { ...alert, state: 'ACKNOWLEDGED' });
    if (url.includes('/alerts')) return response(200, [alert]);
    if (url.includes('/actions')) return response(200, [proposal]);
    if (url.includes('/control/zones')) return response(200, { zoneId: 'salle-01', stopped: url.endsWith('/stop') });
    if (url.includes('/thresholds')) return response(200, { zoneId: 'salle-01', thresholds: defaultThresholds('salle-01') });
    if (url.includes('/measurements/latest')) return response(200, [{ property: 'temperature', value: 21 }]);
    if (url.includes('/measurements')) return response(200, []);
    if (url.includes('/ai/ops/metrics')) return response(200, { from: 'f', to: 't', runs: 0 });
    return response(500);
  });
  await api.getAlerts({ zoneId: 'salle-01', state: 'OPEN' });
  await api.acknowledgeAlert('a1');
  await api.getProposals({ state: 'PENDING' });
  await api.getZoneControl('salle-01');
  assert.equal((await api.stopZone('salle-01')).stopped, true);
  await api.resumeZone('salle-01');
  await api.getThresholds('salle-01');
  await api.saveThresholds('salle-01', defaultThresholds('salle-01'));
  await api.getLatestMeasurements('salle-01');
  await api.getMeasurements({ deviceId: 'bme280-01', property: 'temperature', from: '2026-12-14T10:00:00Z', limit: 10 });
  await api.explainProposal('prop-1').catch(() => {});
  await api.getAiMetrics({ from: '2026-12-07T00:00:00Z', to: '2026-12-14T00:00:00Z' });
  assert.deepEqual(calls.map((c) => `${c.method} ${c.url.slice(BASE.length)}`), [
    'GET /alerts?zoneId=salle-01&state=OPEN',
    'POST /alerts/a1/acknowledge',
    'GET /actions?state=PENDING',
    'GET /control/zones/salle-01',
    'POST /control/zones/salle-01/stop',
    'POST /control/zones/salle-01/resume',
    'GET /zones/salle-01/thresholds',
    'PUT /zones/salle-01/thresholds',
    'GET /measurements/latest?zoneId=salle-01',
    'GET /measurements?deviceId=bme280-01&property=temperature&from=2026-12-14T10%3A00%3A00Z&limit=10',
    'POST /actions/prop-1/explain',
    'GET /ai/ops/metrics?from=2026-12-07T00%3A00%3A00Z&to=2026-12-14T00%3A00%3A00Z',
  ]);
  assert.equal(calls[7].body.zoneId, 'salle-01');
  await assert.rejects(api.getAlerts({ state: 'CLOSED' }), TypeError);
});

test('an unexpected payload is refused instead of being displayed', async () => {
  const { api } = client(() => response(200, [{ alertId: 'a1', zoneId: 'z', property: 'p', severity: 'LOW', state: 'OPEN' }]));
  await assert.rejects(api.getAlerts(), (error) => error.code === 'INVALID_RESPONSE');
  const { api: proposals } = client(() => response(200, [{ proposalId: 'p', zoneId: 'z', state: 'RUNNING' }]));
  await assert.rejects(proposals.getProposals(), (error) => error.code === 'INVALID_RESPONSE');
});

test('server errors keep the safe backend message (400, 409)', async () => {
  const { api } = client((url) => (url.includes('thresholds')
    ? response(400, { error: 'INVALID_THRESHOLD', message: 'temperature : hysteresis trop grande pour la plage [min, max]' })
    : response(409, { error: 'CONFLICT', message: 'state' })));
  await assert.rejects(api.saveThresholds('salle-01', defaultThresholds('salle-01')),
    (error) => error.status === 400 && error.backendErrorCode === 'INVALID_THRESHOLD' && /hysteresis trop grande/.test(error.message));
  await assert.rejects(api.approveProposal('prop-1', { idempotencyKey: 'k' }),
    (error) => error.status === 409 && /no longer pending/.test(error.message));
});

test('threshold validation mirrors CORE Thresholds.validate', () => {
  const base = defaultThresholds('salle-01')[0];
  assert.deepEqual(validateThreshold({ ...base, min: '18', consecutiveBreaches: '3' }).min, 18);
  const broken = [
    [{ property: 'pressure' }, /temperature or humidity/],
    [{ min: 'abc' }, /min must be a finite number/],
    [{ target: 24 }, /min < target < max/],
    [{ min: -41 }, /within \[-40, 85\]/],
    [{ hysteresis: -1 }, /hysteresis must be >= 0/],
    [{ hysteresis: 3 }, /hysteresis is too large/],
    [{ maxRatePerHour: 0 }, /maxRatePerHour must be > 0/],
    [{ consecutiveBreaches: 11 }, /between 1 and 10/],
    [{ consecutiveBreaches: 2.5 }, /between 1 and 10/],
  ];
  for (const [change, message] of broken) assert.throws(() => validateThreshold({ ...base, ...change }), message);
  const humidity = defaultThresholds('salle-01')[1];
  assert.throws(() => validateThreshold({ ...humidity, max: 101 }), /within \[0, 100\]/);
  assert.throws(() => validateThresholds([base, base]), /only once/);
  assert.throws(() => validateThresholds([]), /At least one/);
});

test('the API data source validates thresholds before any request', async () => {
  const { api, calls } = client(() => response(200, { zoneId: 'salle-01', thresholds: [] }));
  const climate = createApiDataSource(api).climate;
  await assert.rejects(climate.saveThresholds('salle-01', [{ ...defaultThresholds('salle-01')[0], target: 30 }]), /min < target < max/);
  assert.equal(calls.length, 0);
});

test('the demo climate state never needs a server and enforces pending-only decisions', async () => {
  const { climate } = createMockDataSource();
  const [pending] = await climate.getProposals({ state: 'PENDING' });
  const approved = await climate.approveProposal(pending.proposalId, { idempotencyKey: 'k' });
  assert.equal(approved.state, 'APPROVED');
  await assert.rejects(climate.rejectProposal(pending.proposalId, { reason: 'late' }), (error) => error.status === 409);
  await climate.stopZone('salle-01');
  assert.equal((await climate.getZoneControl('salle-01')).stopped, true);
  const saved = await climate.saveThresholds('salle-01', defaultThresholds('salle-01'));
  assert.equal(saved.thresholds.length, 2);
  await assert.rejects(climate.saveThresholds('salle-01', [{ ...defaultThresholds('salle-01')[0], hysteresis: 5 }]), /too large/);
});
