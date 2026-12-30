package com.example.powerwatchviewer

import android.Manifest
import android.app.NotificationManager
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class PushPipelineTest {
    @get:Rule val permission=GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
    @Test fun actualStateNotificationsAreVisibleAndRetryDoesNotDuplicate() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val manager=context.getSystemService(NotificationManager::class.java)
        val off="TEST-off-${UUID.randomUUID()}";val on="TEST-on-${UUID.randomUUID()}"
        val data=mapOf("event_id" to off,"title" to "🕯 Світло зникло","body" to "🕯 TEST повідомлення.","screen" to "today")
        try {
            assertTrue(PushNotifications.show(context,data));assertFalse(PushNotifications.show(context,data))
            assertTrue(PushNotifications.show(context,data+mapOf("event_id" to on,"title" to "⚡ Світло з’явилось")))
            // NotificationManager.notify enqueues the update. Publication by
            // Android can finish after both calls and the dedupe writes return.
            fun posted() = manager.activeNotifications.filter { it.tag == off || it.tag == on }
            val deadline = SystemClock.elapsedRealtime() + 3_000L
            var active = posted()
            while (active.size < 2 && SystemClock.elapsedRealtime() < deadline) {
                Thread.sleep(50)
                active = posted()
            }
            assertEquals(2,active.size)
            assertEquals(setOf(off, on), active.map { it.tag }.toSet())
            assertEquals("🕯 Світло зникло",active.first { it.tag==off }.notification.extras.getString("android.title"))
            assertEquals("TEST повідомлення.",active.first { it.tag==off }.notification.extras.getString("android.text"))
            assertEquals(R.drawable.ic_notification,active.first {it.tag==off}.notification.smallIcon.resId)
        } finally {
            manager.cancel(off,0);manager.cancel(on,0)
            context.getSharedPreferences("push-seen",0).edit().remove(off).remove(on).commit()
        }
    }
    @Test fun notificationIconHasTransparentCornersInsteadOfSquareBackground() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val d=context.getDrawable(R.drawable.ic_notification)!!
        val bitmap=android.graphics.Bitmap.createBitmap(48,48,android.graphics.Bitmap.Config.ARGB_8888)
        d.setBounds(0,0,48,48);d.draw(android.graphics.Canvas(bitmap))
        assertEquals(0,android.graphics.Color.alpha(bitmap.getPixel(0,0)))
        assertEquals(0,android.graphics.Color.alpha(bitmap.getPixel(47,47)))
        assertTrue(android.graphics.Color.alpha(bitmap.getPixel(24,24))>0)
        val id="TEST-expired-${UUID.randomUUID()}"
        assertFalse(PushNotifications.show(context,mapOf("event_id" to id,"expires_at" to "2020-01-01T00:00:00Z")))
        assertTrue(context.getDrawable(R.mipmap.ic_launcher_round) is android.graphics.drawable.AdaptiveIconDrawable)
    }
}
