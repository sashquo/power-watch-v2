package com.example.powerwatchviewer

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime

class HomeDaySummaryTest {
    private val date = LocalDate.parse("2026-12-08")
    private val hour = 3_600_000L
    private fun at(clock: String, day: LocalDate = date): Long =
        day.atTime(LocalTime.parse(clock)).atZone(Kyiv).toInstant().toEpochMilli()
    private fun iso(time: Long): String = Instant.ofEpochMilli(time).toString()
    private fun window(start: String, end: String): Pair<Long, Long> = at(start) to at(end)

    private fun plan(
        date: LocalDate, checked: Long, vararg outages: Pair<Long, Long>,
        verified: Boolean = true, status: String = if (outages.isEmpty()) "NoOutages" else "ScheduleApplies"
    ): JSONObject = graphicDay(JSONObject().put("date_local", date.toString())
        .put("schedule_verified", verified).put("schedule_checked_at", iso(checked))
        .put("day_status", status).put("planned", JSONArray(outages.map { (start, end) ->
            JSONObject().put("start_utc", iso(start)).put("end_utc", iso(end)).put("status", "ScheduleApplies")
        })))

    private fun segment(start: Long, end: Long, state: String) =
        JSONObject().put("start", iso(start)).put("end", iso(end)).put("state", state)

    private fun day(
        now: Long,
        current: JSONObject,
        vararg recorded: JSONObject,
        date: LocalDate = this.date,
        device: JSONObject? = null
    ): DashboardDay = dashboardDay(current, JSONObject().put("date_local", date.toString())
        .put("segments", JSONArray(recorded.toList())), device, now)

    @Test fun countsOneTwoAndThreeFullDayOutagesAndOnlyTheirFutureParts() {
        val now = at("10:00")
        for ((windows, expected) in listOf(
            listOf(window("08:00", "12:00")) to (4L to 2L),
            listOf(window("08:00", "12:00"), window("14:00", "17:00")) to (7L to 5L),
            listOf(window("01:00", "04:00"), window("08:00", "12:00"), window("14:00", "17:00")) to (10L to 5L)
        )) {
            val current = plan(date, now, *windows.toTypedArray())
            val summary = homeDaySummary(day(now,current), current, HomeDayBaseline(current,false))
            assertEquals(expected.first * hour, summary.initialOutageMs)
            assertEquals(expected.second * hour, summary.remainingOutageMs)
            assertEquals((14 - expected.second) * hour, summary.remainingLightMs)
            assertNull(summary.actualOutageMs)
        }
    }

    @Test fun noonRevisionChangesOnlyRemainingTimesAndPreservesTheFirstPublicationLabel() {
        val now = at("12:00")
        val baselinePlan = plan(date, at("00:00"), window("08:00", "14:00"), window("18:00", "22:00"))
        val firstCurrent = plan(date, now, window("08:00", "14:00"), window("18:00", "22:00"))
        val nextCurrent = plan(date, now, window("09:00", "15:00"), window("19:00", "20:00"))
        val facts = arrayOf(segment(at("00:00"),at("09:00"),"POWER_ON"),
            segment(at("09:00"),at("12:00"),"POWER_OFF"))
        val baseline = HomeDayBaseline(baselinePlan,true)
        val first = homeDaySummary(day(now,firstCurrent,*facts),firstCurrent,baseline)
        val next = homeDaySummary(day(now,nextCurrent,*facts),nextCurrent,baseline)
        assertEquals(10 * hour, first.initialOutageMs)
        assertEquals(first.initialOutageMs, next.initialOutageMs)
        assertTrue(next.firstPublicationFallback)
        assertEquals(3 * hour, next.actualOutageMs)
        assertEquals(first.actualOutageMs, next.actualOutageMs)
        assertEquals(6 * hour, first.remainingOutageMs)
        assertEquals(4 * hour, next.remainingOutageMs)
        assertEquals(8 * hour, next.remainingLightMs)
    }

    @Test fun anOutageCrossingMidnightCountsOnlyItsSliceForEachDay() {
        val tomorrow = date.plusDays(1)
        val seam = at("22:00") to at("03:00",tomorrow)
        val tonight = at("23:00")
        val morning = at("01:00",tomorrow)
        val firstPlan = plan(date,tonight,seam)
        val secondPlan = plan(tomorrow,morning,seam)
        val first = homeDaySummary(day(tonight,firstPlan,segment(seam.first,tonight,"POWER_OFF")),
            firstPlan,HomeDayBaseline(firstPlan,false))
        val second = homeDaySummary(day(morning,secondPlan,segment(seam.first,morning,"POWER_OFF"),date=tomorrow),
            secondPlan,HomeDayBaseline(secondPlan,false))
        assertEquals(2 * hour, first.initialOutageMs)
        assertEquals(hour, first.remainingOutageMs)
        assertEquals(0L, first.remainingLightMs)
        assertEquals(3 * hour, second.initialOutageMs)
        assertEquals(hour, second.actualOutageMs)
        assertEquals(2 * hour, second.remainingOutageMs)
        assertEquals(21 * hour, second.remainingLightMs)
    }

