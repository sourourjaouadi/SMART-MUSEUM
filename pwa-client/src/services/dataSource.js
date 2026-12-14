import {
  askAssistant as askApiAssistant,
  deleteAssistantConversation as deleteApiAssistantConversation,
  getAssistantConversation as getApiAssistantConversation,
  getDevices as getApiDevices,
  getLatestMeasurements as getApiLatestMeasurements,
  getMeasurements as getApiMeasurements,
  getAlerts as getApiAlerts,
  getZones as getApiZones,
  listAssistantConversations as listApiAssistantConversations,
  sendAssistantFeedback as sendApiAssistantFeedback,
} from './api.js';
import { MOCK_DATA as DEMO_DATA } from './mockData.js';

// Demo records exist only in mock builds: Vite inlines VITE_DATA_MODE, so api builds
// keep the empty set and drop the sample data from the bundle.
const MOCK_DATA = import.meta.env?.VITE_DATA_MODE === 'api'
  ? { devices: [], measurements: [], zones: [] }
  : DEMO_DATA;

export const DATA_MODES = Object.freeze({
  MOCK: 'mock',
  API: 'api',
});

export const DEFAULT_DATA_MODE =
  (import.meta.env?.VITE_DATA_MODE ?? 'mock') === DATA_MODES.API
    ? DATA_MODES.API
    : DATA_MODES.MOCK;

export function getAvailableZones(devices = MOCK_DATA.devices) {
  const zones = new Map();
  for (const device of devices) {
    const zoneId = device?.zoneId;
    if (typeof zoneId !== 'string' || zoneId.trim() === '') {
      continue;
    }

    if (!zones.has(zoneId)) {
      const shortLabel = /^salle-\d+$/.test(zoneId)
        ? `Salle ${zoneId.slice(-2)}`
        : zoneId;
      zones.set(zoneId, {
        id: zoneId,
        shortLabel,
        name: shortLabel,
        description: 'Museum monitoring zone',
        deviceId: device.deviceId,
      });
    }
  }
  return [...zones.values()];
}

export function getAvailableDevices(mode, apiDevices = []) {
  if (mode === DATA_MODES.MOCK) {
    return MOCK_DATA.devices;
  }
  if (mode === DATA_MODES.API) {
    return apiDevices;
  }
  throw new TypeError(`Unsupported data mode: ${mode}`);
}

/**
 * Zone metadata (name, WGS84 location) is optional: if /api/zones is unavailable
 * the dashboard still shows devices and measurements, with `zone: null`.
 */
async function getApiZone(zoneId, signal) {
  try {
    const zones = await getApiZones({ signal });
    return zones.find((zone) => zone.zoneId === zoneId) ?? null;
  } catch (error) {
    if (error?.name === 'AbortError') throw error;
    return null;
  }
}

export async function getZoneData(zoneId, { mode = DEFAULT_DATA_MODE, signal } = {}) {
  if (mode === DATA_MODES.MOCK) {
    return {
      devices: MOCK_DATA.devices.filter((device) => device.zoneId === zoneId),
      measurements: MOCK_DATA.measurements.filter(
        (measurement) => measurement.zoneId === zoneId,
      ),
      zone: MOCK_DATA.zones.find((zone) => zone.zoneId === zoneId) ?? null,
    };
  }

  if (mode !== DATA_MODES.API) {
    throw new TypeError(`Unsupported data mode: ${mode}`);
  }

  const [devices, zone] = await Promise.all([
    getApiDevices({ signal }),
    getApiZone(zoneId, signal),
  ]);
  if (!devices.some((device) => device?.zoneId === zoneId)) {
    return { devices, measurements: [], zone };
  }

  const measurements = await getApiLatestMeasurements(zoneId, { signal });
  return { devices, measurements, zone };
}

export async function getMeasurementHistory(
  { deviceId, property, from, to, limit },
  { mode = DEFAULT_DATA_MODE, signal } = {},
) {
  if (!deviceId || !property) {
    throw new TypeError('deviceId and property are required for measurement history.');
  }

  if (mode === DATA_MODES.API) {
    return getApiMeasurements({ deviceId, property, from, to, limit, signal });
  }

  if (mode !== DATA_MODES.MOCK) {
    throw new TypeError(`Unsupported data mode: ${mode}`);
  }

  const parsedLimit = limit === undefined || limit === '' ? 1000 : Number(limit);
  if (!Number.isInteger(parsedLimit) || parsedLimit < 1 || parsedLimit > 5000) {
    throw new RangeError('History limit must be an integer between 1 and 5000.');
  }

  const fromTime = from ? Date.parse(from) : Number.NEGATIVE_INFINITY;
  const toTime = to ? Date.parse(to) : Number.POSITIVE_INFINITY;
  if (!Number.isFinite(fromTime) && from) {
    throw new TypeError('The history start date is invalid.');
  }
  if (!Number.isFinite(toTime) && to) {
    throw new TypeError('The history end date is invalid.');
  }
  if (fromTime > toTime) {
    throw new RangeError('The history start date must not be after its end date.');
  }

  return MOCK_DATA.measurements
    .filter((measurement) => {
      const observedAt = Date.parse(measurement.observedAt);
      return (
        measurement.deviceId === deviceId &&
        measurement.property === property &&
        observedAt >= fromTime &&
        observedAt <= toTime
      );
    })
    .sort((left, right) => Date.parse(left.observedAt) - Date.parse(right.observedAt))
    .slice(0, parsedLimit);
}

