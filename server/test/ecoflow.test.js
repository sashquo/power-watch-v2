import test from 'node:test';
import assert from 'node:assert/strict';
import {randomUUID} from 'node:crypto';
import handler from '../src/index.js';
import relayWorker from '../src/ecoflow-worker.js';
import {runEcoFlowCron} from '../src/ecoflow-service.js';
import {nutSample} from '../collector/nut-provider.js';
import {TestDB} from './database.js';

const serial = 'SYNTHETICMAX';
const collector = 'c'.repeat(48);
const sensor = 's'.repeat(64);
const admin = 'a'.repeat(64);
const internal = '/internal/ecoflow';
const viewer = '/v1/ecoflow';
const iso = ms => new Date(ms).toISOString();

function env() {
  return {DB:new TestDB(), DEVICE_TOKEN:sensor, ADMIN_TOKEN:admin, ECOFLOW_ENABLED:'true',
    ECOFLOW_SERIAL:serial, ECOFLOW_INGEST_TOKEN:collector};
}

const request = (config, path, token, {method = 'GET', body} = {}) =>
  handler.fetch(new Request('https://local.example' + path, {method,
    headers:{Authorization:'Bearer ' + token, 'Content-Type':'application/json'},
    body:body === undefined ? undefined : JSON.stringify(body)}), config);

async function pair(config) {
  const {code} = await (await request(config, '/v1/admin/pairing-code', admin, {method:'POST'})).json();
  const response = await request(config, '/v1/viewer/pair', '', {method:'POST',
    body:{code, installation_id:randomUUID()}});
  assert.equal(response.status, 201);
  return (await response.json()).token;
}

function packet(at, params, extra = {}) {
  return {serial, source:'mqtt', channel:'quota', received_at:iso(at), observed_at:iso(at), id:randomUUID(),
    payload:{params}, ...extra};
}

const ingest = (config, samples) => request(config, internal + '/ingest', collector,
  {method:'POST', body:{samples}});
const count = async (config, table) => (await config.DB.prepare('SELECT COUNT(*) AS n FROM ' + table).first()).n;

test('EcoFlow is off unless enabled, and Viewer, Sensor and collector scopes remain isolated', async () => {
  const config = env();
  delete config.ECOFLOW_ENABLED;
  const token = await pair(config);
  assert.equal((await request(config, viewer + '/status', token)).status,404);
  assert.equal((await ingest(config, [packet(Date.now(), {cmsBattSoc:81})])).status,404);
  await runEcoFlowCron(config);
  assert.equal(await count(config, 'ecoflow_jobs'),0);

  config.ECOFLOW_ENABLED = 'true';
  assert.equal((await request(config, viewer + '/status', sensor)).status,401);
  assert.equal((await request(config, viewer + '/autonomy', collector)).status,401);
  assert.equal((await request(config, internal + '/mqtt-credentials', token)).status,401);
  assert.equal((await request(config, viewer + '/events', token, {method:'POST'})).status,405);
  assert.equal((await request(config, internal + '/ingest', collector)).status,405);
  const status = await request(config, viewer + '/status', token);
  assert.equal(status.headers.get('cache-control'),'no-store');
  assert.equal((await status.json()).state.availability,'DEVICE_UNKNOWN');
  assert.equal((await request(config, '/v1/status', token)).status,200);
});

