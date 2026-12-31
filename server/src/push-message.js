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
  let title='🔄 Графік змінено',body='';
  if(event) {
    title=event.state==='POWER_ON'?'🟢 Світло є':'🔴 Світла немає';
    body=p.actual_info??'';
  } else if(planned) {
    const start=p.category==='planned_start';
    title=(start?'🔴 Вимкнуть ':'🟢 Увімкнуть ')+atTime(start?context?.start_utc:context?.end_utc,now);
    if(start&&context?.end_utc)body='До '+when(context.end_utc,now);
  } else if(p.category==='sensor') {
    title=p.notification_key.startsWith('stale:ecoflow-usb:ac:')?'📡 Немає даних про мережу':
      p.notification_key.startsWith('stale:ecoflow-usb:')?'📡 Немає даних EcoFlow':'📡 Немає даних Sensor';
  } else if(p.category==='test') {
    title='🔔 Тест push';
    body='Тестове сповіщення';
  } else if(p.category==='schedule'&&context?.diff) {
    const smart=smartChange(context.diff,prefs.schedule_threshold_minutes,now);
    if(smart)({title,body}=smart);
    else body=p.text;
  }
  const expires=event?new Date(Math.min(Date.parse(p.expires_at??new Date(now+60000).toISOString()),now+60000)).toISOString():p.expires_at??new Date(now+300000).toISOString();
  const data={event_id:p.notification_key,dedupe_id:identity,title,body,expires_at:expires,
    screen:planned||p.category==='schedule'?'forecast':'today',date:p.notification_key.match(/\d{4}-\d{2}-\d{2}/)?.[0]??kyivDate(new Date(now).toISOString())};
  if(context?.change_id)data.change_id=context.grouped?'grouped-'+context.change_id:context.change_id;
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
