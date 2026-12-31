import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import handler from '../src/index.js';
import {TestDB} from './database.js';
import {hash,pair} from '../src/security.js';
import {manualImport} from '../src/import.js';
import {persistEvents} from '../src/ingest.js';
import {deliveryAllowed,plannedAllowed} from '../src/notification-policy.js';
import {dayBounds,nextDate,loadTimeline} from '../src/analytics.js';
import {refreshProvider,groupSchedule} from '../src/locations.js';
import {readChanges} from '../src/changes.js';
import {smartChange} from '../src/smart-message.js';
import {compareVersions} from '../src/change-math.js';

const date='2026-01-12',now=Date.parse(date+'T10:00:00Z');
const at=s=>new Date(now+s*1000).toISOString();
const on='POWER_ON',off='POWER_OFF';
const event=(s,state=on,kind='heartbeat',device_id='meter')=>({
  event_id:crypto.randomUUID(),device_id,observed_at:at(s),kind,state,battery_percent:59,plugged:state===on?1:0
});
const slot=(a,b)=>({start_utc:at(a),end_utc:at(b)});
const day=(...slots)=>({verified:true,days:[{date_local:date,status:'ScheduleApplies',slots}]});
function init(t){
  t.mock.timers.enable({apis:['Date'],now});
  return {DB:new TestDB(),YASNO_GROUP:'1.1',YASNO_MAPPING_VERIFIED:'true',ADMIN_TOKEN:'a'.repeat(64),DEVICE_TOKEN:'d'.repeat(64)};
}
const request=(e,path,method='GET',body,token=e.DEVICE_TOKEN)=>handler.fetch(
  new Request('https://example.test/v1/'+path,{method,headers:{Authorization:'Bearer '+token},body:JSON.stringify(body)}),e);
async function register(e){
  const token='t'.repeat(64);
  await e.DB.prepare(`INSERT INTO viewer_sessions(session_hash,installation_id,created_at,expires_at,push_token)
    VALUES(?,'fixture',?,?,'local')`).bind(await hash(token),at(-60),at(86400)).run();
  return token;
}
const count=(e,table)=>e.DB.db.prepare('SELECT COUNT(*) AS n FROM '+table).get().n;
const first=(e,table)=>e.DB.db.prepare('SELECT * FROM '+table).get();

