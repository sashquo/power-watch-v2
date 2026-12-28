package com.example.powerwatch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EcoFlowBleTest {
    @Test
    fun batteryLevelMustBeExactlyOneUnsignedPercent() {
        assertEquals(0, decodeBleBatteryLevel(byteArrayOf(0)))
        assertEquals(48, decodeBleBatteryLevel(byteArrayOf(48)))
        assertEquals(100, decodeBleBatteryLevel(byteArrayOf(100)))
        assertNull(decodeBleBatteryLevel(null))
        assertNull(decodeBleBatteryLevel(byteArrayOf()))
        assertNull(decodeBleBatteryLevel(byteArrayOf(25, 26)))
        assertNull(decodeBleBatteryLevel(byteArrayOf(101)))
        assertNull(decodeBleBatteryLevel(byteArrayOf(-1)))
    }

    @Test
    fun advertisedNameOnlySelectsCandidates() {
        assertTrue(isEcoFlowAdvertisedName("EcoFlow DELTA 3 Max Plus"))
        assertTrue(isEcoFlowAdvertisedName("delta 3"))
        assertTrue(isEcoFlowAdvertisedName("EF-TEST"))
        assertTrue(isEcoFlowAdvertisedName("D3M1TEST"))
        assertEquals("EcoFlow DELTA 3 Max Plus", ecoFlowDisplayName("D3M1TEST"))
        assertFalse(isEcoFlowAdvertisedName("Nearby headphones"))
        assertFalse(isEcoFlowAdvertisedName(""))
    }
}
