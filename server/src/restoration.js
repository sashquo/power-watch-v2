import {gridPrimary, GRID_ID, GRID_TTL} from './grid.js';
import {activeDevices,currentSensorState} from './notification-policy.js';

// A heartbeat/startup reports a state; only a corroborated transition proves restoration.
export async function confirmedRestorationAt(env,device,currentState,now=Date.now(),reading=null) {
  const grid=gridPrimary(env);
  if(currentState!=='POWER_ON'||grid!==(device===GRID_ID))return null;
  if(grid) {
    reading??=(await activeDevices(env))[0];
    if(await currentSensorState(env,reading,now)!=='POWER_ON')return null;
  }
  // A post-disconnect startup supersedes any pre-disconnect transition.
  const kind=grid?"kind IN ('transition','startup')":"kind='transition'";
  const on=await env.DB.prepare(`SELECT * FROM events WHERE device_id=? AND ${kind} AND observed_at<=? ORDER BY observed_at DESC,event_id DESC LIMIT 1`)
    .bind(device,grid?reading.last_observed_at:new Date(now).toISOString()).first();
  if(on?.kind!=='transition'||on.state!=='POWER_ON')return null;
  const previous=await env.DB.prepare('SELECT * FROM events WHERE device_id=? AND observed_at<? ORDER BY observed_at DESC,event_id DESC LIMIT 1').bind(device,on.observed_at).first();
  const conflict=await env.DB.prepare("SELECT event_id FROM events WHERE device_id=? AND observed_at=? AND state='POWER_OFF' LIMIT 1").bind(device,on.observed_at).first();
  return !conflict&&previous?.state==='POWER_OFF'&&Date.parse(on.observed_at)-Date.parse(previous.observed_at)<=(grid?GRID_TTL*1000:15*60000)?on.observed_at:null;
}
// The schedule belongs to the verified default address. Other groups/sensors are not guessed.
export async function restoration(env,group,window,now=Date.now()) {
  if(env.YASNO_MAPPING_VERIFIED!=='true'||group!==env.YASNO_GROUP)return null;
  const devices=await activeDevices(env);
  if(devices.length!==1||devices[0].last_known_state!=='POWER_ON')return null;
  const at=await confirmedRestorationAt(env,devices[0].device_id,devices[0].last_known_state,now,devices[0]);
  return at&&Date.parse(at)>=Date.parse(window.start_utc)&&Date.parse(at)<Date.parse(window.end_utc)?at:null;
}
export async function cancelRestoredReminders(env) {
  const pending=(await env.DB.prepare("SELECT notification_key,context_json FROM notification_log WHERE category='planned_end' AND canceled_at IS NULL AND expires_at>? AND context_json IS NOT NULL").bind(new Date().toISOString()).all()).results;
  for(const n of pending){let c;try{c=JSON.parse(n.context_json);}catch{continue;}
    if(await restoration(env,c.group,c))await env.DB.prepare('UPDATE notification_log SET canceled_at=? WHERE notification_key=? AND canceled_at IS NULL').bind(new Date().toISOString(),n.notification_key).run();
  }
}
