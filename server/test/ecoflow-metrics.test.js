import test from 'node:test';
import assert from 'node:assert/strict';
import {
  flattenEcoFlowPayload,normalizeEcoFlow,computeEcoFlowAnalytics,computeEcoFlowAutonomy,combineEcoFlowHourlyAnalytics,
  DELTA_3_MAX_NOMINAL_CAPACITY_WH,ECOFLOW_MODEL_EVIDENCE
} from '../src/ecoflow-metrics.js';

const epoch=Date.parse('2026-12-20T12:00:00Z');
const at=minutes=>epoch+minutes*60_000;
const time=minutes=>new Date(at(minutes)).toISOString();
const wiring={acIsGrid:true,mapping:{
  grid_present:{path:'sampleAcFlag',on:[7],off:[8]},
  battery_power_w:{path:'sampleBatteryPower',scale:-1},
  ac_input_voltage_v:{path:'sampleVoltage',scale:0.01}
}};
const sample=(minutes,values,options={})=>normalizeEcoFlow(flattenEcoFlowPayload(values),{
  observedAt:at(minutes),now:at(minutes),...wiring,...options
});

test('raw leaves preserve future shape, dots, slashes, arrays and plain nulls',()=>{
  const payload=JSON.parse('{"powOutSumW":37,"a.b":true,"a":{"b":false},"future/field":[1,{"unknown":7}],"x~y":null,"__proto__":{"other":4},"empty":{}}');
  const fields=flattenEcoFlowPayload(payload);
  assert.equal(fields['/powOutSumW'],37);
  assert.equal(fields['/a.b'],true);
  assert.equal(fields['/a/b'],false);
  assert.deepEqual(fields['/future~1field'],[1,{unknown:7}]);
  assert.equal(fields['/x~0y'],null);
  assert.equal(fields['/__proto__/other'],4);
  assert.deepEqual(fields['/empty'],{});
  assert.equal(Object.getPrototypeOf(fields),null);
});

test('A full station with zero input stays grid unknown unless a verified field explicitly reports ON',()=>{
  const fields={powGetAcIn:0,powInSumW:0,powOutSumW:24,cmsBattSoc:100,cmsChgDsgState:0,
    sampleAcFlag:7,flowInfoAcOut:2,energyBackupEn:true,bypassOutDisable:false};
  const result=sample(0,fields,{acIsGrid:false});
  assert.equal(result.grid,'GRID_UNKNOWN');
  assert.equal(result.battery,'BATTERY_IDLE');
  assert.equal(result.availability,'DEVICE_ONLINE');
  assert.equal(result.metrics.battery_soc_pct,100);
  assert.equal(result.metrics.ac_input_w,0);
  assert.equal(result.metrics.grid_present,null);
  assert.equal(result.metrics.bypass_active,null);
  assert.equal(result.metrics.ac_input_frequency_hz,null);
  const observed=sample(0,fields);
  assert.equal(observed.grid,'GRID_ON');
  assert.equal(observed.metrics.grid_present,true);
  assert.equal(observed.quality.grid_evidence.field,'/sampleAcFlag');
  assert.equal(sample(0,{sampleAcFlag:8}).grid,'GRID_OFF');
  assert.equal(sample(0,{sampleAcFlag:0,powGetAcIn:40}).grid,'GRID_UNKNOWN');
});

