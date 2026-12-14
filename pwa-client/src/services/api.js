import { clearSession, getAccessToken } from './authSession.js';

const DEFAULT_API_BASE_URL = 'https://api.smartmuseum.test/api';
const DEFAULT_TIMEOUT_MS = 10_000;
const VALID_SOURCES = new Set(['real', 'simulated']);
const VALID_QUALITY_VALUES = new Set(['good', 'uncertain', 'bad']);
const SAFE_BACKEND_ERROR_CODE = /^[A-Z0-9_]{1,64}$/;
const VALID_ASSISTANT_ROLES = new Set(['user', 'assistant']);
const CONVERSATION_ID_PATTERN = /^[A-Za-z0-9_-]{1,64}$/;
const IDEMPOTENCY_KEY_PATTERN = /^[A-Za-z0-9._:-]{1,128}$/;

export class ApiError extends Error {
  constructor(message, { code, status, cause, backendError } = {}) {
    super(message, { cause });
    this.name = 'ApiError';
    this.code = code;
    this.status = status;
    this.backendError = backendError;
    this.backendErrorCode =
      typeof backendError?.error === 'string' &&
      SAFE_BACKEND_ERROR_CODE.test(backendError.error)
        ? backendError.error
        : undefined;
  }
}

async function readBackendError(response) {
  const text = await response.text();
  let payload;
  try {
    payload = JSON.parse(text);
  } catch {
    return undefined;
  }

  if (
    !payload ||
    typeof payload !== 'object' ||
    Array.isArray(payload) ||
    typeof payload.error !== 'string' ||
    typeof payload.message !== 'string'
  ) {
    return undefined;
  }

  return {
    error: payload.error,
    message: payload.message,
  };
}

function validateMeasurements(payload, endpoint) {
  if (!Array.isArray(payload)) {
    throw new ApiError(`${endpoint} returned an invalid response; expected an array.`, {
      code: 'INVALID_RESPONSE',
    });
  }

  const requiredFields = [
    'measurementId',
    'deviceId',
    'zoneId',
    'property',
    'unit',
    'observedAt',
  ];

  const invalidIndex = payload.findIndex((measurement) => {
    if (!measurement || typeof measurement !== 'object' || Array.isArray(measurement)) {
      return true;
    }

    if (
      requiredFields.some((field) => typeof measurement[field] !== 'string') ||
      typeof measurement.value !== 'number' ||
      !Number.isFinite(measurement.value) ||
      !VALID_SOURCES.has(measurement.source) ||
      !Number.isFinite(Date.parse(measurement.observedAt))
    ) {
      return true;
    }

    if (
      measurement.gatewayId != null &&
      typeof measurement.gatewayId !== 'string'
    ) {
      return true;
    }

    if (
      measurement.receivedAt != null &&
      (typeof measurement.receivedAt !== 'string' ||
        !Number.isFinite(Date.parse(measurement.receivedAt)))
    ) {
      return true;
    }

    return (
      measurement.quality != null &&
      !VALID_QUALITY_VALUES.has(measurement.quality)
    );
  });

  if (invalidIndex !== -1) {
    throw new ApiError(
      `${endpoint} returned an invalid measurement at index ${invalidIndex}.`,
      { code: 'INVALID_RESPONSE' },
    );
  }

  return payload;
}

function validateDevices(payload) {
  if (!Array.isArray(payload)) {
    throw new ApiError('/api/devices returned an invalid response; expected an array.', {
      code: 'INVALID_RESPONSE',
    });
  }

  const optionalStringFields = ['gatewayId', 'status', 'lastSeenAt'];
  const invalidIndex = payload.findIndex((device) => {
    if (
      !device ||
      typeof device !== 'object' ||
      Array.isArray(device) ||
      typeof device.deviceId !== 'string' ||
      typeof device.zoneId !== 'string'
    ) {
      return true;
    }

    return optionalStringFields.some(
      (field) =>
        device[field] != null &&
        typeof device[field] !== 'string',
    );
  });

  if (invalidIndex !== -1) {
    throw new ApiError(
      `/api/devices returned an invalid device at index ${invalidIndex}.`,
      { code: 'INVALID_RESPONSE' },
    );
  }

  return payload;
}

