import { execFile } from 'node:child_process';
import { createHash, randomUUID } from 'node:crypto';
import { basename, isAbsolute, resolve } from 'node:path';
import { pathToFileURL } from 'node:url';
import { setTimeout as sleep } from 'node:timers/promises';
import { promisify } from 'node:util';
import { openSpool } from './spool.js';
import { boundedText } from '../src/body.js';

const runFile = promisify(execFile);
const MIN_POLL_SECONDS = 15;
const MAX_POLL_SECONDS = 120;
const MAX_RETRY_DELAY_MS = 60 * 60_000;
const MAX_PENDING_AGE_MS = (7 * 24 * 60 - 1) * 60_000;
const DELIVERY_INTERVAL_MS = 5_000;
const upscName = process.platform === 'win32' ? 'upsc.exe' : 'upsc';
const nutName = /^[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,63}$/;
const sourceIdPattern = /^[a-z][a-z0-9-]{2,47}$/;
const tokenPattern = /^[a-zA-Z0-9_-]{32,128}$/;
const line = /^([a-zA-Z][a-zA-Z0-9_.-]{0,95}):[ \t]*(.*)$/;
const decimal = /^[+-]?\d+(?:\.\d+)?$/;
const gridFlags = new Set(['OL','OB','LB','RB','CHRG','DISCHRG','OVER']);
const auxiliaryFlags = new Set([...gridFlags, 'BYPASS','CAL','OFF','FSD','BOOST','TRIM','ALARM','TEST']);
const batteryDirections = new Map([['resting',0],['floating',0],['discharging',1],['charging',2]]);
const activeSpoolBatches = new WeakSet();
const readings = [
  ['battery.charge','battery_soc_pct',0,100],
  ['input.voltage','ac_input_voltage_v',0],
  ['input.frequency','ac_input_frequency_hz',0],
  ['input.current','ac_input_current_a',0],
  ['output.voltage','ac_output_voltage_v',0],
  ['output.frequency','ac_output_frequency_hz',0],
  ['output.current','ac_output_current_a',0],
  ['battery.voltage','battery_voltage_v',0],
  ['battery.current','battery_current_a'],
  ['battery.temperature','battery_temperature_c'],
  ['input.realpower','ac_input_w',0],
  ['output.realpower','ac_output_w',0],
];

export function nutConfigFromEnv(env) {
  let worker;
  const origin = env.ECOFLOW_WORKER_URL ?? env.POWER_WATCH_ORIGIN;
  try { worker = new URL(origin); } catch { throw new Error('invalid_worker_origin'); }
  if (!String(origin).startsWith('https://') || worker.protocol !== 'https:' || worker.pathname !== '/' ||
      worker.username || worker.password || worker.search || worker.hash) {
    throw new Error('invalid_worker_origin');
  }
  const sourceId = env.ECOFLOW_RELAY_SOURCE_ID;
  const token = env.ECOFLOW_RELAY_TOKEN;
  if (!sourceIdPattern.test(sourceId ?? '') || !tokenPattern.test(token ?? '') || token === env.ECOFLOW_INGEST_TOKEN) {
    throw new Error('invalid_relay_credentials');
  }
  const {ups,upsc} = nutLocalConfig(env);
  const interval = env.ECOFLOW_NUT_POLL_SECONDS ?? '60';
  const seconds = Number(interval);
  if (!/^\d+$/.test(interval) || seconds < MIN_POLL_SECONDS || seconds > MAX_POLL_SECONDS) {
    throw new Error('invalid_nut_poll_interval');
  }
  const spoolScope = createHash('sha256').update(JSON.stringify([worker.origin, sourceId, ups])).digest('hex');
  return {
    endpoint: new URL('/internal/ecoflow/relay', worker).href,
    sourceId, token, ups, upsc, intervalMs: seconds * 1000,
    spoolScope, spool:resolve(env.ECOFLOW_NUT_SPOOL_DIR || '.', `ecoflow-nut-${spoolScope}.sqlite`),
    acIsGrid: env.ECOFLOW_NUT_AC_IS_GRID === 'true'
  };
}

