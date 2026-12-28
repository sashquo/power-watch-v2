import {test} from 'node:test';
import assert from 'node:assert/strict';
import {Buffer} from 'node:buffer';
import {EventEmitter, once} from 'node:events';
import {configFromEnv, deliverBatch, makeWorkerClient, mqttSession} from './collector.js';
import {relayConfigFromEnv, relaySampleFromPacket} from './relay-provider.js';
import {openSpool, SAMPLE_BYTES} from './spool.js';

const env = {
  ECOFLOW_ENABLED:'true',
  ECOFLOW_COLLECTOR_PROVIDER:'relay',
  POWER_WATCH_ORIGIN:'https://power-watch.example/',
  ECOFLOW_RELAY_MQTT_URL:'mqtts://relay.example:8883',
  ECOFLOW_RELAY_MQTT_TOPIC:'power-watch/site-a/ecoflow',
  ECOFLOW_RELAY_SOURCE_ID:'field-relay',
  ECOFLOW_RELAY_TOKEN:'test_0123456789_abcdefghijklmnopqrstuvwxyz',
};
const config = relayConfigFromEnv(env);
const now = Date.parse('2026-12-28T10:01:00Z');
const reading = {
  observed_at:'2026-12-28T10:00:00Z',
  metrics:{battery_soc_pct:79.5, ac_input_w:0, output_total_w:42, battery_power_w:50},
};

function fromPacket(input = reading, options = {}, id = 'relay_sample_00001') {
  const payload = Buffer.isBuffer(input) ? input : Buffer.from(JSON.stringify(input));
  return relaySampleFromPacket(config, {payload, qos:1, messageId:10, ...options}, now, id);
}

test('relay requires a secure origin, explicit source and exact MQTT topic', () => {
  assert.deepEqual(configFromEnv(env), config);
  assert.equal(configFromEnv({...env,ECOFLOW_ENABLED:'false'}), null);
  assert.throws(() => configFromEnv({...env,ECOFLOW_COLLECTOR_PROVIDER:'typo'}), /invalid_collector_provider/);
  assert.equal(config.provider, 'relay');
  assert.equal(config.worker, 'https://power-watch.example');
  assert.equal(config.sourceId, 'field-relay');
  assert.equal(config.topic, 'power-watch/site-a/ecoflow');
  assert.match(config.clientId, /^pw-[a-f0-9]{20}$/);
  assert.match(config.spool, /ecoflow-relay-spool\.sqlite$/);
  assert.notEqual(relayConfigFromEnv({...env,ECOFLOW_RELAY_MQTT_TOPIC:'power-watch/site-b/ecoflow'}).clientId,
    config.clientId);
  for (const broker of ['mqtt://relay.example', 'mqtts://relay.example/path',
    'mqtts://someone:secret@relay.example', 'mqtts://relay.example?port=443', 'mqtts://relay.example#foo',
    'mqtts://relay.example?', 'mqtts://relay.example#', 'mqtts://:@relay.example', 'mqtts:/relay.example']) {
    assert.throws(() => relayConfigFromEnv({...env,ECOFLOW_RELAY_MQTT_URL:broker}), /invalid_relay_mqtt_url/);
  }
  for (const topic of ['', 'power/+/ecoflow', 'power/#', '$share/group/topic', '$SYS/status', 'a\u0000b']) {
    assert.throws(() => relayConfigFromEnv({...env,ECOFLOW_RELAY_MQTT_TOPIC:topic}), /invalid_relay_topic/);
  }
  assert.throws(() => relayConfigFromEnv({...env,POWER_WATCH_ORIGIN:'https://power-watch.example/api'}), /invalid_worker_origin/);
  assert.throws(() => relayConfigFromEnv({...env,ECOFLOW_RELAY_SOURCE_ID:'site/a'}), /invalid_relay_credentials/);
  assert.throws(() => relayConfigFromEnv({...env,ECOFLOW_RELAY_TOKEN:'short'}), /invalid_relay_credentials/);
  assert.throws(() => relayConfigFromEnv({...env,ECOFLOW_INGEST_TOKEN:env.ECOFLOW_RELAY_TOKEN}), /invalid_relay_credentials/);
});

