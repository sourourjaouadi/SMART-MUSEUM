// Client-side copy of CORE's Thresholds.validate (core/climate/Thresholds.java). The server stays the
// authority (400 INVALID_THRESHOLD); this check only avoids sending values that are certain to be refused.
export const THRESHOLD_PROPERTIES = ['temperature', 'humidity'];
export const PHYSICAL_LIMITS = Object.freeze({ temperature: [-40, 85], humidity: [0, 100] });
export const THRESHOLD_UNITS = Object.freeze({ temperature: '°C', humidity: '%' });
const NUMBER_FIELDS = ['min', 'max', 'target', 'hysteresis', 'maxRatePerHour'];

function finite(value, name, property) {
  const number = typeof value === 'string' && value.trim() !== '' ? Number(value) : value;
  if (typeof number !== 'number' || !Number.isFinite(number)) {
    throw new Error(`${property}: ${name} must be a finite number.`);
  }
  return number;
}

/** Returns the normalized threshold or throws an Error whose message names the broken rule. */
export function validateThreshold(threshold) {
  if (!threshold || typeof threshold !== 'object') throw new Error('Threshold is missing.');
  const { property } = threshold;
  if (!THRESHOLD_PROPERTIES.includes(property)) throw new Error('property must be temperature or humidity.');
  const [min, max, target, hysteresis, maxRatePerHour] = NUMBER_FIELDS.map((field) => finite(threshold[field], field, property));
  if (!(min < target && target < max)) throw new Error(`${property}: min < target < max is required.`);
  const [low, high] = PHYSICAL_LIMITS[property];
  if (min < low || max > high) throw new Error(`${property}: min and max must stay within [${low}, ${high}].`);
  if (hysteresis < 0) throw new Error(`${property}: hysteresis must be >= 0.`);
  if (2 * hysteresis >= max - min) throw new Error(`${property}: hysteresis is too large for the [min, max] range.`);
  if (maxRatePerHour <= 0) throw new Error(`${property}: maxRatePerHour must be > 0.`);
  const breaches = typeof threshold.consecutiveBreaches === 'string'
    ? Number(threshold.consecutiveBreaches)
    : threshold.consecutiveBreaches;
  if (!Number.isInteger(breaches) || breaches < 1 || breaches > 10) {
    throw new Error(`${property}: consecutiveBreaches must be an integer between 1 and 10.`);
  }
  return { property, min, max, target, hysteresis, maxRatePerHour, consecutiveBreaches: breaches };
}

export function validateThresholds(thresholds) {
  if (!Array.isArray(thresholds) || thresholds.length === 0) throw new Error('At least one threshold is required.');
  const properties = thresholds.map((threshold) => threshold?.property);
  if (new Set(properties).size !== properties.length) throw new Error('Each property can appear only once.');
  return thresholds.map(validateThreshold);
}

/** DEV defaults of CORE (Thresholds.devDefaults), used by the demo mode. */
export function defaultThresholds(zoneId) {
  return [
    { zoneId, property: 'temperature', min: 18, max: 24, target: 21, hysteresis: 0.5, maxRatePerHour: 1.5, consecutiveBreaches: 3 },
    { zoneId, property: 'humidity', min: 40, max: 60, target: 50, hysteresis: 2, maxRatePerHour: 5, consecutiveBreaches: 3 },
  ];
}
