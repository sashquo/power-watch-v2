import test from 'node:test';
import assert from 'node:assert/strict';
import {parseDtekPage,providerPayload} from '../src/provider.js';
import {parsePlannedResponse,kyivMinuteToUtc} from '../src/schedule.js';
import {TestDB} from './database.js';
import handler from '../src/index.js';
import {groupSchedule} from '../src/locations.js';
import {loadTimeline} from '../src/analytics.js';

// Synthetic published page. No residential address, production observation or copied plan.
const now=Date.parse('2026-10-14T09:16:03Z');
function fixture({date='2026-10-14',updated='14.10.2026 11:00',published=true,hours={},extra={}}={}) {
  const epoch=String(Date.parse(kyivMinuteToUtc(date,0))/1000);
  const values=Object.fromEntries(Array.from({length:24},(_,i)=>[i+1,'yes']));
  Object.assign(values,{'1':'first','6':'second','7':'no','8':'first'},hours);
  const fact={data:{[epoch]:{'GPV1.1':values,'GPV2.1':{...values,'6':'yes','7':'yes','8':'yes'}}},update:updated,today:Number(epoch),...extra};
  return `<html><script>DisconSchedule.showTableFact = ${published}\nDisconSchedule.fact = ${JSON.stringify(fact)}</script></html>`;
}
const browser=html=>({async quickAction(kind,options){assert.equal(kind,'content');assert.equal(options.url,'https://www.dtek-kem.com.ua/ua/shutdowns');assert.equal(options.gotoOptions.waitUntil,'domcontentloaded');assert.equal(options.cookies,undefined);assert.equal(options.userAgent,undefined);return Response.json({success:true,result:html});}});
function env(html){return {DB:new TestDB(),DEVICE_TOKEN:'d'.repeat(64),YASNO_REGION_ID:'25',YASNO_DSO_ID:'902',YASNO_GROUP:'1.1',YASNO_MAPPING_VERIFIED:'true',SCHEDULE_PROVIDER:'DTEK',SCHEDULE_BROWSER:browser(html)};}
const read=(e,path)=>handler.fetch(new Request('https://example.test'+path,{headers:{Authorization:`Bearer ${e.DEVICE_TOKEN}`}}),e);

