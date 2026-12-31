import {putLive} from './ecoflow-studio.js';
import {boundedText} from './body.js';
import {selectedGroup, defaultGroup, matchesScheduleGroup} from './locations.js';
import {kyivDate, mergeIntervals} from './schedule.js';
import {bearer, equal, hash, session} from './security.js';
import {createEcoFlowClient, ecoFlowBrokerOptions, validEcoFlowSerial} from './ecoflow-transport.js';
import {RELAY_DEVICE, RELAY_MODEL, RELAY_PATH, validRelaySource, RelayInputError, relaySample} from './ecoflow-relay.js';
import {
  ingestEcoFlow, getEcoFlowLatest, readEcoFlowHistory, readEcoFlowEvents, recordEcoFlowState,
  recordEcoFlowDiagnostic, readEcoFlowDiagnostics, claimEcoFlowJob, deferEcoFlowJob,
  loadEcoFlowAggregationWindow, putEcoFlowAggregate, readEcoFlowAggregates, listEcoFlowDirtyHours, pruneEcoFlow
} from './ecoflow-store.js';
import {
  ECOFLOW_FIELD_CATALOG, flattenEcoFlowPayload, normalizeEcoFlow, computeEcoFlowAnalytics,
  combineEcoFlowHourlyAnalytics, computeEcoFlowAutonomy
} from './ecoflow-metrics.js';

const HOUR = 3_600_000;
const DAY = 24 * HOUR;
const MINUTE = 60_000;
const FRESH = 5 * MINUTE;
const DEVICE = 'delta-3-max';
const MODEL = 'EcoFlow DELTA 3 Max';
const ROUTES = new Set(['status', 'telemetry', 'history', 'events', 'analytics', 'autonomy']);
const COLLECTOR_INGEST = '/internal/ecoflow/ingest';
const COLLECTOR_CREDENTIALS = '/internal/ecoflow/mqtt-credentials';
const INTAKE_MAX = 256 * 1024;
const PACKET_MAX = 96 * 1024;
const MAX_PAGE = 50;
const MAX_BACKFILL = 7 * DAY;
const encoder = new TextEncoder();
const iso = value => new Date(value).toISOString();
const numericTime = value => value == null ? NaN : Date.parse(value);
const object = value => value !== null && typeof value === 'object' && !Array.isArray(value);
const isEnabled = env => env.ECOFLOW_ENABLED === 'true';
const provider = env => env.ECOFLOW_PROVIDER ?? 'official';
const isRelay = env => provider(env) === 'relay';
const activeDevice = env => isRelay(env) ? RELAY_DEVICE : DEVICE;
const meta = env => ({api_version: 1, mode: 'shadow', device_id: activeDevice(env), provider: provider(env)});
const privateKey = /(?:serial|token|secret|password|ssid|accesskey|email|address|latitude|longitude|macaddress)|(^|[./:_-])(sn|devicesn|devicename|bssid|mac|account|credential|location|gps)(?=$|[./:_-])/i;

class InputError extends Error {}

function utc(value) {
  if (typeof value !== 'string' || !/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{1,3})?Z$/.test(value)) {
    throw new InputError('invalid_timestamp');
  }
  const time = Date.parse(value);
  if (!Number.isFinite(time) || iso(time).slice(0, 19) !== value.slice(0, 19)) {
    throw new InputError('invalid_timestamp');
  }
  return iso(time);
}

