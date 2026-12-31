import {gridPrimary,GRID_ID,selectedDevice} from './grid.js';
import {boundedText} from './body.js';
import {inserts} from './sql.js';
import {cancelRestoredReminders} from './restoration.js';
import {cancelInvalidPlanned} from './notification-policy.js';
import {powerText} from './power-texts.js';
const json=(data,status=200)=>new Response(JSON.stringify(data),{status,headers:{'Content-Type':'application/json','Cache-Control':'no-store'}});
function validateEvent(event) {
  if (!event || typeof event !== 'object') return false;
  if(!['event_id','device_id','kind','state','observed_at'].every(k=>typeof event[k]==='string'))return false;
  if(!/^[a-f\d]{8}-[a-f\d]{4}-[1-8][a-f\d]{3}-[89ab][a-f\d]{3}-[a-f\d]{12}$/i.test(event.event_id))return false;
  if(!/^[a-zA-Z0-9_-]{1,64}$/.test(event.device_id)||!['startup','heartbeat','transition'].includes(event.kind)||!['POWER_ON','POWER_OFF'].includes(event.state))return false;
  if(!/^\d{4}-\d{2}-\d{2}T/.test(event.observed_at)||!Number.isFinite(Date.parse(event.observed_at))||Date.parse(event.observed_at)>Date.now()+5*60_000)return false;
  if(!Number.isInteger(event.battery_percent)||event.battery_percent<0||event.battery_percent>100||!Number.isInteger(event.plugged)||event.plugged<0)return false;
  return (event.state==='POWER_ON')===(event.plugged!==0);
}
export async function receiveEvents(request,env) {
  if (gridPrimary(env)) return json({error:'sensor_retired'},410);
  let body;try{body=JSON.parse(await boundedText(request,65536));}catch(e){return json({error:e.message==='payload_too_large'?'payload_too_large':'invalid_json'},e.message==='payload_too_large'?413:400);}
  if(!Array.isArray(body?.events)||body.events.length<1||body.events.length>50||!body.events.every(e=>validateEvent(e)&&e.device_id!==GRID_ID))return json({error:'invalid_events'},422);
  const batch=body.events.map(e=>({...e,observed_at:new Date(e.observed_at).toISOString()})).sort((a,b)=>a.observed_at.localeCompare(b.observed_at)||a.event_id.localeCompare(b.event_id));
  try { await persistEvents(batch,env); }
  catch(error) {
    if(error.message==='event_id_conflict')return json({error:error.message},409);
    throw error;
  }
  return json({accepted:body.events.length});
}

// Trusted in-process producers share the same idempotent event and push transaction.
// UNKNOWN advances the cursor without inventing an ON/OFF event.
export async function persistEvents(batch, env, now=Date.now()) {
  for(let attempt=0; ; attempt++) {
    try { return await writeSnapshot(batch,env,now); }
    catch(error) {
      if(attempt>=2 || !error.message.includes('ingest_snapshot_changed'))throw error;
    }
  }
}

