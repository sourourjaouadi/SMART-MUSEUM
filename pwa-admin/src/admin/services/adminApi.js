import { clearSession, getAccessToken } from './adminSession.js';

// Admin API client. Same patterns as pwa-client/src/services/api.js: base URL from
// VITE_API_BASE_URL, request timeout, Bearer token, ApiError, and 401 -> session cleared.
const DEFAULT_API_BASE_URL = 'https://api.smartmuseum.test/api';
const DEFAULT_TIMEOUT_MS = 10_000;
const SAFE_BACKEND_ERROR_CODE = /^[A-Z0-9_]{1,64}$/;
const DEVICE_STATUSES = new Set(['pending', 'active', 'rejected', 'offline']);

export class ApiError extends Error {
  constructor(message, { code, status, cause, backendError } = {}) {
    super(message, { cause });
    this.name = 'ApiError';
    this.code = code;
    this.status = status;
    this.backendErrorCode =
      typeof backendError?.error === 'string' && SAFE_BACKEND_ERROR_CODE.test(backendError.error)
        ? backendError.error
        : undefined;
    this.backendMessage =
      typeof backendError?.message === 'string' && backendError.message.length <= 300
        ? backendError.message
        : undefined;
  }
}

async function readBackendError(response) {
  try {
    const payload = JSON.parse(await response.text());
    return payload && typeof payload === 'object' && typeof payload.error === 'string'
      ? payload
      : undefined;
  } catch {
    return undefined;
  }
}

function httpErrorMessage(status, { authenticated, conflictMessage, notFoundMessage, backendError }) {
  if (status === 401) {
    return authenticated
      ? 'Your session has ended. Sign in again.'
      : 'The email or password was not accepted.';
  }
  if (status === 403) return 'This action requires an administrator account.';
  if (status === 404) return notFoundMessage ?? 'This device or zone no longer exists. Refresh the list.';
  if (status === 409) return conflictMessage ?? 'The request conflicts with the current state. Refresh and try again.';
  if (status === 400) {
    return typeof backendError?.message === 'string' && backendError.message.length <= 300
      ? `The server rejected the values: ${backendError.message}`
      : 'The server rejected the submitted values.';
  }
  if (status === 503) return 'A backend service is unavailable. Try again later.';
  return `The API request failed with HTTP ${status}.`;
}

function isLocation(location) {
  return (
    location != null &&
    typeof location === 'object' &&
    Number.isFinite(location.latitude) &&
    location.latitude >= -90 && location.latitude <= 90 &&
    Number.isFinite(location.longitude) &&
    location.longitude >= -180 && location.longitude <= 180 &&
    (location.floor == null || Number.isInteger(location.floor))
  );
}

function isDevice(device) {
  return (
    device != null &&
    typeof device === 'object' &&
    !Array.isArray(device) &&
    typeof device.deviceId === 'string' &&
    typeof device.zoneId === 'string' &&
    DEVICE_STATUSES.has(device.status) &&
    ['type', 'gatewayId', 'lastSeenAt', 'thingId'].every(
      (field) => device[field] == null || typeof device[field] === 'string',
    ) &&
    (device.location == null || isLocation(device.location)) &&
    (device.locationSource == null || ['device', 'zone'].includes(device.locationSource))
  );
}

function isZone(zone) {
  return (
    zone != null &&
    typeof zone === 'object' &&
    !Array.isArray(zone) &&
    typeof zone.zoneId === 'string' &&
    (zone.name == null || typeof zone.name === 'string') &&
    (zone.location == null || isLocation(zone.location))
  );
}

function isThingDescription(td) {
  return (
    td != null &&
    typeof td === 'object' &&
    !Array.isArray(td) &&
    typeof td.id === 'string' &&
    typeof td.title === 'string' &&
    ['properties', 'actions', 'events'].every(
      (field) => td[field] == null || (typeof td[field] === 'object' && !Array.isArray(td[field])),
    )
  );
}

function invalid(endpoint) {
  return new ApiError(`${endpoint} returned an unexpected response.`, { code: 'INVALID_RESPONSE' });
}

function list(payload, check, endpoint) {
  if (!Array.isArray(payload) || !payload.every(check)) throw invalid(endpoint);
  return payload;
}

function one(payload, check, endpoint) {
  if (!check(payload)) throw invalid(endpoint);
  return payload;
}

const ALERT_STATES = new Set(['OPEN', 'ACKNOWLEDGED', 'RESOLVED']);
const PROPOSAL_STATES = new Set([
  'PENDING', 'APPROVED', 'QUEUED', 'EXECUTING', 'DONE', 'FAILED', 'REJECTED', 'EXPIRED', 'CANCELLED', 'BLOCKED',
]);
const IDEMPOTENCY_KEY = /^[A-Za-z0-9._:-]{1,128}$/;