test('official DELTA 3 Max forms decode without a hardware-specific undocumented mapping',()=>{
  const rest=sample(0,{
    'powGet12vList.powGet12vItem':[0,2],powGetQcusb2:0,flowInfoAcOut:4,cmsChgRemTime:12927,
    cmsDsgRemTime:437,cmsBattSoc:6,cmsChgDsgState:0
  });
  const mqtt=sample(0,{
    powGet12vList:{powGet12vItem:[0,2]},powGetQcusb2:0,flowInfoAcOut:4,cmsChgRemTime:12927,
    cmsDsgRemTime:437,cmsBattSoc:6,cmsChgDsgState:0
  });
  const snake=sample(0,{
    pow_get_12v_list:{pow_get_12v_item:[0,2]},pow_get_qcusb2:0,flow_info_ac_out:4,
    cms_chg_rem_time:12927,cms_dsg_rem_time:437,cms_batt_soc:6,cms_chg_dsg_state:0
  });
  for (const state of [rest,mqtt,snake]) {
    assert.deepEqual(state.metrics,rest.metrics);
    assert.deepEqual(state.metrics.anderson_output_w,[0,2]);
    assert.equal(state.metrics.usb_a_2_output_w,0);
    assert.equal(state.metrics.ac_output_flow,4);
    assert.equal(state.metrics.charge_remaining_min,null);
    assert.equal(state.metrics.battery_soc_pct,6);
    assert.equal(state.battery,'BATTERY_IDLE');
    assert.equal(state.grid,'GRID_UNKNOWN');
    assert.equal(state.quality.field_mapping_evidence,ECOFLOW_MODEL_EVIDENCE);
  }
  assert.equal(rest.quality.metric_sources.anderson_output_w.field,'/powGet12vList.powGet12vItem');
  assert.equal(mqtt.quality.metric_sources.anderson_output_w.field,'/powGet12vList/powGet12vItem');
});

test('the newest alias and source timestamp wins while an unconfirmed REST grid flag cannot establish mains',()=>{
  const fields={
    '/powOutSumW':{value:120,observed_at:time(0),received_at:time(0),source:'mqtt'},
    '/pow_out_sum_w':{value:180,observed_at:time(1),received_at:time(1),source:'rest'},
    '/sampleAcFlag':{value:8,observed_at:time(1),received_at:time(1),source:'rest'}
  };
  const options={observedAt:at(1),now:at(1),...wiring,trustRestGrid:false};
  const state=normalizeEcoFlow(fields,options);
  assert.equal(state.metrics.output_total_w,180);
  assert.equal(state.grid,'GRID_UNKNOWN');
  assert.equal(normalizeEcoFlow(fields,{...options,trustRestGrid:true}).grid,'GRID_OFF');
});

test('a partial MQTT update cannot refresh unrelated field ages and disconnected status clears live evidence',()=>{
  const fields={
    '/powOutSumW':{value:76,observed_at:time(8),source:'mqtt'},
    '/powGetAcIn':{value:0,observed_at:time(1),source:'rest'},
    '/sampleAcFlag':{value:7,observed_at:time(1),source:'rest'},
    '/sampleVoltage':{value:22900,observed_at:time(8),source:'mqtt'},
    '/cmsBattSoc':{value:81,observed_at:time(9),source:'mqtt'}
  };
  const result=normalizeEcoFlow(fields,{observedAt:at(8),now:at(8),...wiring});
  assert.equal(result.metrics.output_total_w,76);
  assert.equal(result.metrics.ac_input_voltage_v,229);
  assert.equal(result.metrics.ac_input_w,null);
  assert.equal(result.metrics.battery_soc_pct,null);
  assert.equal(result.quality.metric_times.output_total_w,time(8));
  assert.deepEqual(result.quality.metric_sources.output_total_w,{field:'/powOutSumW',source:'mqtt'});
  assert.equal(result.grid,'GRID_UNKNOWN');
  for (const overrides of [{online:false,now:at(8)},{now:at(14)}]) {
    const outdated=normalizeEcoFlow(fields,{observedAt:at(8),...wiring,...overrides});
    assert.equal(outdated.availability,'DEVICE_OFFLINE');
    assert.equal(outdated.grid,'GRID_UNKNOWN');
    assert.equal(outdated.metrics.output_total_w,null);
  }
});