test('DTEK daily plan normalizes full and half hours, provenance and unpublished tomorrow',()=>{
  const payload=parseDtekPage(fixture(),now),plan=parsePlannedResponse(payload,'1.1');
  assert.deepEqual(plan.slots.map(s=>[s.start_minute,s.end_minute]),[[0,30],[330,450]]);
  assert.equal(plan.slots[1].start_utc,'2026-10-14T02:30:00.000Z');
  assert.equal(plan.sourceUpdatedAt,'2026-10-14T08:00:00.000Z');
  assert.equal(plan.days[0].source,'DTEK');assert.equal(plan.slots[0].source,'DTEK');
  assert.equal(plan.days[1].status,'WaitingForSchedule');assert.equal(plan.days[1].date_local,'2026-10-15');
  assert.throws(()=>parsePlannedResponse(payload,'3.1'));
});
test('DTEK absent, malformed, duplicate or executable page data fails closed without executing scripts',()=>{
  for(const html of ['<html>Access denied</html>',fixture().replace('DisconSchedule.fact = {','DisconSchedule.fact = evil({'),fixture()+fixture(),fixture({extra:{update:'garbage'}})])assert.throws(()=>parseDtekPage(html,now));
  assert.throws(()=>parseDtekPage(fixture().replace('"yes"','"unexpected"'),now));
  assert.throws(()=>parseDtekPage(fixture().replace('"24":"yes"','"25":"yes"'),now));
  assert.throws(()=>parseDtekPage(fixture().replace(',"24":"yes"',''),now));
});
test('DTEK disabled publication and uncertain cells never become exact active reminders',()=>{
  assert.equal(parseDtekPage(fixture({published:false}),now)['1.1'].today.status,'EmergencyShutdowns');
  for(const type of ['maybe','mfirst','msecond']) {
    const day=parseDtekPage(fixture({hours:{'10':type}}),now)['1.1'].today;
    assert.equal(day.status,'WaitingForSchedule');assert.equal(day.slots.length,0);
  }
});
test('DTEK all yes is a known zero plan; an absent group-day is unknown',()=>{
  const hours=Object.fromEntries(Array.from({length:24},(_,i)=>[i+1,'yes']));
  assert.equal(parseDtekPage(fixture({hours}),now)['1.1'].today.status,'NoOutages');
  const html=fixture().replace('"GPV1.1":','"GPV3.1":');
  assert.equal(parseDtekPage(html,now)['1.1'],undefined);
});
test('DTEK never relabels old days and rejects future source clocks or non-midnight epochs',()=>{
  assert.throws(()=>parseDtekPage(fixture({date:'2026-10-13'}),now));
  assert.throws(()=>parseDtekPage(fixture({updated:'14.10.2026 23:00'}),now));
  assert.throws(()=>parseDtekPage(fixture({updated:'31.02.2026 11:00'}),now));
  const html=fixture().replaceAll(String(Date.parse(kyivMinuteToUtc('2026-10-14',0))/1000),String(Date.parse(kyivMinuteToUtc('2026-10-14',30))/1000));
  assert.throws(()=>parseDtekPage(html,now));
});
test('DTEK winter offsets use Kyiv and repeated-hour boundaries fail closed',()=>{
  const n=Date.parse('2026-12-14T10:00:00Z');
  const plan=parsePlannedResponse(parseDtekPage(fixture({date:'2026-12-14',updated:'14.12.2026 11:00'}),n),'1.1');
  assert.equal(plan.slots[0].start_utc,'2026-12-13T22:00:00.000Z');
  const payload=parseDtekPage(fixture({date:'2026-10-25',updated:'25.10.2026 10:00',hours:{'4':'second'}}),Date.parse('2026-10-25T09:00:00Z'));
  assert.throws(()=>parsePlannedResponse(payload,'1.1'),/Ambiguous/);
});
test('DTEK Browser Run failures, challenges and missing binding do not fall back to empty YASNO',async t=>{
  t.mock.timers.enable({apis:['Date'],now});
  const original=globalThis.fetch;globalThis.fetch=()=>{throw new Error('must not call YASNO');};
  try {
    for(const response of [new Response('',{status:429}),new Response('',{status:403}),Response.json({success:true,result:'Access denied'}),Response.json({success:false,result:fixture()})]) {
      await assert.rejects(()=>providerPayload({SCHEDULE_PROVIDER:'DTEK',SCHEDULE_BROWSER:{quickAction:async()=>response}}));
    }
    await assert.rejects(()=>providerPayload({SCHEDULE_PROVIDER:'DTEK'}));
    assert.ok((await providerPayload({SCHEDULE_PROVIDER:'DTEK',SCHEDULE_BROWSER:browser(fixture())}))['1.1']);
  }finally{globalThis.fetch=original;}
});
test('DTEK replaces empty emergency source end to end; selected groups, comparison and immutable checked time remain correct',async t=>{
  t.mock.timers.enable({apis:['Date'],now});const e=env(fixture());
  await handler.scheduled({},e);
  const s=await(await read(e,'/v1/schedule')).json();assert.equal(s.state,'FRESH');assert.match(s.provider,/індивідуальний/);assert.equal(s.days[0].source,'DTEK');assert.equal(s.slots.length,2);
  const unmapped=await(await read(e,'/v1/timeline?date=2026-10-14')).json();
  assert.equal(unmapped.comparison.windows.length,0);
  await e.DB.prepare("INSERT INTO device_state(device_id,last_known_state,last_observed_at,last_received_at) VALUES('test','POWER_ON',?,?)").bind(new Date(now).toISOString(),new Date(now).toISOString()).run();
  const timeline=await(await read(e,'/v1/timeline?date=2026-10-14')).json();assert.equal(timeline.planned_outage_minutes,150);assert.equal(timeline.plan_basis,'current');assert.equal(timeline.comparison.windows.length,2);
  const summary=await(await read(e,'/v1/summary')).json();assert.equal(summary.planned_outage_minutes,150);
  const analytics=await(await read(e,'/v1/analytics?from=2026-10-14&to=2026-10-14')).json();assert.equal(analytics.days[0].planned_outage_minutes,150);
  assert.equal((await groupSchedule(e,'2.1')).slots.length,1);
  const scoped=await loadTimeline({...e,SCHEDULE_CONTEXT:{group:'2.1'}},'2026-10-14','',now);assert.equal(scoped.planned_outage_minutes,30);
  const tomorrow=await(await read(e,'/v1/timeline?date=2026-10-15')).json();assert.equal(tomorrow.planned_outage_minutes,null);assert.equal(tomorrow.day_status,'WaitingForSchedule');
  const meta=await e.DB.prepare('SELECT * FROM schedule_meta').first();t.mock.timers.setTime(now+21*60000);await handler.scheduled({},e);
  const next=await e.DB.prepare('SELECT * FROM schedule_meta').first();assert.equal(next.revision,meta.revision);assert.notEqual(next.fetched_at,meta.fetched_at);
  assert.equal((await e.DB.prepare('SELECT source FROM schedule_revisions LIMIT 1').first()).source,'DTEK');assert.equal(e.DB.events.size,0);
});
test('DTEK failure preserves last good plan as STALE, suppresses reminders and limits read-triggered retries',async t=>{
  t.mock.method(globalThis,'fetch',async()=>new Response('',{status:503}));
  t.mock.timers.enable({apis:['Date'],now});const e=env(fixture());await handler.scheduled({},e);
  t.mock.timers.setTime(now+21*60000);let attempts=0;e.SCHEDULE_BROWSER={quickAction:async()=>{attempts++;return new Response('',{status:429});}};
  await handler.scheduled({},e);
  const s=await(await read(e,'/v1/schedule')).json();assert.equal(s.state,'STALE');assert.equal(s.slots.length,2);assert.equal(s.source_error,'provider_unavailable');assert.equal(attempts,1);
  t.mock.timers.setTime(now+23*60000);await read(e,'/v1/schedule');assert.equal(attempts,1);
  assert.equal((await e.DB.prepare("SELECT COUNT(*) n FROM notification_log WHERE category IN ('planned_start','planned_end') AND canceled_at IS NULL").first()).n,0);
  e.SCHEDULE_BROWSER=browser(fixture());t.mock.timers.setTime(now+27*60000);await handler.scheduled({},e);
  assert.equal((await(await read(e,'/v1/schedule')).json()).state,'FRESH');
});