function nutLocalConfig(env) {
  const ups = env.ECOFLOW_NUT_UPS;
  if (!nutName.test(ups ?? '')) throw new Error('invalid_nut_ups_name');
  const upsc = env.ECOFLOW_NUT_UPSC ?? upscName;
  if (!validUpsc(upsc)) throw new Error('invalid_nut_upsc_path');
  return {ups,upsc};
}

function validUpsc(command) {
  return command === upscName || (typeof command === 'string' && !command.includes('\0') &&
    isAbsolute(command) && basename(command).toLowerCase() === upscName);
}

function number(value, min = -Infinity, max = Infinity) {
  if (!decimal.test(value ?? '')) return null;
  const candidate = Number(value);
  return Number.isFinite(candidate) && candidate >= min && candidate <= max ? candidate : null;
}

function batteryDirection(flags, charger) {
  const reported = batteryDirections.get(charger);
  const charging = flags.has('CHRG');
  const discharging = flags.has('DISCHRG');
  if (charging && discharging) return null;
  const legacy = charging ? 2 : discharging ? 1 : null;
  return reported != null && legacy != null && reported !== legacy ? null : reported ?? legacy;
}

function mainsEvidence(flags, acIsGrid) {
  if (!acIsGrid || [...flags].some(flag => !gridFlags.has(flag))) return null;
  const on = flags.has('OL');
  const off = flags.has('OB');
  return on === off ? null : on;
}

export function nutSample(stdout, observedAt, acIsGrid = false) {
  const values = new Map();
  for (const row of stdout.split(/\r?\n/)) {
    if (!row.trim()) continue;
    const match = row.match(line);
    if (!match || !match[1].includes('.') || values.has(match[1])) throw new Error('invalid_nut_snapshot');
    values.set(match[1], match[2].trim());
  }
  const flags = new Set(values.get('ups.status')?.split(/\s+/).filter(Boolean));
  const charger = values.get('battery.charger.status');
  const metrics = {};
  for (const [name,key,min,max] of readings) {
    const value = number(values.get(name), min, max);
    if (value != null) metrics[key] = value;
  }
  const runtime = number(values.get('battery.runtime'),0,7 * 24 * 60 * 60);
  const battery = batteryDirection(flags, charger);
  const reportedFlags = [...flags].filter(flag => auxiliaryFlags.has(flag));
  const rawPower = number(values.get('ups.realpower'),0);
  const temperature = number(values.get('ups.temperature'));
  const load = number(values.get('ups.load'),0);
  if (!Object.keys(metrics).length && !reportedFlags.length && runtime == null && battery == null &&
      rawPower == null && temperature == null && load == null) {
    throw new Error('empty_nut_snapshot');
  }
  if (runtime != null) {
    metrics.discharge_remaining_s = runtime;
    metrics.discharge_remaining_min = Math.floor(runtime / 60);
  }
  if (load != null && load <= 100) metrics.load_pct = load;
  metrics.battery_direction = battery;
  metrics.grid_present = mainsEvidence(flags, acIsGrid);
  const extra = {
    ...(reportedFlags.length ? {status:reportedFlags.join(' ')} : {}),
    ...(batteryDirections.has(charger) ? {charger_status:charger} : {}),
    ...(runtime == null ? {} : {runtime_seconds:runtime}),
    ...(rawPower == null ? {} : {ups_realpower_w:rawPower}),
    ...(temperature == null ? {} : {ups_temperature_c:temperature}),
    ...(load > 100 ? {overload_pct:load} : {}),
  };
  return {
    observed_at: new Date(observedAt).toISOString(),
    metrics,
    ...(Object.keys(extra).length ? {extra:{nut:extra}} : {}),
    online:true
  };
}

