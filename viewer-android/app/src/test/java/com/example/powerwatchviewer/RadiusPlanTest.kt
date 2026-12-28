package com.example.powerwatchviewer

import com.garmin.monkeybrains.serialization.Serializer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class RadiusPlanTest {
    private val now = Instant.parse("2026-12-27T14:00:00Z")
    private val fetchedAt = now.minusSeconds(120)
    private val date = "2026-12-27"

    private fun status(
        fetched: Instant = fetchedAt,
        state: String = "ACTIVE",
        fresh: Boolean = true
    ) = JSONObject()
        .put("sensor_schedule_group", "3.1")
        .put("device_id", "data-to-omit")
        .put("schedule", JSONObject().put("group", "3.1").put("state", state)
            .put("fresh", fresh).put("last_fetched_at", fetched.toString()))

    private fun day(date: String, status: String) = JSONObject()
        .put("date_local", date)
        .put("status", status)
        .put("private_address", "data-to-omit")

    private fun slot(date: String, start: String, end: String) = day(date, "ScheduleApplies")
        .put("start_utc", start)
        .put("end_utc", end)
        .put("id", "data-to-omit")

    private fun schedule(fetched: Instant = fetchedAt) = JSONObject()
        .put("group", "3.1").put("timezone", "Europe/Kyiv").put("state", "FRESH")
        .put("fetched_at", fetched.toString()).put("token", "data-to-omit")
        .put("days", JSONArray().put(day("2026-12-29", "NoOutages"))
            .put(day("2026-12-28", "WaitingForSchedule")).put(day(date, "ScheduleApplies")))
        .put("slots", JSONArray().put(slot(date, "2026-12-27T16:00:00Z", "2026-12-27T22:00:00Z")))

    @Test fun watchEnvelopeContainsOnlyRelevantScheduleFields() {
        val data = RadiusPlan.encode(schedule(), status(), "default", now).payload
        assertEquals(setOf("radius", "group", "state", "timezone", "fetched_at", "days", "slots"), data.keys)
        assertEquals(1, data["radius"])
        assertEquals(listOf(
            mapOf("date_local" to date, "status" to "ScheduleApplies"),
            mapOf("date_local" to "2026-12-28", "status" to "WaitingForSchedule")
        ), data["days"])
        assertFalse(data.toString().contains("data-to-omit"))

        val wire = Serializer.serialize(data)
        assertTrue(wire.size in 1..4_096)
        assertEquals(1, Serializer.deserialize(wire).size)
    }

    @Test fun expiredOrUnverifiedScheduleAndOtherSelectionsCannotBeSent() {
        fun encode(plan: JSONObject, status: JSONObject, selection: String = "3.1") =
            RadiusPlan.encode(plan, status, selection, now)

        assertThrows(Exception::class.java) { encode(schedule(), status(), "3.2") }
        assertThrows(Exception::class.java) { encode(schedule(), status().put("sensor_schedule_group", "3.2")) }
        assertThrows(Exception::class.java) { encode(schedule().put("state", "STALE"), status()) }
        assertThrows(Exception::class.java) { encode(schedule(), status(fresh = false)) }
        assertThrows(Exception::class.java) { encode(schedule(), status(state = "SUSPENDED")) }
        assertThrows(Exception::class.java) { encode(schedule(), status(fetchedAt.plusSeconds(1))) }
        val stale = now.minusSeconds(1_800)
        val future = now.plusSeconds(1)
        assertThrows(Exception::class.java) { encode(schedule(stale), status(stale)) }
        assertThrows(Exception::class.java) { encode(schedule(future), status(future)) }
    }

    @Test fun supportsExplicitEmergencyAndRejectsIntervalsOutsideTheirKyivDay() {
        val invalid = schedule()
        invalid.getJSONArray("slots").getJSONObject(0).put("end_utc", "2026-12-27T22:01:00Z")
        assertThrows(Exception::class.java) { RadiusPlan.encode(invalid, status(), "3.1", now) }
        invalid.put("slots", JSONArray())
        assertThrows(Exception::class.java) { RadiusPlan.encode(invalid, status(), "3.1", now) }

        invalid.getJSONArray("days").getJSONObject(2).put("status", "EmergencyShutdowns")
        val payload = RadiusPlan.encode(invalid, status(state = "SUSPENDED"), "3.1", now).payload
        assertEquals(emptyList<Any>(), payload["slots"])
    }

    @Test fun semanticRevisionIgnoresTimestampAndEquivalentAdjacentSlots() {
        val initial = RadiusPlan.encode(schedule(), status(), "3.1", now)
        val rechecked = now.plusSeconds(60)
        val split = schedule(rechecked).put("slots", JSONArray()
            .put(slot(date, "2026-12-27T19:00:00Z", "2026-12-27T22:00:00Z"))
            .put(slot(date, "2026-12-27T16:00:00Z", "2026-12-27T19:00:00Z")))
        val equivalent = RadiusPlan.encode(split, status(rechecked), "3.1", rechecked)
        assertEquals(initial.revision, equivalent.revision)
        assertFalse(shouldSendRadiusPlan(equivalent, initial.revision, fetchedAt, now, now.plusSeconds(899), false))
        assertTrue(shouldSendRadiusPlan(equivalent, initial.revision, fetchedAt, now, now.plusSeconds(900), false))
        assertFalse(shouldSendRadiusPlan(initial, initial.revision, fetchedAt, now, now.plusSeconds(900), false))
        assertTrue(shouldSendRadiusPlan(initial, initial.revision, fetchedAt, now, now, true))

        split.getJSONArray("slots").getJSONObject(1).put("start_utc", "2026-12-27T15:30:00Z")
        val revised = RadiusPlan.encode(split, status(rechecked), "3.1", rechecked)
        assertTrue(shouldSendRadiusPlan(revised, initial.revision, fetchedAt, now, rechecked, false))
    }

    @Test fun planExpiresAtTheNextKyivDayAndOnlyFenix8Matches() {
        val fetched = Instant.parse("2026-12-27T21:59:00Z")
        val plan = RadiusPlan.encode(schedule(fetched), status(fetched), "3.1", fetched)
        assertTrue(plan.isCurrent(fetched))
        assertFalse(plan.isCurrent(Instant.parse("2026-12-27T22:00:00Z")))
        assertTrue(isRadiusWatch("fēnix 8 - 51mm"))
        assertFalse(isRadiusWatch("fēnix 7"))
        assertFalse(isRadiusWatch("Fenix 80"))
        assertFalse(isRadiusWatch("Forerunner 965"))
        assertFalse(isRadiusWatch(null))
    }
}
