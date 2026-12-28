package uk.co.bigirl.sender

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteTestTransportTest {
    @Test
    fun srtlaTestsSelectTheRequestedPathsAndSameReceiver() {
        assertEquals(TransportMode.SRTLA_WIFI, remoteTestTransport("srtla_wifi"))
        assertEquals(TransportMode.SRTLA_SIM, remoteTestTransport("srtla_sim"))
        assertEquals(TransportMode.SRTLA, remoteTestTransport("srtla_multipath"))
        assertEquals(remoteTestEndpoint("srtla_multipath"), remoteTestEndpoint("srtla_wifi"))
        assertEquals(remoteTestEndpoint("srtla_multipath"), remoteTestEndpoint("srtla_sim"))
        assertNull(remoteTestTransport("unknown"))
    }

    @Test
    fun tuningIsBoundedAndAppliesOnlyToTheRequestedTransport() {
        assertTrue(remoteTestEndpoint("rist_multipath", ristRttDropMs = 1000)!!.endsWith("?rtt-drop=1000"))
        assertTrue(remoteTestEndpoint("srtla_sim", srtlaLatencyMs = 2000)!!.endsWith("&latency=2000"))
        assertNull(remoteTestEndpoint("rist_wifi", ristRttDropMs = 1000))
        assertNull(remoteTestEndpoint("rist_multipath", ristRttDropMs = 199))
        assertNull(remoteTestEndpoint("srtla_sim", srtlaLatencyMs = 5001))
        assertNull(remoteTestEndpoint("rist_multipath", srtlaLatencyMs = 2000))
        assertNull(remoteTestEndpoint("unknown", srtlaLatencyMs = 2000))
    }

    @Test
    fun bondedModeRequiresExplicitDestinationAndSupportsOtherModes() {
        assertEquals(TransportMode.BONDED_SRT, remoteTestTransport("srt_bonded"))
        assertNull(remoteTestEndpoint("srt_bonded"))
        val destination = "srt-bond://[2001:db8::1]:10010,10011/live"
        assertEquals(destination, remoteTestEndpoint("srt_bonded", destination = destination))
        assertEquals("srt://example.test:10020/live",
            remoteTestEndpoint("srt_public", destination = "srt://example.test:10020/live"))
        assertNull(remoteTestEndpoint("srt_bonded", destination = ""))
        assertNull(remoteTestEndpoint("srt_bonded", destination = "bad destination"))
        assertNull(remoteTestEndpoint("srt_bonded", destination = "srt://example.test:10020/live"))
        assertNull(remoteTestEndpoint("unknown", destination = destination))
        assertNull(remoteTestEndpoint("rist_multipath", ristRttDropMs = 1000, destination = "rist://example.test:11000"))
    }
}
