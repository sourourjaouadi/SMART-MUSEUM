/*
 * Module  : assistant.test
 * Auteur  : P3 (Frontend), integration P2
 * Date    : 2026-12-04
 * Version : 1.0
 */
import assert from 'node:assert/strict';
import test from 'node:test';
import './testSessionStorage.js';
import { ApiError, createApiClient } from './api.js';
import { saveSession, clearSession } from './authSession.js';
import { askAssistant, MOCK_ASSISTANT_ANSWER } from './dataSource.js';

function jsonResponse(payload, { status = 200 } = {}) {
  return { ok: status >= 200 && status < 300, status, statusText: 'OK', async text() { return JSON.stringify(payload); } };
}

const reference = {
  title: 'Guide conservation',
  reference: 'Source : équipe de conservation',
  text: 'Maintenir une humidité stable.',
  score: 0.9,
};
const reply = {
  answer: 'Mesures observées\n- ok',
  toolsUsed: ['getLatestMeasurements'],
  sources: ['Guide conservation'],
  sourceReferences: [reference],
  mode: 'ollama',
  conversationId: 'c1',
};

test('askAssistant posts the question with the bearer token to /api/ai/chat', async () => {
  saveSession({
    accessToken: 'jwt-1',
    tokenType: 'Bearer',
    expiresIn: 900,
    user: { userId: 'u', name: 'Client', email: 'client@example.org', role: 'CLIENT', status: 'active', zoneIds: ['salle-01'] },
  });
  const requests = [];
  const client = createApiClient({
    baseUrl: 'https://api.example.org/api',
    fetchImpl: async (url, init) => { requests.push({ url, init }); return jsonResponse(reply); },
  });
  const result = await client.askAssistant('  Climat en salle-01 ?  ', 'c1', { idempotencyKey: 'turn-001' });
  assert.equal(result.mode, 'ollama');
  assert.deepEqual(result.sourceReferences, [reference]);
  assert.equal(requests[0].url, 'https://api.example.org/api/ai/chat');
  assert.equal(requests[0].init.method, 'POST');
  assert.equal(requests[0].init.headers.Authorization, 'Bearer jwt-1');
  assert.equal(requests[0].init.headers['Idempotency-Key'], 'turn-001');
  assert.deepEqual(JSON.parse(requests[0].init.body), { message: 'Climat en salle-01 ?', conversationId: 'c1' });
  await assert.rejects(client.askAssistant('Question', null, { idempotencyKey: 'bad key' }), TypeError);
  clearSession();
});

test('accepts the real Gemini response mode in the assistant contract', async () => {
  saveSession({
    accessToken: 'jwt-gemini',
    tokenType: 'Bearer',
    expiresIn: 900,
    user: { userId: 'u', name: 'Client', email: 'client@example.org', role: 'CLIENT', status: 'active', zoneIds: ['salle-01'] },
  });
  const client = createApiClient({
    baseUrl: 'https://api.example.org/api',
    fetchImpl: async () => jsonResponse({ ...reply, mode: 'gemini' }),
  });

  const result = await client.askAssistant('Climat en salle-01 ?', null);
  assert.equal(result.mode, 'gemini');
  clearSession();
});

test('lists, retrieves and deletes authenticated conversations through the API contract', async () => {
  clearSession();
  saveSession({
    accessToken: 'jwt-history',
    tokenType: 'Bearer',
    expiresIn: 900,
    user: { userId: 'u', name: 'Client', email: 'client@example.org', role: 'CLIENT', status: 'active', zoneIds: [] },
  });
  const summary = {
    conversationId: 'conversation-42',
    title: 'Question sur le climat',
    createdAt: '2026-12-06T10:00:00Z',
    lastActivity: '2026-12-06T10:04:00Z',
  };
  const detail = {
    ...summary,
    messages: [
      { role: 'user', content: 'Question ?' },
      {
        role: 'assistant',
        content: 'Réponse.',
        sources: ['Guide conservation'],
        sourceReferences: [reference],
      },
    ],
  };
  const requests = [];
  const client = createApiClient({
    baseUrl: 'https://api.example.org/api',
    fetchImpl: async (url, init) => {
      requests.push({ url, init });
      if (init.method === 'DELETE') {
        return { ok: true, status: 204, statusText: 'No Content', async text() { return ''; } };
      }
      return jsonResponse(url.endsWith('/conversation-42') ? detail : [summary]);
    },
  });

  assert.deepEqual(await client.listAssistantConversations(), [summary]);
  assert.deepEqual(await client.getAssistantConversation('conversation-42'), detail);
  await client.deleteAssistantConversation('conversation-42');
  assert.deepEqual(requests.map(({ init }) => init.method), ['GET', 'GET', 'DELETE']);
  assert.ok(requests.every(({ init }) => init.headers.Authorization === 'Bearer jwt-history'));
  assert.deepEqual(requests.map(({ url }) => new URL(url).pathname), [
    '/api/ai/conversations',
    '/api/ai/conversations/conversation-42',
    '/api/ai/conversations/conversation-42',
  ]);
  clearSession();
});

