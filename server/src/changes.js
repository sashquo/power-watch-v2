import {smartChange} from './smart-message.js';
import {canonicalPlan,compareVersions,changeText,substantive} from './change-math.js';
import {hash} from './security.js';
import {archivedPlan,kyivDate} from './schedule.js';
import {validDate,dayBounds,nextDate,loadRange,loadTimeline} from './analytics.js';
import {comparePlan} from './comparison.js';
import {groupRevisionsForRange} from './locations.js';
import {activeDevices} from './notification-policy.js';
import {gridPrimary, GRID_ID} from './grid.js';
const iso=()=>new Date().toISOString();
const groupFor=env=>env.SCHEDULE_CONTEXT?.group??(env.YASNO_MAPPING_VERIFIED==='true'?env.YASNO_GROUP:null);
function changeInsert(env,id,group,at,published,source,previous,diff,legacy=0){return env.DB.prepare('INSERT OR IGNORE INTO schedule_changes(id,group_id,detected_at,published_at,source,previous_revision_id,revision_id,diff_json,legacy) VALUES(?,?,?,?,?,?,?,?,?)').bind(id,group,at,published??null,source,previous,id,JSON.stringify(diff),legacy);}
export async function recordVersion(env,group,plan,at=iso(),published=null,transaction=null) {
  const previous=await env.DB.prepare('SELECT * FROM group_revisions WHERE group_id=? ORDER BY fetched_at DESC,rowid DESC LIMIT 1').bind(group).first();
  const canonical=JSON.stringify(canonicalPlan(plan));
  const previousPlan=archivedPlan(previous);
  if(previousPlan&&JSON.stringify(canonicalPlan(previousPlan))===canonical)return previous.id;
  const digest=await hash(canonical),id=await hash(`${group}:${previous?.id??'baseline'}:${digest}`),source=plan.days[0]?.source??'YASNO';
  const diff=compareVersions(previousPlan,plan);
  const pending=await env.DB.prepare("SELECT n.* FROM notification_log n WHERE n.category='schedule' AND n.canceled_at IS NULL AND n.expires_at>? AND n.revision IN (SELECT id FROM group_revisions WHERE group_id=?) AND NOT EXISTS (SELECT 1 FROM push_delivery p WHERE p.notification_key=n.notification_key AND p.sent_at IS NOT NULL AND p.last_error IS NULL) ORDER BY n.created_at DESC LIMIT 1").bind(iso(),group).first();
  let prior;try{prior=JSON.parse(pending?.context_json??'null')}catch{}
  const grouping=prior?.baseline;
  const baseline=grouping?prior.baseline:previousPlan;
  const deliveryDiff=compareVersions(baseline,plan);
  const assessment=smartChange(deliveryDiff,0);
  const due=assessment?.urgent?iso():grouping?new Date(Date.parse(prior.grouped_at)+180000).toISOString():new Date(Date.now()+180000).toISOString();
  const statements=[env.DB.prepare('INSERT OR IGNORE INTO group_revisions(id,group_id,content_hash,fetched_at,source,days_json,slots_json,published_at,changes_indexed) VALUES(?,?,?,?,?,?,?,?,1)').bind(id,group,digest,at,source,JSON.stringify(plan.days),JSON.stringify(plan.slots),published)];
  if(diff.length)statements.push(changeInsert(env,id,group,at,published,source,previous.id,diff));
  // Group-scoped cancellation covers retries for both default and selected schedules.
  statements.push(env.DB.prepare("UPDATE notification_log SET canceled_at=? WHERE category='schedule' AND canceled_at IS NULL AND notification_key LIKE 'group-schedule:%' AND revision<>? AND revision IN (SELECT id FROM group_revisions WHERE group_id=?)").bind(at,id,group));
  const text=changeText(deliveryDiff,0);
  if(text)console.info(JSON.stringify({type:'push_decision',category:'schedule',reason:assessment?.urgent?'urgent':'grouped',due_at:due,revision:id}));
  if(text){const key=`group-schedule:${id}`,now=iso();statements.push(
    env.DB.prepare('INSERT OR IGNORE INTO notification_log(notification_key,text,created_at,category,revision,expires_at,context_json) VALUES(?,?,?,?,?,?,?)').bind(key,text,now,'schedule',id,new Date(Date.parse(due)+300000).toISOString(),JSON.stringify({group,change_id:id,grouped:!!grouping,baseline_id:grouping?prior.baseline_id:previous?.id,diff:deliveryDiff,baseline,grouped_at:grouping?prior.grouped_at:now,due_at:due,urgent:assessment?.urgent??false})),
    env.DB.prepare(`INSERT OR IGNORE INTO push_delivery(notification_key,session_hash,next_attempt_at) SELECT ?,session_hash,? FROM viewer_sessions WHERE revoked_at IS NULL AND expires_at>? AND push_token IS NOT NULL AND (schedule_group=? OR (?=1 AND schedule_group IS NULL))`).bind(key,due,now,group,group===env.YASNO_GROUP?1:0)
  );}
  if(transaction)transaction.push(...statements);
  else await env.DB.batch(statements);
  return id;
}
export async function indexLegacyChanges(env,group) {
  if(!group)return false;
  const rows=(await env.DB.prepare(`SELECT r.*,p.id previous_id,p.days_json previous_days,p.slots_json previous_slots
    FROM group_revisions r LEFT JOIN group_revisions p ON p.rowid=(SELECT q.rowid FROM group_revisions q WHERE q.group_id=r.group_id AND (q.fetched_at<r.fetched_at OR (q.fetched_at=r.fetched_at AND q.rowid<r.rowid)) ORDER BY q.fetched_at DESC,q.rowid DESC LIMIT 1)
    WHERE r.group_id=? AND r.changes_indexed=0 ORDER BY r.fetched_at,r.rowid LIMIT 30`).bind(group).all()).results;
  const statements=[];
  for(const row of rows) {
    const plan=archivedPlan(row);
    const previous=archivedPlan({days_json:row.previous_days,slots_json:row.previous_slots});
    const diff=plan&&previous?compareVersions(previous,plan):[];
    if(diff.length)statements.push(changeInsert(env,row.id,group,row.fetched_at,row.published_at,row.source,row.previous_id,diff,1));
    statements.push(env.DB.prepare('UPDATE group_revisions SET changes_indexed=1 WHERE id=?').bind(row.id));
  }
  if(statements.length)await env.DB.batch(statements);
  return !!await env.DB.prepare('SELECT id FROM group_revisions WHERE group_id=? AND changes_indexed=0 LIMIT 1').bind(group).first();
}
export function changeRange(url,maxDays=366) {
  const today=kyivDate(iso()),from=url.searchParams.get('from')??nextDate(today,-6),to=url.searchParams.get('to')??today;
  if(!validDate(from)||!validDate(to)||from>to||(Date.parse(to)-Date.parse(from))/86400000>=maxDays)throw new Error('invalid_range');
  return {from,to,start:new Date(dayBounds(from)[0]).toISOString(),end:new Date(dayBounds(to)[1]).toISOString()};
}
const item=row=>({id:row.id,group:row.group_id,detected_at:row.detected_at,published_at:row.published_at,source:row.source,previous_revision_id:row.previous_revision_id,revision_id:row.revision_id,days:JSON.parse(row.diff_json),historical_import:!!row.legacy});
export async function readChanges(env,url,id=null) {
  const group=groupFor(env);const indexing=await indexLegacyChanges(env,group);
  if(id&&/^grouped-[a-f0-9]{64}$/.test(id)){
    const row=await env.DB.prepare(`SELECT s.*,n.context_json FROM schedule_changes s
      JOIN notification_log n ON n.notification_key='group-schedule:'||s.id
      WHERE s.id=? AND s.group_id=? AND n.canceled_at IS NULL`).bind(id.slice(8),group??'').first();
    const c=JSON.parse(row?.context_json??'null');
    if(!c?.grouped||c.group!==group||!Array.isArray(c.diff)||!c.baseline_id)return null;
    return {change:{...item(row),id,previous_revision_id:c.baseline_id,days:c.diff}};
  }
  if(id){if(!/^[a-zA-Z0-9-]{1,80}$/.test(id))throw new Error('invalid_change');const row=await env.DB.prepare('SELECT * FROM schedule_changes WHERE id=? AND group_id=?').bind(id,group??'').first();return row?{change:item(row)}:null;}
  const range=changeRange(url),limit=Number(url.searchParams.get('limit')??20);
  if(!Number.isInteger(limit)||limit<1||limit>50)throw new Error('invalid_limit');
  let cursor=null;try{const value=url.searchParams.get('cursor');if(value){if(value.length>512)throw Error();cursor=JSON.parse(atob(value));if(!/^[a-zA-Z0-9-]{1,80}$/.test(cursor.id)||typeof cursor.at!=='string'||!Number.isFinite(Date.parse(cursor.at)))throw Error();}}catch{throw new Error('invalid_cursor');}
  const rows=(await env.DB.prepare(`SELECT * FROM schedule_changes WHERE group_id=? AND detected_at>=? AND detected_at<? ${cursor?'AND (detected_at<? OR (detected_at=? AND id<?))':''} ORDER BY detected_at DESC,id DESC LIMIT ?`).bind(group??'',range.start,range.end,...(cursor?[cursor.at,cursor.at,cursor.id]:[]),limit+1).all()).results;
  const page=rows.slice(0,limit),last=page.at(-1);
  return {group,timezone:'Europe/Kyiv',from:range.from,to:range.to,changes:page.map(item),next_cursor:rows.length>limit?btoa(JSON.stringify({at:last.detected_at,id:last.id})):null,history_index_pending:indexing};
}
export async function readScheduleArchive(env,url) {
  const primary=env.YASNO_MAPPING_VERIFIED==='true'?env.YASNO_GROUP:null;
  const group=env.SCHEDULE_ARCHIVE_GROUP;
  if(!primary||groupFor(env)!==primary||group===primary||!/^\d{1,2}\.\d$/.test(group??''))return null;
  const date=url.searchParams.get('date');
  if(date!==null) {
    if(!validDate(date))throw new Error('invalid_date');
    const [revision]=await groupRevisionsForRange(env,group,date,date);
    const plan=archivedPlan(revision);
    const day=plan?.days.find(d=>d.date_local===date);
    return {group,day:day?{...day,planned:plan.slots.filter(s=>s.date_local===date),fetched_at:revision.fetched_at}:null};
  }
  const bounds=await env.DB.prepare('SELECT min(fetched_at) AS first,max(fetched_at) AS last FROM group_revisions WHERE group_id=?').bind(group).first();
  if(!bounds?.first)return {group,changes:[],next_cursor:null};
  const archiveUrl=new URL(url);
  const last=kyivDate(bounds.last);
  if(!archiveUrl.searchParams.has('from')) {
    const first=kyivDate(bounds.first),limit=nextDate(last,-365);
    archiveUrl.searchParams.set('from',first<limit?limit:first);
  }
  if(!archiveUrl.searchParams.has('to'))archiveUrl.searchParams.set('to',last);
  return readChanges({...env,SCHEDULE_CONTEXT:{group}},archiveUrl);
}
export async function stability(env,url,threshold=10) {
  const group=groupFor(env),range=changeRange(url,31);await indexLegacyChanges(env,group);
  const now=Date.now(),cut24=new Date(now-86400000).toISOString(),cut7=new Date(now-7*86400000).toISOString();
  const [events,checks,revisions,latestChange]=await Promise.all([
    env.DB.prepare('SELECT * FROM schedule_changes WHERE group_id=? AND detected_at>=? AND detected_at<? ORDER BY detected_at').bind(group??'',range.start<cut7?range.start:cut7,range.end>iso()?range.end:iso()).all(),
    env.DB.prepare('SELECT (SELECT min(checked_at) FROM provider_group_checks WHERE group_id=?) tracking_started_at,sum(checked_at>=?) last_24h,count(*) last_7d FROM provider_group_checks WHERE group_id=? AND checked_at>=?').bind(group??'',cut24,group??'',cut7).first(),
    env.DB.prepare('SELECT sum(fetched_at>=?) last_24h,count(*) last_7d FROM group_revisions WHERE group_id=? AND fetched_at>=?').bind(cut24,group??'',cut7).first(),
    env.DB.prepare(`SELECT s.* FROM schedule_changes s WHERE s.group_id=? AND EXISTS(SELECT 1 FROM json_each(s.diff_json) d,json_each(d.value,'$.changes') c WHERE json_extract(c.value,'$.type')<>'shift' OR abs(coalesce(json_extract(c.value,'$.start_delta_minutes'),0))>=? OR abs(coalesce(json_extract(c.value,'$.end_delta_minutes'),0))>=? OR abs(coalesce(json_extract(c.value,'$.duration_delta_minutes'),0))>=?) ORDER BY detected_at DESC,id DESC LIMIT 1`).bind(group??'',threshold,threshold,threshold).first()
  ]);
  const trend=new Map();for(let date=range.from;date<=range.to;date=nextDate(date))trend.set(date,{date_local:date,updates:0,meaningful_changes:0,delta_minutes:null});
  let meaningful24=0,meaningful7=0;
  for(const event of events.results){const diff=JSON.parse(event.diff_json),meaningful=diff.some(d=>d.changes.some(c=>substantive(c,threshold))),row=trend.get(kyivDate(event.detected_at));if(row){row.updates++;if(meaningful)row.meaningful_changes++;const numbers=diff.map(d=>d.delta_minutes).filter(x=>x!==null);if(numbers.length)row.delta_minutes=(row.delta_minutes??0)+numbers.reduce((a,b)=>a+b,0);}
    if(meaningful&&event.detected_at>=cut24)meaningful24++;if(meaningful&&event.detected_at>=cut7)meaningful7++;
  }
  const device=url.searchParams.get('device_id')??(gridPrimary(env)?GRID_ID:'');let comparison=null;
  if(device&&!/^[a-zA-Z0-9_-]{1,64}$/.test(device))throw new Error('invalid_device');
  const devices=device?await activeDevices(env):[];
  const mapped=!!device&&env.YASNO_MAPPING_VERIFIED==='true'&&group===env.YASNO_GROUP&&devices.length===1&&devices[0].device_id===device;
  if(mapped){const snapshot=await loadRange(env,range.from,range.to,device);let comparable=0,deviating=0,unknown=0,outside=0,measured=0;const segments=[],plans=[],known=[];
    for(let date=range.from;date<=range.to;date=nextDate(date)){const day=await loadTimeline(env,date,device,now,snapshot);unknown+=day.unknown_minutes??0;
      for(const s of day.segments){const last=segments.at(-1);if(last&&last.end===s.start&&last.state===s.state&&last.confidence===s.confidence)last.end=s.end;else segments.push({...s});}
      if(day.plan_basis==='none')continue;outside+=day.unplanned_observed_minutes??0;measured+=day.actual_outage_minutes??0;plans.push(...day.planned);known.push([Date.parse(day.start),Date.parse(day.end)]);
    }
    const joined=comparePlan(snapshot.events,segments,plans,now,'latest_saved_day_plan');
    for(const e of joined.episodes){if(!e.complete)continue;const a=Date.parse(e.observed_start),b=Date.parse(e.observed_end),coverage=known.reduce((n,[x,y])=>n+Math.max(0,Math.min(b,y)-Math.max(a,x)),0);if(coverage<b-a)continue;
      const windows=joined.windows.filter(w=>w.episode_ids.includes(e.id));if(windows.length===0){comparable++;deviating++;}else if(windows.length===1&&windows[0].status==='complete'){comparable++;if(Math.abs(windows[0].start_delta_minutes)>=1||Math.abs(windows[0].end_delta_minutes)>=1)deviating++;}
    }
    comparison={device_id:device,comparable_outages:comparable,deviating_outages:deviating,unknown_minutes:unknown,off_outside_plan_minutes:outside,observed_off_minutes:measured,basis:'latest_saved_day_plan',tolerance_minutes:1};
  }
  return {group,scope:'local_schedule_only',timezone:'Europe/Kyiv',from:range.from,to:range.to,threshold_minutes:threshold,checks:{last_24h:checks.last_24h??0,last_7d:checks.last_7d??0,tracking_started_at:checks.tracking_started_at},revisions:{last_24h:revisions.last_24h??0,last_7d:revisions.last_7d??0},meaningful:{last_24h:meaningful24,last_7d:meaningful7},trend:[...trend.values()],latest_change:latestChange?item(latestChange):null,comparison,comparison_unavailable_reason:device&&!mapped?'unverified_sensor_schedule_mapping':null};
}