function fallbackPlan() {
  return {'1.1':{
    today:{date:'2026-10-14T00:00:00+03:00',status:'ScheduleApplies',slots:[
      {start:0,end:330,type:'NotPlanned'},{start:330,end:450,type:'Definite'},{start:450,end:1440,type:'NotPlanned'}
    ]},
    tomorrow:{date:'2026-10-15T00:00:00+03:00',status:'WaitingForSchedule',slots:[]},
    updatedOn:'2026-10-14T08:00:00Z'
  }};
}

test('DTEK outage recovers a complete same-day YASNO plan and then returns to DTEK',async t=>{
  t.mock.timers.enable({apis:['Date'],now});
  const e=env(fixture());let calls=0;
  e.SCHEDULE_BROWSER={quickAction:async()=>new Response('',{status:429})};
  t.mock.method(globalThis,'fetch',async(url,options)=>{
    calls++;assert.equal(String(url),'https://app.yasno.ua/api/blackout-service/public/shutdowns/regions/25/dsos/902/planned-outages');
    assert.equal(options.redirect,'manual');return Response.json(fallbackPlan());
  });
  await handler.scheduled({},e);
  const saved=await(await read(e,'/v1/schedule')).json();
  assert.equal(saved.state,'FRESH');assert.equal(saved.days[0].source,'YASNO');
  assert.deepEqual(saved.slots.map(s=>[s.start_utc,s.end_utc]),[['2026-10-14T02:30:00.000Z','2026-10-14T04:30:00.000Z']]);
  assert.equal((await loadTimeline(e,'2026-10-14','',now)).planned_outage_minutes,120);
  assert.equal((await e.DB.prepare('SELECT source FROM provider_checks ORDER BY checked_at DESC LIMIT 1').first()).source,'YASNO');
  await read(e,'/v1/schedule');await handler.scheduled({},e);assert.equal(calls,1);
  e.SCHEDULE_BROWSER=browser(fixture());
  t.mock.timers.setTime(now+21*60000);await handler.scheduled({},e);
  const restored=await(await read(e,'/v1/schedule')).json();
  assert.equal(restored.state,'FRESH');assert.equal(restored.days[0].source,'DTEK');
  assert.equal(calls,1);assert.equal(e.DB.events.size,0);
});

