import test from 'node:test';
import assert from 'node:assert/strict';
import {deriveTimeline,dayBounds} from '../src/analytics.js';
import {comparePlan} from '../src/comparison.js';
const [start]=dayBounds('2026-10-14'),at=m=>new Date(start+m*60000).toISOString();
const plan={id:'TEST',status:'ScheduleApplies',start_utc:at(60),end_utc:at(120)};
const event=(m,state,kind='heartbeat')=>({event_id:`TEST-${m}`,observed_at:at(m),state,kind});
function data(rows,plans=[plan],end=150){return comparePlan(rows,deriveTimeline(rows,start,start+end*60000,start+end*60000),plans,start+end*60000);}
test('Comparison gives minute deviations only for corroborated boundaries, not receipt times',()=>{
  const rows=[event(50,'POWER_ON'),event(57,'POWER_OFF','transition')];
  for(let m=62;m<111;m+=5)rows.push(event(m,'POWER_OFF'));
  rows.push(event(111,'POWER_ON','transition'),event(116,'POWER_ON'));
  const c=data(rows),w=c.windows[0];assert.equal(w.start_delta_minutes,-3);assert.equal(w.end_delta_minutes,-9);assert.equal(w.duration_delta_minutes,-6);assert.equal(w.measured_minutes,54);assert.equal(w.status,'complete');assert.equal(c.outside_minutes,3);
});
test('Missing observations split an outage and never produce fabricated exact boundaries or duration deltas',()=>{
  const rows=[event(55,'POWER_ON'),event(65,'POWER_OFF','transition'),event(70,'POWER_OFF'),event(105,'POWER_OFF'),event(110,'POWER_OFF'),event(115,'POWER_ON','transition')];
  const c=data(rows),w=c.windows[0];assert.equal(c.episodes.length,2);assert.equal(w.actual_start,null);assert.equal(w.duration_delta_minutes,null);assert.equal(w.measured_minutes,15);assert.equal(w.status,'partial');
});
test('Startup OFF is observed but not an invented outage onset; future plan is pending',()=>{
  const c=data([event(60,'POWER_OFF','startup'),event(65,'POWER_OFF'),event(70,'POWER_ON','transition')]);
  assert.equal(c.windows[0].actual_start,null);assert.equal(c.windows[0].actual_end,at(70));assert.equal(c.windows[0].duration_delta_minutes,null);
  assert.equal(data([],undefined,30).windows[0].status,'pending');
});
test('Nonoverlapping outages are not guessed into the nearest plan; one outage over two plans is ambiguous',()=>{
  const rows=[event(10,'POWER_ON'),event(15,'POWER_OFF','transition'),event(20,'POWER_ON','transition')];
  assert.equal(data(rows).windows[0].actual_start,null);assert.equal(data(rows).outside_minutes,5);
  const series=[event(50,'POWER_ON'),event(55,'POWER_OFF','transition')];for(let m=60;m<=140;m+=5)series.push(event(m,'POWER_OFF'));series.push(event(145,'POWER_ON','transition'));
  const c=data(series,[plan,{...plan,id:'NEXT',start_utc:at(130),end_utc:at(160)}],170);assert.ok(c.windows.every(w=>w.duration_delta_minutes===null));
});
test('Only full known ON coverage can say no outage; empty telemetry never means zero',()=>{
  const rows=[];for(let m=60;m<=120;m+=5)rows.push(event(m,'POWER_ON'));
  assert.equal(data(rows).windows[0].status,'no_outage');assert.equal(data(rows).powered_during_plan_minutes,60);
  assert.equal(data([]).windows[0].status,'unobserved');assert.equal(data([]).windows[0].measured_minutes,null);
});

test('A disputed predecessor or an unobserved grid gap is not an exact boundary',()=>{
  const rows=[event(54,'POWER_ON'),event(54,'POWER_OFF'),event(55,'POWER_OFF','transition'),event(56,'POWER_OFF')];
  const comparison=data(rows);
  assert.equal(comparison.episodes[0].off_at,null);
  const grid=[event(54,'POWER_ON'),event(55,'POWER_OFF','transition'),event(57,'POWER_OFF')].map(e=>({...e,device_id:'ecoflow-usb'}));
  assert.equal(data(grid).episodes.length,0);
});