function isValidLocation(location) {
  return (
    location != null &&
    typeof location === 'object' &&
    typeof location.latitude === 'number' &&
    Number.isFinite(location.latitude) &&
    location.latitude >= -90 &&
    location.latitude <= 90 &&
    typeof location.longitude === 'number' &&
    Number.isFinite(location.longitude) &&
    location.longitude >= -180 &&
    location.longitude <= 180 &&
    (location.floor == null || Number.isInteger(location.floor))
  );
}

function validateZones(payload) {
  if (!Array.isArray(payload)) {
    throw new ApiError('/api/zones returned an invalid response; expected an array.', {
      code: 'INVALID_RESPONSE',
    });
  }

  const invalidIndex = payload.findIndex(
    (zone) =>
      !zone ||
      typeof zone !== 'object' ||
      Array.isArray(zone) ||
      typeof zone.zoneId !== 'string' ||
      (zone.name != null && typeof zone.name !== 'string') ||
      (zone.location != null && !isValidLocation(zone.location)),
  );

  if (invalidIndex !== -1) {
    throw new ApiError(`/api/zones returned an invalid zone at index ${invalidIndex}.`, {
      code: 'INVALID_RESPONSE',
    });
  }

  return payload;
}

export function createApiClient({
  baseUrl = import.meta.env?.VITE_API_BASE_URL ?? DEFAULT_API_BASE_URL,
  timeoutMs = Number(import.meta.env?.VITE_API_TIMEOUT_MS) || DEFAULT_TIMEOUT_MS,
  fetchImpl = globalThis.fetch,
} = {}) {
  if (typeof fetchImpl !== 'function') {
    throw new Error('A fetch implementation is required to create the API client.');
  }

  const normalizedBaseUrl = baseUrl.replace(/\/+$/, '');

  function requestUrl(path) {
    const normalizedPath = path.startsWith('/') ? path : `/${path}`;
    const pathWithoutDuplicateApi = normalizedBaseUrl.endsWith('/api') && normalizedPath.startsWith('/api/')
      ? normalizedPath.slice('/api'.length)
      : normalizedPath;
    return `${normalizedBaseUrl}${pathWithoutDuplicateApi}`;
  }

  async function requestJson(path, {
    signal,
    method = 'GET',
    body,
    authenticated = path !== '/api/health',
    idempotencyKey,
  } = {}) {
    const accessToken = authenticated ? getAccessToken() : null;
    const controller = new AbortController();
    const timeoutId = setTimeout(() => {
      controller.abort(new DOMException('The API request timed out.', 'TimeoutError'));
    }, timeoutMs);

    const abortFromCaller = () => controller.abort(signal.reason);
    if (signal?.aborted) {
      abortFromCaller();
    } else {
      signal?.addEventListener('abort', abortFromCaller, { once: true });
    }

    try {
      let response;
      try {
        const headers = { Accept: 'application/json' };
        if (body !== undefined) headers['Content-Type'] = 'application/json';
        if (accessToken) headers.Authorization = `Bearer ${accessToken}`;
        if (idempotencyKey) headers['Idempotency-Key'] = idempotencyKey;
        response = await fetchImpl(requestUrl(path), {
          method,
          headers,
          ...(body === undefined ? {} : { body: JSON.stringify(body) }),
          signal: controller.signal,
        });
      } catch (error) {
        if (controller.signal.aborted) {
          if (controller.signal.reason?.name === 'TimeoutError') {
            throw new ApiError(`${method} ${path} timed out after ${timeoutMs} ms.`, {
              code: 'TIMEOUT',
              cause: error,
            });
          }
          throw error;
        }

        throw new ApiError(`${method} ${path} failed because the API could not be reached.`, {
          code: 'NETWORK_ERROR',
          cause: error,
        });
      }

      if (!response.ok) {
        let backendError;
        try {
          backendError = await readBackendError(response);
        } catch (error) {
          if (controller.signal.aborted) {
            if (controller.signal.reason?.name === 'TimeoutError') {
              throw new ApiError(`${method} ${path} timed out after ${timeoutMs} ms.`, {
                code: 'TIMEOUT',
                cause: error,
              });
            }
            throw error;
          }
        }
        if (response.status === 401 && authenticated) {
          clearSession({ expired: true });
        }
        const safeMessage = response.status === 403
          ? 'Access denied. Your account may not be assigned to this zone.'
          : response.status === 401
            ? authenticated
              ? 'Your session is invalid or expired. Sign in again.'
              : 'Email or password was not accepted.'
            : `${method} ${path} failed with HTTP ${response.status}.`;
        throw new ApiError(
          safeMessage,
          {
            code: 'HTTP_ERROR',
            status: response.status,
            backendError,
          },
        );
      }

      if (response.status === 204) return null;

      let responseText;
      try {
        responseText = await response.text();
      } catch (error) {
        if (controller.signal.aborted) {
          if (controller.signal.reason?.name === 'TimeoutError') {
            throw new ApiError(`${method} ${path} timed out after ${timeoutMs} ms.`, {
              code: 'TIMEOUT',
              cause: error,
            });
          }
          throw error;
        }
        throw new ApiError(`${method} ${path} response body could not be read.`, {
          code: 'INVALID_RESPONSE',
          cause: error,
        });
      }

      try {
        return JSON.parse(responseText);
      } catch (error) {
        throw new ApiError(`${method} ${path} returned invalid JSON.`, {
          code: 'INVALID_JSON',
          cause: error,
        });
      }
    } finally {
      clearTimeout(timeoutId);
      signal?.removeEventListener('abort', abortFromCaller);
    }
  }

  const getJson = (path, options) => requestJson(path, options);

  return {
    async login(email, password, options = {}) {
      if (typeof email !== 'string' || typeof password !== 'string') {
        throw new TypeError('Email and password are required.');
      }
      const response = await requestJson('/api/auth/login', {
        ...options,
        method: 'POST',
        body: { email, password },
        authenticated: false,
      });
      if (
        !response ||
        typeof response.accessToken !== 'string' ||
        response.tokenType !== 'Bearer' ||
        !Number.isInteger(response.expiresIn) ||
        response.expiresIn < 60 ||
        response.expiresIn > 3600 ||
        !response.user ||
        typeof response.user.userId !== 'string' ||
        typeof response.user.name !== 'string' ||
        typeof response.user.email !== 'string' ||
        !['ADMIN', 'CLIENT'].includes(response.user.role) ||
        !['active', 'disabled'].includes(response.user.status) ||
        !Array.isArray(response.user.zoneIds) ||
        response.user.zoneIds.some((zoneId) => typeof zoneId !== 'string')
      ) {
        throw new ApiError('POST /api/auth/login returned an invalid response.', {
          code: 'INVALID_RESPONSE',
        });
      }
      return response;
    },

    async getHealth(options) {
      return getJson('/api/health', options);
    },

    async getDevices(options) {
      return validateDevices(await getJson('/api/devices', options));
    },

    async getDevice(deviceId, options) {
      if (typeof deviceId !== 'string' || deviceId.length === 0) {
        throw new TypeError('deviceId must be a non-empty string.');
      }
      const path = `/api/devices/${encodeURIComponent(deviceId)}`;
      const device = await getJson(path, options);
      if (!Array.isArray(device) && device && typeof device === 'object') {
        const validation = validateDevices([device]);
        return validation[0];
      }
      throw new ApiError(`${path} returned an invalid device response.`, {
        code: 'INVALID_RESPONSE',
      });
    },

    /** Zones authorized for the signed-in user, with optional WGS84 coordinates. */
    async getZones(options) {
      return validateZones(await getJson('/api/zones', options));
    },

    async getLatestMeasurements(zoneId, options) {
      if (typeof zoneId !== 'string' || zoneId.length === 0) {
        throw new TypeError('zoneId must be a non-empty string.');
      }
      const query = new URLSearchParams({ zoneId });
      const endpoint = `/api/measurements/latest?${query}`;
      return validateMeasurements(await getJson(endpoint, options), endpoint);
    },

    async getMeasurements({
      deviceId,
      property,
      from,
      to,
      limit,
      signal,
    } = {}) {
      if (limit !== undefined && limit !== null && limit !== '') {
        const parsedLimit = Number(limit);
        if (!Number.isInteger(parsedLimit) || parsedLimit < 1 || parsedLimit > 5000) {
          throw new RangeError('History limit must be an integer between 1 and 5000.');
        }
      }

      const query = new URLSearchParams();
      for (const [key, value] of Object.entries({ deviceId, property, from, to, limit })) {
        if (value !== undefined && value !== null && value !== '') {
          query.set(key, String(value));
        }
      }

      const queryString = query.toString();
      const endpoint = `/api/measurements${queryString ? `?${queryString}` : ''}`;
      return validateMeasurements(
        await getJson(endpoint, { signal }),
        endpoint,
      );
    },

    async listAssistantConversations(options = {}) {
      return validateConversationList(
        await getJson('/api/ai/conversations', options),
      );
    },

    async getAssistantConversation(conversationId, options = {}) {
      if (typeof conversationId !== 'string' || !CONVERSATION_ID_PATTERN.test(conversationId)) {
        throw new TypeError('conversationId must be a valid conversation identifier.');
      }
      const path = `/api/ai/conversations/${encodeURIComponent(conversationId)}`;
      return validateConversationDetail(await getJson(path, options), path);
    },

    async deleteAssistantConversation(conversationId, options = {}) {
      if (typeof conversationId !== 'string' || !CONVERSATION_ID_PATTERN.test(conversationId)) {
        throw new TypeError('conversationId must be a valid conversation identifier.');
      }
      await requestJson(`/api/ai/conversations/${encodeURIComponent(conversationId)}`, {
        ...options,
        method: 'DELETE',
      });
    },

    /** Conservation assistant (POST /api/ai/chat): read-only decision support through MCP tools. */
    async askAssistant(message, conversationId, options = {}) {
      if (typeof message !== 'string' || message.trim().length < 1 || message.trim().length > 1000) {
        throw new TypeError('The question must contain between 1 and 1000 characters.');
      }
      if (options.idempotencyKey !== undefined &&
          (typeof options.idempotencyKey !== 'string' || !IDEMPOTENCY_KEY_PATTERN.test(options.idempotencyKey))) {
        throw new TypeError('idempotencyKey must contain 1 to 128 safe characters.');
      }
      const body = { message: message.trim() };
      if (conversationId) body.conversationId = conversationId;
      return validateAssistantResponse(await requestJson('/api/ai/chat', {
        ...options,
        method: 'POST',
        body,
        idempotencyKey: options.idempotencyKey,
      }));
    },

    /** Thumbs up/down on one assistant answer (POST /api/ai/feedback); only the run id is sent, never the text. */
    async sendAssistantFeedback(runId, rating, reason, options = {}) {
      if (typeof runId !== 'string' || !RUN_ID_PATTERN.test(runId)) {
        throw new TypeError('runId must be a valid run identifier.');
      }
      if (!FEEDBACK_RATINGS.has(rating)) {
        throw new TypeError('rating must be "up" or "down".');
      }
      const body = { runId, rating };
      if (typeof reason === 'string' && reason.trim()) {
        if (reason.trim().length > 500) throw new TypeError('reason must contain at most 500 characters.');
        body.reason = reason.trim();
      }
      const receipt = await requestJson('/api/ai/feedback', { ...options, method: 'POST', body });
      if (!receipt || receipt.runId !== runId || !FEEDBACK_RATINGS.has(receipt.rating)) {
        throw new ApiError('POST /api/ai/feedback returned an invalid response.', { code: 'INVALID_RESPONSE' });
      }
      return receipt;
    },

    /** Alerts of the zones the user may see (GET /api/alerts), most recent first. */
    async getAlerts({ zoneId, state, signal } = {}) {
      const query = new URLSearchParams();
      if (zoneId) {
        if (typeof zoneId !== 'string' || !ALERT_ZONE_PATTERN.test(zoneId)) {
          throw new TypeError('zoneId must be a valid zone identifier.');
        }
        query.set('zoneId', zoneId);
      }
      if (state) {
        if (!ALERT_STATES.has(state)) throw new TypeError('state must be OPEN, ACKNOWLEDGED or RESOLVED.');
        query.set('state', state);
      }
      const queryString = query.toString();
      const endpoint = `/api/alerts${queryString ? `?${queryString}` : ''}`;
      return validateAlerts(await getJson(endpoint, { signal }), endpoint);
    },
  };
}

