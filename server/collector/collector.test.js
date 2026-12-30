import {test} from 'node:test';
import assert from 'node:assert/strict';
import {EventEmitter,once} from 'node:events';
import {mkdtempSync,rmSync} from 'node:fs';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import {Duplex} from 'node:stream';
import {MqttClient} from 'mqtt';
import {configFromEnv,deliverBatch,makeWorkerClient,mqttSession,runCollector,sampleFromPacket} from './collector.js';
import {BATCH_SIZE,openSpool,REQUEST_BYTES,SAMPLE_BYTES} from './spool.js';

const observed = 1778308183516;
const baseEnv = {
  ECOFLOW_ENABLED:'true', POWER_WATCH_ORIGIN:'https://power-watch.example',
  ECOFLOW_SERIAL:'TEST123456', ECOFLOW_INGEST_TOKEN:'fake_123456789_abcdefghijklmnopqrstuvwxyz',
};
const broker = {url:'mqtts://mqtt.ecoflow.com:8883', account:'test-account', password:'fake-broker-secret'};
const credentials = {
  url:'mqtt.ecoflow.com', port:'8883', protocol:'mqtts',
  certificateAccount:broker.account, certificatePassword:broker.password,
};
const workerConfig = configFromEnv(baseEnv);
const topic = '/open/' + broker.account + '/' + workerConfig.serial + '/quota';
const delivered = {params:{cmsBattSoc:78,futureFlag:true}};

function makePacket(data = delivered, extra = {}) {
  return {topic,qos:1,messageId:10,payload:Buffer.from(JSON.stringify(data)), ...extra};
}

function toSample(data = delivered, extra) {
  const result = sampleFromPacket(workerConfig.serial, 'quota', makePacket(data, extra), observed);
  result.sample.spool_scope = workerConfig.spoolScope;
  return result;
}

function createFakeMqtt(events, {drop = false} = {}) {
  const fake = new EventEmitter();
  fake.subscribe = (topics, options, done) => {
    events.push({topics, options});
    done(null, topics.map(topic => ({topic,qos:1})));
    if (drop) queueMicrotask(() => fake.end());
  };
  fake.end = () => fake.emit('close');
  queueMicrotask(() => fake.emit('connect'));
  return fake;
}

test('the collector is off by default and accepts an HTTPS Worker origin only', () => {
  assert.equal(configFromEnv({}), null);
  assert.match(workerConfig.clientId, /^pw-[0-9a-f]{20}$/);
  assert.equal(configFromEnv({...baseEnv,POWER_WATCH_ORIGIN:'https://power-watch.example/'}).clientId, workerConfig.clientId);
  for (const invalid of ['http://power-watch.example','https://x:y@power-watch.example',
    'https://power-watch.example/a','https://power-watch.example?a=1']) {
    assert.throws(() => configFromEnv({...baseEnv,POWER_WATCH_ORIGIN:invalid}), /invalid_worker_origin/);
  }
  assert.throws(() => configFromEnv({...baseEnv,ECOFLOW_INGEST_TOKEN:'short'}), /invalid_collector_credentials/);
});

test('captures partial, unknown, retained and opaque MQTT payloads with provenance', () => {
  const raw = {timestamp:observed-1000,params:{status:0,unknown:[{is_new:true}]}};
  const fromStatus = sampleFromPacket(workerConfig.serial,'status',makePacket(raw,{retain:true}),observed);
  assert.equal(fromStatus.sample.observed_at,new Date(observed-1000).toISOString());
  assert.equal(fromStatus.sample.retained,true);
  assert.deepEqual(fromStatus.sample.payload,raw);
  assert.equal(toSample(raw).sample.observed_at,undefined);
  const older = observed - 8 * 86_400_000;
  const oldStatus = sampleFromPacket(workerConfig.serial,'status',makePacket({timestamp:older}),observed);
  assert.equal(oldStatus.sample.observed_at,new Date(older).toISOString());
  assert.equal(oldStatus.issue,'timestamp_out_of_range');
  const malformedStatus = sampleFromPacket(workerConfig.serial,'status',makePacket({timestamp:String(observed)}),observed);
  assert.equal(malformedStatus.sample.observed_at,undefined);
  assert.equal(malformedStatus.issue,'invalid_status_timestamp');

  const malformed = Buffer.from([0x00, 0x85, 0xff]);
  assert.deepEqual(toSample(undefined,{payload:malformed}).sample.payload,
    {encoding:'base64',data:malformed.toString('base64')});
});