test('Relay accepts a dedicated feed and does not mix it with official or Sensor data', async t => {
  const config = env();
  const secret = 'r'.repeat(48);
  Object.assign(config, {ECOFLOW_PROVIDER:'relay', ECOFLOW_RELAY_TOKEN:secret, ECOFLOW_RELAY_SOURCE_ID:'station-home',
    ECOFLOW_ACCESS_KEY:'fixture-key', ECOFLOW_SECRET_KEY:'fixture-secret', ECOFLOW_AC_IS_GRID:'true'});
  const token = await pair(config);
  const at = Date.now() - 180_000;
  const publish = (samples, credential = secret, source = 'station-home') =>
    request(config, internal + '/relay', credential, {method:'POST', body:{source_id:source, samples}});
  const get = async route => (await request(config, viewer + route, token)).json();
  const sample = (offset, metrics, extra = {}) => ({observed_at:iso(at + offset), metrics, ...extra});
  const first = sample(0, {battery_soc_pct:83, ac_input_w:0, output_total_w:200, battery_direction:1,
    discharge_remaining_min:120, usb_output_w:8, battery_remaining_wh:1450}, {
    extra:{future:{numeric:42, nested:[{token:'fixture-private', watts:5}]}, serial:'fixture-private'}
  });
  assert.equal((await publish([first], sensor)).status,401);
  assert.equal((await publish([first], token)).status,401);
  assert.equal((await publish([first], collector)).status,401);
  assert.equal((await publish([first], secret, 'other-station')).status,400);
  assert.equal((await request(config, internal + '/mqtt-credentials', collector)).status,404);
  assert.equal((await publish([first, sample(100, {battery_soc_pct:105})])).status,400);
  assert.equal(await count(config,'ecoflow_telemetry'),0);
  assert.equal((await publish([sample(360_000, {battery_soc_pct:80})])).status,400);
  assert.deepEqual(await (await publish([first,first])).json(),{accepted:2,inserted:1});
  const status = await get('/status');
  assert.equal(status.provider,'relay');
  assert.equal(status.device_id,'delta-3-max-plus');
  assert.equal(status.configured,true);
  assert.equal(status.state.grid,'GRID_UNKNOWN');
  assert.equal(status.state.metrics.battery_remaining_wh,1450);
  assert.equal(status.state.quality.field_mapping_evidence,'relay_contract_device_unverified');
  assert.equal(status.state.quality.metric_sources.battery_soc_pct.source,'relay');
  const runtime = (await get('/autonomy')).estimate.estimated_minutes;
  assert.ok(runtime > 116 && runtime <= 117);
  const raw = await config.DB.prepare('SELECT payload_json FROM ecoflow_raw_payloads').first();
  assert.deepEqual(JSON.parse(raw.payload_json).extra.future.nested,[{watts:5}]);
  assert.ok(!raw.payload_json.includes('fixture-private'));
  assert.equal((await get('/telemetry')).fields['/extra/future/numeric'].value,42);

  const second = sample(60_000, {grid_present:false, output_total_w:300, ac_output_w:200});
  const third = sample(120_000, {grid_present:false, output_total_w:400, ac_output_w:280});
  assert.equal((await publish([second,third,sample(30_000, {output_total_w:250})])).status,200);
  const telemetry = await get('/telemetry');
  assert.equal(telemetry.state.grid,'GRID_OFF');
  assert.equal(telemetry.state.metrics.output_total_w,400);
  assert.equal(telemetry.state.quality.metric_times.battery_soc_pct,first.observed_at);
  const series = await get('/analytics?from='+first.observed_at+'&to='+iso(at+130_000));
  assert.equal(series.statistics.energy_wh,10);
  assert.deepEqual(series.statistics.ac_output,{energy_wh:4,average_w:240,peak_w:280,coverage_seconds:60});
  assert.equal(series.statistics.outages[0].confirmed_seconds,60);
  const history = await get('/history?limit=2');
  assert.equal(history.items.length,2);
  assert.ok(history.next_cursor);
  assert.ok(history.items.every(item => item.source === 'relay' && item.timestamp_basis === 'relay'));

  const offline = sample(135_000, {}, {online:false});
  assert.equal((await publish([offline])).status,200);
  const lost = await get('/telemetry');
  assert.equal(lost.state.availability,'DEVICE_OFFLINE');
  assert.equal(lost.state.grid,'GRID_UNKNOWN');
  assert.deepEqual(lost.fields,{});
  const recovered = sample(150_000, {grid_present:true, battery_soc_pct:80, battery_direction:2,
    charge_remaining_min:30});
  assert.equal((await publish([recovered])).status,200);
  assert.equal((await get('/status')).state.grid,'GRID_ON');
  assert.equal((await get('/telemetry')).state.metrics.output_total_w,null);
  assert.equal((await get('/telemetry')).fields['/metrics/output_total_w'],undefined);
  const charge = (await get('/autonomy')).estimate.charging_eta_minutes;
  assert.ok(charge > 29 && charge <= 29.5);
  const calls = t.mock.method(globalThis,'fetch', async () => { throw new Error('unexpected_upstream'); });
  await runEcoFlowCron(config, at+900_000);
  assert.equal(calls.mock.callCount(),0);
  assert.equal(await count(config,'device_state'),0);
  assert.equal(await count(config,'events'),0);
});

