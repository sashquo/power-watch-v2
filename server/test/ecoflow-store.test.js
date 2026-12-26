import test from 'node:test';
import assert from 'node:assert/strict';
import {TestDB} from './database.js';
import {
  claimEcoFlowJob,deferEcoFlowJob,getEcoFlowLatest,getEcoFlowState,ingestEcoFlow,listEcoFlowDevices,
  listEcoFlowDirtyHours,loadEcoFlowAggregationWindow,pruneEcoFlow,putEcoFlowAggregate,readEcoFlowAggregates,
  readEcoFlowDiagnostics,readEcoFlowEvents,readEcoFlowHistory,recordEcoFlowDiagnostic,recordEcoFlowState
} from '../src/ecoflow-store.js';

const deviceId='delta-3-max';
const hour='2026-11-07T08:00:00.000Z';
const nextHour='2026-11-07T09:00:00.000Z';
const start=Date.parse(hour);
const before=start-60_000;
const observed=start+1_000;
const archive=(db,fields,opts={})=>ingestEcoFlow(db,{deviceId,source:'mqtt',observedAt:observed,
  receivedAt:observed+1_000,payload:{params:fields},fields,online:null,...opts});

test('Oversized field expansion preserves the raw snapshot without making its readings current', async () => {
  const db = new TestDB();
  const raw = {future:{value:'f'.repeat(200_000)}};
  const result = await archive(db, {'/future/value':raw.future.value}, {source:'rest',payload:raw});
  assert.equal(result.inserted,true);
  assert.equal(result.projectionOmitted,true);
  assert.equal(await getEcoFlowLatest(db,deviceId),null);
  const {items} = await readEcoFlowHistory(db,deviceId,{from:hour,to:nextHour});
  assert.deepEqual(items[0].payload,raw);
  assert.deepEqual(items[0].fields,{});
});

test('EcoFlow history is atomic, partial and late data do not rewind latest clocks or fields',async()=>{
  const db=new TestDB();
  const first=await archive(db,{
    'a.b':true,newBattery:null,'escaped"key':[1,2],future:{unknown:'✓'}
  },{online:true});
  assert.equal(first.inserted,true);
  assert.equal((await archive(db,{
    future:{unknown:'✓'},'escaped"key':[1,2],newBattery:null,'a.b':true
  },{online:true,receivedAt:observed+2_000})).inserted,false);
  const late=await archive(db,{'a.b':false,oldButNewField:77},{observedAt:before,
    receivedAt:observed+3_000,online:false,timestampBasis:'vendor'});
  const rest=await archive(db,{'a.b':0},{source:'rest',observedAt:observed+3_000,receivedAt:observed+4_000});
  const retained=await archive(db,{retainedJunk:100},{retained:true,online:false,
    observedAt:observed+4_000,receivedAt:observed+5_000});
  assert.equal(retained.inserted,true);
  assert.equal((await archive(db,{retainedJunk:100},{retained:true,online:false,
    observedAt:observed+6_000,receivedAt:observed+7_000})).inserted,false);

  const latest=await getEcoFlowLatest(db,deviceId);
  assert.equal(latest.revision,3);
  assert.equal(latest.online,true);
  assert.equal(latest.source,'rest');
  assert.equal(latest.observed_at,new Date(observed+3_000).toISOString());
  assert.equal(latest.mqtt_observed_at,new Date(observed).toISOString());
  assert.equal(latest.rest_observed_at,latest.observed_at);
  assert.equal(latest.fields['a.b'].value,0);
  assert.equal(latest.fields.oldButNewField.value,77);
  assert.equal(latest.fields.newBattery.value,null);
  assert.deepEqual(latest.fields['escaped"key'].value,[1,2]);
  assert.deepEqual(latest.fields.future.value,{unknown:'✓'});
  assert.equal(latest.fields.retainedJunk,undefined);

  const availability=await archive(db,{},{
    online:false,source:'rest',observedAt:observed+5_000,receivedAt:observed+6_000
  });
  const updated=await getEcoFlowLatest(db,deviceId);
  assert.equal(updated.online,false);
  assert.equal(updated.source,'rest');
  assert.equal(updated.observed_at,latest.observed_at);
  assert.equal(updated.rest_observed_at,latest.rest_observed_at);
  assert.equal(updated.online_observed_at,new Date(observed+5_000).toISOString());

  const range={from:before,to:nextHour,limit:2};
  const firstPage=await readEcoFlowHistory(db,deviceId,range);
  assert.deepEqual(firstPage.items.map(({id})=>id),[availability.id,retained.id]);
  const secondPage=await readEcoFlowHistory(db,deviceId,{...range,cursor:firstPage.next_cursor});
  assert.deepEqual(secondPage.items.map(({id})=>id),[rest.id,first.id]);
  const thirdPage=await readEcoFlowHistory(db,deviceId,{...range,cursor:secondPage.next_cursor});
  assert.equal(thirdPage.next_cursor,null);
  assert.deepEqual(thirdPage.items.map(({id})=>id),[late.id]);
  assert.deepEqual(firstPage.items[1].payload,{params:{retainedJunk:100}});
  assert.deepEqual(firstPage.items[1].fields,{});
  assert.deepEqual((await listEcoFlowDevices(db)).map(({device_id})=>device_id),[deviceId]);
  await assert.rejects(readEcoFlowHistory(db,'other',{...range,cursor:firstPage.next_cursor}),/invalid_ecoflow_cursor/);
  await assert.rejects(archive(db,{invalid:1},{observedAt:observed+600_000}),/future_ecoflow_observation/);
});

