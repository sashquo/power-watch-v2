import assert from 'node:assert/strict';
import {randomUUID} from 'node:crypto';
const base='http://127.0.0.1:8787';
const device='local-test-device-token-'.repeat(3),admin='local-test-admin-token-'.repeat(3);
async function req(path,token='',method='GET',body) {
  return fetch(base+path,{method,headers:{Authorization:`Bearer ${token}`,'Content-Type':'application/json'},body:body?JSON.stringify(body):undefined});
}
assert.equal((await req('/health')).status,200);
assert.equal((await req('/v1/status')).status,401);
const code=await(await req('/v1/admin/pairing-code',admin,'POST')).json();assert.ok(code.code);
const pairing=await req('/v1/viewer/pair','','POST',{code:code.code,installation_id:randomUUID()});assert.equal(pairing.status,201);const {token}=await pairing.json();
assert.equal((await req('/v1/events',token,'POST',{events:[]})).status,401);
const event={event_id:randomUUID(),device_id:'local-smoke-sensor',kind:'startup',state:'POWER_ON',observed_at:new Date(Date.now()-60000).toISOString(),battery_percent:85,plugged:1};
for(let i=0;i<2;i++)assert.equal((await req('/v1/events',device,'POST',{events:[event]})).status,200);
const status=await(await req('/v1/status',token)).json();assert.equal(status.devices.find(d=>d.device_id===event.device_id).effective_state,'POWER_ON');
const t=await(await req('/v1/timeline?device_id=local-smoke-sensor',token)).json();assert.equal(t.actual_outage_minutes,null);assert.equal(t.schedule_state,'UNAVAILABLE');
const events=await(await req('/v1/events?limit=100',token)).json();assert.equal(events.events.filter(e=>e.event_id===event.event_id).length,1);
const analytics=await req(`/v1/analytics?from=${t.date_local}&to=${t.date_local}&device_id=local-smoke-sensor`,token);assert.equal(analytics.status,200);
const from=new Date(Date.parse(t.date_local+'T00:00:00Z')-30*86400000).toISOString().slice(0,10);
const month=await req(`/v1/analytics?from=${from}&to=${t.date_local}&device_id=local-smoke-sensor`,token);assert.equal(month.status,200);assert.equal((await month.json()).days.length,31);
const batchId='smoke-batch-'+randomUUID();
const batch=Array.from({length:50},(_,i)=>({...event,event_id:randomUUID(),device_id:batchId,kind:i?'heartbeat':'startup',observed_at:new Date(Date.now()-600000+i*9000).toISOString()}));
const ingest=await req('/v1/events',device,'POST',{events:batch});assert.equal(ingest.status,200);assert.equal((await ingest.json()).accepted,50);
// Explicit local test fixtures; these are not official schedules or a household group.
for(const date of ['2001-01-08','2001-01-09']) {
  const imported=await req('/v1/admin/schedule',admin,'POST',{verified:true,days:[{date_local:date,status:'ScheduleApplies',slots:[{start_utc:date+'T12:00:00Z',end_utc:date+'T13:00:00Z'}]}]});assert.equal(imported.status,201);
}
const historical=await req('/v1/analytics?from=2001-01-01&to=2001-01-31&device_id=local-smoke-sensor',token);assert.equal(historical.status,200);
const archived=(await historical.json()).days.find(d=>d.date_local==='2001-01-08');assert.equal(archived.planned_outage_minutes,60);assert.ok(archived.revision);
assert.equal((await req('/v1/viewer/preferences',token,'PATCH',{power:false})).status,200);
assert.equal((await req('/v1/viewer/push-token',token,'POST',{token:'local-fake-registration-for-smoke-only'})).status,200);
assert.equal((await req('/v1/viewer/session',token,'DELETE')).status,200);
assert.equal((await req('/v1/status',token)).status,401);
console.log('Local Worker + D1 smoke passed: health, auth, pairing, least privilege, ingest dedupe, 50-event batch, status, timeline, 31-day analytics, historical revision test fixtures, preferences, registration, revoke. No cloud or Firebase messages sent.');