test('rejects malformed conversation histories and clears an expired authenticated session', async () => {
  const invalidDetailClient = createApiClient({
    baseUrl: 'https://api.example.org/api',
    fetchImpl: async () => jsonResponse({
      conversationId: 'c1',
      createdAt: 'not-a-date',
      lastActivity: '2026-12-06T10:04:00Z',
      messages: [{ role: 'system', content: 'hidden' }],
    }),
  });
  await assert.rejects(invalidDetailClient.getAssistantConversation('c1'), {
    code: 'INVALID_RESPONSE',
  });
  const invalidSourcesClient = createApiClient({
    baseUrl: 'https://api.example.org/api',
    fetchImpl: async () => jsonResponse({
      conversationId: 'c1',
      createdAt: '2026-12-06T10:00:00Z',
      lastActivity: '2026-12-06T10:04:00Z',
      messages: [{
        role: 'assistant',
        content: 'Réponse.',
        sourceReferences: [{ title: 'Guide', reference: 'R', text: 'Extrait', score: 'invalid' }],
      }],
    }),
  });
  await assert.rejects(invalidSourcesClient.getAssistantConversation('c1'), {
    code: 'INVALID_RESPONSE',
  });

  clearSession();
  saveSession({
    accessToken: 'expired-history-jwt',
    tokenType: 'Bearer',
    expiresIn: 900,
    user: { userId: 'u', name: 'Client', email: 'client@example.org', role: 'CLIENT', status: 'active', zoneIds: [] },
  });
  const unauthorizedClient = createApiClient({
    baseUrl: 'https://api.example.org/api',
    fetchImpl: async () => jsonResponse(
      { error: 'UNAUTHORIZED', message: 'Invalid or expired access token' },
      { status: 401 },
    ),
  });
  await assert.rejects(unauthorizedClient.listAssistantConversations(), { status: 401 });
  assert.equal(sessionStorage.getItem('smart-museum.client.session'), null);
});

test('askAssistant rejects invalid questions and responses, and keeps the 503 status', async () => {
  const client = createApiClient({ baseUrl: 'https://api.example.org/api', fetchImpl: async () => jsonResponse({ answer: 1 }) });
  await assert.rejects(client.askAssistant(''), TypeError);
  await assert.rejects(client.askAssistant('x'.repeat(1001)), TypeError);
  await assert.rejects(client.askAssistant('ok'), (e) => e instanceof ApiError && e.code === 'INVALID_RESPONSE');

  const unavailable = createApiClient({
    baseUrl: 'https://api.example.org/api',
    fetchImpl: async () => jsonResponse({ error: 'AI_UNAVAILABLE', message: 'Assistant indisponible' }, { status: 503 }),
  });
  await assert.rejects(unavailable.askAssistant('ok'), (e) => e.status === 503 && e.backendErrorCode === 'AI_UNAVAILABLE');
});

test('demo mode answers without network, with both sections', async () => {
  const result = await askAssistant('Climat ?', { mode: 'mock' });
  assert.equal(result.mode, 'mock');
  assert.match(result.answer, /^Mesures observées/);
  assert.match(result.answer, /Recommandations/);
  assert.deepEqual(result.sources, MOCK_ASSISTANT_ANSWER.sources);
  await assert.rejects(askAssistant(' ', { mode: 'mock' }), TypeError);
  await assert.rejects(askAssistant('ok', { mode: 'other' }), TypeError);
});

