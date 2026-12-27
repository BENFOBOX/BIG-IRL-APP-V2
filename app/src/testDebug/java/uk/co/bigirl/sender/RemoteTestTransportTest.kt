package uk.co.bigirl.sender

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
}