test('A pending YASNO placeholder after New Year does not hide today or promise power tomorrow',async t=>{
  t.mock.timers.enable({apis:['Date'],now:Date.parse('2026-12-31T04:13:00Z')});
  const e=env(''),p=fallbackPlan(),day=p['1.1'];
  day.updatedOn='2026-12-30T22:34:32+00:00';
  day.today.date='2026-12-31T00:00:00+02:00';
  day.tomorrow.date='2027-01-01T00:00:00+02:00';
  const neutral={start:0,end:1440,type:'NotPlanned'};
  day.tomorrow.slots=[neutral];
  t.mock.method(globalThis,'fetch',async()=>Response.json(p));
  await handler.scheduled({},e);
  const current=await(await read(e,'/v1/schedule')).json();
  assert.equal(current.state,'FRESH');
  assert.deepEqual(current.days.map(d=>d.status),['ScheduleApplies','WaitingForSchedule']);
  assert.deepEqual(current.slots.map(s=>[s.start_utc,s.end_utc]),[['2026-12-31T03:30:00.000Z','2026-12-31T05:30:00.000Z']]);
  assert.deepEqual((await providerPayload(e))['1.1'].tomorrow.slots,[]);
  for(const slots of [[{...neutral,end:1439}],[{...neutral,start:'0'}],[{...neutral,type:'Definite'}],[neutral,neutral]]) {
    day.tomorrow.slots=slots;
    await assert.rejects(()=>providerPayload(e),/provider_unavailable/);
  }
});

test('Conflicting fallback notices, incomplete, old and unverified plans never overwrite a same-day DTEK plan',async t=>{
  t.mock.timers.enable({apis:['Date'],now});
  const e=env(fixture());await handler.scheduled({},e);
  const before=await e.DB.prepare('SELECT * FROM schedule_meta').first();
  e.SCHEDULE_BROWSER={quickAction:async()=>new Response('',{status:422})};
  for(const change of [
    p=>{p['1.1'].today.status='EmergencyShutdowns';p['1.1'].today.slots=[];},
    p=>{p['1.1'].today.status='WaitingForSchedule';p['1.1'].today.slots=[];},
    p=>{p['1.1'].today.date='2026-10-13';},
    p=>{p['1.1'].tomorrow.date='2026-10-16';},
    p=>{p['1.1'].today.slots.pop();},
    p=>{p['1.1'].today.slots[1].start=329;},
    p=>{p['1.1'].updatedOn='2026-10-10T08:00:00Z';},
    p=>{p['1.1'].updatedOn='2026-10-14T20:00:00Z';},
    p=>{delete p['1.1'];}
  ]) {
    const p=fallbackPlan();change(p);
    t.mock.method(globalThis,'fetch',async()=>Response.json(p));
    t.mock.timers.setTime(Date.now()+21*60000);
    await handler.scheduled({},e);
    const saved=await(await read(e,'/v1/schedule')).json();
    assert.equal(saved.state,'STALE');assert.equal(saved.days[0].source,'DTEK');
    assert.equal(saved.slots.length,2);
    assert.equal(saved.reference_days.length,p['1.1']?.today.status==='EmergencyShutdowns'?1:0);
    if(p['1.1']?.today.status==='EmergencyShutdowns')assert.equal(saved.source_error,'yasno_emergency');
    if(p['1.1']?.today.status==='WaitingForSchedule')assert.equal(saved.source_error,'yasno_waiting');
    assert.equal((await e.DB.prepare('SELECT revision FROM schedule_meta').first()).revision,before.revision);
  }
  e.YASNO_MAPPING_VERIFIED='false';
  const blocked=t.mock.method(globalThis,'fetch',()=>{throw new Error('Unverified fallback requested');});
  await assert.rejects(()=>providerPayload(e));
  assert.equal(blocked.mock.callCount(),0);
});

