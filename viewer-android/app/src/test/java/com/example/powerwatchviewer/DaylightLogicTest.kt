package com.example.powerwatchviewer

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

class DaylightLogicTest {
    private val date="2026-11-04"
    private fun at(time: String)=LocalDate.parse(date).atTime(java.time.LocalTime.parse(time)).atZone(Kyiv).toInstant().toEpochMilli()
    private fun iso(n: Long)=Instant.ofEpochMilli(n).toString()
    private fun slot(a: String,b: String)=JSONObject().put("status","ScheduleApplies").put("start_utc",iso(at(a))).put("end_utc",iso(at(b)))
    private fun plan(now: Long)=JSONObject().put("state","FRESH").put("fetched_at",iso(now)).put("days",JSONArray().put(JSONObject().put("date_local",date).put("status","ScheduleApplies"))).put("slots",JSONArray().put(slot("10:00","15:30")).put(slot("18:30","23:00")))
    private fun device(now: Long,state: String="POWER_OFF")=JSONObject().put("effective_state",state).put("last_observed_at",iso(now))
    private fun day(now: Long,start: String="08:44",state: String="POWER_OFF")=JSONObject().put("date_local",date).put("start",iso(at("00:00"))).put("end",iso(at("00:00")+86400000)).put("segments",JSONArray().put(JSONObject().put("state",state).put("start",iso(at(start))).put("end",iso(now))))

    @Test fun aNewEcoFlowReadingCannotBridgeAnOldOutageAcrossASignalGap() {
        val now = at("15:40")
        val eco = device(now).put("device_id","ecoflow-usb").put("fresh_for_s",150)
        val stale = day(now-150001)
        assertNotNull(currentRun(day(now-150000),eco,now))
        assertNull(currentRun(stale,eco,now))
        assertNull(daylightTarget(plan(now),eco,stale,now))
        assertNotNull(currentRun(stale,device(now),now))
    }

    @Test fun activePublishedWindowKeepsItsExactBoundaries() {
        val now = at("12:00")
        val published = dayWithSchedule(null, plan(now), date, now)!!
        val remaining = dayPlanPeriods(published, now).filter { it.state == "POWER_OFF" }
        assertEquals(listOf(at("10:00") to at("15:30"), at("18:30") to at("23:00")), remaining.map { it.start to it.end })
        assertTrue(dayPlanPeriods(published, at("15:30")).none { it.start == at("10:00") })
    }

    @Test fun scheduleWithoutSensorTimelineKeepsTheFactUnknown() {
        val now = at("12:00")
        val published = dayWithSchedule(null, plan(now), date, now)!!
        assertEquals("current", published.getString("plan_basis"))
        assertTrue(chartIntervals(published, emptyList(), false).all { it.state == "UNKNOWN" })
        assertNull(dayWithSchedule(null, plan(now), "2026-11-05", now))
    }

