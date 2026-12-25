package uk.co.bigirl.sender

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RistAdaptiveControllerTest {
    private fun sample(time: Long, rtt: Int, sent: Long = 100, retries: Long = 0) =
        RistSenderStats(1, rtt, sent, retries, 4_000_000, 0, time)

    @Test
    fun sustainedCongestionDecreasesQuicklyButTransientDelayDoesNot() {
        val controller = RistAdaptiveController(8_000)
        assertNull(controller.observe(0, sample(0, 40), 4_000))
        assertNull(controller.observe(1_000, sample(1_000, 500), 4_000))
        assertNull(controller.observe(2_000, sample(2_000, 40), 4_000))
        assertNull(controller.observe(3_000, sample(3_000, 500), 4_000))
        assertEquals(3_000, controller.observe(4_000, sample(4_000, 500), 4_000))
    }

    @Test
    fun increasesOnlyWithSustainedFeedbackAndEnoughMedia() {
        val controller = RistAdaptiveController(4_250)
        repeat(12) {
            assertNull(controller.observe(it * 1_000L, sample(it * 1_000L, 40), 1_000))
        }
        repeat(7) {
            val now = 12_000L + it * 1_000L
            assertNull(controller.observe(now, sample(now, 40), 4_000))
        }
        assertEquals(4_250, controller.observe(19_000, sample(19_000, 40), 4_000))
        repeat(12) {
            val now = 20_000L + it * 1_000L
            assertNull(controller.observe(now, sample(now, 40), 4_250))
        }
    }

    @Test
    fun missingOrStaleFeedbackReducesToFloorWithoutRampingUp() {
        val controller = RistAdaptiveController(2_000)
        assertNull(controller.tick(0))
        assertNull(controller.observe(4_000, sample(1_000, 40), 2_000))
        assertEquals(1_500, controller.tick(5_000))
        assertNull(controller.tick(6_000))
        assertEquals(1_125, controller.tick(7_000))
        assertEquals(1_000, controller.tick(9_000))
        assertNull(controller.tick(11_000))
    }

    @Test
    fun sustainedRetriesAlsoReduceBitrate() {
        val controller = RistAdaptiveController(8_000)
        assertNull(controller.observe(0, sample(0, 40, retries = 20), 4_000))
        assertEquals(3_000, controller.observe(1_000, sample(1_000, 40, retries = 20), 4_000))
    }
}
