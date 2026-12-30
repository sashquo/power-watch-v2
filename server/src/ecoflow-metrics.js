// Base DELTA 3 Max EcoFlow Developer portal heartbeat table and REST/MQTT examples.
// Field availability and report cadence still need confirmation on the station.
export const DELTA_3_MAX_NOMINAL_CAPACITY_WH = 2048;
export const ECOFLOW_FIELD_CATALOG = Object.freeze({
  input_total_w: {path:'powInSumW',aliases:['pow_in_sum_w'],type:'number',unit:'W'},
  output_total_w: {path:'powOutSumW',aliases:['pow_out_sum_w'],type:'number',unit:'W'},
  ac_input_w: {path:'powGetAcIn',aliases:['pow_get_ac_in'],type:'number',unit:'W'},
  ac_output_w: {path:'powGetAcOut',aliases:['pow_get_ac_out'],type:'number',unit:'W'},
  solar_or_car_input_w: {path:'powGetPv',aliases:['pow_get_pv'],type:'number',unit:'W'},
  dc_output_w: {path:'powGet12v',aliases:['pow_get_12v'],type:'number',unit:'W'},
  anderson_output_w: {path:'powGet12vList.powGet12vItem',aliases:[
    '/powGet12vList/powGet12vItem','pow_get_12v_list.pow_get_12v_item','/pow_get_12v_list/pow_get_12v_item'
  ],type:'watts_array',unit:'W'},
  usb_c_1_output_w: {path:'powGetTypec1',aliases:['pow_get_typec1'],type:'number',unit:'W'},
  usb_c_2_output_w: {path:'powGetTypec2',aliases:['pow_get_typec2'],type:'number',unit:'W'},
  usb_c_3_output_w: {path:'powGetTypec3',aliases:['pow_get_typec3'],type:'number',unit:'W'},
  usb_a_1_output_w: {path:'powGetQcusb1',aliases:['pow_get_qcusb1'],type:'number',unit:'W'},
  usb_a_2_output_w: {path:'powGetQcusb2',aliases:['pow_get_qcusb2'],type:'number',unit:'W',
    note:'Documented quota. Presence does not prove a second physical USB-A port on the EU SKU.'},
  battery_soc_pct: {path:'cmsBattSoc',aliases:['cms_batt_soc'],type:'number',unit:'%'},
  charge_limit_pct: {path:'cmsMaxChgSoc',aliases:['cms_max_chg_soc'],type:'unsigned',unit:'%'},
  discharge_limit_pct: {path:'cmsMinDsgSoc',aliases:['cms_min_dsg_soc'],type:'unsigned',unit:'%'},
  backup_reserve_pct: {path:'backupReverseSoc',aliases:['backup_reverse_soc'],type:'unsigned',unit:'%'},
  discharge_remaining_min: {path:'cmsDsgRemTime',aliases:['cms_dsg_rem_time'],type:'unsigned',unit:'min'},
  discharge_remaining_s: {path:null,type:'number',unit:'s'},
  charge_remaining_min: {path:'cmsChgRemTime',aliases:['cms_chg_rem_time'],type:'unsigned',unit:'min'},
  battery_direction: {path:'cmsChgDsgState',aliases:['cms_chg_dsg_state'],type:'unsigned',unit:null},
  ac_output_flow: {path:'flowInfoAcOut',aliases:['flow_info_ac_out'],type:'unsigned',unit:null,note:'4 means off.'},
  dc_output_flow: {path:'flowInfo12v',aliases:['flow_info_12v'],type:'unsigned',unit:null,note:'4 means off.'},
  backup_enabled: {path:'energyBackupEn',aliases:['energy_backup_en'],type:'boolean',unit:null},
  bypass_output_disabled: {path:'bypassOutDisable',aliases:['bypass_out_disable'],type:'boolean',unit:null,
    note:'Bypass output configuration flag.'},
  buzzer_enabled: {path:'enBeep',aliases:['en_beep'],type:'boolean',unit:null},
  xboost_enabled: {path:'xboostEn',aliases:['xboost_en'],type:'boolean',unit:null},
  // Explicit field mappings are required before any of these names are interpreted.
  grid_present: {path:null,type:'boolean',unit:null},
  ac_input_voltage_v: {path:null,type:'number',unit:'V'},
  ac_input_frequency_hz: {path:null,type:'number',unit:'Hz'},
  ac_input_current_a: {path:null,type:'number',unit:'A'},
  ac_output_voltage_v: {path:null,type:'number',unit:'V'},
  ac_output_frequency_hz: {path:null,type:'number',unit:'Hz'},
  ac_output_current_a: {path:null,type:'number',unit:'A'},
  usb_output_w: {path:null,type:'number',unit:'W'},
  pv_1_input_w: {path:null,type:'number',unit:'W'},
  pv_2_input_w: {path:null,type:'number',unit:'W'},
  load_pct: {path:null,type:'number',unit:'%'},
  battery_power_w: {path:null,type:'number',unit:'W',note:'Positive means discharge, negative means charge.'},
  battery_voltage_v: {path:null,type:'number',unit:'V'},
  battery_current_a: {path:null,type:'number',unit:'A'},
  battery_remaining_wh: {path:null,type:'number',unit:'Wh'},
  battery_temperature_c: {path:null,type:'number',unit:'°C'},
  battery_health_pct: {path:null,type:'number',unit:'%'},
  full_capacity_wh: {path:null,type:'number',unit:'Wh'},
  battery_cycle_count: {path:null,type:'integer',unit:'cycles'},
  extra_battery_count: {path:null,type:'unsigned',unit:'packs'},
  battery_state_code: {path:null,type:'integer',unit:null},
  operating_mode: {path:null,type:'scalar',unit:null},
  bypass_active: {path:null,type:'boolean',unit:null},
  ups_active: {path:null,type:'boolean',unit:null},
  errors: {path:null,type:'event_codes',unit:null},
  warnings: {path:null,type:'event_codes',unit:null}
});

