package uk.co.bigirl.sender

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TransportModePathTest {

    @Test
    fun ristPathChangesKeepTheStreamOnlyWhileAPathSurvives() {
        val multipath = TransportMode.RIST_MULTIPATH
        assertTrue(canUpdateRistPathInPlace(multipath, true, false, null, 41L))
        assertTrue(canUpdateRistPathInPlace(multipath, true, false, 42L, 41L))
        assertFalse(canUpdateRistPathInPlace(multipath, true, false, null, null))
        assertFalse(canUpdateRistPathInPlace(multipath, false, false, 42L, 41L))
        assertFalse(canUpdateRistPathInPlace(multipath, true, true, 42L, 41L))
        assertFalse(canUpdateRistPathInPlace(TransportMode.RIST_WIFI, true, false, 42L, null))
    }

    @Test
    fun idlePathsShowReadinessWithoutShowingZeroTraffic() {
        assertEquals("standby", idlePathOverlayLabel(false, true))
        assertEquals("unavailable", idlePathOverlayLabel(false, false))
        assertEquals(null, idlePathOverlayLabel(true, true))
    }

    @Test
    fun pathRateShowsMeasuredTrafficAndDistinguishesUnavailableLinks() {
        assertEquals(
            "0 Kbps",
            pathRateOverlayLabel(true, true, true, true, true, 0),
        )
        assertEquals(
            "no link",
            pathRateOverlayLabel(true, true, true, true, false, null),
        )
        assertEquals(
            "measuring",
            pathRateOverlayLabel(true, true, true, true, null, null),
        )
        assertEquals(
            "n/a",
            pathRateOverlayLabel(true, true, true, true, null, null, supportsMeasurement = false),
        )
        assertEquals(
            "not selected",
            pathRateOverlayLabel(true, true, false, true, null, null),
        )
    }

    @Test
    fun receiverRateDoesNotReportZeroWhileWaitingForMedia() {
        assertEquals("waiting", receiverRateLabel(true, false, 0))
        assertEquals("0 Kbps", receiverRateLabel(true, true, 0))
        assertEquals("n/a", receiverRateLabel(true, true, null))
        assertEquals("unavailable", receiverRateLabel(false, false, null))
    }

    @Test
    fun convertsSrtlaPerPathBytesPerSecondToKilobitsPerSecond() {
        assertEquals(8L, bytesPerSecondToKbps(1_000) ?: -1L)
        assertNull(bytesPerSecondToKbps(-1))
    }

    @Test
    fun selectedPathLabelsDoNotConfuseSelectionWithDefaultRouteOrConnection() {
        assertEquals("selected", selectedPathOverlayLabel(NetworkPathSelection.WIFI_AND_SIM, true, true))
        assertEquals("selected", selectedPathOverlayLabel(NetworkPathSelection.WIFI_AND_SIM, true, false))
        assertEquals("not selected", selectedPathOverlayLabel(NetworkPathSelection.SIM_ONLY, true, true))
        assertEquals("selected", selectedPathOverlayLabel(NetworkPathSelection.SIM_ONLY, true, false))
        assertEquals(null, selectedPathOverlayLabel(NetworkPathSelection.WIFI_AND_SIM, false, false))
        assertEquals(null, selectedPathOverlayLabel(null, true, false))
    }

    @Test
    fun exposesWifiSimAndCombinedSrtlaAndRistTests() {
        assertEquals(NetworkPathSelection.WIFI_ONLY, TransportMode.SRTLA_WIFI.networkPaths)
        assertEquals(NetworkPathSelection.SIM_ONLY, TransportMode.SRTLA_SIM.networkPaths)
        assertEquals(NetworkPathSelection.WIFI_AND_SIM, TransportMode.SRTLA.networkPaths)
        assertEquals(NetworkPathSelection.WIFI_ONLY, TransportMode.RIST_WIFI.networkPaths)
        assertEquals(NetworkPathSelection.SIM_ONLY, TransportMode.RIST.networkPaths)
        assertEquals(NetworkPathSelection.WIFI_AND_SIM, TransportMode.RIST_MULTIPATH.networkPaths)

        assertTrue(TransportMode.SRTLA_WIFI.isSrtla)
        assertTrue(TransportMode.RIST_WIFI.isRist)
    }

    @Test
    fun pathSelectionsReportCorrectLinkCounts() {
        assertEquals(1, NetworkPathSelection.WIFI_ONLY.maxPaths)
        assertEquals(1, NetworkPathSelection.SIM_ONLY.maxPaths)
        assertEquals(2, NetworkPathSelection.WIFI_AND_SIM.maxPaths)
    }

    @Test
    fun repeatedMultipathAvailabilityDoesNotRestartActiveSender() {
        assertTrue(ignoreRepeatedRistAvailability(TransportMode.RIST_MULTIPATH, 41L, 41L, true, false))
        assertFalse(ignoreRepeatedRistAvailability(TransportMode.RIST_MULTIPATH, null, 41L, true, false))
        assertFalse(ignoreRepeatedRistAvailability(TransportMode.RIST_MULTIPATH, 40L, 41L, true, false))
        assertFalse(ignoreRepeatedRistAvailability(TransportMode.RIST_MULTIPATH, 41L, 41L, false, false))
        assertFalse(ignoreRepeatedRistAvailability(TransportMode.RIST_MULTIPATH, 41L, 41L, true, true))
        assertFalse(ignoreRepeatedRistAvailability(TransportMode.RIST_WIFI, 41L, 41L, true, false))
        assertFalse(ignoreRepeatedRistAvailability(TransportMode.SRTLA, 41L, 41L, true, false))
    }

    @Test
    fun usesDefaultRouteOnlyWhenExactlyOneSelectedPathIsTheActiveNetwork() {
        assertTrue(
            shouldUseActiveDefaultNetwork(
                selectedNetworkHandles = Pair(null, 42L),
                activeNetworkHandle = 42L,
            ),
        )
        assertFalse(
            shouldUseActiveDefaultNetwork(
                selectedNetworkHandles = Pair(41L, 42L),
                activeNetworkHandle = 42L,
            ),
        )
        assertFalse(
            shouldUseActiveDefaultNetwork(
                selectedNetworkHandles = Pair(null, 42L),
                activeNetworkHandle = 41L,
            ),
        )
        assertFalse(
            shouldUseActiveDefaultNetwork(
                selectedNetworkHandles = Pair(0L, null),
                activeNetworkHandle = 0L,
            ),
        )
    }

    @Test
    fun usesVpnDefaultRouteForSingleSimPathButNotWifiOrMultipath() {
        assertTrue(
            shouldUseActiveDefaultNetwork(
                selectedNetworkHandles = Pair(null, 42L),
                activeNetworkHandle = 43L,
                activeNetworkIsVpnOverCellular = true,
            ),
        )
        assertFalse(
            shouldUseActiveDefaultNetwork(
                selectedNetworkHandles = Pair(41L, null),
                activeNetworkHandle = 43L,
                activeNetworkIsVpnOverCellular = true,
            ),
        )
        assertFalse(
            shouldUseActiveDefaultNetwork(
                selectedNetworkHandles = Pair(41L, 42L),
                activeNetworkHandle = 43L,
                activeNetworkIsVpnOverCellular = true,
            ),
        )
        assertFalse(
            shouldUseActiveDefaultNetwork(
                selectedNetworkHandles = Pair(null, 42L),
                activeNetworkHandle = 43L,
            ),
        )
    }
}
