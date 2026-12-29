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
