import {kyivDate,kyivMinuteToUtc} from './schedule.js';

export const providerName = source => source==='DTEK'?'ДТЕК Київські електромережі · індивідуальний план':source==='MANUAL'?'Підтверджений вручну план':'ДТЕК Київські електромережі · YASNO';
const invalid = () => new Error('provider_unavailable');
function inlineJson(html,name) {
  const pattern=new RegExp('\\bDisconSchedule\\.'+name+'\\s*=\\s*','g');
  const matches=[...html.matchAll(pattern)];
  if(matches.length!==1)throw invalid();
  const start=matches[0].index+matches[0][0].length;
  if(html[start]!=='{')throw invalid();
  let depth=0,string=false,escape=false;
  for(let i=start;i<html.length;i++) {
    const c=html[i];
    if(string){if(escape)escape=false;else if(c==='\\')escape=true;else if(c==='"')string=false;}
    else if(c==='"')string=true;
    else if(c==='{')depth++;
    else if(c==='}'&&!--depth)return JSON.parse(html.slice(start,i+1));
  }
  throw invalid();
}
function flag(html,name) {
  const values=[...html.matchAll(new RegExp('\\bDisconSchedule\\.'+name+'\\s*=\\s*(true|false)\\b','g'))];
  if(values.length!==1)throw invalid();
  return values[0][1]==='true';
}
function nextDate(date){return new Date(Date.parse(date)+86400000).toISOString().slice(0,10);}
function object(value){return value&&typeof value==='object'&&!Array.isArray(value);}

/** DTEK's "fact" is its published daily plan, NEVER a measured power state. */
export function parseDtekPage(html,now=Date.now()) {
  if(typeof html!=='string'||html.length>2_000_000)throw invalid();
  const published=flag(html,'showTableFact'),fact=inlineJson(html,'fact');
  if(!object(fact.data)||Object.keys(fact.data).length>7||!Number.isSafeInteger(fact.today))throw invalid();
  const today=kyivDate(new Date(now).toISOString()),tomorrow=nextDate(today);
  if(new Date(fact.today*1000).toISOString()!==kyivMinuteToUtc(today,0))throw invalid();
  const updated=/^(\d{2})\.(\d{2})\.(\d{4}) (\d{2}):(\d{2})$/.exec(fact.update??'');
  if(!updated||Number(updated[4])>23||Number(updated[5])>59)throw invalid();
  const updatedOn=kyivMinuteToUtc(`${updated[3]}-${updated[2]}-${updated[1]}`,Number(updated[4])*60+Number(updated[5]));
  if(Date.parse(updatedOn)>now+300000)throw invalid();
  const byDate=new Map(),groups=new Set();
  for(const [epoch,values] of Object.entries(fact.data)) {
    if(!/^\d{10}$/.test(epoch)||!object(values)||Object.keys(values).length>100)throw invalid();
    const instant=new Date(Number(epoch)*1000).toISOString(),date=kyivDate(instant);
    if(instant!==kyivMinuteToUtc(date,0)||byDate.has(date))throw invalid();
    byDate.set(date,values);
    for(const key of Object.keys(values)){if(!/^GPV\d{1,2}\.\d$/.test(key))throw invalid();groups.add(key.slice(3));}
  }
  if(!groups.size)throw invalid();
  const payload={};
  for(const group of groups) {
    const item={source:'DTEK',updatedOn};
    for(const [field,date] of [['today',today],['tomorrow',tomorrow]]) {
      const hours=byDate.get(date)?.['GPV'+group];
      const day={date,status:published?'WaitingForSchedule':'EmergencyShutdowns',slots:[]};
      if(published&&hours) {
        if(!object(hours)||Object.keys(hours).length!==24||!Array.from({length:24},(_,i)=>String(i+1)).every(h=>Object.hasOwn(hours,h)))throw invalid();
        const values=Object.values(hours);
        if(values.some(v=>!['yes','no','first','second','maybe','mfirst','msecond'].includes(v)))throw invalid();
        // An uncertain daily plan cannot support exact reminders or zero-outage claims.
        if(!values.some(v=>['maybe','mfirst','msecond'].includes(v))) {
          for(let hour=1;hour<=24;hour++) {
            const value=hours[hour],start=(hour-1)*60;
            if(value!=='yes') {
              const interval={start:start+(value==='second'?30:0),end:start+(value==='first'?30:60),type:'Definite'};
              const prior=day.slots.at(-1);
              if(prior?.end===interval.start)prior.end=interval.end;else day.slots.push(interval);
            }
          }
          day.status=day.slots.length?'ScheduleApplies':'NoOutages';
        }
      }
      item[field]=day;
    }
    payload[group]=item;
  }
  return payload;
}

export async function providerPayload(env) {
  if(env.SCHEDULE_PROVIDER==='DTEK') {
    if(!env.SCHEDULE_BROWSER)throw invalid();
    const response=await env.SCHEDULE_BROWSER.quickAction('content',{
      url:'https://www.dtek-kem.com.ua/ua/shutdowns',
      gotoOptions:{waitUntil:'domcontentloaded',timeout:6000},
      actionTimeout:5000,
      rejectResourceTypes:['image','font','media']
    });
    if(!response.ok){const e=invalid();e.reason=response.status===429?'browser_rate_limit':response.status===422?'browser_render_timeout':'browser_http_error';throw e;}
    const raw=await response.text();if(raw.length>4_000_000)throw invalid();
    const body=JSON.parse(raw);
    if(body.success!==true||typeof body.result!=='string')throw invalid();
    return parseDtekPage(body.result);
  }
  const region=env.YASNO_REGION_ID??'25',dso=env.YASNO_DSO_ID??'902';
  if(!/^\d+$/.test(region)||!/^\d+$/.test(dso))throw invalid();
  const response=await fetch(`https://app.yasno.ua/api/blackout-service/public/shutdowns/regions/${region}/dsos/${dso}/planned-outages`,{headers:{Accept:'application/json'},redirect:'manual',signal:AbortSignal.timeout(12000)});
  if(!response.ok)throw invalid();
  const raw=await response.text();if(raw.length>2_000_000)throw invalid();
  return JSON.parse(raw);
}
