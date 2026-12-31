import test from 'node:test';
import assert from 'node:assert/strict';
import {randomUUID} from 'node:crypto';
import main from '../src/index.js';
import relay from '../src/ecoflow-worker.js';
import {studioWindow} from '../src/ecoflow-studio.js';
import {hash} from '../src/security.js';
import {TestDB} from './database.js';

const iso = ms => new Date(ms).toISOString();
const PATH = '/v1/ecoflow/studio';
const DEVICE = 'delta-3-max-plus';
const station = () => ({
  DB:new TestDB(), ECOFLOW_ENABLED:'true', ECOFLOW_PROVIDER:'relay',
  ECOFLOW_RELAY_SOURCE_ID:'usb-test', ECOFLOW_RELAY_TOKEN:'r'.repeat(48)
});
const invoke = (worker, env, token, path = PATH, method = 'GET', json) =>
  worker.fetch(new Request('https://local.example' + path, {method,
    headers:{Authorization:'Bearer ' + token, 'Content-Type':'application/json'},
    body:json === undefined ? undefined : JSON.stringify(json)}), env);

async function setup() {
  const feed = station();
  const env = {DB:new TestDB(), ADMIN_TOKEN:'a'.repeat(64), DEVICE_TOKEN:'s'.repeat(64),
    VIEWER_TOKEN:'v'.repeat(64), ENABLE_LEGACY_VIEWER:'true',
    ECOFLOW_ENABLED:'false', ECOFLOW_STUDIO_ENABLED:'true', ECOFLOW_STUDIO_DB:feed.DB};
  const pair = async () => {
    const {code} = await (await invoke(main, env, env.ADMIN_TOKEN, '/v1/admin/pairing-code', 'POST')).json();
    const paired = await invoke(main, env, '', '/v1/viewer/pair', 'POST', {code, installation_id:randomUUID()});
    assert.equal(paired.status, 201);
    return (await paired.json()).token;
  };
  const token = await pair();
  env.ECOFLOW_STUDIO_VIEWER_HASHES = await hash(token);
  const send = async samples => {
    const result = await invoke(relay, feed, feed.ECOFLOW_RELAY_TOKEN, '/internal/ecoflow/relay', 'POST',
      {source_id:feed.ECOFLOW_RELAY_SOURCE_ID, samples});
    assert.equal(result.status, 200);
  };
  return {feed, env, pair, token, send};
}

const report = (time, metrics, usb = {}) => ({
  observed_at:iso(time), online:true, metrics,
  extra:{usb:{version:1, hid_ok:true, cdc_ok:true, battery_present:true, ...usb}}
});

test('Studio only grants named active main sessions a fixed read, isolated from relay and legacy scopes', async () => {
  const {env, feed, token, pair} = await setup();
  const other = await pair();
  const grants = env.ECOFLOW_STUDIO_VIEWER_HASHES;
  const denied = async (status, auth = token, changes = {}, path = PATH, method = 'GET') =>
    assert.equal((await invoke(main, {...env,...changes}, auth, path, method)).status, status);
  for (const auth of ['', env.DEVICE_TOKEN, env.VIEWER_TOKEN, env.ADMIN_TOKEN, feed.ECOFLOW_RELAY_TOKEN]) {
    await denied(401, auth);
  }
  await denied(404, token, {ECOFLOW_STUDIO_ENABLED:undefined});
  await denied(403, other);
  for (const value of [undefined, '*', grants.slice(1), grants + ',*', token]) {
    await denied(403, token, {ECOFLOW_STUDIO_VIEWER_HASHES:value});
  }
  await denied(405, token, {}, PATH, 'POST');
  await denied(400, token, {}, PATH + '?device_id=other');
  await denied(400, token, {}, PATH + '?from=1998-01-01');
  await denied(404, token, {}, '/v1/ecoflow/telemetry');
  assert.equal((await invoke(relay, feed, token)).status, 404);
  assert.equal(feed.DB.queries, 0);
  env.ECOFLOW_STUDIO_VIEWER_HASHES += ',' + await hash(other);
  const result = await invoke(main, env, other);
  assert.equal(result.status, 200);
  assert.equal(result.headers.get('cache-control'), 'no-store');
  assert.deepEqual((await result.json()).items, []);
  assert.equal(feed.DB.queries, 1);
  await invoke(main, env, token, '/v1/viewer/session', 'DELETE');
  await denied(401);
  env.DB.db.prepare('UPDATE viewer_sessions SET expires_at=?').run(iso(0));
  await denied(401, other);
  assert.equal(feed.DB.queries, 1);
});

