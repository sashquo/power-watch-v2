import test from 'node:test';
import assert from 'node:assert/strict';
import {randomUUID} from 'node:crypto';
import handler from '../src/index.js';
import {hash} from '../src/security.js';
import {TestDB} from './database.js';

const start=Date.parse('2026-12-31T06:13:00+02:00');
const sessionToken='s'.repeat(64);
function publication() {
  const today=Date.parse('2026-12-31T00:00:00+02:00')/1000;
  const hours=Object.fromEntries(Array.from({length:24},(_,i)=>[i+1,'yes']));
  Object.assign(hours,{1:'no',2:'first',8:'no',9:'no',18:'second',19:'no'});
  const fact={today,update:'31.12.2026 06:01',data:{[today]:{'GPV1.1':hours}}};
  return Response.json({success:true,result:'DisconSchedule.showTableFact=true; DisconSchedule.fact='+JSON.stringify(fact)});
}
async function setup(t,group=null) {
  t.mock.timers.enable({apis:['Date'],now:start});
  t.mock.method(globalThis,'fetch',async()=>new Response(null,{status:503}));
  const env={DB:new TestDB(),DEVICE_TOKEN:'d'.repeat(64),ENABLE_LEGACY_VIEWER:'true',VIEWER_TOKEN:'v'.repeat(64),
    YASNO_MAPPING_VERIFIED:'true',YASNO_REGION_ID:'25',YASNO_DSO_ID:'902',YASNO_GROUP:'1.1',
    SCHEDULE_PROVIDER:'DTEK',SCHEDULE_BROWSER:{quickAction:t.mock.fn(async()=>publication())}};
  await env.DB.prepare('INSERT INTO viewer_sessions(session_hash,installation_id,created_at,expires_at,schedule_group) VALUES(?,?,?,?,?)')
    .bind(await hash(sessionToken),randomUUID(),new Date().toISOString(),new Date(start+86400000).toISOString(),group).run();
  return env;
}
const request=(env,{token=sessionToken,manual=true,cached=false}={})=>{
  const headers={Authorization:'Bearer '+token};
  if(manual)headers['X-Power-Watch-Refresh']='manual';
  return handler.fetch(new Request('https://example.test/v1/schedule'+(cached?'?cached=1':''),{headers}),env);
};
async function read(env,options) {
  const response=await request(env,options);
  assert.equal(response.status,200);
  return response.json();
}

test('Only active sessions can request a manual check. A cache-only read never initiates one',async t=>{
  const env=await setup(t);
  for(const token of [env.DEVICE_TOKEN,env.VIEWER_TOKEN])assert.equal((await request(env,{token})).status,403);
  assert.equal((await request(env,{token:'invalid'})).status,401);
  const cached=await read(env,{cached:true});
  assert.equal(cached.state,'UNAVAILABLE');
  assert.equal('refresh' in cached,false);
  env.YASNO_MAPPING_VERIFIED='false';
  assert.deepEqual((await read(env)).refresh,{outcome:'disabled',retry_after_s:0});
  env.YASNO_MAPPING_VERIFIED='true';
  await env.DB.prepare('UPDATE viewer_sessions SET revoked_at=?').bind(new Date().toISOString()).run();
  assert.equal((await request(env)).status,401);
  assert.equal(env.SCHEDULE_BROWSER.quickAction.mock.callCount(),0);
  assert.equal(await env.DB.prepare('SELECT * FROM provider_refresh_lock').first(),null);
});

test('A tap uses the shared five-minute lease even inside the ordinary twenty-minute TTL',async t=>{
  const env=await setup(t);
  await handler.scheduled({},env);
  const initial=await read(env,{manual:false});
  assert.equal('refresh' in initial,false);
  t.mock.timers.setTime(start+299001);
  assert.deepEqual((await read(env)).refresh,{outcome:'recent',retry_after_s:1});
  t.mock.timers.setTime(start+300000);
  assert.equal((await read(env,{manual:false})).fetched_at,initial.fetched_at);
  const checked=await read(env);
  assert.deepEqual(checked.refresh,{outcome:'checked',retry_after_s:300});
  assert.equal(checked.fetched_at,new Date().toISOString());
  assert.equal(checked.state,'FRESH');
  assert.equal(checked.slots.length,3);
  assert.deepEqual((await read(env)).refresh,{outcome:'recent',retry_after_s:300});
  t.mock.timers.setTime(start+24*60000);
  await handler.scheduled({},env);
  assert.equal(env.SCHEDULE_BROWSER.quickAction.mock.callCount(),2);
  assert.equal((await env.DB.prepare('SELECT count(*) n FROM schedule_revisions').first()).n,1);
});

