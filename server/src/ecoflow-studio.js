import {decodeEcoFlowMetric} from './ecoflow-metrics.js';
import {RELAY_DEVICE} from './ecoflow-relay.js';
import {equal, session} from './security.js';

const FRESH_SECONDS = 150;
const iso = time => new Date(time).toISOString();

// Rank just the indexed keys. A delayed queue flush must never become the newest
// reading. Return at most one coherent observation per UTC minute, including
// disconnects and partial reads. Never carry fields over between samples.
const WINDOW_SQL = `
  WITH minutes AS (
    SELECT id, ROW_NUMBER() OVER (
      PARTITION BY substr(observed_at,1,16)
      ORDER BY observed_at DESC, received_at DESC, id DESC
    ) AS position
    FROM ecoflow_telemetry
    WHERE device_id=? AND source='relay' AND timestamp_basis='relay' AND retained=0
      AND observed_at>=? AND observed_at<=? AND received_at<=?
  )
  SELECT t.observed_at,t.online,
    CASE WHEN length(t.fields_json)<=8192 THEN t.fields_json ELSE '{}' END AS report
  FROM minutes m JOIN ecoflow_telemetry t ON t.id=m.id
  WHERE m.position=1 ORDER BY t.observed_at ASC LIMIT 61`;

function project(row) {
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
  const direction = metric(battery, 'battery_direction', 0, 2);
  const ac = hid ? fields['/extra/usb/ac_present'] : null;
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

// Only the main Worker's explicitly granted Viewer sessions can see this feed.
// Never send the bearer to another Worker or open the relay's write API.
export async function studioRoute(request, env, respond) {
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
    return respond(await studioWindow(db, Date.now()));
  } catch {
    return respond({error:'studio_unavailable'}, 503);
  }
}