test('successive state projections and aging only record actual transitions at the current revision',async()=>{
  const db=new TestDB();
  await archive(db,{explicit:1},{online:true});
  const state={observed_at:new Date(observed).toISOString(),grid:'GRID_ON',battery:'BATTERY_IDLE',availability:'DEVICE_ONLINE'};
  assert.deepEqual(await recordEcoFlowState(db,deviceId,state,{revision:1,now:observed+2_000}),
    {recorded:true,events:3});
  assert.deepEqual(await recordEcoFlowState(db,deviceId,state,{revision:1,now:observed+3_000}),
    {recorded:true,events:0});
  await archive(db,{power:4},{observedAt:observed+4_000,receivedAt:observed+5_000});
  assert.deepEqual(await recordEcoFlowState(db,deviceId,state,{revision:1,now:observed+6_000}),
    {recorded:false,events:0});
  const stale={...state,grid:'GRID_UNKNOWN',battery:'BATTERY_UNKNOWN',availability:'DEVICE_UNKNOWN'};
  assert.deepEqual(await recordEcoFlowState(db,deviceId,stale,{revision:2,now:observed+7_000}),
    {recorded:true,events:3});
  assert.deepEqual((await getEcoFlowState(db,deviceId)).state,stale);
  const all=await readEcoFlowEvents(db,deviceId,{from:before,to:nextHour,limit:4});
  assert.equal(all.items.length,4);
  assert.ok(all.next_cursor);
  assert.equal(all.items.find(row=>row.kind==='grid').after_state,'GRID_UNKNOWN');
});

test('hourly windows preserve chronological baselines and late writers cannot replace or clear newer dirty revisions',async()=>{
  const db=new TestDB();
  const previous=await archive(db,{input:2},{observedAt:before,receivedAt:observed});
  const late=await archive(db,{input:3});
  await archive(db,{input:999},{retained:true});
  const window=await loadEcoFlowAggregationWindow(db,deviceId,{from:hour,to:nextHour});
  assert.deepEqual(window.items.map(({id})=>id),[previous.id,late.id]);
  assert.equal(window.items[0].payload,undefined);
  assert.equal(window.truncated,false);
  assert.equal((await loadEcoFlowAggregationWindow(db,deviceId,{from:hour,to:nextHour,limit:1})).truncated,true);
  const after=await archive(db,{input:9},{observedAt:Date.parse(nextHour)+2_000,receivedAt:Date.parse(nextHour)+2_500});
  const lookedAhead=await loadEcoFlowAggregationWindow(db,deviceId,{from:hour,to:nextHour,lookaheadMs:5_000});
  assert.deepEqual(lookedAhead.items.map(({id})=>id),[previous.id,late.id,after.id]);
  const buckets=await listEcoFlowDirtyHours(db,deviceId,{before:nextHour});
  assert.equal(buckets.length,2);
  assert.equal(buckets.at(-1).from,hour);
  const [earlier,current]=buckets;
  const statistics={load_wh:12.5};
  assert.equal(await putEcoFlowAggregate(db,deviceId,{from:earlier.from,to:earlier.to,
    statistics,dirtyRevision:earlier.revision}),true);
  await archive(db,{input:5},{observedAt:observed+10_000,receivedAt:observed+12_000});
  assert.equal(await putEcoFlowAggregate(db,deviceId,{from:current.from,to:current.to,
    statistics,dirtyRevision:current.revision}),false);
  const currentDirty=(await listEcoFlowDirtyHours(db,deviceId,{before:nextHour})).at(-1);
  assert.notEqual(currentDirty.revision,current.revision);
  assert.equal(await putEcoFlowAggregate(db,deviceId,{from:current.from,to:current.to,
    statistics,dirtyRevision:currentDirty.revision}),true);
  const rows=await readEcoFlowAggregates(db,deviceId,{from:hour,to:nextHour});
  assert.deepEqual(rows[0].statistics,statistics);
});