test('Concurrent taps, cron and ordinary reads share one in-flight upstream check',async t=>{
  const env=await setup(t);
  const entered=Promise.withResolvers(),release=Promise.withResolvers();
  env.SCHEDULE_BROWSER.quickAction.mock.mockImplementationOnce(async()=>{
    entered.resolve();
    await release.promise;
    return publication();
  });
  const first=read(env);
  await entered.promise;
  try {
    const [second,automatic]=await Promise.all([read(env),read(env,{manual:false}),handler.scheduled({},env)]);
    assert.deepEqual(second.refresh,{outcome:'recent',retry_after_s:300});
    assert.equal(second.state,'UNAVAILABLE');
    assert.equal('refresh' in automatic,false);
    assert.equal(env.SCHEDULE_BROWSER.quickAction.mock.callCount(),1);
  } finally { release.resolve(); }
  assert.equal((await first).refresh.outcome,'checked');
});

test('Failed check retains saved hours and remains failed in cooldown, then recovers',async t=>{
  const env=await setup(t);
  const initial=await read(env);
  env.SCHEDULE_BROWSER.quickAction.mock.mockImplementationOnce(async()=>new Response(null,{status:429}));
  t.mock.timers.setTime(start+300000);
  const stale=await read(env);
  assert.deepEqual(stale.refresh,{outcome:'failed',retry_after_s:300});
  assert.equal(stale.state,'STALE');
  assert.equal(stale.source_error,'provider_unavailable');
  assert.equal(stale.fetched_at,initial.fetched_at);
  assert.deepEqual(stale.slots,initial.slots);
  t.mock.timers.setTime(start+480000);
  assert.deepEqual((await read(env)).refresh,{outcome:'failed',retry_after_s:120});
  t.mock.timers.setTime(start+600000);
  const recovered=await read(env);
  assert.equal(recovered.refresh.outcome,'checked');
  assert.equal(recovered.state,'FRESH');
  assert.equal(recovered.source_error,null);
  assert.equal(env.SCHEDULE_BROWSER.quickAction.mock.callCount(),3);
});

test('A successful check for the primary group cannot confirm an absent selected group',async t=>{
  const env=await setup(t,'2.1');
  const scoped=await read(env);
  assert.equal(scoped.state,'UNAVAILABLE');
  assert.equal(scoped.group,'2.1');
  assert.deepEqual(scoped.refresh,{outcome:'failed',retry_after_s:300});
  assert.deepEqual((await read(env)).refresh,scoped.refresh);
  assert.equal((await read(env,{token:env.DEVICE_TOKEN,manual:false,cached:true})).state,'FRESH');
});

test('Manual fallback replaces an emergency notice with today’s hours while tomorrow is pending',async t=>{
  const env=await setup(t);
  env.SCHEDULE_BROWSER.quickAction.mock.mockImplementation(async()=>new Response(null,{status:422}));
  const day={date:'2026-12-31T00:00:00+02:00',status:'EmergencyShutdowns',slots:[]};
  const next={...day,date:'2027-01-01T00:00:00+02:00'};
  const bulletin={today:day,tomorrow:next,updatedOn:'2026-12-28T06:00:00Z'};
  globalThis.fetch.mock.mockImplementation(async()=>Response.json({'1.1':bulletin}));
  const first=await read(env,{manual:false});
  assert.equal(first.days[0].status,'EmergencyShutdowns');
  assert.equal(first.slots.length,0);
  t.mock.timers.setTime(start+310000);
  day.status='ScheduleApplies';
  day.slots=[{start:0,end:390,type:'NotPlanned'},{start:390,end:750,type:'Definite'},
    {start:750,end:1440,type:'NotPlanned'}];
  next.status='WaitingForSchedule';
  next.slots=[{start:0,end:1440,type:'NotPlanned'}];
  bulletin.updatedOn=new Date().toISOString();
  const actual=await read(env);
  assert.equal(actual.refresh.outcome,'checked');
  assert.equal(actual.state,'FRESH');
  assert.equal(actual.source_error,null);
  assert.deepEqual(actual.days.map(d=>d.status),['ScheduleApplies','WaitingForSchedule']);
  assert.deepEqual(actual.slots.map(s=>s.date_local),['2026-12-31']);
  const saved=await read(env,{manual:false,cached:true});
  assert.deepEqual(saved.slots,actual.slots);
  assert.equal('refresh' in saved,false);
  assert.notEqual(saved.fetched_at,first.fetched_at);
  assert.equal(globalThis.fetch.mock.callCount(),2);
});

test('Failure before any plan exists must not imply that the provider was checked successfully',async t=>{
  const env=await setup(t);
  env.SCHEDULE_BROWSER.quickAction.mock.mockImplementationOnce(async()=>new Response(null,{status:429}));
  const failed=await read(env);
  assert.equal(failed.state,'UNAVAILABLE');
  assert.deepEqual(failed.refresh,{outcome:'failed',retry_after_s:300});
  t.mock.timers.setTime(start+120000);
  const retry=await read(env);
  assert.equal(retry.state,'UNAVAILABLE');
  assert.deepEqual(retry.refresh,{outcome:'recent',retry_after_s:180});
  assert.equal(await env.DB.prepare('SELECT * FROM schedule_meta').first(),null);
  assert.equal(await env.DB.prepare('SELECT * FROM provider_checks').first(),null);
  t.mock.timers.setTime(start+300000);
  assert.equal((await read(env)).refresh.outcome,'checked');
});
