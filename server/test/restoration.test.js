import test from 'node:test';
import assert from 'node:assert/strict';
import {randomUUID} from 'node:crypto';
import {TestDB} from './database.js';
import {restoration,cancelRestoredReminders,confirmedRestorationAt} from '../src/restoration.js';
import {receiveEvents} from '../src/ingest.js';
import handler from '../src/index.js';
import {manualImport} from '../src/import.js';
const now=Date.parse('2026-10-14T09:49:00Z'),window={start_utc:'2026-10-14T09:00:00.000Z',end_utc:'2026-10-14T10:00:00.000Z'};
const env=()=>({DB:new TestDB(),YASNO_GROUP:'37.1',YASNO_MAPPING_VERIFIED:'true'});
const event=(state,kind,at)=>({event_id:randomUUID(),device_id:'TEST',kind,state,observed_at:at,battery_percent:80,plugged:state==='POWER_ON'?1:0});
const send=(e,events)=>receiveEvents(new Request('https://test.example/v1/events',{method:'POST',body:JSON.stringify({events})}),e);
async function queue(e){await e.DB.prepare("INSERT INTO notification_log(notification_key,text,created_at,category,expires_at,context_json) VALUES('TEST-reminder','TEST',?,'planned_end',?,?)").bind(new Date(now).toISOString(),window.end_utc,JSON.stringify({group:'37.1',...window})).run();}
test('Confirmed early restoration cancels queued end reminders immediately and cron does not recreate them',async t=>{
  t.mock.timers.enable({apis:['Date'],now});const e=env();
  await manualImport(e,{verified:true,days:[{date_local:'2026-10-14',status:'ScheduleApplies',slots:[window]}]});
  await send(e,[event('POWER_OFF','startup','2026-10-14T09:35:00Z'),event('POWER_OFF','heartbeat','2026-10-14T09:40:00Z')]);await queue(e);
  await send(e,[event('POWER_ON','transition','2026-10-14T09:44:00Z')]);
  assert.ok((await e.DB.prepare("SELECT canceled_at FROM notification_log WHERE notification_key='TEST-reminder'").first()).canceled_at);
  await handler.scheduled({},e);
  assert.equal((await e.DB.prepare("SELECT count(*) n FROM notification_log WHERE category='planned_end' AND canceled_at IS NULL").first()).n,0);
});
test('ON startup/heartbeat, missing confirmation, future window and unrelated group never cancel a plan',async t=>{
  t.mock.timers.enable({apis:['Date'],now});
  for(const kind of ['startup','heartbeat']) {const e=env();await send(e,[event('POWER_OFF','heartbeat','2026-10-14T09:40:00Z'),event('POWER_ON',kind,'2026-10-14T09:44:00Z')]);await queue(e);await cancelRestoredReminders(e);assert.equal(await restoration(e,'37.1',window),null);assert.equal((await e.DB.prepare('SELECT canceled_at FROM notification_log').first()).canceled_at,null);}
  const e=env();await send(e,[event('POWER_OFF','heartbeat','2026-10-14T09:40:00Z'),event('POWER_ON','transition','2026-10-14T09:44:00Z')]);
  assert.equal(await restoration(e,'3.1',window),null);assert.equal(await restoration(e,'37.1',{...window,start_utc:'2026-10-14T09:50:00.000Z'}),null);
  await e.DB.prepare("INSERT INTO device_state(device_id,last_known_state,last_observed_at,last_received_at) VALUES('OTHER','POWER_OFF',?,?)").bind(new Date(now).toISOString(),new Date(now).toISOString()).run();assert.equal(await restoration(e,'37.1',window),null);
});
test('Later OFF prevents suppression of a future end notice',async t=>{
  t.mock.timers.enable({apis:['Date'],now});const e=env();await send(e,[event('POWER_OFF','heartbeat','2026-10-14T09:40:00Z'),event('POWER_ON','transition','2026-10-14T09:44:00Z'),event('POWER_OFF','transition','2026-10-14T09:48:00Z')]);assert.equal(await restoration(e,'37.1',window),null);
});
test('Status restoration proof rejects heartbeat ON after an OFF transition and gaps',async t=>{
  t.mock.timers.enable({apis:['Date'],now});
  for(const events of [
    [event('POWER_OFF','transition','2026-10-14T09:40:00Z'),event('POWER_ON','heartbeat','2026-10-14T09:44:00Z')],
    [event('POWER_OFF','heartbeat','2026-10-14T09:01:00Z'),event('POWER_ON','transition','2026-10-14T09:44:00Z')],
    [event('POWER_OFF','heartbeat','2026-10-14T09:35:00Z'),event('POWER_ON','transition','2026-10-14T09:38:00Z'),event('POWER_OFF','transition','2026-10-14T09:40:00Z'),event('POWER_ON','heartbeat','2026-10-14T09:44:00Z')]
  ]) {const e=env();await send(e,events);assert.equal(await confirmedRestorationAt(e,'TEST','POWER_ON'),null);assert.equal(await restoration(e,'37.1',window),null);}
  const e={...env(),ENABLE_LEGACY_VIEWER:'true',VIEWER_TOKEN:'read-only-test',DEVICE_TOKEN:'write-only-test'};
  await send(e,[event('POWER_OFF','heartbeat','2026-10-14T09:40:00Z'),event('POWER_ON','transition','2026-10-14T09:44:00Z')]);
  const response=await handler.fetch(new Request('https://test.example/v1/status',{headers:{Authorization:'Bearer read-only-test'}}),e,{});
  assert.equal(response.status,200);assert.equal((await response.json()).devices[0].last_confirmed_restoration_at,'2026-10-14T09:44:00.000Z');
});
