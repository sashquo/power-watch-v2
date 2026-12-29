package com.example.powerwatchviewer

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class StudioDayTest {
    private val date = LocalDate.parse("2026-12-08")
    private val now = at(870)
    private fun at(minute: Int, day: LocalDate = date) =
        day.atStartOfDay(Kyiv).toInstant().plusSeconds(minute * 60L)
    private fun segment(a: Int, b: Int, state: String, day: LocalDate = date) = JSONObject()
        .put("start", at(a, day).toString()).put("end", at(b, day).toString()).put("state", state)
    private fun slot(a: Int, b: Int) = JSONObject().put("status", "ScheduleApplies")
        .put("start_utc", at(a).toString()).put("end_utc", at(b).toString())
    private fun plan(day: LocalDate = date, status: String = "ScheduleApplies") =
        JSONObject().put("date_local", day.toString()).put("status", status)
    private fun sample(): ViewerState {
        val device = JSONObject().put("device_id", "PRIVATE-DEVICE")
            .put("last_observed_at", now.toString()).put("effective_state", "POWER_OFF")
        val status = JSONObject().put("devices", JSONArray().put(device)).put("sensor_schedule_group", "fixture")
        val slots = JSONArray().put(slot(360, 450)).put(slot(795, 960)).put(slot(1200, 1380))
        val schedule = JSONObject().put("fetched_at", at(865).toString()).put("state", "FRESH")
            .put("group", "fixture").put("days", JSONArray().put(plan())).put("slots", slots)
        val segments = JSONArray().put(segment(0, 360, "POWER_ON")).put(segment(360, 480, "POWER_OFF"))
            .put(segment(480, 795, "POWER_ON")).put(segment(795, 870, "POWER_OFF"))
        val timeline = JSONObject().put("date_local", date.toString()).put("device_id", "PRIVATE-DEVICE")
            .put("measured_until", now.toString()).put("segments", segments)
        return ViewerState(deviceId = "PRIVATE-DEVICE", group = "fixture", status = status, schedule = schedule,
            timeline = timeline, server = "PRIVATE-HOST", location = "PRIVATE-LOCATION")
    }
    private fun ViewerState.device() = status!!.getJSONArray("devices").getJSONObject(0)
    private fun JSONObject.stats(kind: String) = getJSONObject("stats").getJSONObject(kind)

    @Test fun projectsTheDesignExampleFromActualSensorAndPlanInputs() {
        val model = studioDay(sample(), now.toEpochMilli())
        assertEquals("off", model.getString("state"))
        assertEquals("Світла", model.getJSONArray("status").getString(0))
        assertEquals(870, model.getInt("now"))
        assertEquals(90, model.getInt("eta"))
        assertEquals("16:00", model.getString("etaClock"))
        assertEquals("14:30", model.getString("sensorTime"))
        assertEquals("14:25", model.getString("scheduleTime"))
        assertEquals(listOf("16:00", "20:00"), model.getJSONArray("events").objects().map { it.getString("time") })
        assertEquals(870, model.getJSONArray("plan").getJSONArray(0).getInt(0))
        assertEquals(1440, model.getJSONArray("plan").getJSONArray(3).getInt(1))
        val active = model.getJSONArray("history").getJSONObject(0)
        assertTrue(active.getBoolean("active"))
        assertEquals(at(795).toEpochMilli(), active.getLong("start"))
        assertEquals("зараз", active.getString("to"))
        assertEquals("1 год 15 хв", active.getString("dur"))
        assertEquals(195, model.stats("off").getInt("actual"))
        assertEquals(165, model.stats("off").getInt("planned"))
        assertEquals(30, model.stats("off").getInt("diff"))
        assertEquals(-30, model.stats("on").getInt("diff"))
        assertTrue(model.isNull("volts") && model.isNull("hz"))
        assertFalse(model.toString().contains("PRIVATE"))
    }

    @Test fun reserveOrStaleSensorNeverUsesThePlanAsFact() {
        val state = sample().copy(timeline = null)
        state.device().put("last_observed_at", at(850).toString())
        val model = studioDay(state, now.toEpochMilli())
        assertEquals("unknown", model.getString("state"))
        assertTrue(model.isNull("eta"))
        assertTrue(model.isNull("delay"))
        assertEquals(0, model.getJSONArray("history").length())
        assertEquals(2, model.getJSONArray("events").length())
        assertEquals("unknown", model.getJSONArray("actual").getJSONArray(0).getString(2))
        assertTrue(model.stats("off").isNull("actual"))
        assertTrue(model.stats("off").isNull("diff"))
        assertEquals(165, model.stats("off").getInt("planned"))
    }

    @Test fun clipsToMeasuredEdgeAndDoesNotClaimImprovementForUnknownMinutes() {
        val state = sample()
        state.timeline!!.put("measured_until", at(866).toString())
        state.timeline!!.getJSONArray("segments").getJSONObject(1).put("state", "UNKNOWN")
        state.device().put("last_observed_at", at(866).toString())
        val model = studioDay(state, now.toEpochMilli())
        assertEquals(71, model.stats("off").getInt("actual"))
        assertTrue(model.stats("off").isNull("diff"))
        assertEquals(71, model.getJSONArray("history").getJSONObject(0).getInt("min"))
        assertEquals("unknown", model.getJSONArray("actual").getJSONArray(4).getString(2))
        assertEquals("unknown", model.getJSONArray("history").getJSONObject(2).getString("s"))
    }

    @Test fun sensorAndPlanHaveIndependentScopeAndExpiry() {
        val state = sample()
        val other = studioDay(state.copy(deviceId = "OTHER"), now.toEpochMilli())
        assertTrue(other.stats("on").isNull("actual"))
        assertTrue(other.getBoolean("schedule"))
        val anotherGroup = studioDay(state.copy(group = "another"), now.toEpochMilli())
        assertTrue(anotherGroup.isNull("eta"))
        assertEquals("off", anotherGroup.getString("state"))
        assertFalse(anotherGroup.getBoolean("schedule"))
        state.schedule!!.put("fetched_at", at(840).toString())
        val stale = studioDay(state, now.toEpochMilli())
        assertEquals(0, stale.getJSONArray("plan").length())
        assertEquals(0, stale.getJSONArray("events").length())
        assertEquals(195, stale.stats("off").getInt("actual"))
        assertTrue(stale.stats("off").isNull("planned"))
        assertTrue(stale.isNull("eta"))
    }

    @Test fun carriesAnUnbrokenOutageAcrossMidnightAndOnlyCountsRealEdges() {
        val state = sample()
        state.schedule!!.put("slots", JSONArray().put(slot(795, 1440)).put(slot(1440, 1500)))
            .put("days", JSONArray().put(plan()).put(plan(date.plusDays(1))))
        val model = studioDay(state, now.toEpochMilli())
        val events = model.getJSONArray("events").objects()
        assertEquals(630, model.getInt("eta"))
        assertTrue(events[0].getBoolean("tomorrow"))
        assertEquals("01:00", events[0].getString("time"))
        assertEquals("—", events[1].getString("time"))
        state.schedule!!.put("days", JSONArray().put(plan()))
        val unavailable = studioDay(state, now.toEpochMilli())
        assertTrue(unavailable.isNull("eta"))
        assertEquals(0, unavailable.getJSONArray("events").length())
    }

    @Test fun nextScheduledOutageSupersedesAnUnfulfilledRestoration() {
        val state = sample()
        state.schedule!!.put("slots", JSONArray().put(slot(780, 840)).put(slot(900, 960)))
        val overdue = studioDay(state, now.toEpochMilli())
        assertEquals(30, overdue.getInt("delay"))
        assertTrue(overdue.isNull("eta"))
        state.schedule!!.put("slots", JSONArray().put(slot(780, 840)).put(slot(855, 960)))
        val current = studioDay(state, now.toEpochMilli())
        assertTrue(current.isNull("delay"))
        assertEquals(90, current.getInt("eta"))
    }

    @Test fun changesKeepTheFullWindowsIdAndDirectionWithoutReplayingPublication() {
        fun edit(a: Int, b: Int, c: Int, d: Int) = JSONObject().put("type", "shift")
            .put("before", JSONArray().put(slot(a, b))).put("after", JSONArray().put(slot(c, d)))
            .put("start_delta_minutes", c - a).put("end_delta_minutes", d - b)
            .put("duration_delta_minutes", d - c - (b - a))
        val edits = JSONArray().put(edit(780, 960, 795, 960)).put(edit(1140, 1320, 1200, 1380))
            .put(edit(360, 445, 360, 450))
        val day = plan().put("before", plan().put("slots", JSONArray().put(slot(360, 445))
            .put(slot(780, 960)).put(slot(1140, 1320))))
            .put("after", plan().put("slots", sample().schedule!!.getJSONArray("slots"))).put("changes", edits)
        val update = JSONObject().put("group", "fixture").put("id", "change-id")
            .put("detected_at", at(750).toString()).put("days", JSONArray().put(day))
        val state = sample().copy(changes = listOf(update))
        val rows = studioDay(state, now.toEpochMilli()).getJSONArray("changes").objects()
        assertEquals(2, rows.size)
        assertEquals("change-id", rows[0].getString("id"))
        assertEquals("13:00–16:00", rows[0].getString("was"))
        assertEquals("13:15–16:00", rows[0].getString("now"))
        assertEquals("−15 хв", rows[0].getString("diff"))
        assertEquals("good", rows[0].getString("kind"))
        assertEquals("зсув +1 год", rows[1].getString("diff"))
        assertEquals("shift", rows[1].getString("kind"))
        day.put("before", JSONObject.NULL).put("changes", JSONArray().put(JSONObject().put("type", "published")))
        assertEquals(0, studioDay(state, now.toEpochMilli()).getJSONArray("changes").length())
    }

    @Test fun kyivDstDaysKeepCivilClockAndRealElapsedDurations() {
        for ((value, elapsed) in listOf("2026-03-29" to 300, "2026-10-25" to 420)) {
            val local = LocalDate.parse(value)
            val atSix = at(elapsed, local)
            val timeline = JSONObject().put("date_local", value).put("device_id", "PRIVATE-DEVICE")
                .put("segments", JSONArray().put(segment(0, elapsed, "POWER_ON", local)))
            val model = studioDay(sample().copy(timeline = timeline, schedule = null), atSix.toEpochMilli())
            assertEquals(360, model.getInt("now"))
            assertEquals(elapsed, model.stats("on").getInt("actual"))
            val arcs = model.getJSONArray("actual")
            assertEquals(360, arcs.getJSONArray(arcs.length() - 1).getInt(1))
            assertTrue(arcs.getJSONArray(0).getInt(1) <= arcs.getJSONArray(1).getInt(0))
        }
    }
}
