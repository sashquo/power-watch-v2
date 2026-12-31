import test from 'node:test';
import assert from 'node:assert/strict';
import {randomUUID} from 'node:crypto';
import relayWorker from '../src/ecoflow-worker.js';
import {TestDB} from './database.js';

const iso = ms => new Date(ms).toISOString();
const usb = (at, metrics, flags = {}) => ({
  observed_at: iso(at), online: true, metrics,
  extra: {usb: {version: 1, hid_ok: true, cdc_ok: true, ...flags}}
});

async function relay(t) {
  const env = {DB: new TestDB(), ADMIN_TOKEN: 'a'.repeat(48), ECOFLOW_ENABLED: 'true',
    ECOFLOW_PROVIDER: 'relay', ECOFLOW_RELAY_TOKEN: 'r'.repeat(48), ECOFLOW_RELAY_SOURCE_ID: 'test-usb'};
  t.after(() => env.DB.db.close());
  async function call(path, credential, body, status = 200) {
    const response = await relayWorker.fetch(new Request('https://local.example' + path, {
      method: body ? 'POST' : 'GET', headers: {Authorization: 'Bearer ' + credential,
        'Content-Type': 'application/json'}, body: JSON.stringify(body)
    }), env);
    assert.equal(response.status, status);
    return response.json();
  }
  const {code} = await call('/v1/admin/pairing-code', env.ADMIN_TOKEN, {}, 201);
  const {token} = await call('/v1/viewer/pair', '', {code, installation_id: randomUUID()}, 201);
  return {
    publish: (...samples) => call('/internal/ecoflow/relay', env.ECOFLOW_RELAY_TOKEN,
      {source_id: env.ECOFLOW_RELAY_SOURCE_ID, samples}),
    read: route => call('/v1/ecoflow/' + route, token)
  };
}

test('USB adapter can discharge on AC, then lose HID without reusing charge, runtime or AC', async t => {
  const {publish, read} = await relay(t);
  const start = Date.now() - 120_000;
  const full = usb(start, {battery_soc_pct: 89, battery_direction: 1, discharge_remaining_min: 240,
    input_total_w: 0, output_total_w: 20}, {battery_present: true, ac_present: true});
  await publish(full);
  const first = await read('telemetry');
  assert.equal(first.state.grid, 'GRID_UNKNOWN'); // Relay has no configured mains mapping.
  assert.equal(first.fields['/extra/usb/ac_present'].value, true);
  assert.equal(first.state.battery, 'BATTERY_DISCHARGING');
  assert.equal(first.state.metrics.discharge_remaining_min, 240);
  assert.equal((await read('autonomy')).estimate.estimate_basis, 'station_reported');

  await publish(usb(start + 60_000, {output_total_w: 13}, {hid_ok: false}));
  const {state, fields} = await read('telemetry');
  assert.equal(state.availability, 'DEVICE_ONLINE');
  assert.equal(state.battery, 'BATTERY_UNKNOWN');
  assert.equal(state.metrics.output_total_w, 13);
  for (const name of ['battery_soc_pct', 'battery_direction', 'discharge_remaining_min', 'input_total_w']) {
    assert.equal(state.metrics[name], null);
    assert.equal(state.quality.metric_times[name], undefined);
    assert.equal(fields['/metrics/' + name], undefined);
  }
  assert.equal(fields['/extra/usb/ac_present'], undefined);
  assert.equal((await read('status')).state.battery, 'BATTERY_UNKNOWN');
  assert.equal((await read('autonomy')).estimate.estimated_minutes, null);
  const {items} = await read('history');
  assert.equal(items[1].fields['/metrics/discharge_remaining_min'], 240);
  assert.equal(items[1].fields['/extra/usb/ac_present'], true);
});

test('HID-only read breaks CDC integration and does not borrow an ETA after a late upload', async t => {
  const {publish, read} = await relay(t);
  const start = Date.now() - 180_000;
  const full = usb(start, {battery_soc_pct: 90, battery_direction: 1, discharge_remaining_min: 120,
    output_total_w: 100, input_total_w: 0}, {ac_present: false});
  const partial = usb(start + 60_000, {battery_soc_pct: 89, battery_direction: 1}, {cdc_ok: false});
  await publish(partial, full);
  const {state} = await read('status');
  assert.equal(state.metrics.battery_soc_pct, 89);
  assert.equal(state.metrics.output_total_w, null);
  assert.equal(state.metrics.discharge_remaining_min, null);
  assert.equal((await read('autonomy')).estimate.estimated_minutes, null);
  await publish(usb(start + 120_000, {output_total_w: 200, input_total_w: 10}));
  const {statistics} = await read('analytics?from=' + iso(start) + '&to=' + iso(start + 150_000));
  assert.equal(statistics.energy_wh, null);
  assert.equal(statistics.load.coverage_seconds, 0);
  assert.equal(statistics.input.coverage_seconds, 0);
  assert.equal(statistics.load.peak_w, 200);
});

test('two USB samples at one instant cannot combine opposite interface reports', async t => {
  const {publish, read} = await relay(t);
  const at = Date.now() - 10_000;
  await publish(usb(at, {battery_soc_pct: 76}, {cdc_ok: false}),
    usb(at, {output_total_w: 42}, {hid_ok: false}));
  const {fields, state: {metrics}} = await read('telemetry');
  const hid = fields['/extra/usb/hid_ok'].value;
  assert.equal(metrics.battery_soc_pct, hid ? 76 : null);
  assert.equal(metrics.output_total_w, hid ? null : 42);
  assert.equal(new Set(Object.values(fields).map(field => field.observation_id)).size, 1);
});

test('USB presence and direction gate reported values without changing the archived observation', async t => {
  const {publish, read} = await relay(t);
  const start = Date.now() - 90_000;
  await publish(usb(start, {battery_soc_pct: 100, battery_direction: 2, charge_remaining_min: 0,
    discharge_remaining_min: 12, discharge_remaining_s: 720, output_total_w: 25}, {cdc_ok: false}));
  const {state} = await read('status');
  assert.equal(state.metrics.charge_remaining_min, 0);
  assert.equal(state.metrics.discharge_remaining_min, null);
  assert.equal(state.metrics.discharge_remaining_s, null);
  assert.equal(state.metrics.output_total_w, null);
  await publish(usb(start + 60_000, {battery_soc_pct: 100, battery_direction: 1,
    discharge_remaining_min: 15, output_total_w: 0}, {battery_present: false, ac_present: true}));
  const {fields, state: latest} = await read('telemetry');
  assert.equal(fields['/extra/usb/ac_present'].value, true);
  assert.equal(latest.metrics.output_total_w, 0);
  assert.equal(latest.metrics.battery_soc_pct, null);
  assert.equal(latest.battery, 'BATTERY_UNKNOWN');
  assert.equal(latest.metrics.discharge_remaining_min, null);
  assert.equal((await read('history')).items[0].fields['/metrics/discharge_remaining_min'], 15);
});