    @Test fun deadlineSurvivesItsEndAndProgressSaturatesWhileSensorStillOff() {
        val now=at("15:31");val t=daylightTarget(plan(now),device(now),day(now),now)!!
        assertEquals(at("15:30"),t.at);assertTrue(t.late);assertEquals("−1 хв",signedCountdown(t,now));assertEquals(1f,t.fraction(now)!!,0.0001f)
        val before=at("15:15");val b=daylightTarget(plan(before),device(before),day(before),before)!!
        assertFalse(b.late);assertTrue(b.fraction(before)!! in .9f..1f)
    }
    @Test fun continuousOutageUsesTheActiveWindowAndRestartsTheDelayAfterItsEnd() {
        fun targetAt(time: String): DaylightTarget {
            val now = at(time)
            return daylightTarget(plan(now),device(now),day(now),now)!!
        }

        val before = targetAt("18:29")
        assertEquals(at("15:30"),before.at)
        assertTrue(before.late)

        val start = targetAt("18:30")
        assertEquals(at("23:00"),start.at)
        assertEquals(at("18:30"),start.from)
        assertEquals(0f,start.fraction(at("18:30"))!!,0.0001f)
        val during = targetAt("19:00")
        assertEquals(at("23:00"),during.at)
        assertFalse(during.late)
        assertFalse(during.awaitingSensor)
        assertEquals(1f/9f,during.fraction(at("19:00"))!!,0.0001f)

        val end = targetAt("23:00")
        assertEquals(at("23:00"),end.at)
        assertFalse(end.late)
        val after = targetAt("23:01")
        assertEquals(at("23:00"),after.at)
        assertTrue(after.late)
        assertEquals("−1 хв",signedCountdown(after,at("23:01")))
    }
    @Test fun anotherPlannedWindowAlsoClearsTheWaitForSensorAfterTheOldDeadline() {
        val now = at("18:30")
        val last = at("18:29")
        val target = daylightTarget(plan(now),device(last),null,now)!!
        assertEquals(at("23:00"),target.at)
        assertFalse(target.late)
        assertFalse(target.awaitingSensor)
    }
    @Test fun changedPlanReplacesDeadlineAndEarlyRestorationSkipsActiveOutage() {
        val now=at("15:31");val p=plan(now);p.getJSONArray("slots").getJSONObject(0).put("end_utc",iso(at("16:00")))
        assertFalse(daylightTarget(p,device(now),day(now),now)!!.late)
        val early=at("14:30");val on=daylightTarget(plan(early),device(early,"POWER_ON"),day(early,"14:00","POWER_ON"),early)!!
        assertEquals(at("18:30"),on.at);assertFalse(on.restoring)
    }
    @Test fun unrelatedLaterOutageCannotInheritOldRestorationDeadline() {
        val now=at("16:10")
        assertNull(daylightTarget(plan(now),device(now),day(now,"16:00"),now))
    }
    @Test fun waitingObservationStaleSensorAndFutureSensorNeverClaimDelay() {
        val now=at("15:31");val old=at("15:29")
        val t=daylightTarget(plan(now),device(old),day(old),now)!!
        assertTrue(t.awaitingSensor);assertFalse(t.late)
        assertNull(daylightTarget(plan(now),device(now-16*60000),day(now),now))
        assertNull(daylightTarget(plan(now),device(now+1),day(now),now))
        assertNull(daylightTarget(plan(now).put("state","STALE"),device(now),day(now),now))
    }
    @Test fun onBeforeScheduledOutageCanShowMissedOffButNewOnEpisodeCannot() {
        val now=at("10:02");val t=daylightTarget(plan(now),device(now,"POWER_ON"),day(now,"08:00","POWER_ON"),now)!!
        assertTrue(t.late);assertFalse(t.restoring);assertEquals(at("10:00"),t.at)
    }
    @Test fun currentLabelDoesNotChangeMeasuredBoundAndRejectsNewTransitionAfterCachedRun() {
        val now=at("15:00");val d=day(now-60000);val device=device(now)
        assertEquals(now-60000,currentRun(d,device,now)!!.end)
        device.put("last_transition_at",iso(now));assertNull(currentRun(d,device,now))
        assertEquals(now-60000,timestamp(d.getJSONArray("segments").getJSONObject(0).getString("end")))
    }
    @Test fun analyticsUsesCommonTrueDurationScaleAndMissingIsNotZero() {
        val a=JSONObject().put("date_local","2026-10-25");val b=JSONObject().put("date_local",date)
        assertEquals(1500.0,dailyScale(listOf(a,b)),.001)
        assertEquals(.5f,durationFraction(750.0,1500.0)!!,.0001f);assertNull(durationFraction(null,1500.0));assertEquals(0f,durationFraction(0.0,1500.0)!!,0f)
        val days=datedAnalytics(null,7,date);assertEquals(7,days.size);assertTrue(days.all {it.nullableNumber("actual_outage_minutes")==null&&it.nullableNumber("planned_outage_minutes")==null})
    }
    @Test fun changesKeepOnlyMovedBoundaryAndNeverInventPreviousPublication() {
        val c=JSONObject().put("type","shift").put("before",JSONArray().put(slot("19:00","23:00"))).put("after",JSONArray().put(slot("18:30","23:00")))
        val d=JSONObject().put("date_local",date).put("changes",JSONArray().put(c))
        assertEquals(ChangeTimes("19:00","18:30","shift"),changeTimes(d).single())
        d.put("changes",JSONArray().put(JSONObject().put("type","published")))
        assertNull(changeTimes(d).single().before)
    }
    @Test fun delayedReminderUsesDeliveryTimeInsteadOfOriginalLeadAndKeepsAbsoluteBody() {
        val r=CachedReminder("TEST",at("15:15"),at("10:00"),at("15:30"),"soon-end","TEST")
        assertEquals("🟢 Увімкнуть через 15 хв",localReminderTitle(r,at("15:15")))
        assertEquals("🟢 Увімкнуть через 12 хв",localReminderTitle(r,at("15:18")))
        assertEquals("За графіком · 15:30",localReminderBody(r,at("15:18")))
        assertEquals("🔴 Вимкнуть через 1 год",localReminderTitle(r.copy(kind="hour-start",start=at("16:18")),at("15:18")))
    }
    @Test fun graphicPlanOnUnknownAndFutureActualNeverBecomeOff() {
        val now=at("15:31");val d=day(now).put("day_status","ScheduleApplies")
        val item=slot("16:00","18:30").put("state","POWER_ON")
        assertTrue(intervalGraphic(d,item,true,now).plan.all {it.state=="POWER_ON"})
        item.put("state","UNKNOWN");assertTrue(intervalGraphic(d,item,true,now).plan.all {it.state=="UNKNOWN"})
        d.put("day_status","EmergencyShutdowns");item.put("state","POWER_OFF")
        assertEquals("UNKNOWN",planIntervalState(d,item));assertTrue(intervalGraphic(d,item,true,now).plan.all {it.state=="UNKNOWN"})
        val actual=JSONObject().put("start",iso(at("16:00"))).put("end",iso(at("18:00"))).put("state","POWER_OFF")
        assertTrue(intervalGraphic(d,actual,false,now).actual.all {it.state=="UNKNOWN"})
    }

    @Test fun midnightDelayRequiresContinuityAndAnUnchangedPreviousBulletin() {
        val midnight = at("00:00") + 86400000
        val now = midnight + 60000
        val p = plan(now).put("source_updated_at", iso(at("12:00")))
        p.getJSONArray("days").put(JSONObject().put("date_local", "2026-11-05").put("status","NoOutages"))
        val next = graphicDay(JSONObject().put("date_local","2026-11-05"))
            .put("segments",JSONArray().put(JSONObject().put("start",iso(midnight)).put("end",iso(now)).put("state","POWER_OFF")))
        val d = device(now)
        assertNull(daylightTarget(p,d,next,now))
        d.put("current_state_since",iso(at("19:00")))
        assertEquals(at("23:00"),daylightTarget(p,d,next,now)?.at)
        assertTrue(daylightTarget(p,d,next,now)?.late == true)
        assertEquals(midnight,currentRun(next,d,now)?.start)
        p.put("source_updated_at",iso(now))
        assertNull(daylightTarget(p,d,next,now))
        p.put("source_updated_at",iso(at("12:00")))
        next.getJSONArray("segments").getJSONObject(0).put("start",iso(midnight+5000))
        assertNull(daylightTarget(p,d,next,now))
    }
}
