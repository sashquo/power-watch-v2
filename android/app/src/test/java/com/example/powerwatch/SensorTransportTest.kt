package com.example.powerwatch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class SensorTransportTest {
    @Test
    fun retryAfterAcceptsSecondsAndHttpDates() {
        val now = Instant.parse("2026-01-01T10:00:00Z").toEpochMilli()
        assertEquals(30_000L, retryAfterMillis("30", now))
        assertEquals(60_000L, retryAfterMillis("Thu, 01 Jan 2026 10:01:00 GMT", now))
        assertEquals(0L, retryAfterMillis("Thu, 01 Jan 2026 09:59:59 GMT", now))
        assertEquals(86_400_000L, retryAfterMillis("9223372036854775807", now))
        assertNull(retryAfterMillis("-1", now))
        assertNull(retryAfterMillis("not a header", now))
    }

    @Test
    fun androidValidationDoesNotGateAReachableRoute() {
        val wifi = SensorNetworkSnapshot(SensorNetworkTransport.WIFI, hasRoute = true)
        val mobile = SensorNetworkSnapshot(SensorNetworkTransport.CELLULAR, hasRoute = true)
        val unknown = SensorNetworkSnapshot(SensorNetworkTransport.UNKNOWN, hasRoute = false)
        assertTrue(wifi.canTryDelivery)
        assertTrue(mobile.canTryDelivery)
        assertTrue(unknown.canTryDelivery)
    }
}