test('Studio reports unavailable without reading the main telemetry table or exposing server errors', async () => {
  const {env, token} = await setup();
  for (const db of [undefined, env.DB, {prepare(){throw new Error('private binding details');}}]) {
    const response = await invoke(main, {...env, ECOFLOW_STUDIO_DB:db}, token);
    assert.equal(response.status, 503);
    assert.deepEqual(await response.json(), {error:'studio_unavailable'});
  }
});

test('ASUS relay → separate D1 → main Viewer exposes only USB v1 measurements, with no grid inference', async () => {
  const {env, feed, send, token} = await setup();
  const time = Date.now() - 5000;
  const sample = report(time, {
    battery_soc_pct:100, battery_direction:1, discharge_remaining_min:215, charge_remaining_min:55,
    input_total_w:0, output_total_w:216.5, battery_temperature_c:28, ac_output_frequency_hz:50,
    grid_present:true, new_field:'fixture-private'
  }, {ac_present:false, status_hex:'fixture-private', ac_input_v_raw:230, ac_input_hz_raw:50,
      charge_time_word_raw:23});
  await send([sample, sample]);
  const writes = db => db.db.prepare('SELECT total_changes() AS n').get().n;
  const before = [writes(env.DB), writes(feed.DB)];
  const response = await invoke(main, env, token);
  assert.equal(response.status, 200);
  assert.deepEqual([writes(env.DB), writes(feed.DB)], before);
  const data = await response.json();
  assert.equal(Date.parse(data.as_of) - Date.parse(data.from), 3_600_000);
  assert.deepEqual(data, {
    api_version:1, mode:'shadow', provider:'relay', device_id:DEVICE, as_of:data.as_of, from:data.from,
    fresh_for_s:150, fresh:true, items:[{
      observed_at:sample.observed_at, online:true, hid_ok:true, cdc_ok:true, ac_present:false,
      battery_soc_pct:100, battery_direction:1, discharge_remaining_min:215, charge_remaining_min:null,
      input_total_w:0, output_total_w:216.5, battery_temperature_c:28,
      ac_input_voltage_v:null, ac_input_frequency_hz:null
    }]
  });
});

test('Studio isolates partial channels, preserves holes and masks unknown USB versions and offline samples', async () => {
  const {send, feed} = await setup();
  const at = Date.now() - 7 * 60_000;
  const metrics = {battery_soc_pct:81, battery_direction:2, discharge_remaining_min:57,
    charge_remaining_min:32, input_total_w:456, output_total_w:52, battery_temperature_c:26,
    ac_input_voltage_v:228.5, ac_input_frequency_hz:49.8};
  await send([
    report(at, metrics, {cdc_ok:false, ac_present:true}),
    report(at + 60_000, metrics, {hid_ok:false, ac_present:false}),
    report(at + 120_000, metrics, {battery_present:false}),
    report(at + 180_000, metrics, {version:2}),
    {observed_at:iso(at+300_000), online:false, metrics:{}}
  ]);
  const result = await studioWindow(feed.DB, Date.now());
  assert.equal(result.fresh, false);
  assert.equal(result.items.length, 5);
  const [hid, cdc, absent, unknown, offline] = result.items;
  assert.equal(hid.battery_soc_pct, 81);
  assert.equal(hid.charge_remaining_min, 32);
  assert.equal(hid.discharge_remaining_min, null);
  assert.equal(hid.ac_present, true);
  assert.equal(hid.battery_temperature_c, null);
  assert.equal(hid.input_total_w, null);
  assert.equal(hid.output_total_w, null);
  assert.equal(hid.ac_input_voltage_v, null);
  assert.equal(cdc.ac_input_voltage_v, 228.5);
  assert.equal(cdc.ac_input_frequency_hz, 49.8);
  assert.equal(cdc.output_total_w, 52);
  assert.equal(cdc.battery_soc_pct, null);
  assert.equal(cdc.charge_remaining_min, null);
  assert.equal(cdc.ac_present, null);
  assert.equal(absent.battery_soc_pct, null);
  assert.equal(absent.battery_direction, null);
  assert.equal(absent.output_total_w, 52);
  for (const item of [unknown, offline]) {
    assert.equal(item.online, false);
    assert.equal(item.hid_ok || item.cdc_ok, false);
    for (const [key, value] of Object.entries(item)) {
      if (!['observed_at','online','hid_ok','cdc_ok'].includes(key)) assert.equal(value, null);
    }
  }
});