test('durable queue survives reopen, preserves identical distinct frames, and dedupes MQTT DUP only', t => {
  const directory = mkdtempSync(join(tmpdir(),'powerwatch-ecoflow-'));
  const path = join(directory, 'spool.sqlite');
  let spool = openSpool(path);
  t.after(() => {
    spool.close();
    rmSync(directory,{recursive:true,force:true});
  });
  const first = toSample();
  assert.equal(spool.append(first.sample,first.packetInfo),'queued');
  spool.close();

  spool = openSpool(path);
  const resumed = spool.nextBatch();
  assert.equal(JSON.parse(resumed[0].sample_json).id, first.sample.id);
  spool.accept(resumed);
  const replay = toSample(delivered,{dup:true});
  assert.equal(spool.append(replay.sample,replay.packetInfo),'duplicate');
  const subsequent = toSample();
  assert.equal(spool.append(subsequent.sample,subsequent.packetInfo),'queued');
  assert.equal(spool.nextBatch().length,1);
  assert.equal(spool.usage().rows,1);
});

test('batches respect both limits and spool overflow is explicit', t => {
  const spool = openSpool(':memory:', {rows:27,bytes:1_000_000});
  t.after(() => spool.close());
  const add = data => spool.append(toSample(data).sample);
  for (let i=0;i<BATCH_SIZE+1;i++) add({count:i});
  assert.equal(spool.nextBatch().length,BATCH_SIZE);
  spool.accept(spool.nextBatch());
  spool.accept(spool.nextBatch());
  for (let i=0;i<3;i++) add({bytes:'x'.repeat(SAMPLE_BYTES-1024),count:i});
  assert.equal(spool.nextBatch().length,2);
  assert.ok(Buffer.byteLength('{"samples":[' + spool.nextBatch().map(r=>r.sample_json).join(',') + ']}') <= REQUEST_BYTES);
  assert.equal(add({bytes:'X'.repeat(SAMPLE_BYTES)}),'sample_too_large');
  assert.equal(spool.usage().rows,4);
  const outdated = sampleFromPacket(workerConfig.serial,'status',makePacket({timestamp:observed-8*86_400_000}),observed);
  assert.equal(spool.append(outdated.sample,outdated.packetInfo,outdated.issue),'timestamp_out_of_range');
  assert.equal(spool.usage().rows,5);
  assert.equal(spool.nextBatch().length,2);
  const tiny = openSpool(':memory:',{rows:1,bytes:1000});
  t.after(() => tiny.close());
  tiny.append(toSample().sample);
  assert.throws(() => tiny.append(toSample().sample),/spool_full/);
});

test('retries the exact Worker batch after rate limit or invalid acknowledgement', async t => {
  const spool = openSpool(':memory:');
  t.after(() => spool.close());
  const data = toSample().sample;
  spool.append(data);
  const rows = spool.nextBatch();
  const calls = [];
  const worker = makeWorkerClient(workerConfig,async (url,options) => {
    calls.push(options.body);
    assert.equal(url.pathname,'/internal/ecoflow/ingest');
    assert.equal(options.redirect,'error');
    assert.equal(options.headers.authorization,'Bearer ' + workerConfig.token);
    if (calls.length === 1) return Response.json({error:'retry_later'}, {status:429,headers:{'Retry-After':'7'}});
    if (calls.length === 2) return Response.json({accepted:0});
    return Response.json({accepted:1,inserted:0});
  });
  const options = {worker,spool,signal:new AbortController().signal,log(){}};
  await assert.rejects(deliverBatch(options,rows),{status:429,retryAfterMs:7000});
  await assert.rejects(deliverBatch(options,rows),/worker_invalid_ack/);
  assert.equal(spool.usage().rows,1);
  await deliverBatch(options,rows);
  assert.equal(spool.usage().rows,0);
  const {spool_scope,...outgoing} = data;
  assert.deepEqual(calls.map(c=>JSON.parse(c)),Array(3).fill({samples:[outgoing]}));
});

test('official queue refuses changed origins, stations and unscoped records while allowing key rotation', async () => {
  const sample = toSample().sample;
  const send = (config, data) => makeWorkerClient(config, async (_url, options) => {
    calls++;
    assert.equal('spool_scope' in JSON.parse(options.body).samples[0],false);
    return Response.json({accepted:1});
  }).send([{sample_json:JSON.stringify(data)}],new AbortController().signal);
  let calls = 0;
  for (const override of [{POWER_WATCH_ORIGIN:'https://new.example'},{ECOFLOW_SERIAL:'NEWSTATION'}]) {
    const other = configFromEnv({...baseEnv,...override});
    assert.notEqual(workerConfig.spool,other.spool);
    await assert.rejects(send(other,sample),/official_spool_scope_mismatch/);
  }
  await assert.rejects(send(workerConfig,{...sample,spool_scope:undefined}),/official_spool_scope_mismatch/);
  assert.equal(calls,0);
  await send(configFromEnv({...baseEnv,ECOFLOW_INGEST_TOKEN:'r'.repeat(40)}),sample);
  assert.equal(calls,1);
});

