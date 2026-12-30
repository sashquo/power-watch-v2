import test from 'node:test';
import assert from 'node:assert/strict';
import {randomUUID} from 'node:crypto';
import handler from '../src/index.js';
import {TestDB} from './database.js';
import {refreshProvider,setLocation,groupSchedule,customReminders,addressLookup} from '../src/locations.js';
import {nextDate} from '../src/analytics.js';
import {hash} from '../src/security.js';
import {POWER_OFF_TEXTS,POWER_ON_TEXTS} from '../src/power-texts.js';
import {kyivDate,kyivMinuteToUtc} from '../src/schedule.js';
const env=()=>({DB:new TestDB(),DEVICE_TOKEN:'d'.repeat(64),ADMIN_TOKEN:'a'.repeat(64),YASNO_GROUP:'37.1',YASNO_MAPPING_VERIFIED:'true'});
const plan=(start=60)=>({today:{date:kyivDate(new Date().toISOString()),status:'ScheduleApplies',slots:[{start,end:start+60,type:'Definite'}]},tomorrow:{date:'2026-12-01',status:'WaitingForSchedule',slots:[]},updatedOn:new Date().toISOString()});
async function viewer(e,group=null) {
  const token=randomUUID().replaceAll('-','').repeat(2),session_hash=await hash(token);
  await e.DB.prepare('INSERT INTO viewer_sessions(session_hash,installation_id,created_at,expires_at,push_token,schedule_group) VALUES(?,?,?,?,?,?)').bind(session_hash,randomUUID(),new Date().toISOString(),new Date(Date.now()+86400000).toISOString(),'t'.repeat(30),group).run();
  return {token,session_hash};
}
const req=(e,path,token,method='GET',body)=>handler.fetch(new Request('https://example.test'+path,{method,headers:{Authorization:`Bearer ${token}`,'Content-Type':'application/json'},body:body?JSON.stringify(body):undefined}),e);
test('Address resolver uses fixed official endpoint, validates input, returns IDs only',async()=>{
  const original=globalThis.fetch;const calls=[];
  globalThis.fetch=async url=>{calls.push(String(url));return Response.json(String(url).includes('/group?')?{group:37,subgroup:1}:[{id:10,value:'TEST street'}]);};
  try {
    assert.deepEqual(await addressLookup({kind:'streets',query:'TEST'}),{items:[{id:10,value:'TEST street'}]});
    assert.deepEqual(await addressLookup({kind:'resolve',street_id:10,house_id:20}),{group:'37.1'});
    assert.ok(calls.every(x=>x.startsWith('https://app.yasno.ua/api/blackout-service/public/shutdowns/addresses/v2/')));
    await assert.rejects(()=>addressLookup({kind:'resolve',street_id:'https://evil.test',house_id:2}),/invalid_address/);
    await assert.rejects(()=>addressLookup({kind:'streets',query:'x'.repeat(101)}),/invalid_address/);
  } finally {globalThis.fetch=original;}
});
test('Viewer schedule selection isolated; Sensor writes and other Viewer unchanged',async()=>{
  const e=env(),a=await viewer(e),b=await viewer(e);
  await refreshProvider(e,{'37.1':plan(60),'3.1':plan(120)});
  assert.equal((await req(e,'/v1/viewer/location',a.token,'PATCH',{group:'3.1'})).status,200);
  assert.equal((await(await req(e,'/v1/viewer/location',a.token)).json()).group,'3.1');
  assert.equal((await(await req(e,'/v1/viewer/location',b.token)).json()).group,'37.1');
  assert.equal((await req(e,'/v1/viewer/location',e.DEVICE_TOKEN,'PATCH',{group:'3.1'})).status,401);
  const s=await(await req(e,'/v1/schedule',a.token)).json();assert.equal(s.slots[0].start_minute,120);
  const t=await(await req(e,`/v1/timeline?date=${s.days[0].date_local}`,a.token)).json();assert.equal(t.planned_outage_minutes,60);assert.equal(t.planned[0].id.split(':')[0],'3.1');
  assert.equal((await req(e,'/v1/events',a.token,'POST',{events:[]})).status,401);
});
test('Invalid/nonexistent group rejected; stale provider cannot validate new selection',async()=>{
  const e=env(),v=await viewer(e);await refreshProvider(e,{'37.1':plan()});
  await assert.rejects(()=>setLocation(e,v,'evil'),/invalid_group/);
  await assert.rejects(()=>setLocation(e,v,'6.2'),/invalid_group/);
  await e.DB.prepare("UPDATE provider_cache SET last_error='provider_unavailable'").run();
  await assert.rejects(()=>setLocation(e,v,'37.1'),/provider_unavailable/);
  assert.equal((await groupSchedule(e,'37.1')).state,'STALE');
});
test('Scoped A-B-A revisions retained; unchanged refresh creates no new revision',async()=>{
  const e=env();await viewer(e,'3.1');
  await refreshProvider(e,{'37.1':plan(),'3.1':plan(120)});
  await refreshProvider(e,{'37.1':plan(),'3.1':plan(180)});
  await refreshProvider(e,{'37.1':plan(),'3.1':plan(120)});
  await refreshProvider(e,{'37.1':plan(),'3.1':plan(120)});
  const rows=(await e.DB.prepare("SELECT * FROM group_revisions WHERE group_id='3.1' ORDER BY rowid").all()).results;
  assert.equal(rows.length,3);assert.notEqual(rows[0].id,rows[2].id);assert.equal(rows[0].content_hash,rows[2].content_hash);
});
test('Provider failure marks saved custom plan stale immediately',async()=>{
  const e=env();await viewer(e,'3.1');await refreshProvider(e,{'37.1':plan(),'3.1':plan(120)});
  await refreshProvider(e,{'37.1':plan(180),'3.1':{bad:true}});
  assert.equal((await groupSchedule(e,'37.1')).slots[0].start_minute,180);
  assert.equal((await groupSchedule(e,'3.1')).slots[0].start_minute,120);
  assert.equal((await groupSchedule(e,'3.1')).state,'STALE');
});
test('A retired optional group cannot block the current primary schedule',async()=>{
  const e=env();await viewer(e,'3.1');
  await refreshProvider(e,{'37.1':plan(60),'3.1':plan(90)});
  await refreshProvider(e,{'37.1':plan(120)});
  const primary=await groupSchedule(e,'37.1');
  assert.equal(primary.state,'FRESH');
  assert.equal(primary.slots[0].start_minute,120);
  assert.equal((await groupSchedule(e,'3.1')).state,'UNAVAILABLE');
  assert.equal((await e.DB.prepare("SELECT count(*) AS n FROM group_revisions WHERE group_id='3.1'").first()).n,1);
});
test('Previous group archive is readable without changing the live selection or exposing other groups',async t=>{
  t.mock.timers.enable({apis:['Date'],now:Date.parse('2026-01-09T11:00:00Z')});
  const e={...env(),SCHEDULE_ARCHIVE_GROUP:'37.1'};
  const inherited=await viewer(e),other=await viewer(e,'3.1');
  await refreshProvider(e,{'37.1':plan(60),'3.1':plan(180)});
  await refreshProvider(e,{'37.1':plan(120),'3.1':plan(180)});
  e.YASNO_GROUP='38.1';
  assert.equal((await req(e,'/v1/schedule/archive','missing')).status,401);
  assert.equal((await req(e,'/v1/schedule/archive',other.token)).status,404);
  assert.equal((await req(e,'/v1/schedule/archive',inherited.token,'POST',{})).status,401);
  const archive=await(await req(e,'/v1/schedule/archive?group=3.1',inherited.token)).json();
  assert.equal(archive.group,'37.1');assert.equal(archive.changes.length,1);
  assert.equal(archive.changes[0].group,'37.1');
  const day=await(await req(e,'/v1/schedule/archive?date=2026-01-09',inherited.token)).json();
  assert.equal(day.day.planned[0].start_minute,120);
  assert.equal((await(await req(e,'/v1/schedule/archive?date=2026-01-08',inherited.token)).json()).day,null);
  assert.equal((await req(e,'/v1/schedule/archive?date=2026-02-30',inherited.token)).status,422);
  assert.equal((await(await req(e,'/v1/viewer/location',inherited.token)).json()).group,'38.1');
  assert.equal((await(await req(e,'/v1/changes',inherited.token)).json()).changes.length,0);
});
test('Changing the default never compares the new home group against another group\'s archive',async t=>{
  t.mock.timers.enable({apis:['Date'],now:Date.parse('2026-01-08T21:30:00Z')});
  const e={...env(),YASNO_GROUP:'1.1',YASNO_REGION_ID:'25',YASNO_DSO_ID:'902'};
  const inherited=await viewer(e),explicit=await viewer(e,'1.1');
  const first='2026-01-08',second='2026-01-09';
  let date=first;
  const published=start=>({today:{date,status:'ScheduleApplies',slots:[
    {start:0,end:start,type:'NotPlanned'},{start,end:start+60,type:'Definite'},{start:start+60,end:1440,type:'NotPlanned'}]},
    tomorrow:{date:nextDate(date),status:'WaitingForSchedule',slots:[]},updatedOn:new Date().toISOString()});
  const read=async(path,token=inherited.token)=>(await req(e,path,token)).json();
  const fetch=t.mock.method(globalThis,'fetch',async()=>Response.json({'1.1':published(120),'2.1':published(240)}));
  assert.equal((await read('/v1/schedule')).group,'1.1');
  e.YASNO_GROUP='2.1';
  const cached=await read('/v1/schedule');
  assert.equal(cached.group,'2.1');
  assert.equal(cached.slots[0].start_minute,240);
  assert.equal((await read('/v1/status')).schedule.group,'2.1');
  assert.equal(fetch.mock.callCount(),1);

  date=second;t.mock.timers.setTime(Date.parse('2026-01-08T22:15:00Z'));
  assert.equal((await read('/v1/schedule')).group,'2.1');
  const oldDay=await read('/v1/timeline?date='+first);
  assert.equal(oldDay.plan_basis,'none');
  assert.equal(oldDay.planned_outage_minutes,null);
  const historical=await read('/v1/timeline?date='+first,explicit.token);
  assert.equal(historical.planned[0].id.split(':')[0],'1.1');
  assert.equal(historical.planned_outage_minutes,60);
  const revisions=(await read('/v1/schedule/revisions')).revisions;
  assert.equal(revisions.length,1);
  assert.equal(revisions[0].days[0].date_local,second);
});
test('Scoped analytics finds an older day past 100 newer revisions within four database queries',async()=>{
  const e=env(),v=await viewer(e,'3.1');
  const old='2026-01-08',latest='2026-01-09';
  const insert=e.DB.prepare('INSERT INTO group_revisions(id,group_id,content_hash,fetched_at,source,days_json,slots_json) VALUES(?,?,?,?,?,?,?)');
  for(let i=0;i<=101;i++) {
    const date=i===0?old:latest;
    const days=[{date_local:date,status:'ScheduleApplies',source:'DTEK'}];
    const slots=[{id:'3.1:'+date,date_local:date,start_utc:kyivMinuteToUtc(date,60),end_utc:kyivMinuteToUtc(date,120),status:'ScheduleApplies',source:'DTEK'}];
    await insert.bind('revision-'+i,'3.1','hash-'+i,kyivMinuteToUtc(date,i+1),'DTEK',JSON.stringify(days),JSON.stringify(slots)).run();
  }
  e.DB.queries=0;
  const response=await req(e,`/v1/analytics?from=${old}&to=${old}&device_id=scoped-test`,v.token);
  assert.equal(response.status,200);
  const {days}=await response.json();
  assert.equal(days[0].planned_outage_minutes,60);
  assert.equal(days[0].revision,'revision-0');
  assert.ok(e.DB.queries<=4);
});