for(const otherFirst of [true,false]) test('Concurrent heartbeat and transition commit one alert, heartbeat first='+otherFirst,async t=>{
  const e=init(t);
  await register(e);
  await persistEvents([event(-120)],e);
  const heartbeat=event(-60),transition=event(-30,off,'transition');
  const write=e.DB.batch.bind(e.DB);
  e.DB.batch=async sql=>{
    e.DB.batch=write;
    await persistEvents([otherFirst?heartbeat:transition],e);
    return write(sql);
  };
  await persistEvents([otherFirst?transition:heartbeat],e);
  assert.equal(e.DB.events.size,3);
  assert.equal(first(e,'device_state').last_known_state,off);
  assert.equal(count(e,'push_delivery'),1);
  assert.deepEqual([...e.DB.notices.keys()],['power:'+transition.event_id]);
});
test('Idempotent replay differs from an ID conflict including a conflict within one batch',async t=>{
  const e=init(t),a=event(-10),b={...a,state:off,plugged:0};
  const send=events=>request(e,'events','POST',{events});
  assert.equal((await send([a,b])).status,409);
  assert.equal(e.DB.events.size,0);
  for(const row of [a,a])assert.equal((await send([row])).status,200);
  assert.equal((await send([b])).status,409);
  assert.deepEqual([...e.DB.events.values()].map(r=>r.state),[on]);
});
test('A disputed predecessor proves neither restoration nor an alert',async t=>{
  const e=init(t);
  await persistEvents([event(-40),event(-40,off)],e);
  await persistEvents([event(-30,on,'transition')],e);
  const d=(await (await request(e,'status')).json()).devices[0];
  assert.equal(d.current_state_since,null);
  assert.equal(d.last_confirmed_restoration_at,null);
  assert.equal(e.DB.notices.size,0);
});
test('Two seconds ahead waits for observation time without losing the alert',async t=>{
  const e=init(t),a=event(2,off,'transition');
  await register(e);
  await persistEvents([event(-40),a],e);
  const p=first(e,'notification_log');
  assert.equal(first(e,'push_delivery').next_attempt_at,at(2));
  assert.equal(await deliveryAllowed(e,p,a,now),false);
  assert.equal(await deliveryAllowed(e,p,a,now+2000),true);
  assert.equal(await deliveryAllowed(e,p,a,now+302000),false);
  t.mock.timers.setTime(now+5000);
  assert.equal((await (await request(e,'status')).json()).devices[0].current_state_since,at(2));
});
test('Old device history cannot select itself, impersonate grid or silence active alerts',async t=>{
  const e=init(t);
  e.SENSOR_DEVICE_ID='meter';
  const c={...slot(3600,7200),group:'1.1'};
  await manualImport(e,day(c));
  await persistEvents([event(-40),event(-1,off,'startup','aaa'),event(-1,off,'startup','zzz')],e);
  assert.equal(await plannedAllowed(e,'planned_start',c),true);
  assert.deepEqual((await (await request(e,'status')).json()).devices.map(x=>x.device_id),['meter']);
  assert.equal((await request(e,'events','POST',{events:[event(0,on,'startup','ecoflow-usb')]})).status,422);
  assert.equal((await request({...e,ECOFLOW_GRID_PRIMARY:'true'},'events','POST',{events:[event(0)]})).status,410);
  assert.equal(e.DB.events.size,3);
});
test('A failed pairing transaction does not spend the code, retry grants exactly one session',async t=>{
  const e=init(t),data={installation_id:crypto.randomUUID(),code:'c'.repeat(64)};
  await e.DB.prepare('INSERT INTO pairing_codes(code_hash,expires_at) VALUES(?,?)').bind(await hash(data.code),at(60)).run();
  e.DB.db.exec("CREATE TRIGGER fail BEFORE UPDATE ON pairing_codes BEGIN SELECT RAISE(ABORT,'fixture'); END");
  await assert.rejects(pair(data,e),/fixture/);
  assert.equal(count(e,'viewer_sessions'),0);
  assert.equal(first(e,'pairing_codes').used_at,null);
  e.DB.db.exec('DROP TRIGGER fail');
  assert.ok((await pair(data,e)).token);
  assert.equal(await pair(data,e),null);
  assert.equal(count(e,'viewer_sessions'),1);
});
test('Disjoint simultaneous preferences survive and a normal session cannot run down the pairing budget',async t=>{
  const e=init(t),token=await register(e);
  const prefs=x=>request(e,'viewer/preferences',x?'PATCH':'GET',x,token);
  for(const result of await Promise.all([prefs({schedule:false}),prefs({power:false})]))assert.equal(result.status,200);
  for(let i=0;i<12;i++)assert.equal((await prefs()).status,200);
  const {preferences}=await (await prefs()).json();
  assert.equal(preferences.schedule,false);
  assert.equal(preferences.power,false);
  assert.equal((await request(e,'viewer/pair','POST',null)).status,401);
  assert.equal((await request(e,'viewer/push-token','POST',null,token)).status,422);
  assert.equal((await prefs({extra:'a'.repeat(8250)})).status,413);
  for(const bad of ['0099-01-01','9999-12-31'])assert.equal((await request(e,'timeline?date='+bad)).status,422);
});
test('HTTP manual import supports seven days of 48 slots, correct Kyiv minutes and strict limits',async t=>{
  const e=init(t);
  const days=Array.from({length:7},(_,d)=>{
    const date_local=nextDate(date,d),[a]=dayBounds(date_local);
    return {date_local,status:'ScheduleApplies',slots:Array.from({length:48},(_,i)=>{
      const s=a+1800000*i;
      return {start_utc:new Date(s).toISOString(),end_utc:new Date(s+600000).toISOString()};
    })};
  });
  const post=body=>request(e,'admin/schedule','POST',body,e.ADMIN_TOKEN);
  assert.equal((await post({verified:true,days})).status,201);
  const plan=await (await request(e,'schedule?cached=1')).json();
  assert.equal(plan.slots.length,336);
  assert.equal(first(e,'schedule_slots').start_minute,0);
  assert.equal(first(e,'schedule_meta').group_id,'1.1');
  days[0].slots.push(days[0].slots[0]);
  assert.equal((await post({verified:true,days})).status,422);
  assert.equal((await post('a'.repeat(65536))).status,413);
  assert.equal(count(e,'schedule_slots'),336);
});
test('Adjacent slots form one reminder and a midnight without the next bulletin is not a restoration',async t=>{
  const e=init(t);
  await persistEvents([event(-30,off)],e);
  await manualImport(e,day(slot(-120,-60),slot(-60,600)));
  const end=(a,b)=>plannedAllowed(e,'planned_end',{group:'1.1',...slot(a,b)});
  assert.equal(await end(-120,600),true);
  assert.equal(await end(-60,600),false);
  await manualImport(e,day(slot(-120,43200)));
  assert.equal(await end(-120,43200),false);
});
test('Saved revision cannot borrow a fresh timestamp and another group cannot borrow a sensor',async t=>{
  const e=init(t);
  await persistEvents([event(-30,off)],e);
  await manualImport(e,day(slot(-60,3600)));
  e.DB.db.exec('DELETE FROM schedule_days; DELETE FROM schedule_slots');
  const saved=await loadTimeline(e,date,'meter',now);
  assert.equal(saved.plan_basis,'saved');
  assert.equal(saved.schedule_verified,false);
  e.SCHEDULE_CONTEXT={group:'2.1'};
  const other=await loadTimeline(e,date,'meter',now);
  assert.equal(other.planned_overlap_minutes,null);
  assert.equal(other.unplanned_observed_minutes,null);
});
test('Failure at the delivery insert rolls the entire version back, retry is actionable and scoped',async t=>{
  const e=init(t);
  await register(e);
  const put=(a)=>manualImport(e,day(slot(a,a+7200)));
  await put(14400);
  const initial=first(e,'group_revisions').id;
  e.DB.db.exec("CREATE TRIGGER fail BEFORE INSERT ON push_delivery BEGIN SELECT RAISE(ABORT,'fixture'); END");
  await assert.rejects(put(15000),/fixture/);
  assert.equal(count(e,'group_revisions'),1);
  assert.equal(count(e,'notification_log'),0);
  assert.equal(first(e,'schedule_slots').start_utc,at(14400));
  e.DB.db.exec('DROP TRIGGER fail');
  await put(15000);
  await put(15600);
  const n=e.DB.db.prepare('SELECT * FROM notification_log WHERE canceled_at IS NULL').get();
  assert.equal(await deliveryAllowed(e,n,null),true);
  const link='grouped-'+n.revision;
  const grouped=await readChanges(e,null,link);
  assert.equal(grouped.change.previous_revision_id,initial);
  assert.notEqual((await readChanges(e,null,n.revision)).change.previous_revision_id,initial);
  assert.equal(await readChanges({...e,SCHEDULE_CONTEXT:{group:'2.1'}},null,link),null);
  e.DB.db.exec("UPDATE schedule_meta SET last_error='failed'");
  assert.equal(await deliveryAllowed(e,n,null),false);
  e.DB.db.exec('DELETE FROM notification_log');
  assert.equal(count(e,'push_delivery'),0);
});
test('News disabled and cached schedule checks do not contact providers or change D1',async t=>{
  const e=init(t);
  e.YASNO_REGION_ID='25';e.YASNO_DSO_ID='902';
  const fetch=t.mock.method(globalThis,'fetch',async()=>new Response('',{status:503}));
  const before=e.DB.db.prepare('SELECT total_changes() AS n').get().n;
  for(const path of ['schedule?cached=1','energy'])assert.equal((await request(e,path)).status,200);
  assert.equal(e.DB.db.prepare('SELECT total_changes() AS n').get().n,before);
  assert.equal(fetch.mock.callCount(),0);
});
test('Missing grid binding fails cron visibly, while independent cleanup still runs',async t=>{
  const e=init(t);
  e.ECOFLOW_GRID_PRIMARY='true';
  e.DB.db.exec("INSERT INTO auth_limits VALUES('old',1,'2000-01-01')");
  await assert.rejects(handler.scheduled({},e),/scheduled_failure:cron/);
  assert.equal(count(e,'auth_limits'),0);
});
test('Malformed optional plan does not inflate checks or prevent primary update',async t=>{
  const e=init(t);
  const valid={today:{date,status:'ScheduleApplies',slots:[{start:900,end:960,type:'Definite'}]},
    tomorrow:{date:nextDate(date),status:'WaitingForSchedule',slots:[]},updatedOn:at(0)};
  await refreshProvider(e,{'1.1':valid,'2.1':{bad:true}});
  assert.equal((await groupSchedule(e,'1.1')).state,'FRESH');
  assert.equal((await groupSchedule(e,'2.1')).state,'UNAVAILABLE');
  assert.equal(count(e,'provider_group_checks'),1);
  assert.equal(first(e,'provider_group_checks').group_id,'1.1');
});
test('Telegram respects grouping time and rejects personal group updates',async t=>{
  const e=init(t);
  e.TELEGRAM_BOT_TOKEN='fixture';e.TELEGRAM_CHAT_ID='fixture';
  const send=t.mock.method(globalThis,'fetch',async()=>Response.json({ok:true}));
  const insert=e.DB.db.prepare("INSERT INTO notification_log(notification_key,category,text,created_at,expires_at,context_json) VALUES(?,'schedule','fixture',?,?,?)");
  for(const group of ['1.1','2.1'])insert.run(group,at(0),at(600),JSON.stringify({group,due_at:at(180)}));
  await handler.scheduled({},e);assert.equal(send.mock.callCount(),0);
  t.mock.timers.setTime(now+180000);
  await handler.scheduled({},e);assert.equal(send.mock.callCount(),1);
  assert.equal(e.DB.db.prepare("SELECT sent_at FROM notification_log WHERE notification_key='2.1'").get().sent_at,null);
});
test('Tomorrow text uses complete Ukrainian words',()=>{
  const frame={days:[{date_local:nextDate(date),status:'ScheduleApplies'}],slots:[]};
  const edit={...frame,slots:[{...slot(86400,90000),date_local:nextDate(date),status:'ScheduleApplies'}]};
  const message=smartChange(compareVersions(frame,edit),0,now);
  assert.equal(message.body,'До завтра 13:00');
  assert.match(message.title,/завтра о 12:00/);
});
test('Legacy migration backfills proven scope only, even on repeat, without writing notices',async t=>{
  const e=init(t);
  const insert=e.DB.db.prepare("INSERT INTO schedule_revisions VALUES(?,?,?,'DTEK',?,?)");
  const dayRecord={date_local:date,status:'ScheduleApplies'};
  const record=g=>({...dayRecord,id:g+':'+date+':30:60',start_utc:'2026-01-11T22:30:00.000Z',end_utc:'2026-01-11T23:00:00.000Z'});
  for(const [id,groups] of [['a',['1.1']],['b',['37.1']],['c',['1.1','2.1']],['d',[]],['e',['manual']]]){
    insert.run(id,id,at(0),JSON.stringify([dayRecord]),JSON.stringify(groups.map(record)));
  }
  insert.run('bad','bad',at(0),'["bad"]','[{"id":"1.1:slot"}]');
  for (const badDate of ['2026-02-29','four-xx-yy','2026-99-99']) {
    insert.run(badDate,'bad',at(0),JSON.stringify([{...dayRecord,date_local:badDate}]),JSON.stringify([{...record('1.1'),date_local:badDate}]));
  }
  insert.run('invalid','x',at(0),'not-json','[bad]');
  insert.run('empty','y',at(0),JSON.stringify([dayRecord]),JSON.stringify([{...record('1.1'),end_utc:null}]));
  for(const [id,start_utc,end_utc] of [
    ['impossible','2026-01-32T04:00:00.000Z','2026-01-32T05:00:00.000Z'],
    ['wrong-day','2026-01-13T04:00:00.000Z','2026-01-13T05:00:00.000Z']
  ])insert.run(id,id,at(0),JSON.stringify([dayRecord]),JSON.stringify([{...record('1.1'),start_utc,end_utc}]));
  const migration=readFileSync(new URL('../migrations/0014_scoped_history.sql',import.meta.url),'utf8');
  e.DB.db.exec(migration);e.DB.db.exec(migration);
  assert.deepEqual(e.DB.db.prepare('SELECT id FROM group_revisions ORDER BY id').all().map(x=>x.id),['a','b']);
  assert.equal(count(e,'schedule_revisions'),13);
  assert.equal(e.DB.notices.size,0);
});

