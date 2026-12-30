package com.example.powerwatch
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.core.app.ActivityScenario
import android.content.Intent
import android.os.Build
import org.json.JSONObject
import org.junit.Assume.assumeTrue
@RunWith(AndroidJUnit4::class)
class OutboxTest {
    @Test fun emulatorServiceDebouncesPluggedAndKeepsOfflineTransitions() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("simulateBattery") == "yes")
        assumeTrue(Build.HARDWARE in setOf("ranchu", "goldfish"))
        val instrumentation=InstrumentationRegistry.getInstrumentation();val context=instrumentation.targetContext
        fun shell(command: String) { instrumentation.uiAutomation.executeShellCommand(command).close() }
        context.stopService(Intent(context,MonitorService::class.java));Thread.sleep(1000)
        context.deleteDatabase("powerwatch_outbox.db")
        try {
        shell("dumpsys battery set usb 0");shell("dumpsys battery set wireless 0");shell("dumpsys battery set ac 1");shell("dumpsys battery set level 100")
        ActivityScenario.launch(MainActivity::class.java).use {
            Settings.configure(context,"https://example.test","a".repeat(64))
            it.onActivity { activity->activity.startForegroundService(Intent(activity,MonitorService::class.java)) }
            Thread.sleep(2500)
            Outbox(context).use { db->val initial=db.read().map { e->JSONObject(e.payload) };assertEquals(1,initial.count { e->e.getString("kind")=="startup" });assertEquals("POWER_ON",initial.first().getString("state")) }
            shell("dumpsys battery set ac 0");Thread.sleep(3000);shell("dumpsys battery set ac 1");Thread.sleep(13000)
            Outbox(context).use { db->assertEquals(0,db.read().count { e->JSONObject(e.payload).getString("kind")=="transition" }) }
            shell("dumpsys battery set ac 0");Thread.sleep(15000)
            Outbox(context).use { db->val transitions=db.read().map { e->JSONObject(e.payload) }.filter { e->e.getString("kind")=="transition" };assertEquals(1,transitions.size);assertEquals("POWER_OFF",transitions[0].getString("state")) }
            shell("dumpsys battery set ac 1");Thread.sleep(15000)
            Outbox(context).use { db->val transitions=db.read().map { e->JSONObject(e.payload) }.filter { e->e.getString("kind")=="transition" };assertEquals(2,transitions.size);assertEquals("POWER_ON",transitions[1].getString("state")) }
        }
        } finally {
            shell("dumpsys battery reset")
            context.stopService(Intent(context, MonitorService::class.java))
            Settings.prefs(context).edit().putBoolean("enabled", false).commit()
        }
    }
    @Test fun durableQueueReopensAndDeduplicates() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        context.deleteDatabase("powerwatch_outbox.db")
        Outbox(context).use { it.add(PendingEvent("test-id","{}"));it.add(PendingEvent("test-id","{}"));assertEquals(1L,it.count()) }
        Outbox(context).use { assertEquals("test-id",it.read()[0].id);it.remove(it.read());assertEquals(0L,it.count()) }
    }
    @Test fun secretStoredEncrypted() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        Settings.configure(context,"https://example.test","c".repeat(64))
        assertEquals("c".repeat(64),Settings.token(context))
        assertFalse(Settings.prefs(context).contains("token"))
        assertFalse(context.getSharedPreferences("secure",0).getString("sensor_connection", null)!!.contains("c".repeat(64)))
        Settings.prefs(context).edit().putBoolean("enabled",false).commit()
    }
}
