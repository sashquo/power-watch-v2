import {smartChange,when,atTime} from './smart-message.js';
import {kyivDate} from './schedule.js';

export function reminderId(context) {
  if(!context?.group||!context.kind||!['hour-start','hour-end','soon-end'].includes(context.kind))return null;
  const start=Date.parse(context.start_utc),end=Date.parse(context.end_utc);
  if(!Number.isFinite(start)||!Number.isFinite(end)||end<=start)return null;
  return `plan:${context.group}:${start}:${end}:${context.kind}`;
}
export function pushMessage(p,event,prefs,now=Date.now()) {
  let context=null;try{context=JSON.parse(p.context_json??'null');}catch{}
  const planned=p.category.startsWith('planned');
  const identity=planned?reminderId(context)??p.notification_key:p.notification_key;
  const clock=value=>Number.isFinite(Date.parse(value))?new Intl.DateTimeFormat('uk-UA',{timeZone:'Europe/Kyiv',hour:'2-digit',minute:'2-digit',hourCycle:'h23'}).format(new Date(value)):'—';
  let title=event?(event.state==='POWER_ON'?'🟢 Світло є':'🔴 Світла немає'):p.category==='test'?'🔔 Тест push':p.category==='planned_start'?'🔴 Вимкнуть о '+clock(context?.start_utc):p.category==='planned_end'?'🟢 Увімкнуть о '+clock(context?.end_utc):p.category==='sensor'?'📡 Немає даних Sensor':'🔄 Графік змінено';
  let body=event?(p.actual_info??''):planned?(p.category==='planned_start'&&context?.end_utc?'До '+when(context.end_utc,now):''):p.category==='schedule'?(context?.diff?p.text:''):p.category==='test'?'Тестове сповіщення':p.category==='sensor'?(p.notification_key.startsWith('stale:')?'Немає даних':'На зв’язку'):'';
  if(p.category==='sensor') {
    body='';
    if (p.notification_key.startsWith('stale:ecoflow-usb:')) title='📡 Немає даних EcoFlow';
  }
  const smart=p.category==='schedule'&&context?.diff?smartChange(context.diff,prefs.schedule_threshold_minutes,now):null;
  if(smart){title=smart.title;body=smart.body;}
  if(planned)title=(p.category==='planned_start'?'🔴 Вимкнуть ':'🟢 Увімкнуть ')+atTime(p.category==='planned_start'?context?.start_utc:context?.end_utc,now);
  const expires=event?new Date(Math.min(Date.parse(p.expires_at??new Date(now+60000).toISOString()),now+60000)).toISOString():p.expires_at??new Date(now+300000).toISOString();
  const data={event_id:p.notification_key,dedupe_id:identity,title,body,expires_at:expires,
    screen:planned||p.category==='schedule'?'forecast':'today',date:p.notification_key.match(/\d{4}-\d{2}-\d{2}/)?.[0]??kyivDate(new Date(now).toISOString())};
  if(context?.change_id)data.change_id=context.change_id;
  data.category=p.category;
  if(planned&&context)for(const key of ['group','start_utc','end_utc','kind'])data[key]=String(context[key]);
  const message={token:p.push_token,data,android:{priority:'HIGH',ttl:`${Math.max(0,Math.min(300,Math.floor((Date.parse(expires)-now)/1000)))}s`}};
  // Google Play/FCM renders visible messages in background without requiring our Activity.
  // New local schedulers handle planned messages in one durable deduplicated path.
  if(!planned||!prefs._local_scheduler) {
    message.notification={title,body};
    message.android.notification={channel_id:'power-events',icon:'ic_notification',color:'#9DB8D8',tag:identity,default_sound:true};
  }
  return {message};
}