export const ECOFLOW_MODEL_EVIDENCE = 'official_exact_model_unverified_hardware';
export const DEFAULT_ECOFLOW_MAX_GAP_MS = 5 * 60_000;
const HOUR_MS = 3_600_000;
const MINUTE_MS = 60_000;
const BATTERY_DIRECTIONS = ['BATTERY_IDLE','BATTERY_DISCHARGING','BATTERY_CHARGING'];
const ONLINE = 'DEVICE_ONLINE';
const OFFLINE = 'DEVICE_OFFLINE';
const GRID_UNKNOWN = 'GRID_UNKNOWN';
const BATTERY_UNKNOWN = 'BATTERY_UNKNOWN';
const GRID_STATES = ['GRID_OFF','GRID_ON'];
const MAX_DEVICE_ETA_MIN = 7 * 24 * 60;

function millis(value) {
  if (typeof value === 'number') return Number.isFinite(new Date(value).getTime()) ? Math.trunc(value) : null;
  if (typeof value !== 'string') return null;
  const parsed = Date.parse(value);
  return Number.isFinite(parsed) ? parsed : null;
}
const iso = value => value == null ? null : new Date(value).toISOString();
const finite = value => typeof value === 'number' && Number.isFinite(value);
const nonnegative = value => finite(value) && value >= 0;
const clamp = (number, low, high) => Math.max(low, Math.min(high, number));

// Use JSON Pointer escaping so independently reported dotted keys and nested keys
// can coexist. Arrays remain atomic leaf values, including unknown object arrays.
export function flattenEcoFlowPayload(payload) {
  const result = Object.create(null);
  function visit(value, path) {
    if (value !== null && typeof value === 'object' && !Array.isArray(value) && Object.keys(value).length) {
      for (const [key, child] of Object.entries(value)) {
        visit(child, path + '/' + key.replaceAll('~','~0').replaceAll('/','~1'));
      }
    } else if (path) {
      result[path] = value;
    }
  }
  visit(payload, '');
  return result;
}

function fieldKeys(path) {
  if (!path || typeof path !== 'string') return [];
  if (path.startsWith('/')) return [path,'/params'+path,'/data'+path];
  const escaped = path.replaceAll('~','~0').replaceAll('/','~1');
  return [path,'/'+escaped,'params.'+path,'/params/'+escaped,'data.'+path,'/data/'+escaped];
}

function decode(value, definition, rule, name) {
  if (definition.type === 'event_codes') {
    if (Number.isSafeInteger(value)) return value;
    return Array.isArray(value) && value.length <= 32 && value.every(Number.isSafeInteger) ? value : null;
  }
  if (definition.type === 'watts_array') {
    if (!Array.isArray(value) || value.length > 32 || !value.every(nonnegative)) return null;
    return value;
  }
  if (definition.type === 'scalar') {
    const enumText = typeof value === 'string' && /^[a-zA-Z0-9_-]{1,48}$/.test(value);
    return enumText || typeof value === 'boolean' || finite(value) ? value : null;
  }
  if (definition.type === 'boolean') {
    if (typeof value === 'boolean') return value;
    return value === 0 ? false : value === 1 ? true : null;
  }
  if (!finite(value)) return null;
  const number = value * (finite(rule?.scale) && rule.scale !== 0 ? rule.scale : 1);
  if (!Number.isFinite(number)) return null;
  if (['integer','unsigned'].includes(definition.type) && !Number.isSafeInteger(number)) return null;
  if (definition.type === 'unsigned' && number < 0) return null;
  if (definition.unit === '%' && (number < 0 || number > 100)) return null;
  if (definition.unit === 'min' && (number < 0 || number > MAX_DEVICE_ETA_MIN)) return null;
  if (definition.unit === 's' && (number < 0 || number > MAX_DEVICE_ETA_MIN * 60)) return null;
  if (['W','Wh','V','Hz','cycles'].includes(definition.unit) && name !== 'battery_power_w' && number < 0) return null;
  return number;
}

