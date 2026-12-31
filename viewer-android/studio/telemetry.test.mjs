import test from 'node:test';
import assert from 'node:assert/strict';
import {chartGeometry, liveMode, minuteSeries, dayNotice, minutesFromObservation, readingTime, kyivFormatter,
  budgetAction, loadBudget, liquidMode, energyDuration, batteryEnd, restorationMinutes, projectedCharge, displayWatts} from './telemetry.mjs';

test('Card labels fit fractional CDC readings without treating sub-watt output as zero',()=>{
  assert.deepEqual([null,0,0.001,0.75,35,1850.995,2888.495].map(displayWatts),
    ['—','0','0,001','0,75','35','1851','2888']);
});

test('Additional watts are above the measured output and leave one percentage point',()=>{
  // 500 W of load, 75% SOC, 3 h of runtime, 2 h until restoration.
  const estimate=loadBudget(500, 75, 120, 180);
  assert.equal(estimate.short,false);
  assert.equal(Math.round(estimate.remaining),25);
  assert.equal(estimate.delta,245);
  assert.equal(budgetAction(estimate.delta),'Можна додати');
  assert.equal(500+estimate.delta,745);
  assert.ok(estimate.adjusted>=1);
  assert.ok(75*(1-120*(745+1+12)/(180*512))<1);
  assert.equal(projectedCharge(estimate.adjusted),'≈1%');
  assert.equal(projectedCharge(.9),'менше 1%');
});

test('Reserve can require reducing load even when raw runtime is just enough',()=>{
  const exact=loadBudget(488, 50, 120, 120);
  assert.equal(exact.delta,-10);
  assert.equal(budgetAction(exact.delta),'Зменшити на');
  assert.equal(exact.short,false);
  assert.ok(Math.abs(exact.adjusted-1)<1e-9);
  assert.equal(loadBudget(488,50,117.6,120).delta,0);
  assert.equal(budgetAction(0),'Без запасу');
  assert.equal(loadBudget(488,50,127.2,120).deficit,8);
  assert.equal(loadBudget(10,50,120,10).delta,null);
  for(const soc of [0.5,1]) {
    const low=loadBudget(25,soc,1,5);
    assert.equal(low.delta,null);
    assert.equal(low.adjusted,null);
    assert.equal(budgetAction(low.delta),'Резерв 1% недосяжний');
  }
});