test('Relay expires individual fields and rejects misconfigured or disabled ingress', async () => {
  const config = env();
  const secret = 'r'.repeat(48);
  Object.assign(config,{ECOFLOW_PROVIDER:'relay',ECOFLOW_RELAY_TOKEN:secret,ECOFLOW_RELAY_SOURCE_ID:'station-home'});
  const token = await pair(config);
  const sample = (age, metrics) => ({observed_at:iso(Date.now()-age), metrics});
  const publish = samples => request(config,internal+'/relay',secret,{method:'POST',
    body:{source_id:'station-home',samples}});
  config.ECOFLOW_ENABLED = 'false';
  assert.equal((await publish([sample(1000,{battery_soc_pct:50})])).status,404);
  config.ECOFLOW_ENABLED = 'true';
  config.ECOFLOW_RELAY_SOURCE_ID = 'bad source';
  assert.equal((await publish([sample(1000,{battery_soc_pct:50})])).status,503);
  config.ECOFLOW_RELAY_SOURCE_ID = 'station-home';
  assert.equal((await publish([sample(360_000,{battery_soc_pct:50})])).status,200);
  const stale = await (await request(config,viewer+'/telemetry',token)).json();
  assert.equal(stale.state.availability,'DEVICE_OFFLINE');
  assert.equal(stale.state.metrics.battery_soc_pct,null);
  assert.deepEqual(stale.fields,{});
  assert.equal((await publish([sample(1000,{ac_input_w:0,grid_present:false})])).status,200);
  const partial = await (await request(config,viewer+'/telemetry',token)).json();
  assert.equal(partial.state.availability,'DEVICE_ONLINE');
  assert.equal(partial.state.grid,'GRID_UNKNOWN');
  assert.equal(partial.state.metrics.battery_soc_pct,null);
  assert.equal(partial.fields['/metrics/battery_soc_pct'],undefined);
});

test('The isolated EcoFlow Worker uses Viewer pairing and mounts no Sensor or schedule routes', async () => {
  const config = env();
  const secret = 'r'.repeat(48);
  Object.assign(config,{ECOFLOW_PROVIDER:'relay',ECOFLOW_RELAY_TOKEN:secret,ECOFLOW_RELAY_SOURCE_ID:'station-home'});
  const call = (path, token, method = 'GET', body) => relayWorker.fetch(new Request('https://local.example'+path,{
    method, headers:{Authorization:'Bearer '+token}, body:body ? JSON.stringify(body) : undefined
  }),config);
  const pairing = await call('/v1/admin/pairing-code',admin,'POST');
  const paired = await call('/v1/viewer/pair','','POST',{
    code:(await pairing.json()).code,installation_id:randomUUID()
  });
  assert.equal(paired.status,201);
  const {token} = await paired.json();
  assert.equal((await call('/v1/ecoflow/status',token)).status,200);
  assert.equal((await call('/v1/events',sensor,'POST')).status,404);
  assert.equal((await call('/v1/schedule',token)).status,404);
  assert.equal((await call('/v1/admin/schedule',admin,'POST')).status,404);
  assert.equal((await call('/v1/viewer/session',token,'DELETE')).status,200);
  assert.equal((await call('/v1/ecoflow/status',token)).status,401);
});

