package com.example.powerwatchviewer

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.util.UUID

internal fun localFixture(c: Context,start: Long,end: Long): Repository {
    requireSandbox(c)
    val repo=Repository(c);LocalReminders.clear(c)
    repo.vault.put("session","TEST-local-only-"+UUID.randomUUID())
    c.getSharedPreferences("viewer",0).edit().putString("server","https://127.0.0.1:1").commit()
    c.getSharedPreferences("local-reminders",0).edit().putBoolean("enabled",true).commit()
    val slot=JSONObject().put("status","ScheduleApplies").put("source","TEST").put("start_utc",Instant.ofEpochMilli(start).toString()).put("end_utc",Instant.ofEpochMilli(end).toString())
    repo.save("/v1/schedule",JSONObject().put("state","STALE").put("group",BuildConfig.DEFAULT_GROUP).put("fetched_at",Instant.now().toString()).put("slots",JSONArray().put(slot)))
    repo.save("/v1/status",testSensor(if(start>System.currentTimeMillis())"POWER_ON" else "POWER_OFF"))
    repo.save("/v1/viewer/preferences",JSONObject().put("preferences",JSONObject().put("planned_start",true).put("planned_end",true)))
    return repo
}
internal fun testSensor(state: String,observed: Long=System.currentTimeMillis())=JSONObject().put("sensor_schedule_group",BuildConfig.DEFAULT_GROUP).put("devices",JSONArray().put(JSONObject().put("device_id","TEST").put("last_known_state",state).put("effective_state",state).put("last_observed_at",Instant.ofEpochMilli(observed).toString())))
internal fun clearLocalFixture(c: Context){requireSandbox(c);LocalReminders.clear(c);Repository(c).vault.remove("session");c.getSharedPreferences("viewer",0).edit().remove("server").commit()}
@RunWith(AndroidJUnit4::class)
class ReminderTest {
    @get:Rule val permission=GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
    @Test fun persistedScheduleRebuildsAndDisablingPreferencesCancelsAll() {
        val c=InstrumentationRegistry.getInstrumentation().targetContext;val now=System.currentTimeMillis()
        try {val repo=localFixture(c,now+2*3600000,now+4*3600000);LocalReminders.rebuild(c);assertEquals(1,LocalReminders.pending(c).size)
            val first=LocalReminders.pending(c).map {it.id};LocalReminders.rebuild(c);assertEquals(first,LocalReminders.pending(c).map {it.id})
            repo.save("/v1/viewer/preferences",JSONObject().put("preferences",JSONObject().put("planned_start",false).put("planned_end",false)));LocalReminders.rebuild(c);assertTrue(LocalReminders.pending(c).isEmpty())
        }finally{clearLocalFixture(c)}
    }
    @Test fun localDeliveryAndCloudRetryShareOneDurableNotification()=runBlocking {
        val c=InstrumentationRegistry.getInstrumentation().targetContext;val manager=c.getSystemService(NotificationManager::class.java);val now=System.currentTimeMillis()
        val id="TEST-reminder-${UUID.randomUUID()}";val reminder=CachedReminder(id,now-1000,now+3600000,now+7200000,"hour-start",BuildConfig.DEFAULT_GROUP)
        try {localFixture(c,reminder.start,reminder.end);c.getSharedPreferences("local-reminders",0).edit().putString("pending",JSONArray().put(reminder.json()).toString()).commit()
            assertTrue(LocalReminders.deliver(c,id));assertFalse(PushNotifications.show(c,mapOf("event_id" to "TEST-cloud-retry","dedupe_id" to id,"title" to "TEST")))
            assertEquals(1,manager.activeNotifications.count {it.tag==id});assertTrue(PushNotifications.seen(c,id))
        }finally{manager.cancel(id,0);c.getSharedPreferences("push-seen",0).edit().remove(id).commit();clearLocalFixture(c)}
    }
    @Test fun actualRestorationAndChangedPlanRemoveObsoleteEndAlarms() {
        val c=InstrumentationRegistry.getInstrumentation().targetContext;val now=System.currentTimeMillis()
        try {val repo=localFixture(c,now-1800000,now+5400000);LocalReminders.rebuild(c);val old=LocalReminders.pending(c).map {it.id};assertEquals(2,old.size)
            repo.save("/v1/status",testSensor("POWER_ON"));LocalReminders.rebuild(c);assertTrue(LocalReminders.pending(c).isEmpty())
            localFixture(c,now+7200000,now+14400000);LocalReminders.rebuild(c);assertTrue(LocalReminders.pending(c).none {it.id in old})
        }finally{clearLocalFixture(c)}
    }
    @Test fun expiredReminderIsDroppedInsteadOfReplayingAfterRestart()=runBlocking {
        val c=InstrumentationRegistry.getInstrumentation().targetContext;val now=System.currentTimeMillis();val id="TEST-expired-${UUID.randomUUID()}"
        try {localFixture(c,now+3600000,now+7200000);val r=CachedReminder(id,now-3600000,now,now+3600000,"hour-start",BuildConfig.DEFAULT_GROUP);c.getSharedPreferences("local-reminders",0).edit().putString("pending",JSONArray().put(r.json()).toString()).commit();assertFalse(LocalReminders.deliver(c,id));assertFalse(PushNotifications.seen(c,id))}finally{clearLocalFixture(c)}
    }
}
