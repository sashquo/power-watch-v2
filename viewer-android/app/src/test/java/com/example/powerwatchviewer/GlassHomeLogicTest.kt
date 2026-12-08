package com.example.powerwatchviewer

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class GlassHomeLogicTest {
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

    private fun forecast(s: ViewerState, hour: Int): GlassForecast {
        val now = at(hour).toEpochMilli()
        return glassForecast(s, s.status!!.getJSONArray("devices").getJSONObject(0), now,
            listOf(glassPlanDay(s.schedule, date, now), glassPlanDay(s.schedule, date.plusDays(1), now)))
    }

    @Test fun ordersOutageAndRestorationFromTheCurrentState() {
        val f = forecast(fixture(11, "POWER_ON"), 11)
        assertEquals(listOf("POWER_OFF", "POWER_ON"), f.events.map { it.state })
        assertEquals(listOf(at(13).toEpochMilli(), at(19).toEpochMilli()), f.events.map { it.at })
        assertEquals(.4f, f.remainingFraction(at(11).toEpochMilli())!!, .001f)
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
        assertTrue(late.pending(at(20).toEpochMilli()))
        assertTrue(late.events.all { it.at == null })
        val stale = fixture(16, "POWER_OFF")
        stale.status!!.getJSONArray("devices").getJSONObject(0).put("last_observed_at", at(15).toString())
        assertNull(forecast(stale, 16).target)
    }

    @Test fun summaryRequiresMeasurementsAndClipsThemAtTheClock() {
        val s = fixture(11, "POWER_ON")
        val now = at(11).toEpochMilli()
        val plan = glassPlanDay(s.schedule, date, now)
        val segments = s.timeline!!.getJSONArray("segments")
        segments.getJSONObject(0).put("start", at(7).toString()).put("end", at(18).toString())
        assertEquals(60.0, glassComparison(s.timeline, plan, now)!!.extraLight, .001)
        assertEquals(0.0, glassComparison(s.timeline, plan, now)!!.extraOutage, .001)
        assertNull(glassComparison(null, plan, now))
        assertNull(glassComparison(s.timeline, glassPlanDay(null, date, now), now))
    }

    @Test fun timelineKeepsRealBoundsAndLabelsDoNotOverlap() {
        val s = fixture(11, "POWER_ON")
        val plan = glassPlanDay(s.schedule, date, at(11).toEpochMilli())
        val ticks = glassBoundaryTicks(plan, glassPlanIntervals(plan))
        assertEquals(listOf("00:00", "03:30", "08:00", "13:00", "19:00", "24:00"), ticks.map { it.label })
        val placed = staggerGlassTicks(ticks, ticks.first().at, ticks.last().at, 260f, 5f, 3) { 45f }
        assertEquals(ticks.size, placed.size)
        assertTrue(placed.all { it.left >= 0 && it.left + 45f <= 260f })
        placed.groupBy { it.lane }.values.forEach { lane ->
            lane.sortedBy { it.left }.zipWithNext().forEach { (a, b) -> assertTrue(a.left + 50f <= b.left) }
        }
        val shortDay = LocalDate.parse("2026-03-29")
        val unknown = glassPlanDay(null, shortDay, at(11).toEpochMilli())
        val interval = glassPlanIntervals(unknown).single()
        assertEquals("UNKNOWN", interval.state)
        assertEquals(23 * 60 * 60_000L, interval.end - interval.start)
    }

    @Test fun scheduleLoadingKeepsTheCachedPlanOnlyForItsOwnDate() {
        val s = fixture(11, "POWER_ON")
        val now = at(11).toEpochMilli()
        val saved = glassPlanDay(s.schedule, date, now)
        val fallback = glassPlanDay(null, date, now, saved)
        assertTrue(glassPlanIntervals(fallback).any { it.state == "POWER_OFF" })
        assertFalse(fallback.getBoolean("schedule_verified"))
        assertTrue(saved.getBoolean("schedule_verified"))
        assertEquals("UNKNOWN", glassPlanIntervals(glassPlanDay(null, date.plusDays(1), now, saved)).single().state)
    }
}
