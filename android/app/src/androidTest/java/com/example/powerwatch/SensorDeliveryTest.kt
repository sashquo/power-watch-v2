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
        target.deleteSharedPreferences("${testName}_sensor_capture_recovery")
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

    @Test
    fun isolatesBadRowsAndPreservesTheirOriginalPayloadAfterReopen() {
        for (position in listOf(1, 25, 50)) {
            val events = (1..51).map { queue(position * 100 + it) }
            val bad = events[position - 1]
            var calls = 0
            val delivery = SensorDelivery(context, outbox, readNetwork = { network }) { _, payload ->
                calls++
                val items = JSONObject(payload).getJSONArray("events")
                if ((0 until items.length()).any { items.getJSONObject(it).getString("event_id") == bad.id })
                    SensorReply(422, null, "invalid_events")
                else SensorReply(200, items.length(), null)
            }
            val result = delivery.flush(force = true)
            assertEquals(events.map { it.id }.toSet() - bad.id, result.acknowledgedIds)
            assertEquals(setOf(bad.id), result.rejectedIds)
            assertTrue(calls <= 16)
            outbox.close()
            outbox = Outbox(context, "$testName.db")
            assertEquals(0L, outbox.count())
            outbox.readableDatabase.rawQuery("SELECT payload, rejected FROM outbox WHERE id=?", arrayOf(bad.id)).use {
                assertTrue(it.moveToFirst())
                assertEquals(bad.payload, it.getString(0))
                assertEquals("invalid_events", it.getString(1))
            }
        }
        assertEquals(3L, outbox.rejectedCount())
    }

    @Test fun oldOriginAndRetryAfterCannotCrossAnOriginChange() {
        val first = queue(1)
        val delivery = SensorDelivery(context, outbox, readNetwork = { network }) { config, payload ->
            if (config.url == "https://example.test") SensorReply(429, null, null, 90_000)
            else {
                assertFalse(payload.contains(first.id))
                SensorReply(200, 1, null)
            }
        }
        assertEquals(DeliveryOutcome.FAILED, delivery.flush().outcome)
        Settings.configure(context, "https://other.test", "b".repeat(64), false)
        val second = queue(2)
        assertEquals(setOf(second.id), delivery.flush(force = true).acknowledgedIds)
        Settings.configure(context, "https://example.test", "c".repeat(64), false)
        assertEquals(DeliveryOutcome.DEFERRED, delivery.flush(force = true).outcome)
        assertEquals(listOf(first), outbox.read())
    }

    @Test fun pauseBetweenReadAndSendPreventsPosting() {
        queue(1)
        var checks = 0
        val delivery = SensorDelivery(context, outbox, canContinue = {
            if (++checks == 2) {
                Settings.setGridSensing(context, false)
                Settings.setGridSensing(context, true)
            }
            true
        }, readNetwork = { network }) { _, _ -> error("unexpected post") }
        assertEquals(DeliveryOutcome.DEFERRED, delivery.flush().outcome)
        assertEquals(1L, outbox.count())
    }

    @Test fun failedStorageReplaysOriginalTransitionsInOrderAcrossReopen() {
        val old = PendingEvent("off", "original-off")
        val next = PendingEvent("on", "original-on")
        val origin = "https://example.test:443"
        val journal = CaptureJournal(context) { _, _ -> error("disk unavailable") }
        assertFalse(journal.save(old, origin))
        assertFalse(journal.save(next, origin))
        val reopened = CaptureJournal(context, outbox::add)
        assertTrue(reopened.drain())
        assertTrue(reopened.drain())
        assertEquals(listOf(old, next), outbox.read(origin = origin))
    }

    @Test fun legacyDatabaseRowsArePreservedAndBoundBeforeServerSwitch() {
        val name = "$testName.db"
        outbox.close()
        context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { db ->
            db.execSQL("CREATE TABLE outbox (id TEXT PRIMARY KEY, payload TEXT NOT NULL, created_at INTEGER NOT NULL)")
            db.execSQL("INSERT INTO outbox VALUES ('legacy', '{}', 10)")
            db.version = 1
        }
        outbox = Outbox(context, name)
        val origin = "https://example.test:443"
        outbox.bindUnassigned(origin)
        outbox.bindUnassigned("https://other.test:443")
        assertEquals("legacy", outbox.read(origin = origin).single().id)
    }

    @Test fun retiredSensorKeepsItsQueueAndDefersNewRequests() {
        val event = queue(1)
        var posts = 0
        val delivery = SensorDelivery(context, outbox, readNetwork = { network }) { _, _ ->
            posts++
            SensorReply(410, null, "sensor_retired")
        }
        assertEquals(DeliveryOutcome.FAILED, delivery.flush().outcome)
        assertEquals(DeliveryOutcome.DEFERRED, delivery.flush(force = true).outcome)
        assertEquals(listOf(event), outbox.read())
        assertEquals(1, posts)
    }

    @Test fun malformedAndConflictingRowsCannotBlockSiblings() {
        outbox.add(PendingEvent("malformed", "{"))
        val conflicting = queue(2)
        val valid = queue(3)
        val delivery = SensorDelivery(context, outbox, readNetwork = { network }) { _, payload ->
            if (payload.contains(conflicting.id)) SensorReply(409, null, "event_id_conflict")
            else SensorReply(200, 1, null)
        }
        val result = delivery.flush()
        assertEquals(setOf(valid.id), result.acknowledgedIds)
        assertEquals(setOf("malformed", conflicting.id), result.rejectedIds)
        assertEquals(2L, outbox.rejectedCount())
        assertEquals(0L, outbox.count())
    }

    @Test fun unknownRejectionDoesNotRemoveOrQuarantineAnything() {
        val batch = (1..3).map(::queue)
        val delivery = SensorDelivery(context, outbox, readNetwork = { network }) { _, _ ->
            SensorReply(422, null, "other")
        }
        assertEquals(DeliveryOutcome.FAILED, delivery.flush().outcome)
        assertEquals(batch, outbox.read())
        assertEquals(0L, outbox.rejectedCount())
    }

    @Test fun oldCooldownAndConnectionSurviveInPlaceUpgrade() {
        val prefs = Settings.prefs(context)
        val key = "a".repeat(64)
        context.getSharedPreferences("secure", 0).edit().clear().commit()
        Vault(context).put("device", key)
        prefs.edit().putString("url", "https://old.test")
            .putLong("server_retry_until", System.currentTimeMillis() + 90_000).commit()
        assertTrue(Settings.connection(context)?.token == key)
        val deviceId = Settings.id(context)
        queue(1)
        val delivery = SensorDelivery(context, outbox, readNetwork = { network }) { _, _ -> error("unexpected send") }
        assertEquals(DeliveryOutcome.DEFERRED, delivery.flush(force = true).outcome)
        Settings.configure(context, "https://new.test", "b".repeat(64), false)
        Settings.configure(context, "https://old.test", "c".repeat(64), false)
        assertEquals(DeliveryOutcome.DEFERRED, delivery.flush(force = true).outcome)
        assertEquals(deviceId, Settings.id(context))
        assertEquals(1L, outbox.count())
    }

    private fun queue(index: Int): PendingEvent {
        val id = "delivery-test-$index"
        val payload = JSONObject().put("event_id", id).put("observed_at", "2026-01-01T10:00:00Z").toString()
        return PendingEvent(id, payload).also(outbox::add)
    }
}
