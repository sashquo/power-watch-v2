import test from 'node:test';import assert from 'node:assert/strict';
import {TestDB} from './database.js';import {recordVersion} from '../src/changes.js';
import {smartChange,when} from '../src/smart-message.js';import {compareVersions} from '../src/change-math.js';
import {flushPush} from '../src/push.js';import {deliveryAllowed} from '../src/notification-policy.js';
import {generateKeyPairSync} from 'node:crypto';
const epoch=Date.parse('2026-11-03T08:00:00Z'),at=m=>new Date(epoch+m*60000).toISOString();
const plan=(a,b)=>({days:[{date_local:'2026-11-03',status:'ScheduleApplies',source:'TEST'}],slots:a==null?[]:[{date_local:'2026-11-03',status:'ScheduleApplies',start_utc:at(a),end_utc:at(b)}]});
test('Smart titles put current return first and preserve earlier/later direction',()=>{
 for(const [end,emoji] of [[390,'🟢'],[600,'🟠']]){const m=smartChange(compareVersions(plan(300,480),plan(300,end)),10,epoch);assert.ok(m.title.startsWith(emoji+' Повернення о '));assert.equal(m.body,'Було 18:00');}
 const mixed=smartChange(compareVersions(plan(300,480),plan(360,600)),10,epoch);assert.equal(mixed.title,'🔄 Без світла +1 год');assert.equal(mixed.body,'16:00–20:00');
});
test('Cancellation, tiny shifts, unchanged versions and midnight/DST are explicit',()=>{
 assert.equal(smartChange(compareVersions(plan(300,480),plan(null)),10,epoch).title,'🟢 Відключення скасовано');
 assert.equal(smartChange(compareVersions(plan(300,480),plan(305,480)),10,epoch),null);
 assert.equal(smartChange(compareVersions(plan(300,480),plan(300,480)),10,epoch),null);
 assert.match(when('2026-11-03T23:00:00Z',epoch),/^завтра 01:00$/);
 assert.equal(when('2026-10-25T00:30:00Z',Date.parse('2026-10-25T00:00:00Z')),'03:30');
 assert.equal(when('2026-10-25T01:30:00Z',Date.parse('2026-10-25T00:00:00Z')),'03:30');
});
async function env(){const e={DB:new TestDB(),YASNO_GROUP:'1.1',YASNO_MAPPING_VERIFIED:'true'};await e.DB.prepare("INSERT INTO viewer_sessions(session_hash,installation_id,created_at,expires_at,push_token,preferences) VALUES('TEST','TEST',?,?,'TEST','{}')").bind(at(0),at(1440)).run();return e;}
test('Three-minute grouping persists original baseline, final revision, deadline and every history row',async t=>{
 t.mock.timers.enable({apis:['Date'],now:epoch});const e=await env();await recordVersion(e,'1.1',plan(300,480));t.mock.timers.setTime(epoch+60000);await recordVersion(e,'1.1',plan(360,480));
 t.mock.timers.setTime(epoch+120000);const final=await recordVersion(e,'1.1',plan(420,480));
 const rows=(await e.DB.prepare('SELECT * FROM notification_log WHERE canceled_at IS NULL').all()).results;assert.equal(rows.length,1);
 const c=JSON.parse(rows[0].context_json);assert.equal(c.change_id,final);assert.equal(c.diff[0].changes[0].start_delta_minutes,120);assert.equal(c.due_at,at(4));
 assert.equal((await e.DB.prepare('SELECT count(*) n FROM group_revisions').first()).n,3);
 assert.equal((await e.DB.prepare('SELECT count(*) n FROM schedule_changes').first()).n,2);
 assert.equal(await deliveryAllowed(e,{...rows[0],context_json:JSON.stringify({...c,change_id:'OLD'})},null),false);
});
test('Urgent change bypasses grouping; reversal cancels pending net change without deleting history',async t=>{
 t.mock.timers.enable({apis:['Date'],now:epoch});const e=await env();await recordVersion(e,'1.1',plan(40,100));await recordVersion(e,'1.1',plan(30,100),at(.01));
 let row=await e.DB.prepare('SELECT * FROM notification_log WHERE canceled_at IS NULL').first();assert.equal(JSON.parse(row.context_json).due_at,at(0));
 await recordVersion(e,'1.1',plan(40,100),at(.02));assert.equal((await e.DB.prepare('SELECT count(*) n FROM notification_log WHERE canceled_at IS NULL').first()).n,0);
});
test('Atomic delivery lease allows only one concurrent claim',async t=>{
 t.mock.timers.enable({apis:['Date'],now:epoch});const e=await env();
 // Real OAuth signing + existing HTTP failure tests exercise network paths separately.
 // The claim itself is an atomic conditional UPDATE, used by both Worker instances.
 await e.DB.prepare("INSERT INTO notification_log(notification_key,text,created_at,category,expires_at) VALUES('TEST','TEST',?,'test',?)").bind(at(0),at(5)).run();
 await e.DB.prepare("INSERT INTO push_delivery(notification_key,session_hash,next_attempt_at) VALUES('TEST','TEST',?)").bind(at(0)).run();
 const claim=()=>e.DB.prepare("UPDATE push_delivery SET lease_until=?,attempts=attempts+1 WHERE notification_key='TEST' AND sent_at IS NULL AND (lease_until IS NULL OR lease_until<?) RETURNING attempts").bind(at(1),at(0)).first();
 const claims=await Promise.all([claim(),claim()]);assert.equal(claims.filter(Boolean).length,1);
});
test('Concurrent real dispatch prioritizes actual power and hands each message to FCM once',async t=>{
 t.mock.timers.enable({apis:['Date'],now:epoch});const e=await env();const {privateKey}=generateKeyPairSync('rsa',{modulusLength:2048});
 e.FCM_SERVICE_ACCOUNT=JSON.stringify({project_id:'TEST',client_email:'priority@test.invalid',private_key:privateKey.export({type:'pkcs8',format:'pem'})});
 await e.DB.prepare("INSERT INTO events VALUES('BASE','TEST','startup','POWER_ON',?,?,90,1)").bind(at(-2),at(-2)).run();
 await e.DB.prepare("INSERT INTO events(event_id,device_id,kind,state,observed_at,received_at,battery_percent,plugged) VALUES('EVENT','TEST','transition','POWER_OFF',?,?,90,0)").bind(at(-1),at(0)).run();
 await e.DB.prepare("INSERT INTO device_state(device_id,last_known_state,last_observed_at,last_received_at) VALUES('TEST','POWER_OFF',?,?)").bind(at(-1),at(0)).run();
 for(const [key,category] of [['TEST','test'],['power:EVENT','power']]){
  await e.DB.prepare('INSERT INTO notification_log(notification_key,text,created_at,category,expires_at) VALUES(?,?,?,?,?)').bind(key,'TEST',at(0),category,at(5)).run();
  await e.DB.prepare("INSERT INTO push_delivery(notification_key,session_hash,next_attempt_at) VALUES(?,'TEST',?)").bind(key,at(0)).run();
 }
 const sent=[],started=Promise.withResolvers(),resume=Promise.withResolvers();
 t.mock.method(globalThis,'fetch',async(url,options)=>{
   if(url.includes('oauth2')){
     started.resolve();
     await resume.promise;
     return Response.json({access_token:'TEST',expires_in:3600});
   }
   sent.push(JSON.parse(options.body).message.data.category);
   return Response.json({name:'TEST'});
 });
 const first=flushPush(e);
 try{
   await Promise.race([started.promise,first.then(()=>assert.fail('power dispatch did not start'))]);
   await flushPush(e);
   assert.deepEqual(sent,[]);
 }finally{resume.resolve();}
 await first;
 await flushPush(e);
 assert.deepEqual(sent,['power','test']);
 assert.deepEqual((await e.DB.prepare('SELECT attempts FROM push_delivery').all()).results.map(x=>x.attempts),[1,1]);
});