test('Archived windows belong to the Kyiv day even across midnight and DST',async t=>{
  const e=init(t);
  const save=e.DB.db.prepare('INSERT OR REPLACE INTO group_revisions(id,group_id,content_hash,fetched_at,source,days_json,slots_json) VALUES(?,?,?,?,?,?,?)');
  for (const local of ['2024-02-29','2025-03-30','2025-10-26']){
    const [start,end]=dayBounds(local),day={date_local:local,status:'ScheduleApplies'};
    const read=async (start_utc,end_utc)=>{
      save.run(local,'1.1','hash',at(-1),'DTEK',JSON.stringify([day]),JSON.stringify([{...day,start_utc,end_utc}]));
      return loadTimeline(e,local,'meter',now);
    };
    const iso=n=>new Date(n).toISOString();
    assert.equal((await read(iso(start),iso(end))).planned_outage_minutes,(end-start)/60000);
    for(const [a,b] of [[iso(start-1),iso(start+3600000)],[iso(end-1000),iso(end+1)],
                         ['2024-02-30T07:00:00.000Z','2024-02-30T08:00:00.000Z']]){
      const bad=await read(a,b);
      assert.equal(bad.plan_basis,'none');
      assert.equal(bad.planned_outage_minutes,null);
      assert.deepEqual(bad.planned,[]);
    }
  }
  e.YASNO_MAPPING_VERIFIED='false';
  e.DB.db.prepare("INSERT INTO schedule_revisions VALUES('bad','bad',?,'DTEK','oops','oops')").run(at(0));
  assert.equal((await loadTimeline(e,date,'meter',now)).plan_basis,'none');
});