const RUN_ID_PATTERN = /^[A-Za-z0-9-]{1,64}$/;
const FEEDBACK_RATINGS = new Set(['up', 'down']);
const ALERT_ZONE_PATTERN = /^[A-Za-z0-9_-]{1,64}$/;
const ALERT_STATES = new Set(['OPEN', 'ACKNOWLEDGED', 'RESOLVED']);
const ALERT_SEVERITIES = new Set(['WARNING', 'CRITICAL']);

function validateAlerts(payload, endpoint) {
  const valid = Array.isArray(payload) && payload.every((alert) =>
    alert && typeof alert === 'object' && !Array.isArray(alert) &&
    typeof alert.alertId === 'string' &&
    typeof alert.zoneId === 'string' &&
    typeof alert.property === 'string' &&
    ALERT_SEVERITIES.has(alert.severity) &&
    ALERT_STATES.has(alert.state) &&
    (alert.message === undefined || alert.message === null || typeof alert.message === 'string') &&
    (alert.lastValue === undefined || alert.lastValue === null || Number.isFinite(alert.lastValue)));
  if (!valid) {
    throw new ApiError(`GET ${endpoint} returned an invalid alert list.`, { code: 'INVALID_RESPONSE' });
  }
  return payload;
}

const ASSISTANT_MODES = new Set(['ollama', 'openai', 'gemini', 'mock']);