export async function readNut(ups, signal, {exec = runFile, command = upscName} = {}) {
  if (!nutName.test(ups ?? '')) throw new Error('invalid_nut_ups_name');
  if (!validUpsc(command)) throw new Error('invalid_nut_upsc_path');
  try {
    const {stdout} = await exec(command, [`${ups}@127.0.0.1`], {
      encoding:'utf8', timeout:8_000, maxBuffer:64 * 1024, signal, windowsHide:true,
      env:{PATH:process.env.PATH, SystemRoot:process.env.SystemRoot, LC_ALL:'C'}
    });
    return stdout;
  } catch (error) {
    if (signal?.aborted) throw signal.reason;
    throw new Error(error?.code === 'ENOENT' ? 'upsc_unavailable' : 'nut_read_failed');
  }
}

function retryDelay(value, now) {
  if (value == null) return 0;
  const delay = /^\d+$/.test(value) ? Number(value) * 1000 : Date.parse(value) - now;
  return Number.isFinite(delay) ? Math.min(Math.max(0,delay),MAX_RETRY_DELAY_MS) : 0;
}

async function sendNutRequest(config, samples, signal, request = fetch) {
  let response;
  try {
    const timeout = AbortSignal.timeout(10_000);
    response = await request(config.endpoint, {
      method:'POST', redirect:'error', cache:'no-store',
      signal:signal ? AbortSignal.any([signal,timeout]) : timeout,
      headers:{Authorization:`Bearer ${config.token}`,'Content-Type':'application/json'},
      body:JSON.stringify({source_id:config.sourceId,samples})
    });
  } catch {
    if (signal?.aborted) throw signal.reason;
    throw new Error('relay_request_failed');
  }
  const wait = retryDelay(response.headers.get('Retry-After'),Date.now());
  if (!response.ok) {
    let reason;
    if (response.status === 400) {
      try { reason = JSON.parse(await boundedText(response, 16384))?.error; } catch { /* retry */ }
    } else response.body?.cancel().catch(() => {});
    const issue = ['invalid_relay_sample','invalid_timestamp','invalid_packet_size'].includes(reason) ? reason
      : response.status === 413 ? 'invalid_packet_size' : null;
    throw Object.assign(new Error(`relay_http_${response.status}`),{wait,issue});
  }
  let acknowledgement;
  try { acknowledgement = JSON.parse(await boundedText(response, 16384)); }
  catch { throw new Error('relay_invalid_ack'); }
  if (acknowledgement?.accepted !== samples.length) throw new Error('relay_invalid_ack');
}

export const relayNutSample = (config, sample, signal, request = fetch) =>
  sendNutRequest(config,[sample],signal,request);

async function sampleFromNut(config, signal, read, now) {
  const output = await read(config.ups,signal,{command:config.upsc});
  return {id:randomUUID(),...nutSample(output,now(),config.acIsGrid)};
}

export async function pollNut(config, signal, {read = readNut, send = relayNutSample, now = Date.now} = {}) {
  await send(config,await sampleFromNut(config,signal,read,now),signal);
}

function readyNutBatch(config, spool, now) {
  while (true) {
    const batch = spool.nextBatch().map(row => {
      const {spool_scope, ...sample} = JSON.parse(row.sample_json);
      if (spool_scope !== config.spoolScope) throw new Error('nut_spool_scope_mismatch');
      return {row,sample};
    });
    const current = batch.filter(({sample,row}) => {
      const stamp = Date.parse(sample.observed_at);
      if (!Number.isFinite(stamp) || stamp > now) {
        spool.quarantine(row, 'nut_clock_invalid');
        return false;
      }
      return stamp >= now - MAX_PENDING_AGE_MS;
    });
    if (current.length === batch.length) return current;
    spool.accept(batch.filter(({sample}) => Date.parse(sample.observed_at) < now - MAX_PENDING_AGE_MS).map(({row}) => row));
    if (current.length) return current;
  }
}

