import {relevantChanges} from './change-math.js';
import {kyivDate} from './schedule.js';
export function when(at,now=Date.now()) {
  if(!Number.isFinite(Date.parse(at)))return '—';
  const date=kyivDate(at),today=kyivDate(new Date(now).toISOString());
  const tomorrow=new Date(Date.parse(today)+86400000).toISOString().slice(0,10);
  const clock=new Intl.DateTimeFormat('uk-UA',{timeZone:'Europe/Kyiv',hour:'2-digit',minute:'2-digit',hourCycle:'h23'}).format(new Date(at));
  return (date===today?'':date===tomorrow?'завтра ':date.slice(8)+'.'+date.slice(5,7)+' ')+clock;
}
export const atTime=(at,now)=>{const value=when(at,now);const i=value.lastIndexOf(' ');return i<0?'о '+value:value.slice(0,i)+' о '+value.slice(i+1);};
const duration=n=>Number.isInteger(n/60)?`${Math.abs(n/60)} год`:`${Math.floor(Math.abs(n)/60)?Math.floor(Math.abs(n)/60)+' год ':''}${Math.abs(n)%60} хв`;
export function smartChange(diff,threshold=10,now=Date.now()) {
  const changes=relevantChanges(diff,threshold,now).filter(c=>['shift','added','removed','split','merged','restructured'].includes(c.type));
  const c=changes[0];if(!c)return null;
  const a=c.after[0],b=c.before[0];let title,body='';
  if(c.type==='shift'){
    if(c.start_delta_minutes&&c.end_delta_minutes){const delta=c.duration_delta_minutes;title=delta?`${delta<0?'🟢':'🔄'} Без світла ${delta<0?'−':'+'}${duration(delta)}`:`🔄 Вимкнуть ${atTime(a.start_utc,now)}`;body=`${when(a.start_utc,now)}–${when(a.end_utc,now)}`;}
    else if(c.end_delta_minutes){title=`${c.end_delta_minutes<0?'🟢':'🟠'} Повернення ${atTime(a.end_utc,now)}`;body=`Бул${atTime(b.end_utc,now)}`;}
    else {title=`🔴 Вимкнуть ${atTime(a.start_utc,now)}`;body=`Бул${atTime(b.start_utc,now)}`;}
  } else if(c.type==='removed'){title='🟢 Відключення скасовано';body=`Бул${atTime(b.start_utc,now)}–${when(b.end_utc,now)}`;}
  else if(c.type==='added'){title=`🔴 Вимкнуть ${atTime(a.start_utc,now)}`;body=`Д${atTime(a.end_utc,now)}`;}
  else {title='🔄 Нові години відключень';body=a?`${when(a.start_utc,now)}–${when(a.end_utc,now)}`:'';}
  const at=Math.min(...[...c.before,...c.after].filter(w=>Date.parse(w.end_utc)>now).map(w=>Math.max(now,Date.parse(w.start_utc))));
  return {title,body,urgent:at<=now+60*60000,date:c.date_local};
}
