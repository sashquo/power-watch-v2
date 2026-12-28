package com.example.powerwatch

import android.content.Intent
import android.os.Build
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ManualSendTest {
    @Test fun reserveModeDoesNotCreateOrDeliverGridReadings() {
        assumeTrue(Build.MODEL.contains("sdk_gphone") || Build.FINGERPRINT.contains("generic"))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val service = Intent(context, MonitorService::class.java)
        val prefs = Settings.prefs(context)
        val previousEnabled = Settings.enabled(context)
        val previousGridSensing = Settings.gridSensing(context)
        val previousUrl = Settings.url(context)
        val pending = PendingEvent(UUID.randomUUID().toString(), "{}")
        context.stopService(service)
        try {
            prefs.edit().putBoolean("enabled", false).remove("url").remove("manual_status").commit()
            assertTrue(Settings.setGridSensing(context, false))
            val before = Outbox(context).use {
                it.add(pending)
                it.read(Int.MAX_VALUE)
            }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.startForegroundService(Intent(activity, MonitorService::class.java).setAction(MonitorService.SEND_NOW))
                }
                val deadline = SystemClock.elapsedRealtime() + 5_000
                while (prefs.getString("manual_status", "") != "failed" && SystemClock.elapsedRealtime() < deadline) {
                    SystemClock.sleep(50)
                }
                assertEquals("failed", prefs.getString("manual_status", ""))
            }
            assertEquals(before, Outbox(context).use { it.read(Int.MAX_VALUE) })
        } finally {
            context.stopService(service)
            Settings.setGridSensing(context, previousGridSensing)
            Outbox(context).use { it.remove(listOf(pending)) }
            prefs.edit().putBoolean("enabled", previousEnabled).putString("url", previousUrl)
                .remove("manual_status").remove("manual_message").apply()
        }
    }

    @Test fun pausedManualSendPersistsNewObservationWithoutInventingTransition() {
        assumeTrue(Build.MODEL.contains("sdk_gphone") || Build.FINGERPRINT.contains("generic"))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val service = Intent(context, MonitorService::class.java)
        val prefs = Settings.prefs(context)
        context.stopService(service)
        SystemClock.sleep(500)
        val previousEnabled = Settings.enabled(context)
        val previousUrl = Settings.url(context)
        try {
            prefs.edit().putBoolean("enabled", false).remove("url").remove("manual_status").commit()
            val existing = Outbox(context).use { it.read(Int.MAX_VALUE).map(PendingEvent::id).toSet() }
            val before = System.currentTimeMillis()
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.startForegroundService(Intent(activity, MonitorService::class.java).setAction(MonitorService.SEND_NOW))
                }
                val deadline = SystemClock.elapsedRealtime() + 12_000
                while (prefs.getString("manual_status", "") != "queued" && SystemClock.elapsedRealtime() < deadline) {
                    SystemClock.sleep(100)
                }
                assertEquals("queued", prefs.getString("manual_status", ""))
            }
            val created = Outbox(context).use { it.read(Int.MAX_VALUE).filter { row -> row.id !in existing } }
            assertEquals(1, created.size)
            val payload = JSONObject(created.single().payload)
            assertEquals("startup", payload.getString("kind"))
            assertTrue(java.time.Instant.parse(payload.getString("observed_at")).toEpochMilli() >= before)
            assertFalse(Settings.enabled(context))
            Outbox(context).use { it.remove(created) }
        } finally {
            context.stopService(service)
            prefs.edit().putBoolean("enabled", previousEnabled).putString("url", previousUrl)
                .remove("manual_status").remove("manual_message").apply()
        }
    }
}