export function decodeEcoFlowMetric(name, value) {
  if (!Object.hasOwn(ECOFLOW_FIELD_CATALOG, name)) return undefined;
  return decode(value, ECOFLOW_FIELD_CATALOG[name], null, name);
}

function evidence(fields, paths, observedAt, now, staleAfterMs, trustRest = true) {
  let best = null;
  for (const path of paths) {
    for (const key of fieldKeys(path)) {
      if (!Object.hasOwn(fields,key)) continue;
      const entry = fields[key];
      const wrapped = entry !== null && typeof entry === 'object' && Object.hasOwn(entry,'value') &&
        Object.hasOwn(entry,'observed_at');
      const at = wrapped ? millis(entry.observed_at) : observedAt;
      const received = wrapped ? millis(entry.received_at) ?? at : at;
      const source = wrapped ? entry.source ?? null : null;
      if (at == null || at > now || now - at > staleAfterMs || (!trustRest && source === 'rest')) continue;
      if (!best || at > best.at || (at === best.at && received > best.received)) {
        best = {value:wrapped ? entry.value : entry,at,received,key,source};
      }
    }
  }
  return best;
}

// Online denotes recent observability, and is independent of proof of mains.
export function normalizeEcoFlow(fields = {}, {
  observedAt, now = Date.now(), online = null, staleAfterMs = DEFAULT_ECOFLOW_MAX_GAP_MS,
  mapping = {}, acIsGrid = false, trustRestGrid = true, mappingEvidence = ECOFLOW_MODEL_EVIDENCE
} = {}) {
  const time = millis(now) ?? Date.now();
  const sampleAt = millis(observedAt);
  const fresh = sampleAt != null && sampleAt <= time && time - sampleAt <= staleAfterMs;
  let availability = 'DEVICE_UNKNOWN';
  if (online === false || sampleAt != null && !fresh) availability = OFFLINE;
  else if (fresh) availability = ONLINE;
  const metricTimes = {};
  const metricSources = {};
  const metrics = {};
  for (const [name,definition] of Object.entries(ECOFLOW_FIELD_CATALOG)) {
    if (name === 'grid_present') continue;
    const rule = mapping?.[name];
    const path = typeof rule === 'string' ? rule : rule?.path;
    const paths = path == null ? [definition.path,...(definition.aliases ?? [])] : [path];
    const entry = availability === ONLINE ? evidence(fields,paths,sampleAt,time,staleAfterMs) : null;
    metrics[name] = entry == null ? null : decode(entry.value,definition,rule,name);
    if (entry && metrics[name] != null) {
      metricTimes[name] = iso(entry.at);
      metricSources[name] = {field:entry.key,source:entry.source};
    }
  }
  let grid = GRID_UNKNOWN;
  let gridEvidence = null;
  const gridRule = mapping?.grid_present;
  if (availability === ONLINE && acIsGrid === true && typeof gridRule?.path === 'string') {
    const entry = evidence(fields,[gridRule.path],sampleAt,time,staleAfterMs,trustRestGrid);
    const on = entry && (Array.isArray(gridRule.on) ? gridRule.on : [true]).includes(entry.value);
    const off = entry && (Array.isArray(gridRule.off) ? gridRule.off : [false]).includes(entry.value);
    if (Boolean(on) !== Boolean(off)) {
      grid = on ? 'GRID_ON' : 'GRID_OFF';
      metrics.grid_present = Boolean(on);
      metricTimes.grid_present = iso(entry.at);
      gridEvidence = {field:entry.key,observed_at:iso(entry.at),source:entry.source,basis:'configured_mains_input'};
      metricSources.grid_present = {field:entry.key,source:entry.source};
    }
  }
  // A discovered AC flag is never published as a grid metric until the input is
  // physically verified to represent mains and configured enum values agree.
  if (!gridEvidence) metrics.grid_present = null;
  const direction = BATTERY_DIRECTIONS[metrics.battery_direction] ?? BATTERY_UNKNOWN;
  const watts = metrics.battery_power_w;
  const inferred = watts == null ? BATTERY_UNKNOWN
    : watts > 5 ? 'BATTERY_DISCHARGING' : watts < -5 ? 'BATTERY_CHARGING' : 'BATTERY_IDLE';
  // A substantial opposite-signed measurement is contradictory. Keep both raw
  // values, but avoid declaring battery direction.
  const conflict = direction !== BATTERY_UNKNOWN && inferred !== BATTERY_UNKNOWN &&
    direction !== inferred && inferred !== 'BATTERY_IDLE';
  const battery = conflict ? BATTERY_UNKNOWN : direction === BATTERY_UNKNOWN ? inferred : direction;
  // Metadata from a connected adapter is not evidence of a connected station.
  if (availability === ONLINE && online !== true && !Object.keys(metricTimes).length) {
    availability = 'DEVICE_UNKNOWN';
  }
  return {
    observed_at:iso(sampleAt), availability, grid, battery, metrics,
    quality:{
      fresh:fresh && availability === ONLINE,
      metric_times:metricTimes,
      metric_sources:metricSources,
      grid_evidence:gridEvidence,
      battery_evidence:conflict ? 'conflicting' : direction !== BATTERY_UNKNOWN ? 'reported'
        : inferred !== BATTERY_UNKNOWN ? 'signed_battery_power' : null,
      field_mapping_evidence:mappingEvidence
    }
  };
}

