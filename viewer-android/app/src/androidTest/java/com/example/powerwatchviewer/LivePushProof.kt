package com.example.powerwatchviewer

import android.Manifest
import android.app.NotificationManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Run explicitly with a temporary private pairing fixture; never creates Sensor observations. */
@RunWith(AndroidJUnit4::class)
class LivePushProof {
    @get:Rule val permission=GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
    @Test fun deployedWorkerDeliversThroughFirebaseWhileActivityIsClosed() = runBlocking {
        val context=proofContext("livePush")
        val folder=context.filesDir
        val privateFile=File(folder,"live-push-config.json")
        org.junit.Assume.assumeTrue("Opt-in live test requires a private temporary pairing fixture",privateFile.exists())
        val input=try { JSONObject(privateFile.readText()) } finally { check(privateFile.delete()) }
        org.junit.Assume.assumeTrue("Requires a sandbox Firebase app", PushSupport.available(context))
        val repo=Repository(context);val manager=context.getSystemService(NotificationManager::class.java)
        check(!repo.connected) { "Use a clean sandbox for a temporary push session" }
        var eventId:String?=null
        var stage="pairing"
        try {
            repo.pair(input.getString("server"),input.getString("code"))
            stage="Firebase registration"
            val token=PushSupport.acquire(context)
            repo.request("/v1/viewer/push-token","POST",JSONObject().put("token",token))
            stage="push preferences"
            val preferences=repo.request("/v1/viewer/preferences")
            assertTrue(preferences.getBoolean("fcm_configured"));assertTrue(preferences.getBoolean("push_registered"))
            stage="Worker test-push"
            val response=repo.request("/v1/viewer/test-push","POST",JSONObject())
            assertTrue("Worker must receive FCM acceptance",response.getBoolean("accepted_by_fcm"))
            eventId=response.getString("event_id")
            stage="Android receipt"
            val deadline=System.currentTimeMillis()+90000
            while(System.currentTimeMillis()<deadline&&manager.activeNotifications.none { it.tag==eventId })kotlinx.coroutines.delay(500)
            val received=manager.activeNotifications.single { it.tag==eventId }
            assertEquals("🔔 Тест push",received.notification.extras.getString("android.title"))
            assertEquals("Тестове сповіщення",received.notification.extras.getString("android.text"))
            assertEquals(R.drawable.ic_notification,received.notification.smallIcon.resId)
            File(folder,"live-push-proof.json").writeText(JSONObject().put("tested_at",java.time.Instant.now().toString()).put("worker_fcm_accepted",true).put("android_notification_received",true).put("activity_launched",false).put("sensor_events_inserted",0).toString(2))
        } catch(e:Exception) {throw AssertionError("Live push failed at $stage (${if(e is ApiException) "HTTP ${e.status}" else e.javaClass.simpleName})")} finally {
            runCatching {repo.disconnect()}
            eventId?.let {manager.cancel(it,0);context.getSharedPreferences("push-seen",0).edit().remove(it).commit()}
        }
    }
}
