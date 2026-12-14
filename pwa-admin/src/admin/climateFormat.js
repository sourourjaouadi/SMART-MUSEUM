// Small display helpers shared by the climate supervision pages (alerts, HITL actions, AI Ops).
export const STALE_AFTER_MS = 10 * 60_000;
export const PROPERTY_LABELS = { temperature: 'Temperature', humidity: 'Relative humidity' };
export const ACTIVE_PROPOSAL_STATES = ['APPROVED', 'QUEUED', 'EXECUTING'];

export function formatDateTime(value) {
  const date = new Date(value);
  return value && Number.isFinite(date.getTime()) ? date.toLocaleString() : '—';
}

/** "3 min ago", "2 h 5 min ago": data freshness for an ADMIN about to decide. */
export function formatAge(value, now) {
  const time = Date.parse(value);
  if (!Number.isFinite(time)) return 'unknown';
  const minutes = Math.max(0, Math.round((now - time) / 60_000));
  if (minutes < 1) return 'just now';
  if (minutes < 60) return `${minutes} min ago`;
  return `${Math.floor(minutes / 60)} h ${minutes % 60} min ago`;
}

/** Remaining time before a proposal expires; null once expired. */
export function remaining(expiresAt, now) {
  const left = Date.parse(expiresAt) - now;
  if (!Number.isFinite(left) || left <= 0) return null;
  const minutes = Math.floor(left / 60_000);
  const seconds = Math.floor((left % 60_000) / 1000);
  return minutes >= 60
    ? `${Math.floor(minutes / 60)} h ${minutes % 60} min`
    : `${minutes} min ${String(seconds).padStart(2, '0')} s`;
}

/** Change over the series, scaled to one hour ("+0.8 °C/h"); null with fewer than two readings. */
export function hourlyTrend(series) {
  const points = series
    .map((m) => ({ value: m.value, time: Date.parse(m.observedAt) }))
    .filter((p) => Number.isFinite(p.value) && Number.isFinite(p.time))
    .sort((a, b) => a.time - b.time);
  if (points.length < 2) return null;
  const first = points[0];
  const last = points[points.length - 1];
  const hours = (last.time - first.time) / 3_600_000;
  if (hours <= 0) return null;
  return Math.round(((last.value - first.value) / hours) * 10) / 10;
}

export function formatTrend(trend, unit) {
  if (trend == null) return 'not enough readings in the last hour';
  const sign = trend > 0 ? '+' : '';
  return `${sign}${trend} ${unit ?? ''}/h over the last hour`.replace('  ', ' ');
}

export function percent(value) {
  return Number.isFinite(value) ? `${Math.round(value * 1000) / 10} %` : '—';
}

/** Plain-language summary of what an approval will do; parameters come from CORE, never from the LLM. */
export function describeEffect(proposal) {
  const p = proposal.parameters ?? {};
  const parts = [];
  if (p.mode) parts.push(`switch ${proposal.deviceId ?? 'the actuator'} to ${p.mode} mode`);
  if (Number.isFinite(p.targetTemperature)) parts.push(`set the target temperature to ${p.targetTemperature} °C`);
  if (Number.isFinite(p.rampLimitPerHour)) parts.push(`change by at most ${p.rampLimitPerHour} °C per hour`);
  return parts.length
    ? `Approving will ${parts.join(', ')}. Commands are queued, sent through the gateway and acknowledged; the effect is then verified.`
    : 'Approving will send the commands listed below to the actuator.';
}

export function newIdempotencyKey(prefix) {
  const random = globalThis.crypto?.randomUUID
    ? globalThis.crypto.randomUUID()
    : `${Date.now()}-${Math.random().toString(16).slice(2)}`;
  return `${prefix}:${random}`.slice(0, 128).replace(/[^A-Za-z0-9._:-]/g, '-');
}