function chronological(samples) {
  return samples.map(sample => ({...sample,at:millis(sample.observed_at)}))
    .filter(sample => sample.at != null).sort((a,b) => a.at-b.at);
}
const usable = sample => sample.availability === ONLINE;

function metricPoints(samples,key) {
  const points = new Map();
  for (const sample of samples) {
    const value = usable(sample) ? sample.metrics?.[key] ?? null : null;
    const at = value == null ? sample.at : millis(sample.quality?.metric_times?.[key]) ?? sample.at;
    const times = sample.quality?.metric_times;
    const batteryAt = sample.quality?.battery_evidence === 'signed_battery_power'
      ? millis(times?.battery_power_w) : millis(times?.battery_direction);
    // A report may include an older SOC alongside a newly changed direction.
    // Keep the older point's contemporaneous direction for discharge slopes.
    const battery = batteryAt != null && batteryAt > at ? points.get(at)?.battery : sample.battery;
    if (!points.has(at) || value != null || !usable(sample)) points.set(at,{at,value,battery});
  }
  return [...points.values()].sort((a,b) => a.at-b.at);
}

function gridPoints(samples) {
  const points = new Map();
  for (const sample of samples) {
    const grid = usable(sample) && GRID_STATES.includes(sample.grid) ? sample.grid : GRID_UNKNOWN;
    const at = grid === GRID_UNKNOWN ? sample.at
      : millis(sample.quality?.grid_evidence?.observed_at) ?? sample.at;
    // Later packets carrying old status add no evidence to the grid timeline.
    // A transition to unknown still belongs to the time it became observable.
    if (at === sample.at || !points.has(at)) points.set(at,{at,grid});
  }
  return [...points.values()].sort((a,b) => a.at-b.at);
}

function pointIndex(points,at) {
  let left=0, right=points.length;
  while (left<right) {
    const middle=left+Math.floor((right-left)/2);
    if (points[middle].at < at) left=middle+1;
    else right=middle;
  }
  return left;
}

function powerSeries(points,{from,to,maxGapMs,includeEndPeak=false},accept = nonnegative) {
  let energy = 0, duration = 0, peak = null, discharge = 0, charge = 0;
  let dischargingMs = 0, chargingMs = 0;
  if (from == null || to == null || to < from) return {
    wh:null,average_w:null,peak_w:null,coverage_seconds:0,discharge_wh:null,charge_wh:null,
    discharging_seconds:0,charging_seconds:0
  };
  const first=pointIndex(points,from), last=pointIndex(points,to);
  const peakEnd=includeEndPeak ? pointIndex(points,to+1) : last;
  for (let i=first;i<peakEnd;i++) {
    const value=points[i].value;
    if (accept(value)) peak = peak == null ? value : Math.max(peak,value);
  }
  for (let i=Math.max(1,first);i<=last && i<points.length;i++) {
    const left=points[i-1], right=points[i], gap=right.at-left.at;
    if (gap <= 0 || gap > maxGapMs || !accept(left.value) || !accept(right.value)) continue;
    const start = Math.max(from,left.at);
    const stop = Math.min(to,right.at);
    if (stop <= start) continue;
    const initial = left.value+(right.value-left.value)*((start-left.at)/gap);
    const final = left.value+(right.value-left.value)*((stop-left.at)/gap);
    const interval = stop-start;
    const signedEnergy = (initial+final)/2*interval/HOUR_MS;
    energy += signedEnergy;
    duration += interval;
    if (initial >= 0 && final >= 0 && signedEnergy > 0) {
      discharge += signedEnergy;
      dischargingMs += interval;
    } else if (initial <= 0 && final <= 0 && signedEnergy < 0) {
      charge -= signedEnergy;
      chargingMs += interval;
    } else if (initial*final < 0) {
      const beforeZero = interval*Math.abs(initial/(initial-final));
      const afterZero = interval-beforeZero;
      const firstEnergy = initial/2*beforeZero/HOUR_MS;
      discharge += Math.max(0,firstEnergy) + Math.max(0,signedEnergy-firstEnergy);
      charge += Math.max(0,-firstEnergy) + Math.max(0,firstEnergy-signedEnergy);
      dischargingMs += initial > 0 ? beforeZero : afterZero;
      chargingMs += initial < 0 ? beforeZero : afterZero;
    }
  }
  return {
    wh:duration ? energy : null,
    average_w:duration ? energy/duration*HOUR_MS : null,
    peak_w:peak,
    coverage_seconds:duration/1000,
    discharge_wh:duration ? discharge : null,
    charge_wh:duration ? charge : null,
    discharging_seconds:dischargingMs/1000,
    charging_seconds:chargingMs/1000
  };
}