function insert(db) {
  db.db.prepare('INSERT INTO ecoflow_devices VALUES (?,?,?)').run(DEVICE,'USB',iso(0));
  const save = db.db.prepare('INSERT INTO ecoflow_telemetry VALUES(?,?,?,?,?,?,?,?,?)');
  return (observed, soc, {received = observed, source = 'relay', retained = 0, patch = {}} = {}) =>
    save.run(randomUUID(), DEVICE, source, iso(observed), iso(received), source === 'relay' ? source : 'received',
      1, retained, JSON.stringify({'/extra/usb/version':1, '/extra/usb/hid_ok':true,
        '/extra/usb/cdc_ok':true,'/metrics/battery_soc_pct':soc,...patch}));
}

test('Studio uses observation time, not delayed delivery, for the 150 s limit, including recovery', async () => {
  const db = new TestDB();
  const put = insert(db);
  const now = Date.parse('2026-03-29T01:00:00.000Z');
  assert.equal((await studioWindow(db, now)).fresh, false);
  put(now - 150_000, 55, {received:now});
  put(now - 500_000, 57, {received:now + 1});
  put(now + 60_000, 52);
  assert.equal((await studioWindow(db, now)).fresh, true);
  const stale = await studioWindow(db, now + 1);
  assert.equal(stale.fresh, false);
  assert.deepEqual(stale.items.map(row=>row.battery_soc_pct), [57,55]);
  assert.equal((await studioWindow(db, now + 60_000)).fresh, true);
});

test('Studio bounds each UTC hour to 61 observations, stable on clock changes, backfills and retries', async () => {
  const db = new TestDB();
  const put = insert(db);
  const now = Date.parse('2026-10-25T01:00:30.000Z');
  put(now - 3_600_001, 99);
  put(now + 1, 98, {received:now});
  for (let i=0; i<=60; i++) put(now - i*60_000, i);
  put(now - 10_000, 60, {received:now});
  put(now - 60_000, 90, {received:now - 1});
  put(now, 91, {retained:1});
  put(now, 92, {source:'mqtt'});
  const window = await studioWindow(db, now);
  assert.equal(window.items.length, 61);
  assert.equal(window.items[0].observed_at, window.from);
  assert.equal(window.items.at(-2).battery_soc_pct, 90);
  assert.equal(window.items.at(-1).battery_soc_pct, 0);
});

test('Studio returns null rather than guessing invalid or physically implausible values', async () => {
  const db = new TestDB();
  const put = insert(db);
  const time = Date.now();
  put(time, 101, {patch:{
    '/metrics/battery_direction':9, '/metrics/discharge_remaining_min':120,
    '/extra/usb/ac_present':'false', '/metrics/output_total_w':-1, '/metrics/input_total_w':'200',
    '/metrics/battery_temperature_c':255, '/metrics/ac_input_voltage_v':999, '/metrics/ac_input_frequency_hz':999
  }});
  const [item] = (await studioWindow(db, time)).items;
  for (const [key, value] of Object.entries(item)) {
    if (!['observed_at','online','hid_ok','cdc_ok'].includes(key)) assert.equal(value, null);
  }
});