function validateAssistantResponse(payload) {
  const isStringList = (value) => Array.isArray(value) && value.every((item) => typeof item === 'string');
  const sourceReferences = payload?.sourceReferences ?? [];
  const validSourceReferences = Array.isArray(sourceReferences) && sourceReferences.every(
    (source) =>
      source &&
      typeof source === 'object' &&
      !Array.isArray(source) &&
      typeof source.title === 'string' &&
      typeof source.reference === 'string' &&
      typeof source.text === 'string' &&
      typeof source.score === 'number' &&
      Number.isFinite(source.score),
  );
  if (
    !payload ||
    typeof payload !== 'object' ||
    typeof payload.answer !== 'string' ||
    !isStringList(payload.toolsUsed) ||
    !isStringList(payload.sources) ||
    !ASSISTANT_MODES.has(payload.mode) ||
    typeof payload.conversationId !== 'string' ||
    !CONVERSATION_ID_PATTERN.test(payload.conversationId) ||
    !validSourceReferences
  ) {
    throw new ApiError('POST /api/ai/chat returned an invalid response.', {
      code: 'INVALID_RESPONSE',
    });
  }
  // runId (LLMOps trace) is optional: an invalid value is dropped so feedback is simply not offered.
  const { runId, ...rest } = payload;
  return typeof runId === 'string' && RUN_ID_PATTERN.test(runId)
    ? { ...rest, sourceReferences, runId }
    : { ...rest, sourceReferences };
}

