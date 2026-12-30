package com.example.powerwatchviewer

import android.Manifest
import android.app.NotificationManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class NotificationPolicyTest {
    @get:Rule val permission=GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
    @Test fun offlineAlarmUsesFreshSensorAndRejectsOppositeStaleAndChangedPlan()=runBlocking {
        val c=InstrumentationRegistry.getInstrumentation().targetContext;val now=System.currentTimeMillis()
        val id="TEST-policy-${UUID.randomUUID()}";val r=CachedReminder(id,now-1000,now+3600000,now+7200000,"hour-start",BuildConfig.DEFAULT_GROUP)
        fun queue(){c.getSharedPreferences("local-reminders",0).edit().putString("pending",JSONArray().put(r.json()).toString()).commit()}
        try {
            val repo=localFixture(c,r.start,r.end)
            for(state in listOf(testSensor("POWER_OFF"),testSensor("POWER_ON",now-16*60000),testSensor("UNKNOWN"))) {
                repo.save("/v1/status",state);queue();assertFalse(LocalReminders.deliver(c,id));assertFalse(PushNotifications.seen(c,id))
            }
            repo.save("/v1/status",testSensor("POWER_ON"));val plan=repo.cached("/v1/schedule")!!
            plan.getJSONArray("slots").getJSONObject(0).put("end_utc",Instant.ofEpochMilli(r.end+60000).toString());repo.save("/v1/schedule",plan);queue()
            assertFalse(LocalReminders.deliver(c,id))
            localFixture(c,r.start,r.end);queue();assertTrue(LocalReminders.deliver(c,id))
            LocalReminders.rebuild(c);assertFalse(LocalReminders.deliver(c,id));assertTrue(PushNotifications.seen(c,id))
            val n=c.getSystemService(NotificationManager::class.java).activeNotifications.single{it.tag==id}.notification
            assertEquals(localReminderTitle(r),n.extras.getString("android.title"));assertEquals(localReminderBody(r,System.currentTimeMillis()),n.extras.getString("android.text"))
        }finally{c.getSystemService(NotificationManager::class.java).cancel(id,0);c.getSharedPreferences("push-seen",0).edit().remove(id).commit();clearLocalFixture(c)}
    }
    @Test fun cloudPlannedDataUsesTheSameSensorAndDurableDedupeGate()=runBlocking {
        val c=InstrumentationRegistry.getInstrumentation().targetContext;val now=System.currentTimeMillis();val a=now+7200000;val b=now+14400000
        val id="plan:${BuildConfig.DEFAULT_GROUP}:$a:$b:hour-start"
        val data=mapOf("category" to "planned_start","group" to BuildConfig.DEFAULT_GROUP,"start_utc" to Instant.ofEpochMilli(a).toString(),"end_utc" to Instant.ofEpochMilli(b).toString(),"kind" to "hour-start","dedupe_id" to id,"expires_at" to Instant.ofEpochMilli(now+300000).toString())
        try{val repo=localFixture(c,a,b);repo.save("/v1/status",testSensor("POWER_OFF"));assertFalse(LocalReminders.deliverCloud(c,data))
            repo.save("/v1/status",testSensor("POWER_ON"));assertTrue(LocalReminders.deliverCloud(c,data));assertFalse(LocalReminders.deliverCloud(c,data))
            assertFalse(LocalReminders.deliverCloud(c,data+("dedupe_id" to "TEST-invalid")))
        }finally{c.getSystemService(NotificationManager::class.java).cancel(id,0);c.getSharedPreferences("push-seen",0).edit().remove(id).commit();clearLocalFixture(c)}
    }
    @Test fun actualStateRefreshReplacesTheLocalQueueWithoutTreatingPlanAsSensor() {
        val c=InstrumentationRegistry.getInstrumentation().targetContext;val now=System.currentTimeMillis()
        try{val repo=localFixture(c,now+7200000,now+14400000);LocalReminders.rebuild(c);assertEquals(listOf("hour-start"),LocalReminders.pending(c).map{it.kind})
            repo.save("/v1/status",testSensor("POWER_OFF"));LocalReminders.rebuild(c)
            assertTrue("A future outage cannot explain a current loss of power",LocalReminders.pending(c).isEmpty())
            localFixture(c,now-60000,now+14400000)
            repo.save("/v1/status",testSensor("POWER_OFF"));LocalReminders.rebuild(c);assertEquals(setOf("hour-end","soon-end"),LocalReminders.pending(c).map{it.kind}.toSet())
            repo.save("/v1/status",testSensor("POWER_OFF",now-16*60000));LocalReminders.rebuild(c);assertTrue(LocalReminders.pending(c).isEmpty())
        }finally{clearLocalFixture(c)}
    }
    @Test fun queuedBackgroundWorkerValidatesAndDoesNotReplayDeliveredCloudReminder()=runBlocking {
        val c=InstrumentationRegistry.getInstrumentation().targetContext;val now=System.currentTimeMillis();val a=now+7200000;val b=now+14400000
        val id="plan:${BuildConfig.DEFAULT_GROUP}:$a:$b:hour-start";val data=mapOf("category" to "planned_start","group" to BuildConfig.DEFAULT_GROUP,"start_utc" to Instant.ofEpochMilli(a).toString(),"end_utc" to Instant.ofEpochMilli(b).toString(),"kind" to "hour-start","dedupe_id" to id,"expires_at" to Instant.ofEpochMilli(now+300000).toString())
        try{localFixture(c,a,b);BackgroundSync.planned(c,data)
            val until=System.currentTimeMillis()+15000
            while(!PushNotifications.seen(c,id)&&System.currentTimeMillis()<until)kotlinx.coroutines.delay(100)
            assertTrue("Worker must deliver without Activity",PushNotifications.seen(c,id))
            BackgroundSync.planned(c,data)
            assertEquals(1,c.getSystemService(NotificationManager::class.java).activeNotifications.count{it.tag==id})
        }finally{androidx.work.WorkManager.getInstance(c).cancelUniqueWork("planned-notification:$id").result.get();c.getSystemService(NotificationManager::class.java).cancel(id,0);c.getSharedPreferences("push-seen",0).edit().remove(id).commit();clearLocalFixture(c)}
    }
}
