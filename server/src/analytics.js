import {GRID_ID,selectedDevice} from './grid.js';
import { archivedPlan,kyivMinuteToUtc, kyivDate,mergeIntervals } from './schedule.js';
export {mergeIntervals} from './schedule.js';
import {comparePlan} from './comparison.js';
import {defaultGroup,groupRevisionQuery,groupSnapshot,matchesScheduleGroup} from './locations.js';
export const OBSERVATION_WINDOW = 15 * 60_000;
export const iso = ms => new Date(ms).toISOString();
export function validDate(value) {
  return typeof value==='string' && value>='1900-01-01' && value<'9999-01-01' && /^\d{4}-\d{2}-\d{2}$/.test(value ?? '') && !Number.isNaN(Date.parse(value)) && iso(Date.parse(value)).slice(0,10) === value;
}
export function nextDate(date, days = 1) { return iso(Date.parse(date) + days * 86400_000).slice(0,10); }
export function dayBounds(date) {
  if (!validDate(date)) throw new Error('invalid_date');
  return [Date.parse(kyivMinuteToUtc(date,0)), Date.parse(kyivMinuteToUtc(nextDate(date),0))];
}
// Only bounded, corroborated observation intervals count toward actual totals.
// A restart, missing heartbeat or unannounced change makes the interval UNKNOWN.
// The trailing interval after the last observation is unmeasured, even when status is live.
export function deriveTimeline(events, start, end, now = Date.now()) {
  const rows = [...events].filter(e => Number.isFinite(Date.parse(e.observed_at)) && Date.parse(e.observed_at) <= now)
    .sort((a,b) => a.observed_at.localeCompare(b.observed_at) || a.event_id.localeCompare(b.event_id));
  const conflicts=new Set();
  for(let i=1;i<rows.length;i++)if(rows[i].observed_at===rows[i-1].observed_at&&rows[i].state!==rows[i-1].state)conflicts.add(rows[i].observed_at);
  const segments = [];
  function add(a,b,state,confidence='unknown') {
    a = Math.max(start,a); b = Math.min(end,b);
    if (b <= a) return;
    const previous = segments.at(-1);
    if (previous && previous.state === state && previous.confidence === confidence && previous.end === iso(a)) previous.end = iso(b);
    else segments.push({start:iso(a),end:iso(b),state,confidence});
  }
  let cursor = start;
  for (let i=0;i<rows.length-1;i++) {
    const a=Date.parse(rows[i].observed_at), b=Date.parse(rows[i+1].observed_at);
    if (b <= start || a >= end || b <= a) continue;
    add(cursor,a,'UNKNOWN');
    const reliable = rows[i].state!=='UNKNOWN' && rows[i+1].state!=='UNKNOWN' && !conflicts.has(rows[i].observed_at) && !conflicts.has(rows[i+1].observed_at) && b-a <= (rows[i].device_id===GRID_ID?90000:OBSERVATION_WINDOW) && rows[i+1].kind !== 'startup' &&
      (rows[i].state === rows[i+1].state || rows[i+1].kind === 'transition');
    add(a,b,reliable ? rows[i].state : 'UNKNOWN',reliable ? 'inferred' : 'unknown');
    cursor=Math.max(cursor,b);
  }
  add(cursor,end,'UNKNOWN');
  if (!segments.length) add(start,end,'UNKNOWN');
  return segments;
}
export function metrics(segments, planned=[], now=Date.now()) {
  let off=0,unknown=0,on=0,count=0,longest=0,overlap=0;
  const windows=mergeIntervals(planned);
  for (const s of segments) {
    const a=Date.parse(s.start),b=Math.min(Date.parse(s.end),now),duration=Math.max(0,b-a);
    if (s.state==='POWER_OFF') {
      off+=duration; if(duration>0) count++; longest=Math.max(longest,duration);
      for (const p of windows) overlap+=Math.max(0,Math.min(b,Date.parse(p.end_utc))-Math.max(a,Date.parse(p.start_utc)));
    } else if(s.state==='POWER_ON') on+=duration; else unknown+=duration;
  }
  return {actual_on_minutes:(on+off)===0?null:on/60000,actual_outage_minutes:(on+off)===0?null:off/60000,observed_minutes:(on+off)/60000,
    unknown_minutes:unknown/60000,outage_count:count,longest_outage_minutes:longest/60000,
    planned_overlap_minutes:overlap/60000,unplanned_observed_minutes:(off-overlap)/60000};
}
function dayEvents(events,start,end) {
  const from=iso(start),to=iso(end);
  const lower=target=>{let a=0,b=events.length;while(a<b){const m=(a+b)>>>1;if(events[m].observed_at<target)a=m+1;else b=m;}return a;};
  let first=lower(from),last=lower(to);
  if(first>0)first=lower(events[first-1].observed_at);
  const after=events[last]?.observed_at;
  while(last<events.length&&events[last].observed_at===after)last++;
  return events.slice(first,last);
}
export async function loadRange(env,from,to,deviceId) {
  const [start]=dayBounds(from),[,end]=dayBounds(to);
  const chosen=selectedDevice(env);
  const group=defaultGroup(env);
  const mapped=!!deviceId&&(deviceId!==GRID_ID||chosen===GRID_ID)&&!!group&&(!env.SCHEDULE_CONTEXT||env.SCHEDULE_CONTEXT.group===group)&&
    (chosen?deviceId===chosen:!!await env.DB.prepare(`SELECT 1 FROM device_state WHERE device_id=?
      AND NOT EXISTS(SELECT 1 FROM device_state WHERE device_id NOT IN (?,?))`).bind(deviceId,deviceId,GRID_ID).first());
  const observations=env.DB.prepare(`SELECT e.event_id,e.device_id,e.observed_at,e.kind,
      CASE WHEN c.event_id IS NULL THEN e.state ELSE 'UNKNOWN' END AS state
    FROM events e LEFT JOIN grid_conflicts c USING(event_id) WHERE device_id=?
    AND observed_at>=coalesce((SELECT max(observed_at) FROM events WHERE device_id=? AND observed_at<?),?)
    AND observed_at<=coalesce((SELECT min(observed_at) FROM events WHERE device_id=? AND observed_at>=?),?)
    ORDER BY observed_at,event_id`).bind(deviceId,deviceId,iso(start),iso(start),deviceId,iso(end),iso(end)).all();
  if(env.SCHEDULE_CONTEXT) {
    const [events,plan]=await Promise.all([observations,groupSnapshot(env,env.SCHEDULE_CONTEXT.group,from,to)]);
    return {mapped,events:events.results,...plan};
  }
  const [events,[m,days,slots,history]]=await Promise.all([
    observations,
    env.DB.batch([
      env.DB.prepare('SELECT * FROM schedule_meta WHERE singleton=1'),
      env.DB.prepare('SELECT * FROM schedule_days WHERE date_local>=? AND date_local<=?').bind(from,to),
      env.DB.prepare('SELECT * FROM schedule_slots WHERE date_local>=? AND date_local<=? ORDER BY start_utc').bind(from,to),
      group?groupRevisionQuery(env,group,from,to):env.DB.prepare(`WITH ranked AS (
      SELECT r.*,json_extract(j.value,'$.date_local') AS date_local,
        ROW_NUMBER() OVER(PARTITION BY json_extract(j.value,'$.date_local') ORDER BY r.fetched_at DESC,r.rowid DESC) AS rank
      FROM schedule_revisions r,json_each(CASE WHEN json_valid(r.days_json) THEN r.days_json END) j
      WHERE CASE WHEN j.type='object' THEN json_extract(j.value,'$.date_local') END BETWEEN ? AND ?)
      SELECT * FROM ranked WHERE rank=1`).bind(from,to)
    ])
  ]);
  const revisions=history.results;
  const meta=m.results[0];
  if(!matchesScheduleGroup(meta,group))return {mapped,events:events.results,...await groupSnapshot(env,group,from,to)};
  return {mapped,events:events.results,meta,days:days.results,slots:slots.results,revisions};
}
export async function loadTimeline(env,date,deviceId,now=Date.now(),snapshot=null) {
  snapshot??=await loadRange(env,date,date,deviceId);
  const [start,end]=dayBounds(date);
  const rows=dayEvents(snapshot.events,start,end);
  const days=snapshot.days.find(d=>d.date_local===date);
  const {meta}=snapshot;
  const archive=snapshot.revisions.find(r=>r.date_local===date);
  // Historical plans are read from immutable revisions, rather than silently disappearing on next poll.
  const history=days?null:archivedPlan(archive);
  const saved=history?archive:null;
  const day=days??history?.days.find(d=>d.date_local===date);
  const slots=(history?.slots??snapshot.slots).filter(s=>s.date_local===date);
  const age=now-Date.parse(meta?.fetched_at);
  const fresh=date>=kyivDate(iso(now))&&!!days&&!!meta&&!meta.last_error&&age>=0&&age<30*60_000;
  const scheduleState=!day?'UNAVAILABLE':date<kyivDate(iso(now))?'HISTORICAL':!fresh?'STALE':day.status;
  const planned=mergeIntervals(slots);
  const segments=deriveTimeline(rows,start,end,now);
  const usablePlan=['ScheduleApplies','NoOutages'].includes(day?.status);
  const changedAt=archive?.fetched_at??null;
  const basis=!usablePlan?'none':date<kyivDate(iso(now))?'archived':fresh?'current':'saved';
  const comparable=usablePlan&&snapshot.mapped===true;
  const m=metrics(segments,comparable?planned:[],now);
  if(!comparable){m.planned_overlap_minutes=null;m.unplanned_observed_minutes=null;}
  return {api_version:1,date_local:date,timezone:'Europe/Kyiv',device_id:deviceId,start:iso(start),end:iso(end),
    measured_until:iso(Math.min(now,end)),segments,planned, schedule_state:scheduleState,day_status:day?.status??null,
    schedule_fetched_at:saved?.fetched_at??meta?.fetched_at??null,
    schedule_checked_at:saved?.fetched_at??meta?.fetched_at??null,
    schedule_changed_at:changedAt??null,source_updated_at:saved?null:meta?.source_updated_at??null,schedule_verified:fresh,plan_basis:basis,
    comparison:comparePlan(rows,segments,comparable?planned:[],now,comparable?basis:'none'),
    revision:archive?.id??meta?.revision??null,...m,
    planned_outage_minutes:usablePlan?(planned.reduce((n,s)=>n+Date.parse(s.end_utc)-Date.parse(s.start_utc),0)/60000):null};
}