function fieldOptions(env) {
  if (isRelay(env)) return {
    mapping: Object.fromEntries(Object.keys(ECOFLOW_FIELD_CATALOG).map(name => [
      name, name === 'grid_present' ? {path: '/metrics/grid_present'} : '/metrics/' + name
    ])),
    mappingEvidence: 'relay_contract_device_unverified',
    acIsGrid: env.ECOFLOW_AC_IS_GRID === 'true',
    staleAfterMs: FRESH,
    nominalCapacityWh: 2048
  };
  const input = env.ECOFLOW_FIELD_MAP;
  let mapping = {};
  if (input) {
    if (typeof input !== 'string' || input.length > 12_000) throw new InputError('invalid_field_map');
    try { mapping = JSON.parse(input); }
    catch { throw new InputError('invalid_field_map'); }
    if (!object(mapping)) throw new InputError('invalid_field_map');
    for (const [name, override] of Object.entries(mapping)) {
      const path = typeof override === 'string' && name !== 'grid_present' ? override : override?.path;
      if (!Object.hasOwn(ECOFLOW_FIELD_CATALOG, name) || typeof path !== 'string' || !path ||
          path.length > 256 || privateKey.test(path)) throw new InputError('invalid_field_map');
      if (name === 'grid_present') {
        const on = override.on ?? [true];
        const off = override.off ?? [false];
        const valid = values => Array.isArray(values) && values.length > 0 && values.length <= 16 &&
          values.every(value => ['boolean', 'number', 'string'].includes(typeof value));
        if (!valid(on) || !valid(off) || on.some(value => off.includes(value))) {
          throw new InputError('invalid_field_map');
        }
      } else if (override?.scale !== undefined && (!Number.isFinite(override.scale) || override.scale === 0)) {
        throw new InputError('invalid_field_map');
      }
    }
  }
  const configured = Number(env.ECOFLOW_NOMINAL_CAPACITY_WH ?? 2048);
  return {
    mapping,
    acIsGrid: env.ECOFLOW_AC_IS_GRID === 'true',
    staleAfterMs: FRESH,
    nominalCapacityWh: Number.isFinite(configured) && configured >= 100 && configured <= 25_000 ? configured : 2048
  };
}

function validCollectorToken(token, env) {
  return typeof token === 'string' && /^[a-zA-Z0-9_-]{32,128}$/.test(token) &&
    token !== env.DEVICE_TOKEN && token !== env.ADMIN_TOKEN && token !== env.VIEWER_TOKEN;
}

function collectorAllowed(request, env, relay) {
  const token = relay ? env.ECOFLOW_RELAY_TOKEN : env.ECOFLOW_INGEST_TOKEN;
  return validCollectorToken(token, env) &&
    !(relay && token === env.ECOFLOW_INGEST_TOKEN) && equal(bearer(request), token);
}

function relayConfigured(env) {
  return validRelaySource(env.ECOFLOW_RELAY_SOURCE_ID) && validCollectorToken(env.ECOFLOW_RELAY_TOKEN, env) &&
    env.ECOFLOW_RELAY_TOKEN !== env.ECOFLOW_INGEST_TOKEN;
}

function makeClient(env) {
  return createEcoFlowClient({accessKey: env.ECOFLOW_ACCESS_KEY, secretKey: env.ECOFLOW_SECRET_KEY});
}

function officialConfigured(env) {
  if (!validEcoFlowSerial(env.ECOFLOW_SERIAL)) return false;
  try { makeClient(env); return true; }
  catch { return false; }
}

// A single D1 cannot identify two stations by their shared model name.
// Pin the private identity and wiring policy once, independently of tokens.
async function matchesScope(env, bind = false) {
  const relay = isRelay(env);
  const source = relay ? env.ECOFLOW_RELAY_SOURCE_ID : env.ECOFLOW_SERIAL;
  const id = activeDevice(env);
  const digest = await hash(JSON.stringify([1, provider(env), source, env.ECOFLOW_AC_IS_GRID==='true',
    relay ? null : env.ECOFLOW_FIELD_MAP ?? null]));
  const get = () => env.DB.prepare('SELECT fingerprint FROM ecoflow_scopes WHERE device_id=?').bind(id).first();
  let row = await get();
  if (!row && bind) {
    await env.DB.prepare('INSERT OR IGNORE INTO ecoflow_scopes(device_id,fingerprint,bound_at) VALUES(?,?,?)')
      .bind(id,digest,iso(Date.now())).run();
    row = await get();
  }
  return row ? equal(row.fingerprint,digest) : !bind;
}

function knownOnline(value) {
  if (value === true || value === 1 || value === '1') return true;
  if (value === false || value === 0 || value === '0') return false;
  return null;
}

function topicFields(payload, channel) {
  if (channel === 'status' || payload.encoding === 'base64') return {};
  const message = object(payload.params) ? payload.params : object(payload.data) ? payload.data : payload;
  return flattenEcoFlowPayload(message);
}

function withoutPrivateFields(value, serial) {
  return Object.fromEntries(Object.entries(value).filter(([key, field]) => {
    if (privateKey.test(key)) return false;
    const raw = field?.value;
    // Containers are archived as received. Only scalar parameter values go into Viewer projection.
    return !(serial && key.includes(serial)) && (raw == null || ['number', 'boolean'].includes(typeof raw));
  }));
}

