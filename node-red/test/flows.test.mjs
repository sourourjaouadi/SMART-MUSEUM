// Tests du flux Node-RED sans Node-RED ni broker : structure de flows.json et logique de
// chaque noeud « function » (validation, source, aiguillage des reponses, nouveaux essais).
// Lancement : node --test node-red/test/
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { randomUUID } from 'node:crypto';

const flows = JSON.parse(readFileSync(new URL('../flows.json', import.meta.url), 'utf8'));
const byId = Object.fromEntries(flows.map((n) => [n.id, n]));
const ENV = { INGEST_SERVICE_TOKEN: 'jeton-de-test', BACKEND_URL: 'http://middleware:8080/', INGEST_MAX_ATTEMPTS: '3' };

function run(id, msg, env = ENV) {
  const n = byId[id];
  assert.equal(n?.type, 'function', `noeud function ${id} absent`);
  const statuses = [];
  const errors = [];
  const node = { status: (s) => statuses.push(s), error: (e) => errors.push(e), warn: () => {} };
  const fn = new Function('msg', 'node', 'env', 'context', 'flow', 'global', n.func);
  const out = fn(structuredClone(msg), node, { get: (k) => env[k] }, {}, {}, {});
  return { out: Array.isArray(out) ? out : [out], errors, statuses };
}

const now = () => new Date().toISOString().replace(/\.\d+Z$/, 'Z');
const measurement = (over = {}) => ({
  measurementId: randomUUID(), deviceId: 'sim-bme280-02', zoneId: 'salle-02', gatewayId: 'gw-sim',
  property: 'temperature', value: 21.4, unit: '°C', observedAt: now(), quality: 'good', ...over,
});
const telemetry = (m, topic = `museum/v1/${m.zoneId}/${m.deviceId}/telemetry`) => ({ topic, payload: JSON.stringify(m) });

// ---------------------------------------------------------------- structure
test('flows.json : chaque fil et chaque portee de catch vise un noeud existant', () => {
  for (const n of flows) {
    for (const output of n.wires || []) for (const target of output) assert.ok(byId[target], `${n.id} -> ${target} absent`);
    for (const target of n.scope || []) assert.ok(byId[target], `catch ${n.id} -> ${target} absent`);
    if (n.z) assert.equal(byId[n.z]?.type, 'tab', `${n.id} : onglet ${n.z} absent`);
    if (n.type === 'function') assert.equal(n.wires.length, n.outputs, `${n.id} : ${n.outputs} sorties mais ${n.wires.length} fils`);
  }
});

test('flows.json : abonnements MQTT attendus en QoS 1', () => {
  const topics = flows.filter((n) => n.type === 'mqtt in').map((n) => [n.topic, n.qos, n.datatype]);
  for (const t of ['museum/v1/+/+/telemetry', 'museum/v1/+/+/status', 'museum/v1/+/+/td']) {
    assert.deepEqual(topics.find((x) => x[0] === t), [t, '1', 'utf8'], `abonnement ${t}`);
  }
});

test('flows.json : aucun secret, broker et jeton par variables d environnement', () => {
  const text = JSON.stringify(flows);
  assert.ok(!flows.some((n) => n.credentials), 'credentials dans flows.json');
  assert.ok(!/"X-Service-Token"\s*:\s*"[^"]/.test(text), 'jeton en clair');
  assert.equal(byId.broker.broker, '${MQTT_HOST}');
  assert.equal(byId.broker.port, '${MQTT_PORT}');
  for (const n of flows.filter((x) => x.type === 'http request')) assert.equal(n.url, '', `${n.id} : URL fixee dans le flux`);
  for (const n of flows.filter((x) => x.type === 'function')) {
    if (n.func.includes('X-Service-Token')) assert.ok(n.func.includes("env.get('INGEST_SERVICE_TOKEN')"), n.id);
  }
});

test('flows.json : le code de chaque noeud function est du JavaScript valide', () => {
  for (const n of flows.filter((x) => x.type === 'function')) assert.doesNotThrow(() => new Function('msg', 'node', 'env', n.func), n.id);
});

