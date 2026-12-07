import assert from 'node:assert/strict';
import {kyivDate,parsePlannedResponse,mergeIntervals} from '../src/schedule.js';

// Read-only verification. Supply credentials through the process environment.
const base=process.env.POWER_WATCH_URL??'https://power-watch.power-watch-worker.workers.dev';
const token=process.env.DEVICE_TOKEN;
assert.ok(new URL(base).protocol==='https:'&&token,'HTTPS URL and DEVICE_TOKEN are required');
const checks=[];
async function read(path) {
  const response=await fetch(new URL(path,base),{
    headers:{Authorization:`Bearer ${token}`},redirect:'manual',signal:AbortSignal.timeout(35000)
  });
  assert.equal(response.status,200,`Request failed for ${path.split('?')[0]}`);
  return response.json();
}
function check(name,condition) {
  assert.ok(condition,name);
  checks.push(name);
}

check('service_healthy',(await read('/health')).ok===true);
const denied=await fetch(new URL('/v1/schedule',base),{redirect:'manual',signal:AbortSignal.timeout(12000)});
check('authentication_required',denied.status===401);
const schedule=await read('/v1/schedule');
check('current_schedule_fresh',schedule.state==='FRESH'&&!schedule.source_error);
const age=Date.now()-Date.parse(schedule.fetched_at);
check('checked_within_30_minutes',age>=0&&age<30*60000);
const date=kyivDate(new Date().toISOString());
const today=schedule.days.find(day=>day.date_local===date);
check('published_plan_for_today',['ScheduleApplies','NoOutages'].includes(today?.status));
check('correct_source_provenance',schedule.days.every(day=>day.source===today.source)&&schedule.slots.every(slot=>slot.source===today.source));
const slots=schedule.slots.filter(slot=>slot.date_local===date);
const duration=items=>mergeIntervals(items).reduce((sum,slot)=>sum+(Date.parse(slot.end_utc)-Date.parse(slot.start_utc))/60000,0);
const timeline=await read(`/v1/timeline?date=${date}`);
check('timeline_uses_current_plan',timeline.date_local===date&&timeline.plan_basis==='current'&&timeline.day_status===today.status);
check('timeline_duration_matches_plan',timeline.planned_outage_minutes===duration(slots));
if(today.source==='YASNO') {
  const source=await fetch('https://app.yasno.ua/api/blackout-service/public/shutdowns/regions/25/dsos/902/planned-outages',{
    headers:{Accept:'application/json'},redirect:'manual',signal:AbortSignal.timeout(12000)
  });
  assert.equal(source.status,200,'Public source check failed');
  const normalized=parsePlannedResponse(await source.json(),schedule.group);
  check('fallback_matches_public_source',JSON.stringify(slots.map(slot=>[slot.start_utc,slot.end_utc]))===
    JSON.stringify(normalized.slots.filter(slot=>slot.date_local===date).map(slot=>[slot.start_utc,slot.end_utc])));
}
console.log(JSON.stringify({passed:checks.length,checks,group:schedule.group,source:today.source,date}));
