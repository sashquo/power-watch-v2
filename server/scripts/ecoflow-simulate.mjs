import assert from 'node:assert/strict';
import {randomUUID} from 'node:crypto';
import worker from '../src/index.js';
import {runEcoFlowCron} from '../src/ecoflow-service.js';
import {kyivDate, kyivMinuteToUtc} from '../src/schedule.js';
import {TestDB} from '../test/database.js';
import {
  restDeviceList, restQuota, simulatedGridMapping, simulatedSerial, telemetryScenarios
} from '../test/fixtures/ecoflow-delta-3-max.js';

const minute = 60_000;
const iso = at => new Date(at).toISOString();
const wallClock = Date.now;
const actualFetch = globalThis.fetch;
const startedAt = Date.parse(kyivMinuteToUtc(kyivDate(iso(wallClock())),720));
const collectorToken = 'c'.repeat(48);
const adminToken = 'a'.repeat(64);
const env = {
  DB: new TestDB(),
  ADMIN_TOKEN: adminToken,
  ECOFLOW_ENABLED: 'true',
  ECOFLOW_INGEST_TOKEN: collectorToken,
  ECOFLOW_SERIAL: simulatedSerial,
  ECOFLOW_ACCESS_KEY: 'simulated-key',
  ECOFLOW_SECRET_KEY: 'simulated-secret',
  YASNO_MAPPING_VERIFIED: 'true',
  YASNO_GROUP: '99.1'
};
let clock = startedAt;
let upstream = 'ok';
let upstreamCalls = 0;
const outcomes = [];

async function request(path, {token, body, expected=200} = {}) {
  const response = await worker.fetch(new Request('https://power-watch.simulator.invalid'+path,{
    method:body === undefined ? 'GET' : 'POST',
    headers:{Authorization:'Bearer '+(token ?? ''),'Content-Type':'application/json'},
    body:body === undefined ? undefined : JSON.stringify(body)
  }),env);
  assert.equal(response.status,expected,path);
  return response.json();
}

async function publish(fields, channel='quota') {
  const result = await request('/internal/ecoflow/ingest',{token:collectorToken,body:{samples:[{
    serial:simulatedSerial, source:'mqtt', channel, id:randomUUID(), received_at:iso(clock), observed_at:iso(clock),
    payload:{params:fields}
  }]}});
  assert.equal(result.inserted,1);
}

