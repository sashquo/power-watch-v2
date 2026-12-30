import {kyivDate,mergeIntervals} from './schedule.js';
import {activeDevices,currentSensorState} from './notification-policy.js';

const clock=value=>new Intl.DateTimeFormat('uk-UA',{timeZone:'Europe/Kyiv',hour:'2-digit',minute:'2-digit',hourCycle:'h23'}).format(new Date(value));
function when(at,now) {
  const date=kyivDate(at),today=kyivDate(new Date(now).toISOString());
  const tomorrow=new Date(Date.parse(today)+86400000).toISOString().slice(0,10);
  return date===today?'о '+clock(at):date===tomorrow?'завтра о '+clock(at):date.slice(8)+'.'+date.slice(5,7)+' о '+clock(at);
}
export async function actualContext(env,event,selection=null,now=Date.now()) {
  const on=event.state==='POWER_ON',unknown='';
  const group=selection??env.YASNO_GROUP;
  if(env.YASNO_MAPPING_VERIFIED!=='true'||group!==env.YASNO_GROUP)return unknown;
  const devices=await activeDevices(env);
  if(devices.length!==1||devices[0].device_id!==event.device_id||await currentSensorState(env,devices[0],now)!==event.state)return unknown;
  const meta=await env.DB.prepare('SELECT * FROM schedule_meta WHERE singleton=1').first();
  const age=now-Date.parse(meta?.fetched_at);
  if(!meta||meta.group_id!==group||meta.last_error||!Number.isFinite(age)||age<0||age>=30*60000)return unknown;
  const days=(await env.DB.prepare('SELECT date_local,status FROM schedule_days ORDER BY date_local').all()).results;
  const known=new Set(days.filter(d=>['ScheduleApplies','NoOutages'].includes(d.status)).map(d=>d.date_local));
  const slots=(await env.DB.prepare("SELECT * FROM schedule_slots WHERE status='ScheduleApplies' ORDER BY start_utc").all()).results.filter(s=>known.has(s.date_local));
  const windows=mergeIntervals(slots);
  const window=on?windows.find(w=>Date.parse(w.start_utc)>now):windows.find(w=>Date.parse(w.start_utc)<=now&&Date.parse(w.end_utc)>now);
  if(window) {
    if(on){const last=kyivDate(window.start_utc);let d=kyivDate(new Date(now).toISOString());while(d<=last){if(!known.has(d))return unknown;d=new Date(Date.parse(d)+86400000).toISOString().slice(0,10);}}
    return on?'Вимкнуть '+when(window.start_utc,now):'За планом до '+when(window.end_utc,now).replace(/^о /,'').replace('завтра о ','завтра ');
  }
  const today=kyivDate(new Date(now).toISOString());
  return unknown;
}
