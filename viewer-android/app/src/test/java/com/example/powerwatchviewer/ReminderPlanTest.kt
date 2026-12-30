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
}