// ---------------------------------------------------------------- mesures (A6)
test('mesure valide : source simulated, POST vers /api/ingest/measurements avec le jeton', () => {
  const m = measurement();
  const { out } = run('fn-validate', telemetry(m));
  assert.equal(out[1], null);
  assert.equal(out[0].payload.source, 'simulated');
  assert.equal(out[0].url, 'http://middleware:8080/api/ingest/measurements');
  assert.equal(out[0].headers['X-Service-Token'], 'jeton-de-test');
  assert.equal(out[0].payload.measurementId, m.measurementId);
});

test('mesure d un capteur reel : source real', () => {
  const m = measurement({ deviceId: 'bme280-01', zoneId: 'salle-01', gatewayId: 'gw-01' });
  assert.equal(run('fn-validate', telemetry(m)).out[0].payload.source, 'real');
});

test('source envoyee par l emetteur ignoree, receivedAt retire', () => {
  const m = measurement({ deviceId: 'bme280-01', zoneId: 'salle-01', gatewayId: 'gw-01', source: 'simulated', receivedAt: now() });
  const sent = run('fn-validate', telemetry(m)).out[0].payload;
  assert.equal(sent.source, 'real');
  assert.equal(sent.receivedAt, undefined);
});

for (const [label, msg, reason] of [
  ['JSON casse', { topic: 'museum/v1/salle-02/sim-bme280-02/telemetry', payload: '{"measurementId": "oops", "value": ' }, 'JSON_INVALIDE'],
  ['UUID invalide', telemetry(measurement({ measurementId: 'oops' })), 'SCHEMA_INVALIDE'],
  ['propriete inconnue', telemetry(measurement({ property: 'co2' })), 'SCHEMA_INVALIDE'],
  ['valeur non numerique', telemetry(measurement({ value: '21' })), 'SCHEMA_INVALIDE'],
  ['date sans Z', telemetry(measurement({ observedAt: '2026-11-21T10:00:00' })), 'SCHEMA_INVALIDE'],
  ['identifiant trop long', telemetry(measurement({ gatewayId: 'g'.repeat(65) })), 'SCHEMA_INVALIDE'],
  ['topic incoherent', telemetry(measurement(), 'museum/v1/salle-01/sim-bme280-02/telemetry'), 'TOPIC_INCOHERENT'],
]) {
  test(`mesure rejetee : ${label}`, () => {
    const { out } = run('fn-validate', msg);
    assert.equal(out[0], null);
    assert.equal(out[1].reason, reason);
  });
}

test('jeton absent : rien n est envoye, erreur signalee', () => {
  const { out, errors } = run('fn-validate', telemetry(measurement()), { BACKEND_URL: 'http://x' });
  assert.equal(out[0], null);
  assert.equal(out[1].reason, 'TOKEN_ABSENT');
  assert.equal(errors.length, 1);
});

test('aiguillage des reponses de /api/ingest/measurements', () => {
  const base = { measurement: measurement(), payload: '{}' };
  const route = (statusCode) => run('fn-route', { ...base, statusCode }).out.findIndex((o) => o !== null);
  assert.equal(route(202), 0);
  assert.equal(route(200), 0);   // doublon : pas une erreur
  for (const c of [400, 403, 422]) assert.equal(route(c), 1);
  for (const c of [0, 500, 503]) assert.equal(route(c), 2);
  assert.equal(route(401), 3);
});

test('nouvel essai : meme measurementId, attente croissante, abandon apres le maximum', () => {
  const m = measurement();
  const first = run('fn-retry', { measurement: m, attempt: 0, retryReason: 'HTTP 503', headers: {} }).out;
  assert.equal(first[0].payload.measurementId, m.measurementId);
  assert.equal(first[0].delay, 2000);
  assert.equal(first[0].headers['X-Service-Token'], 'jeton-de-test');
  const last = run('fn-retry', { measurement: m, attempt: 3, retryReason: 'HTTP 503' }).out;
  assert.equal(last[0], null);
  assert.match(last[1].reason, /^ABANDON_APRES_3_ESSAIS$/);
});

