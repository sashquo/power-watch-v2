import {kyivDate,mergeIntervals} from './schedule.js';
import {gridPrimary, GRID_ID, GRID_TTL, selectedDevice} from './grid.js';

// A transition must have an unambiguous opposite predecessor and an unbroken
// chain to the latest observation. A subsequent startup resets the episode.
export async function confirmedTransitionAt(env,reading) {
  const {device_id:id,last_known_state:state,last_observed_at:until}=reading;
  const latest=await env.DB.prepare(`SELECT kind,state,observed_at FROM events WHERE device_id=?
    AND kind IN ('transition','startup') AND observed_at<=? ORDER BY observed_at DESC,event_id DESC LIMIT 1`).bind(id,until).first();
  if(latest?.kind!=='transition'||latest.state!==state)return null;
  const at=latest.observed_at;
  const previous=await env.DB.prepare(`SELECT observed_at,min(state) lo,max(state) hi,max(c.event_id) invalidated FROM events LEFT JOIN grid_conflicts c USING(event_id)
    WHERE device_id=? AND observed_at=(SELECT max(observed_at) FROM events WHERE device_id=? AND observed_at<?)`)
    .bind(id,id,at).first();
  const maxGap=gridPrimary(env)?90000:900000;
  if(!previous?.observed_at||previous.invalidated||previous.lo!==previous.hi||previous.lo===state||previous.lo==='UNKNOWN'||
      Date.parse(at)-Date.parse(previous.observed_at)>maxGap)return null;
  const invalid=await env.DB.prepare(`SELECT 1 FROM (
    SELECT kind,state,c.event_id AS invalidated,unixepoch(observed_at,'subsec')-lag(unixepoch(observed_at,'subsec')) OVER (ORDER BY observed_at) gap
    FROM events LEFT JOIN grid_conflicts c USING(event_id) WHERE device_id=? AND observed_at BETWEEN ? AND ?)
    WHERE invalidated IS NOT NULL OR state<>? OR kind='startup' OR gap>? LIMIT 1`).bind(id,at,until,state,maxGap/1000).first();
  return invalid?null:at;
}
// Historical rows remain in both tables after a source switch. Never fall back
// to a retired phone just because the AC reader is absent or offline.
export async function activeDevices(env,limit=2) {
  const chosen=selectedDevice(env);
  const op=chosen?'=':'<>';
  return (await env.DB.prepare(`SELECT * FROM device_state WHERE device_id${op}? ORDER BY device_id LIMIT ?`).bind(chosen??GRID_ID,limit).all()).results;
}

export async function sensorState(env,group,now=Date.now()) {
  if(env.YASNO_MAPPING_VERIFIED!=='true'||group!==env.YASNO_GROUP)return null;
  const devices=await activeDevices(env);
  if(devices.length!==1)return null;
  return currentSensorState(env,devices[0],now);
}
export async function currentSensorState(env,d,now=Date.now()) {
  if(!d||(selectedDevice(env)&&d.device_id!==selectedDevice(env))||gridPrimary(env)!==(d.device_id===GRID_ID)||!['POWER_ON','POWER_OFF'].includes(d.last_known_state))return null;
  const age=now-Date.parse(d.last_observed_at);
  if(!Number.isFinite(age)||age<0||age>(gridPrimary(env)?GRID_TTL*1000:15*60000))return null;
  const conflict=await env.DB.prepare('SELECT event_id FROM events WHERE device_id=? AND observed_at=? AND state<>? LIMIT 1').bind(d.device_id,d.last_observed_at,d.last_known_state).first();
  return conflict?null:d.last_known_state;
}
export async function plannedAllowed(env,category,c,now=Date.now()) {
  if(!c||!['planned_start','planned_end'].includes(category))return false;
  const start=Date.parse(c.start_utc),end=Date.parse(c.end_utc),isStart=category==='planned_start';
  if(!Number.isFinite(start)||!Number.isFinite(end)||end<=start||(!isStart&&start>now)||(isStart?start:end)<=now)return false;
  if(await sensorState(env,c.group,now)!==(isStart?'POWER_ON':'POWER_OFF'))return false;
  const meta=await env.DB.prepare('SELECT * FROM schedule_meta WHERE singleton=1').first();
  if(!meta||meta.group_id!==c.group||meta.last_error||now-Date.parse(meta.fetched_at)<0||now-Date.parse(meta.fetched_at)>=30*60000)return false;
  // Adjacent source slots form a single outage; match the same union as reminder generation.
  const date=kyivDate(isStart?c.start_utc:c.end_utc);
  const slots=(await env.DB.prepare(`SELECT start_utc,end_utc FROM schedule_slots
    WHERE status='ScheduleApplies' AND EXISTS(SELECT 1 FROM schedule_days
      WHERE date_local=? AND status IN ('ScheduleApplies','NoOutages')) ORDER BY start_utc`).bind(date).all()).results;
  return mergeIntervals(slots).some(w=>Date.parse(w.start_utc)===start&&Date.parse(w.end_utc)===end);
}
// A CDC-only packet advances the receive cursor, but cannot restart the
// AC watchdog. Key its warning to the last valid observation so repeated
// unknown samples neither enqueue duplicates nor invalidate pending retries.
export async function staleNoticeKey(env,d,now=Date.now()) {
  if (!d) return null;
  const primary=gridPrimary(env);
  if(primary && d.last_known_state==='UNKNOWN') {
    const last=await env.DB.prepare(`SELECT e.observed_at FROM events e
      WHERE e.device_id=? AND e.observed_at<=?
      AND NOT EXISTS (SELECT 1 FROM grid_conflicts c WHERE c.event_id=e.event_id)
      ORDER BY e.observed_at DESC LIMIT 1`).bind(GRID_ID,d.last_observed_at).first();
    if(last) return now-Date.parse(last.observed_at)>GRID_TTL*1000
      ? `stale:${GRID_ID}:ac:${last.observed_at}` : null;
  }
  return now-Date.parse(d.last_observed_at)>(primary?GRID_TTL:900)*1000
    ? `stale:${d.device_id}:${d.last_received_at}` : null;
}

