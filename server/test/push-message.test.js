import test from 'node:test';
import assert from 'node:assert/strict';
import {pushMessage,reminderId} from '../src/push-message.js';
import {metrics} from '../src/analytics.js';
const now=Date.parse('2026-10-15T12:00:00Z');
const p={notification_key:'power:TEST',category:'power',push_token:'TEST-ONLY',text:'⚡ Електрони знову на роботі.',expires_at:'2026-10-15T12:05:00Z'};
const context={group:'1.1',start_utc:'2026-10-15T13:00:00Z',end_utc:'2026-10-15T16:00:00Z',kind:'hour-start'};
test('Actual and test pushes have a system-renderable background notification with explicit icon/channel/tag',()=>{
  const {message:m}=pushMessage(p,{state:'POWER_ON'}, {},now);
  assert.equal(m.notification.title,'🟢 Світло є');assert.equal(m.notification.body,'');
  assert.equal(m.android.notification.channel_id,'power-events');assert.equal(m.android.notification.icon,'ic_notification');
  assert.equal(m.android.notification.tag,m.data.dedupe_id);assert.equal(m.android.priority,'HIGH');assert.equal(m.android.ttl,'60s');
  assert.equal(pushMessage({...p,category:'test'},null,{},now).message.notification.title,'🔔 Тест push');
});
test('Local and cloud planned notifications share identity across source revisions',()=>{
  const a={...p,notification_key:'reminder:revision-A',category:'planned_start',context_json:JSON.stringify(context)};
  const b={...a,notification_key:'reminder:revision-B'};
  const ma=pushMessage(a,null,{_local_scheduler:true},now).message,mb=pushMessage(b,null,{_local_scheduler:true},now).message;
  assert.equal(ma.notification,undefined);assert.equal(ma.data.dedupe_id,mb.data.dedupe_id);
  assert.equal(ma.data.dedupe_id,'plan:1.1:1792069200000:1792080000000:hour-start');
  assert.notEqual(reminderId(context),reminderId({...context,kind:'hour-end'}));assert.notEqual(reminderId(context),reminderId({...context,end_utc:'2026-10-15T17:00:00Z'}));
});
test('Older Viewers retain system planned delivery, and invalid context cannot fabricate reminder identity',()=>{
  const m=pushMessage({...p,category:'planned_end',context_json:JSON.stringify(context)},null,{},now).message;
  assert.ok(m.notification);assert.equal(reminderId({...context,start_utc:'bad'}),null);
  assert.equal(pushMessage({...p,category:'planned_end',context_json:'bad'},null,{_local_scheduler:true},now).message.data.dedupe_id,p.notification_key);
});
test('Measured ON/OFF and unknown remain disjoint; no data never becomes zero ON',()=>{
  const start=Date.parse('2026-10-15T00:00:00Z');const span=(a,b,state)=>({start:new Date(start+a*60000).toISOString(),end:new Date(start+b*60000).toISOString(),state});
  const m=metrics([span(0,90,'POWER_ON'),span(90,120,'POWER_OFF'),span(120,180,'UNKNOWN')],[],start+180*60000);
  assert.equal(m.actual_on_minutes,90);assert.equal(m.actual_outage_minutes,30);assert.equal(m.unknown_minutes,60);assert.equal(m.observed_minutes,120);
  const unknown=metrics([span(0,180,'UNKNOWN')],[],start+180*60000);assert.equal(unknown.actual_on_minutes,null);assert.equal(unknown.actual_outage_minutes,null);
});