test('MQTT archives unknown data and rejects invalid packets, replays and Viewer raw exposure', async () => {
  const config = env();
  const token = await pair(config);
  const now = Date.now() - 5000;
  const first = packet(now, {
    cmsBattSoc:72, cmsChgDsgState:1, powGetAcIn:0, powOutSumW:240,
    future:{reading:19, name:'station', newArray:[{secret:'opaque'}]}, sn:serial
  });
  const invalid = packet(now, {cmsBattSoc:80}, {serial:'OTHERDEVICE'});
  assert.equal((await ingest(config, [first, invalid])).status,400);
  assert.equal(await count(config, 'ecoflow_telemetry'),0);
  assert.deepEqual(await (await ingest(config, [first, first])).json(),{accepted:2,inserted:1});
  await ingest(config, [
    packet(now-1000, {cmsBattSoc:5, powGetAcOut:120}),
    packet(now+1000, {cmsBattSoc:100}, {retained:true}),
    packet(now+2000, {powOutSumW:300})
  ]);
  const body = await (await request(config, viewer + '/telemetry', token)).json();
  assert.equal(body.state.metrics.battery_soc_pct,72);
  assert.equal(body.state.metrics.output_total_w,300);
  assert.equal(body.state.metrics.ac_output_w,120);
  assert.equal(body.state.grid,'GRID_UNKNOWN');
  assert.equal(body.fields['/future/reading'].value,19);
  assert.ok(!JSON.stringify(body).includes(serial));
  assert.ok(!JSON.stringify(body).includes('newArray'));
  const raw = await config.DB.prepare('SELECT payload_json FROM ecoflow_raw_payloads WHERE received_at=?')
    .bind(first.received_at).first();
  assert.deepEqual(JSON.parse(raw.payload_json),first.payload);

  const prefix = viewer + '/history?from=' + iso(now-5000) + '&to=' + iso(now+4000) + '&limit=2';
  const part = await (await request(config, prefix, token)).json();
  const rest = await (await request(config, prefix + '&cursor=' + part.next_cursor, token)).json();
  assert.equal(part.items.length,2);
  assert.equal(rest.items.length,2);
  assert.equal(rest.next_cursor,null);
  assert.equal(new Set([...part.items,...rest.items].map(row=>row.id)).size,4);
  assert.ok([...part.items,...rest.items].every(row=>!Object.hasOwn(row, 'payload')));
  assert.equal((await request(config, prefix + '&cursor=invalid', token)).status,400);
  assert.equal((await request(config, viewer + '/events?cursor='+part.next_cursor, token)).status,400);
  assert.equal(await count(config, 'events'),0);
});

