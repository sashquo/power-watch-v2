// Only native code applies the installation-specific grid source policy.
export const clock = m => [Math.floor(m/60)%24,m%60].map(n=>String(n).padStart(2,'0')).join(':');

// Older WebView ICU builds know only the previous spelling. An unsupported
// zone must never abort module loading or silently display the phone's zone.
export function kyivFormatter(seconds, Formatter = Intl.DateTimeFormat) {
  const options = {hour:'2-digit',minute:'2-digit',hourCycle:'h23'};
  if (seconds) options.second='2-digit';
  for (const timeZone of ['Europe/Kyiv', 'Europe/Kiev']) {
    try { return new Formatter('uk-UA', {...options,timeZone}); }
    catch (error) { if (!(error instanceof RangeError)) throw error; }
  }
  return {format: () => '—'};
}
const minuteClock = kyivFormatter(false);
const kyivTime = kyivFormatter(true);

// The HID direction can alternate as the station powers its own electronics.
// Only measured zeros count. A missing CDC report is not a zero-watt reading.
function noExternalFlow(sample) {
  return sample?.cdc_ok === true && sample.input_total_w === 0 && sample.output_total_w === 0;
}

// A USB accessory can draw power while mains is present. Use the same
// evidence for the sphere, the duration, the budget and the dial marker.
function onBackup(sample, state) {
  return state === 'off' && sample?.online === true && sample.hid_ok === true &&
    sample.ac_present === false && sample.battery_direction === 1 &&
    Number.isFinite(sample.battery_soc_pct) && !(sample.cdc_ok === true && sample.output_total_w === 0);
}

export function liveMode(energy, state) {
  const sample = energy?.fresh === true && energy.current?.online === true ? energy.current : null;
  const soc = sample?.hid_ok === true ? sample.battery_soc_pct : null;
  const telemetry = Number.isFinite(soc);
  const load = sample?.cdc_ok === true ? sample.output_total_w ?? null : null;
  let mode = -1;
  if (telemetry) {
    if (onBackup(sample, state)) mode = 0;
    else if (soc === 100) mode = 3;
    else if (noExternalFlow(sample) && sample.battery_direction != null) mode = 2;
    else if (sample.battery_direction === 2) mode = 1;
    else if (load > 0 && (sample.battery_direction === 1 ||
        (sample.battery_direction === 0 && sample.ac_present === true))) mode = 4;
    else if (sample.battery_direction === 0) mode = 2;
  }
  return {mode, telemetry, soc, load, sample};
}

// Position the estimate on the same Kyiv civil clock as the schedule. Add
// elapsed minutes before converting to local time so DST changes are respected.
export function batteryEnd(energy, state) {
  const sample = energy?.fresh === true ? energy.current : null;
  if (!onBackup(sample, state)) return null;
  const minutes = sample.discharge_remaining_min;
  const at = Date.parse(sample.observed_at);
  if (!Number.isFinite(at) || !Number.isInteger(minutes) || minutes <= 0 || minutes > 10080) return null;
  const time = minuteClock.format(at + minutes * 60000);
  if (!/^\d\d:\d\d$/.test(time)) return null;
  const [h,m] = time.split(':').map(Number);
  return {time, angle:(60*h+m)/4};
}

export function energyDuration(minutes) {
  if (!Number.isInteger(minutes) || minutes < 0) return '—';
  if (!minutes) return 'менше 1 хв';
  if (minutes < 60) return minutes+' хв';
  return Math.floor(minutes/60)+' год '+String(minutes%60).padStart(2,'0')+' хв';
}

export const liquidMode = mode => mode === 0 || mode === 1 ? mode : 2;
export const maxPower = 3000;

// CDC reports milliwatts. Keep sub-watt readings distinct from a measured
// zero and round larger values only at the final display boundary.
export function displayWatts(value) {
  if (!Number.isFinite(value)) return '—';
  return value > 0 && value < 1
    ? String(Number(value.toFixed(3))).replace('.', ',')
    : String(Math.round(value));
}

// The target is one percentage point of full charge. HID supplies runtime
// at the current load. Do not extrapolate more Wh than this single pack
// can contain when a new load arrives before the runtime has caught up.
export const reservePct = 1;
const nominalWh = 2048;
const overheadW = 12; // v17 model assumption, not a measured accessory load
export function loadBudget(load, soc, minutes, runtime) {
  if (![load, soc, minutes, runtime].every(Number.isFinite) ||
      load <= 0 || soc <= 0 || soc > 100 || minutes <= 0 || runtime <= 0 || runtime > 10080) return null;
  const draw = load + overheadW;
  const wattMinutes = Math.min(runtime * draw, nominalWh * 60 * soc / 100);
  const usable = wattMinutes * (soc - reservePct) / soc;
  const ceiling = Math.min(maxPower, usable / minutes - overheadW);
  // Round additions down and required reductions up. Do not suggest a
  // negative output if even standby would eat into the target reserve.
  const delta = ceiling < 0 ? null : Math.max(-load, Math.floor(ceiling - load));
  const project = watts => Math.max(0, soc * (1 - (watts + overheadW) * minutes / wattMinutes));
  const deficit = Math.max(0, minutes - wattMinutes / draw);
  return {
    short: deficit > 0,
    deficit: Math.ceil(deficit),
    remaining: project(load),
    delta,
    adjusted: delta == null ? null : project(load + delta),
    capped: ceiling === maxPower
  };
}