function ingestSample(sample, env, now) {
  if (!object(sample) || !validEcoFlowSerial(sample.serial) || sample.serial !== env.ECOFLOW_SERIAL ||
      sample.source !== 'mqtt' || !['quota', 'status'].includes(sample.channel) ||
      !object(sample.payload) || (sample.retained != null && typeof sample.retained !== 'boolean') ||
      (sample.id != null && (typeof sample.id !== 'string' || !/^[a-zA-Z0-9_-]{16,80}$/.test(sample.id)))) {
    throw new InputError('invalid_sample');
  }
  if (encoder.encode(JSON.stringify(sample.payload)).length > PACKET_MAX) throw new InputError('sample_too_large');
  const receivedAt = utc(sample.received_at);
  const observedAt = sample.observed_at == null ? receivedAt : utc(sample.observed_at);
  const received = Date.parse(receivedAt);
  if (received > now + MINUTE || received < now - MAX_BACKFILL || Date.parse(observedAt) > received + MINUTE ||
      Date.parse(observedAt) < now - MAX_BACKFILL) throw new InputError('timestamp_out_of_range');
  const retained = sample.retained === true;
  // The broker can replay an old non-retained frame after reconnect. Receipt
  // time alone cannot prove when a station measured the quota.
  const verified = !retained && sample.observed_at != null;
  const fields = verified ? topicFields(sample.payload, sample.channel) : {};
  const online = !verified ? null : sample.channel === 'status' ? knownOnline(sample.payload.params?.status)
    : normalizeEcoFlow(fields,{...fieldOptions(env),observedAt,now:observedAt}).quality.fresh ? true : null;
  return {
    deviceId: DEVICE, source: 'mqtt', observedAt, receivedAt, payload: sample.payload,
    fields, online,
    timestampBasis: sample.observed_at == null ? 'received' : 'vendor', retained, eventId: sample.id ?? null
  };
}

// MQTT and generic relay reports are patches. Each ASUS USB report is a
// complete snapshot, even if just one of the two interfaces answered.
function currentFields(latest) {
  const all = latest?.fields ?? {};
  const fields = latest?.relay_offline_at ? Object.fromEntries(Object.entries(all).filter(([, field]) =>
    field.observed_at > latest.relay_offline_at
  )) : all;
  const usb = fields['/extra/usb/version'];
  if (usb?.source !== 'relay' || usb.value !== 1) return fields;
  if (usb.observation_id !== latest.observation_id || latest.online_observed_at > usb.observed_at) {
    // A later non-USB report may start a new series of patches. Never
    // inherit a field from the preceding USB snapshot or older history.
    return Object.fromEntries(Object.entries(fields).filter(([, field]) =>
      field.observed_at > usb.observed_at ||
      (field.observed_at === usb.observed_at && field.observation_id === latest.observation_id &&
        field.observation_id !== usb.observation_id)));
  }
  // Two reports can share observed_at. Use the same winner as the D1
  // projection, including for the interface and battery presence flags.
  const snapshot = Object.fromEntries(Object.entries(fields).filter(([, field]) =>
    field.observation_id === usb.observation_id));
  const hid = snapshot['/extra/usb/hid_ok']?.value === true;
  const cdc = snapshot['/extra/usb/cdc_ok']?.value === true;
  const battery = hid && snapshot['/extra/usb/battery_present']?.value !== false;
  const direction = snapshot['/metrics/battery_direction']?.value;
  return Object.fromEntries(Object.entries(snapshot).filter(([path]) => {
    switch (path) {
      case '/extra/usb/version':
      case '/extra/usb/hid_ok':
      case '/extra/usb/cdc_ok': return true;
      case '/extra/usb/ac_present':
      case '/extra/usb/battery_present':
      case '/extra/usb/status_hex':
      case '/metrics/grid_present': return hid;
      case '/metrics/battery_soc_pct': return battery;
      case '/metrics/battery_direction': return battery && [0, 1, 2].includes(direction);
      case '/metrics/discharge_remaining_s':
      case '/metrics/discharge_remaining_min': return battery && direction === 1;
      case '/metrics/charge_remaining_min': return battery && direction === 2;
      case '/metrics/battery_power_w': return battery && cdc;
      default: return cdc;
    }
  }));
}

