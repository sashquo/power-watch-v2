import {kyivDate,kyivMinuteToUtc} from './schedule.js';

const offsetDate=(date,days)=>new Date(Date.parse(date)+days*86400000).toISOString().slice(0,10);

// Fetch only the last exact publication for this civil day, even if hundreds
// of later revisions contain a waiting or suspended notice. A newer explicit
// NoOutages cancels the older intervals. Never use a neighbouring date/group.
async function referenceDay(db,group,date,asOf) {
  // The public feeds expose only today and tomorrow. Bound each search using
  // the timestamp index while retaining plans published on the previous day.
  const earliest=kyivMinuteToUtc(offsetDate(date,-1),0);
  const ranked=`
    AND r.fetched_at>=? AND r.fetched_at<=?
    AND json_extract(d.value,'$.date_local')=?
    AND json_extract(d.value,'$.status') IN ('ScheduleApplies','NoOutages')
    ORDER BY r.fetched_at DESC,r.rowid DESC LIMIT 1`;
  const fields=`SELECT r.fetched_at,r.source,r.slots_json,json_extract(d.value,'$.status') AS status`;
  let row=await db.prepare(`${fields} FROM group_revisions r,json_each(r.days_json) d
    WHERE r.group_id=? ${ranked}`).bind(group,earliest,asOf,date).first();
  const prefix=`${group}:${date}:`;
  if(!row) {
    // Legacy snapshots have no group column. An exact slot ID is required to
    // establish ownership, and every slot is checked again before returning.
    row=await db.prepare(`${fields} FROM schedule_revisions r,json_each(r.days_json) d
      WHERE EXISTS (SELECT 1 FROM json_each(r.slots_json) s
        WHERE json_extract(s.value,'$.id') LIKE ?) ${ranked}`).bind(prefix+'%',earliest,asOf,date).first();
  }
  if(row?.status!=='ScheduleApplies'||!['DTEK','YASNO'].includes(row.source))return null;
  const start=kyivMinuteToUtc(date,0),end=kyivMinuteToUtc(date,1440);
  const times=JSON.parse(row.slots_json).filter(slot=>slot.date_local===date);
  if(!times.length||times.length>48)return null;
  let last=start;
  const slots=[];
  for(const {id,date_local,start_utc,end_utc,status,source} of times) {
    if(typeof id!=='string'||!id.startsWith(prefix)||status!==row.status||source!==row.source||
       new Date(start_utc).toISOString()!==start_utc||new Date(end_utc).toISOString()!==end_utc||
       start_utc<last||end_utc<=start_utc||end_utc>end)return null;
    slots.push({id,date_local,start_utc,end_utc,status,source});
    last=end_utc;
  }
  return {date_local:date,status:row.status,fetched_at:row.fetched_at,source:row.source,slots};
}

// Only GET /v1/schedule uses this optional projection. Reminders, timeline,
// analytics and all persisted plan snapshots continue to use the original.
export async function withEmergencyReferences(env,schedule,now=Date.now()) {
  const reference_days=[];
  if(/^\d{1,2}\.\d$/.test(schedule.group??'')) {
    const asOf=new Date(now).toISOString(),today=kyivDate(asOf);
    for(const date of [today,offsetDate(today,1)]) {
      const day=schedule.days.find(d=>d.date_local===date);
      const conflict=date===today&&schedule.source_error==='yasno_emergency';
      if(!day||(!conflict&&day.status!=='EmergencyShutdowns'))continue;
      try {
        const published=await referenceDay(env.DB,schedule.group,date,asOf);
        if(published)reference_days.push(published);
      } catch {
        // An unreadable archive must not mask a real emergency notice.
        console.warn('schedule_reference_unavailable');
      }
    }
  }
  return {...schedule,reference_days};
}
