package com.example.powerwatch

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

class SensorReliabilityTest {
    @Test fun timeZoneFallbackKeepsKyivDstRules() {
        val oldZone = kyivZone { if (it == "Europe/Kiev") ZoneId.of(it) else error("missing") }
        assertEquals(ZoneOffset.UTC, kyivZone { error("missing") })
        assertEquals("Europe/Kyiv", kyivZone().id)
        for ((date, hours) in mapOf("2026-03-29" to 23L, "2026-10-25" to 25L)) {
            val start = LocalDate.parse(date).atStartOfDay(oldZone)
            assertEquals(hours, ChronoUnit.HOURS.between(start, start.plusDays(1)))
        }
    }

    @Test fun onlyExactValidationErrorsIsolateRows() {
        assertTrue(SensorReply(422, null, "invalid_events").rejectsEvents())
        assertTrue(SensorReply(409, null, "event_id_conflict").rejectsEvents())
        for (code in listOf(200, 400, 401, 403, 410, 429, 500, 503))
            assertFalse(SensorReply(code, null, "invalid_events").rejectsEvents())
        assertFalse(SensorReply(422, null, "other").rejectsEvents())
    }

    @Test fun deliveryComparesInstantsAcrossFractionalSecond() {
        val initial = Instant.parse("2026-10-01T10:00:00Z")
        assertFalse(showManualResult(initial, "2026-10-01T10:00:00.200Z"))
        assertTrue(showManualResult(initial.plusMillis(200), initial.toString()))
        assertTrue(showManualResult(initial, null))
    }

    @Test fun oldOrFutureBleDataIsNeverPresentedAsCurrent() {
        fun read(age: Long) = stationSummary(EcoFlowMonitorService.CHARGE_READ, 1_000_000, 88, 1_000_000 + age)
        assertTrue(read(0).startsWith("88%"))
        assertTrue(read(300_000).startsWith("88%"))
        assertTrue(read(300_001).startsWith("Дані застаріли"))
        assertTrue(read(-1).startsWith("Перевір час"))
        assertEquals("Недоступно", stationSummary("Недоступно", 0, -1, 0))
    }

    @Test fun invalidPortOrAuthorityCannotReuseAStoredCredential() {
        val host = "https://example.test"
        for (invalid in listOf("$host:", "$host:0", "$host:65536", "$host/%2f", "$host?x=y",
            "https://fake@example.test", "http://example.test"))
            assertNull(SensorConfig.originOf(invalid))
        assertEquals("https://example.test:443", SensorConfig.originOf("https://EXAMPLE.test/"))
        val token = "c".repeat(64)
        assertFalse(SensorConfig.checked(host, token).toString().contains(token))
    }
}
