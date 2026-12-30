package com.example.powerwatchviewer

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class DashboardDayTest {
    @Test fun coldStartAllowsNotificationDetailsButRejectsAnotherScopeOrNewerStatus() {
        val start = ViewerState(connected = true, deviceId = "A", group = "TEST", selectedDate = "2026-12-08")
        val detail = start.copy(changeDetail = JSONObject().put("id", "TEST-old"))
        assertTrue(detail.acceptsRestore(start))
        assertFalse(detail.copy(status = JSONObject()).acceptsRestore(start))
        assertFalse(detail.copy(deviceId = "B").acceptsRestore(start))
        assertFalse(detail.copy(group = "OTHER").acceptsRestore(start))
        assertFalse(detail.copy(connected = false).acceptsRestore(start))
        assertFalse(detail.copy(server = "https://example.invalid").acceptsRestore(start))
        assertFalse(detail.copy(selectedDate = "2026-12-09").acceptsRestore(start))
    }

    private val date = LocalDate.parse("2026-12-08")
    private fun at(hour: Int, minute: Int = 0, day: LocalDate = date) =
        day.atTime(hour, minute).atZone(Kyiv).toInstant()

    private fun fixture(nowHour: Int, state: String, tomorrow: Boolean = false): ViewerState {
        val now = at(nowHour)
        val start = if (state == "POWER_ON") at(8) else at(13, 33)
        fun slot(a: java.time.Instant, b: java.time.Instant) = JSONObject()
            .put("start_utc", a.toString()).put("end_utc", b.toString()).put("status", "ScheduleApplies")
        fun day(d: LocalDate) = JSONObject().put("date_local", d.toString()).put("status", "ScheduleApplies")
        val days = JSONArray().put(day(date))
        val slots = JSONArray().put(slot(at(3, 30), at(8))).put(slot(at(13), at(19)))
        if (tomorrow) {
            val next = date.plusDays(1)
            days.put(day(next))
            slots.put(slot(at(3, day = next), at(8, day = next)))
        }
        val schedule = JSONObject().put("state", "FRESH").put("fetched_at", now.toString())
            .put("days", days).put("slots", slots)
        val device = JSONObject().put("device_id", "TEST").put("effective_state", state)
            .put("last_transition_at", start.toString()).put("last_observed_at", now.toString())
        val timeline = graphicDay(JSONObject().put("date_local", date.toString()))
            .put("segments", JSONArray().put(JSONObject().put("state", state)
                .put("start", start.toString()).put("end", now.toString())))
        return ViewerState(schedule = schedule, timeline = timeline, deviceId = "TEST", group = "TEST",
            status = JSONObject().put("sensor_schedule_group", "TEST").put("devices", JSONArray().put(device)))
    }

    private fun forecast(s: ViewerState, hour: Int): HomeForecast {
        val now = at(hour).toEpochMilli()
        return homeForecast(s, s.status!!.getJSONArray("devices").getJSONObject(0), now,
            listOf(homePlanDay(s.schedule, date, now), homePlanDay(s.schedule, date.plusDays(1), now)))
    }

    @Test fun ordersOutageAndRestorationFromTheCurrentState() {
        val f = forecast(fixture(11, "POWER_ON"), 11)
        assertEquals(listOf("POWER_OFF", "POWER_ON"), f.events.map { it.state })
        assertEquals(listOf(at(13).toEpochMilli(), at(19).toEpochMilli()), f.events.map { it.at })
    }

    @Test fun restorationDoesNotAssumeAnotherOutageAtMidnight() {
        val missing = forecast(fixture(16, "POWER_OFF"), 16)
        assertEquals(at(19).toEpochMilli(), missing.events.first().at)
        assertNull(missing.events.last().at)
        val known = forecast(fixture(16, "POWER_OFF", tomorrow = true), 16)
        assertEquals(at(3, day = date.plusDays(1)).toEpochMilli(), known.events.last().at)
    }

    @Test fun passedBoundaryWaitsAndAStaleSensorHasNoCountdown() {
        val late = forecast(fixture(20, "POWER_OFF"), 20)
        assertTrue(late.target!!.late)
        assertTrue(late.events.all { it.at == null })
        val stale = fixture(16, "POWER_OFF")
        stale.status!!.getJSONArray("devices").getJSONObject(0).put("last_observed_at", at(15).toString())
        assertNull(forecast(stale, 16).target)
    }

    @Test fun dialAndBalanceKeepMeasuredGapsAndClipThePlanAtTheClock() {
        val s = fixture(11, "POWER_ON")
        val now = at(11).toEpochMilli()
        val plan = homePlanDay(s.schedule, date, now)
        val segments = s.timeline!!.getJSONArray("segments")
        segments.getJSONObject(0).put("start", at(7).toString()).put("end", at(18).toString())
        val arc = dashboardDay(plan, s.timeline, null, now)
        assertEquals(4 * 3_600_000L, arc.light)
        assertEquals(0L, arc.outage)
        assertEquals(7 * 3_600_000L, arc.unmeasured)
        assertEquals(listOf("UNKNOWN", "POWER_ON"), arc.actual.map { it.state })
        assertEquals(now, arc.actual.last().end)
        assertEquals(now, arc.planned.first().start)
        assertEquals(listOf("POWER_ON", "POWER_OFF", "POWER_ON"), arc.planned.map { it.state })
        assertFalse(dashboardDay(plan, null, null, now).hasMeasurements)
    }

    @Test fun balanceAddsOnlyTheUnelapsedPartOfTheActualScheduleToTheMeasuredHours() {
        val s = fixture(16, "POWER_OFF")
        val now = at(16).toEpochMilli()
        val plan = homePlanDay(s.schedule, date, now)
        val timeline = s.timeline!!.put("measured_until", at(15, 33).toString())
        val day = dashboardDay(plan, timeline, null, now)
        val summary = dashboardBalance(day, plan.optBoolean("schedule_verified"), "TEST")
        val hour = 3_600_000L
        assertEquals(2 * hour, summary.outage.measured)
        assertEquals(0L, summary.light.measured)
        assertEquals(3 * hour, summary.outage.remaining)
        assertEquals(5 * hour, summary.light.remaining)
        assertEquals(5 * hour, summary.outage.total(day.elapsed))
        assertEquals(14 * hour, summary.unmeasured)
    }

    @Test fun stalePlanAndOtherSensorDataAreUnavailableWithoutInventingZeroes() {
        val s = fixture(16, "POWER_OFF")
        val now = at(16).toEpochMilli()
        val stale = s.schedule!!.put("fetched_at", at(15).toString())
        val plan = homePlanDay(stale, date, now, s.timeline)
        val day = dashboardDay(plan, s.timeline!!.put("device_id", "OTHER"), null, now)
        val summary = dashboardBalance(day, plan.optBoolean("schedule_verified"), "TEST")
        assertNull(summary.light.measured)
        assertNull(summary.outage.measured)
        assertNull(summary.light.remaining)
        assertNull(summary.outage.remaining)
        assertNull(summary.outage.total(day.elapsed))
        assertEquals(day.elapsed, summary.unmeasured)
    }

    @Test fun freshNoOutagePlanKeepsTheFullRemainingTimeOnBothKyivDstDayLengths() {
        for ((value, hours) in listOf("2026-03-29" to 23, "2026-10-25" to 25)) {
            val date = LocalDate.parse(value)
            val now = at(0, day = date).toEpochMilli()
            val plan = graphicDay(JSONObject().put("date_local", value)).put("day_status", "NoOutages")
            val day = dashboardDay(plan, null, null, now)
            val summary = dashboardBalance(day, true, "")
            assertEquals(hours * 3_600_000L, summary.dayLength)
            assertEquals(summary.dayLength, summary.light.remaining)
            assertEquals(summary.dayLength, summary.light.total(day.elapsed))
            assertEquals(0L, summary.outage.remaining)
        }
    }

    @Test fun dialUsesBothKyivDstDayLengths() {
        for ((day, hours) in listOf("2026-03-29" to 23, "2026-10-25" to 25)) {
            val date = LocalDate.parse(day)
            val now = at(11, day = date).toEpochMilli()
            val plan = homePlanDay(null, date, now)
            val arc = dashboardDay(plan, null, null, now)
            assertEquals(hours * 3_600_000L, arc.end - arc.start)
            assertEquals("UNKNOWN", arc.planned.single().state)
            assertEquals(arc.elapsed, arc.unmeasured)
        }
    }

    @Test fun dialTicksStayAtLocalClockBoundariesOnShortAndLongDays() {
        for ((dateValue, hours) in listOf("2026-03-29" to 23, "2026-10-25" to 25)) {
            val day = LocalDate.parse(dateValue)
            val start = at(0, day = day).toEpochMilli()
            val end = at(0, day = day.plusDays(1)).toEpochMilli()
            val ticks = dashboardDialTicks(start, end)
            assertEquals(hours * 6, ticks.size)
            assertEquals(hours, ticks.count { it.hourMark })
            assertTrue(ticks.zipWithNext().all { (a, b) -> b.at - a.at == 10 * 60_000L })
            val labeled = ticks.filter { it.labelHour != null }
            assertEquals(listOf(0, 6, 12, 18), labeled.map { it.labelHour })
            assertEquals(listOf(0, 6, 12, 18).map { at(it, day = day).toEpochMilli() }, labeled.map { it.at })
            val localHours = ticks.filter { it.hourMark }.map { java.time.Instant.ofEpochMilli(it.at).atZone(Kyiv).hour }
            assertEquals(if (hours == 23) 0 else 2, localHours.count { it == 3 })
        }
    }

    @Test fun scheduleLoadingKeepsTheCachedPlanOnlyForItsOwnDate() {
        val s = fixture(11, "POWER_ON")
        val now = at(11).toEpochMilli()
        val saved = homePlanDay(s.schedule, date, now)
        val fallback = homePlanDay(null, date, now, saved)
        assertTrue(homePlanIntervals(fallback).any { it.state == "POWER_OFF" })
        assertFalse(fallback.getBoolean("schedule_verified"))
        assertTrue(saved.getBoolean("schedule_verified"))
        assertEquals("UNKNOWN", homePlanIntervals(homePlanDay(null, date.plusDays(1), now, saved)).single().state)
    }

    @Test fun liveRunDoesNotColorOrCountTheUnmeasuredTail() {
        val s = fixture(16, "POWER_OFF")
        val now = at(16).toEpochMilli()
        val observed = at(15, 58).toEpochMilli()
        val device = s.status!!.getJSONArray("devices").getJSONObject(0)
        device.put("last_observed_at", at(15, 58).toString())
        s.timeline!!.getJSONArray("segments").getJSONObject(0).put("end", at(15, 58).toString())
        val arc = dashboardDay(homePlanDay(s.schedule, date, now), s.timeline, device, now)
        val current = arc.actual.first { it.state == "POWER_OFF" }
        assertTrue(arc.active(current))
        assertEquals(observed, current.end)
        assertEquals(observed - at(13, 33).toEpochMilli(), arc.outage)
        assertEquals("UNKNOWN", arc.actual.last().state)
        assertEquals(now, arc.actual.last().end)
    }

    @Test fun anotherDeviceNeverBecomesTheCurrentObservationOrTheMeasuredPeriod() {
        val s = fixture(16, "POWER_OFF")
        val now = at(16).toEpochMilli()
        val d = s.status!!.getJSONArray("devices").getJSONObject(0)
        val foreign = s.timeline!!.put("device_id","OTHER")
        val day = dashboardDay(homePlanDay(s.schedule,date,now),foreign,d,now)
        assertFalse(day.hasMeasurements)
        assertNull(day.run)
        assertNull(currentRun(foreign,d,now))
    }
}