test('mqtt authentication is optional and held separately from Worker credentials', () => {
  assert.deepEqual(config.broker, {url:'mqtts://relay.example:8883',account:undefined,password:undefined});
  const authenticated = relayConfigFromEnv({
    ...env, ECOFLOW_RELAY_MQTT_USERNAME:'relay-user', ECOFLOW_RELAY_MQTT_PASSWORD:'test-broker-password',
  });
  assert.deepEqual(authenticated.broker, {
    url:'mqtts://relay.example:8883', account:'relay-user', password:'test-broker-password',
  });
  assert.equal(authenticated.token, env.ECOFLOW_RELAY_TOKEN);
  assert.throws(() => relayConfigFromEnv({...env,ECOFLOW_RELAY_MQTT_PASSWORD:'no-user'}), /invalid_relay_credentials/);
});

test('a producer supplies observed time and typed data while the collector adds source and receipt', () => {
  const input = {...reading, extra:{port_1_w:12, password:'redact this'}, online:true, source_id:'different', retained:true,
    received_at:'2026-12-28T10:00:00Z', id:'forged', token:'not telemetry'};
  const {sample, packetInfo, issue} = fromPacket(input);
  assert.equal(issue, undefined);
  assert.deepEqual(sample, {
    id:'relay_sample_00001', channel:'relay', source_id:'field-relay', spool_scope:config.spoolScope,
    received_at:'2026-12-28T10:01:00.000Z', retained:false,
    observed_at:'2026-12-28T10:00:00.000Z', metrics:reading.metrics, extra:{port_1_w:12}, online:true,
  });
  assert.match(packetInfo.digest, /^[a-f0-9]{64}$/);
  assert.equal(fromPacket(reading,{retain:true}).sample.retained, true);
  assert.equal(fromPacket(reading,{qos:0}).packetInfo, undefined);
  assert.equal(fromPacket({...reading, metrics:{}, online:false}).sample.online, false);
});

test('bad packets are quarantined without including arbitrary producer data', () => {
  for (const [input, issue] of [
    [Buffer.from([0xff]), 'invalid_relay_json'],
    [{...reading,observed_at:undefined}, 'invalid_timestamp'],
    [{...reading,observed_at:'2026-12-28T12:00:00+02:00'}, 'invalid_timestamp'],
    [{...reading,observed_at:'2026-02-30T10:00:00Z'}, 'invalid_timestamp'],
    [{...reading,observed_at:'2026-12-20T10:00:00Z'}, 'invalid_timestamp'],
    [{...reading,observed_at:'2026-12-28T10:01:00.001Z'}, 'invalid_timestamp'],
    [{...reading,extra:[]}, 'invalid_relay_sample'],
    [{...reading,online:'false'}, 'invalid_relay_sample'],
    [{...reading,online:false}, 'invalid_relay_sample'],
    [Buffer.alloc(SAMPLE_BYTES + 1), 'sample_too_large'],
  ]) {
    const result = fromPacket(input);
    assert.equal(result.issue, issue);
    assert.equal(result.sample.metrics, undefined);
    assert.equal(result.sample.extra, undefined);
    assert.ok(Number.isInteger(result.sample.payload_bytes));
  }
});

test('relay envelopes use the same durable queue and broker receipt deduplication', t => {
  const spool = openSpool(':memory:');
  t.after(() => spool.close());
  const append = packet => spool.append(packet.sample, packet.packetInfo, packet.issue);
  assert.equal(append(fromPacket()), 'queued');
  assert.equal(append(fromPacket(reading, {dup:true}, 'relay_sample_00002')), 'duplicate');
  assert.equal(append(fromPacket({...reading, observed_at:undefined}, {messageId:11}, 'relay_sample_00003')),
    'invalid_timestamp');
  const batch = spool.nextBatch();
  assert.equal(batch.length, 1);
  assert.equal(JSON.parse(batch[0].sample_json).observed_at, '2026-12-28T10:00:00.000Z');
  spool.accept(batch);
  assert.equal(spool.usage().rows, 1);
});

