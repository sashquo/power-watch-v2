package com.example.powerwatchviewer

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomePlanHistoryTest {
    private val date = "2026-04-01"
    private val group = "1.1"
    private val first = "2026-03-31T19:00:00Z"
    private val latest = "2026-04-01T08:00:00Z"

    @Test fun authoritativeHistoryIsScopedToDateAndGroup() {
        val baseline = JSONObject().put("first_publication_fallback", true)
        val shift = JSONObject().put("kind", "shifted").put("delta_minutes", 0)
        val payload = history(group, JSONObject().put("initial", baseline).put("change", shift))
        val state = ViewerState(group = group, homePlanHistory = payload)
        assertTrue(homeDayBaseline(state, date)!!.firstPublicationFallback)
        assertEquals(HomeScheduleChangeKind.SHIFTED, homeScheduleChange(state, date)!!.kind)
        assertNull(homeScheduleChange(state, "2026-04-02"))
        assertNull(homeDayBaseline(state.copy(group = "2.2"), date))
        assertNull(homeScheduleChange(state.copy(group = "2.2"), date))
    }

    @Test fun explicitUnavailableResultOverridesCachedLegacyEvidence() {
        val state = legacyComparableChange()
        assertEquals(60L, homeScheduleChange(state, date)!!.deltaMinutes)
        val absent = history(group, JSONObject().put("initial", JSONObject.NULL).put("change", JSONObject.NULL))
        assertNull(homeScheduleChange(state.copy(homePlanHistory = absent), date))
        assertNull(homeDayBaseline(state.copy(homePlanHistory = absent), date))
    }

    @Test fun legacyBaselineRequiresExactRevisionAndNeverPromotesLatestToOriginal() {
        val state = legacyComparableChange()
        assertFalse(homeDayBaseline(state, date)!!.firstPublicationFallback)
        assertEquals(date, homeDayBaseline(state, date)!!.plan.optString("date_local"))
        assertNull(homeDayBaseline(state.copy(changes = emptyList()), date))

        val postMidnight = listOf(revision("first", "2026-04-01T06:00:00Z"))
        assertTrue(homeDayBaseline(state.copy(revisions = postMidnight), date)!!.firstPublicationFallback)
        assertNull(homeDayBaseline(state.copy(revisions = postMidnight, revisionCursor = "earlier"), date))
    }

    private fun history(group: String, day: JSONObject) = JSONObject().put("group", group)
        .put("days", JSONObject().put(date, day))

    private fun revision(id: String, timestamp: String) = JSONObject().put("id", id).put("fetched_at", timestamp)
        .put("days", JSONArray().put(JSONObject().put("date_local", date).put("status", "ScheduleApplies")))

    private fun legacyComparableChange(): ViewerState {
        val before = JSONObject().put("date_local", date).put("status", "ScheduleApplies").put("slots", JSONArray()
            .put(JSONObject().put("start_utc", "2026-04-01T02:00:00Z").put("end_utc", "2026-04-01T03:00:00Z")))
        val change = JSONObject().put("date_local", date).put("comparable", true).put("delta_minutes", 60)
            .put("changes", JSONArray().put(JSONObject().put("type", "shift"))).put("before", before)
        val item = JSONObject().put("group", group).put("revision_id", "latest").put("previous_revision_id", "first")
            .put("days", JSONArray().put(change))
        return ViewerState(group = group, revisions = listOf(revision("latest", latest), revision("first", first)), changes = listOf(item))
    }
}