test('A late baseline invalidates a pending restoration',async t=>{
  const e=init(t),transition=event(-1,on,'transition');
  await persistEvents([event(-60,off,'startup'),transition],e);
  const p=first(e,'notification_log');
  assert.equal(await deliveryAllowed(e,p,transition),true);
  await persistEvents([event(-30,on,'startup')],e);
  assert.equal(await deliveryAllowed(e,p,transition),false);
});

test('An incomplete remote day is not accepted even with a new HTTP response',async t=>{
  const e=init(t);
  e.YASNO_REGION_ID='25';e.YASNO_DSO_ID='902';
  await manualImport(e,day(slot(1800,3600)));
  t.mock.timers.setTime(now+20*60000);
  t.mock.method(globalThis,'fetch',async()=>Response.json({'1.1':{
    today:{date,status:'ScheduleApplies',slots:[{start:90,end:120,type:'Definite'}]},
    tomorrow:{date:nextDate(date),status:'WaitingForSchedule',slots:[]},updatedOn:at(0)
  }}));
  await handler.scheduled({},e);
  const saved=await (await request(e,'schedule?cached=1')).json();
  assert.equal(saved.state,'STALE');
  assert.equal(saved.slots[0].start_utc,at(1800));
});
test('A cached response is one D1 snapshot even when another import begins at read time',async t=>{
  const e=init(t);
  await manualImport(e,day(slot(600,1200)));
  const batch=e.DB.batch.bind(e.DB);
  e.DB.batch=async statements=>{
    e.DB.batch=batch;
    const snapshot=await batch(statements);
    t.mock.timers.setTime(now+60000);
    await manualImport(e,day(slot(1800,3600)));
    return snapshot;
  };
  const before=await (await request(e,'schedule?cached=1')).json();
  const after=await (await request(e,'schedule?cached=1')).json();
  assert.deepEqual([before.fetched_at,before.slots[0].start_utc],[at(0),at(600)]);
  assert.deepEqual([after.fetched_at,after.slots[0].start_utc],[at(60),at(1800)]);
});