test('Verified mapping tracks OFF, charging and restoration independently of Sensor', async () => {
  const config = env();
  config.ECOFLOW_AC_IS_GRID = 'true';
  config.ECOFLOW_FIELD_MAP = JSON.stringify({grid_present:{path:'simGrid',on:[1],off:[0]}});
  const token = await pair(config);
  const at = Date.now() - 4 * 60_000;
  const samples = [
    packet(at, {simGrid:1,cmsBattSoc:85,cmsChgDsgState:0,powOutSumW:120}),
    packet(at+60_000, {simGrid:0,cmsBattSoc:84,cmsChgDsgState:1,cmsDsgRemTime:150,powOutSumW:120}),
    packet(at+120_000, {simGrid:0,cmsBattSoc:83,powOutSumW:240}),
    packet(at+180_000, {simGrid:1,cmsChgDsgState:2,cmsChgRemTime:40,powOutSumW:240})
  ];
  const result = await ingest(config,samples);
  assert.equal(result.status,200);
  assert.equal((await result.json()).inserted,4);
  const status = await (await request(config, viewer + '/status', token)).json();
  assert.equal(status.state.grid,'GRID_ON');
  assert.equal(status.state.battery,'BATTERY_CHARGING');
  const events = await (await request(config, viewer + '/events', token)).json();
  assert.ok(events.items.some(event=>event.kind==='grid' && event.after_state==='GRID_OFF'));
  assert.ok(events.items.some(event=>event.kind==='battery' && event.after_state==='BATTERY_CHARGING'));
  const url = viewer + '/analytics?from='+iso(at)+'&to='+iso(at+190_000);
  const analytics = await (await request(config,url,token)).json();
  assert.equal(analytics.resolution,'samples');
  assert.equal(analytics.statistics.energy_wh,9);
  assert.equal(analytics.statistics.outages[0].confirmed_seconds,60);
  assert.equal(analytics.statistics.outages[0].grid_returned_at,iso(at+180_000));
  const autonomy = await (await request(config,viewer+'/autonomy',token)).json();
  assert.ok(autonomy.estimate.charging_eta_minutes > 38 && autonomy.estimate.charging_eta_minutes <= 39);
  assert.equal(autonomy.estimate.estimated_minutes,null);
  assert.equal(await count(config,'device_state'),0);

  await ingest(config,[packet(at+190_000, {status:0}, {channel:'status'})]);
  const offline = (await (await request(config,viewer+'/status',token)).json()).state;
  assert.equal(offline.availability,'DEVICE_OFFLINE');
  assert.equal(offline.grid,'GRID_UNKNOWN');
  assert.equal(offline.battery,'BATTERY_UNKNOWN');
});

test('REST fallback requests only EU read endpoints, stores the envelope, and honors provider backoff', async t => {
  const config = env();
  config.ECOFLOW_ACCESS_KEY = 'fixture-access';
  config.ECOFLOW_SECRET_KEY = 'fixture-secret';
  config.ECOFLOW_AC_IS_GRID = 'true';
  config.ECOFLOW_FIELD_MAP = JSON.stringify({grid_present:{path:'/simGrid',on:[1],off:[0]}});
  const calls = [];
  let throttled = false;
  t.mock.method(globalThis, 'fetch', async (url, options) => {
    calls.push({path:url.pathname, origin:url.origin, method:options.method, signed:!!options.headers.sign});
    if (url.pathname.endsWith('/list')) return Response.json({code:'0', data:[
      {sn:serial,online:1}, {sn:'SECONDSTATION',online:1}
    ]});
    if (url.pathname.endsWith('/certification')) return Response.json({code:'0',data:{
      url:'mqtt-e.ecoflow.com',port:8883,protocol:'mqtts',certificateAccount:'fixture-name',certificatePassword:'fixture-pass'
    }});
    if (throttled) return new Response('',{status:429,headers:{'Retry-After':'720'}});
    return Response.json({code:'0',data:{cmsBattSoc:89,powOutSumW:150,simGrid:0},extra:{future:true}});
  });
  const now = Date.now();
  await runEcoFlowCron(config,now);
  const credentials = await request(config,internal+'/mqtt-credentials',collector);
  assert.equal(credentials.status,200);
  assert.equal((await credentials.json()).protocol,'mqtts');
  assert.ok(calls.every(call=>call.origin==='https://api-e.ecoflow.com' && call.method==='GET' && call.signed));
  assert.deepEqual(calls.map(call=>call.path.split('/').at(-1)),['list','all','certification']);
  const raw = await config.DB.prepare("SELECT payload_json FROM ecoflow_raw_payloads WHERE payload_json LIKE '%future%'").first();
  assert.equal(JSON.parse(raw.payload_json).extra.future,true);
  const token = await pair(config);
  const {state} = await (await request(config,viewer+'/status',token)).json();
  assert.equal(state.availability,'DEVICE_ONLINE');
  assert.equal(state.grid,'GRID_UNKNOWN');
  throttled = true;
  await runEcoFlowCron(config,now+120_000);
  const attempts = calls.length;
  await runEcoFlowCron(config,now+360_000);
  assert.equal(calls.length,attempts);
  const diagnostic = await config.DB.prepare("SELECT code FROM ecoflow_diagnostics WHERE kind='poll'").first();
  assert.equal(diagnostic.code,'rate_limited');
});