test('Foreground live lease is scoped and expires, keeps one narrow sample outside minute history', async () => {
  const {env,feed,pair,token} = await setup();
  const path = PATH + '/live';
  const poll = (auth=token) => invoke(main,env,auth,path);
  const push = (sample, auth=feed.ECOFLOW_RELAY_TOKEN, source_id=feed.ECOFLOW_RELAY_SOURCE_ID) =>
    invoke(relay,feed,auth,'/internal/ecoflow/live','POST',{source_id,sample});
  assert.equal((await poll()).status,404);
  env.ECOFLOW_LIVE_ENABLED=feed.ECOFLOW_LIVE_ENABLED='true';
  assert.equal((await poll(await pair())).status,403);
  assert.equal((await poll(feed.ECOFLOW_RELAY_TOKEN)).status,401);
  assert.equal((await push(undefined,token)).status,401);
  assert.equal((await push(undefined,undefined,'other')).status,400);
  const now=Date.now();
  const sample=report(now-800,{battery_soc_pct:99,output_total_w:0,input_total_w:0},{ac_present:true,status_hex:'secret'});
  assert.deepEqual(await (await push(sample)).json(),{live_for_s:0});
  assert.deepEqual((await (await poll()).json()).items,[]);
  const grant=await (await push()).json();
  assert.ok(grant.live_for_s>0 && grant.live_for_s<=20);
  assert.equal((await push(report(now-6000,{}))).status,400);
  assert.equal((await push(report(now+60000,{}))).status,400);
  assert.equal((await push(sample)).status,200);
  assert.equal((await push(report(now-1600,{battery_soc_pct:49}))).status,200);
  const result=await (await poll()).json();
  assert.equal(result.fresh,true);
  assert.equal(result.items[0].ac_present,true);
  assert.equal(result.items[0].output_total_w,0);
  assert.equal(result.items[0].battery_soc_pct,99);
  assert.equal(JSON.stringify(result).includes('secret'),false);
  assert.deepEqual((await (await invoke(main,env,token)).json()).items,[]);
  feed.DB.db.exec('UPDATE ecoflow_live SET requested_until=0,observed_at=NULL');
  assert.equal((await (await push()).json()).live_for_s,0);
  assert.equal((await (await poll()).json()).fresh,false);
});

test('Live retries, corrections and conflicts cannot revive disputed AC or a discharge ETA', async t => {
  t.mock.timers.enable({apis:['Date'], now:Date.parse('2026-12-31T05:30:04Z')});
  const {env,feed,token} = await setup();
  env.ECOFLOW_LIVE_ENABLED = feed.ECOFLOW_LIVE_ENABLED = 'true';
  const poll = async () => (await (await invoke(main,env,token,PATH+'/live')).json()).items[0];
  const push = async sample => assert.equal((await invoke(relay,feed,feed.ECOFLOW_RELAY_TOKEN,
    '/internal/ecoflow/live','POST',{source_id:feed.ECOFLOW_RELAY_SOURCE_ID,sample})).status,200);
  const at = Date.now()-2000;
  const reading = (time,ac,soc=98) => report(time, {battery_soc_pct:soc,battery_direction:1,
    input_total_w:0,output_total_w:200,discharge_remaining_min:480}, {ac_present:ac});
  await poll();
  await push(reading(at,false));
  await push(reading(at,false));
  assert.equal((await poll()).discharge_remaining_min,480);
  await push(reading(at,false,97));
  const corrected = await poll();
  assert.equal(corrected.ac_present,false);
  assert.equal(corrected.battery_direction,null);
  assert.equal(corrected.discharge_remaining_min,null);
  await push(reading(at,true));
  await push(reading(at,false));
  const disputed = await poll();
  assert.equal(disputed.ac_present,null);
  assert.equal(disputed.battery_direction,null);
  assert.equal(disputed.output_total_w,200);
  assert.equal(disputed.observed_at,iso(at));
  await push(reading(at+1000,true));
  await push(reading(at,false));
  assert.equal((await poll()).ac_present,true);
  assert.equal((await poll()).observed_at,iso(at+1000));
});

