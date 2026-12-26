import test from 'node:test';
import assert from 'node:assert/strict';
import {createHmac} from 'node:crypto';
import {createEcoFlowClient,ECOFLOW_EU_ORIGIN,ecoFlowBrokerOptions} from '../src/ecoflow-transport.js';

const accessKey = 'example-access-key';
const secretKey = 'example-private-key';
const now = () => 1778308183516;
const nonce = () => 843293;
const quota = {
  code:0, message:'Success',
  data:{cmsBattSoc:56, powInSumW:15, powGet12vList:{powGet12vItem:[0,10]}, future:{custom_flag:true}},
};

test('all requests are signed read-only calls to the fixed EU origin', async () => {
  const calls = [];
  const client = createEcoFlowClient({
    accessKey, secretKey, now, nonce,
    async fetchImpl(url, options) {
      calls.push({url, options});
      if (url.pathname.endsWith('/device/list')) return Response.json({code:'0',data:[]});
      return Response.json(quota);
    },
  });
  assert.deepEqual(await client.getAllQuota('EXAMPLE123'), quota);
  await client.listDevices();
  await client.getMqttCredentials();
  const expectedPaths = [
    '/iot-open/sign/device/quota/all?sn=EXAMPLE123',
    '/iot-open/sign/device/list', '/iot-open/sign/certification',
  ];
  calls.forEach(({url,options}, index) => {
    assert.equal(url.origin, ECOFLOW_EU_ORIGIN);
    assert.equal(url.pathname + url.search, expectedPaths[index]);
    assert.equal(options.method, 'GET');
    assert.equal(options.redirect, 'error');
    assert.equal(options.body, undefined);
    assert.equal(options.headers.accessKey, accessKey);
    assert.equal(options.headers.timestamp, String(now()));
    assert.equal(options.headers.nonce, String(nonce()));
    const common = 'accessKey=example-access-key&nonce=843293&timestamp=1778308183516';
    const message = index === 0 ? 'sn=EXAMPLE123&' + common : common;
    assert.equal(options.headers.sign, createHmac('sha256', secretKey).update(message).digest('hex'));
    assert.equal(JSON.stringify(options.headers).includes(secretKey), false);
  });
  assert.deepEqual(Object.keys(client), ['getAllQuota','listDevices','getMqttCredentials']);
  assert.throws(() => client.getAllQuota('bad&sn=Injected'), {code:'ecoflow_invalid_serial'});
  assert.equal(calls.length, 3);
});

test('handles rate limiting, malformed and oversized JSON, vendor errors and network failures', async () => {
  const client = response => createEcoFlowClient({accessKey,secretKey,now,nonce,fetchImpl:response});
  const limited = await client(async () =>
    new Response('private upstream note', {status:429,headers:{'Retry-After':'90'}}))
    .getAllQuota('EXAMPLE123').catch(error => error);
  assert.equal(limited.code, 'ecoflow_rate_limited');
  assert.equal(limited.retryAfterMs, 90_000);
  assert.equal(limited.status, 429);
  assert.doesNotMatch(String(limited), /private upstream note/);
  await assert.rejects(client(async () => Response.json({code:'5003',message:'private detail'}))
    .listDevices(), {code:'ecoflow_vendor_error',vendorCode:'5003'});
  await assert.rejects(client(async () => Response.json({code:0,data:'wrong shape'}))
    .listDevices(), {code:'ecoflow_invalid_response'});
  await assert.rejects(client(async () => new Response('X'.repeat(1024 * 1024 + 1)))
    .listDevices(), {code:'ecoflow_invalid_response'});
  await assert.rejects(client(async () => { throw new Error('fake secret'); })
    .listDevices(), /^EcoFlowRequestError: ecoflow_network_error$/);
});

test('accepts broker credentials only for EcoFlow TLS endpoints', () => {
  const fields = {
    url:'mqtt.ecoflow.com', port:'8883', protocol:'mqtts',
    certificateAccount:'account.example', certificatePassword:'example-password',
  };
  assert.deepEqual(ecoFlowBrokerOptions(fields), {
    url:'mqtts://mqtt.ecoflow.com:8883', account:'account.example', password:'example-password',
  });
  assert.equal(ecoFlowBrokerOptions({...fields,url:'mqtt-e.ecoflow.com'}).url, 'mqtts://mqtt-e.ecoflow.com:8883');
  for (const patch of [
    {url:'mqtt.ecoflow.com.attacker.test'}, {url:'api-e.ecoflow.com'}, {protocol:'mqtt'}, {port:1883},
    {certificateAccount:'account#'}, {certificatePassword:''},
  ]) assert.throws(() => ecoFlowBrokerOptions({...fields,...patch}), {code:'ecoflow_invalid_mqtt_credentials'});
});