function socDecline(samples,{from,to,maxGapMs}) {
  const points = metricPoints(samples,'battery_soc_pct');
  let net = 0, duration = 0, declines = 0;
  for (let i=1;i<points.length;i++) {
    const a=points[i-1], b=points[i], gap=b.at-a.at;
    if (gap <= 0 || gap > maxGapMs ||
        !nonnegative(a.value) || !nonnegative(b.value) ||
        a.battery !== 'BATTERY_DISCHARGING' || b.battery !== 'BATTERY_DISCHARGING') continue;
    const included = Math.min(b.at,to)-Math.max(a.at,from);
    if (included <= 0) continue;
    net += (a.value-b.value)*included/gap;
    if (a.value > b.value) declines++;
    duration += included;
  }
  return {
    soc_pct_per_hour:duration && declines && net > 0 ? net/duration*HOUR_MS : null,
    soc_coverage_seconds:duration/1000,
    soc_net_decline_pct:duration ? net : null
  };
}

function measuredOutages(samples,outputPoints,socPoints,options) {
  const {from,to,maxGapMs} = options;
  const outages = [];
  if (from == null || to == null || to < from) return outages;
  const gridEvidence = gridPoints(samples);
  let start = null, last = null, onset = false;
  let previous = null;
  function close(at,reason,gridReturnedAt = null) {
    const first = Math.max(start,from);
    const stop = Math.min(at,to);
    if (at < from && gridReturnedAt > from && gridReturnedAt <= to) {
      // No OFF time falls inside this hour. Keep just the transition so the
      // adjacent hour can close its last episode without inventing seconds.
      options.priorReturn = {last_off_at:iso(at),grid_returned_at:iso(gridReturnedAt)};
    }
    if (stop >= first && start < to) {
      const range = {from:first,to:stop,maxGapMs,includeEndPeak:stop===at};
      const output = powerSeries(outputPoints,range);
      const socValues = socPoints.slice(pointIndex(socPoints,first),pointIndex(socPoints,stop+1))
        .filter(point=>nonnegative(point.value));
      const restorationInRange = gridReturnedAt != null && gridReturnedAt <= to;
      const lastObservedOff = last <= to ? last : gridEvidence[pointIndex(gridEvidence,to+1)-1].at;
      outages.push({
        start_at:iso(first),
        last_off_at:iso(lastObservedOff),
        confirmed_through_at:iso(stop),
        end_at:restorationInRange ? iso(gridReturnedAt) : null,
        confirmed_seconds:(stop-first)/1000,
        onset_confirmed: onset && start>=from,
        continues_from_before_range: start<from,
        end_reason:at>to || gridReturnedAt>to ? 'range_end' : reason,
        grid_returned_at:restorationInRange ? iso(gridReturnedAt) : null,
        energy_wh:output.wh,
        average_load_w:output.average_w,
        peak_load_w:output.peak_w,
        load_coverage_seconds:output.coverage_seconds,
        battery_soc_start_pct:socValues[0]?.value ?? null,
        battery_soc_end_pct:socValues.at(-1)?.value ?? null
      });
    }
    start = null;
    last = null;
  }
  for (const sample of gridEvidence) {
    const {grid} = sample;
    if (start != null && sample.at-last > maxGapMs) close(last,'observation_gap');
    if (grid === 'GRID_OFF') {
      if (start == null) {
        start=sample.at;
        onset=previous?.grid === 'GRID_ON' && sample.at-previous.at <= maxGapMs;
      }
      last=sample.at;
    } else if (start != null) {
      // The exact restoration happened between the last OFF and the first ON.
      if (grid === 'GRID_ON') close(last,'grid_restored',sample.at);
      else close(last,'grid_unknown');
    }
    previous={grid,at:sample.at};
  }
  if (start != null) close(last,to-last > maxGapMs ? 'observation_gap' : 'ongoing');
  return outages;
}