function stateFor(latest, options, now, fields = currentFields(latest)) {
  const availabilityAt = latest?.online_observed_at;
  const at = availabilityAt ?? latest?.observed_at;
  const freshness = now - numericTime(availabilityAt);
  let online = freshness >= 0 && (latest?.online === false || freshness <= FRESH) ? latest.online : null;
  const usb = fields['/extra/usb/version'];
  if (usb?.source === 'relay' && usb.value === 1 && fields['/extra/usb/hid_ok']?.value !== true &&
      fields['/extra/usb/cdc_ok']?.value !== true) online = false;
  // quota/all can return a cached snapshot with no device observation time.
  // A fresh online status alone cannot establish that its input reading is fresh.
  return normalizeEcoFlow(fields, {...options, now, observedAt: at, online, trustRestGrid: false});
}

function viewerState(state, serial) {
  const metrics = {...state.metrics};
  if (typeof metrics.operating_mode === 'string' && serial && metrics.operating_mode.includes(serial)) {
    metrics.operating_mode = null;
  }
  return {...state, metrics};
}

async function project(db, deviceId, options, now) {
  const latest = await getEcoFlowLatest(db, deviceId);
  if (!latest) return;
  await recordEcoFlowState(db, deviceId, stateFor(latest, options, now), {revision: latest.revision, now});
}

async function publish(db, sample, options, now) {
  for (let attempt = 0; attempt < 4; attempt++) {
    const result = await ingestEcoFlow(db,{...sample,requireProjection:true});
    // Heal an interrupted projection before retrying a new write. This also
    // handles duplicate delivery after a successful commit and a lost ACK.
    if (result.blocked || !sample.retained) await project(db,sample.deviceId,options,Math.max(now,Date.now()));
    if (!result.blocked) return result;
  }
  throw new Error('ecoflow_projection_busy');
}

async function handleCollector(request, env, respond, path) {
  const relay = path === RELAY_PATH;
  if (!collectorAllowed(request, env, relay)) return respond({error: 'unauthorized'}, 401);
  if (!isEnabled(env)) return respond({error: 'ecoflow_disabled'}, 404);
  if (provider(env) !== (relay ? 'relay' : 'official')) return respond({error: 'not_found'}, 404);
  if (!(relay ? relayConfigured(env) : validEcoFlowSerial(env.ECOFLOW_SERIAL))) {
    return respond({error: 'ecoflow_not_configured'}, 503);
  }
  if (path === COLLECTOR_CREDENTIALS) {
    if (request.method !== 'GET') return respond({error: 'method_not_allowed'}, 405);
    try {
      const {data} = await makeClient(env).getMqttCredentials();
      ecoFlowBrokerOptions(data);
      const {url, port, protocol, certificateAccount, certificatePassword} = data;
      return respond({url, port, protocol, certificateAccount, certificatePassword});
    } catch (error) {
      const status = upstreamStatus(error);
      await recordFailure(env.DB, 'mqtt_credentials', 'mqtt', error);
      const response = respond({error: 'ecoflow_upstream_unavailable'}, status === 429 ? 429 : 502);
      if (status === 429 && error.retryAfterMs) {
        response.headers.set('Retry-After', String(Math.ceil(error.retryAfterMs / 1000)));
      }
      return response;
    }
  }
  if (request.method !== 'POST') return respond({error: 'method_not_allowed'}, 405);

  const now = Date.now();
  let samples;
  let options;
  try {
    const document = JSON.parse(await boundedText(request, INTAKE_MAX));
    if (!Array.isArray(document?.samples) || document.samples.length < 1 || document.samples.length > 24) {
      throw new InputError('invalid_batch');
    }
    if (relay && document.source_id !== env.ECOFLOW_RELAY_SOURCE_ID) throw new InputError('invalid_relay_source');
    options = fieldOptions(env);
    // Validate the entire input before any packet is committed.
    samples = document.samples.map(sample => relay ? relaySample(sample, now, utc, PACKET_MAX) : ingestSample(sample, env, now));
  } catch (error) {
    const reason = error instanceof InputError || error instanceof RelayInputError || error.message === 'payload_too_large'
      ? error.message : 'invalid_json';
    const status = ['payload_too_large', 'sample_too_large', 'invalid_packet_size'].includes(reason) ? 413
      : reason === 'invalid_field_map' ? 503 : 400;
    return respond({error: reason}, status);
  }

  if (!await matchesScope(env,true)) return respond({error:'ecoflow_scope_mismatch'},503);
  let inserted = 0;
  for (const sample of samples) {
    const result = await publish(env.DB, sample, options, now);
    if (result.inserted) inserted++;
    if (result.inserted && result.projectionOmitted) await recordEcoFlowDiagnostic(env.DB, {
      kind:'ingest', code:'raw_only_large_projection', source:sample.source, deviceId:sample.deviceId, at:now
    });
  }
  return respond({accepted: samples.length, inserted});
}