test('journal des rejets : une ligne JSON avec le motif', () => {
  const { out } = run('fn-reject', { reason: 'SCHEMA_INVALIDE', detail: 'x', topic: 't', raw: '{}' }, { REJECTED_LOG_FILE: '/tmp/r.jsonl' });
  assert.equal(out[0].filename, '/tmp/r.jsonl');
  assert.equal(out[0].payload.reason, 'SCHEMA_INVALIDE');
  assert.ok(!Number.isNaN(Date.parse(out[0].payload.rejectedAt)));
});

test('les boutons de test produisent un message accepte et un message rejete', () => {
  const ok = run('fn-gen-ok', {}).out[0];
  assert.equal(run('fn-validate', ok).out[0].payload.source, 'simulated');
  const broken = run('fn-gen-broken', {}).out[0];
  assert.equal(run('fn-validate', broken).out[1].reason, 'JSON_INVALIDE');
});

// ---------------------------------------------------------------- annonces TD (P1.3)
const announcementMsg = () => run('fn-gen-td', {}, {}).out[0];

test('annonce TD valide : POST /api/things avec le jeton', () => {
  const msg = announcementMsg();
  assert.equal(msg.topic, 'museum/v1/salle-02/sim-bme280-03/td');
  const { out } = run('fn-td-validate', msg);
  assert.equal(out[1], null);
  assert.equal(out[0].url, 'http://middleware:8080/api/things');
  assert.equal(out[0].headers['X-Service-Token'], 'jeton-de-test');
  assert.equal(out[0].payload.td.id, 'urn:museum:device:sim-bme280-03');
  assert.deepEqual(Object.keys(out[0].payload).sort(), ['deviceId', 'gatewayId', 'td', 'type', 'zoneId']);
});

const mutate = (change, topic) => {
  const msg = announcementMsg();
  const a = JSON.parse(msg.payload);
  change(a);
  return { topic: topic || msg.topic, payload: JSON.stringify(a) };
};
for (const [label, msg, reason] of [
  ['JSON casse', { topic: 'museum/v1/salle-02/sim-bme280-03/td', payload: '{"deviceId":' }, 'JSON_INVALIDE'],
  ['deviceId invalide', mutate((a) => { a.deviceId = 'a b'; }), 'ANNONCE_INVALIDE'],
  ['type invalide', mutate((a) => { a.type = 'x/y'; }), 'ANNONCE_INVALIDE'],
  ['topic incoherent', mutate(() => {}, 'museum/v1/salle-01/sim-bme280-03/td'), 'TOPIC_INCOHERENT'],
  ['td absente', mutate((a) => { delete a.td; }), 'TD_INVALIDE'],
  ['contexte TD 1.0', mutate((a) => { a.td['@context'] = 'https://www.w3.org/2019/wot/td/v1'; }), 'TD_INVALIDE'],
  ['id de TD d un autre appareil', mutate((a) => { a.td.id = 'urn:museum:device:autre'; }), 'TD_INVALIDE'],
  ['title vide', mutate((a) => { a.td.title = ' '; }), 'TD_INVALIDE'],
]) {
  test(`annonce TD rejetee : ${label}`, () => {
    const { out } = run('fn-td-validate', msg);
    assert.equal(out[0], null);
    assert.equal(out[1].reason, reason);
  });
}

test('aiguillage des reponses de /api/things', () => {
  const announcement = JSON.parse(announcementMsg().payload);
  const route = (statusCode, payload = '{}') => run('fn-td-route', { announcement, statusCode, payload }).out;
  const created = route(201, '{"status":"registered","deviceId":"sim-bme280-03","deviceStatus":"pending"}');
  assert.equal(created[0].result, 'registered (pending)');
  assert.equal(route(200, '{"deviceStatus":"active"}')[0].result, 'updated (active)');
  for (const c of [400, 403, 422]) assert.match(route(c)[1].reason, new RegExp(`^ANNONCE_REJETEE_${c}$`));
  for (const c of [0, 409, 500]) assert.ok(route(c)[2], `code ${c} reessaye`);
  assert.equal(route(401)[3].reason, 'JETON_REFUSE_401');
});