export function computeEcoFlowAnalytics(samples, {from, to, maxGapMs = DEFAULT_ECOFLOW_MAX_GAP_MS} = {}) {
  const ordered = chronological(samples);
  const start = millis(from) ?? ordered[0]?.at ?? null;
  const stop = millis(to) ?? ordered.at(-1)?.at ?? null;
  const options={from:start,to:stop,maxGapMs,includeEndPeak:to==null};
  const outputPoints = metricPoints(ordered,'output_total_w');
  const output = powerSeries(outputPoints,options);
  const input = powerSeries(metricPoints(ordered,'input_total_w'),options);
  const acInput = powerSeries(metricPoints(ordered,'ac_input_w'),options);
  const acOutput = powerSeries(metricPoints(ordered,'ac_output_w'),options);
  const battery = powerSeries(metricPoints(ordered,'battery_power_w'),options,finite);
  return {
    from:iso(start),to:iso(stop),
    samples:ordered.filter(sample=>sample.at>=start && (to == null || sample.at<stop)).length,
    energy_wh:output.wh,energy_kwh:output.wh == null ? null : output.wh/1000,
    load:{average_w:output.average_w,peak_w:output.peak_w,coverage_seconds:output.coverage_seconds},
    input:{energy_wh:input.wh,average_w:input.average_w,peak_w:input.peak_w,coverage_seconds:input.coverage_seconds},
    ac_input:{energy_wh:acInput.wh,average_w:acInput.average_w,peak_w:acInput.peak_w,coverage_seconds:acInput.coverage_seconds},
    ac_output:{energy_wh:acOutput.wh,average_w:acOutput.average_w,peak_w:acOutput.peak_w,coverage_seconds:acOutput.coverage_seconds},
    discharge:{
      average_w:averagePower(battery.discharge_wh,battery.discharging_seconds),
      charge_w:averagePower(battery.charge_wh,battery.charging_seconds),
      energy_wh:battery.discharge_wh,
      charge_energy_wh:battery.charge_wh,
      coverage_seconds:battery.coverage_seconds,
      discharging_seconds:battery.discharging_seconds,
      charging_seconds:battery.charging_seconds,
      ...socDecline(ordered,options)
    },
    outages:measuredOutages(ordered,outputPoints,metricPoints(ordered,'battery_soc_pct'),options),
    ...(options.priorReturn ? {prior_return:options.priorReturn} : {})
  };
}

function sumMeasured(left,right) {
  return left == null && right == null ? null : (left ?? 0)+(right ?? 0);
}

function peakMeasured(left,right) {
  return left == null ? right ?? null : right == null ? left : Math.max(left,right);
}

function averagePower(wh,seconds) {
  return seconds ? wh/seconds*3600 : null;
}

function mergeOutageFragments(left,right) {
  const loadCoverage = left.load_coverage_seconds + right.load_coverage_seconds;
  const energy = sumMeasured(left.energy_wh,right.energy_wh);
  return {
    ...right,
    start_at:left.start_at,
    onset_confirmed:left.onset_confirmed,
    continues_from_before_range:left.continues_from_before_range,
    confirmed_seconds:left.confirmed_seconds+right.confirmed_seconds,
    energy_wh:energy,
    average_load_w:averagePower(energy,loadCoverage),
    peak_load_w:peakMeasured(left.peak_load_w,right.peak_load_w),
    load_coverage_seconds:loadCoverage,
    battery_soc_start_pct:left.battery_soc_start_pct
  };
}

