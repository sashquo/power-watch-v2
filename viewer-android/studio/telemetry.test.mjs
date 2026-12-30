import test from 'node:test';
import assert from 'node:assert/strict';
import {chartGeometry, liveMode, minuteSeries, dayNotice, planLabel, readingTime, kyivFormatter,
  budgetAction, loadBudget, liquidMode, energyDuration, batteryEnd} from './telemetry.mjs';

test('Budget recommendations follow the capped wattage even with time to spare',()=>{
  const high=loadBudget(3520, 75, 120, 180);
  assert.equal(high.short,false);
  assert.equal(high.delta,-520);
  assert.equal(budgetAction(high.delta),'Зменшити на');
  assert.equal(Math.round(high.remaining),25);
  const lower=loadBudget(500, 75, 120, 180);
  assert.equal(lower.delta,256);
  assert.equal(budgetAction(lower.delta),'Можна додати');
  assert.equal(budgetAction(loadBudget(3000, 80, 60, 75).delta),'Без запасу');
  assert.equal(budgetAction(loadBudget(0, 50, 120, 10).delta),'Навіть без навантаження не вистачить');
  assert.equal(loadBudget(null, 50, 120, 120),null);
  assert.equal(loadBudget(100, 50, 120, 0),null);
  assert.equal(loadBudget(100, 50, null, 120),null);
});

test('A missing direction uses neutral water, never animated discharge',()=>{
  assert.deepEqual([-1,0,1,2,3].map(liquidMode),[2,0,1,2,2]);
});

test('Legacy WebView ICU does not abort the renderer or fall back to the device time zone',()=>{
  const requested = [];
  function Legacy(locale, options) {
    requested.push(options.timeZone);
    if (options.timeZone !== 'Europe/Kiev') throw new RangeError();
    return new Intl.DateTimeFormat(locale, options);
  }
  const utc=Date.parse('2026-07-21T21:12:53Z');
  assert.equal(kyivFormatter(true,Legacy).format(utc),'00:12:53');
  assert.deepEqual(requested,['Europe/Kyiv','Europe/Kiev']);
  assert.equal(kyivFormatter(false,Legacy).format(utc),'00:12');
  function Unsupported() { throw new RangeError(); }
  assert.equal(kyivFormatter(true,Unsupported).format(utc),'—');
});

const item={online:true,hid_ok:true,cdc_ok:true,battery_soc_pct:45,battery_direction:1,
  output_total_w:218,input_total_w:0,observed_at:'2026-12-29T17:18:00Z'};
test('Battery status never overrides a separate city signal',()=>{
  const mode=liveMode({fresh:true,current:item});
  assert.equal(mode.mode,0);
  assert.equal(mode.soc,45);
  assert.equal(mode.load,218);
  assert.equal('state' in mode,false);
  assert.equal(liveMode({fresh:true,current:{...item,battery_direction:null}}).mode,-1);
  assert.equal(liveMode({fresh:true,current:{...item,battery_soc_pct:100,battery_direction:0}}).mode,3);
});
test('Expired and absent data never fall back to the ZIP examples',()=>{
  for(const sample of [null,{}, {fresh:false,current:item},{fresh:true,current:null}]){
    const view=liveMode(sample);
    assert.equal(view.telemetry,false);
    assert.equal(view.load,null);
  }
});
test('A skipped minute and CDC failure split the watts curve without hiding available SOC',()=>{
  const rows=minuteSeries([item,{...item,observed_at:'2026-12-29T17:20:01Z',cdc_ok:false},
    {...item,observed_at:'2026-12-29T17:21:01Z'}],false);
  assert.deepEqual(rows.map(r=>r.watts),[218,null,null,218]);
  assert.deepEqual(rows.map(r=>r.soc),[45,null,45,45]);
  assert.equal(rows[0].time,'19:18');
  const chart=chartGeometry(rows.map(r=>r.watts),false,3000);
  assert.equal(chart.average,218);
  assert.equal(chart.dots.length,2);
  assert.ok(!chart.line.includes('C'));
  assert.equal(chart.area.match(/Z/g).length,2);
});
test('0 W, missing values, over-range and full charge have finite coordinates',()=>{
  for(const values of [[null,null],[0,0],[3000,3520],[100,100],[99,null,100]]) {
    const chart=chartGeometry(values,values[0]>=99 && values[0]<=100,3000);
    assert.ok(chart.top>chart.bottom);
    assert.doesNotMatch(chart.area,/NaN|Infinity/);
    assert.ok(chart.points.every(p=>p==null||p[1]>=0&&p[1]<=76));
  }
  assert.equal(chartGeometry([0,0],false,3000).average,0);
  assert.equal(chartGeometry([null,null],false,3000).peak,null);
});
test('Input is used only for the charging chart, including exact zero',()=>{
  assert.equal(minuteSeries([item],true)[0].watts,0);
  assert.equal(liveMode({fresh:true,current:{...item,battery_direction:2}}).mode,1);
});

