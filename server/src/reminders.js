import {mergeIntervals,kyivDate} from './schedule.js';
const clock=value=>new Intl.DateTimeFormat('uk-UA',{timeZone:'Europe/Kyiv',hour:'2-digit',minute:'2-digit',hourCycle:'h23'}).format(new Date(value));
export function reminderText(slot,kind) {return `${kind.includes('start')?'Вимкнуть':'Увімкнуть'} о ${clock(kind.includes('start')?slot.start_utc:slot.end_utc)}`;}

// UTC boundaries, not local clock subtraction: the same rules work across DST.
export function plannedReminders(slots,now=Date.now()) {
  const output=[];
  for(const slot of mergeIntervals(slots.filter(s=>s.status==='ScheduleApplies'))) {
    for(const [field,category,kind,emoji,verb] of [
      ['start_utc','planned_start','start','🕯','вимкнути'],
      ['end_utc','planned_end','end','⚡','увімкнути']
    ]) {
      const at=Date.parse(slot[field]),delta=at-now;
      const date=kyivDate(new Date(at).toISOString());
      if(kind==='start'&&delta>59*60000&&delta<=60*60000)output.push({slot,category,date,kind:`hour-${kind}`,text:reminderText(slot,`hour-${kind}`,Math.ceil(delta/60000)),expires_at:new Date(Math.min(at,now+5*60000)).toISOString()});
      const minutes=Math.ceil(delta/60000);
      if(kind==='end'&&minutes>=5&&minutes<=15)output.push({slot,category,date,kind:'soon-end',text:reminderText(slot,'soon-end',minutes),expires_at:new Date(Math.min(at,now+5*60000)).toISOString()});
    }
  }
  return output;
}