function fallbackNotice(status='EmergencyShutdowns') {
  return {'1.1':{
    today:{date:'2026-10-14T00:00:00+03:00',status,slots:[]},
    tomorrow:{date:'2026-10-15T00:00:00+03:00',status,slots:[]},
    updatedOn:'2026-10-12T06:46:23+00:00'
  }};
}

test('Ongoing YASNO emergency replaces a placeholder after rollover, not the individual plan archive; DTEK recovers',async t=>{
  t.mock.timers.enable({apis:['Date'],now:now-86400000});
  const e=env(fixture({date:'2026-10-13',updated:'13.10.2026 11:00'}));
  await handler.scheduled({},e);
  const yesterday=await e.DB.prepare('SELECT * FROM schedule_revisions').first();
  assert.equal(JSON.parse(yesterday.days_json)[1].status,'WaitingForSchedule');
  e.SCHEDULE_BROWSER=browser('<html>no schedule here</html>');
  t.mock.method(globalThis,'fetch',async()=>Response.json(fallbackNotice(),{headers:{date:new Date().toUTCString()}}));
  t.mock.timers.setTime(now);
  await handler.scheduled({},e);
  const notice=await(await read(e,'/v1/schedule')).json();
  assert.equal(notice.state,'FRESH');
  assert.equal(notice.source_updated_at,'2026-10-12T06:46:23.000Z');
  assert.deepEqual(notice.days.map(d=>[d.date_local,d.status,d.source]),[
    ['2026-10-14','EmergencyShutdowns','YASNO'],['2026-10-15','EmergencyShutdowns','YASNO']
  ]);
  assert.deepEqual(notice.slots,[]);
  assert.deepEqual(notice.reference_days,[]);
  assert.equal(notice.group,e.YASNO_GROUP);
  assert.equal((await(await read(e,'/v1/status')).json()).schedule.state,'SUSPENDED');
  assert.equal((await loadTimeline(e,'2026-10-14','',now)).planned_outage_minutes,null);
  assert.equal((await loadTimeline(e,'2026-10-13','',now)).planned_outage_minutes,150);
  assert.deepEqual(await e.DB.prepare('SELECT * FROM schedule_revisions WHERE id=?').bind(yesterday.id).first(),yesterday);
  assert.equal((await e.DB.prepare("SELECT count(*) AS n FROM notification_log WHERE category IN ('planned_start','planned_end','power') AND canceled_at IS NULL").first()).n,0);
  t.mock.timers.setTime(now+21*60000);
  await handler.scheduled({},e);
  assert.equal((await e.DB.prepare('SELECT COUNT(*) AS n FROM schedule_revisions').first()).n,2);
  e.SCHEDULE_BROWSER=browser(fixture());
  t.mock.timers.setTime(now+42*60000);
  await handler.scheduled({},e);
  const restored=await(await read(e,'/v1/schedule')).json();
  assert.equal(restored.state,'FRESH');
  assert.equal(restored.days[0].source,'DTEK');
  assert.equal(restored.slots.length,2);
  assert.deepEqual(restored.reference_days,[]);
  assert.equal(e.DB.events.size,0);
});