test('Hourly API uses closed UTC buckets, preserves gaps, and reports measured energy', async () => {
  const config = env();
  const token = await pair(config);
  const hour = 3_600_000;
  const edge = Math.floor(Date.now()/hour)*hour - 2*hour;
  await ingest(config, [
    packet(edge-60_000, {powOutSumW:180}),
    packet(edge, {powOutSumW:180}),
    packet(edge+60_000, {powOutSumW:180})
  ]);
  await runEcoFlowCron(config);
  const result = await request(config,viewer+'/analytics?from='+iso(edge-4*hour+6000)+'&to='+iso(edge+hour+6000),token);
  assert.equal(result.status,200);
  const body = await result.json();
  assert.equal(body.resolution,'hour');
  assert.equal(body.hours.length,2);
  assert.equal(body.statistics.energy_wh,6);
  assert.deepEqual(body.statistics.coverage_hours,{available:2,unavailable:2});
  assert.ok(body.hours.every(row=>row.from>=body.from && row.to<=body.to));
});

test('NUT seconds survive the relay and take precedence over a five-minute SOC decline, including zero',async t=>{
  const config = {...env(),ECOFLOW_PROVIDER:'relay',ECOFLOW_RELAY_SOURCE_ID:'test-ups',ECOFLOW_RELAY_TOKEN:'z'.repeat(48)};
  const token = await pair(config);
  const now = Date.now();
  t.mock.method(Date,'now',()=>now);
  const publish = async samples => {
    const response = await request(config,internal+'/relay',config.ECOFLOW_RELAY_TOKEN,
      {method:'POST',body:{source_id:'test-ups',samples}});
    assert.equal(response.status,200);
  };
  const nut = (at,charge,runtime) => nutSample('ups.status: OB DISCHRG\nbattery.charge: '+charge+
    (runtime==null?'':'\nbattery.runtime: '+runtime),at);
  await publish(Array.from({length:5},(_,i)=>nut(now-(5-i)*60000,10)));
  for (const [index,seconds] of [59,61,60,1,0].entries()) {
    const stamp = now+index*1000;
    Date.now.mock.mockImplementation(()=>stamp);
    await publish([nut(stamp,9,seconds)]);
    const {estimate} = await (await request(config,viewer+'/autonomy',token)).json();
    assert.equal(estimate.estimate_basis,'station_reported');
    assert.equal(estimate.estimated_minutes,seconds/60);
    assert.equal((await (await request(config,viewer+'/status',token)).json()).state.metrics.discharge_remaining_s,seconds);
  }
  for (const invalid of [undefined,-1,'-',604801]) assert.equal(nut(now,9,invalid).metrics.discharge_remaining_s,undefined);
});

test('late official disconnect disarms the quota through status recovery and an unclocked replay',async()=>{
  const config={...env(),ECOFLOW_AC_IS_GRID:'true',ECOFLOW_FIELD_MAP:JSON.stringify({grid_present:{path:'line'}})};
  const token = await pair(config);
  const at = Date.now()-180000;
  const status = (offset,value)=> packet(at+offset,{status:value},{channel:'status'});
  await ingest(config,[packet(at,{line:false,cmsBattSoc:89,cmsChgDsgState:1,cmsDsgRemTime:80}),
    status(120000,1),status(60000,0),packet(at+123000,{line:false,cmsBattSoc:99},{observed_at:undefined})]);
  const telemetry=async()=> (await request(config,viewer+'/telemetry',token)).json();
  const lost=await telemetry();
  assert.equal(lost.state.availability,'DEVICE_ONLINE');
  assert.equal(lost.state.grid,'GRID_UNKNOWN');
  assert.deepEqual(lost.fields,{});
  assert.equal((await (await request(config,viewer+'/autonomy',token)).json()).estimate.estimated_minutes,null);
  await ingest(config,[packet(at+130000,{powOutSumW:80})]);
  assert.deepEqual(Object.keys((await telemetry()).fields),['/powOutSumW']);
  assert.equal(await count(config,'ecoflow_raw_payloads'),5);
});