test('Output rating and pack capacity bound inconsistent station estimates',()=>{
  const high=loadBudget(3520, 75, 10, 20);
  assert.equal(high.short,false);
  assert.equal(high.delta,-520);
  assert.ok(high.adjusted>1);
  const max=loadBudget(3000, 80, 10, 20);
  assert.equal(max.delta,0);
  assert.equal(budgetAction(max.delta,max.capped),'Ліміт 3000 Вт');
  const spike=loadBudget(1000, 50, 60, 2609);
  assert.ok(spike.delta<0);
  assert.ok(spike.adjusted>=1);
  assert.ok(1000+spike.delta+12<=2048*.49);
  for(const args of [[null,50,120,120],[0,50,120,120],[100,0,120,10],
    [100,50,120,0],[100,50,120,10081],[100,50,null,120],[100,NaN,120,120]]) {
    assert.equal(loadBudget(...args),null);
  }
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

const item={online:true,hid_ok:true,cdc_ok:true,ac_present:false,battery_soc_pct:45,battery_direction:1,
  output_total_w:218,input_total_w:0,observed_at:'2026-12-29T17:18:00Z'};
test('Repeated 0 W input and output stay idle while HID oscillates, with immediate recovery',()=>{
  const raw={...item,battery_soc_pct:98,output_total_w:0,discharge_remaining_min:2609};
  const energy=patch=>({fresh:true,current:{...raw,...patch}});
  for(const battery_direction of [0,0,1,1,0,0,1,0,1,0,0,1]){
    const data=energy({battery_direction});
    assert.equal(liveMode(data,'off').mode,2);
    assert.equal(liveMode(data,'off').load,0);
    assert.equal(batteryEnd(data,'off'),null);
  }
  assert.equal(liveMode(energy({battery_soc_pct:100}),'off').mode,3);
  assert.equal(liveMode(energy({battery_direction:null}),'off').mode,-1);
  assert.equal(batteryEnd(energy({input_total_w:100}),'off'),null);
  assert.equal(liveMode(energy({output_total_w:200}),'off').mode,0);
  assert.ok(batteryEnd(energy({output_total_w:200}),'off'));
  assert.equal(batteryEnd(energy({ac_present:true,output_total_w:200}),'on'),null);
  assert.equal(liveMode(energy({cdc_ok:false}),'off').load,null);
  assert.equal(liveMode(energy({cdc_ok:false}),'off').mode,0);
  assert.equal(liveMode(energy({battery_direction:2,input_total_w:300,ac_present:true}),'on').mode,1);
});

test('Only a confirmed upcoming restoration and measured load can yield spare watts',()=>{
  const event={kind:'on',time:'21:18'};
  const day={state:'off',eta:120,etaClock:'21:18',etaAtMs:Date.parse(item.observed_at)+7200000,
    schedule:true,planMatches:true,events:[event]};
  assert.equal(restorationMinutes(day,item),120);
  for(const patch of [{emergency:true},{saved:true},{waiting:true},{schedule:false},{planMatches:false},
      {events:[]},{eta:0},{state:'on'},{events:[{...event,saved:true}]},{events:[{...event,approximate:true}]},
      {events:[{...event,kind:'off'}]},{events:[{...event,time:'21:19'}]}]){
    assert.equal(restorationMinutes({...day,...patch},item),null);
  }
  for(const patch of [{cdc_ok:false},{ac_present:true},{ac_present:null},{battery_direction:0},
      {input_total_w:10},{input_total_w:null},{output_total_w:0}]){
    assert.equal(restorationMinutes(day,{...item,...patch}),null);
  }
});

test('Battery status never overrides a separate city signal',()=>{
  const mode=liveMode({fresh:true,current:item}, "off");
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
  const end=(observed_at,minutes)=>batteryEnd({fresh:true,current:{...item,observed_at,discharge_remaining_min:minutes}}, 'off');
  assert.deepEqual(end('2026-12-30T08:15:50Z',380),{time:'16:35',angle:248.75});
  assert.deepEqual(end('2026-12-30T20:30:30Z',90),{time:'00:00',angle:0});
  assert.deepEqual(end('2026-03-29T00:30:00Z',60),{time:'04:30',angle:67.5});
  assert.deepEqual(end('2026-10-25T00:30:00Z',60),{time:'03:30',angle:52.5});
  assert.deepEqual(end('2026-12-30T08:15:50Z',1500),{time:'11:15',angle:168.75});
});
test('No battery tick without a current HID discharge estimate',()=>{
  const valid={...item,discharge_remaining_min:255};
  assert.equal(batteryEnd({fresh:false,current:valid}, 'off'),null);
  for(const patch of [{online:false},{hid_ok:false},{battery_direction:0},{battery_direction:2},
      {observed_at:'bad'}, ...[null,0,-1,10081,0.5,'90'].map(discharge_remaining_min=>({discharge_remaining_min}))]){
    assert.equal(batteryEnd({fresh:true,current:{...valid,...patch}}, 'off'),null);
  }
  assert.equal(batteryEnd(null),null);
});

test('An accessory never creates a backup countdown or dial marker on mains',()=>{
  const sample={...item,battery_soc_pct:100,output_total_w:35,discharge_remaining_min:1};
  const current=patch=>({fresh:true,current:{...sample,...patch}});
  for(const [ac_present,state] of [[true,'on'], [true,'off'], [null,'off'], [false,'unknown'], [false,'on']]){
    const energy=current({ac_present});
    assert.equal(liveMode(energy,state).mode,3);
    assert.equal(liveMode(energy,state).load,35);
    assert.equal(batteryEnd(energy,state),null);
  }
  for(const battery_direction of [0,1,0,1]){
    const active=current({ac_present:true,battery_soc_pct:87,battery_direction});
    assert.equal(liveMode(active,'on').mode,4);
    assert.equal(batteryEnd(active,'on'),null);
  }
  assert.equal(liveMode(current({ac_present:true,battery_soc_pct:87,battery_direction:2}), 'on').mode,1);
  assert.equal(liveMode(current({ac_present:true,battery_direction:2}), 'on').mode,3);
  assert.equal(liveMode(current({}), 'off').mode,0);
  assert.equal(batteryEnd(current({}), 'off').time,'19:19');
  assert.equal(liveMode(current({online:false}), 'off').telemetry,false);
  assert.equal(liveMode(current({cdc_ok:false}), 'off').load,null);
});

test('A missing reading cannot imply a private load or a grid match',()=>{
  assert.equal(dayNotice({schedule:true,planMatches:false,state:'on'}),'Поза графіком');
  assert.equal(dayNotice({schedule:true,planMatches:null,state:'unknown'}),'Графік опубліковано');
  assert.equal(dayNotice({emergency:true,planMatches:false}),'Екстрені відключення');
  assert.equal(dayNotice({schedule:true,planMatches:true,events:[{time:'13:00'}]}),'За графіком');
  assert.equal(dayNotice({schedule:true,days:[{status:'NoOutages'}]}),'Без планових відключень');
});

test('The budget uses the observation instant rather than the rounded countdown',()=>{
  const sample={observed_at:'2026-12-30T12:28:00Z'};
  const minutes=minutesFromObservation(Date.parse('2026-12-30T14:00:00Z'),sample);
  assert.equal(minutes,92);
  assert.equal(loadBudget(120,45,minutes,90).short,true);
  assert.equal(minutesFromObservation(null,sample),null);
  assert.equal(minutesFromObservation(Date.parse(sample.observed_at),sample),null);
  assert.equal(minutesFromObservation(Date.now(),{}),null);
});
