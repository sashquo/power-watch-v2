import test from 'node:test';
import assert from 'node:assert/strict';
import {plannedReminders} from '../src/reminders.js';
import handler from '../src/index.js';
import {manualImport} from '../src/import.js';
import {TestDB} from './database.js';
const slot={id:'TEST:2026-01-08',status:'ScheduleApplies',start_utc:'2026-01-08T12:00:00Z',end_utc:'2026-01-08T13:00:00Z'};
const at=s=>Date.parse(`2026-01-08T${s}:00Z`);
test('One-hour notices for both boundaries, no obsolete thirty-minute alert',()=>{
  const start=plannedReminders([slot],at('11:00'));assert.equal(start.length,1);assert.equal(start[0].kind,'hour-start');assert.equal(start[0].text,'Вимкнуть о 14:00');
  const end=plannedReminders([slot],at('12:00'));assert.equal(end.length,0);
  assert.equal(plannedReminders([slot],at('11:30')).length,0);
});
test('Late available plan within 5–15 minutes gets one honest near-restoration notice',()=>{
  for(const [time,minutes] of [['12:45',15],['12:50',10],['12:55',5]]) {
    const list=plannedReminders([slot],at(time));assert.equal(list.length,1);assert.equal(list[0].kind,'soon-end');assert.equal(list[0].text,'Увімкнуть о 15:00');assert.ok(Date.parse(list[0].expires_at)<=Date.parse(slot.end_utc));
  }
  assert.equal(plannedReminders([slot],at('12:44')).length,0);assert.equal(plannedReminders([slot],at('12:57')).length,0);assert.equal(plannedReminders([slot],at('13:00')).length,0);
});
test('Merged adjacent windows do not announce a fake intermediate restoration',()=>{
  const next={...slot,id:'NEXT',start_utc:slot.end_utc,end_utc:'2026-01-08T14:00:00Z'};
  assert.equal(plannedReminders([slot,next],at('12:50')).length,0);
  assert.equal(plannedReminders([slot,next],at('13:50')).length,1);
});
test('Tentative/emergency/NoOutages never get exact-time notices; Kyiv DST date uses the actual boundary',()=>{
  for(const status of ['WaitingForSchedule','EmergencyShutdowns','NoOutages'])assert.equal(plannedReminders([{...slot,status}],at('11:00')).length,0);
  const s={...slot,start_utc:'2026-03-28T21:00:00Z',end_utc:'2026-03-29T01:30:00Z'};
  const end=plannedReminders([s],Date.parse('2026-03-29T01:15:00Z'))[0];assert.equal(end.date,'2026-03-29');
});
test('Cron near-end catchup is durable and does not repeat on following minutes',async t=>{
  t.mock.timers.enable({apis:['Date'],now:at('12:49')});
  const e={DB:new TestDB(),YASNO_GROUP:'1.1',YASNO_MAPPING_VERIFIED:'true'};
  const iso=new Date().toISOString();
  await e.DB.prepare("INSERT INTO device_state(device_id,last_known_state,last_observed_at,last_received_at) VALUES('test','POWER_OFF',?,?)").bind(iso,iso).run();
  await manualImport(e,{verified:true,days:[{date_local:'2026-01-08',status:'ScheduleApplies',slots:[slot]}]});
  await handler.scheduled({},e);t.mock.timers.setTime(at('12:50'));await handler.scheduled({},e);
  const notices=[...e.DB.notices.values()].filter(n=>n.category==='planned_end');assert.equal(notices.length,1);assert.equal(notices[0].canceled_at,null);assert.equal(notices[0].text,'Увімкнуть о 15:00');
});
