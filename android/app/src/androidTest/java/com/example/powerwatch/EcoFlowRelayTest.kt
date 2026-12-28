package com.example.powerwatch

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import java.time.Instant
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EcoFlowRelayTest {
    @Test fun offlineSampleIsRetriedWithItsOriginalIdentityUntilExactAcknowledgement() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = context.getSharedPreferences("ecoflow_relay_private", 0)
        val token = "test-relay-key-".repeat(4)
        val source = "android-test-ups"
        val time = System.currentTimeMillis() - 1_000
        context.deleteDatabase("ecoflow_relay_outbox.db")
        prefs.edit().clear().commit()
        try {
            EcoFlowRelay(context).use { assertFalse(it.enqueue(91, time)) }
            EcoFlowRelay.configure(context, source, token)
            var firstBody: String? = null
            EcoFlowRelay(context) { receivedToken, body ->
                assertEquals(token, receivedToken)
                firstBody = body
                throw IOException()
            }.use { relay ->
                assertTrue(relay.enqueue(91, time))
                assertTrue(relay.flush()!!.contains("черзі"))
            }
            EcoFlowRelay(context) { _, body ->
                assertEquals(firstBody, body)
                SensorReply(200, 0, null)
            }.use { relay ->
                assertTrue(relay.flush()!!.contains("не підтвердив"))
            }
            var confirmations = 0
            EcoFlowRelay(context) { _, body ->
                assertEquals(firstBody, body)
                val packet = JSONObject(body)
                val sample = packet.getJSONArray("samples").getJSONObject(0)
                val metrics = sample.getJSONObject("metrics")
                assertEquals(source, packet.getString("source_id"))
                assertEquals(Instant.ofEpochMilli(time).toString(), sample.getString("observed_at"))
                assertEquals(91, metrics.getInt("battery_soc_pct"))
                assertEquals(1, metrics.length())
                assertFalse(body.contains(token))
                confirmations++
                SensorReply(200, 1, null)
            }.use { relay ->
                assertTrue(relay.flush()!!.contains("підтвердив"))
                assertEquals(null, relay.flush())
            }
            assertEquals(1, confirmations)
        } finally {
            context.deleteDatabase("ecoflow_relay_outbox.db")
            prefs.edit().clear().commit()
            Vault(context).remove("ecoflow_relay_$source")
        }
    }
}
