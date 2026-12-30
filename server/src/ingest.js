import {gridPrimary,GRID_ID} from './grid.js';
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
  await persistEvents(batch,env);
  return json({accepted:body.events.length});
}

// Trusted in-process producers share the same idempotent event and push transaction.
// UNKNOWN advances the cursor without inventing an ON/OFF event.
export async function persistEvents(batch, env, now=Date.now()) {
  const ids=[...new Set(batch.map(e=>e.event_id))],devices=[...new Set(batch.map(e=>e.device_id))];
  const [existing,states]=await Promise.all([
    env.DB.prepare(`SELECT event_id FROM events WHERE event_id IN (${ids.map(()=>'?')})`).bind(...ids).all(),
    env.DB.prepare(`SELECT * FROM device_state WHERE device_id IN (${devices.map(()=>'?')})`).bind(...devices).all()
  ]);
  const seen=new Set(existing.results.map(e=>e.event_id)),initial=new Map(states.results.map(d=>[d.device_id,d]));
  const current=new Map(initial),changed=new Map(),events=[],notices=[];
  const received=new Date(now).toISOString(),expires=new Date(now+5*60_000).toISOString();
  const notice=(key,text,category,device)=>notices.push([key,text,received,category,expires,device,initial.get(device)?.last_observed_at??null]);
  for(const e of batch) {
    if(seen.has(e.event_id))continue;seen.add(e.event_id);
    const previous=current.get(e.device_id),time=Date.parse(e.observed_at);
    if (e.device_id===GRID_ID) {
      if (previous && e.observed_at<=previous.last_observed_at) continue;
      const continuous=previous && previous.last_known_state!=='UNKNOWN' && time-Date.parse(previous.last_observed_at)<=90_000;
      e.kind=!continuous?'startup':previous.last_known_state===e.state?'heartbeat':'transition';
    }
    if (e.state!=='UNKNOWN') events.push([e.event_id,e.device_id,e.kind,e.state,e.observed_at,received,e.battery_percent,e.plugged]);
    if(previous&&time<Date.parse(previous.last_observed_at))continue;
    const fresh=now-time<=15*60_000;
    const next={device_id:e.device_id,last_known_state:e.state,last_observed_at:e.observed_at,last_received_at:received,stale_notified:fresh?0:(previous?.stale_notified??0)};
    current.set(e.device_id,next);changed.set(e.device_id,next);

    if(e.state!=='UNKNOWN'&&e.kind==='transition'&&previous&&previous.last_known_state!==e.state&&time>Date.parse(previous.last_observed_at)&&time<=now&&now-time<5*60_000&&time-Date.parse(previous.last_observed_at)<15*60_000) {
      notice(`power:${e.event_id}`,powerText(e.state),'power',e.device_id);
    }
  }
  const writes=inserts(env,'events',['event_id','device_id','kind','state','observed_at','received_at','battery_percent','plugged'],events,'ON CONFLICT(event_id) DO NOTHING');
  // Queue alerts before state updates, conditional on the state read above still being current.
  // The whole batch commits atomically; retries cannot lose an event's notification.
  for(let i=0;i<notices.length;i+=14) {
    const chunk=notices.slice(i,i+14);
    writes.push(env.DB.prepare(`INSERT OR IGNORE INTO notification_log(notification_key,text,created_at,category,expires_at)
      ${chunk.map(()=>`SELECT ?,?,?,?,? WHERE (SELECT last_observed_at FROM device_state WHERE device_id=?) IS ?`).join(' UNION ALL ')}`).bind(...chunk.flat()));
  }
  const keys=notices.map(n=>n[0]);
  for(let i=0;i<keys.length;i+=90) {
    const chunk=keys.slice(i,i+90);
    writes.push(env.DB.prepare(`INSERT OR IGNORE INTO push_delivery(notification_key,session_hash,next_attempt_at)
      SELECT n.notification_key,v.session_hash,? FROM notification_log n CROSS JOIN viewer_sessions v
      WHERE n.notification_key IN (${chunk.map(()=>'?')}) AND v.revoked_at IS NULL AND v.expires_at>? AND v.push_token IS NOT NULL`).bind(received,...chunk,received));
  }
  writes.push(...inserts(env,'device_state',['device_id','last_known_state','last_observed_at','last_received_at','stale_notified'],[...changed.values()].map(d=>[d.device_id,d.last_known_state,d.last_observed_at,d.last_received_at,d.stale_notified]),
    'ON CONFLICT(device_id) DO UPDATE SET last_known_state=excluded.last_known_state,last_observed_at=excluded.last_observed_at,last_received_at=excluded.last_received_at,stale_notified=excluded.stale_notified WHERE excluded.last_observed_at>=device_state.last_observed_at'));
  if(writes.length)await env.DB.batch(writes);
  if([...changed.values()].some(d=>d.last_known_state==='POWER_ON'))await cancelRestoredReminders(env);
  if(changed.size)await cancelInvalidPlanned(env);
}
