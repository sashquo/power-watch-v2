import {kyivDate,kyivMinuteToUtc,parsePlannedResponse} from './schedule.js';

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
export function parseDtekPage(html,now=Date.now(),primary=null) {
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
    try {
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
    } catch (error) {
      if(!primary||group===primary)throw error;
    }
  }
  return payload;
}

async function dtekPayload(env) {
  if(!env.SCHEDULE_BROWSER)throw invalid();
  const response=await env.SCHEDULE_BROWSER.quickAction('content',{
    url:'https://www.dtek-kem.com.ua/ua/shutdowns',
    gotoOptions:{waitUntil:'domcontentloaded',timeout:6000},
    actionTimeout:5000,
    rejectResourceTypes:['image','font','media']
  });
  if(!response.ok){const e=invalid();e.reason=response.status===429?'browser_rate_limit':response.status===422?'browser_render_timeout':'browser_http_error';throw e;}
  const raw=await response.text();if(raw.length>4_000_000)throw invalid();
  try {
    const body=JSON.parse(raw);
    if(body.success!==true||typeof body.result!=='string')throw invalid();
    const payload=parseDtekPage(body.result,Date.now(),env.YASNO_GROUP);
    if(env.YASNO_MAPPING_VERIFIED==='true')parsePlannedResponse(payload,env.YASNO_GROUP);
    return payload;
  } catch {
    const error=invalid();error.reason='browser_invalid_plan';throw error;
  }
}

async function yasnoPayload(env) {
  const region=env.YASNO_REGION_ID??'25',dso=env.YASNO_DSO_ID??'902';
  if(!/^\d+$/.test(region)||!/^\d+$/.test(dso))throw invalid();
  const response=await fetch(`https://app.yasno.ua/api/blackout-service/public/shutdowns/regions/${region}/dsos/${dso}/planned-outages`,{headers:{Accept:'application/json'},redirect:'manual',signal:AbortSignal.timeout(12000)});
  if(!response.ok)throw invalid();
  // Never refresh a suspended or active plan from an expired proxy response.
  const date=response.headers.get('date'),age=Number(response.headers.get('age')??0);
  const elapsed=date===null?0:Date.now()-Date.parse(date);
  if(!Number.isFinite(elapsed)||elapsed < -300000||elapsed>=1800000||!Number.isFinite(age)||age<0||age>=1800)throw invalid();
  const raw=await response.text();if(raw.length>2_000_000)throw invalid();
  const payload=JSON.parse(raw);
  if(!object(payload)||Object.keys(payload).length>100)throw invalid();
  return Object.fromEntries(Object.entries(payload).map(([group,item])=>[group,{...item,source:'YASNO'}]));
}

const exact = status => status==='ScheduleApplies'||status==='NoOutages';

// Validate every group exposed by the cached fallback, including those that a
// Viewer might select later. A status without times is never an all-on plan.
function validateFallback(item,calendar,now) {
  if(typeof item.updatedOn!=='string'||!/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d+)?(?:Z|[+-]\d{2}:\d{2})$/.test(item.updatedOn))throw invalid();
  const updated=Date.parse(item.updatedOn);
  if(!Number.isFinite(updated)||updated>now+300000)throw invalid();
  for(const {field,date,midnight} of calendar) {
    const day=item[field];
    if(!day||!Array.isArray(day.slots)||typeof day.date!=='string')throw invalid();
    if(day.date!==date&&(!day.date.startsWith(date+'T')||Date.parse(day.date)!==midnight))throw invalid();
    if(!exact(day.status)) {
      // YASNO can pad a pending day with a single neutral slot. This is
      // still an unpublished day, never a promise of uninterrupted power.
      const [slot]=day.slots;
      if(day.status==='WaitingForSchedule'&&day.slots.length===1&&
         slot?.type==='NotPlanned'&&slot.start===0&&slot.end===1440)day.slots=[];
      if(!['EmergencyShutdowns','WaitingForSchedule'].includes(day.status)||day.slots.length)throw invalid();
      // updatedOn is the last status change. An ongoing emergency may span
      // multiple dates. Only an explicitly dated, empty notice can use this.
      continue;
    }
    if(updated<calendar[0].midnight-86400000)throw invalid();
    if(day.status==='NoOutages'&&day.slots.length===0)continue;
    let end=0;
    for(const slot of day.slots) {
      if(slot.start!==end||!Number.isInteger(slot.end)||slot.end<=end||!['Definite','NotPlanned'].includes(slot.type))throw invalid();
      end=slot.end;
    }
    if(end!==1440||day.slots.some(s=>s.type==='Definite')!==(day.status==='ScheduleApplies'))throw invalid();
  }
}

function validatedFallback(payload,group,now=Date.now()) {
  const today=kyivDate(new Date(now).toISOString());
  const calendar=[{field:'today',date:today},{field:'tomorrow',date:nextDate(today)}]
    .map(day=>({...day,midnight:Date.parse(kyivMinuteToUtc(day.date,0))}));
  const valid={};
  for(const [key,item] of Object.entries(payload)) {
    if(!/^\d{1,2}\.\d$/.test(key))continue;
    try {
      validateFallback(item,calendar,now);
      parsePlannedResponse(payload,key);
      valid[key]=item;
    } catch {
      if(key===group)throw invalid();
    }
  }
  if(!Object.hasOwn(valid,group))throw invalid();
  return valid;
}

export async function providerPayload(env) {
  if(env.SCHEDULE_PROVIDER!=='DTEK'){
    if(env.YASNO_MAPPING_VERIFIED!=='true'||!/^\d{1,2}\.\d$/.test(env.YASNO_GROUP??''))throw invalid();
    return validatedFallback(await yasnoPayload(env),env.YASNO_GROUP);
  }
  try {
    return await dtekPayload(env);
  } catch(error) {
    const group=env.YASNO_GROUP;
    if(env.YASNO_MAPPING_VERIFIED!=='true'||!/^\d{1,2}\.\d$/.test(group??''))throw error;
    const payload=validatedFallback(await yasnoPayload(env),group);
    console.warn('schedule_source_fallback',error.reason??'dtek_unavailable');
    return payload;
  }
}
