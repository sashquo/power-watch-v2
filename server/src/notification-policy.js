export async function sensorState(env,group,now=Date.now()) {
  if(env.YASNO_MAPPING_VERIFIED!=='true'||group!==env.YASNO_GROUP)return null;
  const devices=(await env.DB.prepare('SELECT * FROM device_state LIMIT 2').all()).results;
  if(devices.length!==1)return null;
  return currentSensorState(env,devices[0],now);
}
export async function currentSensorState(env,d,now=Date.now()) {
  const age=now-Date.parse(d.last_observed_at);
  if(!Number.isFinite(age)||age<0||age>15*60000)return null;
  const conflict=await env.DB.prepare('SELECT event_id FROM events WHERE device_id=? AND observed_at=? AND state<>? LIMIT 1').bind(d.device_id,d.last_observed_at,d.last_known_state).first();
  return conflict?null:d.last_known_state;
}
export async function plannedAllowed(env,category,c,now=Date.now()) {
  if(!c||!['planned_start','planned_end'].includes(category))return false;
  const start=Date.parse(c.start_utc),end=Date.parse(c.end_utc),isStart=category==='planned_start';
  if(!Number.isFinite(start)||!Number.isFinite(end)||end<=start||(isStart?start:end)<=now)return false;
  if(await sensorState(env,c.group,now)!==(isStart?'POWER_ON':'POWER_OFF'))return false;
  const meta=await env.DB.prepare('SELECT * FROM schedule_meta WHERE singleton=1').first();
  if(!meta||meta.group_id!==c.group||meta.last_error||now-Date.parse(meta.fetched_at)<0||now-Date.parse(meta.fetched_at)>=30*60000)return false;
  // Adjacent source slots form a single outage; match the same union as reminder generation.
  const slots=(await env.DB.prepare("SELECT start_utc,end_utc FROM schedule_slots WHERE status='ScheduleApplies' ORDER BY start_utc").all()).results;
  const merged=[];for(const w of slots){const p=merged.at(-1);if(p&&Date.parse(w.start_utc)<=Date.parse(p.end_utc))p.end_utc=Date.parse(w.end_utc)>Date.parse(p.end_utc)?w.end_utc:p.end_utc;else merged.push({...w});}
  return merged.some(w=>Date.parse(w.start_utc)===start&&Date.parse(w.end_utc)===end);
}
export async function deliveryAllowed(env,p,event,now=Date.now()) {
  if(p.category.startsWith('planned')){let c;try{c=JSON.parse(p.context_json)}catch{}return plannedAllowed(env,p.category,c,now);}
  if(p.category==='sensor')return p.notification_key.startsWith('stale:')&&!(await env.DB.prepare('SELECT device_id FROM device_state WHERE stale_notified=0 AND last_observed_at>? LIMIT 1').bind(new Date(now-15*60000).toISOString()).first());
  if(p.category==='schedule'){let c;try{c=JSON.parse(p.context_json)}catch{};if(c?.change_id){const latest=await env.DB.prepare('SELECT id FROM group_revisions WHERE group_id=? ORDER BY fetched_at DESC,rowid DESC LIMIT 1').bind(c.group).first();return latest?.id===c.change_id;}}
  if(p.category!=='power')return true;
  if(!event||event.kind!=='transition'||now-Date.parse(event.observed_at)<0||now-Date.parse(event.observed_at)>=5*60000)return false;
  const d=await env.DB.prepare('SELECT * FROM device_state WHERE device_id=?').bind(event.device_id).first();
  if(!d||d.last_known_state!==event.state||now<Date.parse(d.last_observed_at)||now-Date.parse(d.last_observed_at)>15*60000||Date.parse(d.last_observed_at)<Date.parse(event.observed_at))return false;
  const opposite=await env.DB.prepare('SELECT event_id FROM events WHERE device_id=? AND observed_at>=? AND state<>? LIMIT 1').bind(event.device_id,event.observed_at,event.state).first();
  return !opposite;
}
export async function cancelInvalidPlanned(env) {
  const now=new Date().toISOString(),rows=(await env.DB.prepare("SELECT * FROM notification_log WHERE category IN ('planned_start','planned_end') AND canceled_at IS NULL AND expires_at>?").bind(now).all()).results;
  for(const p of rows)if(!await deliveryAllowed(env,p,null))await env.DB.prepare('UPDATE notification_log SET canceled_at=? WHERE notification_key=? AND canceled_at IS NULL').bind(now,p.notification_key).run();
}
