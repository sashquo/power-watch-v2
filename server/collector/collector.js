import {Buffer} from 'node:buffer';
import {createHash,randomUUID} from 'node:crypto';
import {mkdirSync} from 'node:fs';
import {dirname,resolve} from 'node:path';
import {setTimeout as delay} from 'node:timers/promises';
import {fileURLToPath} from 'node:url';
import {boundedText} from '../src/body.js';
import {ecoFlowBrokerOptions,validEcoFlowSerial} from '../src/ecoflow-transport.js';
import {openSpool,SAMPLE_BYTES} from './spool.js';
import {relayConfigFromEnv,relaySampleFromPacket} from './relay-provider.js';

const DAY = 86_400_000;
const MAX_BACKFILL = 7 * DAY;
const MINUTE = 60_000;
const FLUSH_INTERVAL_MS = 5000;
const MAX_BACKOFF_MS = 60_000;
const strictUtf8 = new TextDecoder('utf-8', {fatal:true});
const relayPacketErrors = new Set(['invalid_relay_sample','invalid_timestamp','invalid_packet_size']);

export function configFromEnv(env) {
  if (env.ECOFLOW_ENABLED !== 'true') return null;
  const provider = env.ECOFLOW_COLLECTOR_PROVIDER ?? 'official';
  if (provider === 'relay') return relayConfigFromEnv(env);
  if (provider !== 'official') throw new Error('invalid_collector_provider');
  let worker;
  try { worker = new URL(env.POWER_WATCH_ORIGIN); } catch { throw new Error('invalid_worker_origin'); }
  if (worker.protocol !== 'https:' || worker.pathname !== '/' || worker.username || worker.password ||
      worker.search || worker.hash) throw new Error('invalid_worker_origin');
  const serial = env.ECOFLOW_SERIAL;
  const token = env.ECOFLOW_INGEST_TOKEN;
  const clientId = env.ECOFLOW_MQTT_CLIENT_ID
    ?? ('pw-' + createHash('sha256').update(worker.origin + '/' + serial).digest('hex').slice(0, 20));
  if (!validEcoFlowSerial(serial) || typeof token !== 'string' || !/^[A-Za-z0-9_-]{32,128}$/.test(token)
      || !/^[A-Za-z0-9_-]{1,23}$/.test(clientId)) throw new Error('invalid_collector_credentials');
  const spoolScope = createHash('sha256').update(JSON.stringify(['official',1,worker.origin,serial])).digest('hex');
  return {worker:worker.origin, serial, token, clientId, spoolScope,
    spool:resolve(env.ECOFLOW_SPOOL_PATH || `ecoflow-official-${spoolScope}.sqlite`)};
}

class BridgeError extends Error {
  constructor(kind, {status, retryAfterMs, remoteCode} = {}) {
    super(kind);
    this.name = 'BridgeError';
    this.status = status;
    this.retryAfterMs = retryAfterMs;
    this.remoteCode = remoteCode;
  }
}

function waitHint(value, now) {
  if (!value) return 0;
  const ms = /^\d+$/.test(value) ? Number(value) * 1000 : Date.parse(value) - now;
  return Number.isFinite(ms) ? Math.min(DAY, Math.max(0, ms)) : 0;
}

export function makeWorkerClient(config, fetchImpl = fetch, now = Date.now) {
  async function request(path, signal, body) {
    const headers = {authorization:'Bearer ' + config.token, accept:'application/json'};
    if (body !== undefined) headers['content-type'] = 'application/json';
    let response;
    try {
      response = await fetchImpl(new URL(path, config.worker), {
        method:body === undefined ? 'GET' : 'POST', headers, body, redirect:'error', cache:'no-store',
        signal:AbortSignal.any([signal,AbortSignal.timeout(12_000)]),
      });
    } catch {
      throw new BridgeError('worker_network_error');
    }
    let parsed;
    try { parsed = JSON.parse(await boundedText(response, 16 * 1024)); } catch { /* Optional error details. */ }
    if (!response.ok) {
      const remoteCode = typeof parsed?.error === 'string' && /^[a-z_]{1,50}$/.test(parsed.error)
        ? parsed.error : undefined;
      throw new BridgeError('worker_http_error', {
        status:response.status, retryAfterMs:waitHint(response.headers.get('retry-after'), now()), remoteCode,
      });
    }
    return parsed;
  }
  return {
    packetErrors:config.provider === 'relay' ? relayPacketErrors : null,
    async credentials(signal) {
      if (config.provider === 'relay') return config.broker;
      return ecoFlowBrokerOptions(await request('/internal/ecoflow/mqtt-credentials', signal));
    },
    async send(rows, signal) {
      const relay = config.provider === 'relay';
      const body = relay ? JSON.stringify({
        source_id:config.sourceId,
        samples:rows.map(row => {
          const {id, observed_at, metrics, extra, online, channel, spool_scope} = JSON.parse(row.sample_json);
          if (channel !== 'relay' || spool_scope !== config.spoolScope) {
            throw new BridgeError('relay_spool_scope_mismatch');
          }
          return {id, observed_at, metrics, extra, online};
        }),
      }) : JSON.stringify({samples:rows.map(row => {
        const {spool_scope, ...sample} = JSON.parse(row.sample_json);
        if (!config.spoolScope || spool_scope !== config.spoolScope ||
            sample.serial !== config.serial || sample.source !== 'mqtt') {
          throw new BridgeError('official_spool_scope_mismatch');
        }
        return sample;
      })});
      const response = await request(relay ? '/internal/ecoflow/relay' : '/internal/ecoflow/ingest', signal, body);
      if (response?.accepted !== rows.length) throw new BridgeError('worker_invalid_ack');
    },
  };
}