test('quarantines a rejected packet and delivers the other packets in its batch',async t => {
  const spool = openSpool(':memory:');
  t.after(() => spool.close());
  spool.append(toSample({value:1}).sample);
  spool.append(toSample({bad_size:true}).sample);
  spool.append(toSample({value:3}).sample);
  const accepted = [];
  const worker = {
    async send(rows) {
      const payloads = rows.map(row => JSON.parse(row.sample_json).payload);
      if (payloads.some(payload => payload.bad_size)) throw Object.assign(new Error(),{status:413});
      accepted.push(...payloads);
    },
  };
  await deliverBatch({worker,spool,signal:new AbortController().signal,log(){},async pause(){}},spool.nextBatch());
  assert.deepEqual(accepted,[{value:1},{value:3}]);
  assert.equal(spool.nextBatch().length,0);
  assert.equal(spool.usage().rows,1);
});

test('subscribes only to the two read-only topics and commits before MQTT acknowledgement', async t => {
  const spool = openSpool(':memory:');
  t.after(() => spool.close());
  const events = [];
  const signal = new AbortController();
  let client;
  const ready = new EventEmitter();
  const connected = once(ready,'subscribed');
  const session = mqttSession({
    config:workerConfig, broker, spool, signal:signal.signal, now:()=>observed,
    log(event) { if (event === 'mqtt_subscribed') ready.emit('subscribed'); },
    connect(url,options) {
      assert.equal(url,broker.url);
      assert.equal(options.rejectUnauthorized,true);
      assert.equal(options.protocolVersion,4);
      assert.equal(options.clean,false);
      client = createFakeMqtt(events);
      return client;
    },
  });
  await connected;
  assert.deepEqual(events,[{topics:[topic,topic.replace(/quota$/,'status')],options:{qos:1}}]);
  client.handleMessage(makePacket(),error => {
    assert.equal(error,undefined);
    assert.equal(spool.usage().rows,1);
  });
  client.handleMessage(makePacket(delivered,{topic:topic.replace(/quota$/,'set')}),error => {
    assert.equal(error,undefined);
    assert.equal(spool.usage().rows,1);
  });
  signal.abort();
  await session;
});

test('actual MQTT client emits a QoS 1 PUBACK after the SQLite commit', {timeout:3000}, async t => {
  const spool = openSpool(':memory:');
  t.after(() => spool.close());
  const abort = new AbortController();
  t.after(() => abort.abort());
  const topicBytes = Buffer.from(topic);
  const payload = Buffer.from('{"cmsBattSoc":70}');
  const packet = Buffer.concat([
    Buffer.from([0x32, topicBytes.length + payload.length + 4, 0, topicBytes.length]),
    topicBytes, Buffer.from([0, 42]), payload,
  ]);
  const sent = [];
  let pending = Buffer.alloc(0);
  const stream = new Duplex({
    read() {},
    write(chunk, _encoding, done) {
      pending = Buffer.concat([pending,chunk]);
      // Every outbound test packet is shorter than 128 bytes.
      while (pending.length >= 2 && pending.length >= 2 + pending[1]) {
        const frame = pending.subarray(0, 2 + pending[1]);
        pending = pending.subarray(frame.length);
        const command = frame[0] >> 4;
        sent.push(command);
        if (command === 1) queueMicrotask(() => stream.push(Buffer.from([0x20,2,0,0])));
        if (command === 8) {
          queueMicrotask(() => {
            stream.push(Buffer.from([0x90, 4, frame[2], frame[3], 1, 1]));
            stream.push(packet);
          });
        }
        if (command === 4) {
          assert.deepEqual(frame, Buffer.from([0x40,2,0,42]));
          assert.deepEqual(JSON.parse(spool.nextBatch()[0].sample_json).payload, {cmsBattSoc:70});
          assert.equal(JSON.parse(spool.nextBatch()[0].sample_json).spool_scope,workerConfig.spoolScope);
          queueMicrotask(() => abort.abort());
        }
      }
      done();
    },
  });
  await mqttSession({
    config:workerConfig, broker, spool, signal:abort.signal, now:()=>observed, log(){},
    connect:(_url, options) => new MqttClient(() => stream, options),
  });
  assert.deepEqual(sent, [1,8,4]);
});

test('refreshes broker credentials and resubscribes after connectivity is lost', async t => {
  const directory = mkdtempSync(join(tmpdir(),'powerwatch-ecoflow-'));
  t.after(() => rmSync(directory,{recursive:true,force:true}));
  const control = new AbortController();
  const subscriptions = [];
  const credentialChecks = [];
  const config = {...workerConfig,spool:join(directory,'spool.sqlite')};
  await runCollector(config, {
    signal:control.signal, now:()=>observed,
    log(event) { if (event === 'mqtt_subscribed' && subscriptions.length === 2) control.abort(); },
    async fetchImpl(url, options) {
      assert.equal(options.method,'GET');
      assert.equal(url.pathname,'/internal/ecoflow/mqtt-credentials');
      credentialChecks.push(url.pathname);
      return Response.json(credentials);
    },
    async wait() { await new Promise(resolve => setImmediate(resolve)); },
    connect: () => createFakeMqtt(subscriptions,{drop:true}),
  });
  assert.equal(credentialChecks.length,2);
  assert.equal(subscriptions.length,2);
});
