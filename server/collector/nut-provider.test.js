import assert from 'node:assert/strict';
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import test from 'node:test';
import { captureNut, nutConfigFromEnv, nutSample, pollNut, readNut, relayNutSample, sendQueuedNut } from './nut-provider.js';
import { openSpool } from './spool.js';

const environment = {
  ECOFLOW_WORKER_URL:'https://power.test',
  ECOFLOW_RELAY_SOURCE_ID:'nut-host',
  ECOFLOW_RELAY_TOKEN:'t'.repeat(40),
  ECOFLOW_NUT_UPS:'my-ups'
};
const observedAt = '2026-05-20T16:00:00.000Z';

test('config fixes the relay path and local UPS name, validates secrets and polling', () => {
  const config = nutConfigFromEnv(environment);
  assert.equal(config.endpoint,'https://power.test/internal/ecoflow/relay');
  assert.equal(config.acIsGrid,false);
  assert.equal(config.intervalMs,60_000);
  assert.match(config.spool,/ecoflow-nut-[a-f0-9]{64}\.sqlite$/);
  for (const choice of [
    {ECOFLOW_WORKER_URL:'https://different.test'}, {ECOFLOW_RELAY_SOURCE_ID:'other-source'}, {ECOFLOW_NUT_UPS:'other-ups'}
  ]) {
    assert.notEqual(nutConfigFromEnv({...environment,...choice}).spool,config.spool);
  }
  assert.equal(nutConfigFromEnv({...environment,ECOFLOW_RELAY_TOKEN:'a'.repeat(40)}).spool,config.spool);
  assert.throws(() => nutConfigFromEnv({...environment, ECOFLOW_NUT_UPS:'ups@other-host'}),/invalid_nut_ups_name/);
  assert.throws(() => nutConfigFromEnv({...environment, ECOFLOW_NUT_UPS:'-l'}),/invalid_nut_ups_name/);
  assert.throws(() => nutConfigFromEnv({...environment, ECOFLOW_NUT_UPSC:'./upsc'}),/invalid_nut_upsc_path/);
  assert.throws(() => nutConfigFromEnv({...environment, ECOFLOW_RELAY_SOURCE_ID:'Host_1'}),/invalid_relay_credentials/);
  assert.throws(() => nutConfigFromEnv({...environment, ECOFLOW_WORKER_URL:'http://power.test'}),/invalid_worker_origin/);
  assert.throws(() => nutConfigFromEnv({...environment, ECOFLOW_WORKER_URL:'https://user:pass@power.test'}),/invalid_worker_origin/);
  assert.throws(() => nutConfigFromEnv({...environment, ECOFLOW_NUT_POLL_SECONDS:'1'}),/invalid_nut_poll_interval/);
  assert.throws(() => nutConfigFromEnv({...environment, ECOFLOW_INGEST_TOKEN:environment.ECOFLOW_RELAY_TOKEN}),/invalid_relay_credentials/);
});

test('maps documented NUT units and directions while excluding private raw metadata', () => {
  const output = [
    'ups.status: OL CHRG',
    'battery.charger.status: charging',
    'battery.charge: 83.5',
    'battery.runtime: 3551',
    'battery.runtime.low: 120',
    'battery.voltage: 50.3',
    'battery.current: -2.7',
    'battery.temperature: 24.1',
    'ups.temperature: 28.2',
    'input.voltage: 229',
    'input.frequency: 50.2',
    'input.current: 0.3',
    'input.realpower: 25',
    'output.voltage: 230',
    'output.frequency: 50.0',
    'output.current: 0.1',
    'output.realpower: 9',
    'ups.realpower: 11',
    'ups.realpower.nominal: 2400',
    'ups.load: 4',
    'input.L1.current: 0.2',
    'device.serial: private-value',
    'device.model: ',
    ''
  ].join('\r\n');
  assert.deepEqual(nutSample(output,observedAt,true), {
    observed_at:observedAt,
    metrics:{
      battery_soc_pct:83.5, ac_input_voltage_v:229, ac_input_frequency_hz:50.2, ac_input_current_a:0.3,
      ac_output_voltage_v:230, ac_output_frequency_hz:50, ac_output_current_a:0.1, battery_voltage_v:50.3,
      battery_current_a:-2.7, battery_temperature_c:24.1, ac_input_w:25, ac_output_w:9,
      load_pct:4, discharge_remaining_min:59, discharge_remaining_s:3551, battery_direction:2, grid_present:true
    },
    extra:{nut:{status:'OL CHRG',charger_status:'charging',runtime_seconds:3551,ups_realpower_w:11,ups_temperature_c:28.2}},
    online:true
  });
  assert.equal(nutSample(output,observedAt).metrics.grid_present,null);
});

