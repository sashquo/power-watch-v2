import {Buffer} from 'node:buffer';
import {createHash, randomUUID} from 'node:crypto';
import {resolve} from 'node:path';
import {RelayInputError, relaySample, validRelaySource} from '../src/ecoflow-relay.js';
import {SAMPLE_BYTES} from './spool.js';

const utf8 = new TextDecoder('utf-8', {fatal:true});
const topicCharacters = /^[\x21-\x7e]{1,255}$/;
const tokenPattern = /^[a-zA-Z0-9_-]{32,128}$/;
const clientPattern = /^[a-zA-Z0-9_-]{1,23}$/;
const utcPattern = /^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(?:\.\d{1,3})?Z$/;

function readOrigin(value, protocol, error) {
  if (typeof value !== 'string' || value !== value.trim() ||
      !value.startsWith(protocol + '//') || /[?@#\\]/.test(value)) {
    throw new Error(error);
  }
  let url;
  try { url = new URL(value); } catch { throw new Error(error); }
  if (url.protocol !== protocol || !url.hostname || (url.pathname !== '' && url.pathname !== '/')) {
    throw new Error(error);
  }
  return url;
}

export function relayConfigFromEnv(env) {
  const worker = readOrigin(env.POWER_WATCH_ORIGIN, 'https:', 'invalid_worker_origin');
  const broker = readOrigin(env.ECOFLOW_RELAY_MQTT_URL, 'mqtts:', 'invalid_relay_mqtt_url');
  const topic = env.ECOFLOW_RELAY_MQTT_TOPIC;
  const sourceId = env.ECOFLOW_RELAY_SOURCE_ID;
  const token = env.ECOFLOW_RELAY_TOKEN;
  const account = env.ECOFLOW_RELAY_MQTT_USERNAME;
  const password = env.ECOFLOW_RELAY_MQTT_PASSWORD;
  const spoolScope = createHash('sha256')
    .update(JSON.stringify([worker.origin, sourceId, broker.href, topic])).digest('hex');
  const clientId = env.ECOFLOW_MQTT_CLIENT_ID ?? ('pw-' + spoolScope.slice(0, 20));

  if (typeof topic !== 'string' || !topicCharacters.test(topic) || /[+#]/.test(topic) || topic.startsWith('$')) {
    throw new Error('invalid_relay_topic');
  }
  if (!validRelaySource(sourceId) ||
      typeof token !== 'string' || !tokenPattern.test(token) || token === env.ECOFLOW_INGEST_TOKEN ||
      !clientPattern.test(clientId) || (account !== undefined && (!account || typeof account !== 'string')) ||
      (password !== undefined && (typeof password !== 'string' || !account))) {
    throw new Error('invalid_relay_credentials');
  }
  return {
    provider:'relay',
    worker:worker.origin,
    sourceId,
    spoolScope,
    topic,
    token,
    clientId,
    broker:{url:broker.href, account, password},
    spool:resolve(env.ECOFLOW_SPOOL_PATH || 'ecoflow-relay-spool.sqlite'),
  };
}

function readTimestamp(value) {
  if (typeof value !== 'string' || !utcPattern.test(value)) throw new RelayInputError('invalid_timestamp');
  const time = Date.parse(value);
  if (!Number.isFinite(time) || new Date(time).toISOString().slice(0, 19) !== value.slice(0, 19)) {
    throw new RelayInputError('invalid_timestamp');
  }
  return new Date(time).toISOString();
}

export function relaySampleFromPacket(config, packet, received, id = randomUUID()) {
  const bytes = Buffer.from(packet.payload);
  const packetInfo = packet.qos === 1 && Number.isInteger(packet.messageId)
    ? {id:packet.messageId, dup:packet.dup === true, digest:createHash('sha256').update(bytes).digest('hex')}
    : undefined;
  const sample = {
    id,
    channel:'relay',
    source_id:config.sourceId,
    spool_scope:config.spoolScope,
    received_at:new Date(received).toISOString(),
    retained:packet.retain === true,
  };
  // Quarantine receipt metadata only. A malformed producer packet could contain private fields.
  const invalid = issue => ({sample:{...sample, payload_bytes:bytes.length}, packetInfo, issue});
  if (bytes.length > SAMPLE_BYTES) return invalid('sample_too_large');
  let input;
  try { input = JSON.parse(utf8.decode(bytes)); } catch { return invalid('invalid_relay_json'); }
  try {
    const {observed_at, metrics, extra, online} = input ?? {};
    const checked = relaySample({id,observed_at,metrics,extra,online}, received, readTimestamp, SAMPLE_BYTES);
    return {
      sample:{
        ...sample,
        observed_at:checked.observedAt,
        metrics:checked.payload.metrics,
        ...(extra === undefined ? {} : {extra:checked.payload.extra}),
        ...(online === undefined ? {} : {online}),
      },
      packetInfo,
    };
  } catch (error) {
    if (error instanceof RelayInputError) return invalid(error.message);
    throw error;
  }
}
