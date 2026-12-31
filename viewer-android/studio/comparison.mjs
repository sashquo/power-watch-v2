// Synthetic input taken only from the audited v17 example at 14:30.
// Run this script to reproduce the comparison in the isolated instrumentation APK.
import { writeFile } from 'node:fs/promises';
import { clock } from './telemetry.mjs';

const H = (h, m = 0) => h * 60 + m;
const DATA = {
  off: {
    status: ['Світла', 'немає'],
    label: 'До відновлення за графіком',
    h: 1, m: 30,
    meta: ['Вимкнули о', '13:15', 'минуло', '1 год 15 хв'],
    volts: '0 В', hz: '— Гц',
    events: [
      { kind: 'on', label: 'Відновлення', time: '16:00', sub: 'через 1 год 30 хв' },
      { kind: 'off', label: 'Вимкнення', time: '20:00', sub: 'через 5 год 30 хв' },
    ],
    actual: [[0, H(6), 'on'], [H(6), H(8), 'off'], [H(8), H(13, 15), 'on'], [H(13, 15), H(14, 30), 'off']],
    plan: [[H(14, 30), H(16), 'off'], [H(16), H(20), 'on'], [H(20), H(23), 'off'], [H(23), H(24), 'on']],
    history: [
      { from: '13:15', to: 'зараз', dur: '1 год 15 хв', min: 75, s: 'off' },
      { from: '08:00', to: '13:15', dur: '5 год 15 хв', min: 315, s: 'on' },
      { from: '06:00', to: '08:00', dur: '2 год', min: 120, s: 'off' },
      { from: '00:00', to: '06:00', dur: '6 год', min: 360, s: 'on' },
    ],
  },
};
const NOW = H(14, 30);

 const capacity=2048,efficiency=.9,idle=12,input=1800,maxPower=3000;
 function series(charging,soc,load,now){
  let charge=soc;const rows=[];
  for(let i=0;i<=60&&charge<=100&&charge>=0;i++){
   const watts=!i?(charging?input:load):Math.min(maxPower,Math.round(charging?input*(1+.025*Math.sin(i*.6)-.12*Math.exp(-((i-20)**2)/9)):load*(1+.13*Math.sin(i*.68)-.09*Math.sin(i*.25))+450*Math.exp(-((i-21)**2)/4)+280*Math.exp(-((i-48)**2)/8)));
   rows.unshift({time:clock(now-i),watts,soc:+charge.toFixed(1)});
   charge+=(charging?-watts*efficiency:(watts+idle)/efficiency)*100/(capacity*60);
  }return rows
 }

const end=Date.parse("2026-12-08T12:30:00Z");
const items=series(false,68,420,NOW).map(({watts,soc},i)=>({
  observed_at:new Date(end+(i-60)*60000).toISOString(),
  online:true,hid_ok:true,cdc_ok:true,battery_soc_pct:soc,output_total_w:watts,
  ac_present:false,input_total_w:0,battery_direction:1,discharge_remaining_min:161,battery_temperature_c:32
}));
const model={
  ...DATA.off, state:'off',palette:3,now:NOW,sensorTime:'14:30',scheduleTime:'14:25',
  eta:90,etaClock:'16:00',etaAtMs:end+90*60000,schedule:true,planMatches:true,
  stats:{on:{actual:675,planned:705,diff:-30},off:{actual:195,planned:165,diff:30}},
  changes:[
    {was:"13:00–16:00",now:"13:15–16:00",diff:"−15 хв",kind:"good"},
    {was:"19:00–22:00",now:"20:00–23:00",diff:"зсув +1 год",kind:"shift"}
  ],
  energy:{fresh:true,current:items.at(-1),items}
};
await writeFile(process.argv[2],JSON.stringify(model,null,1)+'\n');