export function restorationMinutes(day, sample) {
  const next = day?.events?.[0];
  if (day?.state !== 'off' || !day.etaClock || !(day.eta > 0) || day.schedule !== true ||
      day.planMatches !== true || day.saved || day.waiting || day.emergency ||
      next?.kind !== 'on' || next.saved || next.approximate || next.time !== day.etaClock ||
      !onBackup(sample, day.state) || sample.cdc_ok !== true || sample.input_total_w !== 0 ||
      !Number.isFinite(sample.output_total_w) || sample.output_total_w <= 0) return null;
  return minutesFromObservation(day.etaAtMs, sample);
}

// Compare both durations from the same instant, including across midnight
// and clock changes. The visible countdown is rounded and may be newer.
export function minutesFromObservation(etaAtMs, sample) {
  const at = Date.parse(sample?.observed_at);
  if (!Number.isFinite(etaAtMs) || !Number.isFinite(at) || etaAtMs <= at) return null;
  return (etaAtMs - at) / 60000;
}

export function budgetAction(delta, capped = false) {
  if (delta == null) return 'Резерв '+reservePct+'% недосяжний';
  if (delta === 0) return capped ? 'Ліміт '+maxPower+' Вт' : 'Без запасу';
  return delta < 0 ? 'Зменшити на' : 'Можна додати';
}

export function projectedCharge(pct) {
  return pct > 0 && pct < 1 - 1e-9 ? 'менше 1%' : '≈' + Math.round(pct) + '%';
}

// Keep minutes with no reading empty, including failures of just one of the USB interfaces.
export function minuteSeries(items, charging) {
  const rows=new Map();
  for (const item of items) {
    const minute = Math.floor(Date.parse(item.observed_at)/60000);
    if (Number.isFinite(minute)) rows.set(minute,item);
  }
  if (!rows.size) return [];
  // Include both endpoints of the half-hour axis, preserving gaps on it.
  const end = Math.max(...rows.keys()), start = Math.max(end-30, Math.min(...rows.keys()));
  return Array.from({length:end-start+1},(_,i)=>{
    const minute = start+i, item = rows.get(minute);
    return {
      time:minuteClock.format(minute*60000),
      watts:item?.online && item.cdc_ok ? (charging ? item.input_total_w : item.output_total_w) ?? null : null,
      soc:item?.online && item.hid_ok ? item.battery_soc_pct ?? null : null
    };
  });
}

// Split fills as well as lines, keeping the v17 monotone cubic curve within each measured run.
export function chartGeometry(values, battery, maxPower, observedPeak) {
  const valid=values.filter(Number.isFinite), n=values.length-1;
  const max=valid.length?Math.max(...valid):0, min=valid.length?Math.min(...valid):0;
  const step=battery?5:max-min>500?100:50;
  const bottom=Math.max(0,Math.floor((min-0.01)/step)*step);
  const top=Math.min(battery?100:Math.max(maxPower,Math.ceil(max/step)*step),
    Math.max(bottom+step,Math.ceil((max+.01)/step)*step));
  const points=values.map((v,i)=>Number.isFinite(v)?[3+294*i/Math.max(n,1),68-60*(v-bottom)/(top-bottom)]:null);
  const paths=[],areas=[],dots=[];
  for(let i=0;i<=n;i++){
    if(!points[i])continue;
    const [x,y]=points[i];
    if(!points[i-1]){
      paths.push(`M${x} ${y}`);
      if (!points[i+1]) dots.push([x,y]);
    }else{
      const [px,py]=points[i-1],w=(x-px)/3;
      const slope=k=>{
        const a=points[k][1]-(points[k-1]?.[1]??points[k][1]),b=(points[k+1]?.[1]??points[k][1])-points[k][1];
        return a*b>0?2*a*b/(a+b)/3:0;
      };
      paths[paths.length-1]+=` C${px+w} ${py+slope(i-1)} ${x-w} ${y-slope(i)} ${x} ${y}`;
    }
    if(!points[i+1]){
      const line=paths.at(-1);
      areas.push(line+' L'+x+' 76 L'+line.slice(1,line.indexOf(' '))+' 76Z');
    }
  }
  const average=valid.length?Math.round(valid.reduce((a,b)=>a+b)/valid.length):null;
  // Live readings may share a minute. The curve ends at the latest value,
  // while the peak includes higher readings already seen in that window.
  const peak = !battery && Number.isFinite(observedPeak)
    ? Math.max(max, observedPeak) : valid.length ? max : null;
  return {points, line:paths.join(' '), area:areas.join(' '), dots, bottom, top, average, peak};
}

// The dial follows the selected source. Never replace Sensor history with
// station observations or promote the schedule to a measured interval.
export function dayNotice(d) {
  if (d.emergency) return 'Екстрені відключення';
  if (d.waiting) return 'Очікуємо на графік';
  if (d.saved) return 'Збережений графік';
  if (!d.schedule) return d.syncError?'Не вдалося оновити графік':'Очікуємо на графік';
  if (d.planMatches === false) return 'Поза графіком';
  if (d.days?.[0]?.status==='NoOutages') return 'Без планових відключень';
  if (d.planMatches !== true) return 'Графік опубліковано';
  if (d.events?.some(e=>e.time!=='—')) return 'За графіком';
  return 'Без змін за графіком';
}

export function readingTime(sample) {
  const t=Date.parse(sample?.observed_at);
  return Number.isFinite(t)?kyivTime.format(t):'';
}
