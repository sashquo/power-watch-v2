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
const clockFormatter = new Intl.DateTimeFormat('uk-UA', {timeZone:KYIV_TZ,day:'2-digit',month:'2-digit',hour:'2-digit',minute:'2-digit',hourCycle:'h23'});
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

export function parsePlannedResponse(payload, group) {
  const item = payload && typeof payload === 'object' ? payload[group] : null;
  if (!item || typeof item !== 'object') throw new Error('YASNO group missing');
  const slots = [];
  const days = [];
  const source=item.source==='DTEK'?'DTEK':'YASNO';
  const validStatuses = new Set(['ScheduleApplies', 'WaitingForSchedule', 'EmergencyShutdowns', 'NoOutages']);
  for (const field of ['today', 'tomorrow']) {
    const day = item[field];
    if (!day || typeof day !== 'object' || !Array.isArray(day.slots) || typeof day.date !== 'string' || !validStatuses.has(day.status)) {
      throw new Error(`Invalid YASNO ${field} structure or status`);
    }
    const localDate = day.date.slice(0, 10);
    if (!/^\d{4}-\d{2}-\d{2}$/.test(localDate)) throw new Error('Invalid YASNO day date');
    days.push({date_local: localDate, status: day.status,source});
    for (const slot of day.slots) {
      if (!Number.isInteger(slot.start) || !Number.isInteger(slot.end) || slot.start < 0 || slot.end > 1440 || slot.end <= slot.start || !['Definite', 'NotPlanned'].includes(slot.type)) {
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

export function kyivClock(iso) {
  return clockFormatter.format(new Date(iso));
}

export function shouldSendThirtyMinuteReminder(slot, nowMs) {
  if (slot.status !== 'ScheduleApplies') return false;
  const lead = 30 * 60_000;
  // Cron can be slightly late, accept only a 1-minute window.
  return [slot.start_utc, slot.end_utc].some(iso => {
    const delta = Date.parse(iso) - lead - nowMs;
    return delta <= 0 && delta > -60_000;
  });
}

export function kyivDate(iso) {
  const parts = dateFormatter.formatToParts(new Date(iso));
  const p = Object.fromEntries(parts.filter(x => x.type !== 'literal').map(x => [x.type,x.value]));
  return `${p.year}-${p.month}-${p.day}`;
}
