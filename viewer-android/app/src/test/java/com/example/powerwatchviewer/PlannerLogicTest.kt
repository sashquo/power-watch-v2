package com.example.powerwatchviewer

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

class PlannerLogicTest {
    private val date = "2026-12-07"
    private fun at(date: String, hour: Int) = LocalDate.parse(date).atTime(hour, 0).atZone(Kyiv).toInstant().toEpochMilli()
    private fun plan(): JSONObject {
        fun day(date: String, status: String) = JSONObject().put("date_local", date).put("status", status)
        val slots = JSONArray().put(JSONObject().put("status", "ScheduleApplies")
            .put("start_utc", Instant.ofEpochMilli(at("2026-12-08", 3)).toString())
            .put("end_utc", Instant.ofEpochMilli(at("2026-12-08", 8)).toString()))
        return JSONObject().put("state", "FRESH").put("fetched_at", Instant.ofEpochMilli(at(date, 22)).toString())
            .put("days", JSONArray().put(day(date, "NoOutages")).put(day("2026-12-08", "ScheduleApplies")))
            .put("slots", slots)
    }

    @Test fun upcomingAgendaJoinsTheNightWithoutInventingASwitchAtMidnight() {
        val periods = plannerPeriods(plan(), date, at(date, 22))
        assertEquals("POWER_ON", periods[0].state)
        assertEquals(at("2026-12-08", 3), periods[0].end)
        assertEquals("POWER_OFF", periods[1].state)
        assertEquals(at("2026-12-08", 3), periods[1].start)
        assertEquals(periods[0].end, timestamp(periods[0].item.getString("end_utc")))
    }

    @Test fun unpublishedTomorrowRemainsUnknown() {
        val schedule = plan()
        schedule.getJSONArray("days").getJSONObject(1).put("status", "WaitingForSchedule")
        val periods = plannerPeriods(schedule, date, at(date, 22))
        assertEquals("POWER_ON", periods.first().state)
        assertEquals(at("2026-12-08", 0), periods.first().end)
        assertTrue(periods.drop(1).all { it.state == "UNKNOWN" })
    }

    @Test fun selectedTomorrowShowsItsCompleteDayAndMissingDatesStayEmpty() {
        val periods = plannerPeriods(plan(), "2026-12-08", at(date, 22))
        assertEquals(at("2026-12-08", 0), periods.first().start)
        assertEquals(at("2026-12-09", 0), periods.last().end)
        assertTrue(plannerPeriods(plan(), "2026-12-06", at(date, 22)).isEmpty())
        assertTrue(plannerPeriods(null, date, at(date, 22)).isEmpty())
    }

    @Test fun timeLabelsKeepTomorrowAndKyivOffsetsExplicit() {
        assertEquals("23:00", plannerTime(at(date, 23), date))
        assertEquals("завтра 03:00", plannerTime(at("2026-12-08", 3), date))
    }

    @Test fun joinedNightDetailKeepsThePlanBeyondMidnightWithoutInventingSensorEvidence() {
        val now = at(date, 22)
        val schedule = plan()
        val period = plannerPeriods(schedule, date, now).first()
        val original = dayWithSchedule(null, schedule, date, now)!!
        original.put("segments", JSONArray().put(JSONObject()
            .put("start", Instant.ofEpochMilli(at(date, 0)).toString())
            .put("end", Instant.ofEpochMilli(now).toString()).put("state", "POWER_ON")))
        val detail = plannerDetailDay(original, period)
        val graphic = intervalGraphic(detail, period.item, true, now)
        assertEquals(period.end, graphic.to)
        assertEquals(period.end, graphic.plan.last().end)
        assertEquals("POWER_ON", graphic.plan.last().state)
        assertEquals(period.end, graphic.actual.last().end)
        assertEquals("UNKNOWN", graphic.actual.last().state)
        assertTrue(graphic.actual.filter { it.state != "UNKNOWN" }.all { it.end <= now })
        assertEquals(at("2026-12-08", 0), timestamp(original.getString("end")))
    }

    @Test fun longWindowAxesKeepDatesAndMinuteOffsetsAccurate() {
        val ticks = timelineTicks(at(date, 22), at("2026-12-08", 3), 393f, 1f)
        assertEquals("08.12 03:00", ticks.last().label)
        assertTrue(ticks.any { it.label == "24:00" })
        assertEquals("09.12 00:00", intervalClock(Instant.ofEpochMilli(at("2026-12-09", 0)).toString(), date))
        val partial = at(date, 8) + 44 * 60000
        val short = timelineTicks(partial, partial + 3600000, 393f, 1f)
        assertEquals("08:44", short.first().label)
        assertEquals("09:44", short.last().label)
    }
}
