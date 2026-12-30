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
    @Test fun backlogAcknowledgesCurrentIdOnlyAfterLastBatchAndPausesOnStationChange() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = context.getSharedPreferences("ecoflow_relay_private", 0)
        val source = "android-test-backlog"
        val settings = Settings.prefs(context)
        val selection = EcoFlowRelay.selectionRevision(context)
        val now = System.currentTimeMillis() - 100_000
        context.deleteDatabase("ecoflow_relay_outbox.db")
        prefs.edit().clear().commit()
        try {
            EcoFlowRelay.configure(context, source, "test-relay-key-".repeat(4))
            val counts = mutableListOf<Int>()
            val ids = mutableSetOf<String>()
            EcoFlowRelay(context) { _, body ->
                val samples = JSONObject(body).getJSONArray("samples")
                counts += samples.length()
                for (i in 0 until samples.length()) ids += samples.getJSONObject(i).getString("id")
                SensorReply(200, samples.length(), null)
            }.use { relay ->
                for (size in listOf(25, 49, 73)) {
                    counts.clear()
                    ids.clear()
                    repeat(size) { assertTrue(relay.enqueue(88, now + it)) }
                    val result = relay.drain()
                    assertEquals(ids, result.acknowledgedIds)
                    assertEquals(size > 72, result.morePending)
                    assertEquals(minOf(size, 72), ids.size)
                    assertEquals(size > 72, result.retry)
                    if (result.morePending) assertEquals(1, relay.drain().acknowledgedIds.size)
                    assertEquals(size, ids.size)
                    assertEquals(List(size / 24) { 24 } + 1, counts)
                }
                assertTrue(relay.enqueue(89, now))
                settings.edit().putLong(EcoFlowMonitorService.SELECTION, selection + 1).commit()
                assertFalse(EcoFlowRelay.configured(context))
                assertFalse(relay.enqueue(25, now))
                assertEquals(null, relay.flush())
                assertTrue(runCatching {
                    EcoFlowRelay.configure(context, source, "test-relay-key-".repeat(4), selection)
                }.isFailure)
            }
        } finally {
            context.deleteDatabase("ecoflow_relay_outbox.db")
            prefs.edit().clear().commit()
            settings.edit().putLong(EcoFlowMonitorService.SELECTION, selection).commit()
            Vault(context).remove("ecoflow_relay_$source")
        }
    }

    @Test fun oneOffFailureSchedulesNetworkRetryUntilOwnerStops() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scheduler = context.getSystemService(android.app.job.JobScheduler::class.java)
        val prefs = context.getSharedPreferences("ecoflow_relay_private", 0)
        val source = "android-test-offline"
        context.deleteDatabase("ecoflow_relay_outbox.db")
        prefs.edit().clear().commit()
        EcoFlowUploadJob.resume(context)
        try {
            EcoFlowRelay.configure(context, source, "test-relay-key-".repeat(4))
            EcoFlowRelay(context) { _, _ -> throw IOException() }.use { relay ->
                assertTrue(relay.enqueueAndFlush(source, 42, System.currentTimeMillis() - 500L).contains("черзі"))
                val pending = scheduler.allPendingJobs.single { it.service.className == EcoFlowUploadJob::class.java.name }
                assertTrue(pending.isPersisted)
                assertEquals(android.app.job.JobInfo.NETWORK_TYPE_ANY, pending.networkType)
                EcoFlowUploadJob.pause(context)
                assertEquals(null, scheduler.getPendingJob(pending.id))
                assertFalse(EcoFlowUploadJob.schedule(context))
            }
        } finally {
            EcoFlowUploadJob.pause(context)
            EcoFlowUploadJob.resume(context)
            context.deleteDatabase("ecoflow_relay_outbox.db")
            prefs.edit().clear().commit()
            Vault(context).remove("ecoflow_relay_$source")
        }
    }

    @Test fun retryAfterSurvivesRelayRecreationAndKeyRotation() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = context.getSharedPreferences("ecoflow_relay_private", 0)
        val source = "android-test-retry"
        context.deleteDatabase("ecoflow_relay_outbox.db")
        prefs.edit().clear().commit()
        try {
            EcoFlowRelay.configure(context, source, "test-relay-key-".repeat(4))
            EcoFlowRelay(context) { _, _ -> SensorReply(429, null, null, 90_000L) }.use {
                assertTrue(it.enqueue(55, System.currentTimeMillis() - 1000L))
                assertTrue(it.drain().retry)
            }
            EcoFlowRelay.configure(context, source, "rotated-fake-key-".repeat(4))
            EcoFlowRelay(context) { _, _ -> error("unexpected send") }.use {
                val pending = it.drain()
                assertTrue(pending.retry && pending.morePending)
                assertTrue(pending.acknowledgedIds.isEmpty())
            }
        } finally {
            context.deleteDatabase("ecoflow_relay_outbox.db")
            prefs.edit().clear().commit()
            Vault(context).remove("ecoflow_relay_$source")
        }
    }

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