try {
  globalThis.fetch = async (url, options) => {
    upstreamCalls++;
    assert.equal(url.hostname,'api-e.ecoflow.com');
    assert.equal(options.method,'GET');
    if (upstream === 'offline') throw new TypeError('simulated network failure');
    if (url.pathname.endsWith('/list')) return Response.json(restDeviceList);
    assert.ok(url.pathname.endsWith('/quota/all'),url.pathname);
    if (upstream === 'rate_limited') return new Response('',{status:429,headers:{'Retry-After':'720'}});
    return Response.json(restQuota);
  };

  const {code} = await request('/v1/admin/pairing-code',{token:adminToken,body:{},expected:201});
  const {token} = await request('/v1/viewer/pair',{body:{code,installation_id:randomUUID()},expected:201});
  Date.now = () => clock;
  const viewer = path => request('/v1/ecoflow/'+path,{token});
  const status = async () => (await viewer('status')).state;
  assert.equal((await status()).availability,'DEVICE_UNKNOWN');

  // A local test plan predicts restoration four minutes after the critical sample.
  const date = kyivDate(iso(startedAt));
  await env.DB.batch([
    env.DB.prepare('INSERT INTO schedule_meta(singleton,content_hash,fetched_at,group_id) VALUES(1,?,?,?)')
      .bind('simulated-plan',iso(startedAt),env.YASNO_GROUP),
    env.DB.prepare('INSERT INTO schedule_days(date_local,status) VALUES(?,?)').bind(date,'ScheduleApplies'),
    env.DB.prepare('INSERT INTO schedule_slots(id,date_local,start_minute,end_minute,start_utc,end_utc,status) VALUES(?,?,?,?,?,?,?)')
      .bind('simulated-outage',date,722,728,iso(startedAt+2*minute),iso(startedAt+8*minute),'ScheduleApplies')
  ]);

  // Explicit wiring is essential even for a station reporting positive AC input.
  const first = telemetryScenarios[0];
  const configured = env.DB;
  env.DB = new TestDB();
  const unverified = await request('/v1/admin/pairing-code',{token:adminToken,body:{},expected:201});
  const unverifiedViewer = await request('/v1/viewer/pair',
    {body:{code:unverified.code,installation_id:randomUUID()},expected:201});
  await publish(first.fields);
  assert.equal((await request('/v1/ecoflow/status',{token:unverifiedViewer.token})).state.grid,'GRID_UNKNOWN');
  env.DB.db.close();
  env.DB = configured;
  env.ECOFLOW_AC_IS_GRID = 'true';
  env.ECOFLOW_FIELD_MAP = JSON.stringify(simulatedGridMapping);
  for (const scenario of telemetryScenarios) {
    clock = startedAt + scenario.minute*minute;
    await publish(scenario.fields);
    const state = await status();
    assert.equal(state.grid,scenario.grid,scenario.name);
    assert.equal(state.battery,scenario.battery,scenario.name);
    outcomes.push({scenario:scenario.name,grid:state.grid,battery:state.battery,
      soc_pct:state.metrics.battery_soc_pct,load_w:state.metrics.output_total_w});
    if (scenario.name === 'full_zero_input') {
      assert.equal(state.metrics.ac_input_w,0);
      assert.equal(state.metrics.charge_remaining_min,null);
    }
    if (scenario.name === 'critical_charge') {
      const {estimate} = await viewer('autonomy');
      assert.equal(estimate.estimated_minutes,2);
      assert.equal(estimate.planned_restoration_at,iso(startedAt+8*minute));
      assert.equal(estimate.deficit_minutes,2);
      outcomes.at(-1).coverage_deficit_min = estimate.deficit_minutes;
      const telemetry = await viewer('telemetry');
      assert.equal(telemetry.fields['/futureCounter/value'].value,938);
    }
  }

  const analytics = (await viewer('analytics?from='+iso(startedAt)+'&to='+iso(clock+1))).statistics;
  assert.equal(analytics.load.peak_w,1200);
  assert.ok(analytics.energy_wh>0);
  assert.equal(analytics.outages[0].confirmed_seconds,120);
  assert.equal(analytics.outages[0].end_reason,'grid_restored');

  clock += minute;
  await publish({status:0},'status');
  let state = await status();
  assert.equal(state.availability,'DEVICE_OFFLINE');
  assert.equal(state.grid,'GRID_UNKNOWN');
  outcomes.push({scenario:'device_disconnect',availability:state.availability,grid:state.grid});

  clock += 6*minute;
  state = await status();
  assert.equal(state.availability,'DEVICE_OFFLINE');
  assert.equal(state.metrics.battery_soc_pct,null);
  outcomes.push({scenario:'stale',availability:state.availability,grid:state.grid});

  await runEcoFlowCron(env,clock);
  state = await status();
  assert.equal(state.availability,'DEVICE_ONLINE');
  assert.equal(state.metrics.input_total_w,null);
  assert.equal(env.DB.db.prepare("SELECT COUNT(*) n FROM ecoflow_raw_payloads WHERE json_extract(payload_json,'$.data.powInSumW')=780").get().n,1);
  assert.equal(state.grid,'GRID_UNKNOWN');
  outcomes.push({scenario:'rest_fallback',availability:state.availability,grid:state.grid});

  clock += 6*minute;
  upstream = 'offline';
  await runEcoFlowCron(env,clock);
  const offline = await viewer('status');
  assert.equal(offline.state.availability,'DEVICE_OFFLINE');
  assert.ok(offline.diagnostics.some(item=>item.code==='ecoflow_network_error'));
  outcomes.push({scenario:'network_failure',availability:offline.state.availability,grid:offline.state.grid});

  clock += 6*minute;
  upstream = 'rate_limited';
  await runEcoFlowCron(env,clock);
  const limited = await viewer('status');
  assert.ok(limited.diagnostics.some(item=>item.code==='rate_limited' && item.http_status===429));
  const callsAtLimit = upstreamCalls;
  clock += 3*minute;
  await runEcoFlowCron(env,clock);
  assert.equal(upstreamCalls,callsAtLimit);
  outcomes.push({scenario:'rest_429',retry_backoff_verified:true});

  const events = await viewer('events?from='+iso(startedAt));
  const history = await viewer('history?from='+iso(startedAt)+'&limit=3');
  assert.ok(events.items.some(event=>event.after_state==='GRID_OFF'));
  assert.equal(history.items.length,3);
  assert.ok(history.next_cursor);
  console.log(JSON.stringify({mode:'local_simulator',passed:outcomes.length,outcomes,
    analytics:{energy_wh:analytics.energy_wh,peak_load_w:analytics.load.peak_w,outages:analytics.outages.length}},null,2));
} finally {
  globalThis.fetch = actualFetch;
  Date.now = wallClock;
  env.DB.db.close();
}
