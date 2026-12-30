import test from 'node:test';import assert from 'node:assert/strict';
import {canonicalPlan,compareVersions,relevantChanges,changeText} from '../src/change-math.js';
import {recordVersion,readChanges,indexLegacyChanges,stability} from '../src/changes.js';
import {TestDB} from './database.js';
import handler from '../src/index.js';
import {hash} from '../src/security.js';
import {manualImport} from '../src/import.js';
import {powerText,POWER_OFF_TEXTS} from '../src/power-texts.js';
import {randomUUID} from 'node:crypto';
const date='2026-10-18',at=m=>new Date(Date.parse(date+'T00:00:00Z')+m*60000).toISOString();
const plan=(windows,status='ScheduleApplies',day=date)=>({days:[{date_local:day,status,source:'TEST'}],slots:windows.map(([a,b])=>({date_local:day,status,start_utc:at(a),end_utc:at(b)}))});
test('Canonical identity ignores order, IDs, source timestamps and adjacent fragmentation',()=>{
  const a=plan([[60,180]]),b=plan([[120,180],[60,120]]);b.sourceUpdatedAt='later';b.slots[0].id='arbitrary';
  assert.deepEqual(canonicalPlan(a),canonicalPlan(b));assert.deepEqual(compareVersions(a,b),[]);
});
test('Overlapping shift preserves exact UTC deltas and symmetric changed ranges',()=>{
  const d=compareVersions(plan([[60,180]]),plan([[90,210]]))[0];
  assert.equal(d.delta_minutes,0);assert.equal(d.changes[0].start_delta_minutes,30);assert.equal(d.changes[0].end_delta_minutes,30);
  assert.deepEqual(d.added_off,[{start_utc:at(180),end_utc:at(210)}]);assert.deepEqual(d.removed_off,[{start_utc:at(60),end_utc:at(90)}]);
});
test('Unrelated order shifts are not paired, and split/merge are explicit',()=>{
  assert.deepEqual(compareVersions(plan([[60,120]]),plan([[180,240]]))[0].changes.map(c=>c.type),['removed','added']);
  assert.equal(compareVersions(plan([[60,240]]),plan([[60,120],[180,240]]))[0].changes[0].type,'split');
  assert.equal(compareVersions(plan([[60,120],[180,240]]),plan([[60,240]]))[0].changes[0].type,'merged');
});
test('Unknown/emergency is not zero or cancellation; publication is not a known increase',()=>{
  const e=compareVersions(plan([[60,120]]),plan([],'EmergencyShutdowns'))[0];assert.equal(e.delta_minutes,null);assert.equal(e.new_minutes,null);assert.equal(e.changes[0].type,'status');
  const p=compareVersions(plan([],'WaitingForSchedule'),plan([[60,120]]))[0];assert.equal(p.delta_minutes,null);assert.equal(p.changes[0].type,'published');
  assert.equal(compareVersions(plan([[60,120]]),plan([],'NoOutages'))[0].changes[0].type,'removed');
});
test('Calendar rollover is not a cancellation; unknown next-day horizon is quiet',()=>{
  const old=plan([[60,120]]),next=plan([],'WaitingForSchedule','2026-10-19');assert.deepEqual(compareVersions(old,next),[]);
});
test('Threshold ignores tiny shifts but addition/removal bypasses it; historical alerts suppressed',()=>{
  const tiny=compareVersions(plan([[60,120]]),plan([[65,120]]));assert.equal(relevantChanges(tiny,10,Date.parse(at(0))).length,0);
  const added=compareVersions(plan([],'NoOutages'),plan([[60,120]]));assert.equal(relevantChanges(added,180,Date.parse(at(0))).length,1);assert.equal(changeText(added,180,Date.parse(at(130))),null);
  assert.match(changeText(added,180,Date.parse(at(0))),/Відключення/);
});
test('Duration uses UTC across the repeated Kyiv DST hour, not wall clock subtraction',()=>{
  const a=plan([],'NoOutages','2026-10-25'),b=plan([],'ScheduleApplies','2026-10-25');b.slots=[{date_local:'2026-10-25',status:'ScheduleApplies',start_utc:'2026-10-25T00:30:00Z',end_utc:'2026-10-25T02:30:00Z'}];
  assert.equal(compareVersions(a,b)[0].new_minutes,120);
});
const env=()=>({DB:new TestDB(),YASNO_GROUP:'1.1',YASNO_MAPPING_VERIFIED:'true'});
const url=path=>new URL('https://test.example'+path);
test('Persisted A→B→A retains every occurrence, but semantic duplicate does not append',async()=>{
  const e=env(),a=plan([[60,120]]),b=plan([[70,130]]);
  await recordVersion(e,'1.1',a,at(0));await recordVersion(e,'1.1',b,at(1));await recordVersion(e,'1.1',b,at(2));await recordVersion(e,'1.1',a,at(3));
  assert.equal((await e.DB.prepare('SELECT count(*) n FROM group_revisions').first()).n,3);
  const r=await readChanges(e,url('/v1/changes?from=2026-10-18&to=2026-10-18'));assert.equal(r.changes.length,2);assert.notEqual(r.changes[0].id,r.changes[1].id);assert.equal(r.changes[0].published_at,null);
});
test('Legacy snapshots index without retroactive alerts or invented publication time',async()=>{
  const e=env();for(const [i,p] of [plan([[60,120]]),plan([[90,150]])].entries())await e.DB.prepare('INSERT INTO group_revisions(id,group_id,content_hash,fetched_at,source,days_json,slots_json) VALUES(?,?,?,?,?,?,?)').bind('legacy-'+i,'1.1','old-'+i,at(i),'TEST',JSON.stringify(p.days),JSON.stringify(p.slots)).run();
  assert.equal(await indexLegacyChanges(e,'1.1'),false);await indexLegacyChanges(e,'1.1');
  const row=await e.DB.prepare('SELECT * FROM schedule_changes').first();assert.equal(row.legacy,1);assert.equal(row.published_at,null);assert.equal((await e.DB.prepare('SELECT count(*) n FROM notification_log').first()).n,0);assert.equal((await e.DB.prepare('SELECT count(*) n FROM schedule_changes').first()).n,1);
});
test('Changes pagination is stable across identical detection timestamps and respects selected group',async()=>{
  const e=env();for(const windows of [[[60,120]],[[65,125]],[[70,130]],[[75,135]]])await recordVersion(e,'1.1',plan(windows),at(0));
  await recordVersion(e,'2.1',plan([[60,120]]),at(0));await recordVersion(e,'2.1',plan([[90,150]]),at(0));
  const a=await readChanges(e,url('/v1/changes?from=2026-10-18&to=2026-10-18&limit=2'));assert.equal(a.changes.length,2);assert.ok(a.next_cursor);
  const b=await readChanges(e,url('/v1/changes?from=2026-10-18&to=2026-10-18&limit=2&cursor='+encodeURIComponent(a.next_cursor)));assert.equal(b.changes.length,1);assert.ok(!a.changes.some(x=>x.id===b.changes[0].id));
  assert.equal(await readChanges({...e,SCHEDULE_CONTEXT:{group:'2.1'}},url('/'),a.changes[0].id),null);
  await assert.rejects(readChanges(e,url('/v1/changes?from=2026-02-30')),/invalid_range/);await assert.rejects(readChanges(e,url('/v1/changes?cursor=not-base64')),/invalid_cursor/);
});
test('New change APIs require authorization and cross-group details cannot be read',async()=>{
  const e=env(),token='b'.repeat(64),now=new Date().toISOString();
  await recordVersion(e,'1.1',plan([[60,120]]),at(0));const id=await recordVersion(e,'1.1',plan([[90,150]]),at(1));
  await e.DB.prepare('INSERT INTO viewer_sessions(session_hash,installation_id,created_at,expires_at,schedule_group) VALUES(?,?,?,?,?)').bind(await hash(token),'test-install',now,'2099-01-01T00:00:00Z','2.1').run();
  const req=(path,auth='')=>handler.fetch(new Request('https://test.example'+path,{headers:{Authorization:'Bearer '+auth}}),e);
  assert.equal((await req('/v1/changes')).status,401);assert.equal((await req('/v1/changes/'+id,token)).status,404);assert.equal((await req('/v1/changes?from=invalid',token)).status,422);
  assert.equal((await req('/v1/viewer/preferences',token)).status,200);
  for(const v of [-1,181,1.5,'10']){const response=await handler.fetch(new Request('https://test.example/v1/viewer/preferences',{method:'PATCH',headers:{Authorization:'Bearer '+token,'Content-Type':'application/json'},body:JSON.stringify({schedule_threshold_minutes:v})}),e);assert.equal(response.status,422);}
});
test('Stability distinguishes successful checks, versions and meaningful local changes',async t=>{
  t.mock.timers.enable({apis:['Date'],now:Date.parse(at(30))});const e=env();
  await recordVersion(e,'1.1',plan([[60,120]]),at(0));await recordVersion(e,'1.1',plan([[65,120]]),at(1));await recordVersion(e,'1.1',plan([[90,120]]),at(2));
  await e.DB.prepare('INSERT INTO provider_group_checks(checked_at,group_id) VALUES(?,?)').bind(at(3),e.YASNO_GROUP).run();
  const r=await stability(e,url('/v1/schedule/stability?from=2026-10-18&to=2026-10-18'),10);
  assert.equal(r.checks.last_24h,1);assert.equal(r.revisions.last_24h,3);assert.equal(r.meaningful.last_24h,1);assert.equal(r.trend[0].updates,2);assert.equal(r.trend[0].delta_minutes,-30);assert.equal(r.scope,'local_schedule_only');assert.equal(r.comparison,null);
});
test('Only one grouped change push is queued, and superseding revision cancels its pending predecessor',async t=>{
  t.mock.timers.enable({apis:['Date'],now:Date.parse(at(0))});const e=env();await e.DB.prepare('INSERT INTO viewer_sessions(session_hash,installation_id,created_at,expires_at,push_token) VALUES(?,?,?,?,?)').bind('TEST','TEST',at(0),'2099-01-01T00:00:00Z','TEST-token').run();
  await recordVersion(e,'1.1',plan([[60,120]]),at(0));await recordVersion(e,'1.1',plan([[90,150]]),at(1));await recordVersion(e,'1.1',plan([[100,160]]),at(2));
  const rows=(await e.DB.prepare('SELECT * FROM notification_log ORDER BY rowid').all()).results;assert.equal(rows.length,2);assert.ok(rows[0].canceled_at);assert.equal(rows[1].canceled_at,null);assert.ok(JSON.parse(rows[1].context_json).change_id);
});
test('A late publication containing only past windows does not create an obsolete push',()=>{
  const diff=compareVersions(plan([],'WaitingForSchedule'),plan([[60,120]]));assert.equal(changeText(diff,0,Date.parse(at(130))),null);
});
test('Actual copy remains concise and deterministic',()=>{
  const avoid=POWER_OFF_TEXTS.slice(0,-1);const result=powerText('POWER_OFF','2026-10-18T12:00:00Z',avoid);assert.ok(result.startsWith(POWER_OFF_TEXTS.at(-1)));assert.equal(result,'Світла немає');
});
test('An actually confirmed outage across Kyiv midnight is counted once rather than two partial days',async t=>{
  t.mock.timers.enable({apis:['Date'],now:Date.parse('2026-10-19T02:00:00Z')});const e=env();
  await manualImport(e,{verified:true,days:[{date_local:'2026-10-18',status:'ScheduleApplies',slots:[{start_utc:'2026-10-18T20:50:00Z',end_utc:'2026-10-18T21:00:00Z'}]},{date_local:'2026-10-19',status:'ScheduleApplies',slots:[{start_utc:'2026-10-18T21:00:00Z',end_utc:'2026-10-18T21:10:00Z'}]}]});
  for(const [time,state,kind] of [['20:55','POWER_ON','heartbeat'],['20:58','POWER_OFF','transition'],['21:03','POWER_OFF','heartbeat'],['21:08','POWER_ON','transition']]){const when='2026-10-18T'+time+':00.000Z';await e.DB.prepare('INSERT INTO events(event_id,device_id,kind,state,observed_at,received_at,battery_percent,plugged) VALUES(?,?,?,?,?,?,?,?)').bind(randomUUID(),'TEST',kind,state,when,when,80,state==='POWER_ON'?1:0).run();}
  await e.DB.prepare("INSERT INTO device_state(device_id,last_known_state,last_observed_at,last_received_at) VALUES('TEST','POWER_ON',?,?)").bind('2026-10-18T21:08:00Z','2026-10-18T21:08:00Z').run();
  const r=await stability(e,url('/v1/schedule/stability?from=2026-10-18&to=2026-10-19&device_id=TEST'));assert.equal(r.comparison.comparable_outages,1);assert.equal(r.comparison.deviating_outages,1);assert.equal(r.comparison.observed_off_minutes,10);
  const other=await stability({...e,SCHEDULE_CONTEXT:{group:'2.1'}},url('/v1/schedule/stability?from=2026-10-18&to=2026-10-19&device_id=TEST'));assert.equal(other.comparison,null);assert.equal(other.comparison_unavailable_reason,'unverified_sensor_schedule_mapping');
});