// Hourly rollups are deliberately unable to fill a missing bucket. Join outage
// fragments only when both buckets independently corroborate the shared boundary.
export function combineEcoFlowHourlyAnalytics(hours, {from,to} = {}) {
  const ordered = [...hours].sort((a,b)=>a.from.localeCompare(b.from));
  const combined = computeEcoFlowAnalytics([]);
  combined.from = ordered[0]?.from ?? null;
  combined.to = ordered.at(-1)?.to ?? null;
  const requestedStart = millis(from ?? combined.from);
  const requestedEnd = millis(to ?? combined.to);
  const totalHours = requestedStart == null || requestedEnd == null ? 0
    : Math.floor(requestedEnd/HOUR_MS)-Math.ceil(requestedStart/HOUR_MS);
  let availableHours=0, previousHour=null;
  for (const hour of ordered) {
    const value = hour.statistics;
    if (!value?.load || !value?.input || !value?.discharge || !Array.isArray(value.outages)) {
      previousHour=null;
      continue;
    }
    availableHours++;
    combined.samples += value.samples;
    combined.energy_wh = sumMeasured(combined.energy_wh,value.energy_wh);
    combined.load.peak_w = peakMeasured(combined.load.peak_w,value.load.peak_w);
    combined.load.coverage_seconds += value.load.coverage_seconds;
    combined.input.energy_wh = sumMeasured(combined.input.energy_wh,value.input.energy_wh);
    combined.input.peak_w = peakMeasured(combined.input.peak_w,value.input.peak_w);
    combined.input.coverage_seconds += value.input.coverage_seconds;
    for (const key of ['ac_input','ac_output']) {
      const reading = value[key];
      if (!reading) continue;
      combined[key].energy_wh = sumMeasured(combined[key].energy_wh,reading.energy_wh);
      combined[key].peak_w = peakMeasured(combined[key].peak_w,reading.peak_w);
      combined[key].coverage_seconds += reading.coverage_seconds;
    }
    combined.discharge.energy_wh = sumMeasured(combined.discharge.energy_wh,value.discharge.energy_wh);
    combined.discharge.charge_energy_wh = sumMeasured(combined.discharge.charge_energy_wh,value.discharge.charge_energy_wh);
    combined.discharge.coverage_seconds += value.discharge.coverage_seconds;
    combined.discharge.discharging_seconds += value.discharge.discharging_seconds ?? 0;
    combined.discharge.charging_seconds += value.discharge.charging_seconds ?? 0;
    combined.discharge.soc_coverage_seconds += value.discharge.soc_coverage_seconds;
    combined.discharge.soc_net_decline_pct = sumMeasured(combined.discharge.soc_net_decline_pct,
      value.discharge.soc_net_decline_pct);
    const preceding = combined.outages.at(-1);
    if (value.prior_return && previousHour?.to === hour.from && previousHour.statistics.outages.length &&
        preceding?.end_reason === 'range_end' && preceding.last_off_at === value.prior_return.last_off_at) {
      const returned = value.prior_return.grid_returned_at;
      combined.outages[combined.outages.length-1] = {...preceding, end_reason:'grid_restored',
        grid_returned_at:returned, end_at:returned};
    }
    if (value.outages_truncated) combined.outages_truncated = true;
    for (const [index,fragment] of value.outages.entries()) {
      const last = combined.outages.at(-1);
      const shareBoundary = index === 0 && previousHour?.to === hour.from && previousHour.statistics.outages.length > 0 &&
        last?.end_reason === 'range_end' && last.confirmed_through_at === hour.from &&
        fragment.start_at === hour.from && fragment.continues_from_before_range;
      if (shareBoundary) combined.outages[combined.outages.length-1] = mergeOutageFragments(last,fragment);
      else combined.outages.push(fragment);
    }
    previousHour=hour;
  }
  combined.energy_kwh = combined.energy_wh == null ? null : combined.energy_wh/1000;
  combined.load.average_w = averagePower(combined.energy_wh,combined.load.coverage_seconds);
  combined.input.average_w = averagePower(combined.input.energy_wh,combined.input.coverage_seconds);
  for (const key of ['ac_input','ac_output']) {
    combined[key].average_w = averagePower(combined[key].energy_wh,combined[key].coverage_seconds);
  }
  combined.discharge.average_w = averagePower(combined.discharge.energy_wh,combined.discharge.discharging_seconds);
  combined.discharge.charge_w = averagePower(combined.discharge.charge_energy_wh,combined.discharge.charging_seconds);
  combined.discharge.soc_pct_per_hour = combined.discharge.soc_net_decline_pct > 0
    ? averagePower(combined.discharge.soc_net_decline_pct,combined.discharge.soc_coverage_seconds) : null;
  combined.coverage_hours = {available:availableHours,unavailable:Math.max(0,totalHours-availableHours)};
  return combined;
}