function rangeQuery(url, now, route) {
  const max = (route === 'analytics' ? 31 : route === 'events' ? 366 : 90) * DAY;
  const to = url.searchParams.has('to') ? utc(url.searchParams.get('to')) : iso(now + 1);
  const from = url.searchParams.has('from') ? utc(url.searchParams.get('from')) : iso(now - DAY);
  const duration = Date.parse(to) - Date.parse(from);
  if (!(duration > 0 && duration <= max) || Date.parse(to) > now + MINUTE) throw new InputError('invalid_range');
  const raw = url.searchParams.get('limit');
  const limit = raw == null ? MAX_PAGE : Number(raw);
  if ((raw != null && !/^[1-9]\d?$/.test(raw)) || limit < 1 || limit > MAX_PAGE) {
    throw new InputError('invalid_limit');
  }
  const next = url.searchParams.get('cursor');
  if (next !== null && (!/^[a-zA-Z0-9_-]+$/.test(next) || next.length > 500)) {
    throw new InputError('invalid_cursor');
  }
  return {from, to, limit, cursor: next};
}

// A fresh schedule for the station's own group may supply a planning assumption.
async function restorationAt(env, viewer, now) {
  const group = defaultGroup(env);
  if (!group || selectedGroup(env, viewer) !== group) return null;
  const schedule = await env.DB.prepare(
    'SELECT group_id,fetched_at,last_error FROM schedule_meta WHERE singleton=1'
  ).first();
  const age = now - numericTime(schedule?.fetched_at);
  if (!schedule || !matchesScheduleGroup(schedule, group) || schedule.last_error || !(age >= 0 && age < 30 * MINUTE)) {
    return null;
  }
  const day = kyivDate(iso(now));
  const tomorrow = iso(Date.parse(day + 'T00:00:00.000Z') + DAY).slice(0, 10);
  const {results: days} = await env.DB.prepare('SELECT date_local,status FROM schedule_days WHERE date_local IN (?,?)')
    .bind(day, tomorrow).all();
  const confirmed = new Set(days.filter(row => ['ScheduleApplies','NoOutages'].includes(row.status)).map(row => row.date_local));
  if (!confirmed.has(day)) return null;
  const {results: rows} = await env.DB.prepare(
    "SELECT date_local,start_utc,end_utc FROM schedule_slots WHERE status='ScheduleApplies' AND date_local IN (?,?)"
  ).bind(day, tomorrow).all();
  const slot = mergeIntervals(rows.filter(row => confirmed.has(row.date_local)))
    .find(row => numericTime(row.start_utc) <= now && numericTime(row.end_utc) > now);
  return slot && confirmed.has(kyivDate(slot.end_utc)) ? slot.end_utc : null;
}

function upstreamStatus(error) {
  const value = error?.status ?? error?.httpStatus ?? error?.statusCode;
  return Number.isInteger(value) && value >= 100 && value <= 599 ? value : null;
}
async function recordFailure(db, kind, source, error, at = Date.now()) {
  const status = upstreamStatus(error);
  const safeCode = typeof error?.code === 'string' && /^ecoflow_[a-z_]{1,37}$/.test(error.code)
    ? error.code : 'upstream_failed';
  const code = status === 429 ? 'rate_limited' : status === 401 || status === 403
    ? 'credentials_rejected' : safeCode;
  await recordEcoFlowDiagnostic(db, {kind, code, source, deviceId: DEVICE, httpStatus: status, at});
}

