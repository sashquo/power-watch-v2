import {mergeIntervals} from './schedule.js';
const ms=s=>Date.parse(s),duration=(a,b)=>Math.max(0,b-a)/60000;
export function comparePlan(events,segments,slots,now=Date.now(),basis='current') {
  const rows=[...events].filter(e=>ms(e.observed_at)<=now).sort((a,b)=>a.observed_at.localeCompare(b.observed_at)||a.event_id.localeCompare(b.event_id));
  const boundary=(at,state)=>{
    const matches=rows.filter(e=>ms(e.observed_at)===ms(at));
    if(matches.some(e=>e.state!==state))return null;
    const e=matches.find(e=>e.kind==='transition'&&e.state===state);if(!e)return null;
    const p=rows.filter(r=>ms(r.observed_at)<ms(at)).at(-1);
    return p&&p.state!==state&&ms(at)-ms(p.observed_at)<=15*60000?e.observed_at:null;
  };
  const plans=mergeIntervals(slots.filter(s=>s.status==='ScheduleApplies'));
  const episodes=segments.filter(s=>s.state==='POWER_OFF'&&ms(s.start)<now).map((s,i)=>{
    const off=boundary(s.start,'POWER_OFF'),on=boundary(s.end,'POWER_ON');
    return {id:`off-${i}`,observed_start:s.start,observed_end:s.end,off_at:off,on_at:on,measured_minutes:duration(ms(s.start),Math.min(ms(s.end),now)),complete:!!off&&!!on};
  });
  const overlaps=(e,p)=>ms(e.observed_start)<ms(p.end_utc)&&ms(e.observed_end)>ms(p.start_utc);
  let powered=0;
  const windows=plans.map(p=>{
    const a=ms(p.start_utc),b=ms(p.end_utc),matched=episodes.filter(e=>overlaps(e,p));
    const unique=matched.length===1&&plans.filter(q=>overlaps(matched[0],q)).length===1;
    const e=unique?matched[0]:null;
    let observed=0;
    for(const s of segments)if(s.state!=='UNKNOWN'){
      const n=duration(Math.max(a,ms(s.start)),Math.min(b,ms(s.end),now));observed+=n;if(s.state==='POWER_ON')powered+=n;
    }
    return {id:p.id,planned_start:p.start_utc,planned_end:p.end_utc,actual_start:e?.off_at??null,actual_end:e?.on_at??null,
      measured_minutes:matched.length?matched.reduce((n,e)=>n+e.measured_minutes,0):observed>0?0:null,
      start_delta_minutes:e?.off_at?(ms(e.off_at)-a)/60000:null,end_delta_minutes:e?.on_at?(ms(e.on_at)-b)/60000:null,
      duration_delta_minutes:e?.complete?e.measured_minutes-duration(a,b):null,episode_ids:matched.map(e=>e.id),
      status:now<a?'pending':e?.complete?'complete':matched.length?'partial':now>=b&&observed>=duration(a,b)?'no_outage':observed===0?'unobserved':'partial'};
  });
  let outside=0;
  for(const e of episodes){let covered=0;for(const p of plans)covered+=duration(Math.max(ms(e.observed_start),ms(p.start_utc)),Math.min(ms(e.observed_end),ms(p.end_utc),now));outside+=Math.max(0,e.measured_minutes-covered);}
  return {basis,windows,episodes,outside_minutes:basis==='none'?null:outside,powered_during_plan_minutes:basis==='none'?null:powered};
}