test('nouvel essai d annonce : meme corps, attente croissante, abandon', () => {
  const announcement = JSON.parse(announcementMsg().payload);
  const first = run('fn-td-retry', { announcement, attempt: 1, retryReason: 'HTTP 503' }).out;
  assert.deepEqual(first[0].payload, announcement);
  assert.equal(first[0].delay, 4000);
  assert.equal(first[0].headers['X-Service-Token'], 'jeton-de-test');
  assert.match(run('fn-td-retry', { announcement, attempt: 3, retryReason: 'HTTP 503' }).out[1].reason, /^ABANDON_ANNONCE_APRES_3_ESSAIS$/);
});

test('erreur reseau (TD) : code 0 puis nouvel essai', () => {
  const marked = run('fn-td-network-error', { error: { message: 'ECONNREFUSED' } }).out[0];
  assert.equal(marked.statusCode, 0);
  const announcement = JSON.parse(announcementMsg().payload);
  assert.match(run('fn-td-route', { ...marked, announcement }).out[2].retryReason, /ECONNREFUSED/);
});

// ---------------------------------------------------------------- pont de commandes HITL (P2)
const CTL_ENV = { CONTROL_SERVICE_TOKEN: 'jeton-controle-de-test', BACKEND_URL: 'http://middleware:8080/', CONTROL_MAX_ATTEMPTS: '3' };

function runCtl(id, msg, env = CTL_ENV, store = new Map()) {
  const n = byId[id];
  assert.equal(n?.type, 'function', `noeud function ${id} absent`);
  const errors = [];
  const node = { status: () => {}, error: (e) => errors.push(e), warn: () => {} };
  const context = { get: (k) => store.get(k), set: (k, v) => store.set(k, v) };
  const fn = new Function('msg', 'node', 'env', 'context', 'flow', 'global', n.func);
  const out = fn(structuredClone(msg), node, { get: (k) => env[k] }, context, {}, {});
  return { out: Array.isArray(out) ? out : [out], errors };
}

const cmd = (over = {}) => ({
  commandId: randomUUID(), proposalId: randomUUID(), deviceId: 'sim-hvac-02', zoneId: 'salle-02', seq: 1,
  action: 'setMode', input: 'cool', issuedAt: new Date().toISOString(),
  expiresAt: new Date(Date.now() + 5 * 60000).toISOString(), ...over,
});

test('pont HITL : onglet dedie, abonnement ack QoS 1, publication cmd QoS 1 non retenue', () => {
  assert.equal(byId['tab-control']?.type, 'tab');
  const ack = flows.find((n) => n.type === 'mqtt in' && n.topic === 'museum/v1/+/+/ack');
  assert.deepEqual([ack.qos, ack.datatype, ack.z], ['1', 'utf8', 'tab-control']);
  const out = byId['mqtt-cmd-out'];
  assert.deepEqual([out.type, out.qos, out.retain, out.topic, out.broker], ['mqtt out', '1', 'false', '', 'broker']);
  for (const n of flows.filter((x) => x.z === 'tab-control' && x.type === 'function')) {
    assert.ok(!n.func.includes('INGEST_SERVICE_TOKEN'), `${n.id} : le pont n utilise jamais le jeton d ingestion`);
    if (n.func.includes('X-Control-Token')) assert.ok(n.func.includes("env.get('CONTROL_SERVICE_TOKEN')"), n.id);
  }
  assert.ok(!/"X-Control-Token"\s*:\s*"[^"]/.test(JSON.stringify(flows)), 'jeton de controle en clair');
  for (const n of flows.filter((x) => x.z === 'tab-control' && x.type === 'switch')) assert.equal(n.wires.length, n.outputs, n.id);
});