test('invalid and conflicting battery values avoid false classifications and estimates',()=>{
  const fields=sample(0,{cmsBattSoc:110,cmsChgDsgState:2,sampleBatteryPower:-250,
    cmsChgRemTime:65535,powOutSumW:-12,backupReverseSoc:58});
  assert.equal(fields.metrics.battery_soc_pct,null);
  assert.equal(fields.metrics.output_total_w,null);
  assert.equal(fields.metrics.charge_remaining_min,null);
  assert.equal(fields.metrics.backup_reserve_pct,58);
  assert.equal(fields.metrics.battery_power_w,250);
  assert.equal(fields.battery,'BATTERY_UNKNOWN');
  assert.equal(fields.quality.battery_evidence,'conflicting');
});

test('integrates covered segments, reports actual load peak, and does not interpolate offline gaps',()=>{
  const rows=[
    sample(10,{powOutSumW:600,powInSumW:0,sampleBatteryPower:-720,cmsChgDsgState:1,cmsBattSoc:52}),
    sample(0,{powOutSumW:0,powInSumW:600,sampleBatteryPower:120,cmsChgDsgState:2,cmsBattSoc:57}),
    sample(5,{}, {online:false}),
    sample(2,{powOutSumW:600,powInSumW:0,sampleBatteryPower:-120,cmsChgDsgState:1,cmsBattSoc:55}),
    sample(12,{powOutSumW:600,powInSumW:0,sampleBatteryPower:-720,cmsChgDsgState:1,cmsBattSoc:50})
  ];
  const result=computeEcoFlowAnalytics(rows,{from:time(0),to:time(13)});
  assert.equal(result.energy_wh,30);
  assert.equal(result.energy_kwh,0.03);
  assert.equal(result.load.coverage_seconds,240);
  assert.equal(result.load.average_w,450);
  assert.equal(result.load.peak_w,600);
  assert.equal(result.input.energy_wh,10);
  assert.equal(result.discharge.energy_wh,25);
  assert.equal(result.discharge.charge_energy_wh,1);
  assert.equal(result.discharge.average_w,500);
  assert.equal(result.discharge.charge_w,60);
  assert.equal(result.discharge.discharging_seconds,180);
  assert.equal(result.discharge.charging_seconds,60);
  assert.equal(result.discharge.soc_pct_per_hour,60);
});

test('same per-field timestamps carried by MQTT do not manufacture load coverage',()=>{
  const first=sample(0,{powOutSumW:120});
  const second={...first,observed_at:time(2)};
  const third={...first,observed_at:time(4)};
  assert.equal(computeEcoFlowAnalytics([first,second,third]).energy_wh,null);
  const clipped=computeEcoFlowAnalytics([sample(0,{powOutSumW:0}),sample(4,{powOutSumW:240})],{
    from:time(1),to:time(3)
  });
  assert.equal(clipped.energy_wh,4);
  assert.equal(clipped.load.coverage_seconds,120);
  const boundary=[sample(0,{powOutSumW:100}),sample(1,{powOutSumW:300})];
  assert.equal(computeEcoFlowAnalytics(boundary).load.peak_w,300);
  assert.equal(computeEcoFlowAnalytics(boundary,{from:time(0),to:time(1)}).load.peak_w,100);
});

test('outages only use explicit grid evidence and separate restoration from telemetry gaps',()=>{
  const rows=[
    sample(0,{sampleAcFlag:7,powOutSumW:240,cmsBattSoc:65}),
    sample(1,{sampleAcFlag:8,powOutSumW:240,cmsBattSoc:64}),
    sample(4,{sampleAcFlag:8,powOutSumW:240,cmsBattSoc:63}),
    sample(5,{sampleAcFlag:7,powOutSumW:240,cmsBattSoc:63}),
    sample(8,{sampleAcFlag:8,powOutSumW:240,cmsBattSoc:63}),
    sample(9,{}, {online:false}),
    sample(12,{sampleAcFlag:8,powOutSumW:240,cmsBattSoc:61})
  ];
  const result=computeEcoFlowAnalytics(rows,{from:time(0),to:time(13)});
  const [restored,unknown,open]=result.outages;
  assert.equal(restored.start_at,time(1));
  assert.equal(restored.last_off_at,time(4));
  assert.equal(restored.end_at,time(5));
  assert.equal(restored.confirmed_seconds,180);
  assert.equal(restored.energy_wh,12);
  assert.equal(restored.battery_soc_start_pct,64);
  assert.equal(restored.battery_soc_end_pct,63);
  assert.equal(unknown.end_reason,'grid_unknown');
  assert.equal(unknown.end_at,null);
  assert.equal(open.end_reason,'ongoing');
  assert.equal(open.onset_confirmed,false);
});

