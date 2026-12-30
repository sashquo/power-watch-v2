package com.example.powerwatchviewer

import com.garmin.monkeybrains.serialization.MonkeyType
import com.garmin.monkeybrains.serialization.Serializer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class RadiusUpdateTest {
    private val now = Instant.parse("2026-12-27T14:00:00Z")
    private val fetched = now.minusSeconds(120)
    private val observed = now.minusSeconds(15)
    private val changed = now.minusSeconds(300)

    private fun device(state: String = "POWER_ON", at: Instant = observed) = JSONObject()
        .put("effective_state", state).put("last_observed_at", at.toString())
        .put("last_confirmed_restoration_at", changed.toString())
        .put("last_transition_at", changed.toString())
        .put("current_state_since", changed.toString())
        .put("last_known_state", state).put("device_id", "private")

    private fun status(sensor: JSONObject = device()) = JSONObject()
        .put("api_version", 1).put("sensor_schedule_group", "3.1")
        .put("devices", JSONArray().put(sensor)).put("token", "private")
        .put("schedule", JSONObject().put("group", "3.1").put("state", "ACTIVE")
            .put("fresh", true).put("last_fetched_at", fetched.toString()))

    private fun plan() = JSONObject()
        .put("group", "3.1").put("timezone", "Europe/Kyiv").put("state", "FRESH")
        .put("fetched_at", fetched.toString()).put("address", "private")
        .put("days", JSONArray().put(day()))
        .put("slots", JSONArray().put(day().put("start_utc", "2026-12-27T16:00:00Z")
            .put("end_utc", "2026-12-27T18:00:00Z")))

    private fun day() = JSONObject().put("date_local", "2026-12-27").put("status", "ScheduleApplies")

    @Test fun combinedMessageSurvivesGarminRoundTripWithOnlyAllowedFields() {
        val update = requireNotNull(RadiusUpdate.encode(plan(), status(), "default", now))
        val expected = RadiusPlan.encode(plan(), status(), "default", now).payload + mapOf(
            "api_version" to 1,
            "devices" to listOf(mapOf("effective_state" to "POWER_ON",
                "last_observed_at" to observed.toString(), "last_confirmed_restoration_at" to changed.toString()))
        )
        assertEquals(expected, update.payload)
        val wire = Serializer.serialize(update.payload)
        assertTrue(wire.size in 1..4096)
        assertEquals(MonkeyType.fromJava(expected), Serializer.deserialize(wire).single())
    }

    @Test fun confirmedOutageSurvivesAnUnavailableOrMalformedPlan() {
        val off = status(device("POWER_OFF"))
        val expected = mapOf("radius" to 1, "group" to "3.1", "api_version" to 1,
            "devices" to listOf(mapOf("effective_state" to "POWER_OFF",
                "last_observed_at" to observed.toString(), "last_transition_at" to changed.toString())))
        assertEquals(expected, RadiusUpdate.encode(plan().put("slots", JSONArray()), off, "3.1", now)?.payload)
        off.put("schedule", JSONObject().put("state", "UNAVAILABLE"))
        assertEquals(expected, RadiusUpdate.encode(null, off, "3.1", now)?.payload)
    }

    @Test fun unusableSensorLeavesOnlyThePlanAndNeverFallsBackToLastKnownState() {
        val expected = RadiusPlan.encode(plan(), status(), "default", now).payload
        for (invalid in listOf(
            status(device("UNKNOWN")), status(device(at = now.minusSeconds(901))),
            status(device(at = now.plusSeconds(1))), status(device().put("last_observed_at", "bad")),
            status().apply { remove("devices") }, status().apply { getJSONArray("devices").put(device()) }
        )) {
            assertEquals(expected, RadiusUpdate.encode(plan(), invalid, "default", now)?.payload)
            assertNull(RadiusUpdate.encode(null, invalid, "default", now))
        }
    }

    @Test fun primaryEcoFlowWinsOverPixelAndExpiresWhileQueued() {
        val row = device("POWER_OFF", now.minusSeconds(150)).put("device_id", "ecoflow-usb")
            .put("last_known_state", "POWER_OFF").put("fresh_for_s", 150)
        val current = status().put("primary_device_id", "ecoflow-usb").apply { getJSONArray("devices").put(row) }
        val update = requireNotNull(RadiusUpdate.encode(plan(), current, "default", now))
        val reading = requireNotNull(update.reading)
        assertEquals("POWER_OFF", reading.state)
        assertTrue(reading.shouldSend(reading.state, reading.observed.minusSeconds(50), reading.since))
        assertTrue(!reading.shouldSend(reading.state, reading.observed.minusSeconds(49), reading.since))
        assertTrue("device_id" !in reading.fields())
        assertEquals(update.schedule?.payload, update.current(now.plusMillis(1))?.payload)
        assertNull(RadiusUpdate.encode(null, current, "default", now.plusMillis(1)))
        current.getJSONArray("devices").put(row)
        assertNull(RadiusReading.read(current, now))
        assertNull(RadiusReading.read(status().put("primary_device_id", "ecoflow-usb"), now))
    }

    @Test fun viewerSwitchesCachedPixelToGridSourceWithoutErasingEventHistory() {
        val events = listOf(JSONObject().put("device_id", "private"))
        val old = ViewerState(deviceId = "private", timeline = JSONObject(), analytics = JSONObject(),
            previousAnalytics = JSONObject(), stability = JSONObject(), events = events)
        val current = status().put("primary_device_id", "ecoflow-usb")
        val row = device().put("device_id", "ecoflow-usb")
        val unavailable = old.withGridStatus(current)
        assertEquals("", unavailable.deviceId)
        current.getJSONArray("devices").put(row)
        val next = old.withGridStatus(current)
        assertEquals("ecoflow-usb", next.deviceId)
        assertNull(next.timeline)
        assertNull(next.analytics)
        assertNull(next.previousAnalytics)
        assertNull(next.stability)
        assertEquals(events, next.events)
        assertEquals("private", old.withGridStatus(current.apply { remove("primary_device_id") }).deviceId)
        assertEquals("ecoflow-usb", old.withGridStatus(status(row)).deviceId)
    }

    @Test fun queuedPartsExpireIndependentlyWithoutRefreshingTheirTimestamps() {
        val boundary = status(device(at = now.minusSeconds(900)))
        val update = requireNotNull(RadiusUpdate.encode(plan(), boundary, "3.1", now))
        // A transition later than the observation cannot establish its start.
        assertEquals(listOf(mapOf("effective_state" to "POWER_ON",
            "last_observed_at" to now.minusSeconds(900).toString())), update.payload["devices"])
        assertEquals(RadiusPlan.encode(plan(), boundary, "3.1", now).payload,
            update.current(now.plusSeconds(1))?.payload)
        assertNull(update.current(fetched.plusSeconds(1800)))
        val late = fetched.plusSeconds(1799)
        val fresh = status(device(at = late))
        val queued = requireNotNull(RadiusUpdate.encode(plan(), fresh, "3.1", late))
        assertTrue("slots" in queued.payload)
        assertEquals(requireNotNull(RadiusUpdate.encode(null, fresh, "3.1", late)).payload,
            queued.current(late.plusSeconds(1))?.payload)
    }

    @Test fun mismatchedOrMissingGroupBlocksBothParts() {
        assertNull(RadiusUpdate.encode(plan(), status(), "3.2", now))
        val wrong = status().apply { getJSONObject("schedule").put("group", "3.2") }
        assertNull(RadiusUpdate.encode(plan(), wrong, "default", now))
        assertNull(RadiusUpdate.encode(plan(), status().apply { remove("sensor_schedule_group") }, "default", now))
    }

    @Test fun transitionsBypassThePlanThrottleAndIdenticalSamplesDontLoop() {
        val on = requireNotNull(RadiusReading.read(status(), now))
        assertTrue(on.shouldSend(null, null, null))
        assertTrue(!on.shouldSend(on.state, observed, changed))
        assertTrue(!on.shouldSend(on.state, observed.plusSeconds(1), changed))
        assertTrue(!on.shouldSend(on.state, observed.minusSeconds(299), changed))
        assertTrue(on.shouldSend(on.state, observed.minusSeconds(300), changed))
        val off = requireNotNull(RadiusReading.read(status(device("POWER_OFF", now)), now))
        assertTrue(off.shouldSend(on.state, observed, changed))
        assertTrue(on.shouldSend(on.state, observed.minusSeconds(1), changed.minusSeconds(600)))
    }

    @Test fun legacyTransitionAndRestorationCannotProveTheCurrentEpisode() {
        for (state in listOf("POWER_ON", "POWER_OFF")) {
            val input = device(state).apply { remove("current_state_since") }
            val reading = requireNotNull(RadiusReading.read(status(input), now))
            assertEquals(state, reading.state)
            assertNull(reading.since)
            assertEquals(2, reading.fields().size)
            input.put("current_state_since", JSONObject.NULL)
            assertNull(RadiusReading.read(status(input), now)?.since)
            input.put("current_state_since", changed.toString())
            assertEquals(changed, RadiusReading.read(status(input), now)?.since)
        }
    }

    @Test fun newerPartNeverCarriesAnOlderPartOfTheUpdate() {
        val both = requireNotNull(RadiusUpdate.encode(plan(), status(), "default", now))
        val planOnly = requireNotNull(both.ordered(observed.plusSeconds(1), fetched.minusSeconds(1), "POWER_OFF"))
        assertNull(planOnly.reading)
        assertEquals(both.schedule, planOnly.schedule)
        assertNull(both.ordered(observed, fetched.plusSeconds(1), "POWER_OFF"))
        val readingOnly = requireNotNull(both.ordered(observed.minusSeconds(1), fetched.plusSeconds(1), "POWER_OFF"))
        assertNull(readingOnly.schedule)
        assertEquals(both.reading, readingOnly.reading)
    }

    @Test fun newerPlanNeedsAnotherStatusAndStaleMetadataRevokesIt() {
        val initial = status()
        val later = plan().put("fetched_at", fetched.plusSeconds(45).toString())
        assertTrue(scheduleAdvanced(later, initial))
        assertEquals("STALE", suppressConflictingPlan(later, initial)?.getString("state"))
        assertEquals("FRESH", later.getString("state"))
        val refreshed = status()
        val meta = refreshed.getJSONObject("schedule").put("last_fetched_at", fetched.plusSeconds(45).toString())
        assertTrue(!scheduleAdvanced(later, refreshed))
        assertEquals(later, suppressConflictingPlan(later, refreshed))
        meta.put("state","STALE").put("fresh",false)
        assertEquals("STALE", suppressConflictingPlan(later, refreshed)?.getString("state"))
        assertEquals("POWER_ON", RadiusUpdate.encode(later, refreshed, "default", now)?.reading?.state)
        assertNull(RadiusUpdate.encode(later, refreshed, "default", now)?.schedule)
    }

    @Test fun contradictoryStateAndAnExplicitSourceFailureCannotPassAsFresh() {
        val broken = status(device("POWER_OFF").put("last_known_state", "POWER_ON"))
        assertNull(RadiusReading.read(broken, now))
        val matching = status()
        val invalid = plan().put("source_error", "timeout")
        assertNull(RadiusUpdate.encode(invalid, matching, "default", now)?.schedule)
        matching.getJSONObject("schedule").put("state", "SUSPENDED")
        assertEquals("STALE", suppressConflictingPlan(plan(), matching, now.toEpochMilli())?.optString("state"))
    }
}