test('releve : GET /api/control/commands/pending avec le jeton de controle, espace par CONTROL_POLL_SECONDS', () => {
  const store = new Map();
  const first = runCtl('fn-control-poll', {}, CTL_ENV, store).out[0];
  assert.equal(first.method, 'GET');
  assert.equal(first.url, 'http://middleware:8080/api/control/commands/pending');
  assert.equal(first.headers['X-Control-Token'], 'jeton-controle-de-test');
  assert.equal(first.headers['X-Service-Token'], undefined);
  assert.equal(runCtl('fn-control-poll', {}, CTL_ENV, store).out[0], null, 'deux releves dans la meme periode : un seul');
  store.set('lastPoll', Date.now() - 6000);
  assert.ok(runCtl('fn-control-poll', {}, CTL_ENV, store).out[0]);
  store.set('lastPoll', Date.now() - 6000);
  assert.equal(runCtl('fn-control-poll', {}, { ...CTL_ENV, CONTROL_POLL_SECONDS: '30' }, store).out[0], null);
  assert.equal(runCtl('fn-control-poll', {}, { BACKEND_URL: 'http://x' }).out[0], null, 'sans jeton : pont inactif');
});

test('commandes en attente : publiees dans l ordre sur leur topic cmd, puis signalees dispatched', () => {
  const a = cmd(), b = cmd({ action: 'setTargetTemperature', input: 21, seq: 2, proposalId: a.proposalId });
  const [publish, dispatched, rejected, alert] = runCtl('fn-control-split', { statusCode: 200, payload: JSON.stringify([a, b]) }).out;
  assert.equal(alert, null);
  assert.deepEqual(rejected, []);
  assert.deepEqual(publish.map((m) => m.topic), ['museum/v1/salle-02/sim-hvac-02/cmd', 'museum/v1/salle-02/sim-hvac-02/cmd']);
  assert.deepEqual(publish.map((m) => JSON.parse(m.payload).action), ['setMode', 'setTargetTemperature']);
  assert.deepEqual(Object.keys(JSON.parse(publish[0].payload)).sort(), ['action', 'commandId', 'expiresAt', 'input', 'issuedAt']);
  assert.ok(publish.every((m) => m.qos === 1 && m.retain === false));
  assert.equal(dispatched[1].url, `http://middleware:8080/api/control/commands/${b.commandId}/dispatched`);
  assert.equal(dispatched[1].headers['X-Control-Token'], 'jeton-controle-de-test');
  assert.equal(dispatched[1].stage, 'dispatched');
});

test('commandes mal formees ou expirees : jamais publiees, journalisees', () => {
  const list = [cmd({ commandId: 'oops' }), cmd({ action: 'reboot' }), cmd({ deviceId: 'a/b' }),
    cmd({ expiresAt: new Date(Date.now() - 1000).toISOString() }), cmd({ input: undefined })];
  const [publish, dispatched, rejected] = runCtl('fn-control-split', { statusCode: 200, payload: JSON.stringify(list) }).out;
  assert.deepEqual(publish, []);
  assert.deepEqual(dispatched, []);
  assert.deepEqual(rejected.map((r) => r.reason).sort(), ['COMMANDE_EXPIREE', 'COMMANDE_INVALIDE', 'COMMANDE_INVALIDE', 'COMMANDE_INVALIDE', 'COMMANDE_INVALIDE']);
});

test('reponse du releve : 401 alerte, 5xx et reseau attendent le releve suivant, JSON casse journalise', () => {
  assert.equal(runCtl('fn-control-split', { statusCode: 401, payload: '' }).out[3].reason, 'JETON_CONTROLE_REFUSE_401');
  for (const statusCode of [0, 500, 503]) assert.deepEqual(runCtl('fn-control-split', { statusCode, payload: '' }).out, [null, null, null, null]);
  assert.equal(runCtl('fn-control-split', { statusCode: 200, payload: '{oops' }).out[2].reason, 'REPONSE_INVALIDE');
  assert.equal(runCtl('fn-control-split', { statusCode: 200, payload: '{}' }).out[2].reason, 'REPONSE_INVALIDE');
});

