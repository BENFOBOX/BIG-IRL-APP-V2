package uk.co.bigirl.sender

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoBitrateControlTest {
    @Test
    fun bitrateRequestedWhileWaitingIsAppliedAfterEncoderStarts() {
        val applied = mutableListOf<Int>()
        assertFalse(applyVideoBitrateWhenRunning(false, 4_000) { applied.add(it) })
        assertTrue(applied.isEmpty())
        assertTrue(applyVideoBitrateWhenRunning(true, 4_000) { applied.add(it) })
        assertEquals(listOf(4_000_000), applied)
    }

    @Test
    fun runningEncoderReceivesTheRequestedBitrate() {
        var value = 0
        assertTrue(applyVideoBitrateWhenRunning(true, 3_500) { value = it })
        assertEquals(3_500_000, value)
    }
}
