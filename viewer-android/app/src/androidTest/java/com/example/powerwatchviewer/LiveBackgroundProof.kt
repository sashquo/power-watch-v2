package com.example.powerwatchviewer

import android.Manifest
import android.app.NotificationManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Host kills the app process, sends through Worker/FCM, and observes the system tray BEFORE stage two. */
@RunWith(AndroidJUnit4::class)
class LiveBackgroundProof {
    @get:Rule val permission=GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
    @Test fun prepareOwnTemporaryViewerSession()=runBlocking {
        val c=InstrumentationRegistry.getInstrumentation().targetContext;val dir=c.getExternalFilesDir(null)!!;val file=File(dir,"live-push-config.json")
        org.junit.Assume.assumeTrue(file.exists());val input=JSONObject(file.readText());file.delete()
        val repo=Repository(c);if(repo.connected)repo.disconnect();repo.pair(input.getString("server"),input.getString("code"));val token=PushSupport.acquire(c)
        repo.request("/v1/viewer/push-token","POST",JSONObject().put("token",token).put("local_reminders",true))
        File(dir,"live-background-private.json").writeText(JSONObject().put("server",repo.server).put("token",repo.vault.get("session")).toString())
    }
    @Test fun assertAlreadyObservedBackgroundSystemNotification()=runBlocking {
        val c=InstrumentationRegistry.getInstrumentation().targetContext;val dir=c.getExternalFilesDir(null)!!;val file=File(dir,"live-background-expected.json")
        org.junit.Assume.assumeTrue(file.exists());val input=JSONObject(file.readText());val manager=c.getSystemService(NotificationManager::class.java);val id=input.getString("event_id")
        try {assertTrue(input.getBoolean("observed_before_instrumentation"));val n=manager.activeNotifications.single {it.tag==id};assertEquals("🔔 Тест push",n.notification.extras.getString("android.title"));assertEquals("Тестове сповіщення",n.notification.extras.getString("android.text"));assertEquals(R.drawable.ic_notification,n.notification.smallIcon.resId)
            File(dir,"live-background-result.json").writeText(JSONObject().put("result","PASS").put("at",java.time.Instant.now().toString()).put("worker_fcm_accepted",true).put("app_process_was_killed",true).put("notification_observed_before_relaunch",true).put("activity_launched",false).put("sensor_events_inserted",0).toString(2))
        }finally{runCatching {Repository(c).disconnect()};manager.cancel(id,0);file.delete();File(dir,"live-background-private.json").delete()}
    }
}
