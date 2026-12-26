export const simulatedSerial = 'SIMULATEDD3MAX';
export const simulatedGridMapping = {
  grid_present: {path:'simGrid',on:[1],off:[0]}
};

// Real contract paths with synthetic values. simGrid is a test-only stand-in
// for an explicitly configured grid signal and is absent in vendor fixtures.
const base = {
  powInSumW:0, powOutSumW:120, powGetAcIn:0, powGetAcOut:110, powGetPv:0,
  powGet12v:4, powGetTypec1:6, powGetTypec2:0, powGetTypec3:0,
  powGetQcusb1:0, powGetQcusb2:0, powGet12vList:{powGet12vItem:[0,0]},
  cmsBattSoc:82, cmsChgDsgState:0, cmsMinDsgSoc:3, cmsMaxChgSoc:100,
  energyBackupEn:true, backupReverseSoc:15, bypassOutDisable:false,
  flowInfoAcOut:2, flowInfo12v:2, enBeep:true, xboostEn:false
};

export const telemetryScenarios = [
  {name:'normal', minute:0, grid:'GRID_ON', battery:'BATTERY_CHARGING',
    fields:{...base, simGrid:1, powGetAcIn:720, powInSumW:720, cmsChgDsgState:2, cmsChgRemTime:44}},
  {name:'full_zero_input', minute:1, grid:'GRID_ON', battery:'BATTERY_IDLE',
    fields:{simGrid:1, powGetAcIn:0, powInSumW:0, cmsBattSoc:100, cmsChgDsgState:0, cmsChgRemTime:12927}},
  {name:'grid_lost', minute:2, grid:'GRID_OFF', battery:'BATTERY_DISCHARGING',
    fields:{simGrid:0, powGetAcIn:0, powInSumW:0, powOutSumW:120, cmsBattSoc:99,
      cmsChgDsgState:1, cmsDsgRemTime:900}},
  {name:'load_spike', minute:3, grid:'GRID_OFF', battery:'BATTERY_DISCHARGING',
    fields:{simGrid:0, powOutSumW:1200, powGetAcOut:1190, cmsBattSoc:38, cmsDsgRemTime:35}},
  {name:'critical_charge', minute:4, grid:'GRID_OFF', battery:'BATTERY_DISCHARGING',
    fields:{simGrid:0, powOutSumW:900, cmsBattSoc:5, cmsDsgRemTime:2, futureCounter:{value:938}}},
  {name:'grid_restored', minute:5, grid:'GRID_ON', battery:'BATTERY_CHARGING',
    fields:{simGrid:1, powGetAcIn:880, powInSumW:880, powOutSumW:100, cmsBattSoc:6,
      cmsChgDsgState:2, cmsChgRemTime:91}}
];

export const restQuota = {code:'0', message:'Success', data:{
  ...base, powGetAcIn:780, powInSumW:780, cmsChgDsgState:2, cmsChgRemTime:40,
  powGet12vList:undefined, 'powGet12vList.powGet12vItem':[0,0],
  futureApiCounter:[{raw:3, metadata:{version:2}}]
}};

export const restDeviceList = {code:'0', message:'Success', data:[{sn:simulatedSerial, online:1}]};
