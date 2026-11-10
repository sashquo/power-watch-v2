import {mergeIntervals,kyivDate} from './schedule.js';
const exact=s=>['ScheduleApplies','NoOutages'].includes(s);
const minutes=w=>(Date.parse(w.end_utc)-Date.parse(w.start_utc))/60000;
export function canonicalPlan(plan) {
  return (plan?.days??[]).map(d=>({date_local:d.date_local,status:d.status,
    slots:exact(d.status)?mergeIntervals((plan.slots??[]).filter(s=>s.date_local===d.date_local&&s.status==='ScheduleApplies')).map(s=>({start_utc:new Date(s.start_utc).toISOString(),end_utc:new Date(s.end_utc).toISOString()})):[]
  })).sort((a,b)=>a.date_local.localeCompare(b.date_local));
}
export function subtractIntervals(a,b) {
  const result=[];
  for(const w of a){let cursor=Date.parse(w.start_utc);const end=Date.parse(w.end_utc);
    for(const v of b){const x=Date.parse(v.start_utc),y=Date.parse(v.end_utc);if(y<=cursor||x>=end)continue;if(x>cursor)result.push({start_utc:new Date(cursor).toISOString(),end_utc:new Date(Math.min(x,end)).toISOString()});cursor=Math.max(cursor,y);if(cursor>=end)break;}
    if(cursor<end)result.push({start_utc:new Date(cursor).toISOString(),end_utc:new Date(end).toISOString()});
  }return result;
}
const overlap=(a,b)=>Date.parse(a.start_utc)<Date.parse(b.end_utc)&&Date.parse(b.start_utc)<Date.parse(a.end_utc);
function components(old,next) {
  const result=[],seenOld=new Set(),seenNew=new Set();
  for(let seed=0;seed<old.length;seed++){
    if(seenOld.has(seed))continue;const oi=new Set([seed]),ni=new Set();let changed=true;
    while(changed){changed=false;for(let j=0;j<next.length;j++)if(!ni.has(j)&&[...oi].some(i=>overlap(old[i],next[j]))){ni.add(j);changed=true;}
      for(let i=0;i<old.length;i++)if(!oi.has(i)&&[...ni].some(j=>overlap(old[i],next[j]))){oi.add(i);changed=true;}}
    oi.forEach(i=>seenOld.add(i));ni.forEach(j=>seenNew.add(j));
    const before=[...oi].map(i=>old[i]),after=[...ni].map(i=>next[i]);
    if(JSON.stringify(before)===JSON.stringify(after))continue;
    const type=!after.length?'removed':before.length===1&&after.length===1?'shift':before.length===1?'split':after.length===1?'merged':'restructured';
    const item={type,before,after};
    if(type==='shift'){item.start_delta_minutes=(Date.parse(after[0].start_utc)-Date.parse(before[0].start_utc))/60000;item.end_delta_minutes=(Date.parse(after[0].end_utc)-Date.parse(before[0].end_utc))/60000;item.duration_delta_minutes=minutes(after[0])-minutes(before[0]);}
    result.push(item);
  }
  next.forEach((w,j)=>{if(!seenNew.has(j))result.push({type:'added',before:[],after:[w]});});return result;
}
export function compareVersions(before,after) {
  if(!before)return [];
  const old=canonicalPlan(before),next=canonicalPlan(after),result=[];
  for(const n of next){const p=old.find(d=>d.date_local===n.date_local);
    // A rolling unpublished horizon and disappearance of yesterday are not outages.
    if(!p&&!exact(n.status))continue;
    if(p&&JSON.stringify(p)===JSON.stringify(n))continue;
    const comparable=!!p&&exact(p.status)&&exact(n.status);
    const changes=comparable?components(p.slots,n.slots):[{type:exact(n.status)?'published':'status',before:p?.slots??[],after:n.slots}];
    if(!changes.length)continue;
    result.push({date_local:n.date_local,before:p??null,after:n,comparable,changes,
      added_off:comparable?subtractIntervals(n.slots,p.slots):[],removed_off:comparable?subtractIntervals(p.slots,n.slots):[],
      old_minutes:p&&exact(p.status)?p.slots.reduce((v,w)=>v+minutes(w),0):null,new_minutes:exact(n.status)?n.slots.reduce((v,w)=>v+minutes(w),0):null,
      delta_minutes:comparable?n.slots.reduce((v,w)=>v+minutes(w),0)-p.slots.reduce((v,w)=>v+minutes(w),0):null});
  }return result;
}
export const substantive=(c,threshold=10)=>c.type!=='shift'||Math.max(Math.abs(c.start_delta_minutes),Math.abs(c.end_delta_minutes),Math.abs(c.duration_delta_minutes))>=threshold;
export function relevantChanges(diff,threshold=10,now=Date.now()) {
  const today=kyivDate(new Date(now).toISOString());
  return diff.flatMap(day=>day.changes.filter(c=>{
    const hasFuture=[...c.before,...c.after].some(w=>Date.parse(w.end_utc)>now);
    const currentStatus=c.type==='status'&&day.date_local>=today;
    const noOutagesPublished=c.type==='published'&&c.after.length===0&&day.date_local>=today;
    if(!hasFuture&&!currentStatus&&!noOutagesPublished)return false;
    return substantive(c,threshold);
  }).map(c=>({...c,date_local:day.date_local}))).sort((a,b)=>{
    const at=c=>Math.min(...[...c.before,...c.after].filter(w=>Date.parse(w.end_utc)>now).map(w=>Math.max(now,Date.parse(w.start_utc))),Infinity);
    return at(a)-at(b)||a.date_local.localeCompare(b.date_local);
  });
}
const clock=at=>new Intl.DateTimeFormat('uk-UA',{timeZone:'Europe/Kyiv',hour:'2-digit',minute:'2-digit',hourCycle:'h23'}).format(new Date(at));
const range=w=>`${clock(w.start_utc)}–${clock(w.end_utc)}`;
export function changeText(diff,threshold=10,now=Date.now()) {
  const c=relevantChanges(diff,threshold,now)[0];if(!c)return null;
  if(c.type==='shift')return c.start_delta_minutes?'Відключення '+clock(c.before[0].start_utc)+' → '+clock(c.after[0].start_utc):'Повернення '+clock(c.before[0].end_utc)+' → '+clock(c.after[0].end_utc);
  if(c.type==='added')return 'Відключення '+range(c.after[0]);
  if(c.type==='removed')return 'Скасовано '+range(c.before[0]);
  if(c.type==='published')return c.after.length?'Відключення '+range(c.after[0]):'Планових відключень немає';
  if(c.type==='status')return 'Точних годин немає';
  return c.after.length?'Новий час '+range(c.after[0]):'Вікна змінено';
}