    @Test fun factsCountOnlyMeasuredPowerAndNeverExtendTheCurrentOutageThroughAGap() {
        val now = at("12:00")
        val stopped = at("11:50")
        val current = plan(date,now,window("08:00","10:00"))
        val device = JSONObject().put("effective_state","POWER_OFF").put("last_observed_at",iso(stopped))
            .put("last_transition_at",iso(at("10:00")))
        val facts = day(now,current,segment(at("08:00"),at("09:00"),"POWER_ON"),
            segment(at("10:00"),stopped,"POWER_OFF"),device=device)
        assertEquals(stopped, facts.run?.end)
        val summary = homeDaySummary(facts,current,HomeDayBaseline(current,false))
        assertEquals(110 * 60_000L, summary.actualOutageMs)
        assertEquals(0L, summary.remainingOutageMs)
        assertEquals(12 * hour, summary.remainingLightMs)
        assertTrue(facts.unmeasured > 0)
    }

    @Test fun aMeasuredDayWithoutOutagesReportsZeroEvenWhenThePlanSaysPowerOff() {
        val now = at("10:00")
        val current = plan(date,now,window("08:00","12:00"))
        val measured = day(now,current,segment(at("00:00"),now,"POWER_ON"))
        val summary = homeDaySummary(measured,current,HomeDayBaseline(current,false))
        assertEquals(0L, summary.actualOutageMs)
        assertEquals(2 * hour, summary.remainingOutageMs)
        assertEquals(12 * hour, summary.remainingLightMs)
        assertFalse(summary.firstPublicationFallback)
    }

    @Test fun onlySensorSegmentsBeforeTheTimelineCutoffCountEvenInAnOlderCachedResponse() {
        val now = at("12:00")
        val cutoff = at("10:00")
        val current = plan(date,now)
        val timeline = JSONObject().put("date_local",date.toString()).put("measured_until",iso(cutoff))
            .put("segments",JSONArray(listOf(segment(at("00:00"),at("09:00"),"POWER_ON"),
                segment(at("09:00"),now,"POWER_OFF"))))
        val summary = homeDaySummary(dashboardDay(current,timeline,null,now),current,null)
        assertEquals(hour,summary.actualOutageMs)
        assertEquals(2 * hour,summary.unmeasuredMs)
    }

    @Test fun missingStaleAndUnconfirmedForecastsPreserveMeasuredOutageAndBaseline() {
        val now = at("11:00")
        val baselinePlan = plan(date,at("00:00"),window("08:00","13:00"))
        val baseline = HomeDayBaseline(baselinePlan,false)
        val candidates = listOf(
            plan(date,now,status="WaitingForSchedule"),
            plan(date,now,status="EmergencyShutdowns"),
            plan(date,now,status="UNKNOWN"),
            plan(date,now,status="ScheduleApplies"),
            plan(date,now,window("08:00","14:00"),verified=false),
            plan(date,now-hour,window("08:00","14:00")),
            plan(date,now+hour,window("08:00","14:00"))
        )
        for (current in candidates) {
            val measured = day(now,current,segment(at("08:00"),at("09:00"),"POWER_OFF"))
            val summary = homeDaySummary(measured,current,baseline)
            assertEquals(hour, summary.actualOutageMs)
            assertEquals(5 * hour, summary.initialOutageMs)
            assertNull(summary.remainingLightMs)
            assertNull(summary.remainingOutageMs)
        }
        val current = plan(date,now)
        val noInitial = homeDaySummary(day(now,current),current,null)
        assertNull(noInitial.initialOutageMs)
        assertNull(noInitial.actualOutageMs)
        assertEquals(0L, noInitial.remainingOutageMs)
        assertEquals(13 * hour, noInitial.remainingLightMs)
    }

    @Test fun dstDaysUseTrueElapsedMidnightToMidnightDuration() {
        for ((dayDate, length) in listOf(LocalDate.parse("2026-03-29") to 23, LocalDate.parse("2026-10-25") to 25)) {
            val midnight = at("00:00",dayDate)
            val nextMidnight = at("00:00",dayDate.plusDays(1))
            val now = midnight + hour
            val current = plan(dayDate,now,midnight to nextMidnight)
            val summary = homeDaySummary(day(now,current,date=dayDate),current,HomeDayBaseline(current,false))
            assertEquals(length * hour, summary.initialOutageMs)
            assertEquals((length - 1) * hour, summary.remainingOutageMs)
            assertEquals(0L, summary.remainingLightMs)
        }
    }

    @Test fun invalidAndWrongDaySchedulesCannotProduceZerosOrForecast() {
        val now = at("11:00")
        val valid = plan(date,now,window("08:00","13:00"))
        val invalid = JSONObject(valid.toString()).apply {
            getJSONArray("planned").put(JSONObject().put("start_utc","invalid").put("end_utc",iso(now)))
        }
        val summary = homeDaySummary(day(now,valid),invalid,HomeDayBaseline(invalid,true))
        assertNull(summary.initialOutageMs)
        assertNull(summary.remainingOutageMs)
        assertFalse(summary.firstPublicationFallback)
        val wrongDay = plan(date.plusDays(1),now)
        assertNull(homeDaySummary(day(now,valid),wrongDay,HomeDayBaseline(wrongDay,true)).initialOutageMs)
    }
}
