import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {formatDocument, resolveRef, validate} from '../scripts/openapi.mjs';
import main from '../src/index.js';
import relay from '../src/ecoflow-worker.js';
import {hash} from '../src/security.js';
import {refreshProvider} from '../src/locations.js';
import {recordVersion} from '../src/changes.js';
import {persistEvents} from '../src/ingest.js';
import {TestDB} from './database.js';

const source = readFileSync(new URL('../../docs/openapi.json', import.meta.url), 'utf8').replaceAll('\r\n', '\n');
const spec = JSON.parse(source);

test('canonical OpenAPI document survives normalization and rejects incomplete contracts', () => {
  assert.equal(formatDocument(source), source);
  const extended = structuredClone(spec);
  extended.paths['/future'] = structuredClone(spec.paths['/health']);
  extended.components.schemas.Future = {type:'string'};
  const formatted = formatDocument(JSON.stringify(extended));
  assert.deepEqual(JSON.parse(formatted), extended);
  assert.equal(formatDocument(formatted), formatted);
  assert.throws(() => formatDocument(source.replace('"/health":', '"/health": {}, "\\u002fhealth":')), /Duplicate key/);
  for (const [change, reason] of [
    [s => delete s.paths['/v1/schedule/archive'], /Missing get/],
    [s => delete s.components.schemas.EcoFlowState, /Unresolved reference/],
    [s => delete s.components.schemas.Device.properties.current_state_since, /missing property/],
    [s => delete s.paths['/v1/changes/{id}'].get.parameters, /missing parameter/],
    [s => delete s.paths['/v1/viewer/preferences'].patch.requestBody, /missing JSON body/],
    [s => delete s.paths['/v1/events'].post.responses[413], /missing size limit/],
    [s => delete s.components.securitySchemes.adminBearer, /unknown security/]
  ]) {
    const copy = structuredClone(spec);
    change(copy);
    assert.throws(() => validate(copy), reason);
  }
});

function assertFields(schema, data, location) {
  if (schema.$ref) return assertFields(resolveRef(spec, schema.$ref), data, location);
  for (const child of schema.allOf ?? []) assertFields(child, data, location);
  if (schema.required) {
    for (const key of schema.required) assert.ok(Object.hasOwn(data, key), location + ' missing ' + key);
  }
  if (schema.properties && data) {
    for (const [key, child] of Object.entries(schema.properties)) {
      if (Object.hasOwn(data, key)) assertFields(child, data[key], location + '.' + key);
    }
  }
  if (schema.items && Array.isArray(data)) {
    for (const row of data) assertFields(schema.items, row, location + '[]');
  }
  if (schema.enum) assert.ok(schema.enum.includes(data), location + ' unexpected enum');
  if (Object.hasOwn(schema, 'const')) assert.equal(data, schema.const, location);
}

