package com.example.powerwatchviewer

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class DashboardScheduleUpdatesTest {
    private val today = LocalDate.parse("2026-12-08")
    private val tomorrow = today.plusDays(1)

    @Test fun newestSubstantialUpdateIsSelectedWithinEachDisplayedDayAndGroup() {
        val otherGroup = change("other", 50, day(today, 60), group = "2.1")
        val past = change("past", 40, day(today.minusDays(1), 90))
        val mixed = change("mixed", 30, day(today, 5), day(tomorrow, 30))
        val newestToday = change("today", 20, day(today, -60))
        val olderToday = change("older", 10, day(today, 45))
        val updates = dashboardScheduleUpdates(listOf(olderToday, newestToday, mixed, past, otherGroup), "38.1", 10, today)

        assertEquals(listOf(today, tomorrow), updates.map { it.date })
        assertEquals(listOf("today", "mixed"), updates.map { it.id })
        assertEquals(listOf(-60.0, 30.0), updates.map { it.delta })
        assertTrue(updates.all { it.graphic.changed.isNotEmpty() })
    }

    @Test fun firstPublicationUsesOnlyNewScheduleAndSuppressesDelta() {
        val day = day(tomorrow, 45)
            .put("before", JSONObject().put("status", "WaitingForSchedule"))
            .put("changes", JSONArray().put(JSONObject().put("type", "published")))
        val update = dashboardScheduleUpdates(listOf(change("publication", 10, day)), "38.1", 10, today).single()

        assertTrue(update.published)
        assertNull(update.delta)
        assertTrue(update.graphic.before.isEmpty())
        assertFalse(update.graphic.after.isEmpty())
    }

    @Test fun repeatedAndUnconfirmedVersionsDoNotReplaceARealMoveWithUnchangedDuration() {
        val equalDurationMove = day(today, 30).put("after", snapshot(today, startMinute = 630, endMinute = 750))
        val duplicate = day(today, 30).put("after", snapshot(today))
        val unknown = day(today, 60).put("after", JSONObject().put("status", "WaitingForSchedule"))
        val changes = listOf(change("unknown", 30, unknown), change("duplicate", 20, duplicate), change("move", 10, equalDurationMove))
        val update = dashboardScheduleUpdates(changes, "38.1", 10, today).single()

        assertEquals("move", update.id)
        assertEquals(0.0, update.delta)
        assertEquals(2, update.graphic.changed.size)
        assertFalse(update.published)
    }

    private fun change(id: String, sequence: Long, vararg days: JSONObject, group: String = "38.1"): JSONObject =
        JSONObject().put("id", id).put("group", group)
            .put("detected_at", today.atStartOfDay(Kyiv).toInstant().plusSeconds(sequence).toString())
            .put("days", JSONArray(days.toList()))

    private fun day(date: LocalDate, extension: Int): JSONObject = JSONObject()
        .put("date_local", date.toString()).put("before", snapshot(date)).put("after", snapshot(date, endMinute = 720 + extension))
        .put("changes", JSONArray().put(JSONObject().put("type", "shift").put("end_delta_minutes", extension)))

    private fun snapshot(date: LocalDate, startMinute: Int = 600, endMinute: Int = 720): JSONObject {
        val start = date.atStartOfDay(Kyiv).toInstant()
        val slot = JSONObject().put("start_utc", start.plusSeconds(startMinute * 60L).toString())
            .put("end_utc", start.plusSeconds(endMinute * 60L).toString())
        return JSONObject().put("status", "ScheduleApplies").put("slots", JSONArray().put(slot))
    }
}
