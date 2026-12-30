const kyivClock = new Intl.DateTimeFormat('en-GB',{timeZone:'Europe/Kyiv',hourCycle:'h23',hour:'2-digit',minute:'2-digit'});
function civilMinute(at) {
  const [h,m]=kyivClock.format(at).split(':').map(Number);
  return h*60+m;
}
import {hash} from './security.js';
import {validDate,dayBounds,iso} from './analytics.js';
import {inserts} from './sql.js';
import {recordVersion} from './changes.js';
export async function manualImport(env,body) {
  if(body?.verified!==true||!Array.isArray(body.days)||body.days.length<1||body.days.length>7)throw new Error('invalid_schedule');
  const statuses=['ScheduleApplies','WaitingForSchedule','EmergencyShutdowns'],days=[],slots=[];
  for(const day of body.days) {
    if(!validDate(day?.date_local)||!statuses.includes(day.status)||!Array.isArray(day.slots)||day.slots.length>48||days.some(d=>d.date_local===day.date_local))throw new Error('invalid_schedule');
    const [a,b]=dayBounds(day.date_local);days.push({date_local:day.date_local,status:day.status,source:'MANUAL'});
    for(const s of day.slots) {
      if(typeof s?.start_utc!=='string'||typeof s?.end_utc!=='string')throw new Error('invalid_schedule');
      const start=Date.parse(s.start_utc),end=Date.parse(s.end_utc);
      if(!Number.isFinite(start)||!Number.isFinite(end)||start<a||end>b||end<=start||slots.some(x=>Date.parse(x.start_utc)<end&&Date.parse(x.end_utc)>start))throw new Error('invalid_schedule');
      slots.push({id:`manual:${day.date_local}:${start}:${end}`,date_local:day.date_local,start_utc:iso(start),end_utc:iso(end),status:day.status,source:'MANUAL',start_minute:civilMinute(start),end_minute:end===b?1440:civilMinute(end)});
    }
  }
  const group=env.YASNO_MAPPING_VERIFIED==='true'&&env.YASNO_GROUP||null;
  days.sort((a,b)=>a.date_local.localeCompare(b.date_local));
  slots.sort((a,b)=>a.start_utc.localeCompare(b.start_utc));
  const revision=await hash(JSON.stringify({days,slots})),now=new Date().toISOString();
  const previous=await env.DB.prepare('SELECT content_hash,revision FROM schedule_meta WHERE singleton=1').first();
  const revisionId=previous?.content_hash===revision?previous.revision:crypto.randomUUID();
  const statements=[env.DB.prepare('DELETE FROM schedule_slots'),env.DB.prepare('DELETE FROM schedule_days')];
  statements.push(...inserts(env,'schedule_days',['date_local','status','source'],days.map(d=>[d.date_local,d.status,d.source])));
  statements.push(...inserts(env,'schedule_slots',['id','date_local','start_minute','end_minute','start_utc','end_utc','status','source'],slots.map(s=>[s.id,s.date_local,s.start_minute,s.end_minute,s.start_utc,s.end_utc,s.status,s.source])));
  statements.push(env.DB.prepare(`INSERT INTO schedule_meta(singleton,content_hash,fetched_at,source_updated_at,group_id,last_error,revision) VALUES(1,?,?,?,?,NULL,?)
    ON CONFLICT(singleton) DO UPDATE SET content_hash=excluded.content_hash,fetched_at=excluded.fetched_at,source_updated_at=excluded.source_updated_at,group_id=excluded.group_id,last_error=NULL,revision=excluded.revision`).bind(revision,now,now,group??'MANUAL',revisionId));
  statements.push(env.DB.prepare('INSERT OR IGNORE INTO schedule_revisions(id,content_hash,fetched_at,source,days_json,slots_json) VALUES(?,?,?,?,?,?)').bind(revisionId,revision,now,'MANUAL',JSON.stringify(days),JSON.stringify(slots)));
  statements.push(env.DB.prepare("UPDATE notification_log SET canceled_at=? WHERE revision IS NOT NULL AND revision<>? AND notification_key NOT LIKE 'group-%' AND canceled_at IS NULL").bind(now,revisionId));
  if(!group&&previous&&previous.content_hash!==revision) {
    const key=`schedule:${revisionId}`;
    statements.push(env.DB.prepare('INSERT OR IGNORE INTO notification_log(notification_key,text,created_at,category,expires_at) VALUES(?,?,?,?,?)').bind(key,'Оновлено вручну підтверджений графік. Перевірте нову редакцію.',now,'schedule',new Date(Date.now()+5*60_000).toISOString()));
    statements.push(env.DB.prepare(`INSERT OR IGNORE INTO push_delivery(notification_key,session_hash,next_attempt_at)
      SELECT ?,session_hash,? FROM viewer_sessions WHERE revoked_at IS NULL AND expires_at>? AND push_token IS NOT NULL AND (schedule_group IS NULL OR schedule_group=?)`).bind(key,now,now,env.YASNO_GROUP??''));
  }
  if(group)await recordVersion(env,group,{days,slots},now,now,statements);
  await env.DB.batch(statements);
  return {revision:revisionId,content_hash:revision,days:days.length,source:'MANUAL',expires_at:new Date(Date.now()+30*60_000).toISOString()};
}