test('carried status cannot extend measured grid outage and no late unknown state is mistaken for restoration',()=>{
  const first=sample(0,{sampleAcFlag:8,powOutSumW:120});
  const second={...first,observed_at:time(2)};
  const third={...first,observed_at:time(4)};
  const [outage]=computeEcoFlowAnalytics([first,second,third],{from:time(-1),to:time(8)}).outages;
  assert.equal(outage.confirmed_seconds,0);
  assert.equal(outage.last_off_at,time(0));
  assert.equal(outage.end_at,null);
  assert.equal(outage.end_reason,'observation_gap');
});

test('hourly analytics stitch independently corroborated fragments and preserve measured quantities',()=>{
  const rows=[
    sample(56,{sampleAcFlag:7,powOutSumW:120,cmsBattSoc:83,cmsChgDsgState:0}),
    sample(58,{sampleAcFlag:8,powOutSumW:120,cmsBattSoc:82,cmsChgDsgState:1}),
    sample(61,{sampleAcFlag:8,powOutSumW:240,cmsBattSoc:79,cmsChgDsgState:1}),
    sample(63,{sampleAcFlag:8,powOutSumW:240,cmsBattSoc:77,cmsChgDsgState:1}),
    sample(64,{sampleAcFlag:7,powOutSumW:240,cmsBattSoc:77,cmsChgDsgState:2})
  ];
  const hour=from=>({from:time(from),to:time(from+60),statistics:computeEcoFlowAnalytics(rows,
    {from:time(from),to:time(from+60)})});
  const hours=[hour(0),hour(60)];
  const combined=combineEcoFlowHourlyAnalytics(hours,{from:time(0),to:time(180)});
  const direct=computeEcoFlowAnalytics(rows,{from:time(0),to:time(120)});
  assert.equal(combined.samples,direct.samples);
  assert.equal(combined.energy_wh,direct.energy_wh);
  assert.equal(combined.load.average_w,direct.load.average_w);
  assert.equal(combined.load.peak_w,direct.load.peak_w);
  assert.equal(combined.discharge.soc_pct_per_hour,direct.discharge.soc_pct_per_hour);
  assert.deepEqual(combined.outages,direct.outages);
  assert.deepEqual(combined.coverage_hours,{available:2,unavailable:1});
  assert.equal(combined.outages[0].last_off_at,time(63));
  assert.equal(combined.outages[0].confirmed_seconds,300);
});

test('aggregate gaps and uncorroborated hour boundaries cannot join outage fragments',()=>{
  const rows=[
    sample(54,{sampleAcFlag:7,powOutSumW:100}),
    sample(56,{sampleAcFlag:8,powOutSumW:120}),
    sample(60,{}, {online:false}),
    sample(62,{sampleAcFlag:8,powOutSumW:240}),
    sample(64,{sampleAcFlag:8,powOutSumW:240}),
    sample(67,{sampleAcFlag:7,powOutSumW:240})
  ];
  const hour=from=>({from:time(from),to:time(from+60),statistics:computeEcoFlowAnalytics(rows,
    {from:time(from),to:time(from+60)})});
  const combined=combineEcoFlowHourlyAnalytics([hour(0),hour(60),{
    from:time(120),to:time(180),statistics:{status:'sample_limit'}
  }]);
  assert.equal(combined.outages.length,2);
  assert.equal(combined.outages[0].end_reason,'grid_unknown');
  assert.equal(combined.outages[1].end_reason,'grid_restored');
  assert.deepEqual(combined.coverage_hours,{available:2,unavailable:1});
});