function isAlert(alert) {
  return (
    alert != null && typeof alert === 'object' && !Array.isArray(alert) &&
    typeof alert.alertId === 'string' &&
    typeof alert.zoneId === 'string' &&
    typeof alert.property === 'string' &&
    ['WARNING', 'CRITICAL'].includes(alert.severity) &&
    ALERT_STATES.has(alert.state)
  );
}

function isProposal(proposal) {
  return (
    proposal != null && typeof proposal === 'object' && !Array.isArray(proposal) &&
    typeof proposal.proposalId === 'string' &&
    typeof proposal.zoneId === 'string' &&
    PROPOSAL_STATES.has(proposal.state) &&
    (proposal.parameters == null || (typeof proposal.parameters === 'object' && !Array.isArray(proposal.parameters))) &&
    (proposal.decisions == null || Array.isArray(proposal.decisions)) &&
    (proposal.commands == null || Array.isArray(proposal.commands))
  );
}

function isZoneControl(control) {
  return (
    control != null && typeof control === 'object' &&
    typeof control.zoneId === 'string' &&
    typeof control.stopped === 'boolean'
  );
}

function isThresholds(payload) {
  return (
    payload != null && typeof payload === 'object' &&
    Array.isArray(payload.thresholds) &&
    payload.thresholds.every((t) => t && typeof t.property === 'string')
  );
}

function isMeasurement(m) {
  return m != null && typeof m === 'object' && typeof m.property === 'string' && Number.isFinite(m.value);
}

function isExplanation(e) {
  return e != null && typeof e === 'object' && typeof e.proposalId === 'string' && typeof e.explanation === 'string' &&
    (e.sources == null || Array.isArray(e.sources));
}

function isMetrics(m) {
  return m != null && typeof m === 'object' && Number.isInteger(m.runs) && typeof m.from === 'string';
}

/** Proposal, alert and zone identifiers (CORE accepts ':' in proposal IDs). */
function recordId(value, name) {
  if (typeof value !== 'string' || !/^[A-Za-z0-9._:-]{1,64}$/.test(value)) {
    throw new TypeError(`${name} must be a valid identifier.`);
  }
  return encodeURIComponent(value);
}

function query(params) {
  const search = new URLSearchParams();
  for (const [key, value] of Object.entries(params)) {
    if (value !== undefined && value !== null && value !== '') search.set(key, String(value));
  }
  const text = search.toString();
  return text ? `?${text}` : '';
}

function segment(value, name) {
  if (typeof value !== 'string' || !/^[A-Za-z0-9._-]{1,64}$/.test(value)) {
    throw new TypeError(`${name} must be a valid identifier.`);
  }
  return encodeURIComponent(value);
}