test('retention expires raw payload, telemetry, diagnostics and events independently; diagnostics and jobs coalesce',async()=>{
  const db=new TestDB();
  await archive(db,{permanentShape:{x:1}});
  await recordEcoFlowDiagnostic(db,{deviceId,source:'rest',kind:'request',code:'rate_limit',httpStatus:429,at:observed});
  await recordEcoFlowDiagnostic(db,{deviceId,source:'rest',kind:'request',code:'rate_limit',httpStatus:429,at:observed+30_000});
  const diagnostics=await readEcoFlowDiagnostics(db,deviceId);
  assert.equal(diagnostics.length,1);
  assert.equal(diagnostics[0].occurrences,2);

  assert.equal(await claimEcoFlowJob(db,'job',{now:observed,intervalMs:60_000}),true);
  assert.equal(await claimEcoFlowJob(db,'job',{now:observed+59_999,intervalMs:60_000}),false);
  await deferEcoFlowJob(db,'job',{until:observed+80_000});
  assert.equal(await claimEcoFlowJob(db,'job',{now:observed+60_000,intervalMs:60_000}),false);
  assert.equal(await claimEcoFlowJob(db,'job',{now:observed+80_000,intervalMs:60_000}),true);

  const prune=await pruneEcoFlow(db,{now:observed+8*86_400_000});
  assert.equal(prune.ecoflow_raw_payloads,1);
  assert.equal(prune.ecoflow_telemetry,0);
  const [persisted]=(await readEcoFlowHistory(db,deviceId,{from:hour,to:nextHour})).items;
  assert.equal(persisted.payload,null);
  assert.deepEqual(persisted.fields,{permanentShape:{x:1}});
  const again=await pruneEcoFlow(db,{now:observed+91*86_400_000});
  assert.equal(again.ecoflow_telemetry,1);
  assert.equal(again.ecoflow_diagnostics,1);
  assert.deepEqual((await getEcoFlowLatest(db,deviceId)).fields.permanentShape.value,{x:1});
});

test('equal observation times prefer the most recently received patch, then a deterministic ID',async()=>{
  const db=new TestDB();
  const newest=await archive(db,{x:2},{receivedAt:observed+2_000});
  const oldest=await archive(db,{x:1},{receivedAt:observed+1_000});
  const tied=await archive(db,{x:3},{receivedAt:observed+2_000});
  const winner=newest.id>tied.id?newest:tied;
  assert.equal((await getEcoFlowLatest(db,deviceId)).fields.x.observation_id,winner.id);
  const page={from:hour,to:nextHour,limit:1};
  const newestPage=await readEcoFlowHistory(db,deviceId,page);
  const middlePage=await readEcoFlowHistory(db,deviceId,{...page,cursor:newestPage.next_cursor});
  const oldestPage=await readEcoFlowHistory(db,deviceId,{...page,cursor:middlePage.next_cursor});
  assert.equal(newestPage.items[0].id,winner.id);
  assert.equal(oldestPage.items[0].id,oldest.id);
  const window=await loadEcoFlowAggregationWindow(db,deviceId,{from:hour,to:nextHour});
  assert.equal(window.items.at(-1).id,winner.id);
});

test('unbounded future keys remain in history while latest JSON keeps the freshest evidence within quota',async()=>{
  const db=new TestDB();
  const left=Object.fromEntries(Array.from({length:150},(_,i)=>['old'+i,'💡'.repeat(190)]));
  const right=Object.fromEntries(Array.from({length:150},(_,i)=>['new'+i,'💡'.repeat(190)]));
  await archive(db,left);
  await archive(db,right,{observedAt:observed+1_000,receivedAt:observed+2_000});
  const latest=await getEcoFlowLatest(db,deviceId);
  assert.equal(latest.fields_truncated,true);
  assert.ok(latest.fields_dropped_count>0);
  assert.ok(Buffer.byteLength(JSON.stringify(latest.fields))<=262_144);
  assert.ok(Object.keys(right).every(key=>latest.fields[key]?.value===right[key]));
  const {items}=await readEcoFlowHistory(db,deviceId,{from:hour,to:nextHour});
  assert.deepEqual(items[0].fields,right);
  assert.deepEqual(items[1].payload,{params:left});
});