export function computeEcoFlowAutonomy(samples, {
  now = Date.now(), plannedRestorationAt = null,
  nominalCapacityWh = DELTA_3_MAX_NOMINAL_CAPACITY_WH, reservePct, efficiency = 0.85,
  staleAfterMs = DEFAULT_ECOFLOW_MAX_GAP_MS, rateWindowMs = 30 * MINUTE_MS
} = {}) {
  const time = millis(now) ?? Date.now();
  const ordered = chronological(samples).filter(sample=>sample.at<=time);
  const latest = ordered.at(-1);
  const online = latest && usable(latest) && time-latest.at <= staleAfterMs;
  const field = name => {
    const value = latest?.metrics?.[name];
    const at = millis(latest?.quality?.metric_times?.[name]) ?? latest?.at;
    return online && finite(value) && at <= time && time-at <= staleAfterMs ? value : null;
  };
  const soc = field('battery_soc_pct');
  const load = field('output_total_w');
  const input = field('input_total_w');
  const reportedCapacity = field('full_capacity_wh');
  const capacity = reportedCapacity > 0 ? reportedCapacity : nominalCapacityWh > 0 ? nominalCapacityWh : null;
  const capacityBasis = reportedCapacity > 0 ? 'reported_full_capacity' : capacity != null ? 'nominal_capacity' : null;
  const configuredFloor = finite(reservePct) ? reservePct : field('discharge_limit_pct');
  const floor = clamp(configuredFloor ?? 0,0,100);
  const usableWh = soc == null || capacity == null ? null : Math.max(0,soc-floor)/100*capacity;
  // Neither the slope nor an ETA may bridge a change of battery mode, an
  // offline interval or a gap in the evidence. A new load invalidates the
  // old estimate as well. A new measurement can immediately replace it.
  let first = ordered.length - 1;
  while (first > 0) {
    const previous = ordered[first-1], current = ordered[first];
    if (!usable(previous) || previous.battery !== latest.battery || current.at-previous.at > staleAfterMs) break;
    first--;
  }
  const session = ordered.slice(first);
  function remaining(name, seconds = false) {
    const value = field(name);
    if (value == null) return null;
    const at = millis(latest.quality?.metric_times?.[name]) ?? latest.at;
    const report = session.find(sample=>sample.at===at);
    if (!report) return null;
    const reference = report.metrics?.output_total_w;
    if (session.some(sample=>sample.at>at && finite(sample.metrics?.output_total_w) &&
        (!finite(reference) || sample.metrics.output_total_w !== reference))) return null;
    return Math.max(0, (seconds ? value/60 : value) - (time-at)/MINUTE_MS);
  }
  const rate = socDecline(session,{from:time-rateWindowMs,to:time,maxGapMs:staleAfterMs});
  const watts = field('battery_power_w');
  const times = latest?.quality?.metric_times;
  const reported = (millis(times?.discharge_remaining_s) >= millis(times?.discharge_remaining_min)
    ? remaining('discharge_remaining_s',true) : null) ?? remaining('discharge_remaining_min');
  let estimated = null, basis = null;
  if (online && soc != null && latest.battery === 'BATTERY_DISCHARGING') {
    if (soc <= floor) {
      estimated=0;
      basis='discharge_limit';
    } else if (reported != null && reported >= 0 && reported <= MAX_DEVICE_ETA_MIN &&
        (reported === 0 || reservePct == null || field('discharge_limit_pct') === floor)) {
      estimated=reported;
      basis='station_reported';
    } else if (watts > 5 && usableWh != null) {
      estimated=usableWh/watts*60;
      basis='battery_power';
    } else if (rate.soc_coverage_seconds >= 300 && rate.soc_pct_per_hour > 0) {
      estimated=(soc-floor)/rate.soc_pct_per_hour*60;
      basis='recent_soc_decline';
    } else if (load > 5 && input != null && input <= 5 && usableWh != null && efficiency > 0 && efficiency <= 1) {
      estimated=usableWh*efficiency/load*60;
      basis='constant_load_no_input';
    }
  }
  const restoration = millis(plannedRestorationAt);
  const planned = restoration != null && restoration > time && online && latest.grid === 'GRID_OFF' ? restoration : null;
  const required = planned == null ? null : (planned-time)/MINUTE_MS;
  const margin = required == null || estimated == null ? null : estimated-required;
  const projected = margin == null ? null : estimated === 0 ? Math.min(soc,floor)
    : clamp(soc-(soc-floor)*required/estimated,floor,soc);
  return {
    measured_at:iso(latest?.at), soc_pct:soc, load_w:load, usable_battery_wh:usableWh,
    estimated_minutes:estimated, estimate_basis:basis, reserve_pct:floor,
    capacity_basis:capacityBasis, recent_soc_pct_per_hour:rate.soc_pct_per_hour,
    charging_eta_minutes:online && latest.battery === 'BATTERY_CHARGING' ? remaining('charge_remaining_min') : null,
    planned_restoration_at:iso(planned), required_minutes:required, projected_soc_pct:projected,
    margin_minutes:margin, deficit_minutes:margin == null ? null : Math.max(0,-margin),
    surplus_minutes:margin == null ? null : Math.max(0,margin),
    quality:!online ? 'telemetry_unavailable' : basis == null ? 'insufficient_discharge_evidence' : 'estimate'
  };
}
