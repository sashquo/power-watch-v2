import test from 'node:test';
test('Impossible and repeated-hour Kyiv schedule times fail closed',()=>{
  assert.throws(()=>kyivMinuteToUtc('2026-02-30',0));
  assert.throws(()=>kyivMinuteToUtc('2026-03-29',210));
  assert.throws(()=>kyivMinuteToUtc('2026-10-25',210));
});
import assert from 'node:assert/strict';
import { kyivMinuteToUtc, parsePlannedResponse, shouldSendThirtyMinuteReminder } from '../src/schedule.js';

test('Kyiv winter UTC+2', () => {
  assert.equal(kyivMinuteToUtc('2026-01-10', 14 * 60),'2026-01-10T12:00:00.000Z');
});
test('Kyiv summer UTC+3', () => {
  assert.equal(kyivMinuteToUtc('2026-10-08', 14 * 60),'2026-10-08T11:00:00.000Z');
});
test('end of day midnight maps next day', () => {
  assert.equal(kyivMinuteToUtc('2026-10-08', 1440),'2026-10-08T21:00:00.000Z');
});
test('YASNO active and tentative parsed but only definite slots', () => {
  const api = { '1.2': { updatedOn: '2026-10-08T07:00:00Z',
    today: { date: '2026-10-08T00:00:00+03:00', status: 'ScheduleApplies', slots: [
      {start:0,end:840,type:'NotPlanned'}, {start:840,end:1080,type:'Definite'}]},
    tomorrow: { date: '2026-10-09T00:00:00+03:00', status: 'WaitingForSchedule', slots: [
      {start:600,end:750,type:'Definite'}]}
  }};
  const result = parsePlannedResponse(api,'1.2');
  assert.equal(result.slots.length,2);
  assert.equal(result.days.length,2);
  assert.equal(result.days[1].status,'WaitingForSchedule');
  assert.equal(result.slots[0].start_utc,'2026-10-08T11:00:00.000Z');
  assert.equal(result.slots[1].status,'WaitingForSchedule');
});
test('Unknown YASNO status fails closed', () => {
  assert.throws(() => parsePlannedResponse({'1.1':{today:{date:'2026-10-08',slots:[],status:'Unknown'},tomorrow:{date:'2026-10-09',slots:[],status:'ScheduleApplies'}}},'1.1'));
});
test('No reminder on tentative or emergency', () => {
  assert.equal(shouldSendThirtyMinuteReminder({status:'EmergencyShutdowns',start_utc:'2026-10-08T11:00:00Z',end_utc:'2026-10-08T14:00:00Z'},Date.parse('2026-10-08T10:30:00Z')),false);
  assert.equal(shouldSendThirtyMinuteReminder({status:'WaitingForSchedule',start_utc:'2026-10-08T11:00:00Z',end_utc:'2026-10-08T14:00:00Z'},Date.parse('2026-10-08T10:30:00Z')),false);
});
test('Reminder in matching minute only', () => {
  const s={status:'ScheduleApplies',start_utc:'2026-10-08T11:00:00Z',end_utc:'2026-10-08T14:00:00Z'};
  assert.equal(shouldSendThirtyMinuteReminder(s,Date.parse('2026-10-08T10:30:10Z')),true);
  assert.equal(shouldSendThirtyMinuteReminder(s,Date.parse('2026-10-08T10:29:00Z')),false);
});
