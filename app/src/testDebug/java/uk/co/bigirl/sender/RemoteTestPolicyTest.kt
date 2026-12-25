package uk.co.bigirl.sender

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteTestPolicyTest {
    @Test
    fun stopsAtDeadlineEvenWhenControllerIsConnected() {
        assertFalse(remoteTestMustStop(9_999, 10_000, 9_000, 15_000))
        assertTrue(remoteTestMustStop(10_000, 10_000, 9_000, 15_000))
    }

    @Test
    fun stopsAfterProlongedControllerLossBeforeDeadline() {
        assertFalse(remoteTestMustStop(16_000, 60_000, 1_000, 15_000))
        assertTrue(remoteTestMustStop(16_001, 60_000, 1_000, 15_000))
    }
}