export async function captureNut(config, spool, signal, {read = readNut, now = Date.now} = {}) {
  // Only the active sender may delete rows while its acknowledgement is pending.
  if (!activeSpoolBatches.has(spool)) readyNutBatch(config,spool,now());
  const sample = await sampleFromNut(config,signal,read,now);
  spool.append({...sample,spool_scope:config.spoolScope});
}

export async function sendQueuedNut(config, spool, signal, {send = sendNutRequest, now = Date.now} = {}) {
  if (activeSpoolBatches.has(spool)) return 0;
  const batch = readyNutBatch(config,spool,now());
  if (!batch.length) return 0;
  activeSpoolBatches.add(spool);
  async function deliver(part) {
    try {
      await send(config,part.map(({sample}) => sample),signal);
    } catch (error) {
      if (!error.issue || signal?.aborted) throw error;
      if (part.length === 1) {
        spool.quarantine(part[0].row,error.issue);
        return 0;
      }
      const split = Math.floor(part.length/2);
      return await deliver(part.slice(0,split)) + await deliver(part.slice(split));
    }
    spool.accept(part.map(({row}) => row));
    return part.length;
  }
  try {
    return await deliver(batch);
  } finally {
    activeSpoolBatches.delete(spool);
  }
}

async function repeatNut(task, interval, signal, {retry, log, pause}) {
  let issue = null;
  let failures = 0;
  while (!signal.aborted) {
    let delay = interval;
    try {
      await task();
      if (issue !== null) log('ecoflow_nut_recovered');
      issue = null;
      failures = 0;
    } catch (error) {
      if (signal.aborted) break;
      if (error.message === 'nut_spool_scope_mismatch') throw error;
      if (issue !== error.message) log(error.message);
      if (retry) {
        failures = Math.min(failures + 1,10);
        delay = Math.max(Math.min(interval * 2 ** (failures - 1),MAX_RETRY_DELAY_MS),error.wait ?? 0);
      }
      issue = error.message;
    }
    await pause(delay,undefined,{signal}).catch(error => {
      if (!signal.aborted) throw error;
    });
  }
}

export async function runNut(config, spool, stop, options = {}) {
  const controller = new AbortController();
  const signal = stop ? AbortSignal.any([stop,controller.signal]) : controller.signal;
  const {log = console.error, pause = sleep} = options;
  // Network backoff is independent of local capture cadence.
  const loops = [
    repeatNut(() => captureNut(config,spool,signal,options),config.intervalMs,signal,{log,pause,retry:false}),
    repeatNut(() => sendQueuedNut(config,spool,signal,options),DELIVERY_INTERVAL_MS,signal,{log,pause,retry:true})
  ];
  try { await Promise.all(loops); }
  finally {
    controller.abort();
    await Promise.allSettled(loops);
  }
}

async function main(args) {
  if (args.length > 1 || args.some(arg => !['--once','--check'].includes(arg))) throw new Error('invalid_nut_command');
  if (args[0] === '--check') {
    const {ups,upsc} = nutLocalConfig(process.env);
    const output = await readNut(ups,undefined,{command:upsc});
    console.info(JSON.stringify(nutSample(output,Date.now())));
    return;
  }
  const config = nutConfigFromEnv(process.env);
  const stop = new AbortController();
  process.once('SIGINT',() => stop.abort());
  process.once('SIGTERM',() => stop.abort());
  if (args[0] === '--once') {
    await pollNut(config,stop.signal);
    console.info('ecoflow_nut_relay_sent');
    return;
  }
  const spool = openSpool(config.spool);
  try { await runNut(config,spool,stop.signal); }
  finally { spool.close(); }
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  process.umask(0o077);
  main(process.argv.slice(2)).catch(error => {
    console.error(error.message);
    process.exitCode = 1;
  });
}