test('every documented method reaches the local Worker with its declared success and error bodies', async t => {
  const now = Date.parse('2026-10-24T10:00:00Z');
  const iso = (offset = 0) => new Date(now + offset).toISOString();
  t.mock.timers.enable({apis:['Date'], now});
  t.mock.method(globalThis, 'fetch', async url => {
    const {pathname} = new URL(url);
    if (pathname.endsWith('/sign/certification')) return Response.json({code:0, data:{
      url:'mqtt-e.ecoflow.com', port:8883, protocol:'mqtts', certificateAccount:'fixture', certificatePassword:'fixture'
    }});
    if (pathname.includes('/addresses/v2/')) {
      return Response.json(pathname.endsWith('/group') ? {group:99, subgroup:1} : [{id:1,value:'fixture'}]);
    }
    throw Error('Unexpected upstream request');
  });
  const env = {DB:new TestDB(), ADMIN_TOKEN:'a'.repeat(64), DEVICE_TOKEN:'d'.repeat(64),
    YASNO_GROUP:'99.1', YASNO_MAPPING_VERIFIED:'true', SCHEDULE_ARCHIVE_GROUP:'98.1',
    ECOFLOW_ENABLED:'true', ECOFLOW_SERIAL:'TEST1234', ECOFLOW_INGEST_TOKEN:'i'.repeat(40),
    ECOFLOW_ACCESS_KEY:'fixture', ECOFLOW_SECRET_KEY:'fixture'};
  const station = {DB:new TestDB(), ECOFLOW_PROVIDER:'relay', ECOFLOW_ENABLED:'true',
    ECOFLOW_RELAY_SOURCE_ID:'fixture-usb', ECOFLOW_RELAY_TOKEN:'r'.repeat(40), ECOFLOW_LIVE_ENABLED:'true'};
  t.after(() => { env.DB.db.close(); station.DB.db.close(); });
  const seen = new Set();
  let viewer;
  async function api(path, method = 'GET', body, status = 200, token = viewer, headers = {}) {
    const route = path.split('?')[0].replace(/^\/v1\/changes\/.+$/, '/v1/changes/{id}');
    const op = spec.paths[route]?.[method.toLowerCase()];
    const key = method + ' ' + route;
    assert.ok(op, key);
    const request = new Request('https://example.invalid' + path, {
      method, headers:{...(token ? {Authorization:'Bearer ' + token} : {}), 'Content-Type':'application/json', ...headers},
      body:typeof body === 'string' ? body : JSON.stringify(body)
    });
    const toStation = token === station.ECOFLOW_RELAY_TOKEN;
    const res = toStation ? await relay.fetch(request, station) : await main.fetch(request, env);
    assert.equal(res.status, status, key + ' HTTP status');
    const response = op.responses[status];
    assert.ok(response, key + ' undocumented status ' + status);
    if (status === 304) {
      assert.equal(res.body, null);
      assert.ok(res.headers.get('ETag'));
      return;
    }
    const data = await res.json();
    assertFields(response.content['application/json'].schema, data, key);
    if (res.ok) {
      if (body !== undefined) assertFields(op.requestBody.content['application/json'].schema, body, key);
      seen.add(key);
    }
    return data;
  }
  await api('/health');
  for (const [path, methods] of Object.entries(spec.paths)) {
    for (const [method, op] of Object.entries(methods)) {
      if (!op.responses) continue;
      const publicRoute = path === '/health' || path === '/v1/viewer/pair';
      assert.equal((op.security ?? spec.security).length === 0, publicRoute, path);
      if (!publicRoute) await api(path.replace('{id}','fixture'), method.toUpperCase(), undefined, 401, null);
    }
  }
  const code = await api('/v1/admin/pairing-code', 'POST', undefined, 201, env.ADMIN_TOKEN);
  const pair = {code:code.code, installation_id:crypto.randomUUID()};
  viewer = (await api('/v1/viewer/pair', 'POST', pair, 201)).token;
  await api('/v1/viewer/pair', 'POST', pair, 401, null);
  const credentials = {bearer:viewer, deviceBearer:env.DEVICE_TOKEN, adminBearer:env.ADMIN_TOKEN,
    relayBearer:station.ECOFLOW_RELAY_TOKEN, collectorBearer:env.ECOFLOW_INGEST_TOKEN};
  for (const [path, methods] of Object.entries(spec.paths)) {
    for (const [method, op] of Object.entries(methods)) {
      if (!op.requestBody) continue;
      const token = credentials[Object.keys(op.security[0] ?? {})[0]] ?? null;
      await api(path, method.toUpperCase(), ' '.repeat(op.requestBody['x-max-bytes'] + 1), 413, token);
    }
  }
  const event = {event_id:crypto.randomUUID(), device_id:'phone', kind:'startup', state:'POWER_OFF',
    observed_at:iso(-60000), battery_percent:74, plugged:0};
  const batch = {events:[event, {...event, event_id:crypto.randomUUID(), kind:'transition',
    state:'POWER_ON', observed_at:iso(-1000), plugged:1}]};
  await api('/v1/events', 'POST', batch, 401);
  await api('/v1/events', 'POST', batch, 200, env.DEVICE_TOKEN);
  await api('/v1/events', 'POST', {events:[{...event,battery_percent:21}]}, 409, env.DEVICE_TOKEN);
  await api('/v1/events', 'POST', {events:[]}, 422, env.DEVICE_TOKEN);
  await api('/v1/events', 'POST', '{', 400, env.DEVICE_TOKEN);
  assert.equal((await api('/v1/status')).devices[0].current_state_since, iso(-1000));
  const today = '2026-10-24';
  const plan = {date_local:today, status:'ScheduleApplies',
    slots:[{start_utc:iso(3600000),end_utc:iso(7200000)}]};
  await api('/v1/admin/schedule', 'POST', {verified:true,days:[plan]}, 201, env.ADMIN_TOKEN);
  await api('/v1/admin/schedule', 'POST', '{', 422, env.ADMIN_TOKEN);
  await api('/v1/viewer/preferences');
  await api('/v1/viewer/preferences', 'PATCH', {power_on:false,schedule_threshold_minutes:0});
  await api('/v1/viewer/preferences', 'PATCH', {schedule_threshold_minutes:181}, 422);
  await api('/v1/viewer/preferences', 'PATCH', '{', 400);
  await api('/v1/viewer/location');
  for (const body of [{kind:'streets',query:'x'},{kind:'houses',query:'x',street_id:1},
    {kind:'resolve',street_id:1,house_id:1}]) await api('/v1/viewer/address-lookup', 'POST', body);
  await api('/v1/viewer/test-push', 'POST', {}, 503);
  env.FCM_SERVICE_ACCOUNT = '{}'; // No usable credentials. Exercise queueing only.
  await api('/v1/viewer/test-push', 'POST', {}, 409);
  await api('/v1/viewer/push-token', 'POST', {token:'t'.repeat(32),local_reminders:true});
  const queued = await api('/v1/viewer/test-push', 'POST', {}, 202);
  assert.equal(queued.accepted_by_fcm, false);
  await api('/v1/viewer/test-push', 'POST', {}, 429);
  await api('/v1/viewer/push-token', 'DELETE');
  const fixture = {today:{date:today,status:'ScheduleApplies',slots:[{start:1020,end:1080,type:'Definite'}]},
    tomorrow:{date:'2026-10-25',status:'WaitingForSchedule',slots:[]}, updatedOn:iso()};
  await refreshProvider(env, {'99.1':fixture});
  await api('/v1/viewer/location', 'PATCH', {group:'99.1'});
  const suspended = {days:[{date_local:today,status:'EmergencyShutdowns',source:'YASNO'}],slots:[]};
  const id = await recordVersion(env,'99.1',suspended);
  await recordVersion(env,'98.1',suspended);
  env.DB.db.exec("UPDATE schedule_days SET status='EmergencyShutdowns'; DELETE FROM schedule_slots");
  const schedule = await api('/v1/schedule?cached=1');
  assert.equal(schedule.reference_days.length, 1);
  assert.equal(schedule.slots.length, 0);
  await api('/v1/schedule/revisions?limit=1');
  await api('/v1/schedule/archive');
  await api('/v1/schedule/archive?date=' + today);
  await api('/v1/schedule/archive?date=bad', 'GET', undefined, 422);
  await api('/v1/changes');
  await api('/v1/changes/' + id);
  const grouped = await api('/v1/changes/grouped-' + id);
  assert.equal(grouped.change.id, 'grouped-' + id);
  await api('/v1/changes/not-present', 'GET', undefined, 404);
  await api('/v1/schedule/stability?device_id=phone');
  for (const route of ['/v1/timeline','/v1/summary']) {
    await api(route);
    await api(route, 'GET', undefined, 304, viewer, {'If-None-Match':'*'});
  }
  await api('/v1/analytics?from=2026-10-24&to=2026-10-25');
  await api('/v1/analytics', 'GET', undefined, 422);
  await api('/v1/energy');
  env.ECOFLOW_GRID_PRIMARY = 'true';
  await api('/v1/events', 'POST', batch, 410, env.DEVICE_TOKEN);
  await persistEvents([{...event, device_id:'ecoflow-usb', event_id:'ef-usb-fixture', battery_percent:null,
    plugged:null}], env);
  assert.equal((await api('/v1/status')).devices[0].fresh_for_s, 150);
  await api('/v1/events');
  const relayBody = {source_id:station.ECOFLOW_RELAY_SOURCE_ID};
  const sample = {observed_at:iso(), online:true, metrics:{battery_soc_pct:66},
    extra:{usb:{version:1,hid_ok:true,cdc_ok:true,ac_present:true}}};
  await api('/internal/ecoflow/relay', 'POST', {...relayBody,samples:[sample]}, 200, station.ECOFLOW_RELAY_TOKEN);
  await api('/internal/ecoflow/ingest', 'POST', {samples:[{
    serial:env.ECOFLOW_SERIAL,source:'mqtt',channel:'quota',observed_at:iso(),received_at:iso(),
    payload:{params:{cmsBattSoc:50}}
  }]}, 200, env.ECOFLOW_INGEST_TOKEN);
  await api('/internal/ecoflow/mqtt-credentials', 'GET', undefined, 200, env.ECOFLOW_INGEST_TOKEN);
  for (const route of ['status','telemetry','events','history','analytics','autonomy'])
    await api('/v1/ecoflow/' + route);
  Object.assign(env,{ECOFLOW_STUDIO_ENABLED:'true', ECOFLOW_STUDIO_DB:station.DB, ECOFLOW_LIVE_ENABLED:'true'});
  await api('/v1/ecoflow/studio', 'GET', undefined, 403);
  env.ECOFLOW_STUDIO_VIEWER_HASHES = await hash(viewer);
  for (const path of ['','/ac','/live']) await api('/v1/ecoflow/studio' + path);
  await api('/internal/ecoflow/live', 'POST', relayBody, 200, station.ECOFLOW_RELAY_TOKEN);
  await api('/internal/ecoflow/live', 'POST', {...relayBody,sample}, 200, station.ECOFLOW_RELAY_TOKEN);
  await api('/v1/ecoflow/studio/live');
  await api('/v1/viewer/session', 'DELETE');
  await api('/v1/status', 'GET', undefined, 401);
  const expected = Object.entries(spec.paths).flatMap(([path, item]) => Object.keys(item)
    .filter(k => /^(get|post|patch|delete|put|options|head|trace)$/.test(k))
    .map(method => method.toUpperCase() + ' ' + path));
  assert.deepEqual(seen, new Set(expected));
});