export async function deliveryAllowed(env,p,event,now=Date.now()) {
  if(p.category.startsWith('planned')){let c;try{c=JSON.parse(p.context_json)}catch{}return plannedAllowed(env,p.category,c,now);}
  if(p.category==='sensor') {
    if(!p.notification_key.startsWith('stale:')||gridPrimary(env)!==p.notification_key.startsWith(`stale:${GRID_ID}:`))return false;
    if(selectedDevice(env)) {
      const [d]=await activeDevices(env);
      return p.notification_key===await staleNoticeKey(env,d,now);
    }
    return !(await env.DB.prepare('SELECT device_id FROM device_state WHERE device_id<>? AND stale_notified=0 AND last_observed_at>? LIMIT 1').bind(GRID_ID,new Date(now-15*60000).toISOString()).first());
  }
  if(p.category==='schedule'){
    let c;
    try { c=JSON.parse(p.context_json); } catch { return false; }
    if(c?.change_id) {
      const scoped=c.group!==env.YASNO_GROUP;
      const latest=await env.DB.prepare(`SELECT r.id,m.last_error,m.fetched_at AS checked,
        ${scoped?"json_type(m.payload,?)":"m.group_id"} AS mapping
        FROM group_revisions r JOIN ${scoped?'provider_cache':'schedule_meta'} m ON m.singleton=1
        WHERE r.group_id=? ORDER BY r.fetched_at DESC,r.rowid DESC LIMIT 1`)
        .bind(...(scoped?['$."'+c.group+'"']:[]),c.group).first();
      const age=now-Date.parse(latest?.checked);
      return latest?.id===c.change_id&&latest.mapping===(scoped?'object':c.group)&&!latest.last_error&&age>=0&&age<1800000;
    }
  }
  if(p.category!=='power')return true;
  if(!event||event.kind!=='transition'||gridPrimary(env)!==(event.device_id===GRID_ID))return false;
  const age=now-Date.parse(event.observed_at);
  if(!Number.isFinite(age)||age<0||age>=5*60000||(gridPrimary(env)&&age>GRID_TTL*1000))return false;
  const d=await env.DB.prepare('SELECT * FROM device_state WHERE device_id=?').bind(event.device_id).first();
  if(!d||await currentSensorState(env,d,now)!==event.state||Date.parse(d.last_observed_at)<Date.parse(event.observed_at))return false;
  return await confirmedTransitionAt(env,d)===event.observed_at;
}
export async function cancelInvalidPlanned(env) {
  const now=new Date().toISOString(),rows=(await env.DB.prepare("SELECT * FROM notification_log WHERE category IN ('planned_start','planned_end') AND canceled_at IS NULL AND expires_at>?").bind(now).all()).results;
  for(const p of rows)if(!await deliveryAllowed(env,p,null))await env.DB.prepare('UPDATE notification_log SET canceled_at=? WHERE notification_key=? AND canceled_at IS NULL').bind(now,p.notification_key).run();
}
