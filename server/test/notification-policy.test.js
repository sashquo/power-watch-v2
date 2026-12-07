import test from 'node:test';import assert from 'node:assert/strict';import {randomUUID,generateKeyPairSync} from 'node:crypto';
import {createServer} from 'node:http';
import {TestDB} from './database.js';import {manualImport} from '../src/import.js';import {receiveEvents} from '../src/ingest.js';
import {plannedAllowed,sensorState,deliveryAllowed,cancelInvalidPlanned} from '../src/notification-policy.js';
import {flushPush,queuePush} from '../src/push.js';import {pushMessage} from '../src/push-message.js';
const now=Date.parse('2026-10-23T12:00:00Z'),iso=m=>new Date(now+m*60000).toISOString();
async function fixture(state='POWER_ON') {
  const e={DB:new TestDB(),YASNO_GROUP:'37.1',YASNO_MAPPING_VERIFIED:'true'};
  const c={group:'37.1',start_utc:iso(60),end_utc:iso(180),kind:'hour-start'};
  await manualImport(e,{verified:true,days:[{date_local:'2026-10-23',status:'ScheduleApplies',slots:[c]}]});
  await e.DB.prepare("UPDATE schedule_meta SET group_id='37.1'").run();
  await e.DB.prepare('INSERT INTO device_state(device_id,last_known_state,last_observed_at,last_received_at) VALUES(?,?,?,?)').bind('TEST',state,iso(-1),iso(-1)).run();
  await ingest(e,[event(state,'heartbeat',-1)]);return {e,c};
}
const event=(state,kind,minute)=>({event_id:randomUUID(),device_id:'TEST',state,kind,observed_at:iso(minute),battery_percent:80,plugged:state==='POWER_ON'?1:0});
const ingest=(e,events)=>receiveEvents(new Request('https://test.invalid/v1/events',{method:'POST',body:JSON.stringify({events})}),e);
async function notice(e,c,key='TEST-plan') {
  await e.DB.prepare("INSERT INTO notification_log(notification_key,text,created_at,category,expires_at,context_json) VALUES(?,?,?,'planned_start',?,?)").bind(key,'old joke must not survive',iso(0),iso(5),JSON.stringify(c)).run();
  return e.DB.prepare('SELECT * FROM notification_log WHERE notification_key=?').bind(key).first();
}
test('Sensor ON permits only future planned OFF; OFF permits only future planned ON',async t=>{
  t.mock.timers.enable({apis:['Date'],now});const {e,c}=await fixture();
  assert.equal(await plannedAllowed(e,'planned_start',c),true);assert.equal(await plannedAllowed(e,'planned_end',c),false);
  await ingest(e,[event('POWER_OFF','transition',-.5)]);
  assert.equal(await plannedAllowed(e,'planned_start',c),false);assert.equal(await plannedAllowed(e,'planned_end',c),true);
  assert.equal(await plannedAllowed(e,'planned_end',{...c,end_utc:iso(0)}),false);
});
test('Stale, absent, future, conflicting or unmapped Sensor never justifies a planned notification',async t=>{
  t.mock.timers.enable({apis:['Date'],now});const {e,c}=await fixture();
  for(const at of [iso(-16),iso(1)]){await e.DB.prepare('UPDATE device_state SET last_observed_at=?').bind(at).run();assert.equal(await plannedAllowed(e,'planned_start',c),false);}
  await e.DB.prepare('UPDATE device_state SET last_observed_at=?').bind(iso(-1)).run();
  await ingest(e,[event('POWER_OFF','heartbeat',-1)]);assert.equal(await sensorState(e,'37.1'),null);
  await e.DB.prepare('DELETE FROM events').run();assert.equal(await plannedAllowed(e,'planned_start',{...c,group:'2.1'}),false);
  await e.DB.prepare("INSERT INTO device_state(device_id,last_known_state,last_observed_at,last_received_at) VALUES('SECOND','POWER_ON',?,?)").bind(iso(-1),iso(-1)).run();assert.equal(await sensorState(e,'37.1'),null);
  await e.DB.prepare('DELETE FROM device_state').run();assert.equal(await sensorState(e,'37.1'),null);
});
test('Changed window or unavailable source invalidates a queued alarm even if Sensor is ON',async t=>{
  t.mock.timers.enable({apis:['Date'],now});const {e,c}=await fixture();
  const p=await notice(e,c);assert.equal(await deliveryAllowed(e,p,null),true);
  await e.DB.prepare('UPDATE schedule_slots SET end_utc=?').bind(iso(200)).run();assert.equal(await deliveryAllowed(e,p,null),false);
  await cancelInvalidPlanned(e);assert.ok((await e.DB.prepare('SELECT canceled_at FROM notification_log').first()).canceled_at);
  await e.DB.prepare("UPDATE schedule_meta SET last_error='provider_unavailable'").run();assert.equal(await plannedAllowed(e,'planned_start',{...c,end_utc:iso(200)}),false);
});
test('Appending an adjacent outage invalidates the old partial end; only the merged boundary is current',async t=>{
  t.mock.timers.enable({apis:['Date'],now});const {e,c}=await fixture();
  await e.DB.prepare("INSERT INTO schedule_slots(id,date_local,start_minute,end_minute,start_utc,end_utc,status,source) VALUES('TEST-next','2026-10-23',0,1,?,?,'ScheduleApplies','TEST')").bind(c.end_utc,iso(240)).run();
  assert.equal(await plannedAllowed(e,'planned_start',c),false);
  assert.equal(await plannedAllowed(e,'planned_start',{...c,end_utc:iso(240)}),true);
});
test('Startup and heartbeat cancel contradictory plans without fabricating factual changes',async t=>{
  t.mock.timers.enable({apis:['Date'],now});const {e,c}=await fixture();
  await notice(e,c);await ingest(e,[event('POWER_OFF','heartbeat',-.5)]);
  assert.ok((await e.DB.prepare("SELECT canceled_at FROM notification_log WHERE notification_key='TEST-plan'").first()).canceled_at);
  assert.equal((await e.DB.prepare("SELECT count(*) n FROM notification_log WHERE category='power'").first()).n,0);
});
test('Delayed and superseded real transitions cannot be delivered as the current state',async t=>{
  t.mock.timers.enable({apis:['Date'],now});const {e}=await fixture();
  const off=event('POWER_OFF','transition',-.8),on=event('POWER_ON','transition',-.6);
  await ingest(e,[off,on]);assert.equal(await deliveryAllowed(e,{category:'power'},off),false);assert.equal(await deliveryAllowed(e,{category:'power'},on),true);
  await ingest(e,[off,on,event('POWER_OFF','transition',-20)]);
  assert.equal((await e.DB.prepare("SELECT count(*) n FROM notification_log WHERE category='power'").first()).n,2);
  t.mock.timers.setTime(now+6*60000);assert.equal(await deliveryAllowed(e,{category:'power'},on),false);
});
const {privateKey}=generateKeyPairSync('rsa',{modulusLength:2048});
async function httpDependencies(mode='503') {
  const previous=globalThis.fetch,seen={oauth:0,fcm:0};
  const server=createServer(async(req,res)=>{
    let body='';for await(const part of req)body+=part;
    if(req.url==='/oauth'){seen.oauth++;assert.match(body,/grant_type=/);res.setHeader('Content-Type','application/json');res.end(JSON.stringify({access_token:'TEST-http',expires_in:3600}));}
    else {seen.fcm++;assert.ok(JSON.parse(body).message.token);if(mode==='disconnect'){req.socket.destroy();return;}res.writeHead(503,{'Content-Type':'application/json'});res.end(JSON.stringify({error:{status:'UNAVAILABLE'}}));}
  });
  await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));
  globalThis.fetch=(url,options)=>previous('http://127.0.0.1:'+server.address().port+(String(url).includes('oauth2')?'/oauth':'/fcm'),options);
  return {seen,close:async()=>{globalThis.fetch=previous;server.closeAllConnections();await new Promise(resolve=>server.close(resolve));}};
}
async function fcmFixture() {
  const {e,c}=await fixture();e.FCM_SERVICE_ACCOUNT=JSON.stringify({project_id:'TEST',client_email:randomUUID()+'@test.invalid',private_key:privateKey.export({type:'pkcs8',format:'pem'})});
  await e.DB.prepare("INSERT INTO viewer_sessions(session_hash,installation_id,created_at,expires_at,push_token,preferences) VALUES('TEST','TEST',?,?,'TEST-token','{}')").bind(iso(0),iso(100)).run();
  await notice(e,c);await queuePush(e,'TEST-plan');return {e,c};
}
test('Sensor changes during OAuth: no stale planned push is handed to FCM',async t=>{
  t.mock.timers.enable({apis:['Date'],now});const {e}=await fcmFixture(),prior=globalThis.fetch;let oauth=0,sends=0;
  globalThis.fetch=async url=>{if(url.includes('oauth2')){oauth++;await e.DB.prepare("UPDATE device_state SET last_known_state='POWER_OFF'").run();return Response.json({access_token:'TEST',expires_in:3600});}sends++;return Response.json({name:'TEST'});};
  try{await flushPush(e);assert.equal(oauth,1);assert.equal(sends,0);assert.equal((await e.DB.prepare('SELECT last_error FROM push_delivery').first()).last_error,'suppressed');}finally{globalThis.fetch=prior;}
});
test('FCM outage retries are reevaluated against Sensor rather than replayed after reconnection',async t=>{
  t.mock.timers.enable({apis:['Date'],now});const {e}=await fcmFixture(),http=await httpDependencies();
  try{await flushPush(e);assert.equal(http.seen.fcm,1);assert.equal((await e.DB.prepare('SELECT sent_at FROM push_delivery').first()).sent_at,null);
    await e.DB.prepare("UPDATE device_state SET last_known_state='POWER_OFF'").run();t.mock.timers.setTime(now+60000);await flushPush(e);await flushPush(e);assert.equal(http.seen.fcm,1);assert.equal((await e.DB.prepare('SELECT last_error FROM push_delivery').first()).last_error,'suppressed');
  }finally{await http.close();}
});
test('Lost HTTP connection is retried only while Sensor and schedule remain current',async t=>{
  t.mock.timers.enable({apis:['Date'],now});const {e}=await fcmFixture(),http=await httpDependencies('disconnect');
  try{await flushPush(e);assert.equal(http.seen.fcm,1);assert.equal((await e.DB.prepare('SELECT last_error FROM push_delivery').first()).last_error,'delivery_failed');
    await e.DB.prepare("UPDATE schedule_slots SET end_utc=?").bind(iso(240)).run();t.mock.timers.setTime(now+60000);await flushPush(e);assert.equal(http.seen.fcm,1);
  }finally{await http.close();}
});
test('Actual transition superseded during OAuth is suppressed rather than announced again',async t=>{
  t.mock.timers.enable({apis:['Date'],now});const {e}=await fcmFixture(),prior=globalThis.fetch;let sends=0;
  await ingest(e,[event('POWER_OFF','transition',-.5)]);
  globalThis.fetch=async url=>{if(url.includes('oauth2')){await ingest(e,[event('POWER_ON','transition',-.2)]);return Response.json({access_token:'TEST',expires_in:3600});}sends++;return Response.json({name:'TEST'});};
  try{await flushPush(e);assert.equal(sends,0);const off=await e.DB.prepare("SELECT p.last_error FROM push_delivery p JOIN notification_log n USING(notification_key) JOIN events e ON n.notification_key='power:'||e.event_id WHERE e.state='POWER_OFF'").first();assert.equal(off.last_error,'suppressed');}finally{globalThis.fetch=prior;}
});
test('Android/Garmin payload has one concise title, absolute Kyiv time and no humorous legacy body',()=>{
  const p={notification_key:'TEST',category:'planned_start',text:'old joke',push_token:'TEST',context_json:JSON.stringify({group:'37.1',start_utc:iso(60),end_utc:iso(180),kind:'hour-start'}),expires_at:iso(5)};
  assert.equal(pushMessage(p,null,{},now).message.notification.title,'🔴 Вимкнуть о 16:00');
  assert.equal(pushMessage(p,null,{},now).message.notification.body,'За графіком');
  assert.equal(pushMessage({...p,category:'power'}, {state:'POWER_OFF'}, {},now).message.notification.title,'🔴 Світла немає');
  assert.equal(pushMessage({...p,category:'power'}, {state:'POWER_ON'}, {},now).message.notification.body,'');
  assert.equal(pushMessage({...p,category:'schedule'},null,{},now).message.notification.title,'🔄 Графік змінено');
});
