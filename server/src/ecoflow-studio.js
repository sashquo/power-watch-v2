import {decodeEcoFlowMetric} from './ecoflow-metrics.js';
import {RELAY_DEVICE} from './ecoflow-relay.js';
import {kyivDate, kyivMinuteToUtc} from './schedule.js';
import {equal, session} from './security.js';

const FRESH_SECONDS = 150;
const iso = time => new Date(time).toISOString();

// Rank just the indexed keys. A delayed queue flush must never become the newest
// reading. Return at most one coherent observation per UTC minute, including
// disconnects and partial reads. Never carry fields over between samples.
const WINDOW_SQL = `
  WITH minutes AS (
    SELECT id, COUNT(*) OVER (PARTITION BY observed_at) AS copies, ROW_NUMBER() OVER (
      PARTITION BY substr(observed_at,1,16)
      ORDER BY observed_at DESC, received_at DESC, id DESC
    ) AS position
    FROM ecoflow_telemetry
    WHERE device_id=? AND source='relay' AND timestamp_basis='relay' AND retained=0
      AND observed_at>=? AND observed_at<=? AND received_at<=?
  )
  SELECT t.observed_at,t.online,m.copies,
    CASE WHEN length(t.fields_json)<=8192 THEN t.fields_json ELSE '{}' END AS report
  FROM minutes m JOIN ecoflow_telemetry t ON t.id=m.id
  WHERE m.position=1 ORDER BY t.observed_at ASC LIMIT 61`;

export function project(row) {
  const fields = JSON.parse(row.report);
  const online = row.online === 1 && fields?.['/extra/usb/version'] === 1;
  const hid = online && fields['/extra/usb/hid_ok'] === true;
  const cdc = online && fields['/extra/usb/cdc_ok'] === true;
  const battery = hid && fields['/extra/usb/battery_present'] !== false;
  const metric = (gate, name, min = 0, max = Infinity) => {
    if (!gate) return null;
    const value = decodeEcoFlowMetric(name, fields['/metrics/' + name]);
    return Number.isFinite(value) && value >= min && value <= max ? value : null;
  };
  // A corrected SOC at the same instant can still supply watts and charge.
  // Do not let tie-breaking by receipt time decide a grid transition.
  const direction = row.copies>1 ? null : metric(battery, 'battery_direction', 0, 2);
  const ac = hid && !(row.copies>1) ? fields['/extra/usb/ac_present'] : null;
  return {
    observed_at: row.observed_at,
    online: hid || cdc,
    hid_ok: hid,
    cdc_ok: cdc,
    ac_present: typeof ac === 'boolean' ? ac : null,
    battery_soc_pct: metric(battery, 'battery_soc_pct'),
    battery_direction: direction,
    discharge_remaining_min: metric(direction === 1, 'discharge_remaining_min'),
    charge_remaining_min: metric(direction === 2, 'charge_remaining_min'),
    input_total_w: metric(cdc, 'input_total_w', 0, 100_000),
    output_total_w: metric(cdc, 'output_total_w', 0, 100_000),
    battery_temperature_c: metric(cdc, 'battery_temperature_c', -50, 120),
    // Output Hz, raw CDC words and AC presence are not mains measurements.
    ac_input_voltage_v: metric(cdc, 'ac_input_voltage_v', 0, 500),
    ac_input_frequency_hz: metric(cdc, 'ac_input_frequency_hz', 0, 100)
  };
}

export async function studioWindow(db, now) {
  const from = iso(now - 3_600_000);
  const asOf = iso(now);
  const {results} = await db.prepare(WINDOW_SQL).bind(RELAY_DEVICE, from, asOf, asOf).all();
  const items = results.map(project);
  const last = items.at(-1);
  const age = Date.parse(asOf) - Date.parse(last?.observed_at);
  return {
    api_version: 1, mode: 'shadow', provider: 'relay', device_id: RELAY_DEVICE,
    as_of: asOf, from, fresh_for_s: FRESH_SECONDS,
    fresh: last?.online === true && age >= 0 && age <= FRESH_SECONDS * 1000,
    items
  };
}


// The live slot is independent of the durable minute history. No session, raw
// fields or commands pass through it. Only an open, authorized Viewer renews it.
const LIVE_SECONDS = 5;
export async function putLive(db, sample, now) {
  if (sample) {
    const reading = project({observed_at:sample.observedAt, online:Number(sample.online),
      report:JSON.stringify(sample.fields)});
    await db.prepare(`UPDATE ecoflow_live SET observed_at=?,reading=?
      WHERE singleton=1 AND requested_until>? AND (observed_at IS NULL OR observed_at<?)`)
      .bind(sample.observedAt, JSON.stringify(reading), now, sample.observedAt).run();
  }
  const row = await db.prepare('SELECT requested_until FROM ecoflow_live WHERE singleton=1').first();
  return {live_for_s:Math.min(20, Math.max(0, Math.ceil((row.requested_until - now)/1000)))};
}