test('ambiguous grid or battery status remains unknown, and percent never manufactures watts', () => {
  for (const status of ['OFF','OL OB','OB CAL','OL BYPASS','OB TRANSFER','OL BOOST','CHRG']) {
    const sample = nutSample(`ups.status: ${status}\nups.load: 12\ninput.realpower: 0`,observedAt,true);
    assert.equal(sample.online,true);
    assert.equal(sample.metrics.grid_present,null,status);
    assert.equal(sample.metrics.ac_input_w,0);
    assert.equal(sample.metrics.load_pct,12);
    assert.equal(Object.hasOwn(sample.metrics,'output_total_w'),false);
    assert.equal(Object.hasOwn(sample.metrics,'ac_output_w'),false);
  }
  const conflicting = nutSample('ups.status: OB LB DISCHRG\nbattery.charger.status: charging',observedAt,true);
  assert.equal(conflicting.metrics.grid_present,false);
  assert.equal(conflicting.metrics.battery_direction,null);
  assert.equal(nutSample('ups.status: OB DISCHRG',observedAt,true).metrics.battery_direction,1);
  assert.equal(nutSample('ups.status: OL\nbattery.charger.status: resting',observedAt,true).metrics.battery_direction,0);
  const overload = nutSample('ups.status: OL OVER\nups.load: 112',observedAt,true);
  assert.equal(Object.hasOwn(overload.metrics,'load_pct'),false);
  assert.equal(overload.extra.nut.overload_pct,112);
});

test('invalid and ambiguous data is dropped, failed snapshots never refresh online state', async () => {
  const invalid = nutSample('ups.status: OL\nbattery.charge: 105\ninput.voltage: ?\noutput.voltage: -1\nbattery.runtime: -1',observedAt);
  assert.deepEqual(invalid.metrics,{battery_direction:null,grid_present:null});
  assert.throws(() => nutSample('device.serial: 123',observedAt), /empty_nut_snapshot/);
  assert.throws(() => nutSample('Error: Data stale',observedAt), /invalid_nut_snapshot/);
  assert.throws(() => nutSample('battery.charge: 3\nbattery.charge: 4',observedAt), /invalid_nut_snapshot/);
  let sends = 0;
  const options = {
    read:async () => {throw new Error('nut_read_failed');},
    send:async () => {sends++;},
    now:() => Date.parse(observedAt)
  };
  const config = nutConfigFromEnv(environment);
  await assert.rejects(pollNut(config,undefined,options), /nut_read_failed/);
  assert.equal(sends,0);
  await pollNut(config,undefined,{...options,read:async () => 'ups.status: OL'});
  assert.equal(sends,1);
});

test('invokes only upsc against loopback without passing the relay token to the child process', async () => {
  const name = process.platform === 'win32' ? 'upsc.exe' : 'upsc';
  const path = join(tmpdir(),'NUT with spaces',name);
  const output = await readNut('my-ups',undefined,{command:path, exec:async (command,args,options) => {
    assert.equal(command,path);
    assert.deepEqual(args,['my-ups@127.0.0.1']);
    assert.equal(options.env.ECOFLOW_RELAY_TOKEN,undefined);
    assert.equal(options.timeout,8000);
    assert.equal(options.windowsHide,true);
    return {stdout:'ups.status: OL',stderr:'upsc diagnostic'};
  }});
  assert.equal(output,'ups.status: OL');
  await assert.rejects(readNut('my-ups',undefined,{exec:async (command) => {
    assert.equal(command,name);
    throw Object.assign(new Error('filepath or secret stderr'),{code:'ENOENT'});
  }}), {message:'upsc_unavailable'});
});

test('normalizes the verified DELTA 3 Max Plus report with grid opt-in held separately', () => {
  const output = 'battery.charge: 98\r\nbattery.runtime: 41700\r\nbattery.voltage: 13.0\r\nups.status: OB DISCHRG';
  assert.deepEqual(nutSample(output,observedAt).metrics,{
    battery_soc_pct:98, battery_voltage_v:13, discharge_remaining_min:695, discharge_remaining_s:41700,
    battery_direction:1, grid_present:null
  });
  assert.equal(nutSample(output,observedAt,true).metrics.grid_present,false);
});

test('relay posts the bounded typed sample, disables redirects and forwards retry hints', async () => {
  const config = nutConfigFromEnv(environment);
  const sample = nutSample('ups.status: OL\nbattery.charge: 78',observedAt);
  await relayNutSample(config,sample,undefined,async (url,opts) => {
    assert.equal(url,'https://power.test/internal/ecoflow/relay');
    assert.equal(opts.method,'POST');
    assert.equal(opts.redirect,'error');
    assert.equal(opts.headers.Authorization,`Bearer ${environment.ECOFLOW_RELAY_TOKEN}`);
    assert.deepEqual(JSON.parse(opts.body),{source_id:'nut-host',samples:[sample]});
    return Response.json({accepted:1});
  });
  await assert.rejects(
    relayNutSample(config,sample,undefined,async () => new Response(null,{status:429,headers:{'Retry-After':'123'}})),
    {message:'relay_http_429',wait:123_000}
  );
  await assert.rejects(
    relayNutSample(config,sample,undefined,async () => Response.json({accepted:0})), /relay_invalid_ack/
  );
});

