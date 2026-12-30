import test from 'node:test';
import assert from 'node:assert/strict';
import {generateKeyPairSync,randomUUID} from 'node:crypto';
import {TestDB} from './database.js';
import {flushPush,queuePush} from '../src/push.js';
import {viewerRoute} from '../src/viewer.js';
import {hash} from '../src/security.js';
import {manualImport} from '../src/import.js';
import {dayBounds,nextDate} from '../src/analytics.js';
import {kyivDate} from '../src/schedule.js';
const {privateKey}=generateKeyPairSync('rsa',{modulusLength:2048});
test('Changing the inherited schedule drops queued alerts for the previous group',async t=>{
  const e=await fixture('schedule');
  e.YASNO_GROUP='2.1';
  e.YASNO_MAPPING_VERIFIED='true';
  await e.DB.prepare('UPDATE notification_log SET context_json=?').bind(JSON.stringify({group:'1.1'})).run();
  const transport=t.mock.method(globalThis,'fetch',async url=>url.includes('oauth2')
    ?Response.json({access_token:'test-oauth',expires_in:3600}):Response.json({name:'sent'}));
  await flushPush(e);
  assert.equal(transport.mock.callCount(),0);
  assert.equal((await e.DB.prepare('SELECT last_error FROM push_delivery').first()).last_error,'location_changed');
  assert.equal((await e.DB.prepare('SELECT attempts FROM push_delivery').first()).attempts,0);
});
test('An overlapping flush respects a retry already postponed by another worker',async t=>{
  const now=Date.parse('2026-11-09T10:00:00Z');
  t.mock.timers.enable({apis:['Date'],now});
  const e=await fixture(),retry=new Date(now+60000).toISOString(),prepare=e.DB.prepare.bind(e.DB);
  let postponed=false;
  t.mock.method(e.DB,'prepare',sql=>{
    const statement=prepare(sql);
    if(sql.includes('SET lease_until=?,attempts=attempts+1')&&!postponed) {
      const claim=statement.first.bind(statement);
      statement.first=async()=>{
        postponed=true;
        await prepare('UPDATE push_delivery SET next_attempt_at=?,attempts=1').bind(retry).run();
        return claim();
      };
    }
    return statement;
  });
  const transport=t.mock.method(globalThis,'fetch',async url=>url.includes('oauth2')
    ?Response.json({access_token:'test-oauth',expires_in:3600}):Response.json({name:'sent'}));
  await flushPush(e);
  assert.equal(transport.mock.callCount(),0);
  assert.equal((await prepare('SELECT next_attempt_at FROM push_delivery').first()).next_attempt_at,retry);
  t.mock.timers.setTime(now+60001);
  await flushPush(e);
  assert.equal(transport.mock.calls.filter(call=>call.arguments[0].includes('fcm.googleapis.com')).length,1);
  assert.equal((await prepare('SELECT attempts FROM push_delivery').first()).attempts,2);
});
test('Cancellation arriving while OAuth is in flight is checked again before sending to FCM',async()=>{
  const e=await fixture('planned_end'),prior=globalThis.fetch;let sends=0;
  globalThis.fetch=async url=>{
    if(url.includes('oauth2')){await e.DB.prepare('UPDATE notification_log SET canceled_at=?').bind(new Date().toISOString()).run();return Response.json({access_token:'test-oauth',expires_in:3600});}
    sends++;return Response.json({name:'must-not-send'});
  };
  try{await flushPush(e);assert.equal(sends,0);assert.equal((await e.DB.prepare('SELECT last_error FROM push_delivery').first()).last_error,'suppressed');}finally{globalThis.fetch=prior;}
});
test('Superseded schedule during OAuth is not handed to FCM',async()=>{
  const e=await fixture('schedule'),prior=globalThis.fetch;let sends=0;
  globalThis.fetch=async url=>{if(url.includes('oauth2')){await e.DB.prepare('UPDATE notification_log SET canceled_at=?').bind(new Date().toISOString()).run();return Response.json({access_token:'test-oauth',expires_in:3600});}sends++;return Response.json({name:'must-not-send'});};
  try{await flushPush(e);assert.equal(sends,0);assert.equal((await e.DB.prepare('SELECT last_error FROM push_delivery').first()).last_error,'suppressed');}finally{globalThis.fetch=prior;}
});
test('Queued retry is suppressed before FCM after a confirmed early restoration',async()=>{
  const e=await fixture('planned_end'),prior=globalThis.fetch,now=Date.now();e.YASNO_GROUP='37.1';e.YASNO_MAPPING_VERIFIED='true';
  const at=m=>new Date(now+m*60000).toISOString();
  await e.DB.prepare('UPDATE notification_log SET context_json=?').bind(JSON.stringify({group:'37.1',start_utc:at(-60),end_utc:at(15)})).run();
  for(const [minute,state,kind] of [[-6,'POWER_OFF','heartbeat'],[-5,'POWER_ON','transition']])await e.DB.prepare('INSERT INTO events(event_id,device_id,kind,state,observed_at,received_at,battery_percent,plugged) VALUES(?,?,?,?,?,?,?,?)').bind(randomUUID(),'TEST',kind,state,at(minute),at(minute),80,state==='POWER_ON'?1:0).run();
  await e.DB.prepare("INSERT OR REPLACE INTO device_state(device_id,last_known_state,last_observed_at,last_received_at) VALUES('TEST','POWER_ON',?,?)").bind(at(-5),at(-5)).run();
  globalThis.fetch=async()=>{throw Error('Canceled restoration reminder must not reach FCM');};
  try{await flushPush(e);assert.ok((await e.DB.prepare('SELECT canceled_at FROM notification_log').first()).canceled_at);assert.equal((await e.DB.prepare('SELECT last_error FROM push_delivery').first()).last_error,'suppressed');}finally{globalThis.fetch=prior;}
});
test('Self-test push targets only its paired Viewer, bypasses alert preferences and limits repeats',async()=>{
  const e=await fixture('power',{power:false}),prior=globalThis.fetch,token='v'.repeat(64),ownHash=await hash(token),delivered=[];
  await e.DB.prepare('UPDATE viewer_sessions SET session_hash=?').bind(ownHash).run();
  await e.DB.prepare('UPDATE push_delivery SET session_hash=?').bind(ownHash).run();
  const now=new Date().toISOString();
  await e.DB.prepare('INSERT INTO viewer_sessions(session_hash,installation_id,created_at,expires_at,push_token,preferences) VALUES(?,?,?,?,?,?)').bind('other','other-install',now,'2099-01-01T00:00:00.000Z','other-token','{}').run();
  const request=(value={},auth=token)=>new Request('https://test.example/v1/viewer/test-push',{method:'POST',headers:{Authorization:`Bearer ${auth}`,'Content-Type':'application/json'},body:JSON.stringify(value)});
  globalThis.fetch=async(url,options)=>url.includes('oauth2')?Response.json({access_token:'test-oauth',expires_in:3600}):(delivered.push(JSON.parse(options.body).message),Response.json({name:'test-sent'}));
  try {
    assert.equal((await viewerRoute(request({recipient:'other-token'}),e)).status,422);
    assert.equal((await viewerRoute(request({},'wrong'),e)).status,401);
    const response=await viewerRoute(request(),e);assert.equal(response.status,202);assert.equal((await response.json()).accepted_by_fcm,true);
    assert.equal(delivered.length,1);assert.equal(delivered[0].token,'test-push-token');assert.equal(delivered[0].data.title,'🔔 Тест push');
    assert.equal((await viewerRoute(request(),e)).status,429);
    assert.equal((await e.DB.prepare("SELECT count(*) AS n FROM push_delivery WHERE session_hash='other'").first()).n,0);
    assert.equal((await e.DB.prepare('SELECT count(*) AS n FROM events').first()).n,0);
  }finally{globalThis.fetch=prior;}
});
test('Self-test push reports missing server config or own registration honestly',async()=>{
  const e=await fixture(),token='x'.repeat(64);await e.DB.prepare('UPDATE viewer_sessions SET session_hash=?').bind(await hash(token)).run();
  const request=()=>new Request('https://test.example/v1/viewer/test-push',{method:'POST',headers:{Authorization:`Bearer ${token}`,'Content-Type':'application/json'},body:'{}'});
  await e.DB.prepare('UPDATE viewer_sessions SET push_token=NULL').run();assert.equal((await viewerRoute(request(),e)).status,409);
  delete e.FCM_SERVICE_ACCOUNT;assert.equal((await viewerRoute(request(),e)).status,503);
});
async function fixture(category='test',preferences={}) {
  const now=new Date().toISOString(),e={DB:new TestDB(),FCM_SERVICE_ACCOUNT:JSON.stringify({client_email:`test-${randomUUID()}@example.test`,project_id:'test-project',private_key:privateKey.export({type:'pkcs8',format:'pem'})})};
  await e.DB.prepare('INSERT INTO viewer_sessions(session_hash,installation_id,created_at,expires_at,push_token,preferences) VALUES(?,?,?,?,?,?)').bind('session','install',now,'2099-01-01T00:00:00.000Z','test-push-token',JSON.stringify(preferences)).run();
  await e.DB.prepare('INSERT INTO notification_log(notification_key,text,created_at,category,expires_at) VALUES(?,?,?,?,?)').bind('event-test','Test notification',now,category,'2099-01-01T00:00:00.000Z').run();await queuePush(e,'event-test');
  if(category.startsWith('planned')) {
    e.YASNO_GROUP='37.1';e.YASNO_MAPPING_VERIFIED='true';
    const at=m=>new Date(Date.now()+m*60000).toISOString(),slot={start_utc:at(category==='planned_start'?60:-30),end_utc:at(120)};
    // The test runs at any hour: the importer correctly rejects a slot crossing a day boundary.
    const days=[];for(let date=kyivDate(Date.parse(slot.start_utc));date<=kyivDate(Date.parse(slot.end_utc)-1);date=nextDate(date)) {
      const [a,b]=dayBounds(date);days.push({date_local:date,status:'ScheduleApplies',slots:[{start_utc:new Date(Math.max(a,Date.parse(slot.start_utc))).toISOString(),end_utc:new Date(Math.min(b,Date.parse(slot.end_utc))).toISOString()}]});
    }
    await manualImport(e,{verified:true,days});await e.DB.prepare("UPDATE schedule_meta SET group_id='37.1'").run();
    await e.DB.prepare('UPDATE notification_log SET context_json=?').bind(JSON.stringify({group:'37.1',...slot,kind:category==='planned_start'?'hour-start':'hour-end'})).run();
    await e.DB.prepare('INSERT INTO device_state(device_id,last_known_state,last_observed_at,last_received_at) VALUES(?,?,?,?)').bind('TEST',category==='planned_start'?'POWER_ON':'POWER_OFF',now,now).run();
  }
  return e;
}
test('FCM OAuth v1 flow and dedupe use event ID; no service secret in message',async()=>{
  const e=await fixture(),prior=globalThis.fetch;let requests=0;
  globalThis.fetch=async(url,options)=>{
    if(url.includes('oauth2')) { const assertion=options.body.get('assertion'),claims=JSON.parse(Buffer.from(assertion.split('.')[1],'base64url'));assert.equal(claims.aud,'https://oauth2.googleapis.com/token');return Response.json({access_token:'oauth-test',expires_in:3600}); }
    requests++;const body=JSON.parse(options.body);assert.equal(body.message.data.event_id,'event-test');assert.ok(!options.body.includes('PRIVATE KEY'));return Response.json({name:'sent-test'});
  };
  try{await flushPush(e);await flushPush(e);assert.equal(requests,1);assert.ok((await e.DB.prepare('SELECT * FROM push_delivery').first()).sent_at);}finally{globalThis.fetch=prior;}
});
test('FCM invalid registration removed and transient failure retries',async()=>{
  const prior=globalThis.fetch;
  try {
    const e=await fixture();
    globalThis.fetch=async url=>url.includes('oauth2')?Response.json({access_token:'oauth',expires_in:3600}):Response.json({error:{details:[{errorCode:'UNREGISTERED'}]}},{status:404});
    await flushPush(e);assert.equal((await e.DB.prepare('SELECT push_token FROM viewer_sessions').first()).push_token,null);
    const r=await fixture();globalThis.fetch=async url=>url.includes('oauth2')?Response.json({access_token:'oauth',expires_in:3600}):Response.json({error:{}},{status:503});
    await flushPush(r);const row=await r.DB.prepare('SELECT * FROM push_delivery').first();assert.equal(row.sent_at,null);assert.equal(row.attempts,1);assert.ok(row.next_attempt_at>new Date().toISOString());
  } finally{globalThis.fetch=prior;}
});
test('Disabled preferences and canceled reminders never call FCM',async()=>{
  const prior=globalThis.fetch;globalThis.fetch=async()=>{throw new Error('must not send');};
  try {const e=await fixture('power',{power:false});await flushPush(e);assert.equal((await e.DB.prepare('SELECT last_error FROM push_delivery').first()).last_error,'suppressed');
    const r=await fixture('planned_start');await r.DB.prepare('UPDATE notification_log SET canceled_at=?').bind(new Date().toISOString()).run();await flushPush(r);assert.equal((await r.DB.prepare('SELECT last_error FROM push_delivery').first()).last_error,'suppressed');
  }finally{globalThis.fetch=prior;}
});
test('Separate outage/restoration preferences suppress only the matching real transition',async()=>{
  const prior=globalThis.fetch;let deliveries=[];
  globalThis.fetch=async(url,options)=>url.includes('oauth2')?Response.json({access_token:'oauth',expires_in:3600}):(deliveries.push(JSON.parse(options.body).message.data),Response.json({name:'sent'}));
  try {
    for(const state of ['POWER_OFF','POWER_ON']) {
      const e=await fixture('power',{power_off:false,power_on:true});
      const id=randomUUID(),key='power:'+id,now=new Date().toISOString();
      const before=new Date(Date.parse(now)-30000).toISOString();
      await e.DB.prepare("INSERT INTO events VALUES('BASE','test','startup',?,?,?,90,?)")
        .bind(state==='POWER_ON'?'POWER_OFF':'POWER_ON',before,before,state==='POWER_ON'?0:1).run();
      await e.DB.prepare('INSERT INTO events(event_id,device_id,kind,state,observed_at,received_at,battery_percent,plugged) VALUES(?,?,?,?,?,?,?,?)').bind(id,'test','transition',state,now,now,90,state==='POWER_ON'?1:0).run();
      await e.DB.prepare('UPDATE notification_log SET notification_key=?').bind(key).run();
      await e.DB.prepare('UPDATE push_delivery SET notification_key=?').bind(key).run();
      await e.DB.prepare('INSERT INTO device_state(device_id,last_known_state,last_observed_at,last_received_at) VALUES(?,?,?,?)').bind('test',state,now,now).run();
      await flushPush(e);
      const row=await e.DB.prepare('SELECT * FROM push_delivery').first();assert.equal(row.last_error,state==='POWER_OFF'?'suppressed':null);
    }
    assert.equal(deliveries.length,1);assert.equal(deliveries[0].title,'🟢 Світло є');
  } finally {globalThis.fetch=prior;}
});
