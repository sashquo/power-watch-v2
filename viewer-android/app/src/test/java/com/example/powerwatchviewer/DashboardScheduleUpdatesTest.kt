package com.example.powerwatchviewer

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test fun firstPublicationDoesNotAppearAsARevision() {
        val day = day(tomorrow, 45)
            .put("before", JSONObject().put("status", "WaitingForSchedule"))
            .put("changes", JSONArray().put(JSONObject().put("type", "published")))
        assertTrue(dashboardScheduleUpdates(listOf(change("publication", 10, day)), "38.1", 10, today).isEmpty())
        val current = publishedPlan(tomorrow, snapshot(tomorrow, endMinute = 780))
        val published = dashboardPublishedDays(listOf(current), today).single { it.date == tomorrow }

        val outage = published.intervals.single { it.state == "POWER_OFF" }
        assertEquals(180 * 60_000L, outage.end - outage.start)
        assertFalse(published.saved)
    }

    @Test fun publishedPlansAreVisibleWithoutChangeHistoryAndSavedStatusSurvives() {
        val plans = listOf(
            publishedPlan(today, snapshot(today), verified = false),
            publishedPlan(tomorrow, JSONObject().put("status", "NoOutages"))
        )
        val published = dashboardPublishedDays(plans, today)

        assertEquals(listOf(today, tomorrow), published.map { it.date })
        assertTrue(published.first().saved)
        assertFalse(published.last().saved)
        assertEquals("POWER_ON", published.last().intervals.single().state)
        assertTrue(dashboardScheduleUpdates(emptyList(), "38.1", 10, today).isEmpty())
    }

    @Test fun unavailableCurrentStatusDoesNotReusePlanFromRevisionHistory() {
        val unknownNow = publishedPlan(today, JSONObject().put("status", "EmergencyShutdowns"))
        val previous = change("yesterday-update", 10, day(today, 45))
        val published = dashboardPublishedDays(listOf(unknownNow), today).single()

        assertEquals("EmergencyShutdowns", published.status)
        assertTrue(published.intervals.isEmpty())
        assertFalse(published.saved)
        assertEquals("yesterday-update", dashboardScheduleUpdates(listOf(previous), "38.1", 10, today).single().id)
    }

    @Test fun outageLabelsShortenWholeHoursAndPreserveExactTimes() {
        val minutes = listOf(30 to 65, 180 to 360, 450 to 690, 1380 to 1440)
        val start = today.atStartOfDay(Kyiv).toInstant().toEpochMilli()
        val bounds = minutes.map { (from, to) -> (start + from * 60_000L) to (start + to * 60_000L) }

        val labels = scheduleWindowLabels(today, bounds)
        assertEquals(listOf("0:30–1:05", "3–6", "7:30–11:30", "23–24"), labels.map { it.compact })
        assertEquals(listOf("00:30–01:05", "03:00–06:00", "07:30–11:30", "23:00–24:00"), labels.map { it.full })
    }

    @Test fun adjacentAffectedSegmentsAreNotRepeated() {
        val start = today.atStartOfDay(Kyiv).toInstant().toEpochMilli()
        val split = start + 30 * 60_000L
        val bounds = listOf(start to split, split to (start + 90 * 60_000L))

        assertEquals(listOf(ScheduleWindowLabel("0–1:30", "00:00–01:30")), scheduleWindowLabels(today, bounds))
    }

    @Test fun repeatedAndUnconfirmedVersionsDoNotReplaceARealMoveWithUnchangedDuration() {
        val equalDurationMove = day(today, 30).put("after", snapshot(today, startMinute = 630, endMinute = 750))
        val duplicate = day(today, 30).put("after", snapshot(today))
        val unknown = day(today, 60).put("after", JSONObject().put("status", "WaitingForSchedule"))
        val changes = listOf(change("unknown", 30, unknown), change("duplicate", 20, duplicate), change("move", 10, equalDurationMove))
        val update = dashboardScheduleUpdates(changes, "38.1", 10, today).single()

        assertEquals("move", update.id)
        assertEquals(0.0, update.delta, 0.0)
        assertEquals(2, update.graphic.changed.size)
    }

    private fun change(id: String, sequence: Long, vararg days: JSONObject, group: String = "38.1"): JSONObject =
        JSONObject().put("id", id).put("group", group)
            .put("detected_at", today.atStartOfDay(Kyiv).toInstant().plusSeconds(sequence).toString())
            .put("days", JSONArray(days.toList()))

    private fun day(date: LocalDate, extension: Int): JSONObject = JSONObject()
        .put("date_local", date.toString()).put("before", snapshot(date)).put("after", snapshot(date, endMinute = 720 + extension))
        .put("changes", JSONArray().put(JSONObject().put("type", "shift").put("end_delta_minutes", extension)))

    private fun publishedPlan(date: LocalDate, snapshot: JSONObject, verified: Boolean = true): JSONObject =
        graphicDay(JSONObject().put("date_local", date.toString())).put("day_status", snapshot.getString("status"))
            .put("planned", snapshot.optJSONArray("slots") ?: JSONArray()).put("schedule_verified", verified)

    private fun snapshot(date: LocalDate, startMinute: Int = 600, endMinute: Int = 720): JSONObject {
        val start = date.atStartOfDay(Kyiv).toInstant()
        val slot = JSONObject().put("start_utc", start.plusSeconds(startMinute * 60L).toString())
            .put("end_utc", start.plusSeconds(endMinute * 60L).toString())
        return JSONObject().put("status", "ScheduleApplies").put("slots", JSONArray().put(slot))
    }
}