test('Only the latest exact DTEK day survives as an advisory reference during suspension, isolated from active APIs',async t=>{
  t.mock.timers.enable({apis:['Date'],now});
  const e=env(fixture());
  const first=await(await read(e,'/v1/schedule')).json();
  assert.deepEqual(first.reference_days,[]);
  e.SCHEDULE_BROWSER=browser(fixture({hours:{'8':'no'}}));
  t.mock.timers.setTime(now+21*60000);
  const changed=await(await read(e,'/v1/schedule')).json();
  assert.notDeepEqual(first.slots,changed.slots);
  e.SCHEDULE_BROWSER=browser(fixture({published:false}));
  t.mock.timers.setTime(now+42*60000);
  await handler.scheduled({},e);
  const saved=await(await read(e,'/v1/schedule')).json();
  assert.equal(saved.group,e.YASNO_GROUP);
  assert.deepEqual(saved.slots,[]);
  assert.deepEqual(saved.days.map(day=>day.status),['EmergencyShutdowns','EmergencyShutdowns']);
  assert.deepEqual(saved.reference_days,[{
    date_local:'2026-10-14',status:'ScheduleApplies',source:'DTEK',fetched_at:changed.fetched_at,slots:changed.slots
  }]);
  const status=await(await read(e,'/v1/status')).json();
  assert.equal(status.schedule.state,'SUSPENDED');
  assert.equal(status.schedule.reference_days,undefined);
  const timeline=await(await read(e,'/v1/timeline?date=2026-10-14')).json();
  assert.deepEqual(timeline.planned,[]);
  assert.equal(timeline.planned_outage_minutes,null);
  assert.equal((await e.DB.prepare('SELECT count(*) AS n FROM schedule_slots').first()).n,0);
  assert.equal((await e.DB.prepare("SELECT count(*) AS n FROM notification_log WHERE category IN ('planned_start','planned_end') AND canceled_at IS NULL").first()).n,0);
  t.mock.timers.setTime(now+63*60000);
  e.SCHEDULE_BROWSER=browser(fixture());
  assert.deepEqual((await(await read(e,'/v1/schedule')).json()).reference_days,[]);
});

test('Emergency projection reads original slots from a group-bound legacy snapshot, never its neighbour',async t=>{
  t.mock.timers.enable({apis:['Date'],now});
  const e=env(fixture());
  const exact=await(await read(e,'/v1/schedule')).json();
  await e.DB.prepare('DELETE FROM group_revisions').run();
  e.SCHEDULE_BROWSER=browser(fixture({published:false}));
  t.mock.timers.setTime(now+21*60000);
  const suspended=await(await read(e,'/v1/schedule')).json();
  assert.deepEqual(suspended.reference_days[0].slots,exact.slots);
  await e.DB.prepare("UPDATE schedule_revisions SET slots_json=replace(slots_json,'1.1:','2.1:')").run();
  assert.deepEqual((await(await read(e,'/v1/schedule')).json()).reference_days,[]);
});

test('A valid unpublished today can coexist with an exact tomorrow; unrelated invalid groups never supply times',async t=>{
  t.mock.timers.enable({apis:['Date'],now});
  const e=env(''),notice=fallbackNotice('WaitingForSchedule');
  notice['1.1'].updatedOn=new Date(now).toISOString();
  notice['1.1'].tomorrow={...fallbackPlan()['1.1'].today,date:'2026-10-15T00:00:00+03:00'};
  notice['2.1']=structuredClone(notice['1.1']);
  notice['2.1'].tomorrow.slots.pop();
  t.mock.method(globalThis,'fetch',async()=>Response.json(notice));
  await handler.scheduled({},e);
  const current=await(await read(e,'/v1/schedule')).json();
  assert.equal(current.days[0].status,'WaitingForSchedule');
  assert.deepEqual(current.slots.map(s=>[s.date_local,s.start_utc,s.end_utc]),[
    ['2026-10-15','2026-10-15T02:30:00.000Z','2026-10-15T04:30:00.000Z']
  ]);
  assert.equal((await groupSchedule(e,'2.1')).state,'UNAVAILABLE');
});