test('relay subscribes to one topic, drops retained deliveries, and only sends telemetry to the relay endpoint', async t => {
  const spool = openSpool(':memory:');
  t.after(() => spool.close());
  const abort = new AbortController();
  const broker = {...config.broker, account:'test-mqtt-user', password:'test-mqtt-password'};
  const client = new EventEmitter();
  client.end = () => client.emit('close');
  client.publish = () => assert.fail('the collector must never publish to MQTT');
  client.subscribe = (topics, options, done) => {
    assert.deepEqual(topics, [config.topic]);
    assert.deepEqual(options, {qos:1});
    done(null, [{topic:config.topic, qos:1}]);
    client.emit('subscribed');
  };
  const session = mqttSession({
    config, broker, spool, signal:abort.signal, log() {}, now:() => now,
    connect(url, options) {
      assert.equal(url, 'mqtts://relay.example:8883');
      assert.equal(options.rejectUnauthorized, true);
      assert.equal(options.username, broker.account);
      assert.equal(options.password, broker.password);
      return client;
    },
  });
  const subscribed = once(client, 'subscribed');
  client.emit('connect', {sessionPresent:false});
  await subscribed;
  const packet = {
    topic:config.topic, qos:1, messageId:10,
    payload:Buffer.from(JSON.stringify({...reading,online:true,extra:{battery:{temp_c:29}}})),
  };
  for (const ignored of [{...packet, topic:'other/topic'}, {...packet, retain:true}]) {
    client.handleMessage(ignored, error => assert.equal(error, undefined));
  }
  assert.equal(spool.usage().rows, 0);
  client.handleMessage(packet, error => {
    assert.equal(error, undefined);
    assert.equal(spool.usage().rows, 1, 'queue before ACK');
  });
  abort.abort();
  await session;

  const requests = [];
  const worker = makeWorkerClient({...config,broker}, async (url, options) => {
    requests.push({url, options});
    return Response.json({accepted:1});
  });
  assert.deepEqual(await worker.credentials(abort.signal), broker);
  assert.equal(requests.length, 0, 'no Worker certificate request for a relay');
  await deliverBatch({worker, spool, signal:new AbortController().signal, log() {}}, spool.nextBatch());
  assert.equal(spool.usage().rows, 0);
  assert.equal(requests.length, 1);
  assert.equal(requests[0].url.href, 'https://power-watch.example/internal/ecoflow/relay');
  assert.equal(requests[0].options.headers.authorization, 'Bearer ' + config.token);
  const outgoing = JSON.parse(requests[0].options.body);
  assert.deepEqual(outgoing, {source_id:config.sourceId, samples:[{
    id:outgoing.samples[0].id, observed_at:'2026-12-28T10:00:00.000Z',
    metrics:reading.metrics, extra:{battery:{temp_c:29}}, online:true,
  }]});
});

test('packet validation quarantines only the invalid item and leaves a rejected source queued', async t => {
  const spool = openSpool(':memory:');
  t.after(() => spool.close());
  for (const [id, metrics] of [['relay_sample_00001',{battery_soc_pct:50}], ['relay_sample_00002',{battery_soc_pct:90}]]) {
    const frame = fromPacket({...reading,metrics}, {qos:0}, id);
    spool.append(frame.sample, frame.packetInfo, frame.issue);
  }
  const signal = new AbortController().signal;
  const options = {spool, signal, pause:async () => {}, log() {}};
  const unconfigured = makeWorkerClient(config,
    async () => Response.json({error:'invalid_relay_source'}, {status:400}));
  await assert.rejects(deliverBatch({...options,worker:unconfigured}, spool.nextBatch()), {remoteCode:'invalid_relay_source'});
  assert.equal(spool.nextBatch().length, 2);

  const validate = makeWorkerClient(config, async (_url, {body}) => {
    const {samples} = JSON.parse(body);
    if (samples.some(sample => sample.observed_at && sample.metrics.battery_soc_pct === 90)) {
      return Response.json({error:'invalid_relay_sample'}, {status:400});
    }
    return Response.json({accepted:samples.length});
  });
  await deliverBatch({...options,worker:validate}, spool.nextBatch());
  assert.equal(spool.nextBatch().length, 0);
  assert.equal(spool.usage().rows, 1, 'one rejected packet remains quarantined');
});

test('a relay cannot send queued data using a changed source or topic', async t => {
  const spool = openSpool(':memory:');
  t.after(() => spool.close());
  const frame = fromPacket();
  spool.append(frame.sample, frame.packetInfo, frame.issue);
  const signal = new AbortController().signal;
  const other = relayConfigFromEnv({...env,ECOFLOW_RELAY_MQTT_TOPIC:'new/topic'});
  const worker = makeWorkerClient(other, () => assert.fail('foreign rows must never be transmitted'));
  await assert.rejects(deliverBatch({worker,spool,signal,log() {}}, spool.nextBatch()), /relay_spool_scope_mismatch/);
  assert.equal(spool.nextBatch().length, 1);
});
