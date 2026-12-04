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

const reply = { answer: 'Mesures observées\n- ok', toolsUsed: ['getLatestMeasurements'], sources: [], mode: 'ollama', conversationId: 'c1' };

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
  const result = await client.askAssistant('  Climat en salle-01 ?  ', 'c1');
  assert.equal(result.mode, 'ollama');
  assert.equal(requests[0].url, 'https://api.example.org/api/ai/chat');
  assert.equal(requests[0].init.method, 'POST');
  assert.equal(requests[0].init.headers.Authorization, 'Bearer jwt-1');
  assert.deepEqual(JSON.parse(requests[0].init.body), { message: 'Climat en salle-01 ?', conversationId: 'c1' });
  clearSession();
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