function pointStream(items, options) {
  let online = null;
  let onlineAt = null;
  let offlineAt = null;
  let fields = Object.create(null);
  const points = [];
  for (const item of items) {
    const clock = item.observed_at;
    const received = numericTime(item.received_at);
    if (item.online !== null && item.online !== undefined) {
      online = item.online;
      onlineAt = clock;
    }
    if (item.online === false) offlineAt = clock;
    if (item.online === false || (item.source === 'relay' && item.fields['/extra/usb/version'] === 1)) {
      fields = Object.create(null);
    }
    for (const [path, value] of Object.entries(offlineAt && clock <= offlineAt ? {} : item.fields)) {
      const previous = fields[path];
      if (previous?.observed_at === clock && numericTime(previous.received_at) > received) continue;
      fields[path] = {value, observed_at: clock, received_at: item.received_at, source: item.source,
        observation_id: item.id};
    }
    points.push(stateFor({fields, observation_id: item.id, observed_at: clock, online,
      online_observed_at: onlineAt}, options, numericTime(clock)));
  }
  return points;
}

async function readViewer(request, env, respond, route) {
  const viewer = await session(request, env);
  if (!viewer) return respond({error: 'unauthorized'}, 401);
  if (request.method !== 'GET') return respond({error: 'method_not_allowed'}, 405);
  if (!isEnabled(env)) return respond({error: 'ecoflow_disabled'}, 404);
  if (!['official', 'relay'].includes(provider(env))) return respond({error: 'ecoflow_not_configured'}, 503);
  const deviceId = activeDevice(env);
  const relay = isRelay(env);
  const url = new URL(request.url);
  if (url.searchParams.has('device_id') && url.searchParams.get('device_id') !== deviceId) {
    return respond({error: 'unknown_device'}, 404);
  }
  const now = Date.now();
  let options;
  try { options = fieldOptions(env); }
  catch { return respond({error:'invalid_field_map'},503); }
  if (!await matchesScope(env)) return respond({error:'ecoflow_scope_mismatch'},503);

  if (route === 'telemetry' || route === 'status' || route === 'autonomy') {
    const latest = await getEcoFlowLatest(env.DB, deviceId);
    const fields = currentFields(latest);
    const state = stateFor(latest, options, now, fields);
    if (route === 'status') {
      const diagnostics = await readEcoFlowDiagnostics(env.DB, deviceId, {limit: 12});
      return respond({...meta(env), model: relay ? RELAY_MODEL : MODEL,
        configured: relay ? relayConfigured(env) : officialConfigured(env),
        readiness:{rest:!relay && officialConfigured(env),
          mqtt:!relay && officialConfigured(env) && validCollectorToken(env.ECOFLOW_INGEST_TOKEN,env),
          model_verified:false},
        state: viewerState(state, env.ECOFLOW_SERIAL), diagnostics});
    }
    if (route === 'telemetry') {
      const safe = withoutPrivateFields(fields, env.ECOFLOW_SERIAL);
      const current = Object.fromEntries(Object.entries(safe).filter(([, field]) => {
        const age = now - numericTime(field.observed_at);
        return state.quality.fresh && age >= 0 && age <= FRESH;
      }));
      return respond({...meta(env), state: viewerState(state, env.ECOFLOW_SERIAL),
        projection_truncated: latest?.fields_truncated ?? false,
        projection_dropped_fields: latest?.fields_dropped_count ?? 0,
        fields: current});
    }
    const window = await loadEcoFlowAggregationWindow(env.DB, deviceId, {
      from: iso(now - HOUR), to: iso(now), lookbackMs: FRESH
    });
    const history = pointStream(window.items, options);
    const expected = state.grid === 'GRID_OFF' ? await restorationAt(env, viewer, now) : null;
    const points = state.observed_at ? [...history.filter(point => point.observed_at !== state.observed_at), state] : history;
    return respond({...meta(env), estimate: computeEcoFlowAutonomy(points, {
      now, plannedRestorationAt: expected, nominalCapacityWh: options.nominalCapacityWh
    }), history_truncated: window.truncated});
  }

  let query;
  try { query = rangeQuery(url, now, route); }
  catch (error) { return respond({error: error.message}, 400); }

  if (route === 'events' || route === 'history') {
    let page;
    try {
      page = route === 'events' ? await readEcoFlowEvents(env.DB, deviceId, query)
        : await readEcoFlowHistory(env.DB, deviceId, {...query, withPayload: false});
    } catch (error) {
      if (error.message === 'invalid_ecoflow_cursor') return respond({error: 'invalid_cursor'}, 400);
      throw error;
    }
    const items = route === 'events' ? page.items : page.items.map(({payload, fields, ...row}) => ({
      ...row, fields: withoutPrivateFields(Object.fromEntries(Object.entries(fields).map(([key,value])=>[key,{value}])),
        env.ECOFLOW_SERIAL)
    }));
    if (route === 'history') for (const row of items) {
      row.fields = Object.fromEntries(Object.entries(row.fields).map(([key, field]) => [key, field.value]));
    }
    return respond({...meta(env), from: query.from, to: query.to, items, next_cursor: page.next_cursor});
  }

  const {from, to} = query;
  if (numericTime(to) - numericTime(from) <= 3 * HOUR) {
    const lookaheadMs = Math.min(FRESH, Math.max(0, now - numericTime(to)));
    const local = await loadEcoFlowAggregationWindow(env.DB, deviceId, {from, to, lookbackMs: FRESH, lookaheadMs});
    if (!local.truncated) {
      return respond({...meta(env), from,to, resolution: 'samples',
        statistics: computeEcoFlowAnalytics(pointStream(local.items, options), {from, to, maxGapMs: FRESH})});
    }
  }
  const wholeHours = {from:iso(Math.ceil(numericTime(from) / HOUR) * HOUR),
    to:iso(Math.floor(numericTime(to) / HOUR) * HOUR)};
  const hours = wholeHours.from < wholeHours.to
    ? await readEcoFlowAggregates(env.DB, deviceId, {...wholeHours, limit: 744}) : [];
  return respond({...meta(env), from, to, resolution: 'hour', hours,
    statistics: combineEcoFlowHourlyAnalytics(hours, wholeHours)});
}