const ackMsg = (body, topic = 'museum/v1/salle-02/sim-hvac-02/ack') => ({ topic, payload: JSON.stringify(body) });

test('acquittement valide : POST /api/control/commands/{id}/ack, appareil et zone tires du topic', () => {
  const id = randomUUID();
  const [send, rejected] = runCtl('fn-ack-validate', ackMsg({ commandId: id, deviceId: 'sim-hvac-02', status: 'DONE', appliedAt: new Date().toISOString(), state: { mode: 'cool' } })).out;
  assert.equal(rejected, null);
  assert.equal(send.url, `http://middleware:8080/api/control/commands/${id}/ack`);
  assert.equal(send.method, 'POST');
  assert.equal(send.headers['X-Control-Token'], 'jeton-controle-de-test');
  const body = JSON.parse(send.payload);
  assert.deepEqual([body.deviceId, body.zoneId, body.status], ['sim-hvac-02', 'salle-02', 'DONE']);
  assert.equal(body.state, undefined, 'seuls les champs du contrat sont relayes');
  assert.equal(send.body, send.payload);
});

for (const [label, msg, reason] of [
  ['JSON casse', { topic: 'museum/v1/salle-02/sim-hvac-02/ack', payload: '{"commandId":' }, 'JSON_INVALIDE'],
  ['commandId invalide', ackMsg({ commandId: '42', status: 'DONE' }), 'SCHEMA_INVALIDE'],
  ['statut inconnu', ackMsg({ commandId: randomUUID(), status: 'OK' }), 'SCHEMA_INVALIDE'],
  ['raison trop longue', ackMsg({ commandId: randomUUID(), status: 'REJECTED', reason: 'x'.repeat(501) }), 'SCHEMA_INVALIDE'],
  ['appareil usurpe', ackMsg({ commandId: randomUUID(), status: 'DONE', deviceId: 'sim-hvac-99' }), 'TOPIC_INCOHERENT'],
  ['topic invalide', ackMsg({ commandId: randomUUID(), status: 'DONE' }, 'museum/v1/salle-02/ack'), 'TOPIC_INVALIDE'],
  ['message trop grand', { topic: 'museum/v1/salle-02/sim-hvac-02/ack', payload: 'x'.repeat(5000) }, 'ACK_TROP_GRAND'],
]) {
  test(`acquittement rejete : ${label}`, () => {
    const [send, rejected] = runCtl('fn-ack-validate', msg).out;
    assert.equal(send, null);
    assert.equal(rejected.reason, reason);
  });
}

test('acquittement sans jeton de controle : rien n est relaye, erreur signalee', () => {
  const { out, errors } = runCtl('fn-ack-validate', ackMsg({ commandId: randomUUID(), status: 'DONE' }), { BACKEND_URL: 'http://x' });
  assert.equal(out[0], null);
  assert.equal(out[1].reason, 'JETON_CONTROLE_ABSENT');
  assert.equal(errors.length, 1);
});

test('aiguillage des reponses dispatched / ack : 4xx sans nouvel essai, 5xx et reseau reessayes, 401 alerte', () => {
  const route = (statusCode) => runCtl('fn-control-route', { statusCode, stage: 'ack', ack: { commandId: 'c' }, payload: '{}' }).out.findIndex((o) => o !== null);
  for (const c of [200, 204]) assert.equal(route(c), 0);
  for (const c of [400, 404, 409, 422]) assert.equal(route(c), 1);
  for (const c of [0, 500, 502, 503]) assert.equal(route(c), 2);
  assert.equal(route(401), 3);
});

