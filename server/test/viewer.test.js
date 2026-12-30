import test from 'node:test';
import assert from 'node:assert/strict';
import {randomUUID} from 'node:crypto';
import handler from '../src/index.js';
import {TestDB} from './database.js';
import {deriveTimeline,metrics,dayBounds} from '../src/analytics.js';
import {hash} from '../src/security.js';
const date='2026-01-08',[start,end]=dayBounds(date);
const evt=(minute,state='POWER_OFF',kind='heartbeat')=>({event_id:randomUUID(),kind,state,observed_at:new Date(start+minute*60000).toISOString()});
test('Reliable off interval measured; stale gap and trailing period excluded',()=>{
  const timeline=deriveTimeline([evt(0,'POWER_ON','startup'),evt(5,'POWER_OFF','transition'),evt(10),evt(40),evt(45,'POWER_ON','transition')],start,start+50*60000,end);
  const m=metrics(timeline,[],end);assert.equal(m.actual_outage_minutes,10);assert.equal(m.unknown_minutes,35);assert.equal(m.outage_count,2);
});
test('Restart or heartbeat with changed state never invents outage onset',()=>{
  const t=deriveTimeline([evt(0,'POWER_ON'),evt(5,'POWER_OFF','startup'),evt(10,'POWER_ON')],start,start+10*60000,end);
  assert.equal(metrics(t,[],end).actual_outage_minutes,null);
});
test('Overnight reliable interval clipped at midnight',()=>{
  const t=deriveTimeline([evt(-5),evt(5)],start,start+10*60000,end);
  assert.equal(metrics(t,[],end).actual_outage_minutes,5);
});
test('Kyiv DST local day length is 23/25 hours',()=>{
  const spring=dayBounds('2026-03-29'),fall=dayBounds('2026-10-25');
  assert.equal((spring[1]-spring[0])/3600000,23);assert.equal((fall[1]-fall[0])/3600000,25);
});
test('Plan overlaps count once',()=>{
  const t=deriveTimeline([evt(0),evt(10)],start,start+10*60000,end);
  const p=[{start_utc:new Date(start).toISOString(),end_utc:new Date(start+8*60000).toISOString()},{start_utc:new Date(start+5*60000).toISOString(),end_utc:new Date(start+10*60000).toISOString()}];
  assert.equal(metrics(t,p,end).planned_overlap_minutes,10);
});
function env(){return {DB:new TestDB(),DEVICE_TOKEN:'d'.repeat(64),ADMIN_TOKEN:'a'.repeat(64)};}
async function req(e,path,method='GET',token='',body){return handler.fetch(new Request('https://example.test'+path,{method,headers:{Authorization:`Bearer ${token}`,'Content-Type':'application/json'},body:body?JSON.stringify(body):undefined}),e);}
async function paired(e){const code=await(await req(e,'/v1/admin/pairing-code','POST',e.ADMIN_TOKEN)).json();const res=await req(e,'/v1/viewer/pair','POST','',{code:code.code,installation_id:randomUUID()});assert.equal(res.status,201);return (await res.json()).token;}
test('One-time pairing hashed, isolated rights, revocation and push registration',async()=>{
  const e=env(),token=await paired(e);
  assert.equal((await req(e,'/v1/timeline?date=2026-01-08','GET',token)).status,200);
  assert.equal((await req(e,'/v1/events','POST',token,{events:[]})).status,401);
  assert.equal((await req(e,'/v1/admin/pairing-code','POST',token)).status,401);
  assert.equal((await req(e,'/v1/viewer/push-token','POST',token,{token:'push-token:'.repeat(5)})).status,200);
  assert.equal((await req(e,'/v1/viewer/preferences','PATCH',token,{power:false})).status,200);
  const row=await e.DB.prepare('SELECT * FROM viewer_sessions').first();assert.equal(row.session_hash,await hash(token));assert.ok(!JSON.stringify(row).includes(token));
  assert.equal((await req(e,'/v1/viewer/session','DELETE',token)).status,200);
  assert.equal((await req(e,'/v1/status','GET',token)).status,401);
});
test('Pair code single-use and expired codes fail',async()=>{
  const e=env(),code=(await(await req(e,'/v1/admin/pairing-code','POST',e.ADMIN_TOKEN)).json()).code;
  const body={code,installation_id:randomUUID()};assert.equal((await req(e,'/v1/viewer/pair','POST','',body)).status,201);assert.equal((await req(e,'/v1/viewer/pair','POST','',body)).status,401);
  const expired='e'.repeat(64);await e.DB.prepare('INSERT INTO pairing_codes(code_hash,expires_at) VALUES(?,?)').bind(await hash(expired),'2000-01-01T00:00:00.000Z').run();
  assert.equal((await req(e,'/v1/viewer/pair','POST','',{code:expired,installation_id:randomUUID()})).status,401);
});
test('Invalid date/range/preference rejected; auth rate limited',async t=>{
  t.mock.timers.enable({apis:['Date'],now:Date.parse('2026-10-10T12:00:30Z')});
  const e=env(),token=await paired(e);
  assert.equal((await req(e,'/v1/timeline?date=2026-02-30','GET',token)).status,422);
  assert.equal((await req(e,'/v1/analytics?from=2026-01-01&to=2026-03-01','GET',token)).status,422);
  assert.equal((await req(e,'/v1/viewer/preferences','PATCH',token,{recipient:'bad'})).status,422);
  for(let i=0;i<31;i++)await req(e,'/v1/status','GET','wrong');
  assert.equal((await req(e,'/v1/status','GET','wrong')).status,429);
});
test('Timeline response ETag and unknown data contract',async()=>{
  const e=env(),token=await paired(e),res=await req(e,'/v1/timeline?date=2026-01-08','GET',token);
  const body=await res.json();assert.equal(body.actual_outage_minutes,null);assert.equal(body.schedule_state,'UNAVAILABLE');assert.equal(body.segments[0].state,'UNKNOWN');
  const cached=await handler.fetch(new Request('https://example.test/v1/timeline?date=2026-01-08',{headers:{Authorization:`Bearer ${token}`,'If-None-Match':res.headers.get('ETag')}}),e);assert.equal(cached.status,304);
});
test('Compressed edge weak ETags and validator lists revalidate without bypassing auth',async()=>{
  const e=env(),token=await paired(e),path='https://example.test/v1/timeline?date=2026-01-08';
  const original=await handler.fetch(new Request(path,{headers:{Authorization:`Bearer ${token}`}}),e),etag=original.headers.get('ETag');
  for(const validator of [`W/${etag}`,`"different", W/${etag}`,'*']) {
    const response=await handler.fetch(new Request(path,{headers:{Authorization:`Bearer ${token}`,'If-None-Match':validator}}),e);
    assert.equal(response.status,304);assert.equal(await response.text(),'');
  }
  const changed=await handler.fetch(new Request(path,{headers:{Authorization:`Bearer ${token}`,'If-None-Match':'W/"different"'}}),e);assert.equal(changed.status,200);
  const denied=await handler.fetch(new Request(path,{headers:{'If-None-Match':'*'}}),e);assert.equal(denied.status,401);
});
test('Verified manual import is private, validates boundaries, saves revision and cancels old reminders',async()=>{
  const e=env(),now=Date.now(),date=new Intl.DateTimeFormat('sv-SE',{timeZone:'Europe/Kyiv'}).format(new Date(now));
  const [a,b]=dayBounds(date);
  const data={verified:true,days:[{date_local:date,status:'ScheduleApplies',slots:[{start_utc:new Date(a+3600000).toISOString(),end_utc:new Date(a+7200000).toISOString()}]}]};
  assert.equal((await req(e,'/v1/admin/schedule','POST',e.DEVICE_TOKEN,data)).status,401);
  assert.equal((await req(e,'/v1/admin/schedule','POST',e.ADMIN_TOKEN,{...data,verified:false})).status,422);
  assert.equal((await req(e,'/v1/admin/schedule','POST',e.ADMIN_TOKEN,data)).status,201);
  const token=await paired(e),t=await(await req(e,`/v1/timeline?date=${date}`,'GET',token)).json();assert.equal(t.planned_outage_minutes,60);assert.equal(t.planned[0].source,'MANUAL');
  const old=t.revision;await e.DB.prepare('INSERT INTO notification_log(notification_key,text,created_at,category,revision) VALUES(?,?,?,?,?)').bind('old','test',new Date().toISOString(),'planned_start',old).run();
  data.days[0].slots[0].end_utc=new Date(a+10800000).toISOString();await req(e,'/v1/admin/schedule','POST',e.ADMIN_TOKEN,data);
  assert.ok((await e.DB.prepare('SELECT canceled_at FROM notification_log WHERE notification_key=?').bind('old').first()).canceled_at);
  assert.equal((await e.DB.prepare('SELECT COUNT(*) AS count FROM schedule_revisions').first()).count,2);
});
test('31-day analytics stays within a fixed query budget and joins overnight OFF',async()=>{
  const e=env(),token=await paired(e);
  const start=dayBounds('2026-01-08')[0];
  for(let i=-15;i<=15;i+=5)await e.DB.prepare('INSERT INTO events(event_id,device_id,kind,state,observed_at,received_at,battery_percent,plugged) VALUES(?,?,?,?,?,?,?,?)').bind(randomUUID(),'range-test','heartbeat','POWER_OFF',new Date(start+i*60000).toISOString(),'2026-01-08T00:00:00.000Z',50,0).run();
  e.DB.queries=0;
  const response=await req(e,'/v1/analytics?from=2026-01-01&to=2026-01-31&device_id=range-test','GET',token);assert.equal(response.status,200);
  const data=await response.json();assert.equal(data.days.length,31);assert.equal(data.totals.actual_outage_minutes,30);assert.equal(data.totals.outage_count,1);assert.equal(data.totals.longest_outage_minutes,30);assert.ok(e.DB.queries<=7,`queries=${e.DB.queries}`);
});
test('Conflicting observations on either side of a day stay unknown in both timeline and analytics',async()=>{
  const e=env(),token=await paired(e);
  const insert=e.DB.prepare('INSERT INTO events(event_id,device_id,kind,state,observed_at,received_at,battery_percent,plugged) VALUES(?,?,?,?,?,?,?,?)');
  const points=[[-5,'POWER_ON'],[-5,'POWER_OFF'],[5,'POWER_OFF'],[1435,'POWER_OFF'],[1445,'POWER_OFF'],[1445,'POWER_ON']];
  for(const [i,[minute,state]] of points.entries()) {
    const at=new Date(start+minute*60000).toISOString();
    const id=`00000000-0000-4000-8000-00000000000${i}`;
    await insert.bind(id,'midnight-test','heartbeat',state,at,at,60,state==='POWER_ON'?1:0).run();
  }
  const timeline=await(await req(e,`/v1/timeline?date=${date}&device_id=midnight-test`,'GET',token)).json();
  const range=await(await req(e,`/v1/analytics?from=${date}&to=2026-01-09&device_id=midnight-test`,'GET',token)).json();
  for(const day of [timeline,range.days[0]]) {
    assert.equal(day.actual_outage_minutes,null);
    assert.equal(day.unknown_minutes,1440);
  }
});
test('Summary and status both reject a future or conflicting latest Sensor observation',async t=>{
  t.mock.timers.enable({apis:['Date'],now:start+60*60000});
  const e=env();
  const observation=async(minute,state)=>req(e,'/v1/events','POST',e.DEVICE_TOKEN,
    {events:[{...evt(minute,state),device_id:'summary-test',battery_percent:70,plugged:state==='POWER_ON'?1:0}]});
  assert.equal((await observation(61,'POWER_ON')).status,200);
  for(const path of ['/v1/status',`/v1/summary?date=${date}`]) {
    const body=await(await req(e,path,'GET',e.DEVICE_TOKEN)).json();
    assert.equal(body.devices[0].effective_state,'UNKNOWN');
  }
  t.mock.timers.setTime(start+62*60000);
  assert.equal((await observation(61,'POWER_OFF')).status,200);
  for(const path of ['/v1/status',`/v1/summary?date=${date}`]) {
    const body=await(await req(e,path,'GET',e.DEVICE_TOKEN)).json();
    assert.equal(body.devices[0].effective_state,'UNKNOWN');
  }
});
test('A-B-A schedule revisions preserve each occurrence and cancel earlier reminders',async()=>{
  const e=env(),a={verified:true,days:[{date_local:'2026-01-08',status:'ScheduleApplies',slots:[{start_utc:'2026-01-08T12:00:00Z',end_utc:'2026-01-08T13:00:00Z'}]}]},b=structuredClone(a);
  b.days[0].slots[0].end_utc='2026-01-08T14:00:00Z';
  const importPlan=async p=>(await(await req(e,'/v1/admin/schedule','POST',e.ADMIN_TOKEN,p)).json());
  const first=await importPlan(a),second=await importPlan(b),third=await importPlan(a);
  assert.notEqual(first.revision,third.revision);assert.equal(first.content_hash,third.content_hash);
  assert.equal((await e.DB.prepare('SELECT COUNT(*) AS count FROM schedule_revisions').first()).count,3);
  const fourth=await importPlan(a);assert.equal(fourth.revision,third.revision);
  await e.DB.prepare('UPDATE schedule_revisions SET fetched_at=?').bind('2026-01-08T12:00:00.000Z').run();
  // A later day's poll must not replace the historical revision's provenance.
  const later={verified:true,days:[{date_local:'2026-01-09',status:'WaitingForSchedule',slots:[]}]};
  await importPlan(later);
  const token=await paired(e),range=await(await req(e,'/v1/analytics?from=2026-01-08&to=2026-01-09','GET',token)).json();
  const archived=range.days[0],saved=await e.DB.prepare('SELECT fetched_at FROM schedule_revisions WHERE id=?').bind(third.revision).first();
  assert.equal(archived.revision,third.revision);assert.equal(archived.schedule_fetched_at,saved.fetched_at);assert.equal(archived.planned_outage_minutes,60);
});
