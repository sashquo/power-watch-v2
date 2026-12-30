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

export function liveMode(energy) {
  const sample = energy?.fresh === true ? energy.current : null;
  const soc = sample?.battery_soc_pct;
  const telemetry = Number.isFinite(soc);
  const mode = !telemetry ? -1 : sample.battery_direction === 1 ? 0 :
    sample.battery_direction === 2 ? 1 : sample.battery_direction === 0 ? (soc===100 ? 3 : 2) : -1;
  return {mode, telemetry, soc, load:sample?.output_total_w ?? null, sample};
}

// Position the estimate on the same Kyiv civil clock as the schedule. Add
// elapsed minutes before converting to local time so DST changes are respected.
export function batteryEnd(energy) {
  const sample = energy?.fresh === true ? energy.current : null;
  if (!sample?.online || !sample.hid_ok || sample.battery_direction !== 1) return null;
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

// The v17 estimate assumes a constant load and 12 W of station overhead.
// Above the design limit the estimate must never suggest adding power.
export function loadBudget(load, soc, minutes, runtime) {
  if (![load, soc, minutes, runtime].every(Number.isFinite) ||
      load < 0 || soc < 0 || soc > 100 || minutes <= 0 || runtime <= 0) return null;
  const idle = 12;
  const limit = Math.min(maxPower, Math.floor(runtime * (load + idle) / minutes - idle));
  return {
    short: minutes > runtime,
    remaining: Math.max(0, Math.min(soc, soc * (1 - minutes / runtime))),
    delta: limit < 0 ? null : Math.floor(limit - load)
  };
}

export function budgetAction(delta) {
  if (delta == null) return 'Навіть без навантаження не вистачить';
  if (delta === 0) return 'Без запасу';
  return delta < 0 ? 'Зменшити на' : 'Можна додати';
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
  if (d.days?.[0]?.status==='NoOutages') return 'Без планових відключень';
  if (d.state==='unknown' || d.events?.some(e=>e.time!=='—')) return 'За графіком';
  return 'Без змін за графіком';
}

export function planLabel(day) {
  if (day.status==='EmergencyShutdowns') return 'Екстрені відключення';
  if (day.status==='WaitingForSchedule') return 'Ще не опубліковано';
  if (day.status==='NoOutages') return 'Без відключень';
  if (day.windows?.length) return '';
  return 'Ще не опубліковано';
}

export function readingTime(sample) {
  const t=Date.parse(sample?.observed_at);
  return Number.isFinite(t)?kyivTime.format(t):'';
}