export function sampleFromPacket(serial, channel, packet, received, id = randomUUID()) {
  const bytes = Buffer.from(packet.payload);
  let payload;
  try { payload = JSON.parse(strictUtf8.decode(bytes)); } catch { /* Optional JSON. */ }
  if (payload === null || typeof payload !== 'object' || Array.isArray(payload)) {
    payload = {encoding:'base64', data:bytes.toString('base64')};
  }
  const sample = {
    serial, source:'mqtt', channel, id, received_at:new Date(received).toISOString(),
    retained:packet.retain === true, payload,
  };
  let issue;
  if (channel === 'status' && Object.hasOwn(payload, 'timestamp')) {
    const observed = payload.timestamp;
    if (Number.isSafeInteger(observed) && observed >= 1_000_000_000_000 && observed <= 253_402_300_799_999) {
      sample.observed_at = new Date(observed).toISOString();
      if (observed < received - MAX_BACKFILL || observed > received + MINUTE) issue = 'timestamp_out_of_range';
    } else {
      issue = 'invalid_status_timestamp';
    }
  }
  const packetInfo = packet.qos === 1 && Number.isInteger(packet.messageId)
    ? {id:packet.messageId, dup:packet.dup === true, digest:createHash('sha256').update(bytes).digest('hex')}
    : undefined;
  return {sample, packetInfo, issue};
}

function publishDiagnostics(log, event, error) {
  const code = error instanceof BridgeError ? error.message : undefined;
  log(event, {...(code ? {code} : {}), ...(Number.isInteger(error?.status) ? {status:error.status} : {})});
}

export function mqttSession({config, broker, spool, signal, log, connect, now = Date.now}) {
  if (signal.aborted) return Promise.resolve(0);
  const base = '/open/' + broker.account + '/' + config.serial;
  const relay = config.provider === 'relay';
  const topics = new Map(relay ? [[config.topic, 'relay']] : [[base + '/quota','quota'],[base + '/status','status']]);
  return new Promise(resolveSession => {
    let started = null;
    let subscriptionTimer;
    const client = connect(broker.url, {
      username:broker.account, password:broker.password, clientId:config.clientId, clean:false,
      protocolVersion:4, rejectUnauthorized:true, keepalive:30, connectTimeout:12_000, reconnectPeriod:0,
      log:() => {},
    });
    const stop = () => client.end(true);
    const finish = () => {
      clearTimeout(subscriptionTimer);
      signal.removeEventListener('abort', stop);
      resolveSession(started == null ? 0 : Math.max(0, now() - started));
    };
    client.once('close', finish);
    client.on('error', () => log('mqtt_connection_error'));
    if (signal.aborted) stop();
    else signal.addEventListener('abort', stop, {once:true});
    client.once('connect', connack => {
      if (signal.aborted) return;
      if (connack?.sessionPresent === false) {
        try { spool.resetReceipts(); } catch {
          log('spool_write_failed');
          stop();
          return;
        }
      }
      subscriptionTimer = setTimeout(() => {
        log('mqtt_subscription_timeout');
        stop();
      }, 12_000);
      client.subscribe([...topics.keys()], {qos:1}, (error, granted) => {
        clearTimeout(subscriptionTimer);
        if (signal.aborted) return;
        if (error || !Array.isArray(granted) || granted.length !== topics.size
            || granted.some(grant => !topics.has(grant.topic) || ![0,1].includes(grant.qos))) {
          log('mqtt_subscription_failed');
          stop();
          return;
        }
        started = now();
        log('mqtt_subscribed');
      });
    });
    client.handleMessage = (packet, done) => {
      const channel = topics.get(packet.topic);
      if (channel === undefined || (relay && packet.retain === true)) {
        done();
        return;
      }
      try {
        // Do not ACK QoS 1 until the frame and its receipt are committed to the spool.
        const {sample, packetInfo, issue} = relay
          ? relaySampleFromPacket(config, packet, now())
          : sampleFromPacket(config.serial, channel, packet, now());
        if (!relay) sample.spool_scope = config.spoolScope;
        const result = spool.append(sample, packetInfo, issue);
        if (result !== 'queued' && result !== 'duplicate') {
          log('spool_packet_quarantined', {code:result,limit:SAMPLE_BYTES});
        }
        done();
      } catch {
        log('spool_write_failed');
        done(new Error('spool_write_failed'));
        queueMicrotask(stop);
      }
    };
  });
}