test('A new Viewer receives same-group emergency references for today and tomorrow beyond 100 later revisions',async t=>{
  const today='2026-01-08',tomorrow=nextDate(today);
  const clock=Date.parse(kyivMinuteToUtc(today,300));
  t.mock.timers.enable({apis:['Date'],now:clock});
  const e=env(),group='3.1';
  const notice=date=>({date,status:'EmergencyShutdowns',slots:[]});
  const suspended={today:notice(today),tomorrow:notice(tomorrow)};
  await refreshProvider(e,{[e.YASNO_GROUP]:suspended,[group]:suspended});
  const save=async(id,selected,date,minute,status='ScheduleApplies')=>{
    const days=[{date_local:date,status,source:'YASNO'}];
    const slots=status!=='ScheduleApplies'?[]:[{id:selected+':'+date+':120:240',date_local:date,status,source:'YASNO',
      start_utc:kyivMinuteToUtc(date,120),end_utc:kyivMinuteToUtc(date,240)}];
    await e.DB.prepare('INSERT INTO group_revisions(id,group_id,content_hash,fetched_at,source,days_json,slots_json) VALUES(?,?,?,?,?,?,?)')
      .bind(id,selected,id,kyivMinuteToUtc(today,minute),'YASNO',JSON.stringify(days),JSON.stringify(slots)).run();
  };
  await save('today',group,today,1);
  await save('tomorrow',group,tomorrow,2);
  for(let i=0;i<=101;i++)await save('unpublished-'+i,group,today,3+i,'WaitingForSchedule');
  await save('neighbour','3.2',today,150);
  const v=await viewer(e,group);
  const read=async()=> (await req(e,'/v1/schedule',v.token)).json();
  const result=await read();
  assert.equal(result.group,group);
  assert.deepEqual(result.slots,[]);
  assert.deepEqual(result.reference_days.map(d=>[d.date_local,d.slots[0].id]),[
    [today,group+':'+today+':120:240'],[tomorrow,group+':'+tomorrow+':120:240']
  ]);
  // NoOutages supersedes the previous published slots. A later bulletin
  // must not resurrect obsolete times or select the neighbouring group.
  await save('canceled',group,today,155,'NoOutages');
  assert.deepEqual((await read()).reference_days.map(d=>d.date_local),[tomorrow]);
  t.mock.timers.setTime(Date.parse(kyivMinuteToUtc(tomorrow,5)));
  assert.deepEqual((await read()).reference_days.map(d=>d.date_local),[tomorrow]);
  t.mock.timers.setTime(Date.parse(kyivMinuteToUtc(tomorrow,1440)));
  const newViewer=await viewer(e,group);
  assert.deepEqual((await (await req(e,'/v1/schedule',newViewer.token)).json()).reference_days,[]);
});
test('Changing location suppresses pending reminders only for this session',async()=>{
  const e=env(),a=await viewer(e),b=await viewer(e);await refreshProvider(e,{'37.1':plan(),'3.1':plan()});
  await e.DB.prepare("INSERT INTO notification_log(notification_key,text,created_at,category) VALUES('old','TEST',?,'planned_start')").bind(new Date().toISOString()).run();
  for(const v of [a,b])await e.DB.prepare("INSERT INTO push_delivery(notification_key,session_hash,next_attempt_at) VALUES('old',?,?)").bind(v.session_hash,new Date().toISOString()).run();
  await setLocation(e,a,'3.1');
  assert.ok((await e.DB.prepare('SELECT sent_at FROM push_delivery WHERE session_hash=?').bind(a.session_hash).first()).sent_at);
  assert.equal((await e.DB.prepare('SELECT sent_at FROM push_delivery WHERE session_hash=?').bind(b.session_hash).first()).sent_at,null);
});
test('Custom reminders go only to their group, dedupe retries and cancel obsolete revisions',async t=>{
  const date='2026-11-09',minute=13*60+16;
  t.mock.timers.enable({apis:['Date'],now:Date.parse(kyivMinuteToUtc(date,minute-60))+1000});
  const e=env(),a=await viewer(e,'3.1');await viewer(e,'4.1');await viewer(e);
  await refreshProvider(e,{'37.1':plan(60),'3.1':plan(minute),'4.1':plan(minute-120)});
  await customReminders(e);await customReminders(e);
  const pending=(await e.DB.prepare("SELECT * FROM push_delivery WHERE notification_key LIKE 'group-reminder:%'").all()).results;
  assert.equal(pending.length,1);assert.equal(pending[0].session_hash,a.session_hash);
  await refreshProvider(e,{'37.1':plan(60),'3.1':plan(minute+60),'4.1':plan(minute-120)});
  await customReminders(e);
  assert.ok((await e.DB.prepare('SELECT canceled_at FROM notification_log WHERE notification_key=?').bind(pending[0].notification_key).first()).canceled_at);
});
test('Power text is fixed, concise and contains no humor or countdown',()=>{assert.deepEqual(POWER_OFF_TEXTS,['Світла немає']);assert.deepEqual(POWER_ON_TEXTS,['Світло є']);});
test('True changes produce concise durable text; retries, same-state IDs, startup and heartbeats do not duplicate',async()=>{
  const e=env();let time=Date.now()-60000;
  const event=(state,kind='transition',at=null)=>({event_id:randomUUID(),device_id:'test-sensor',state,kind,observed_at:new Date(at??(time+=1000)).toISOString(),battery_percent:90,plugged:state==='POWER_ON'?1:0});
  const send=events=>req(e,'/v1/events',e.DEVICE_TOKEN,'POST',{events});
  await send([event('POWER_ON','startup')]);const off=event('POWER_OFF');await send([off]);
  const text=(await e.DB.prepare("SELECT text FROM notification_log WHERE notification_key=?").bind('power:'+off.event_id).first()).text;
  assert.ok(POWER_OFF_TEXTS.some(s=>text.startsWith(s)));assert.equal(text,'Світла немає');
  await send([off,event('POWER_OFF'),event('POWER_OFF','heartbeat'),event('POWER_OFF','startup')]);
  assert.equal(e.DB.notices.size,1);assert.equal((await e.DB.prepare('SELECT text FROM notification_log').first()).text,text);
  await send([event('POWER_ON')]);assert.equal(e.DB.notices.size,2);
  assert.ok([...e.DB.notices.values()].some(n=>POWER_ON_TEXTS.some(s=>n.text.startsWith(s))));
});
test('Same timestamp conflict is recorded without a fabricated power push',async()=>{
  const e=env(),time=new Date(Date.now()-1000).toISOString();
  for(const state of ['POWER_ON','POWER_OFF'])await req(e,'/v1/events',e.DEVICE_TOKEN,'POST',{events:[{event_id:randomUUID(),device_id:'test',kind:'transition',state,observed_at:time,battery_percent:90,plugged:state==='POWER_ON'?1:0}]});
  assert.equal(e.DB.events.size,2);assert.equal(e.DB.notices.size,0);
});
test('Local scheduler capability is validated per install and older token registration reverts to system delivery',async()=>{
  const e=env(),a=await viewer(e),b=await viewer(e);
  assert.equal((await req(e,'/v1/viewer/push-token',a.token,'POST',{token:'TEST-token-1234567890123456',local_reminders:true})).status,200);
  assert.equal(JSON.parse((await e.DB.prepare('SELECT preferences FROM viewer_sessions WHERE session_hash=?').bind(a.session_hash).first()).preferences)._local_scheduler,true);
  assert.equal((await(await req(e,'/v1/viewer/preferences',a.token)).json()).preferences._local_scheduler,undefined);
  assert.equal((await(await req(e,'/v1/viewer/preferences',b.token)).json()).preferences._local_scheduler,undefined);
  assert.equal((await req(e,'/v1/viewer/push-token',a.token,'POST',{token:'TEST-token-1234567890123456',local_reminders:'yes'})).status,422);
  await req(e,'/v1/viewer/push-token',a.token,'POST',{token:'TEST-token-1234567890123456'});
  assert.equal(JSON.parse((await e.DB.prepare('SELECT preferences FROM viewer_sessions WHERE session_hash=?').bind(a.session_hash).first()).preferences)._local_scheduler,false);
});
