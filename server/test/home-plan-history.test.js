import assert from 'node:assert/strict';
import test from 'node:test';
import { loadHomePlanHistory } from '../src/home-plan-history.js';
import { readRoute } from '../src/viewer.js';
import { dayBounds } from '../src/analytics.js';
import { TestDB } from './database.js';

const group = '1.1';
const confirmed = (date, status = 'ScheduleApplies') => ({date_local:date, status});
const timestamp = (date, hours) => new Date(dayBounds(date)[0] + hours * 3_600_000).toISOString();
const outage = (date, from, to) => ({
  date_local:date, status:'ScheduleApplies', start_utc:timestamp(date,from), end_utc:timestamp(date,to)
});

function env() {
  return { DB:new TestDB(), YASNO_GROUP:group, YASNO_MAPPING_VERIFIED:'true' };
}

function version(db, id, fetchedAt, days, slots, subgroup = group) {
  return db.prepare(`INSERT INTO group_revisions(id,group_id,content_hash,fetched_at,source,days_json,slots_json)
    VALUES(?,?,?,?,'YASNO',?,?)`).bind(id, subgroup, id, fetchedAt, JSON.stringify(days), JSON.stringify(slots)).run();
}

test('Midnight pins the last known plan; latest meaningful changes compare confirmed versions within each day and group', async () => {
  const e = env(), yesterday = '2026-03-31', today = '2026-04-01', tomorrow = '2026-04-02';
  await version(e.DB, 'yesterday-empty', timestamp(yesterday,4), [confirmed(yesterday, 'NoOutages')], []);
  await version(e.DB, 'pre-midnight', timestamp(yesterday,20), [confirmed(today)], [outage(today,0,2)]);
  await version(e.DB, 'at-midnight', timestamp(today,0), [confirmed(today)], [outage(today,0,3)]);
  await version(e.DB, 'tentative', timestamp(today,1), [confirmed(today, 'WaitingForSchedule')], []);
  await version(e.DB, 'today-longer', timestamp(today,2), [confirmed(today)], [outage(today,0,4)]);
  await version(e.DB, 'other-group', timestamp(today,3), [confirmed(today)], [outage(today,0,11)], '2.2');
  await version(e.DB, 'tomorrow-published', timestamp(today,4), [confirmed(tomorrow)], [outage(tomorrow,4,8)]);
  await version(e.DB, 'both-shifted', timestamp(today,5), [confirmed(today), confirmed(tomorrow)], [outage(today,4,8), outage(tomorrow,6,10)]);
  await version(e.DB, 'identical', timestamp(today,6), [confirmed(today), confirmed(tomorrow)], [outage(today,4,8), outage(tomorrow,6,10)]);
  await version(e.DB, 'future-record', timestamp(today,12), [confirmed(today)], [outage(today,0,10)]);

  const result = await loadHomePlanHistory(e, today, Date.parse(timestamp(today,10)));
  assert.equal(result.group, group);
  assert.deepEqual(Object.keys(result.days), [yesterday,today,tomorrow]);
  assert.equal(result.days[yesterday].initial.first_publication_fallback, true);
  assert.deepEqual(result.days[yesterday].initial.planned, []);
  assert.equal(result.days[yesterday].change.kind, 'published');
  assert.equal(result.days[yesterday].change.delta_minutes, null);
  assert.equal(result.days[today].initial.first_publication_fallback, false);
  assert.equal(result.days[today].initial.planned[0].end_utc, timestamp(today,3));
  assert.deepEqual(result.days[today].change, {kind:'shifted',delta_minutes:0,detected_at:timestamp(today,5)});
  assert.equal(result.days[tomorrow].initial.planned[0].start_utc, timestamp(tomorrow,6));
  assert.deepEqual(result.days[tomorrow].change, {kind:'shifted',delta_minutes:0,detected_at:timestamp(today,5)});

  const midday = await loadHomePlanHistory(e, today, Date.parse(timestamp(today,3)));
  assert.deepEqual(midday.days[today].change, {kind:'duration_changed',delta_minutes:60,detected_at:timestamp(today,2)});
  assert.equal(midday.days[tomorrow].initial, null);
  const other = await loadHomePlanHistory({...e, SCHEDULE_CONTEXT:{group:'2.2'}}, today, Date.parse(timestamp(today,10)));
  assert.equal(other.days[today].initial.planned[0].end_utc, timestamp(today,11));
  assert.equal(other.days[today].initial.first_publication_fallback, true);
  assert.equal(other.days[yesterday].change, null);
});

test('Archive clips overnight intervals against the actual Kyiv DST day and skips invalid plan versions', async () => {
  const e = env(), date = '2026-10-25', previous = '2026-10-24';
  await version(e.DB, 'empty-active', timestamp(previous,20), [confirmed(date)], []);
  await version(e.DB, 'invalid-zero', timestamp(previous,21), [confirmed(date, 'NoOutages')], [outage(date,0,1)]);
  await version(e.DB, 'overnight', timestamp(date,1), [confirmed(previous), confirmed(date)], [
    outage(previous,22,26), outage(date,23,26)
  ]);
  await version(e.DB, 'restored-earlier', timestamp(date,3), [confirmed(date)], [outage(date,23,24)]);
  const {days} = await loadHomePlanHistory(e, date, Date.parse(timestamp(date,5)));
  assert.equal(days[date].initial.first_publication_fallback, true);
  assert.deepEqual(days[date].initial.planned, [
    {start_utc:timestamp(date,0),end_utc:timestamp(date,2)}, {start_utc:timestamp(date,23),end_utc:timestamp(date,25)}
  ]);
  assert.equal(days[date].change.delta_minutes, -180);
});

test('Timeline extension is opt-in and gives its own conditional ETag that changes at Kyiv midnight', async t => {
  const e = env(), date = '2026-04-01', past = '2026-03-30';
  t.mock.timers.enable({apis:['Date'], now:new Date(timestamp(date,23))});
  const base = 'https://viewer.test/v1/timeline?date=' + past;
  const read = (url, tag) => readRoute(new Request(url, {headers:tag ? {'If-None-Match':tag} : {}}), e);
  const regular = await read(base);
  assert.equal(Object.hasOwn(await regular.json(), 'home_plan_history'), false);
  const url = base + '&include=home_schedule';
  const included = await read(url, regular.headers.get('ETag'));
  const tag = included.headers.get('ETag');
  assert.equal(included.status, 200);
  assert.ok(Object.hasOwn((await included.json()).home_plan_history.days, '2026-04-01'));
  assert.equal((await read(url, tag)).status, 304);
  t.mock.timers.tick(3_600_000);
  const afterMidnight = await read(url, tag);
  assert.equal(afterMidnight.status, 200);
  assert.deepEqual(Object.keys((await afterMidnight.json()).home_plan_history.days), ['2026-04-01','2026-04-02','2026-04-03']);
});
