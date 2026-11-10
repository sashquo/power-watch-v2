import test from 'node:test';
import assert from 'node:assert/strict';
import { randomUUID } from 'node:crypto';
import handler from '../src/index.js';

import { TestDB as FakeDB } from './database.js';
const TOKEN = 'a'.repeat(40);
function sample({id=randomUUID(),kind='startup',state='POWER_ON', observed= new Date().toISOString()}={}) {
  return {event_id:id,device_id:'pixel3-test',kind,state,observed_at:observed,battery_percent:90,plugged:state==='POWER_ON'?1:0};
}
async function post(db, events, token=TOKEN) {
  const request=new Request('https://example.test/v1/events',{
    method:'POST',headers:{Authorization:`Bearer ${token}`,'Content-Type':'application/json'},body:JSON.stringify({events})
  });
  return handler.fetch(request,{DB:db,DEVICE_TOKEN:TOKEN});
}
async function get(db, path) {
  const request = new Request('https://example.test'+path,{headers:{Authorization:`Bearer ${TOKEN}`}});
  return handler.fetch(request,{DB:db,DEVICE_TOKEN:TOKEN});
}
test('Unauthorized ingest blocked', async () => {
  const response=await post(new FakeDB(),[sample()],'invalid');
  assert.equal(response.status,401);
});
test('Reject contradictory plugged and state', async () => {
  const s=sample(); s.plugged=0;
  const response=await post(new FakeDB(),[s]);
  assert.equal(response.status,422);
});
test('Transition persisted once with event UUID dedup', async () => {
  const db=new FakeDB();
  const startup=sample({kind:'startup',state:'POWER_ON',observed:new Date(Date.now()-1000).toISOString()});
  const transition=sample({kind:'transition',state:'POWER_OFF'});
  assert.equal((await post(db,[startup])).status,200);
  assert.equal((await post(db,[transition])).status,200);
  assert.equal((await post(db,[transition])).status,200);
  assert.equal(db.events.size,2);
  assert.equal(db.notices.size,1);
  const status = await (await get(db,'/v1/status')).json();
  assert.equal(status.devices[0].effective_state,'POWER_OFF');
});
test('Offline old backfill does not appear as LIVE state', async () => {
  const db = new FakeDB();
  const old = sample({kind:'startup',state:'POWER_OFF',observed:new Date(Date.now()-3600_000).toISOString()});
  await post(db,[old]);
  const status = await (await get(db,'/v1/status')).json();
  assert.equal(status.devices[0].effective_state,'UNKNOWN');
});
test('Out-of-order observations do not rewind current state', async () => {
  const db=new FakeDB();
  const fresh=sample({kind:'heartbeat',state:'POWER_ON',observed:new Date(Date.now()-1000).toISOString()});
  const old=sample({kind:'transition',state:'POWER_OFF',observed:new Date(Date.now()-100_000).toISOString()});
  await post(db,[fresh]); await post(db,[old]);
  const status=await (await get(db,'/v1/status')).json();
  assert.equal(status.devices[0].effective_state,'POWER_ON');
});

test('Viewer token can read status but cannot POST sensor events', async () => {
  const db = new FakeDB();
  const env = {DB:db,DEVICE_TOKEN:TOKEN,ENABLE_LEGACY_VIEWER:'true',VIEWER_TOKEN:'viewer-secret-unique'};
  const getResponse = await handler.fetch(new Request('https://example.test/v1/status', {
    headers:{Authorization:'Bearer viewer-secret-unique'}
  }),env);
  assert.equal(getResponse.status,200);
  const postResponse = await handler.fetch(new Request('https://example.test/v1/events',{
    method:'POST',headers:{Authorization:'Bearer viewer-secret-unique','Content-Type':'application/json'},
    body:JSON.stringify({events:[sample()]})
  }),env);
  assert.equal(postResponse.status,401);
});

test('Viewer token equal to sensor token is rejected as viewer-only credential', async () => {
  const env = {DB:new FakeDB(), DEVICE_TOKEN:TOKEN, VIEWER_TOKEN:TOKEN};
  const res = await handler.fetch(new Request('https://example.test/v1/status', {
    headers:{Authorization:'Bearer wrong-token'}
  }),env);
  assert.equal(res.status,401);
});
test('Full 50-event offline batch fits D1 query and parameter limits',async()=>{
  const db=new FakeDB(),events=Array.from({length:50},(_,i)=>sample({kind:i===0?'startup':'heartbeat',observed:new Date(Date.now()-(50-i)*5*60_000).toISOString()}));
  assert.equal((await post(db,events)).status,200);assert.equal(db.events.size,50);assert.ok(db.queries<20,`queries=${db.queries}`);
  assert.equal((await post(db,events)).status,200);assert.equal(db.events.size,50);assert.equal(db.notices.size,0);
});