async function handleLive(request, env, respond) {
  if (!collectorAllowed(request,env,true)) return respond({error:'unauthorized'},401);
  if (!isEnabled(env) || !isRelay(env) || !relayConfigured(env) || env.ECOFLOW_LIVE_ENABLED!=='true')
    return respond({error:'not_found'},404);
  if (request.method!=='POST') return respond({error:'method_not_allowed'},405);
  const now = Date.now();
  let sample;
  try {
    const body = JSON.parse(await boundedText(request,8192));
    if (body?.source_id!==env.ECOFLOW_RELAY_SOURCE_ID || Object.keys(body).some(k=>!['source_id','sample'].includes(k)))
      throw new InputError('invalid_source');
    if (Object.hasOwn(body,'sample')) {
      sample = relaySample(body.sample, now, utc, 8192);
      if (now-Date.parse(sample.observedAt)>5000 || sample.payload.extra?.usb?.version!==1)
        throw new InputError('invalid_live_sample');
    }
  } catch (e) {
    return respond({error:'invalid_live_sample'}, e.message==='payload_too_large'?413:400);
  }
  if (!await matchesScope(env,true)) return respond({error:'ecoflow_scope_mismatch'},503);
  return respond(await putLive(env.DB,sample,now));
}

export async function ecoFlowRoute(request, env, respond, path) {
  if (path === '/internal/ecoflow/live') return handleLive(request,env,respond);
  if (path === COLLECTOR_INGEST || path === COLLECTOR_CREDENTIALS || path === RELAY_PATH) {
    return handleCollector(request, env, respond, path);
  }
  if (!path.startsWith('/v1/ecoflow/')) return null;
  const route = path.slice('/v1/ecoflow/'.length);
  return ROUTES.has(route) ? readViewer(request, env, respond, route) : respond({error:'not_found'},404);
}

