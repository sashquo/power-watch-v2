import test from 'node:test';
import assert from 'node:assert/strict';
import {TestDB} from './database.js';
import {manualImport} from '../src/import.js';
import handler from '../src/index.js';
const plan={verified:true,days:[{date_local:'2026-01-08',status:'ScheduleApplies',slots:[{start_utc:'2026-01-08T12:00:00.000Z',end_utc:'2026-01-08T13:00:00.000Z'}]}]};
test('Cron reminders once per revision; stale and tentative plans suppressed',async t=>{
  t.mock.timers.enable({apis:['Date'],now:Date.parse('2026-01-08T11:00:00Z')});
  const e={DB:new TestDB(),YASNO_GROUP:'1.1',YASNO_MAPPING_VERIFIED:'true'};
  await manualImport(e,plan);
  await e.DB.prepare("INSERT INTO device_state(device_id,last_known_state,last_observed_at,last_received_at) VALUES('test','POWER_ON',?,?)").bind(new Date().toISOString(),new Date().toISOString()).run();
  await handler.scheduled({},e);await handler.scheduled({},e);
  const count=await e.DB.prepare("SELECT COUNT(*) AS n FROM notification_log WHERE category='planned_start' AND canceled_at IS NULL").first();assert.equal(count.n,1);
  t.mock.timers.setTime(Date.parse('2026-01-08T12:45:00Z'));await e.DB.prepare('UPDATE schedule_meta SET fetched_at=?').bind(new Date().toISOString()).run();
  await e.DB.prepare("UPDATE device_state SET last_known_state='POWER_OFF',last_observed_at=?").bind(new Date().toISOString()).run();
  await handler.scheduled({},e);assert.equal((await e.DB.prepare("SELECT COUNT(*) AS n FROM notification_log WHERE category='planned_end' AND canceled_at IS NULL").first()).n,1);
  t.mock.timers.setTime(Date.parse('2026-01-08T14:00:00Z'));await handler.scheduled({},e);
  assert.equal((await e.DB.prepare("SELECT COUNT(*) AS n FROM notification_log WHERE category LIKE 'planned_%' AND canceled_at IS NULL").first()).n,0);
  const tentative=structuredClone(plan);tentative.days[0].status='WaitingForSchedule';t.mock.timers.setTime(Date.parse('2026-01-08T11:00:00Z'));
  const e2={DB:new TestDB()};await manualImport(e2,tentative);await handler.scheduled({},e2);assert.equal(e2.DB.notices.size,0);
});
test('YASNO HTTP 403 immediately suppresses last cached schedule and reminders',async t=>{
  t.mock.timers.enable({apis:['Date'],now:Date.parse('2026-01-08T11:00:00Z')});
  const e={DB:new TestDB(),DEVICE_TOKEN:'d'.repeat(64),YASNO_REGION_ID:'1',YASNO_DSO_ID:'1',YASNO_GROUP:'1.1',YASNO_MAPPING_VERIFIED:'true'};
  await manualImport(e,plan);await e.DB.prepare('UPDATE schedule_meta SET fetched_at=?').bind('2026-01-08T10:40:00.000Z').run();const prior=globalThis.fetch;let calls=0;globalThis.fetch=async()=>{calls++;return new Response('',{status:403});};
  try { await handler.scheduled({},e);assert.equal(calls,1);assert.ok((await e.DB.prepare('SELECT last_error FROM schedule_meta').first()).last_error);assert.equal(e.DB.notices.size,0);const response=await handler.fetch(new Request('https://example.test/v1/schedule',{headers:{Authorization:`Bearer ${e.DEVICE_TOKEN}`}}),e);assert.equal((await response.json()).state,'STALE'); }
  finally{globalThis.fetch=prior;}
});
test('Stale sensor creates one UNKNOWN warning, never a power alert',async t=>{
  t.mock.timers.enable({apis:['Date'],now:Date.parse('2026-01-08T11:00:00Z')});
  const e={DB:new TestDB()};await e.DB.prepare('INSERT INTO device_state(device_id,last_known_state,last_observed_at,last_received_at) VALUES(?,?,?,?)').bind('test-sensor','POWER_OFF','2026-01-08T10:30:00.000Z','2026-01-08T10:30:00.000Z').run();
  await handler.scheduled({},e);await handler.scheduled({},e);const notices=[...e.DB.notices.values()];assert.equal(notices.length,1);assert.equal(notices[0].category,'sensor');assert.ok(notices[0].text==='Немає даних Sensor');
});

test('Delayed cron refreshes by elapsed time, and unchanged content still advances last checked without a new revision',async t=>{
  t.mock.timers.enable({apis:['Date'],now:Date.parse('2026-10-14T09:16:03Z')});
  const e={DB:new TestDB(),DEVICE_TOKEN:'d'.repeat(64),YASNO_REGION_ID:'25',YASNO_DSO_ID:'902',YASNO_GROUP:'37.1',YASNO_MAPPING_VERIFIED:'true'};
  const payload={'37.1':{today:{date:'2026-10-14',status:'ScheduleApplies',slots:[{start:0,end:900,type:'NotPlanned'},{start:900,end:960,type:'Definite'},{start:960,end:1440,type:'NotPlanned'}]},tomorrow:{date:'2026-10-15',status:'WaitingForSchedule',slots:[]},updatedOn:'2026-10-13T18:00:00Z'}};
  const original=globalThis.fetch;let calls=0;globalThis.fetch=async url=>{if(String(url).includes('app.yasno.ua'))calls++;return Response.json(payload);};
  try {await handler.scheduled({},e);const first=await e.DB.prepare('SELECT * FROM schedule_meta').first();assert.ok(first);t.mock.timers.setTime(Date.parse('2026-10-14T09:32:05Z'));await handler.scheduled({},e);const next=await e.DB.prepare('SELECT * FROM schedule_meta').first();assert.equal(next.revision,first.revision);assert.notEqual(next.fetched_at,first.fetched_at);assert.equal(calls,2);assert.equal(next.source_updated_at,first.source_updated_at);}finally{globalThis.fetch=original;}
});
