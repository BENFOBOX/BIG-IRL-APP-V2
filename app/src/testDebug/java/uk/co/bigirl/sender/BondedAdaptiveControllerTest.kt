package uk.co.bigirl.sender

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BondedAdaptiveControllerTest {
    private fun path(
        mask: Int,
        time: Long,
        rtt: Int = 40,
        rate: Long = 2_000,
        loss: Int? = 0,
        excluded: Boolean = false,
        fresh: Boolean = true,
    ) = BondedPathFeedback(mask, rtt, rate, loss, excluded, fresh, time)

    @Test
    fun sustainedCongestionOnACarryingPathReducesTarget() {
        val controller = BondedAdaptiveController(8_000)
        assertNull(controller.tick(0, 3, listOf(path(1, 0), path(2, 0, rtt = 300)), 4_000))
        assertNull(controller.tick(1_000, 3, listOf(path(1, 1_000), path(2, 1_000, rtt = 900)), 4_000))
        assertEquals(3_000, controller.tick(2_000, 3, listOf(path(1, 2_000), path(2, 2_000, rtt = 900)), 4_000))
    }

    @Test
    fun excludedOrLowTrafficPathDoesNotThrottleAHealthyCarrier() {
        val controller = BondedAdaptiveController(4_250)
        repeat(7) { i ->
            val now = i * 1_000L
            assertNull(controller.tick(now, 3, listOf(
                path(1, now, rate = 4_000),
                path(2, now, rtt = 5_000, rate = 10, loss = 900, excluded = true),
            ), 4_000))
        }
        assertEquals(4_250, controller.tick(7_000, 3, listOf(
            path(1, 7_000, rate = 4_000), path(2, 7_000, rtt = 5_000, rate = 10, loss = 900),
        ), 4_000))
    }

    @Test
    fun staleOrMissingDeliveryFeedbackPreventsRampAndReducesRate() {
        val controller = BondedAdaptiveController(8_000)
        assertNull(controller.tick(0, 3, listOf(path(1, 0), path(2, 0)), 4_000))
        repeat(4) { i ->
            val now = (i + 1) * 1_000L
            assertNull(controller.tick(now, 3, listOf(path(1, now), path(2, now, fresh = false)), 4_000))
        }
        assertEquals(3_000, controller.tick(5_000, 3, listOf(path(1, 5_000), path(2, 5_000, fresh = false)), 4_000))
    }

    @Test
    fun transientLossAndFrequentDuplicateTicksDoNotTriggerChanges() {
        val controller = BondedAdaptiveController(8_000)
        assertNull(controller.tick(0, 1, listOf(path(1, 0)), 4_000))
        assertNull(controller.tick(1_000, 1, listOf(path(1, 1_000, loss = 300)), 4_000))
        assertNull(controller.tick(1_250, 1, listOf(path(1, 1_250, loss = 300)), 4_000))
        assertNull(controller.tick(2_000, 1, listOf(path(1, 2_000)), 4_000))
        assertEquals(4_000, controller.targetKbps)
    }

    @Test
    fun aRepeatedSnapshotIsNotCountedAsTwoCongestedSamples() {
        val controller = BondedAdaptiveController(8_000)
        assertNull(controller.tick(0, 1, listOf(path(1, 0)), 4_000))
        val congested = path(1, 1_000, loss = 300)
        assertNull(controller.tick(1_000, 1, listOf(congested), 4_000))
        assertNull(controller.tick(2_000, 1, listOf(congested), 4_000))
        assertEquals(3_000, controller.tick(3_000, 1, listOf(path(1, 3_000, loss = 300)), 4_000))
    }

    @Test
    fun resetDoesNotCarryBaselinesOrAssumeFreshFeedbackAfterReconnect() {
        val controller = BondedAdaptiveController(8_000)
        assertNull(controller.tick(0, 1, listOf(path(1, 0, rtt = 20)), 4_000))
        controller.resetFeedback()
        assertNull(controller.tick(10_000, 1, listOf(path(1, 10_000, rtt = 500)), 4_000))
        assertNull(controller.tick(11_000, 1, listOf(path(1, 11_000, rtt = 500)), 4_000))
    }

    @Test
    fun losingAPathOrReconnectingStartsWithLessDemand() {
        val controller = BondedAdaptiveController(8_000)
        assertNull(controller.tick(0, 3, listOf(path(1, 0), path(2, 0)), 4_000))
        assertEquals(3_000, controller.tick(1_000, 1, listOf(path(1, 1_000)), 4_000))
        assertEquals(2_250, controller.onDisruption(1_500))
        assertEquals(2_250, controller.targetKbps)
    }
}
