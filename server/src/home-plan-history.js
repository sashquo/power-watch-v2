import { dayBounds, nextDate } from './analytics.js';
import { defaultGroup } from './locations.js';
import { mergeIntervals } from './schedule.js';

const duration = slots => slots.reduce((total, slot) =>
  total + Date.parse(slot.end_utc) - Date.parse(slot.start_utc), 0);

function confirmedDayPlan(days, slots, date, [midnight, endOfDay]) {
  const dayStatus = days.find(day => day.date_local === date)?.status;
  if (dayStatus !== 'ScheduleApplies' && dayStatus !== 'NoOutages') return null;
  const previousDate = nextDate(date, -1);
  const windows = [];
  for (const slot of slots) {
    if (slot.date_local !== date && slot.date_local !== previousDate) continue;
    const start = Date.parse(slot.start_utc);
    const end = Date.parse(slot.end_utc);
    if (slot.date_local === previousDate && !(end > midnight)) continue;
    if (slot.status !== 'ScheduleApplies' || !Number.isFinite(start) || !Number.isFinite(end) || end <= start) return null;
    const clippedStart = Math.max(start, midnight);
    const clippedEnd = Math.min(end, endOfDay);
    if (clippedStart < clippedEnd) {
      windows.push({start_utc: new Date(clippedStart).toISOString(), end_utc: new Date(clippedEnd).toISOString()});
    }
  }
  if ((dayStatus === 'ScheduleApplies') !== (windows.length > 0)) return null;
  return { date_local: date, day_status: dayStatus, planned: mergeIntervals(windows) };
}

export async function loadHomePlanHistory(env, today, now) {
  const group = env.SCHEDULE_CONTEXT?.group ?? defaultGroup(env);
  const dates = [nextDate(today, -1), today, nextDate(today)];
  // Use version history instead of the notification feed: even the first stored revision,
  // and a confirmed plan separated by an unavailable revision, are valid comparison inputs.
  const table = group ? 'group_revisions' : 'schedule_revisions';
  const rows = (await env.DB.prepare(`
    SELECT r.fetched_at, r.days_json, r.slots_json
    FROM ${table} r
    WHERE ${group ? 'r.group_id=? AND' : ''} r.fetched_at<=? AND EXISTS (
      SELECT 1 FROM json_each(r.days_json) day
      WHERE json_extract(day.value, '$.date_local') BETWEEN ? AND ?
        AND json_extract(day.value, '$.status') IN ('ScheduleApplies','NoOutages'))
    ORDER BY r.fetched_at, r.rowid
  `).bind(...(group ? [group] : []), new Date(now).toISOString(), dates[0], dates[2]).all()).results;

  const days = Object.fromEntries(dates.map(date => {
    const bounds = dayBounds(date);
    return [date, {bounds, midnight: new Date(bounds[0]).toISOString(), initial: null, previous: null, change: null}];
  }));
  for (const row of rows) {
    const scheduleDays = JSON.parse(row.days_json);
    const scheduleSlots = JSON.parse(row.slots_json);
    for (const date of dates) {
      const day = days[date];
      const plan = confirmedDayPlan(scheduleDays, scheduleSlots, date, day.bounds);
      if (!plan) continue;
      if (!day.initial || row.fetched_at <= day.midnight) {
        day.initial = {
          ...plan, fetched_at: row.fetched_at, first_publication_fallback: row.fetched_at > day.midnight
        };
      }
      if (!day.previous) {
        day.change = {kind:'published', delta_minutes:null, detected_at:row.fetched_at};
      } else if (JSON.stringify(day.previous.planned) !== JSON.stringify(plan.planned)) {
        const delta = duration(plan.planned) - duration(day.previous.planned);
        day.change = {kind:delta ? 'duration_changed' : 'shifted', delta_minutes:delta / 60_000, detected_at:row.fetched_at};
      }
      day.previous = plan;
    }
  }
  return {group, days: Object.fromEntries(dates.map(date => [date, {initial:days[date].initial, change:days[date].change}]))};
}