async function poll(env, options, now) {
  if (!officialConfigured(env)) {
    if (await claimEcoFlowJob(env.DB, 'missing_config', {now, intervalMs: HOUR})) {
      await recordEcoFlowDiagnostic(env.DB, {kind: 'poll', code: 'missing_config', source: 'rest', deviceId: DEVICE, at: now});
    }
    return;
  }
  const latest = await getEcoFlowLatest(env.DB, DEVICE);
  const mqttAt = numericTime(latest?.mqtt_observed_at);
  const mqttFresh = now - mqttAt >= 0 && now - mqttAt < 2 * MINUTE;
  const cadence = mqttFresh ? 'rest_baseline' : 'rest_fallback';
  if (!await claimEcoFlowJob(env.DB, cadence, {now, intervalMs: mqttFresh ? 15 * MINUTE : 2 * MINUTE})
      || !await claimEcoFlowJob(env.DB, 'rest_guard', {now, intervalMs: MINUTE})) return;
  try {
    const client = makeClient(env);
    let online = null;
    if (await claimEcoFlowJob(env.DB, 'device_list', {now, intervalMs: 5 * MINUTE})) {
      try {
        const list = await client.listDevices();
        const found = Array.isArray(list.data) ? list.data.find(row => row?.sn === env.ECOFLOW_SERIAL) : null;
        online = knownOnline(found?.online);
        if (!found) {
          await recordEcoFlowDiagnostic(env.DB, {
            kind: 'device_list', code: 'serial_not_listed', source: 'rest', deviceId: DEVICE, at: now
          });
          return;
        }
      } catch (error) {
        await recordFailure(env.DB, 'device_list', 'rest', error, now);
        if (upstreamStatus(error) === 429) throw error;
      }
    }
    // A status-only observation must be retained even if the subsequent quota call fails.
    if (online !== null) {
      await publish(env.DB, {deviceId: DEVICE, source: 'rest', observedAt: iso(now), receivedAt: iso(now),
        payload: {online}, fields: {}, online, timestampBasis: 'received'}, options, now);
      if (!online) return;
    }
    const body = await client.getAllQuota(env.ECOFLOW_SERIAL);
    if (!object(body?.data) || Object.keys(body.data).length === 0) throw new Error('quota_empty');
    const receivedAt = iso(Date.now());
    // REST snapshots have no verified measurement clock. Archive them for
    // diagnosis without replacing actual MQTT fields or extending freshness.
    await ingestEcoFlow(env.DB, {deviceId: DEVICE, source: 'rest', observedAt: receivedAt, receivedAt,
      payload: body, fields: {}, online: null, timestampBasis: 'received'});
  } catch (error) {
    await recordFailure(env.DB, 'poll', 'rest', error, now);
    if (upstreamStatus(error) === 429 || error?.retryAfterMs) {
      const delay = Number(error?.retryAfterMs);
      await deferEcoFlowJob(env.DB, 'rest_guard', {until: now + (Number.isFinite(delay) && delay > 0 ?
        Math.min(delay, DAY) : 10 * MINUTE)});
    }
  }
}

async function aggregate(env, deviceId, options, now) {
  const db = env.DB;
  const edge = iso(Math.floor((now - FRESH) / HOUR) * HOUR);
  const dirty = await listEcoFlowDirtyHours(db, deviceId, {before: edge, limit: 4});
  for (const bucket of dirty) {
    const from = bucket.from ?? bucket.hour_start;
    const to = iso(numericTime(from) + HOUR);
    const window = await loadEcoFlowAggregationWindow(db, deviceId, {from, to, lookbackMs:FRESH, lookaheadMs:FRESH});
    const statistics = window.truncated ? {status:'sample_limit'} :
      computeEcoFlowAnalytics(pointStream(window.items, options), {from, to, maxGapMs:FRESH});
    if (statistics.outages?.length > 256) {
      statistics.outages = statistics.outages.slice(0,256);
      statistics.outages_truncated = true;
      await recordEcoFlowDiagnostic(db, {kind:'aggregate', code:'outages_truncated', source:'worker', deviceId, at:now});
    }
    await putEcoFlowAggregate(db, deviceId, {from, to, statistics, dirtyRevision: bucket.revision});
  }
}

export async function runEcoFlowCron(env, now = Date.now()) {
  if (!isEnabled(env) || !['official', 'relay'].includes(provider(env))) return;
  if (await claimEcoFlowJob(env.DB, 'retention', {now, intervalMs: 5 * MINUTE})) await pruneEcoFlow(env.DB, {now});
  const deviceId = activeDevice(env);
  let options;
  try { options = fieldOptions(env); }
  catch {
    if (await claimEcoFlowJob(env.DB, 'bad_mapping', {now, intervalMs: HOUR})) {
      await recordEcoFlowDiagnostic(env.DB, {kind: 'configuration', code: 'invalid_field_map', source: 'worker', deviceId: DEVICE, at: now});
    }
    return;
  }
  if (!await matchesScope(env,!isRelay(env) && officialConfigured(env))) {
    await recordEcoFlowDiagnostic(env.DB, {kind:'configuration', code:'scope_mismatch', source:'worker', deviceId, at:now});
    return;
  }
  if (!isRelay(env)) await poll(env, options, now);
  await project(env.DB, deviceId, options, now);
  if (await claimEcoFlowJob(env.DB, 'aggregate_' + deviceId, {now, intervalMs: 5 * MINUTE})) {
    await aggregate(env, deviceId, options, now);
  }
}