test('After a collector outage cron still monitors a stale station and does not fall back to the old phone',async t=>{
  const e=init(t);
  await persistEvents([event(-1,on,'startup','phone')],e);
  e.ECOFLOW_GRID_PRIMARY='true';
  await persistEvents([{event_id:'ef-usb-fixture',device_id:'ecoflow-usb',state:off,observed_at:at(-200),
    battery_percent:null,plugged:null}],e);
  await assert.rejects(handler.scheduled({},e),/scheduled_failure:cron/);
  assert.deepEqual([...e.DB.notices.values()].map(r=>r.text),['Немає даних EcoFlow']);
  const d=(await (await request(e,'status')).json()).devices;
  assert.equal(d.length,1);
  assert.equal(d[0].effective_state,'UNKNOWN');
});

test('CDC-only updates cannot keep a lost AC signal alive or repeat its warning',async t=>{
  const e=init(t);
  e.ECOFLOW_GRID_PRIMARY='true';
  const append=(s,state)=>persistEvents([{...event(s,state,'heartbeat','ecoflow-usb'),battery_percent:null,plugged:null}],e);
  await append(-180,on);
  await append(-120,'UNKNOWN');
  await append(-60,'UNKNOWN');
  await assert.rejects(handler.scheduled({},e),/scheduled_failure:cron/);
  const notice=[...e.DB.notices.values()][0];
  assert.equal(notice.text,'Немає даних про мережу');
  assert.equal(await deliveryAllowed(e,notice,null),true);
  await append(-10,'UNKNOWN');
  await assert.rejects(handler.scheduled({},e),/scheduled_failure:cron/);
  assert.equal(e.DB.notices.size,1);
  assert.equal(await deliveryAllowed(e,notice,null),true);
  await append(0,on);
  assert.equal(await deliveryAllowed(e,notice,null),false);
  assert.equal(e.DB.notices.size,1);
});
