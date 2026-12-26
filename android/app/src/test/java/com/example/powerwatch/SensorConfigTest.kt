package com.example.powerwatch
import org.junit.Test
import org.junit.Assert.*
class SensorConfigTest {
    @Test fun savedKeyCanOnlyBeReusedAtTheSameHttpsOrigin() {
        assertTrue(SensorConfig.sameOrigin("https://EXAMPLE.test/", "https://example.test:443"))
        assertFalse(SensorConfig.sameOrigin("https://example.test", "https://other.test"))
        assertFalse(SensorConfig.sameOrigin("https://example.test", "https://example.test:8443"))
        assertFalse(SensorConfig.sameOrigin("https://example.test", "http://example.test"))
    }
    @Test fun importsPrivateFileWithBomAndWindowsLines() {
        val config=SensorConfig.fromFile("\uFEFFPower Watch Sensor\r\nServer URL: ${SensorConfig.DEFAULT_SERVER}\r\n\r\nDEVICE_TOKEN:\r\n${"a".repeat(64)}\r\n")
        assertEquals(SensorConfig.DEFAULT_SERVER,config.url);assertEquals(64,config.token.length);assertEquals(12,config.keyId.length)
    }
    @Test fun refusesViewerCodesAndTruncatedOrWrappedDeviceKeys() {
        for(text in listOf("Server URL: ${SensorConfig.DEFAULT_SERVER}\nPairing code:\n${"b".repeat(64)}", "Server URL: ${SensorConfig.DEFAULT_SERVER}\nDEVICE_TOKEN:\n${"b".repeat(32)}", "Server URL: ${SensorConfig.DEFAULT_SERVER}\nDEVICE_TOKEN:\n${"b".repeat(32)} ${"b".repeat(32)}")) {
            assertTrue(runCatching { SensorConfig.fromFile(text) }.isFailure)
        }
    }
    @Test fun refusesCredentialsInUrlAndUnexpectedPath() {
        for(url in listOf("http://example.test","https://user:pass@example.test","https://example.test/health","https://example.test?key=x"))assertTrue(runCatching { SensorConfig.checked(url,"a".repeat(64)) }.isFailure)
        assertEquals("a".repeat(64),SensorConfig.checked(SensorConfig.DEFAULT_SERVER+"/","Bearer "+"a".repeat(64)).token)
    }
}