test('Kyiv midnight rechecks the new date without waiting twenty minutes or bypassing the existing minimum lease',async t=>{
  const midnight=Date.parse(kyivMinuteToUtc('2026-10-14',0));
  t.mock.timers.enable({apis:['Date'],now:midnight-2*60000});
  const e=env(fixture({date:'2026-10-13',updated:'13.10.2026 23:45'}));
  await handler.scheduled({},e);
  e.SCHEDULE_BROWSER=browser('');
  const fallback=t.mock.method(globalThis,'fetch',async()=>Response.json(fallbackNotice()));
  t.mock.timers.setTime(midnight+60000);
  await read(e,'/v1/schedule');
  assert.equal(fallback.mock.callCount(),0);
  t.mock.timers.setTime(midnight+4*60000);
  await handler.scheduled({},e);
  const s=await(await read(e,'/v1/schedule')).json();
  assert.equal(fallback.mock.callCount(),1);
  assert.equal(s.days[0].date_local,'2026-10-14');
  assert.equal(s.days[0].status,'EmergencyShutdowns');
});

test('Fallback rejects invented intervals, wrong Kyiv midnight, stale HTTP, bad metadata or stale exact tomorrow',async t=>{
  t.mock.timers.enable({apis:['Date'],now});
  const e=env('');
  let notice,headers;
  t.mock.method(globalThis,'fetch',async()=>Response.json(notice,{headers}));
  for(const mutate of [
    item=>{item.today.slots=[{start:90,end:210,type:'Definite'}];},
    item=>{item.tomorrow.date='2026-10-15T00:00:00+02:00';},
    item=>{item.today.date='2026-10-14T04:00:00+03:00';},
    item=>{item.updatedOn='2026-10-14T20:00:00Z';},
    item=>{delete item.updatedOn;},
    item=>{item.tomorrow={...fallbackPlan()['1.1'].today,date:'2026-10-15T00:00:00+03:00'};},
    ()=>{headers.age='1800';},
    ()=>{headers.date=new Date(now-31*60000).toUTCString();}
  ]) {
    notice=fallbackNotice();headers={};mutate(notice['1.1']);
    await assert.rejects(()=>providerPayload(e),/provider_unavailable/);
  }
});
test('A changed DTEK plan cancels old pending reminders and keeps both source revisions',async t=>{
  t.mock.timers.enable({apis:['Date'],now});const e=env(fixture());await handler.scheduled({},e);
  const first=await e.DB.prepare('SELECT revision FROM schedule_meta').first();
  await e.DB.prepare("INSERT INTO notification_log(notification_key,text,created_at,category,revision,expires_at) VALUES('test-old','TEST',?,'planned_end',?,?)").bind(new Date().toISOString(),first.revision,new Date(now+86400000).toISOString()).run();
  e.SCHEDULE_BROWSER=browser(fixture({hours:{'8':'no'}}));t.mock.timers.setTime(now+21*60000);await handler.scheduled({},e);
  assert.notEqual((await e.DB.prepare('SELECT revision FROM schedule_meta').first()).revision,first.revision);
  assert.ok((await e.DB.prepare("SELECT canceled_at FROM notification_log WHERE notification_key='test-old'").first()).canceled_at);
  assert.equal((await e.DB.prepare('SELECT COUNT(*) n FROM schedule_revisions').first()).n,2);assert.equal(e.DB.events.size,0);
});