test('AC timeline preserves unknown minutes, Kyiv midnight, loss of HID, and 0 watts', async () => {
  const {acDay} = await import('../src/ecoflow-studio.js');
  const db = new TestDB(), put=insert(db);
  const midnight=Date.parse('2026-12-29T22:00:00Z');
  for (const i of [-1,0,1,3,4,5,6]) put(midnight+i*60000,100,{patch:{
    '/extra/usb/ac_present':i>=3, '/extra/usb/hid_ok':i!==4, '/metrics/input_total_w':0
  }});
  const day=await acDay(db,midnight+5*60000);
  assert.equal(day.date_local,'2026-12-30');
  assert.deepEqual(day.periods,[[0,2,false],[3,4,true],[5,6,true]]);
  const {env,token,pair}=await setup();
  assert.equal((await invoke(main,env,token,PATH+'/ac')).status,200);
  assert.equal((await invoke(main,env,await pair(),PATH+'/ac')).status,403);
});

import {syncGrid} from '../src/grid-sync.js';
import {gridReading,GRID_ID} from '../src/grid.js';

test('Only explicit HID AC is evidence of mains, even with a power bank connected',()=>{
  const base={online:true,hid_ok:true,input_total_w:0,battery_soc_pct:100};
  for(const [ac_present,battery_direction,expected] of [
    [true,0,true],[false,0,false],[true,1,true],[false,2,false],
    [null,0,null],[null,1,null],[null,2,null],[null,null,null],['false',1,null], [0,2,null]
  ])assert.equal(gridReading({...base,ac_present,battery_direction}),expected);
  assert.equal(gridReading({...base,ac_present:true,battery_direction:1,discharge_remaining_min:1,output_total_w:35}),true);
  assert.equal(gridReading({...base,hid_ok:1,ac_present:true}),null);
  assert.equal(gridReading({...base,hid_ok:false,battery_direction:1}),null);
  assert.equal(gridReading({...base,online:false,ac_present:true}),null);
});

test('Automatic grid source keeps Pixel history, stores real transitions once, disarms on HID loss and gap',async()=>{
  const {env,token,send}=await setup();
  env.DB.db.exec("INSERT INTO device_state VALUES ('old-phone','POWER_ON','2026-01-01','2026-01-01',1)");
  const now=Date.now(), t=now-139000;
  await send([report(t,{battery_soc_pct:100,input_total_w:0},{ac_present:true})]);
  await syncGrid(env);
  assert.equal(env.DB.events.size,0);
  env.ECOFLOW_GRID_PRIMARY='true';
  const status=async()=> (await invoke(main,env,token,'/v1/status')).json();
  assert.equal((await invoke(main,env,env.DEVICE_TOKEN,'/v1/events','POST',{events:[]})).status,410);
  await syncGrid(env);
  assert.equal((await status()).primary_device_id,GRID_ID);
  assert.equal((await status()).devices.length,1);
  assert.equal((await status()).devices[0].effective_state,'POWER_ON');
  assert.equal(env.DB.notices.size,0);
  await send([report(t+60000,{battery_direction:1},{ac_present:false})]);
  // D1 batches serialize. The in-memory SQLite adapter otherwise opens
  // simultaneous BEGINs on the very same synchronous database handle.
  const write=env.DB.batch.bind(env.DB);
  let transaction=Promise.resolve();
  env.DB.batch=statements=>transaction=transaction.catch(()=>{}).then(()=>write(statements));
  await Promise.all([syncGrid(env),syncGrid(env)]);
  assert.equal(env.DB.events.size,2);
  assert.equal(env.DB.notices.size,1);
  assert.equal((await status()).devices[0].effective_state,'POWER_OFF');
  assert.equal((await status()).devices[0].battery_percent,null);
  await send([report(t+61000,{output_total_w:120},{hid_ok:false})]);
  await syncGrid(env);
  assert.equal((await status()).devices[0].effective_state,'UNKNOWN');
  await send([report(t+69000,{battery_direction:2},{ac_present:true})]);
  await syncGrid(env);
  assert.equal((await status()).devices[0].last_confirmed_restoration_at,null);
  assert.equal((await status()).devices[0].last_transition_at,null);
  assert.equal(env.DB.notices.size,1);
  await send([report(t+1000,{},{ac_present:false})]);
  await syncGrid(env);
  assert.equal(env.DB.events.size,3);
  assert.equal(env.DB.db.prepare('SELECT count(*) n FROM device_state').get().n,2);
  assert.deepEqual([...env.DB.events.values()].map(e=>e.kind),['startup','transition','startup']);
});