async function readLive(db, now) {
  const row = await db.prepare('SELECT requested_until,observed_at,reading FROM ecoflow_live WHERE singleton=1').first();
  if (row.requested_until < now + 10_000) {
    await db.prepare('UPDATE ecoflow_live SET requested_until=? WHERE singleton=1 AND requested_until<?')
      .bind(now + 20_000, now + 10_000).run();
  }
  const age = now - Date.parse(row.observed_at);
  const current = age >= 0 && age <= LIVE_SECONDS*1000 && row.reading ? JSON.parse(row.reading) : null;
  return {api_version:1, mode:'shadow', provider:'relay', device_id:RELAY_DEVICE, as_of:iso(now),
    fresh_for_s:LIVE_SECONDS, fresh:current?.online===true, items:current ? [current] : []};
}

// Compress the station's AC input by UTC minute. A missing HID read or minute
// stays uncovered. AC presence never changes Sensor records or alert rules.
export async function acDay(db, now) {
  const date = kyivDate(iso(now));
  const from = kyivMinuteToUtc(date,0);
  const {results} = await db.prepare(`WITH sampled AS (
      SELECT observed_at,online,fields_json,COUNT(*) OVER (PARTITION BY observed_at) AS copies,ROW_NUMBER() OVER (
        PARTITION BY substr(observed_at,1,16) ORDER BY observed_at DESC,received_at DESC,id DESC) AS rn
      FROM ecoflow_telemetry WHERE device_id=? AND observed_at>=? AND observed_at<=?
        AND received_at<=? AND source='relay' AND timestamp_basis='relay' AND retained=0
    ) SELECT observed_at, CASE WHEN copies=1 AND online=1 AND length(fields_json)<=8192
      AND json_type(fields_json,'$."/extra/usb/version"')='integer'
      AND json_extract(fields_json,'$."/extra/usb/version"')=1
      AND json_type(fields_json,'$."/extra/usb/hid_ok"')='true'
      THEN json_type(fields_json,'$."/extra/usb/ac_present"') END AS ac
      FROM sampled WHERE rn=1 ORDER BY observed_at LIMIT 1500`)
    .bind(RELAY_DEVICE,from,iso(now),iso(now)).all();
  const periods = [];
  for (const row of results) {
    if (!['true','false'].includes(row.ac)) continue;
    const min = Math.floor((Date.parse(row.observed_at)-Date.parse(from))/60000);
    const present = row.ac==='true', last = periods.at(-1);
    if (last && last[1]===min && last[2]===present) last[1]++;
    else periods.push([min,min+1,present]);
  }
  return {api_version:1, date_local:date, from, as_of:iso(now), periods};
}

// Only the main Worker's explicitly granted Viewer sessions can see this feed.
// Never send the bearer to another Worker or open the relay's write API.
export async function studioRoute(request, env, respond, path) {
  const viewer = await session(request, env);
  if (!viewer) return respond({error:'unauthorized'}, 401);
  if (request.method !== 'GET') return respond({error:'method_not_allowed'}, 405);
  if (env.ECOFLOW_STUDIO_ENABLED !== 'true') return respond({error:'not_found'}, 404);
  const grants = env.ECOFLOW_STUDIO_VIEWER_HASHES;
  if (typeof grants !== 'string' || !/^[a-f0-9]{64}(,[a-f0-9]{64}){0,31}$/.test(grants) ||
      !grants.split(',').some(hash => equal(hash, viewer.session_hash))) {
    return respond({error:'forbidden'}, 403);
  }
  if (new URL(request.url).search) return respond({error:'unexpected_query'}, 400);
  const db = env.ECOFLOW_STUDIO_DB;
  if (!db || db === env.DB) return respond({error:'studio_unavailable'}, 503);
  try {
    if (path === '/v1/ecoflow/studio/live') {
      if (env.ECOFLOW_LIVE_ENABLED !== 'true') return respond({error:'not_found'},404);
      return respond(await readLive(db, Date.now()));
    }
    if (path === '/v1/ecoflow/studio/ac') return respond(await acDay(db, Date.now()));
    return respond(await studioWindow(db, Date.now()));
  } catch {
    return respond({error:'studio_unavailable'}, 503);
  }
}
