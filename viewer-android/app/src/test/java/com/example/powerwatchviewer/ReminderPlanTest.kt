package com.example.powerwatchviewer

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class ReminderPlanTest {
    private val now=Instant.parse("2026-10-15T12:00:00Z").toEpochMilli()
    private fun sensor(state: String="POWER_ON",at: Long=now)=JSONObject().put("sensor_schedule_group",BuildConfig.DEFAULT_GROUP).put("devices",JSONArray().put(JSONObject().put("last_known_state",state).put("effective_state",state).put("last_observed_at",Instant.ofEpochMilli(at).toString())))
    private fun plan()=JSONObject().put("state","FRESH").put("group",BuildConfig.DEFAULT_GROUP).put("fetched_at",Instant.ofEpochMilli(now-60000).toString()).put("slots",JSONArray().put(JSONObject().put("status","ScheduleApplies").put("start_utc","2026-10-15T13:00:00Z").put("end_utc","2026-10-15T16:00:00Z")))
    @Test fun offlineRemindersUseCanonicalServerIdentityWithoutBackfill() {
        val p=plan().put("state","STALE")
        val result=cachedReminders(p,sensor(at=now-60000),emptyMap(),now-60000)
        assertEquals(1,result.size);assertEquals("plan:${BuildConfig.DEFAULT_GROUP}:1792069200000:1792080000000:hour-start",result.first().id)
        assertEquals(now,result.last().at)
        assertEquals(0,cachedReminders(p,null,emptyMap(),Instant.parse("2026-10-15T16:01:00Z").toEpochMilli()).size)
    }
    @Test fun changedRevisionsKeepIdentityAndChangedWindowsReplaceIt() {
        val p=plan();val a=cachedReminders(p,sensor(at=now-60000),emptyMap(),now-60000)
        p.put("fetched_at",Instant.ofEpochMilli(now-60001).toString());assertEquals(a,cachedReminders(p,sensor(at=now-60000),emptyMap(),now-60000+1))
        p.getJSONArray("slots").getJSONObject(0).put("end_utc","2026-10-15T17:00:00Z")
        assertNotEquals(a.first().id,cachedReminders(p,sensor(at=now-60000),emptyMap(),now-60000).first().id)
    }
    @Test fun tentativeEmergencyOldCacheAndDisabledPreferencesDoNotSchedule() {
        for(state in listOf("WaitingForSchedule","EmergencyShutdowns")){val p=plan();p.getJSONArray("slots").getJSONObject(0).put("status",state);assertTrue(cachedReminders(p,null,emptyMap(),now).isEmpty())}
        assertTrue(cachedReminders(plan().put("fetched_at","2026-10-12T12:00:00Z"),null,emptyMap(),now).isEmpty())
        assertTrue(cachedReminders(plan(),null,mapOf("planned_start" to false,"planned_end" to false),now-60000).isEmpty())
    }
    @Test fun sensorStateOverridesPlanEvenWithoutRestorationTransitionProof() {
        val at=Instant.parse("2026-10-15T14:30:00Z").toEpochMilli()
        assertTrue(cachedReminders(plan(),sensor("POWER_ON",at),emptyMap(),at).isEmpty())
        assertEquals(2,cachedReminders(plan(),sensor("POWER_OFF",at),emptyMap(),at).size)
        assertTrue(cachedReminders(plan(),null,emptyMap(),at).isEmpty())
        assertTrue(cachedReminders(plan(),sensor("POWER_OFF",at-16*60000),emptyMap(),at).isEmpty())
        assertTrue(cachedReminders(plan(),sensor("POWER_OFF",at+1),emptyMap(),at).isEmpty())
        val multiple=sensor("POWER_OFF",at);multiple.getJSONArray("devices").put(JSONObject())
        assertTrue(cachedReminders(plan(),multiple,emptyMap(),at).isEmpty())
    }
    @Test fun deliveryChecksChangedWindowGroupPreferenceAndStaleSensor() {
        val p=plan();val s=sensor();val r=CachedReminder("TEST",now,now+3600000,now+4*3600000,"hour-start",BuildConfig.DEFAULT_GROUP)
        assertTrue(reminderAllowed(r,p,s,emptyMap(),now))
        assertFalse(reminderAllowed(r,p,s,mapOf("planned_start" to false),now))
        assertFalse(reminderAllowed(r,p,sensor("POWER_OFF"),emptyMap(),now))
        assertFalse(reminderAllowed(r,p,s.put("sensor_schedule_group","99.9"),emptyMap(),now))
        p.getJSONArray("slots").getJSONObject(0).put("end_utc","2026-10-15T17:00:00Z")
        assertFalse(reminderAllowed(r,p,sensor(),emptyMap(),now))
    }
    @Test fun ecoFlowExpiryAgreesAcrossViewerAndReminderDeliveryAndNeverFallsBackToPixel() {
        val group = BuildConfig.DEFAULT_GROUP
        val status = sensor("POWER_OFF").put("primary_device_id", "ecoflow-usb")
        val eco = sensor(at = now-150000).getJSONArray("devices").getJSONObject(0)
            .put("device_id", "ecoflow-usb")
        val reminder = CachedReminder("TEST", now, now+3600000, now+4*3600000, "hour-start", group)
        assertNull(freshSensor(status,group,now))
        status.getJSONArray("devices").put(eco)
        assertEquals("POWER_ON", effectiveState(eco,now))
        assertTrue(reminderAllowed(reminder,plan(),status,emptyMap(),now))
        assertEquals("UNKNOWN", effectiveState(eco,now+1))
        assertNull(freshSensor(status,group,now+1))
        assertFalse(reminderAllowed(reminder,plan(),status,emptyMap(),now+1))
        eco.put("fresh_for_s", 900)
        assertNull(freshSensor(status,group,now+1))
        eco.put("fresh_for_s", 120)
        assertNull(freshSensor(status,group,now))
        eco.put("fresh_for_s", 150).put("effective_state","UNKNOWN")
        assertNull(freshSensor(status,group,now))
    }
    @Test fun savedHoursUnderEmergencyCannotTriggerAnAlert() {
        for (reason in listOf("yasno_emergency","yasno_waiting")) {
            val saved = plan().put("state","STALE").put("source_error",reason)
            assertTrue(cachedReminders(saved,sensor(at=now-60000),emptyMap(),now-60000).isEmpty())
        }
    }
    @Test fun dayNumbersExcludeUnknownAndDistinguishMissingPlanFromKnownZero() {
        val d=JSONObject().put("actual_outage_minutes",30).put("observed_minutes",120).put("unknown_minutes",600).put("planned_overlap_minutes",20).put("unplanned_observed_minutes",10)
        assertEquals(DayNumbers(90.0,30.0,20.0,10.0,600.0),dayNumbers(d))
        assertNull(dayNumbers(JSONObject().put("unknown_minutes",100)).on)
        assertNull(dayNumbers(JSONObject().put("unknown_minutes",100)).within)
        d.put("planned_overlap_minutes",0);assertEquals(0.0,dayNumbers(d).within)
    }
    @Test fun dayBoundaryIsShownAsTwentyFourInsteadOfAmbiguousMidnight() {
        assertEquals("24:00",intervalClock("2026-10-15T21:00:00Z","2026-10-15"))
        assertEquals("00:00",intervalClock("2026-10-14T21:00:00Z","2026-10-15"))
    }

    @Test fun pendingGraceIsRetainedOnlyForExistingUndeliveredValidIds() {
        val initial = cachedReminders(plan(), sensor(at=now-60_000), emptyMap(), now-60_000)
        fun reconcile(at: Long, old: List<CachedReminder> = initial, seen: Boolean = false, state: String = "POWER_ON") =
            reconcileReminders(old, plan(), sensor(state, at), emptyMap(), at) { seen }
        assertEquals(initial, reconcile(now))
        assertEquals(initial, reconcile(now+1))
        assertEquals(initial, reconcile(now+899_999))
        assertTrue(reconcile(now+900_000).isEmpty())
        assertTrue(reconcile(now+1, emptyList()).isEmpty())
        assertTrue(reconcile(now+1, seen=true).isEmpty())
        assertTrue(reconcile(now+1, state="POWER_OFF").isEmpty())
    }

    @Test fun providerRefusalAndContradictoryDayBlockCachedAlerts() {
        val prior = now-60_000
        val p = plan().put("state","STALE").put("source_error","timeout")
        fun count() = cachedReminders(p,sensor(at=prior),emptyMap(),prior).size
        assertEquals(0, count())
        p.remove("source_error")
        val day = JSONObject().put("date_local","2026-10-15").put("status","EmergencyShutdowns")
        p.put("days", JSONArray().put(day))
        assertEquals(0, count())
        day.put("status","NoOutages")
        assertEquals(0, count())
        day.put("status","ScheduleApplies")
        assertEquals(1, count())
        val stale = sensor(at=prior).put("schedule",JSONObject().put("group",BuildConfig.DEFAULT_GROUP)
            .put("fresh",false).put("state","STALE"))
        assertTrue(cachedReminders(p,stale,emptyMap(),prior).isEmpty())
    }

    @Test fun futureShortSlotNeverPredictsTheEndOfAnEarlierOutage() {
        val p = plan()
        p.getJSONArray("slots").getJSONObject(0).put("start_utc","2026-10-15T12:03:00Z")
            .put("end_utc","2026-10-15T12:12:00Z")
        val reminder = CachedReminder("test", now, now+180000, now+720000, "soon-end", BuildConfig.DEFAULT_GROUP)
        assertFalse(reminderAllowed(reminder,p,sensor("POWER_OFF"),emptyMap(),now))
        assertTrue(cachedReminders(p,sensor("POWER_OFF"),emptyMap(),now).isEmpty())
    }

    @Test fun midnightNeedsTheConfirmedNextDayEvenOnShortAndLongKyivDays() {
        for (key in listOf("2026-03-29", "2026-10-25", "2026-12-29")) {
            val day = java.time.LocalDate.parse(key)
            val tomorrow = day.plusDays(1)
            val boundary = tomorrow.atStartOfDay(Kyiv).toInstant()
            val clock = boundary.minusSeconds(600).toEpochMilli()
            val start = boundary.minusSeconds(7200)
            val current = JSONObject().put("date_local",key).put("status","ScheduleApplies")
            val next = JSONObject().put("date_local",tomorrow.toString())
            val days = JSONArray().put(current)
            val slots = JSONArray().put(JSONObject().put("status","ScheduleApplies")
                .put("start_utc",start.toString()).put("end_utc",boundary.toString()))
            val p = plan().put("days",days).put("slots",slots).put("fetched_at",boundary.minusSeconds(700).toString())
            val reminder = CachedReminder("test",clock,start.toEpochMilli(),boundary.toEpochMilli(),"soon-end",BuildConfig.DEFAULT_GROUP)
            fun allowed() = reminderAllowed(reminder,p,sensor("POWER_OFF",clock),emptyMap(),clock)
            assertFalse(allowed())
            days.put(next)
            for (kind in listOf("WaitingForSchedule","EmergencyShutdowns","ScheduleApplies")) {
                next.put("status",kind)
                assertFalse(allowed())
            }
            next.put("status","NoOutages")
            assertTrue(allowed())
            next.put("status","ScheduleApplies")
            slots.put(JSONObject().put("status","ScheduleApplies").put("start_utc",boundary.toString())
                .put("end_utc",boundary.plusSeconds(3600).toString()))
            assertFalse(allowed())
            assertEquals(boundary.plusSeconds(3600).toEpochMilli(),
                cachedReminders(p,sensor("POWER_OFF",clock),emptyMap(),clock).first().end)
        }
    }
}
