import {decodeEcoFlowMetric, flattenEcoFlowPayload} from './ecoflow-metrics.js';

export const RELAY_DEVICE = 'delta-3-max-plus';
export const RELAY_MODEL = 'EcoFlow DELTA 3 Max Plus';
export const RELAY_PATH = '/internal/ecoflow/relay';
export const validRelaySource = value => typeof value === 'string' && /^[a-z][a-z0-9-]{2,47}$/.test(value);

const MAX_BACKFILL_MS = 7 * 86_400_000;
const object = value => value !== null && typeof value === 'object' && !Array.isArray(value);
const privateKey = /(?:serial|token|secret|password|passwd|passphrase|ssid|email|address|latitude|longitude|macaddress|authorization|certificate|privatekey|username|accesskey|apikey)|(^|[./:_-])(sn|devicesn|devicename|bssid|mac|ip|account|credential|location|gps|url|host)(?=$|[./:_-])/i;
const safeKey = key => /^[a-zA-Z0-9_.:-]{1,80}$/.test(key) && !privateKey.test(key) &&
  !['__proto__', 'prototype', 'constructor'].includes(key);

export class RelayInputError extends Error {}

// Extra values represent device data. Keep nested reports within D1 row limits
// and remove keys typically used for credentials or local device identifiers.
function extraValue(value, depth = 0) {
  if (depth > 8) throw new RelayInputError('invalid_relay_sample');
  if (object(value)) {
    return Object.fromEntries(Object.entries(value).filter(([key]) => safeKey(key))
      .map(([key, child]) => [key, extraValue(child, depth + 1)]));
  }
  if (Array.isArray(value)) return value.map(child => extraValue(child, depth + 1));
  if (value === null || typeof value === 'boolean' || Number.isFinite(value)) return value;
  if (typeof value === 'string' && value.length <= 256) return value;
  throw new RelayInputError('invalid_relay_sample');
}

export function relaySample(sample, now, utc, maxBytes) {
  if (!object(sample) || !object(sample.metrics) || (sample.extra !== undefined && !object(sample.extra)) ||
      (sample.online !== undefined && typeof sample.online !== 'boolean') ||
      (sample.id !== undefined && (typeof sample.id !== 'string' || !/^[a-zA-Z0-9_-]{16,80}$/.test(sample.id))) ||
      Object.keys(sample).some(key => !['id', 'observed_at', 'metrics', 'online', 'extra'].includes(key))) {
    throw new RelayInputError('invalid_relay_sample');
  }
  if (new TextEncoder().encode(JSON.stringify(sample)).length > maxBytes) throw new RelayInputError('invalid_packet_size');
  const observedAt = utc(sample.observed_at);
  const epoch = Date.parse(observedAt);
  if (epoch > now || epoch < now - MAX_BACKFILL_MS) throw new RelayInputError('invalid_timestamp');

  const metrics = Object.fromEntries(Object.entries(sample.metrics).filter(([key]) => safeKey(key)).map(([key, value]) => {
    const normalized = value === null ? null : decodeEcoFlowMetric(key, value);
    if (normalized === null && value !== null) throw new RelayInputError('invalid_relay_sample');
    return [key, normalized === undefined ? extraValue(value) : normalized];
  }));
  const extra = extraValue(sample.extra ?? {});
  if (!Object.keys(metrics).length && !Object.keys(extra).length && sample.online === undefined) {
    throw new RelayInputError('invalid_relay_sample');
  }
  if (sample.online === false && Object.keys(metrics).length) throw new RelayInputError('invalid_relay_sample');
  const payload = {metrics, extra, ...(sample.online === undefined ? {} : {online: sample.online})};
  const measurements = {
    ...(Object.keys(metrics).length ? {metrics} : {}),
    ...(Object.keys(extra).length ? {extra} : {})
  };
  return {deviceId: RELAY_DEVICE, model: RELAY_MODEL, source: 'relay', observedAt,
    receivedAt: new Date(now).toISOString(), timestampBasis: 'relay', payload,
    fields: sample.online === false ? {} : flattenEcoFlowPayload(measurements),
    online: sample.online ?? (Object.entries(metrics).some(([key,value]) =>
      value != null && decodeEcoFlowMetric(key, value) != null) ? true : null),
    eventId: sample.id ?? null};
}
