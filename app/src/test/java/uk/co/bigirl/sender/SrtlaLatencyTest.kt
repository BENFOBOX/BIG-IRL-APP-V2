package uk.co.bigirl.sender

import java.net.URI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SrtlaLatencyTest {
    @Test
    fun optionalLatencyReachesTheLocalSrtEndpoint() {
        val config = SrtlaConfig.parseEndpoint("srtla://receiver:10012?streamid=live&latency=2000")!!
        assertEquals(2000, config.latencyMs)
        assertEquals("streamid=live&latency=2000", URI(config.localSrtEndpoint(12345)).rawQuery)
    }

    @Test
    fun existingEndpointDoesNotChangeTheSrtLatency() {
        val config = SrtlaConfig.parseEndpoint("srtla://receiver:10012?streamid=live")!!
        assertNull(config.latencyMs)
        assertEquals("streamid=live", URI(config.localSrtEndpoint(12345)).rawQuery)
    }

    @Test
    fun rejectsInvalidOrRepeatedLatency() {
        for (latency in listOf("0", "119", "5001", "-1", "x", "2000&latency=2000")) {
            assertNull(SrtlaConfig.parseEndpoint("srtla://receiver:10012?streamid=live&latency=$latency"))
        }
        assertTrue(SrtlaConfig.parseEndpoint("srtla://receiver:10012?latency=120&streamid=live") != null)
        assertTrue(SrtlaConfig.parseEndpoint("srtla://receiver:10012?latency=5000&streamid=live") != null)
    }
}
