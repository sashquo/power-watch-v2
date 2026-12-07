import test from 'node:test';import assert from 'node:assert/strict';import {randomUUID,generateKeyPairSync} from 'node:crypto';
import {TestDB} from './database.js';import {manualImport} from '../src/import.js';import {actualContext} from '../src/actual-context.js';
import {kyivDate} from '../src/schedule.js';import {pushMessage} from '../src/push-message.js';import {flushPush} from '../src/push.js';import {receiveEvents} from '../src/ingest.js';
const today='2026-10-23',at=s=>today+'T'+s+':00.000Z';
async function fixture(t,state='POWER_ON',now=Date.parse(at('12:00')),windows=[[at('15:00'),at('17:00')]],dates=[today,'2026-10-24']) {
  t.mock.timers.enable({apis:['Date'],now});
  const e={DB:new TestDB(),YASNO_GROUP:'37.1',YASNO_MAPPING_VERIFIED:'true'};
  const days=dates.map(date_local=>({date_local,status:'ScheduleApplies',slots:windows.filter(w=>kyivDate(w[0])===date_local).map(([start_utc,end_utc])=>({start_utc,end_utc}))}));
  await manualImport(e,{verified:true,days});await e.DB.prepare("UPDATE schedule_meta SET group_id='37.1'").run();
  const event={event_id:randomUUID(),device_id:'TEST',kind:'transition',state,observed_at:new Date(now-1000).toISOString(),battery_percent:90,plugged:state==='POWER_ON'?1:0};
  await e.DB.prepare("INSERT INTO device_state(device_id,last_known_state,last_observed_at,last_received_at) VALUES('TEST',?,?,?)").bind(state,event.observed_at,event.observed_at).run();
  return {e,event,now};
}
test('Actual ON has the next today time in data and system body, without countdown',async t=>{
  const {e,event}=await fixture(t),body=await actualContext(e,event);assert.equal(body,'За графіком: вимкнуть о 18:00');
  const m=pushMessage({notification_key:'power:TEST',category:'power',text:'old text',actual_info:body},event,{}).message;
  assert.equal(m.data.title,'🟢 Світло є');assert.equal(m.data.body,body);assert.equal(m.notification.body,body);assert.ok(!body.includes('через'));
});
test('Tomorrow is explicit; early actual restoration skips the active planned outage',async t=>{
  const {e,event}=await fixture(t,'POWER_ON',Date.parse(at('16:00')),[[at('15:00'),at('17:00')],['2026-10-24T05:00:00.000Z','2026-10-24T07:00:00.000Z']]);
  assert.equal(await actualContext(e,event),'За графіком: вимкнуть завтра о 08:00');
});
test('Actual OFF reports only its active planned return, not a future unrelated outage',async t=>{
  const {e,event}=await fixture(t,'POWER_OFF',Date.parse(at('16:00')));
  assert.equal(await actualContext(e,event),'За графіком: увімкнуть о 20:00');
  await e.DB.prepare('DELETE FROM schedule_slots').run();assert.equal(await actualContext(e,event),'Повернення: час невідомий');
});
test('Off-plan loss does not borrow a later planned return',async t=>{
  const {e,event}=await fixture(t,'POWER_OFF');
  assert.equal(await actualContext(e,event),'Повернення: час невідомий');
});
test('Adjacent night intervals give one return tomorrow; Kyiv DST uses boundary instants',async t=>{
  const {e,event}=await fixture(t,'POWER_OFF',Date.parse(at('20:00')),[[at('19:00'),at('21:00')],['2026-10-23T21:00:00.000Z','2026-10-23T23:00:00.000Z']]);
  assert.equal(await actualContext(e,event),'За графіком: увімкнуть завтра о 02:00');
  t.mock.timers.setTime(Date.parse('2026-10-25T00:30:00Z'));
  await e.DB.prepare('UPDATE device_state SET last_observed_at=?').bind('2026-10-25T00:29:00.000Z').run();
  await manualImport(e,{verified:true,days:[{date_local:'2026-10-25',status:'ScheduleApplies',slots:[{start_utc:'2026-10-24T22:00:00Z',end_utc:'2026-10-25T02:00:00Z'}]}]});await e.DB.prepare("UPDATE schedule_meta SET group_id='37.1'").run();
  assert.equal(await actualContext(e,event),'За графіком: увімкнуть о 04:00');
});
test('Stale plan, stale or unmapped Sensor and other recipient group never invent a time',async t=>{
  const {e,event,now}=await fixture(t);
  assert.equal(await actualContext(e,event,'2.1'),'Наступне відключення: час невідомий');
  await e.DB.prepare("UPDATE schedule_meta SET last_error='provider_unavailable'").run();assert.equal(await actualContext(e,event),'Наступне відключення: час невідомий');
  await e.DB.prepare('UPDATE schedule_meta SET last_error=NULL,fetched_at=?').bind(new Date(now-31*60000).toISOString()).run();assert.equal(await actualContext(e,event),'Наступне відключення: час невідомий');
  await e.DB.prepare('UPDATE schedule_meta SET fetched_at=?').bind(new Date(now).toISOString()).run();
  await e.DB.prepare('UPDATE device_state SET last_observed_at=?').bind(new Date(now-16*60000).toISOString()).run();assert.equal(await actualContext(e,event),'Наступне відключення: час невідомий');
});
test('Unpublished today does not imply tomorrow is the next outage; known NoOutages is explicit',async t=>{
  const {e,event}=await fixture(t,'POWER_ON',Date.parse(at('12:00')),[['2026-10-24T05:00:00.000Z','2026-10-24T07:00:00.000Z']]);
  await e.DB.prepare("UPDATE schedule_days SET status='WaitingForSchedule' WHERE date_local=?").bind(today).run();assert.equal(await actualContext(e,event),'Наступне відключення: час невідомий');
  await e.DB.prepare("UPDATE schedule_days SET status='NoOutages' WHERE date_local=?").bind(today).run();assert.equal(await actualContext(e,event),'За графіком: вимкнуть завтра о 08:00');
  await e.DB.prepare('DELETE FROM schedule_slots').run();assert.equal(await actualContext(e,event),'Сьогодні без планових відключень');
});
const {privateKey}=generateKeyPairSync('rsa',{modulusLength:2048});
test('Dispatch reads revised plan after OAuth; a state transition cancels only future opposite reminders',async t=>{
  const {e,event,now}=await fixture(t);
  const on=event;await e.DB.prepare('INSERT INTO events(event_id,device_id,kind,state,observed_at,received_at,battery_percent,plugged) VALUES(?,?,?,?,?,?,?,?)').bind(on.event_id,on.device_id,on.kind,on.state,on.observed_at,on.observed_at,90,1).run();
  await e.DB.prepare("INSERT INTO viewer_sessions(session_hash,installation_id,created_at,expires_at,push_token,preferences) VALUES('TEST','TEST',?,?,'TEST','{}')").bind(new Date(now).toISOString(),new Date(now+3600000).toISOString()).run();
  await e.DB.prepare("INSERT INTO notification_log(notification_key,text,created_at,category,expires_at) VALUES(?,? ,?,'power',?)").bind('power:'+on.event_id,'Світло є',new Date(now).toISOString(),new Date(now+300000).toISOString()).run();
  await e.DB.prepare("INSERT INTO push_delivery(notification_key,session_hash,next_attempt_at) VALUES(?,'TEST',?)").bind('power:'+on.event_id,new Date(now).toISOString()).run();
  e.FCM_SERVICE_ACCOUNT=JSON.stringify({project_id:'TEST',client_email:randomUUID()+'@test.invalid',private_key:privateKey.export({format:'pem',type:'pkcs8'})});
  const prior=globalThis.fetch;let payload;
  globalThis.fetch=async(url,options)=>{if(url.includes('oauth2')){await e.DB.prepare('UPDATE schedule_slots SET start_utc=?').bind(at('16:00')).run();return Response.json({access_token:'TEST',expires_in:3600});}payload=JSON.parse(options.body).message;return Response.json({name:'TEST'});};
  try{await flushPush(e);assert.equal(payload.notification.body,'За графіком: вимкнуть о 19:00');await flushPush(e);assert.equal((await e.DB.prepare('SELECT attempts FROM push_delivery').first()).attempts,1);}finally{globalThis.fetch=prior;}
  const context={group:'37.1',start_utc:at('16:00'),end_utc:at('17:00'),kind:'hour-start'};
  for(const [key,category] of [['TEST-start','planned_start'],['TEST-end','planned_end']])await e.DB.prepare('INSERT INTO notification_log(notification_key,text,created_at,category,expires_at,context_json) VALUES(?,?,?,?,?,?)').bind(key,'TEST',new Date(now).toISOString(),category,new Date(now+300000).toISOString(),JSON.stringify(context)).run();
  const off={...on,event_id:randomUUID(),state:'POWER_OFF',plugged:0,observed_at:new Date(now).toISOString()};
  await receiveEvents(new Request('https://test.invalid/v1/events',{method:'POST',body:JSON.stringify({events:[off]})}),e);
  assert.ok((await e.DB.prepare("SELECT canceled_at FROM notification_log WHERE notification_key='TEST-start'").first()).canceled_at);
  assert.equal((await e.DB.prepare("SELECT canceled_at FROM notification_log WHERE notification_key='TEST-end'").first()).canceled_at,null);
  await e.DB.prepare("INSERT INTO notification_log(notification_key,text,created_at,category,expires_at,context_json) VALUES('TEST-new-start','TEST',?,'planned_start',?,?)").bind(new Date(now).toISOString(),new Date(now+300000).toISOString(),JSON.stringify(context)).run();
  t.mock.timers.setTime(now+1000);
  await receiveEvents(new Request('https://test.invalid/v1/events',{method:'POST',body:JSON.stringify({events:[{...on,event_id:randomUUID(),observed_at:new Date(now+1000).toISOString()}]})}),e);
  assert.ok((await e.DB.prepare("SELECT canceled_at FROM notification_log WHERE notification_key='TEST-end'").first()).canceled_at);
  assert.equal((await e.DB.prepare("SELECT canceled_at FROM notification_log WHERE notification_key='TEST-new-start'").first()).canceled_at,null);
});
