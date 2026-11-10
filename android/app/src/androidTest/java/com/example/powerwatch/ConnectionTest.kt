package com.example.powerwatch
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.core.app.ActivityScenario
import android.content.Intent
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
@RunWith(AndroidJUnit4::class)
class ConnectionTest {
    private fun awaitCondition(condition: ()->Boolean) { val limit=System.currentTimeMillis()+8000;while(!condition()&&System.currentTimeMillis()<limit)Thread.sleep(100);assertTrue(condition()) }
    @Test fun capturesDoNotHideNetworkFailureAndImportPreservesOutbox() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        context.stopService(Intent(context,MonitorService::class.java));Thread.sleep(500)
        context.deleteDatabase("powerwatch_outbox.db")
        Outbox(context).use { it.add(PendingEvent("preserved-local-test","{}")) }
        Settings.setReport(context,"HTTP 401")
        Settings.captured(context,"heartbeat","2026-01-08T00:00:00Z")
        assertEquals("HTTP 401",Settings.report(context))
        val config=SensorConfig.fromFile("Server URL: ${SensorConfig.DEFAULT_SERVER}\nDEVICE_TOKEN:\n${"a".repeat(64)}")
        Settings.configure(context,config.url,config.token,false)
        assertFalse(Settings.enabled(context));assertEquals(64,Settings.token(context).length)
        Outbox(context).use { assertEquals("preserved-local-test",it.read().single().id) }
        context.deleteDatabase("powerwatch_outbox.db")
    }
    @Test fun startingActiveMonitorRetriesAfterConfigurationSave() {
        val instrumentation=InstrumentationRegistry.getInstrumentation();val context=instrumentation.targetContext
        assumeTrue(android.os.Build.MODEL.contains("sdk_gphone")||android.os.Build.FINGERPRINT.contains("generic"))
        context.stopService(Intent(context,MonitorService::class.java));Thread.sleep(500);context.deleteDatabase("powerwatch_outbox.db")
        Settings.prefs(context).edit().remove("last_attempt").commit()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            Settings.configure(context,"https://example.test","a".repeat(64))
            scenario.onActivity { it.startForegroundService(Intent(it,MonitorService::class.java)) }
            awaitCondition { Settings.report(context).startsWith("UnknownHost") }
            val previous=Settings.prefs(context).getString("last_attempt","")
            Settings.configure(context,"https://example.test","b".repeat(64))
            scenario.onActivity { it.startForegroundService(Intent(it,MonitorService::class.java)) }
            awaitCondition { Settings.prefs(context).getString("last_attempt","")!=previous }
        }
        context.stopService(Intent(context,MonitorService::class.java));Settings.prefs(context).edit().putBoolean("enabled",false).commit()
    }
    @Test fun liveHttpsProbeValidatesStoredKeyWithoutSendingObservations() {
        val args=InstrumentationRegistry.getArguments();val token=args.getString("live_device_token");val server=args.getString("live_server")
        assumeTrue(token!=null&&server!=null)
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        context.stopService(Intent(context,MonitorService::class.java));Thread.sleep(500)
        Settings.configure(context,server!!,token!!,false)
        val good=SensorTransport.probe(SensorConfig.checked(Settings.url(context),Settings.token(context)))
        assertTrue(good.startsWith("З’єднання працює"))
        val bad=SensorTransport.probe(SensorConfig.checked(server,"0".repeat(64)))
        assertTrue(bad.startsWith("HTTP 401"))
        Vault(context).remove("device")
    }
}