test('nouvel essai du pont : meme corps et jeton, attente croissante, abandon apres le maximum', () => {
  const body = JSON.stringify({ deviceId: 'sim-hvac-02', zoneId: 'salle-02', status: 'DONE' });
  const [again] = runCtl('fn-control-retry', { stage: 'ack', body, payload: '{"error":"x"}', headers: {}, statusCode: 503, retryReason: 'HTTP 503' }).out;
  assert.equal(again.payload, body);
  assert.equal(again.delay, 2000);
  assert.equal(again.headers['X-Control-Token'], 'jeton-controle-de-test');
  assert.equal(again.statusCode, undefined);
  const [, abandoned] = runCtl('fn-control-retry', { stage: 'ack', body, attempt: 3, retryReason: 'HTTP 503', ack: { commandId: 'c' } }).out;
  assert.equal(abandoned.reason, 'ABANDON_APRES_3_ESSAIS');
  const keep = runCtl('fn-control-keep-dispatched', { payload: '{"a":1}' }).out[0];
  assert.equal(keep.body, '{"a":1}');
  assert.equal(runCtl('fn-control-network-error', { error: { message: 'ECONNREFUSED' } }).out[0].statusCode, 0);
});

// ---------------------------------------------------------------- presence des appareils (re-validation HITL, P3)
const statusMsg = (body, topic = 'museum/v1/salle-02/sim-hvac-02/status') => ({ topic, payload: JSON.stringify(body) });

test('presence : statut retenu relaye en POST /api/control/devices/{id}/presence avec le jeton de controle', () => {
  const sub = flows.find((n) => n.type === 'mqtt in' && n.z === 'tab-control' && n.topic === 'museum/v1/+/+/status');
  assert.deepEqual([sub?.qos, sub?.datatype], ['1', 'utf8']);
  const [send, rejected] = runCtl('fn-presence-validate', statusMsg({ status: 'online', deviceId: 'sim-hvac-02', gatewayId: 'gw-1' })).out;
  assert.equal(rejected, null);
  assert.equal(send.url, 'http://middleware:8080/api/control/devices/sim-hvac-02/presence');
  assert.equal(send.headers['X-Control-Token'], 'jeton-controle-de-test');
  assert.deepEqual(JSON.parse(send.payload), { deviceId: 'sim-hvac-02', zoneId: 'salle-02', status: 'online' });
  assert.equal(send.stage, 'presence');
  assert.equal(JSON.parse(runCtl('fn-presence-validate', statusMsg({ status: 'offline', reason: 'lwt' })).out[0].payload).status, 'offline');
});

for (const [label, msg, reason] of [
  ['statut inconnu', statusMsg({ status: 'up' }), 'SCHEMA_INVALIDE'],
  ['appareil usurpe', statusMsg({ status: 'online', deviceId: 'sim-hvac-99' }), 'TOPIC_INCOHERENT'],
  ['topic invalide', statusMsg({ status: 'online' }, 'museum/v1/salle-02/status'), 'TOPIC_INVALIDE'],
  ['JSON casse', { topic: 'museum/v1/salle-02/sim-hvac-02/status', payload: '{' }, 'JSON_INVALIDE'],
]) {
  test(`presence rejetee : ${label}`, () => {
    const [send, rejected] = runCtl('fn-presence-validate', msg).out;
    assert.equal(send, null);
    assert.equal(rejected.reason, reason);
  });
}

test('presence : pont inactif sans jeton, nouvel essai et erreur reseau routes vers le bon appel', () => {
  assert.deepEqual(runCtl('fn-presence-validate', statusMsg({ status: 'online' }), { BACKEND_URL: 'http://x' }).out, [null, null]);
  const sw = byId['fn-control-retry-switch'];
  const idx = sw.rules.findIndex((r) => r.v === 'presence');
  assert.ok(idx >= 0);
  assert.deepEqual(sw.wires[idx], ['delay-control-presence']);
  assert.deepEqual(byId['delay-control-presence'].wires, [['http-control-presence']]);
  assert.ok(byId['catch-control'].scope.includes('http-control-presence'));
  assert.deepEqual(byId['http-control-presence'].wires, [['fn-control-route']]);
  const rejected = runCtl('fn-control-route', { statusCode: 404, stage: 'presence', presence: { deviceId: 'sim-x' }, payload: '{}' }).out[1];
  assert.match(rejected.detail, /presence sim-x/);
});