const immutable=['device_id','observed_at','state','kind','plugged','battery_percent'];
async function writeSnapshot(batch,env,now) {
  const ids=[...new Set(batch.map(e=>e.event_id))],devices=[...new Set(batch.map(e=>e.device_id))];
  const [existing,states]=await Promise.all([
    env.DB.prepare(`SELECT e.*,c.event_id IS NOT NULL AS invalidated FROM events e LEFT JOIN grid_conflicts c USING(event_id) WHERE e.event_id IN (${ids.map(()=>'?')})`).bind(...ids).all(),
    env.DB.prepare(`SELECT d.*, EXISTS(SELECT 1 FROM events e WHERE e.device_id=d.device_id AND e.observed_at=d.last_observed_at AND e.state<>d.last_known_state) AS disputed FROM device_state d WHERE device_id IN (${devices.map(()=>'?')})`).bind(...devices).all()
  ]);
  const seen=new Map(existing.results.map(e=>[e.event_id,e])),initial=new Map(states.results.map(d=>[d.device_id,d]));
  const disputed=new Set(), reported=new Map(),conflicts=[];
  for (const e of batch) {
    const key=e.device_id+':'+e.observed_at;
    if(reported.has(key)&&reported.get(key)!==e.state)disputed.add(key);
    reported.set(key,e.state);
  }
  const current=new Map(initial),changed=new Map(),events=[],notices=[];
  const received=new Date(now).toISOString();
  for(const e of batch) {
    const prior=seen.get(e.event_id);
    if(prior) {
      if(e.device_id===GRID_ID && prior.state!==e.state && !prior.invalidated) {
        conflicts.push([e.event_id]);
        const last=current.get(GRID_ID);
        if(last?.last_observed_at===e.observed_at && last.last_known_state!=='UNKNOWN') {
          const unknown={...last,last_known_state:'UNKNOWN',disputed:1};
          current.set(GRID_ID,unknown);
          changed.set(GRID_ID,unknown);
        }
      }
      if(e.device_id!==GRID_ID && immutable.some(k=>prior[k]!==e[k]))throw new Error('event_id_conflict');
      continue;
    }
    seen.set(e.event_id,e);
    const previous=current.get(e.device_id),time=Date.parse(e.observed_at);
    if (e.device_id===GRID_ID) {
      if (previous && e.observed_at<=previous.last_observed_at) continue;
      const continuous=previous && previous.last_known_state!=='UNKNOWN' && time-Date.parse(previous.last_observed_at)<=90_000;
      e.kind=!continuous?'startup':previous.last_known_state===e.state?'heartbeat':'transition';
    }
    if (e.state!=='UNKNOWN') events.push([e.event_id,e.device_id,e.kind,e.state,e.observed_at,received,e.battery_percent,e.plugged]);
    if(previous&&time<Date.parse(previous.last_observed_at))continue;
    const fresh=now-time<=15*60_000 && !(e.device_id===GRID_ID && e.state==='UNKNOWN');
    const next={device_id:e.device_id,last_known_state:e.state,last_observed_at:e.observed_at,last_received_at:received,stale_notified:fresh?0:(previous?.stale_notified??0)};
    next.disputed=disputed.has(e.device_id+':'+e.observed_at) ||
      (previous?.last_observed_at===e.observed_at && (previous.disputed||previous.last_known_state!==e.state));
    current.set(e.device_id,next);changed.set(e.device_id,next);

    if((!selectedDevice(env)||e.device_id===selectedDevice(env))&&e.state!=='UNKNOWN'&&e.kind==='transition'&&previous&&previous.last_known_state!==e.state&&time>Date.parse(previous.last_observed_at)&&!previous.disputed&&!next.disputed&&now-time<5*60_000&&time-Date.parse(previous.last_observed_at)<=15*60_000) {
      const due=new Date(Math.max(now,time)).toISOString();
      notices.push([`power:${e.event_id}`,powerText(e.state),due,'power',new Date(time+300_000).toISOString()]);
    }
  }
  const writes=inserts(env,'events',['event_id','device_id','kind','state','observed_at','received_at','battery_percent','plugged'],events,'ON CONFLICT(event_id) DO NOTHING');
  if (!events.length&&!changed.size&&!conflicts.length) return;
  writes.push(...inserts(env,'grid_conflicts',['event_id'],conflicts,'ON CONFLICT(event_id) DO NOTHING'));
  const snapshot=devices.map(id=>[id,initial.get(id)?.last_observed_at??null,initial.get(id)?.last_known_state??null,initial.get(id)?.disputed??0]);
  // D1 serializes a batch. Compare every cursor and newly claimed UUID here,
  // not only inside the notification INSERT: all writes win or all retry.
  writes.unshift(env.DB.prepare(`INSERT INTO ingest_guard(mismatch)
    SELECT 1 WHERE EXISTS (
      SELECT 1 FROM json_each(?) s LEFT JOIN device_state d ON d.device_id=json_extract(s.value,'$[0]')
      WHERE d.last_observed_at IS NOT json_extract(s.value,'$[1]')
        OR d.last_known_state IS NOT json_extract(s.value,'$[2]')
        OR EXISTS(SELECT 1 FROM events e WHERE e.device_id=d.device_id AND e.observed_at=d.last_observed_at
          AND e.state<>d.last_known_state) <> json_extract(s.value,'$[3]'))
      OR EXISTS(SELECT 1 FROM events WHERE event_id IN (SELECT value FROM json_each(?)))`)
    .bind(JSON.stringify(snapshot),JSON.stringify(events.map(row=>row[0]))));
  writes.push(...inserts(env,'notification_log',['notification_key','text','created_at','category','expires_at'],notices,'ON CONFLICT(notification_key) DO NOTHING'));
  const keys=notices.map(n=>n[0]);
  for(let i=0;i<keys.length;i+=90) {
    const chunk=keys.slice(i,i+90);
    writes.push(env.DB.prepare(`INSERT OR IGNORE INTO push_delivery(notification_key,session_hash,next_attempt_at)
      SELECT n.notification_key,v.session_hash,n.created_at FROM notification_log n CROSS JOIN viewer_sessions v
      WHERE n.notification_key IN (${chunk.map(()=>'?')}) AND v.revoked_at IS NULL AND v.expires_at>? AND v.push_token IS NOT NULL`).bind(...chunk,received));
  }
  writes.push(...inserts(env,'device_state',['device_id','last_known_state','last_observed_at','last_received_at','stale_notified'],[...changed.values()].map(d=>[d.device_id,d.last_known_state,d.last_observed_at,d.last_received_at,d.stale_notified]),
    'ON CONFLICT(device_id) DO UPDATE SET last_known_state=excluded.last_known_state,last_observed_at=excluded.last_observed_at,last_received_at=excluded.last_received_at,stale_notified=excluded.stale_notified WHERE excluded.last_observed_at>=device_state.last_observed_at'));
  if(writes.length)await env.DB.batch(writes);
  if([...changed.values()].some(d=>d.last_known_state==='POWER_ON'&&(!selectedDevice(env)||d.device_id===selectedDevice(env))))await cancelRestoredReminders(env);
  if(changed.size)await cancelInvalidPlanned(env);
}