export function createAdminApiClient({
  baseUrl = import.meta.env?.VITE_API_BASE_URL ?? DEFAULT_API_BASE_URL,
  timeoutMs = Number(import.meta.env?.VITE_API_TIMEOUT_MS) || DEFAULT_TIMEOUT_MS,
  fetchImpl = globalThis.fetch,
  getToken = getAccessToken,
  onUnauthorized = () => clearSession({ expired: true }),
} = {}) {
  const normalizedBaseUrl = baseUrl.replace(/\/+$/, '');

  function requestUrl(path) {
    const withoutDuplicateApi = normalizedBaseUrl.endsWith('/api') && path.startsWith('/api/')
      ? path.slice('/api'.length)
      : path;
    return `${normalizedBaseUrl}${withoutDuplicateApi}`;
  }

  async function request(path, {
    method = 'GET',
    body,
    authenticated = true,
    conflictMessage,
    notFoundMessage,
    signal,
    idempotencyKey,
  } = {}) {
    if (typeof fetchImpl !== 'function') {
      throw new ApiError('No fetch implementation is available.', { code: 'NETWORK_ERROR' });
    }
    const controller = new AbortController();
    const timeoutId = setTimeout(
      () => controller.abort(new DOMException('The API request timed out.', 'TimeoutError')),
      timeoutMs,
    );
    const abortFromCaller = () => controller.abort(signal.reason);
    if (signal?.aborted) abortFromCaller();
    else signal?.addEventListener('abort', abortFromCaller, { once: true });

    const timedOut = () => controller.signal.reason?.name === 'TimeoutError';
    try {
      const headers = { Accept: 'application/json' };
      if (body !== undefined) headers['Content-Type'] = 'application/json';
      const token = authenticated ? getToken() : null;
      if (token) headers.Authorization = `Bearer ${token}`;
      if (idempotencyKey) headers['Idempotency-Key'] = idempotencyKey;

      let response;
      try {
        response = await fetchImpl(requestUrl(path), {
          method,
          headers,
          ...(body === undefined ? {} : { body: JSON.stringify(body) }),
          signal: controller.signal,
        });
      } catch (error) {
        if (timedOut()) {
          throw new ApiError(`The API did not answer within ${timeoutMs / 1000} s.`, { code: 'TIMEOUT', cause: error });
        }
        if (controller.signal.aborted) throw error;
        throw new ApiError('The API could not be reached. Check the network and the middleware.', {
          code: 'NETWORK_ERROR',
          cause: error,
        });
      }

      if (!response.ok) {
        const backendError = await readBackendError(response);
        if (response.status === 401 && authenticated) onUnauthorized();
        throw new ApiError(
          httpErrorMessage(response.status, { authenticated, conflictMessage, notFoundMessage, backendError }),
          { code: 'HTTP_ERROR', status: response.status, backendError },
        );
      }

      const text = await response.text();
      try {
        return text ? JSON.parse(text) : null;
      } catch (error) {
        throw new ApiError(`${method} ${path} returned invalid JSON.`, { code: 'INVALID_JSON', cause: error });
      }
    } finally {
      clearTimeout(timeoutId);
      signal?.removeEventListener('abort', abortFromCaller);
    }
  }

  return {
    async login(email, password, options = {}) {
      return request('/api/auth/login', {
        ...options,
        method: 'POST',
        body: { email, password },
        authenticated: false,
      });
    },

    async getDevices(options) {
      return list(await request('/api/devices', options), isDevice, '/api/devices');
    },

    /** W3C WoT Thing Description of a device (ADMIN only). */
    async getThingDescription(deviceId, options) {
      const path = `/api/things/${segment(deviceId, 'deviceId')}`;
      return one(await request(path, {
        ...options,
        notFoundMessage: 'No Thing Description is registered for this device.',
      }), isThingDescription, path);
    },

    async approveDevice(deviceId, options) {
      const path = `/api/devices/${segment(deviceId, 'deviceId')}/approve`;
      return one(await request(path, {
        ...options,
        method: 'POST',
        conflictMessage: 'This device cannot be approved yet: no Thing Description is registered for it.',
      }), isDevice, path);
    },

    async rejectDevice(deviceId, options) {
      const path = `/api/devices/${segment(deviceId, 'deviceId')}/reject`;
      return one(await request(path, { ...options, method: 'POST' }), isDevice, path);
    },

    async assignDeviceLocation(deviceId, location, options) {
      const path = `/api/devices/${segment(deviceId, 'deviceId')}/location`;
      return one(await request(path, {
        ...options,
        method: 'PUT',
        body: location,
        conflictMessage: 'Approve this device before assigning it a location.',
      }), isDevice, path);
    },

    async clearDeviceLocation(deviceId, options) {
      const path = `/api/devices/${segment(deviceId, 'deviceId')}/location`;
      return one(await request(path, {
        ...options,
        method: 'DELETE',
        conflictMessage: 'Approve this device before changing its location.',
      }), isDevice, path);
    },

    async getZones(options) {
      return list(await request('/api/zones', options), isZone, '/api/zones');
    },

    async saveZone(zoneId, { name, location }, options) {
      const path = `/api/zones/${segment(zoneId, 'zoneId')}`;
      return one(await request(path, { ...options, method: 'PUT', body: { name, location } }), isZone, path);
    },

    async provisionClient({ name, email, password, zoneIds }, options) {
      const account = await request('/api/users', {
        ...options,
        method: 'POST',
        body: { name, email, password, zoneIds },
        conflictMessage: 'An account with this email already exists.',
      });
      if (!account || typeof account.userId !== 'string' || account.role !== 'CLIENT') {
        throw invalid('/api/users');
      }
      return account;
    },

    // ---- Climate supervision and HITL (Phase 6) ----

    async getAlerts({ zoneId, state } = {}, options) {
      if (state && !ALERT_STATES.has(state)) throw new TypeError('state must be OPEN, ACKNOWLEDGED or RESOLVED.');
      const path = `/api/alerts${query({ zoneId: zoneId && segment(zoneId, 'zoneId'), state })}`;
      return list(await request(path, options), isAlert, '/api/alerts');
    },

    async acknowledgeAlert(alertId, options) {
      const path = `/api/alerts/${recordId(alertId, 'alertId')}/acknowledge`;
      return one(await request(path, {
        ...options,
        method: 'POST',
        notFoundMessage: 'This alert no longer exists. Refresh the list.',
        conflictMessage: 'This alert is no longer open.',
      }), isAlert, path);
    },

    async getProposals({ zoneId, state } = {}, options) {
      if (state && !PROPOSAL_STATES.has(state)) throw new TypeError('Unknown proposal state.');
      const path = `/api/actions${query({ zoneId: zoneId && segment(zoneId, 'zoneId'), state })}`;
      return list(await request(path, options), isProposal, '/api/actions');
    },

    async getProposal(proposalId, options) {
      const path = `/api/actions/${recordId(proposalId, 'proposalId')}`;
      return one(await request(path, {
        ...options,
        notFoundMessage: 'This proposal no longer exists. Refresh the list.',
      }), isProposal, path);
    },

    /** HITL approval: the Idempotency-Key makes a retried click safe; parameters are re-bounded by CORE. */
    async approveProposal(proposalId, { idempotencyKey, parameters } = {}, options) {
      if (typeof idempotencyKey !== 'string' || !IDEMPOTENCY_KEY.test(idempotencyKey)) {
        throw new TypeError('idempotencyKey must contain 1 to 128 safe characters.');
      }
      const path = `/api/actions/${recordId(proposalId, 'proposalId')}/approve`;
      return one(await request(path, {
        ...options,
        method: 'POST',
        idempotencyKey,
        body: parameters ? { parameters } : {},
        notFoundMessage: 'This proposal no longer exists. Refresh the list.',
        conflictMessage: 'This proposal is no longer pending (already decided, expired or control stopped).',
      }), isProposal, path);
    },

    async rejectProposal(proposalId, { reason, idempotencyKey } = {}, options) {
      const trimmed = typeof reason === 'string' ? reason.trim() : '';
      if (!trimmed || trimmed.length > 500) throw new TypeError('A rejection reason is required (1 to 500 characters).');
      const path = `/api/actions/${recordId(proposalId, 'proposalId')}/reject`;
      return one(await request(path, {
        ...options,
        method: 'POST',
        idempotencyKey,
        body: { reason: trimmed },
        notFoundMessage: 'This proposal no longer exists. Refresh the list.',
        conflictMessage: 'This proposal is no longer pending.',
      }), isProposal, path);
    },

    async explainProposal(proposalId, options) {
      const path = `/api/actions/${recordId(proposalId, 'proposalId')}/explain`;
      return one(await request(path, {
        ...options,
        method: 'POST',
        notFoundMessage: 'This proposal no longer exists. Refresh the list.',
      }), isExplanation, path);
    },

    async getZoneControl(zoneId, options) {
      const path = `/api/control/zones/${segment(zoneId, 'zoneId')}`;
      return one(await request(path, options), isZoneControl, path);
    },

    async stopZone(zoneId, options) {
      const path = `/api/control/zones/${segment(zoneId, 'zoneId')}/stop`;
      return one(await request(path, { ...options, method: 'POST' }), isZoneControl, path);
    },

    async resumeZone(zoneId, options) {
      const path = `/api/control/zones/${segment(zoneId, 'zoneId')}/resume`;
      return one(await request(path, { ...options, method: 'POST' }), isZoneControl, path);
    },

    async getThresholds(zoneId, options) {
      const path = `/api/zones/${segment(zoneId, 'zoneId')}/thresholds`;
      return one(await request(path, {
        ...options,
        notFoundMessage: 'No thresholds are configured for this zone yet.',
      }), isThresholds, path);
    },

    async saveThresholds(zoneId, thresholds, options) {
      const path = `/api/zones/${segment(zoneId, 'zoneId')}/thresholds`;
      return one(await request(path, {
        ...options,
        method: 'PUT',
        body: { zoneId, thresholds },
      }), isThresholds, path);
    },

    async getLatestMeasurements(zoneId, options) {
      const path = `/api/measurements/latest${query({ zoneId: segment(zoneId, 'zoneId') })}`;
      return list(await request(path, options), isMeasurement, '/api/measurements/latest');
    },

    async getMeasurements({ deviceId, property, from, to, limit } = {}, options) {
      const path = `/api/measurements${query({ deviceId: segment(deviceId, 'deviceId'), property, from, to, limit })}`;
      return list(await request(path, options), isMeasurement, '/api/measurements');
    },

    async getAiMetrics({ from, to } = {}, options) {
      const path = `/api/ai/ops/metrics${query({ from, to })}`;
      return one(await request(path, options), isMetrics, '/api/ai/ops/metrics');
    },
  };
}