test('one-time polling reads once and sends exactly one sample with a stable event ID', async () => {
  const config = nutConfigFromEnv(environment);
  let reads = 0;
  const posted = [];
  await pollNut(config,undefined,{
    read:async () => {reads++;return 'ups.status: OB\nbattery.charge: 42';},
    now:() => Date.parse(observedAt),
    send:(cfg, sample, signal) => relayNutSample(cfg,sample,signal,async (_url,options) => {
      posted.push(...JSON.parse(options.body).samples);
      return Response.json({accepted:1});
    })
  });
  assert.equal(reads,1);
  assert.equal(posted.length,1);
  assert.match(posted[0].id,/^[a-f0-9-]{36}$/);
  assert.equal(posted[0].observed_at,observedAt);
  assert.equal(posted[0].metrics.battery_soc_pct,42);
});

test('outage preserves new samples during failed delivery and restart retries original IDs and UTC times', async t => {
  const path = mkdtempSync(join(tmpdir(),'nut-spool-'));
  const config = nutConfigFromEnv({...environment,ECOFLOW_NUT_SPOOL_DIR:path});
  let spool = openSpool(config.spool);
  t.after(() => {spool.close();rmSync(path,{recursive:true,force:true});});
  let time = Date.parse(observedAt);
  const now = () => time;
  const save = soc => captureNut(config,spool,undefined,{read:async () => `battery.charge: ${soc}`,now});
  await save(80);
  let sentBeforeFailure;
  await assert.rejects(sendQueuedNut(config,spool,undefined,{now,send:async (_cfg,samples) => {
    [sentBeforeFailure] = samples;
    time += 60_000;
    await save(79);
    throw new Error('test_disconnected');
  }}),/test_disconnected/);
  assert.equal(spool.usage().rows,2);
  spool.close();
  spool = openSpool(config.spool);
  const all = [];
  assert.equal(await sendQueuedNut(config,spool,undefined,{now,send:async (_cfg,samples) => all.push(...samples)}),2);
  assert.deepEqual(all[0],sentBeforeFailure);
  assert.notEqual(all[1].id,all[0].id);
  assert.deepEqual(all.map(x=>x.observed_at),[observedAt,new Date(time).toISOString()]);
  assert.deepEqual(all.map(x=>x.metrics.battery_soc_pct),[80,79]);
  assert.ok(all.every(item => !Object.hasOwn(item,'spool_scope')));
  assert.equal(spool.usage().rows,0);
});

test('spool limits are explicit, expired packets are dropped, and reused data cannot cross source scope', async t => {
  const config = nutConfigFromEnv(environment);
  const spool = openSpool(':memory:',{rows:1,bytes:1_000_000});
  t.after(() => spool.close());
  const now = () => Date.parse(observedAt);
  const read = async () => 'battery.charge: 45';
  await captureNut(config,spool,undefined,{read,now});
  await assert.rejects(captureNut(config,spool,undefined,{read,now}),/spool_full/);
  const other = nutConfigFromEnv({...environment,ECOFLOW_RELAY_SOURCE_ID:'other-source'});
  const unexpected = async () => assert.fail('unexpected relay POST');
  await assert.rejects(sendQueuedNut(other,spool,undefined,{now,send:unexpected}),/nut_spool_scope_mismatch/);
  assert.equal(spool.usage().rows,1);
  assert.equal(await sendQueuedNut(config,spool,undefined,{
    now:() => now() + 7*86_400_000,send:unexpected
  }),0);
  assert.equal(spool.usage().rows,0);
});

test('NUT isolates clock jumps and individual bad samples, keeps pending measurements through service failures',async t=>{
  const config = nutConfigFromEnv(environment);
  const spool = openSpool(':memory:');
  t.after(()=>spool.close());
  const now = ()=>Date.parse(observedAt);
  for (const [charge,offset] of [[99,3600000],[40,-2000],[41,-1000],[42,0]]) {
    await captureNut(config,spool,undefined,{now:()=>now()+offset,read:async()=> 'battery.charge: '+charge});
  }
  for (const status of [401,429,503]) {
    await assert.rejects(sendQueuedNut(config,spool,undefined,{now,send:async()=>{throw new Error('relay_http_'+status);}}),
      /relay_http_/);
    assert.equal(spool.nextBatch().length,3);
  }
  const accepted=[];
  const send = async (_config,samples)=>{
    if (samples.some(item=>item.metrics.battery_soc_pct === 41)) {
      throw Object.assign(new Error('relay_http_400'),{issue:'invalid_relay_sample'});
    }
    accepted.push(...samples.map(item=>item.metrics.battery_soc_pct));
  };
  assert.equal(await sendQueuedNut(config,spool,undefined,{now,send}),2);
  assert.deepEqual(accepted,[40,42]);
  assert.equal(spool.usage().rows,2);
  assert.equal(spool.nextBatch().length,0);
});