test('askAssistant keeps a valid runId and drops an invalid one', async () => {
  const valid = createApiClient({
    baseUrl: 'https://api.example.org/api',
    fetchImpl: async () => jsonResponse({ ...reply, runId: '3f1c2a9e-0000-4000-8000-000000000001' }),
  });
  assert.equal((await valid.askAssistant('Question', null)).runId, '3f1c2a9e-0000-4000-8000-000000000001');
  const invalid = createApiClient({
    baseUrl: 'https://api.example.org/api',
    fetchImpl: async () => jsonResponse({ ...reply, runId: '<script>' }),
  });
  assert.equal('runId' in (await invalid.askAssistant('Question', null)), false);
});

test('sendAssistantFeedback posts only runId, rating and an optional reason', async () => {
  saveSession({
    accessToken: 'jwt-fb',
    tokenType: 'Bearer',
    expiresIn: 900,
    user: { userId: 'u', name: 'Client', email: 'client@example.org', role: 'CLIENT', status: 'active', zoneIds: ['salle-01'] },
  });
  const requests = [];
  const client = createApiClient({
    baseUrl: 'https://api.example.org/api',
    fetchImpl: async (url, init) => {
      requests.push({ url, init });
      const body = JSON.parse(init.body);
      return jsonResponse({ runId: body.runId, rating: body.rating, updatedAt: '2026-12-14T10:00:00Z' });
    },
  });
  const receipt = await client.sendAssistantFeedback('run-1', 'down', '  pas assez précis  ');
  assert.equal(receipt.rating, 'down');
  assert.equal(requests[0].url, 'https://api.example.org/api/ai/feedback');
  assert.equal(requests[0].init.method, 'POST');
  assert.equal(requests[0].init.headers.Authorization, 'Bearer jwt-fb');
  assert.deepEqual(JSON.parse(requests[0].init.body), { runId: 'run-1', rating: 'down', reason: 'pas assez précis' });
  await client.sendAssistantFeedback('run-1', 'up');
  assert.deepEqual(JSON.parse(requests[1].init.body), { runId: 'run-1', rating: 'up' });
  await assert.rejects(client.sendAssistantFeedback('bad id', 'up'), TypeError);
  await assert.rejects(client.sendAssistantFeedback('run-1', 'meh'), TypeError);
  await assert.rejects(client.sendAssistantFeedback('run-1', 'up', 'x'.repeat(501)), TypeError);
  clearSession();
});

test('sendAssistantFeedback rejects a receipt for another run', async () => {
  const client = createApiClient({
    baseUrl: 'https://api.example.org/api',
    fetchImpl: async () => jsonResponse({ runId: 'other', rating: 'up', updatedAt: 'now' }),
  });
  await assert.rejects(client.sendAssistantFeedback('run-1', 'up'), (error) => error.code === 'INVALID_RESPONSE');
});

test('getAlerts queries the zone and validates the alert list', async () => {
  const urls = [];
  const alert = { alertId: 'a1', zoneId: 'salle-01', property: 'humidity', severity: 'WARNING', state: 'OPEN',
    message: 'Humidité haute', lastValue: 61.5 };
  const client = createApiClient({
    baseUrl: 'https://api.example.org/api',
    fetchImpl: async (url) => { urls.push(url); return jsonResponse([alert]); },
  });
  assert.deepEqual(await client.getAlerts({ zoneId: 'salle-01', state: 'OPEN' }), [alert]);
  assert.equal(urls[0], 'https://api.example.org/api/alerts?zoneId=salle-01&state=OPEN');
  await assert.rejects(client.getAlerts({ state: 'CLOSED' }), TypeError);
  await assert.rejects(client.getAlerts({ zoneId: '../x' }), TypeError);
  const broken = createApiClient({
    baseUrl: 'https://api.example.org/api',
    fetchImpl: async () => jsonResponse([{ ...alert, severity: 'LOW' }]),
  });
  await assert.rejects(broken.getAlerts(), (error) => error.code === 'INVALID_RESPONSE');
});
