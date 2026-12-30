import {archivedPlan,parsePlannedResponse} from './schedule.js';
import {plannedReminders} from './reminders.js';
import {providerPayload,providerName} from './provider.js';
import {recordVersion} from './changes.js';
const base='https://app.yasno.ua/api/blackout-service/public/shutdowns/';
export const defaultGroup=env=>env.YASNO_MAPPING_VERIFIED==='true'?env.YASNO_GROUP:null;
export const selectedGroup=(env,viewer)=>viewer?.schedule_group??defaultGroup(env);
export const matchesScheduleGroup=(meta,group)=>!group||meta?.group_id===group||meta?.group_id==='MANUAL';
async function upstream(path) {
  let r;
  try{r=await fetch(base+path,{headers:{Accept:'application/json'},redirect:'manual',signal:AbortSignal.timeout(12000)});}
  catch{const e=new Error('provider_unavailable');e.reason='upstream_network';throw e;}
  if(!r.ok){const e=new Error('provider_unavailable');e.upstream_status=r.status;throw e;}
  const text=await r.text();if(text.length>2_000_000)throw new Error('provider_unavailable');
  try{return JSON.parse(text);}catch{const e=new Error('provider_unavailable');e.upstream_status=r.status;e.reason='upstream_format';throw e;}
}
export async function addressLookup(data) {
  if(!data||!['streets','houses','resolve'].includes(data.kind))throw new Error('invalid_address');
  const p=new URLSearchParams({regionId:'25',dsoId:'902'});
  if(data.kind!=='streets') {
    if(!Number.isSafeInteger(data.street_id)||data.street_id<1)throw new Error('invalid_address');
    p.set('streetId',String(data.street_id));
  }
  if(data.kind==='resolve') {
    if(!Number.isSafeInteger(data.house_id)||data.house_id<1)throw new Error('invalid_address');
    p.set('houseId',String(data.house_id));
    const r=await upstream('addresses/v2/group?'+p);
    const group=typeof r==='object'?`${r.group}.${r.subgroup||0}`:`${r}.0`;
    if(!/^\d{1,2}\.\d$/.test(group))throw new Error('provider_unavailable');
    return {group};
  }
  if(typeof data.query!=='string'||data.query.trim().length<1||data.query.length>100||/[\x00-\x1f]/.test(data.query))throw new Error('invalid_address');
  p.set('query',data.query.trim());
  const items=await upstream(`addresses/v2/${data.kind}?`+p);
  if(!Array.isArray(items)||items.some(x=>!Number.isSafeInteger(x.id)||typeof x.value!=='string'||x.value.length>200)){const e=new Error('provider_unavailable');e.reason='upstream_items';throw e;}
  return {items:items.slice(0,100)};
}
export async function refreshProvider(env,payload=null,statements=[]) {
  try {
    payload??=await providerPayload(env);
    if(!payload||Array.isArray(payload)||typeof payload!=='object'||Object.keys(payload).length>100)throw new Error('provider_unavailable');
    const groups=new Set((await env.DB.prepare('SELECT DISTINCT schedule_group FROM viewer_sessions WHERE revoked_at IS NULL AND expires_at>? AND schedule_group IS NOT NULL').bind(new Date().toISOString()).all()).results.map(x=>x.schedule_group));
    const primary=defaultGroup(env);
    if(primary)groups.add(primary);
    // Reject a malformed payload before replacing any good cached plans.
    // A retired optional group must not block the primary plan.
    const plans=new Map();
    const clean={};
    for(const [group,item] of Object.entries(payload)){
      if(!/^\d{1,2}\.\d$/.test(group))continue;
      try{
        const parsed=parsePlannedResponse(payload,group);
        if(groups.has(group))plans.set(group,parsed);
        clean[group]=item;
      }catch(e){ if(group===primary)throw e;
        if(groups.has(group))clean[group]=null; }
    }
    if(primary&&!plans.has(primary))throw new Error('provider_unavailable');
    payload=clean;
    const at=new Date().toISOString();
    statements.push(env.DB.prepare('INSERT INTO provider_cache(singleton,payload,fetched_at,last_error) VALUES(1,?,?,NULL) ON CONFLICT(singleton) DO UPDATE SET payload=excluded.payload,fetched_at=excluded.fetched_at,last_error=NULL').bind(JSON.stringify(payload),at));
    statements.push(env.DB.prepare('INSERT OR IGNORE INTO provider_checks(checked_at,source,published_at) VALUES(?,?,?)').bind(at,plans.get(primary)?.days[0]?.source??(env.SCHEDULE_PROVIDER==='DTEK'?'DTEK':'YASNO'),payload[primary]?.updatedOn??null));
    statements.push(env.DB.prepare(`INSERT OR IGNORE INTO provider_group_checks(group_id,checked_at)
      SELECT value,? FROM json_each(?)`).bind(at,JSON.stringify(Object.keys(clean).filter(g=>clean[g]))));
    for(const [group,plan] of plans)await recordVersion(env,group,plan,at,plan.sourceUpdatedAt,statements);
    await env.DB.batch(statements);
    return payload;
  } catch(e) {
    await env.DB.prepare("UPDATE provider_cache SET last_error='provider_unavailable' WHERE singleton=1").run();
    throw e;
  }
}
export function groupRevisionQuery(env,group,from,to) {
  return env.DB.prepare(`WITH candidates AS (
    SELECT r.id,r.fetched_at,r.days_json,r.slots_json,json_extract(day.value,'$.date_local') AS date_local,
      ROW_NUMBER() OVER (PARTITION BY json_extract(day.value,'$.date_local') ORDER BY r.fetched_at DESC,r.rowid DESC) AS rank
    FROM group_revisions r,json_each(CASE WHEN json_valid(r.days_json) THEN r.days_json END) day
    WHERE r.group_id=? AND CASE WHEN day.type='object' THEN json_extract(day.value,'$.date_local') END BETWEEN ? AND ?
  ) SELECT id,fetched_at,days_json,slots_json,date_local FROM candidates WHERE rank=1`).bind(group,from,to);
}
export async function groupRevisionsForRange(env,group,from,to) {
  return (await groupRevisionQuery(env,group,from,to).all()).results;
}
export async function groupSnapshot(env,group,from,to) {
  if(!group)return {meta:null,days:[],slots:[],revisions:[]};
  const key=`$."${group}"`;
  const query=env.DB.prepare(`SELECT c.fetched_at,c.last_error,json_extract(c.payload,?) AS item,
      json_type(c.payload,?) AS kind,r.id,r.fetched_at saved_at,r.days_json,r.slots_json,r.published_at
      FROM provider_cache c LEFT JOIN group_revisions r ON r.id=(
        SELECT id FROM group_revisions WHERE group_id=? ORDER BY fetched_at DESC,rowid DESC LIMIT 1
      ) WHERE c.singleton=1`).bind(key,key,group);
  const [cached,history]=await env.DB.batch(from&&to?[query,groupRevisionQuery(env,group,from,to)]:[query]);
  const cache=cached.results[0],revisions=history?.results??[];
  // A corrupt item is explicitly marked JSON null. A retired key is absent.
  const saved=cache?.kind==='null'&&cache.id?archivedPlan(cache):null;
  if(saved)return {
    meta:{fetched_at:cache.saved_at,last_error:'provider_unavailable',revision:cache.id,source_updated_at:cache.published_at,group_id:group},
    ...saved,revisions
  };
  let parsed=null;
  if(cache?.item)try{parsed=parsePlannedResponse({[group]:JSON.parse(cache.item)},group);}catch{}
  return {meta:parsed?{fetched_at:cache.fetched_at,last_error:cache.last_error,revision:cache.id,source_updated_at:parsed.sourceUpdatedAt,group_id:group}:null,
    days:parsed?.days??[],slots:parsed?.slots??[],revisions};
}
export async function groupSchedule(env,group) {
  const snap=await groupSnapshot(env,group);
  const age=Date.now()-Date.parse(snap.meta?.fetched_at);
  const fresh=snap.meta&&!snap.meta.last_error&&age>=0&&age<30*60000;
  return {state:!snap.meta?'UNAVAILABLE':fresh?'FRESH':'STALE',timezone:'Europe/Kyiv',group,provider:providerName(snap.days[0]?.source),fetched_at:snap.meta?.fetched_at??null,source_updated_at:snap.meta?.source_updated_at??null,source_error:snap.meta?.last_error??null,days:snap.days,slots:snap.slots};
}
export async function setLocation(env,viewer,group) {
  if(typeof group!=='string'||!/^\d{1,2}\.\d$/.test(group))throw new Error('invalid_group');
  const cache=await env.DB.prepare('SELECT * FROM provider_cache WHERE singleton=1').first();
  if(!cache||cache.last_error||Date.now()-Date.parse(cache.fetched_at)>=30*60000)throw new Error('provider_unavailable');
  let plan;
  try{plan=parsePlannedResponse(JSON.parse(cache.payload),group);}catch{throw new Error('invalid_group');}
  await recordVersion(env,group,plan,cache.fetched_at,plan.sourceUpdatedAt);
  await env.DB.batch([
    env.DB.prepare('UPDATE viewer_sessions SET schedule_group=? WHERE session_hash=?').bind(group,viewer.session_hash),
    env.DB.prepare("UPDATE push_delivery SET sent_at=?,last_error='location_changed' WHERE session_hash=? AND sent_at IS NULL AND notification_key IN (SELECT notification_key FROM notification_log WHERE category IN ('planned_start','planned_end','schedule'))").bind(new Date().toISOString(),viewer.session_hash)
  ]);
  return {group,provider:providerName(plan.days[0]?.source),region_id:'25',dso_id:'902'};
}
async function groupNotice(env,group,key,text,category,revision,expiresAt=null,context=null) {
  const now=new Date().toISOString();
  await env.DB.batch([
    env.DB.prepare('INSERT OR IGNORE INTO notification_log(notification_key,text,created_at,category,revision,expires_at,context_json) VALUES(?,?,?,?,?,?,?)').bind(key,text,now,category,revision,expiresAt??new Date(Date.now()+5*60000).toISOString(),context?JSON.stringify(context):null),
    env.DB.prepare('INSERT OR IGNORE INTO push_delivery(notification_key,session_hash,next_attempt_at) SELECT ?,session_hash,? FROM viewer_sessions WHERE schedule_group=? AND revoked_at IS NULL AND expires_at>? AND push_token IS NOT NULL').bind(key,now,group,now)
  ]);
}
export async function customReminders(env) {
  const groups=(await env.DB.prepare('SELECT DISTINCT schedule_group FROM viewer_sessions WHERE schedule_group IS NOT NULL AND revoked_at IS NULL AND expires_at>?').bind(new Date().toISOString()).all()).results;
  for(const {schedule_group:group} of groups) {
    if(group===defaultGroup(env))continue;
    const snap=await groupSnapshot(env,group);
    const meta=snap.meta,age=Date.now()-Date.parse(meta?.fetched_at);
    const activeRevision=meta&&!meta.last_error&&age>=0&&age<30*60000?meta.revision??null:null;
    await env.DB.prepare(`UPDATE notification_log SET canceled_at=?
      WHERE category IN ('planned_start','planned_end') AND canceled_at IS NULL
      AND revision IN (SELECT id FROM group_revisions WHERE group_id=? AND (? IS NULL OR id<>?))`)
      .bind(new Date().toISOString(),group,activeRevision,activeRevision).run();
    if(!activeRevision)continue;
    for(const n of plannedReminders(snap.slots))await groupNotice(env,group,`group-reminder:${n.kind}:${n.date}:${meta.revision}:${n.slot.id}`,n.text,n.category,meta.revision,n.expires_at,{group,start_utc:n.slot.start_utc,end_utc:n.slot.end_utc,kind:n.kind});
  }
}