test('autonomy and forecast report their bases, reserve and deficit independently',()=>{
  assert.equal(DELTA_3_MAX_NOMINAL_CAPACITY_WH,2048);
  const rows=[sample(0,{sampleAcFlag:8,powOutSumW:350,powInSumW:0,cmsBattSoc:20,
    cmsMinDsgSoc:5,cmsChgDsgState:1,cmsDsgRemTime:50})];
  const result=computeEcoFlowAutonomy(rows,{now:at(0),plannedRestorationAt:time(60)});
  assert.equal(result.estimated_minutes,50);
  assert.equal(result.estimate_basis,'station_reported');
  assert.equal(result.usable_battery_wh,307.2);
  assert.equal(result.projected_soc_pct,5);
  assert.equal(result.margin_minutes,-10);
  assert.equal(result.deficit_minutes,10);
  assert.equal(result.surplus_minutes,0);
  const nominal=computeEcoFlowAutonomy(rows,{now:at(0),plannedRestorationAt:time(20),reservePct:10});
  assert.equal(nominal.estimate_basis,'constant_load_no_input');
  assert.ok(nominal.surplus_minutes>0);
  assert.ok(nominal.projected_soc_pct>10);
  const stale=computeEcoFlowAutonomy(rows,{now:at(7),plannedRestorationAt:time(60)});
  assert.equal(stale.estimated_minutes,null);
  assert.equal(stale.planned_restoration_at,null);
  assert.equal(stale.quality,'telemetry_unavailable');
  const stillHasInput=computeEcoFlowAutonomy([sample(0,{sampleAcFlag:8,powOutSumW:350,powInSumW:20,
    cmsBattSoc:20,cmsChgDsgState:1})],{now:at(0),plannedRestorationAt:time(60)});
  assert.equal(stillHasInput.estimated_minutes,null);
});

test('ETA ages from its own timestamp and cannot follow a changed mode or a load step',()=>{
  const start=sample(0,{cmsBattSoc:60,powOutSumW:100,cmsChgDsgState:1,cmsDsgRemTime:3});
  const current={...start,observed_at:time(2)};
  const charging=sample(1,{cmsBattSoc:60,cmsChgDsgState:2,cmsChgRemTime:4});
  const estimate=rows=>computeEcoFlowAutonomy(rows,{now:at(2)});
  assert.equal(estimate([start,current]).estimated_minutes,1);
  assert.equal(estimate([start,charging,current]).estimated_minutes,null);
  assert.equal(estimate([start,{...current,metrics:{...current.metrics,output_total_w:1100}}]).estimated_minutes,null);
  assert.equal(computeEcoFlowAutonomy([start],{now:at(4)}).estimated_minutes,0);
  assert.equal(estimate([charging,current,{...charging,observed_at:time(2)}]).charging_eta_minutes,null);
});

test('adjacent UTC hours recover a return without bridging an unmeasured minute',()=>{
  for (const restored of [60,61,65]) {
    const rows=[sample(57,{sampleAcFlag:7}),sample(58,{sampleAcFlag:8}),
      sample(59,{sampleAcFlag:8}),sample(restored,{sampleAcFlag:7})];
    const hours=[0,60].map(from=>({from:time(from),to:time(from+60),
      statistics:computeEcoFlowAnalytics(rows,{from:time(from),to:time(from+60)})}));
    const direct=computeEcoFlowAnalytics(rows,{from:time(0),to:time(120)});
    const combined=combineEcoFlowHourlyAnalytics(hours);
    assert.deepEqual(combined.outages,direct.outages);
    assert.equal(combined.outages[0].confirmed_seconds,60);
    assert.equal(combined.outages[0].end_reason,restored<65?'grid_restored':'observation_gap');
  }
});