test('Conflicting relay samples invalidate an already queued restoration without rewriting the raw event',async()=>{
  const {deliveryAllowed}=await import('../src/notification-policy.js');
  const {env,token,send}=await setup();
  env.ECOFLOW_GRID_PRIMARY='true';
  const t=Date.now()-65000;
  const status=async()=>(await (await invoke(main,env,token,'/v1/status')).json()).devices[0];
  async function observe(time,ac_present){
    await send([report(time,{battery_soc_pct:91},{ac_present})]);
    await syncGrid(env);
  }
  await observe(t-60000,false);
  await observe(t,true);
  const p=[...env.DB.notices.values()][0],event=[...env.DB.events.values()].at(-1);
  assert.equal((await status()).current_state_since,iso(t));
  assert.equal(await deliveryAllowed(env,p,event),true);
  await observe(t,false);
  const snapshot=await (await invoke(main,env,token)).json();
  assert.equal(snapshot.items.at(-1).battery_direction,null);
  assert.equal(snapshot.items.at(-1).ac_present,null);
  assert.equal((await status()).effective_state,'UNKNOWN');
  assert.equal((await status()).last_transition_at,null);
  const journal=await (await invoke(main,env,token,'/v1/events')).json();
  assert.equal(journal.events.some(row=>row.event_id===event.event_id),false);
  assert.equal(await deliveryAllowed(env,p,event),false);
  await observe(t+60000,true);
  assert.equal((await status()).current_state_since,null);
  assert.equal((await status()).effective_state,'POWER_ON');
  assert.equal([...env.DB.events.values()].at(-1).kind,'startup');
  assert.equal(env.DB.notices.size,1);
  assert.equal(env.DB.events.size,3);
});

test('Two SOC corrections with agreeing AC do not create a grid gap or a false restoration', async tMock => {
  tMock.mock.timers.enable({apis:['Date'],now:Date.parse('2026-12-30T10:00:05Z')});
  const {acDay} = await import('../src/ecoflow-studio.js');
  const {env,feed,send}=await setup();
  env.ECOFLOW_GRID_PRIMARY='true';
  const t=Date.parse('2026-12-30T10:00:00.000Z');
  const usb={ac_present:true};
  await send([report(t,{battery_soc_pct:98,battery_direction:1},usb),
    report(t,{battery_soc_pct:99,battery_direction:1},usb)]);
  await syncGrid(env,t+5_000);
  const sample=(await studioWindow(feed.DB,t+5_000)).items.at(-1);
  assert.equal(sample.ac_present,true);
  assert.equal(sample.battery_direction,null);
  assert.deepEqual((await acDay(feed.DB,t+5_000)).periods,[[720,721,true]]);
  assert.equal([...env.DB.events.values()][0].state,'POWER_ON');
  assert.equal(env.DB.notices.size,0);
});
