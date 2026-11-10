package com.example.powerwatchviewer

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class IntelligenceUnitTest {
    private fun change(type: String,shift: Int=5)=JSONObject().put("id","TEST").put("detected_at","2026-10-17T21:30:00Z").put("days",JSONArray().put(JSONObject().put("changes",JSONArray().put(JSONObject().put("type",type).put("start_delta_minutes",shift).put("end_delta_minutes",0).put("duration_delta_minutes",-shift)))))
    @Test fun detectionDateFilterUsesKyivMidnightAndRejectsInvalidOrUnboundedPeriods() {
        assertEquals(1,changesInRange(listOf(change("shift")),"2026-10-18","2026-10-18").size)
        assertTrue(changesInRange(listOf(change("shift")),"2026-10-17","2026-10-17").isEmpty())
        assertFalse(validChangePeriod("2026-02-30","2026-03-01"));assertFalse(validChangePeriod("2026-10-18","2026-10-17"));assertFalse(validChangePeriod("2025-01-01","2026-10-18"));assertTrue(validChangePeriod("2026-01-01","2026-12-31"))
    }
    @Test fun minimumShiftDoesNotHideAddedRemovedOrStatusChanges() {
        assertFalse(changeSubstantive(change("shift"),10));assertTrue(changeSubstantive(change("shift",10),10))
        for(type in listOf("added","removed","status","published","split","merged"))assertTrue(changeSubstantive(change(type),180))
    }
    @Test fun localReminderKeepsExactSavedTimesRemainingAndDurationWithoutInventedActualState() {
        val start=Instant.parse("2026-10-18T12:00:00Z").toEpochMilli();val r=CachedReminder("TEST",start-3600000,start,start+7200000,"hour-start","1.1")
        val body=localReminderBody(r,start-3540000);assertEquals("За графіком · 15:00",body);assertEquals("🔴 Вимкнуть через 59 хв",localReminderTitle(r,start-3540000));assertEquals("🟢 Увімкнуть через 15 хв",localReminderTitle(r.copy(kind="soon-end"),start+7200000-900000))
        assertEquals(body,localReminderBody(r,start-3540000))
    }
}