function increasedBackoff(value) {
  return Math.min(MAX_BACKOFF_MS, value * 2);
}

async function mqttLoop(options) {
  const {worker, signal, log, pause} = options;
  let backoff = 1000;
  while (!signal.aborted) {
    let retryAfter = 0;
    try {
      const broker = await worker.credentials(signal);
      const uptime = await mqttSession({...options, broker});
      if (uptime >= MAX_BACKOFF_MS) backoff = 1000;
    } catch (error) {
      if (!signal.aborted) publishDiagnostics(log, 'mqtt_reconnect_scheduled', error);
      retryAfter = error?.retryAfterMs ?? 0;
    }
    if (!signal.aborted) {
      await pause(Math.max(backoff, retryAfter), signal);
      backoff = increasedBackoff(backoff);
    }
  }
}

export async function deliverBatch({worker, spool, signal, log, pause}, rows) {
  try {
    await worker.send(rows, signal);
  } catch (error) {
    const invalidPacket = worker.packetErrors?.has(error.remoteCode) === true;
    if (signal.aborted || (error.status !== 413 && error.remoteCode !== 'timestamp_out_of_range' && !invalidPacket)) {
      throw error;
    }
    if (rows.length > 1) {
      const split = Math.floor(rows.length / 2);
      await pause(FLUSH_INTERVAL_MS, signal);
      await deliverBatch({worker,spool,signal,log,pause}, rows.slice(0, split));
      await pause(FLUSH_INTERVAL_MS, signal);
      await deliverBatch({worker,spool,signal,log,pause}, rows.slice(split));
      return;
    }
    spool.quarantine(rows[0], error.status === 413 ? 'worker_packet_too_large' : error.remoteCode);
    log('spool_packet_quarantined');
    return;
  }
  spool.accept(rows);
}

async function deliveryLoop(options) {
  const {spool, signal, log, pause} = options;
  let backoff = FLUSH_INTERVAL_MS;
  while (!signal.aborted) {
    let wait = FLUSH_INTERVAL_MS;
    try {
      const rows = spool.nextBatch();
      if (rows.length) await deliverBatch(options, rows);
      backoff = FLUSH_INTERVAL_MS;
    } catch (error) {
      if (!signal.aborted) publishDiagnostics(log, 'worker_delivery_retry', error);
      wait = Math.max(backoff, error?.retryAfterMs ?? 0);
      backoff = increasedBackoff(backoff);
    }
    if (!signal.aborted) await pause(wait, signal);
  }
}

const pause = (ms, signal) => delay(ms, undefined, {signal});

export async function runCollector(config, {signal, log, now = Date.now, connect, fetchImpl, wait = pause}) {
  const connectMqtt = connect ?? (await import('mqtt')).connect;
  mkdirSync(dirname(config.spool), {recursive:true, mode:0o700});
  const spool = openSpool(config.spool);
  const run = new AbortController();
  const runSignal = AbortSignal.any([signal, run.signal]);
  const worker = makeWorkerClient(config, fetchImpl, now);
  const options = {config, spool, worker, signal:runSignal, log, now, connect:connectMqtt, pause:wait};
  const tasks = [mqttLoop(options), deliveryLoop(options)].map(async task => {
    try { await task; } catch (error) {
      if (!runSignal.aborted) run.abort(error);
    }
  });
  try {
    await Promise.all(tasks);
    if (run.signal.aborted && !signal.aborted) throw run.signal.reason;
  } finally {
    spool.close();
  }
}

async function main() {
  const log = (event, metadata = {}) => console.log(JSON.stringify({at:new Date().toISOString(), event, ...metadata}));
  const config = configFromEnv(process.env);
  if (!config) {
    log('collector_disabled');
    return;
  }
  const abort = new AbortController();
  process.once('SIGINT', () => abort.abort());
  process.once('SIGTERM', () => abort.abort());
  await runCollector(config, {signal:abort.signal, log});
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  // The SQLite spool contains private telemetry. Create its files with owner-only access on POSIX.
  process.umask(0o077);
  // The MQTT parser's optional tracing can print raw packets.
  delete process.env.DEBUG;
  main().catch(() => {
    console.error(JSON.stringify({event:'collector_start_or_runtime_failed'}));
    process.exitCode = 1;
  });
}