test('Emergency bulletin, missing schedule and zero outages are distinct',()=>{
  assert.equal(dayNotice({emergency:true,saved:true}),'Екстрені відключення');
  assert.equal(dayNotice({waiting:true}),'Очікуємо на графік');
  assert.equal(dayNotice({schedule:false}),'Очікуємо на графік');
  assert.equal(dayNotice({schedule:false,syncError:true}),'Не вдалося оновити графік');
  assert.equal(planLabel({status:'NoOutages'}),'Без відключень');
  assert.equal(planLabel({status:'EmergencyShutdowns'}),'Екстрені відключення');
  assert.equal(planLabel({status:'WaitingForSchedule'}),'Ще не опубліковано');
  assert.equal(planLabel({status:'UNKNOWN'}),'Ще не опубліковано');
});
test('Reading time is the USB observation in Kyiv with seconds, not render time',()=>{
  assert.equal(readingTime({...item,observed_at:'2026-12-30T22:15:34Z'}),'00:15:34');
  assert.equal(readingTime(null),'');
});
test('Fast sample updates just the latest minute, including zero at idle',()=>{
  const newest={...item,battery_soc_pct:100,battery_direction:0,output_total_w:0,observed_at:'2026-12-29T17:18:57Z'};
  const live=liveMode({fresh:true,current:newest});
  assert.equal(live.mode,3);
  assert.equal(live.load,0);
  assert.deepEqual(minuteSeries([item,newest],false).map(x=>x.watts),[0]);
});

test('Half-hour axis, average and peak exclude the older half of the API series',()=>{
  const end = Date.parse('2026-12-30T22:15:00Z');
  const samples = Array.from({length:61}, (_,i)=>({
    ...item, observed_at:new Date(end-(60-i)*60000).toISOString(),
    input_total_w:i<30?1200:0, output_total_w:i<30?900:i===30?240:116,
  }));
  const rows = minuteSeries(samples, false);
  assert.equal(rows.length,31);
  assert.equal(rows[0].time,'23:45');
  assert.equal(rows[15].time,'00:00');
  assert.equal(rows.at(-1).time,'00:15');
  const chart = chartGeometry(rows.map(row=>row.watts),false,3000);
  assert.equal(chart.peak,240);
  assert.equal(chart.average,120);
  assert.equal(chartGeometry(minuteSeries(samples,true).map(row=>row.watts),false,3000).peak,0);
  assert.equal(minuteSeries([samples[0],samples[60]],false)[0].watts,null);
});

test('Energy durations always include the measured minutes, including whole hours',()=>{
  for(const [value,label] of [[null,'—'],[0,'менше 1 хв'],[7,'7 хв'],[360,'6 год 00 хв'],
      [364,'6 год 04 хв'],[380,'6 год 20 хв'],[719,'11 год 59 хв'],[10080,'168 год 00 хв']]){
    assert.equal(energyDuration(value),label);
  }
});

test('Previously seen live peak survives a lower last point without changing the curve or mean',()=>{
  const chart=chartGeometry([228,218],false,3000,233);
  assert.equal(chart.peak,233);
  assert.equal(chart.average,223);
  assert.deepEqual(chart.points,chartGeometry([228,218],false,3000).points);
  assert.equal(chartGeometry([260,218],false,3000,233).peak,260);
  assert.equal(chartGeometry([71,70],true,3000,233).peak,71);
  assert.equal(chartGeometry([null,null],false,3000,null).peak,null);
});

test('Battery tick follows the observation in Kyiv across midnight and clock changes',()=>{
  const end=(observed_at,minutes)=>batteryEnd({fresh:true,current:{...item,observed_at,discharge_remaining_min:minutes}});
  assert.deepEqual(end('2026-12-30T08:15:50Z',380),{time:'16:35',angle:248.75});
  assert.deepEqual(end('2026-12-30T20:30:30Z',90),{time:'00:00',angle:0});
  assert.deepEqual(end('2026-03-29T00:30:00Z',60),{time:'04:30',angle:67.5});
  assert.deepEqual(end('2026-10-25T00:30:00Z',60),{time:'03:30',angle:52.5});
  assert.deepEqual(end('2026-12-30T08:15:50Z',1500),{time:'11:15',angle:168.75});
});
test('No battery tick without a current HID discharge estimate',()=>{
  const valid={...item,discharge_remaining_min:255};
  assert.equal(batteryEnd({fresh:false,current:valid}),null);
  for(const patch of [{online:false},{hid_ok:false},{battery_direction:0},{battery_direction:2},
      {observed_at:'bad'}, ...[null,0,-1,10081,0.5,'90'].map(discharge_remaining_min=>({discharge_remaining_min}))]){
    assert.equal(batteryEnd({fresh:true,current:{...valid,...patch}}),null);
  }
  assert.equal(batteryEnd(null),null);
});
