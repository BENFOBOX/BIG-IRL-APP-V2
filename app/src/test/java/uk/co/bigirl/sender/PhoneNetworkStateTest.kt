package uk.co.bigirl.sender

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneNetworkStateTest {

    @Test
    fun recognizesCellularUnderlyingVpnAsActiveSimRoute() {
        val state = PhoneNetworkState(
            activeTransport = "vpn",
            activeVpnOverCellular = true,
        )

        assertTrue(state.activeNetworkUsesCellular)
        assertFalse(state.activeNetworkUsesWifi)
    }

    @Test
    fun recognizesWifiUnderlyingVpnAsActiveWifiRoute() {
        val state = PhoneNetworkState(
            activeTransport = "vpn",
            activeVpnOverWifi = true,
        )

        assertTrue(state.activeNetworkUsesWifi)
        assertFalse(state.activeNetworkUsesCellular)
    }
}