function validateConversationSummary(conversation, index) {
  if (
    !conversation ||
    typeof conversation !== 'object' ||
    Array.isArray(conversation) ||
    typeof conversation.conversationId !== 'string' ||
    !CONVERSATION_ID_PATTERN.test(conversation.conversationId) ||
    typeof conversation.createdAt !== 'string' ||
    !Number.isFinite(Date.parse(conversation.createdAt)) ||
    typeof conversation.lastActivity !== 'string' ||
    !Number.isFinite(Date.parse(conversation.lastActivity)) ||
    (conversation.title !== undefined && typeof conversation.title !== 'string')
  ) {
    throw new ApiError(
      `GET /api/ai/conversations returned an invalid conversation at index ${index}.`,
      { code: 'INVALID_RESPONSE' },
    );
  }
  return conversation;
}

function validateConversationList(payload) {
  if (!Array.isArray(payload)) {
    throw new ApiError('GET /api/ai/conversations returned an invalid response.', {
      code: 'INVALID_RESPONSE',
    });
  }
  return payload.map(validateConversationSummary);
}

function validateConversationDetail(payload, endpoint) {
  const isStringList = (value) => Array.isArray(value) && value.every((item) => typeof item === 'string');
  const isSourceReferenceList = (value) => Array.isArray(value) && value.every(
    (source) =>
      source &&
      typeof source === 'object' &&
      !Array.isArray(source) &&
      typeof source.title === 'string' &&
      typeof source.reference === 'string' &&
      typeof source.text === 'string' &&
      typeof source.score === 'number' &&
      Number.isFinite(source.score),
  );
  if (
    !payload ||
    typeof payload !== 'object' ||
    Array.isArray(payload) ||
    typeof payload.conversationId !== 'string' ||
    !CONVERSATION_ID_PATTERN.test(payload.conversationId) ||
    typeof payload.createdAt !== 'string' ||
    !Number.isFinite(Date.parse(payload.createdAt)) ||
    typeof payload.lastActivity !== 'string' ||
    !Number.isFinite(Date.parse(payload.lastActivity)) ||
    (payload.title !== undefined && typeof payload.title !== 'string') ||
    !Array.isArray(payload.messages) ||
    payload.messages.some(
      (message) =>
        !message ||
        typeof message !== 'object' ||
        Array.isArray(message) ||
        !VALID_ASSISTANT_ROLES.has(message.role) ||
        typeof message.content !== 'string' ||
        (message.sources !== undefined && !isStringList(message.sources)) ||
        (message.sourceReferences !== undefined && !isSourceReferenceList(message.sourceReferences)),
    )
  ) {
    throw new ApiError(`${endpoint} returned an invalid conversation response.`, {
      code: 'INVALID_RESPONSE',
    });
  }
  return payload;
}

const apiClient = createApiClient();

export const getHealth = (...args) => apiClient.getHealth(...args);
export const login = (...args) => apiClient.login(...args);
export const getDevices = (...args) => apiClient.getDevices(...args);
export const getDevice = (...args) => apiClient.getDevice(...args);
export const getZones = (...args) => apiClient.getZones(...args);
export const getLatestMeasurements = (...args) =>
  apiClient.getLatestMeasurements(...args);
export const getMeasurements = (...args) => apiClient.getMeasurements(...args);
export const askAssistant = (...args) => apiClient.askAssistant(...args);
export const listAssistantConversations = (...args) =>
  apiClient.listAssistantConversations(...args);
export const getAssistantConversation = (...args) =>
  apiClient.getAssistantConversation(...args);
export const deleteAssistantConversation = (...args) =>
  apiClient.deleteAssistantConversation(...args);
export const sendAssistantFeedback = (...args) => apiClient.sendAssistantFeedback(...args);
export const getAlerts = (...args) => apiClient.getAlerts(...args);
