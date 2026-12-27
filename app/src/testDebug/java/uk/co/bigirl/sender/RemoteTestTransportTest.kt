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
}
