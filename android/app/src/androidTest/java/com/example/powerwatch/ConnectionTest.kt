package com.example.powerwatch
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import android.content.Intent
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
@RunWith(AndroidJUnit4::class)
class ConnectionTest {
    @Test fun capturesDoNotHideNetworkFailureAndImportPreservesOutbox() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        context.stopService(Intent(context,MonitorService::class.java));Thread.sleep(500)
        context.deleteDatabase("powerwatch_outbox.db")
        Outbox(context).use { it.add(PendingEvent("preserved-local-test","{}")) }
        Settings.setReport(context,"HTTP 401")
        Settings.captured(context,"heartbeat","2026-01-08T00:00:00Z")
        assertEquals("HTTP 401",Settings.report(context))
        val config=SensorConfig.fromFile("Server URL: https://example.test\nDEVICE_TOKEN:\n${"a".repeat(64)}")
        Settings.configure(context,config.url,config.token,false)
        assertFalse(Settings.enabled(context));assertEquals(64,Settings.token(context).length)
        Outbox(context).use { assertEquals("preserved-local-test",it.read().single().id) }
        context.deleteDatabase("powerwatch_outbox.db")
    }
    @Test fun rejectedProbePreservesActiveKeyAndHistory() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val origin = "https://example.test"
        Settings.configure(context, origin, "a".repeat(64), false)
        val previous = Settings.connection(context)
        val pending = Outbox(context).use { it.read() }
        for (status in listOf(401, 403, 410, 429, 500, 200)) {
            val result = Settings.verifyConnection(context, origin, "b".repeat(64)) {
                SensorReply(status, null, "invalid_events")
            }
            assertFalse(result.saved)
            assertTrue(previous == Settings.connection(context))
            assertEquals(pending, Outbox(context).use { it.read() })
        }
        assertTrue(Settings.verifyConnection(context, origin, "b".repeat(64)) {
            SensorReply(422, null, "invalid_events")
        }.saved)
        assertTrue(Settings.token(context) == "b".repeat(64))
    }
}
