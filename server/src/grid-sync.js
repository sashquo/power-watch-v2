import {GRID_ID, GRID_TTL, gridPrimary, gridReading} from './grid.js';
import {persistEvents} from './ingest.js';
import {RELAY_DEVICE} from './ecoflow-relay.js';
import {project} from './ecoflow-studio.js';

// Consume only the authenticated, durable USB feed. The on-demand display
// stream is deliberately excluded so closing the Viewer cannot disable alerts.
export async function syncGrid(env, now=Date.now()) {
  if (!gridPrimary(env)) return;
  const feed=env.ECOFLOW_STUDIO_DB;
  if (!feed || feed===env.DB) throw new Error('missing_grid_feed');
  const cutoff=new Date(now-GRID_TTL*1000).toISOString(), asOf=new Date(now).toISOString();
  const {results}=await feed.prepare(`SELECT observed_at,online,count(*) OVER (PARTITION BY observed_at) AS copies,
      CASE WHEN length(fields_json)<=8192 AND json_valid(fields_json) THEN fields_json ELSE '{}' END AS report
    FROM ecoflow_telemetry
    WHERE device_id=? AND source='relay' AND timestamp_basis='relay' AND retained=0
      AND observed_at>=? AND observed_at<=? AND received_at<=?
    ORDER BY observed_at DESC,received_at DESC,id DESC LIMIT 8`).bind(RELAY_DEVICE,cutoff,asOf,asOf).all();
  const readings = new Map(), received=new Map();
  for (const row of results) {
    // Compare each independent bit before resolving a tie. Two reports
    // differing only in SOC do not constitute an AC conflict.
    const present=gridReading(project({...row,copies:1}));
    const at=row.observed_at;
    received.set(at,(received.get(at)??0)+1);
    if (!readings.has(at) || readings.get(at)!==present) readings.set(at,readings.has(at)?null:present);
  }
  if (!readings.size) return;
  // If the bounded batch cuts through a timestamp, we cannot claim agreement.
  const tail=results.at(-1);
  if(tail.copies>received.get(tail.observed_at))readings.set(tail.observed_at,null);
  // On first activation establish just one baseline. Do not notify for any
  // transitions that happened before selection of this source.
  const started=await env.DB.prepare('SELECT 1 FROM device_state WHERE device_id=?').bind(GRID_ID).first();
  const batch=Array.from(readings, ([observed_at,present])=>({
    event_id:'ef-usb-'+Date.parse(observed_at),device_id:GRID_ID,observed_at,
    state:present==null?'UNKNOWN':present?'POWER_ON':'POWER_OFF',
    // No station telemetry, battery percentage or fabricated Android plug code in the public Sensor API.
    battery_percent:null,plugged:null
  })).reverse();
  await persistEvents(started?batch:batch.slice(-1),env,now);
}
