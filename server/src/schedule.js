// YASNO is undocumented: strict parsing is intentionally fail-closed.
export const KYIV_TZ = 'Europe/Kyiv';
export function mergeIntervals(slots) {
  const merged=[];
  for(const s of [...slots].sort((a,b)=>a.start_utc.localeCompare(b.start_utc))) {
    const p=merged.at(-1);
    if(p && s.start_utc<=p.end_utc)p.end_utc=p.end_utc>s.end_utc?p.end_utc:s.end_utc;
    else merged.push({...s});
  }
  return merged;
}
const wallFormatter = new Intl.DateTimeFormat('en-US', {
  timeZone: KYIV_TZ, year: 'numeric', month: '2-digit', day: '2-digit',
  hour: '2-digit', minute: '2-digit', hourCycle: 'h23'
});
const dateFormatter = new Intl.DateTimeFormat('en-GB', {timeZone:KYIV_TZ,year:'numeric',month:'2-digit',day:'2-digit'});

/** Convert a Kyiv local date and minute-of-day into an ISO instant.
 * Use local *wall clock* minutes, not elapsed UTC minutes; DST may change day length.
 * Ambiguous fall-back repeated-hour times are a source limitation and should be
 * checked against provider's detailed data when that day is scheduled.
 */
export function kyivMinuteToUtc(localDate, minute) {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(localDate) || !Number.isInteger(minute) || minute < 0 || minute > 1440) {
    throw new Error('Invalid Kyiv date/minute');
  }
  const [year, month, day] = localDate.split('-').map(Number);
  if(new Date(Date.UTC(year,month-1,day)).toISOString().slice(0,10)!==localDate)throw new Error('Invalid date');
  const localAsUtc = Date.UTC(year, month - 1, day, Math.floor(minute / 60), minute % 60);
  if (Number.isNaN(localAsUtc)) throw new Error('Invalid date');
  const formatter = wallFormatter;
  let timestamp = localAsUtc;
  for (let i = 0; i < 4; i++) {
    const fields = Object.fromEntries(formatter.formatToParts(new Date(timestamp)).filter(p => p.type !== 'literal').map(p => [p.type, Number(p.value)]));
    const actualAsUtc = Date.UTC(fields.year, fields.month - 1, fields.day, fields.hour, fields.minute);
    const adjustment = localAsUtc - actualAsUtc;
    if (adjustment === 0) break;
    timestamp += adjustment;
  }
  const out = new Date(timestamp).toISOString();
  const wall = formatter.formatToParts(new Date(timestamp));
  const got = Object.fromEntries(wall.filter(p => p.type !== 'literal').map(p => [p.type, Number(p.value)]));
  const want = new Date(localAsUtc);
  const matches = time => {
    const v=Object.fromEntries(formatter.formatToParts(new Date(time)).filter(p=>p.type!=='literal').map(p=>[p.type,Number(p.value)]));
    return v.year===want.getUTCFullYear()&&v.month===want.getUTCMonth()+1&&v.day===want.getUTCDate()&&v.hour===want.getUTCHours()&&v.minute===want.getUTCMinutes();
  };
  if(matches(timestamp-3600000)||matches(timestamp+3600000))throw new Error('Ambiguous Kyiv wall time: explicit offset required');
  if (got.year !== want.getUTCFullYear() || got.month !== want.getUTCMonth() + 1 || got.day !== want.getUTCDate() || got.hour !== want.getUTCHours() || got.minute !== want.getUTCMinutes()) {
    throw new Error('Kyiv wall time invalid (DST gap?)');
  }
  return out;
}

const validStatuses = new Set(['ScheduleApplies', 'WaitingForSchedule', 'EmergencyShutdowns', 'NoOutages']);
export function parsePlannedResponse(payload, group) {
  const item = payload && typeof payload === 'object' ? payload[group] : null;
  if (!item || typeof item !== 'object') throw new Error('YASNO group missing');
  const slots = [];
  const days = [];
  const source=item.source==='DTEK'?'DTEK':'YASNO';
  for (const field of ['today', 'tomorrow']) {
    const day = item[field];
    if (!day || typeof day !== 'object' || !Array.isArray(day.slots) || typeof day.date !== 'string' || !validStatuses.has(day.status)) {
      throw new Error(`Invalid YASNO ${field} structure or status`);
    }
    const localDate = day.date.slice(0, 10);
    if (!/^\d{4}-\d{2}-\d{2}$/.test(localDate)||localDate<'1900-01-01'||localDate>='9999-01-01'||
        !Number.isFinite(Date.parse(localDate))||new Date(localDate).toISOString().slice(0,10)!==localDate||
        days.some(d=>d.date_local===localDate)||day.slots.length>96) throw new Error('Invalid YASNO day date');
    days.push({date_local: localDate, status: day.status,source});
    for (const slot of day.slots) {
      if (!Number.isInteger(slot?.start) || !Number.isInteger(slot.end) || slot.start < 0 || slot.end > 1440 || slot.end <= slot.start || !['Definite', 'NotPlanned'].includes(slot.type)) {
        throw new Error('Invalid YASNO slot');
      }
      if (slot.type !== 'Definite') continue;
      const startUtc = kyivMinuteToUtc(localDate, slot.start);
      const endUtc = kyivMinuteToUtc(localDate, slot.end);
      if (endUtc <= startUtc) throw new Error('Invalid slot UTC duration');
      slots.push({ id: `${group}:${localDate}:${slot.start}:${slot.end}`, date_local: localDate,
        start_minute: slot.start, end_minute: slot.end, start_utc: startUtc, end_utc: endUtc, status: day.status, source });
    }
  }
  slots.sort((a, b) => a.start_utc.localeCompare(b.start_utc));
  const sourceUpdatedAt = typeof item.updatedOn === 'string' && !Number.isNaN(Date.parse(item.updatedOn)) ? new Date(item.updatedOn).toISOString() : null;
  return { slots, days, sourceUpdatedAt };
}

export function kyivDate(iso) {
  const parts = dateFormatter.formatToParts(new Date(iso));
  const p = Object.fromEntries(parts.filter(x => x.type !== 'literal').map(x => [x.type,x.value]));
  return `${p.year}-${p.month}-${p.day}`;
}

// Reject a damaged snapshot as a unit. Dropping just the broken interval
// would turn a missing observation into a shorter outage or an all-clear.
export function archivedPlan(row) {
  if (!row) return null;
  let days, slots;
  try {
    days = JSON.parse(row.days_json);
    slots = JSON.parse(row.slots_json);
  } catch { return null; }
  if (!Array.isArray(days) || !Array.isArray(slots) || !days.length) return null;
  const dates = new Map();
  for (const day of days) {
    const date = day?.date_local;
    if (typeof date !== 'string' || !/^\d{4}-\d\d-\d\d$/.test(date) ||
        !Number.isFinite(Date.parse(date)) || new Date(date).toISOString().slice(0,10) !== date ||
        dates.has(date) || !validStatuses.has(day.status)) return null;
    dates.set(date,day.status);
  }
  for (const slot of slots) {
    if (!slot || !dates.has(slot.date_local) || dates.get(slot.date_local) !== slot.status) return null;
    const from = Date.parse(slot.start_utc), to = Date.parse(slot.end_utc);
    if (!(to > from) || new Date(from).toISOString() !== slot.start_utc || new Date(to).toISOString() !== slot.end_utc ||
        kyivDate(from) !== slot.date_local || kyivDate(to-1) !== slot.date_local) return null;
  }
  return {days,slots};
}