test('unlisted REST device, missing credentials and unverified time never establish fresh telemetry',async t=>{
  const config=env(),token=await pair(config);
  const status=async()=> (await request(config,viewer+'/status',token)).json();
  assert.equal((await status()).configured,false);
  config.ECOFLOW_ACCESS_KEY='fixture-access';
  config.ECOFLOW_SECRET_KEY='fixture-secret';
  t.mock.method(globalThis,'fetch',async url=>Response.json({code:0,
    data:url.pathname.endsWith('/list') ? [] : {cmsBattSoc:100,powOutSumW:300}}));
  const now=Date.now();
  await runEcoFlowCron(config,now);
  await runEcoFlowCron(config,now+120000);
  const current=await status();
  assert.ok(current.diagnostics.some(row=>row.code==='serial_not_listed'));
  assert.equal(current.state.quality.fresh,false);
  assert.equal(current.state.metrics.battery_soc_pct,null);
  assert.equal(current.readiness.model_verified,false);
  assert.equal(await count(config,'ecoflow_raw_payloads'),1);
});

test('installation and wiring are pinned for reads, writes, aggregation and live leases',async()=>{
  const config={...env(),ECOFLOW_PROVIDER:'relay',ECOFLOW_RELAY_SOURCE_ID:'scope-a',ECOFLOW_RELAY_TOKEN:'r'.repeat(48),
    ECOFLOW_LIVE_ENABLED:'true'};
  const token = await pair(config), at=Date.now()-2000;
  const publish = (metrics,extra={})=>request(config,internal+'/relay',config.ECOFLOW_RELAY_TOKEN,
    {method:'POST',body:{source_id:config.ECOFLOW_RELAY_SOURCE_ID,samples:[{observed_at:iso(at),metrics,extra}]}});
  assert.equal((await publish({},{adapter_revision:1})).status,200);
  const get=async()=> (await request(config,viewer+'/status',token)).json();
  assert.equal((await get()).state.availability,'DEVICE_UNKNOWN');
  assert.equal((await publish({battery_soc_pct:0,grid_present:false})).status,200);
  assert.equal((await get()).state.metrics.battery_soc_pct,0);
  config.ECOFLOW_RELAY_SOURCE_ID='scope-b';
  assert.equal((await publish({output_total_w:3000})).status,503);
  assert.equal((await request(config,internal+'/live',config.ECOFLOW_RELAY_TOKEN,
    {method:'POST',body:{source_id:'scope-b'}})).status,503);
  config.ECOFLOW_RELAY_SOURCE_ID='scope-a';
  config.ECOFLOW_AC_IS_GRID='true';
  for (const route of ['/status','/autonomy','/events','/analytics','/history']) {
    assert.equal((await request(config,viewer+route,token)).status,503);
  }
  await runEcoFlowCron(config);
  assert.equal(await count(config,'ecoflow_telemetry'),2);
  config.ECOFLOW_AC_IS_GRID='false';
  assert.equal((await get()).state.grid,'GRID_UNKNOWN');
});

