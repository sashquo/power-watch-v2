package com.example.powerwatch

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.net.UnknownHostException
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class SensorDeliveryTest {
    private val testName = "sensor_delivery_" + UUID.randomUUID()
    private val target = InstrumentationRegistry.getInstrumentation().targetContext
    private val context: Context = object : ContextWrapper(target) {
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
            target.getSharedPreferences("${testName}_$name", mode)
    }
    private val network = SensorNetworkSnapshot(SensorNetworkTransport.WIFI, hasRoute = true, internet = true)
    private lateinit var outbox: Outbox

    @Before
    fun setup() {
        Settings.configure(context, "https://example.test", "a".repeat(64), enabled = false)
        outbox = Outbox(context, "$testName.db")
    }

    @After
    fun cleanup() {
        if (::outbox.isInitialized) outbox.close()
        target.deleteDatabase("$testName.db")
        target.deleteSharedPreferences("${testName}_power_watch_private")
        target.deleteSharedPreferences("${testName}_secure")
    }

    @Test
    fun manualRetryBypassesOrdinaryBackoffAndResendsOriginalEventAfterLostReply() {
        val event = queue(1)
        val attempts = mutableListOf<String>()
        val delivery = SensorDelivery(context, outbox, readNetwork = { network }) { _, payload ->
            attempts += payload
            if (attempts.size == 1) throw UnknownHostException()
            SensorReply(200, 1, null)
        }

        val failed = delivery.flush()
        assertEquals(DeliveryOutcome.FAILED, failed.outcome)
        assertTrue(failed.acknowledgedIds.isEmpty())
        assertEquals(listOf(event), outbox.read())
        assertNull(Settings.prefs(context).getString("last_sent", null))
        assertEquals(DeliveryOutcome.DEFERRED, delivery.flush().outcome)
        val sent = delivery.flush(force = true)

        assertEquals(DeliveryOutcome.SENT, sent.outcome)
        assertEquals(setOf(event.id), sent.acknowledgedIds)
        assertEquals(attempts.first(), attempts.last())
        assertFalse(outbox.hasPending())
        assertNotNull(Settings.prefs(context).getString("last_sent", null))
    }

    @Test
    fun onlyMatchingFullAckRemovesRecordsAndLimitYieldsToOtherWork() {
        val events = (1..201).map(::queue)
        var partialAck = true
        val acknowledgementCounts = mutableListOf<Int>()
        val delivery = SensorDelivery(context, outbox, readNetwork = { network }) { _, payload ->
            val count = JSONObject(payload).getJSONArray("events").length()
            acknowledgementCounts += count
            SensorReply(200, if (partialAck) count - 1 else count, null)
        }

        assertEquals(DeliveryOutcome.FAILED, delivery.flush().outcome)
        assertEquals(201L, outbox.count())
        partialAck = false
        val capped = delivery.flush(force = true)
        assertEquals(DeliveryOutcome.SENT, capped.outcome)
        assertEquals(events.take(200).map { it.id }.toSet(), capped.acknowledgedIds)
        assertTrue(capped.morePending)
        assertEquals(listOf(events.last()), outbox.read())

        val final = delivery.flush()
        assertEquals(setOf(events.last().id), final.acknowledgedIds)
        assertFalse(final.morePending)
        assertEquals(listOf(50, 50, 50, 50, 50, 1), acknowledgementCounts)
    }

    @Test
    fun offlineKeepsQueueAndExplicitRetryRespectsServerCooldownAcrossNewDelivery() {
        queue(1)
        var route = SensorNetworkSnapshot(SensorNetworkTransport.NONE, hasRoute = false)
        var requests = 0
        val submit = { _: SensorConfig, _: String ->
            requests++
            SensorReply(429, null, null, retryAfterMillis = 90_000L)
        }
        val delivery = SensorDelivery(context, outbox, readNetwork = { route }, post = submit)

        assertEquals(DeliveryOutcome.OFFLINE, delivery.flush(force = true).outcome)
        assertEquals(0, requests)
        route = network
        assertEquals(DeliveryOutcome.FAILED, delivery.flush(force = true).outcome)
        val recreated = SensorDelivery(context, outbox, readNetwork = { route }, post = submit)
        val deferred = recreated.flush(force = true)
        assertEquals(DeliveryOutcome.DEFERRED, deferred.outcome)
        assertNotNull(deferred.retryAtElapsed)
        assertEquals(1, requests)
        assertEquals(1L, outbox.count())
    }

    private fun queue(index: Int): PendingEvent {
        val id = "delivery-test-$index"
        val payload = JSONObject().put("event_id", id).put("observed_at", "2026-01-01T10:00:00Z").toString()
        return PendingEvent(id, payload).also(outbox::add)
    }
}