/** Fixed answer of the demo mode: same shape as POST /api/ai/chat, no network. */
export const MOCK_ASSISTANT_ANSWER = Object.freeze({
  answer: [
    'Mesures observées',
    '- Zone salle-01, capteur bme280-01 : température 21.4 °C, humidité relative 48 % (données de démonstration).',
    '',
    'Recommandations',
    "- Garder une humidité relative stable, proche de 50 %, et éviter les variations rapides (Source : Guide température et humidité relative).",
    '',
    'Mode démonstration : réponse fixe, sans modèle de langage.',
  ].join('\n'),
  toolsUsed: ['listMyZones', 'getLatestMeasurements', 'searchApprovedGuidance'],
  sources: ['Guide température et humidité relative'],
  mode: 'mock',
  runId: 'demo-run',
});

/** Asks the conservation assistant: fixed answer in demo mode, POST /api/ai/chat in API mode. */
export async function askAssistant(
  message, { mode = DEFAULT_DATA_MODE, conversationId, idempotencyKey, signal } = {},
) {
  if (typeof message !== 'string' || message.trim() === '') {
    throw new TypeError('The question must not be empty.');
  }
  if (mode === DATA_MODES.MOCK) {
    return { ...MOCK_ASSISTANT_ANSWER, conversationId: conversationId ?? 'demo-conversation' };
  }
  if (mode !== DATA_MODES.API) {
    throw new TypeError(`Unsupported data mode: ${mode}`);
  }
  return askApiAssistant(message, conversationId, { idempotencyKey, signal });
}

export async function listAssistantConversations({ mode = DEFAULT_DATA_MODE, signal } = {}) {
  if (mode === DATA_MODES.MOCK) return [];
  if (mode !== DATA_MODES.API) {
    throw new TypeError(`Unsupported data mode: ${mode}`);
  }
  return listApiAssistantConversations({ signal });
}

export async function getAssistantConversation(
  conversationId,
  { mode = DEFAULT_DATA_MODE, signal } = {},
) {
  if (mode !== DATA_MODES.API) {
    throw new TypeError('Saved conversations are available only in live API mode.');
  }
  return getApiAssistantConversation(conversationId, { signal });
}

export async function deleteAssistantConversation(
  conversationId,
  { mode = DEFAULT_DATA_MODE, signal } = {},
) {
  if (mode !== DATA_MODES.API) {
    throw new TypeError('Saved conversations are available only in live API mode.');
  }
  return deleteApiAssistantConversation(conversationId, { signal });
}

/** Demo alerts (same shape as GET /api/alerts); empty in api builds, like the other demo records. */
const MOCK_ALERTS = import.meta.env?.VITE_DATA_MODE === 'api' ? [] : [
  {
    alertId: 'demo-alert-1',
    zoneId: 'salle-01',
    property: 'humidity',
    rule: 'OUT_OF_RANGE',
    severity: 'WARNING',
    state: 'OPEN',
    message: 'Humidité relative au-dessus du seuil (données de démonstration).',
    openedAt: '2026-11-01T08:30:00Z',
    lastValue: 61.5,
    unit: '%',
  },
];

/** Alerts of a zone: demo records in mock mode, GET /api/alerts in API mode. */
export async function getAlerts(zoneId, { mode = DEFAULT_DATA_MODE, state, signal } = {}) {
  if (mode === DATA_MODES.MOCK) {
    return MOCK_ALERTS.filter((alert) =>
      (!zoneId || alert.zoneId === zoneId) && (!state || alert.state === state))
      .map((alert) => ({ ...alert }));
  }
  if (mode !== DATA_MODES.API) {
    throw new TypeError(`Unsupported data mode: ${mode}`);
  }
  return getApiAlerts({ zoneId, state, signal });
}

/** Feedback on one assistant answer: acknowledged locally in demo mode, POST /api/ai/feedback in API mode. */
export async function sendAssistantFeedback(
  runId, rating, { mode = DEFAULT_DATA_MODE, reason, signal } = {},
) {
  if (rating !== 'up' && rating !== 'down') {
    throw new TypeError('rating must be "up" or "down".');
  }
  if (mode === DATA_MODES.MOCK) {
    return { runId, rating, updatedAt: new Date().toISOString() };
  }
  if (mode !== DATA_MODES.API) {
    throw new TypeError(`Unsupported data mode: ${mode}`);
  }
  return sendApiAssistantFeedback(runId, rating, reason, { signal });
}