test('concurrent publish heals the preceding projection, with one event per transition after retry',async()=>{
  const config={...env(),ECOFLOW_AC_IS_GRID:'true',ECOFLOW_FIELD_MAP:JSON.stringify({grid_present:{path:'line'}})};
  const token=await pair(config), t=Date.now()-5000;
  const batch=config.DB.batch.bind(config.DB);
  const off=packet(t,{line:false}), on=packet(t+2000,{line:true});
  let injected=false;
  config.DB.batch=async statements=>{
    const result=await batch(statements);
    if (!injected && await count(config,'ecoflow_telemetry')===1) {
      injected=true;
      assert.equal((await ingest(config,[on])).status,200);
    }
    return result;
  };
  assert.equal((await ingest(config,[off])).status,200);
  assert.equal((await (await ingest(config,[off,on])).json()).inserted,0);
  const {items}=await (await request(config,viewer+'/events',token)).json();
  assert.deepEqual(items.filter(row=>row.kind==='grid').map(row=>row.after_state),['GRID_ON','GRID_OFF']);
  assert.equal(await count(config,'ecoflow_telemetry'),2);
});

test('24 changes at one publication instant paginate numerically with no skipped transitions',async context=>{
  const config=env(), token=await pair(config), t=Date.now()-60000;
  context.mock.method(Date,'now',()=>t+60000);
  const frames=Array.from({length:24},(_,i)=>packet(t+i*1000,{cmsChgDsgState:1+i%2}));
  assert.equal((await ingest(config,frames)).status,200);
  let cursor=null;
  const events=[];
  do {
    const page=await (await request(config,viewer+'/events?limit=5'+(cursor?'&cursor='+cursor:''),token)).json();
    events.push(...page.items);
    cursor=page.next_cursor;
  } while (cursor);
  assert.deepEqual(events.filter(row=>row.kind==='battery').map(row=>row.revision),Array.from({length:24},(_,i)=>24-i));
  assert.equal(new Set(events.map(row=>row.id)).size,events.length);
});

test('three 1 Hz hours keep 300 Wh, a chatty first hour is bounded and retention still runs',async()=>{
  const config={...env(),ECOFLOW_AC_IS_GRID:'true',ECOFLOW_FIELD_MAP:JSON.stringify({grid_present:{path:'line'}})};
  const db=config.DB.db;
  const hour=3600000, from=Math.floor(Date.now()/hour)*hour-6*hour;
  const id='delta-3-max';
  db.prepare('INSERT INTO ecoflow_devices VALUES (?,?,?)').run(id,'DELTA 3 Max',iso(from));
  db.prepare('INSERT INTO ecoflow_diagnostics(source,kind,code,bucket_at,first_at,last_at) VALUES(?,?,?,?,?,?)')
    .run('rest','poll','expired',iso(0),iso(0),iso(0));
  const put=db.prepare("INSERT INTO ecoflow_telemetry VALUES(?,?,'mqtt',?,?,'vendor',1,0,?)");
  db.exec('BEGIN');
  for(let i=-300;i<=11100;i++){
    const stamp=iso(from+i*1000);
    put.run((i+300).toString(16).padStart(64,'0'),id,stamp,stamp,
      JSON.stringify({'/powOutSumW':100,'/line':i>=0 && i<3600 ? i%2===0 : true}));
  }
  db.exec('COMMIT');
  await runEcoFlowCron(config);
  const rows=db.prepare("SELECT statistics_json FROM ecoflow_aggregates WHERE bucket_start>=? ORDER BY bucket_start")
    .all(iso(from)).map(row=>JSON.parse(row.statistics_json));
  assert.equal(rows.length,3);
  assert.ok(Math.abs(rows.reduce((sum,row)=>sum+row.energy_wh,0)-300)<1e-6);
  assert.ok(rows.every(row=>row.load.peak_w===100 && row.load.coverage_seconds===3600));
  assert.equal(rows[0].outages_truncated,true);
  assert.equal(rows[0].outages.length,256);
  assert.equal(db.prepare("SELECT COUNT(*) n FROM ecoflow_diagnostics WHERE code='expired'").get().n,0);
});
