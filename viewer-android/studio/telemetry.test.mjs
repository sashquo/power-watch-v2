import test from 'node:test';
import assert from 'node:assert/strict';
import {chartGeometry, liveMode, minuteSeries, dayNotice, planLabel, readingTime, kyivFormatter,
  budgetAction, loadBudget, liquidMode} from './telemetry.mjs';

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
