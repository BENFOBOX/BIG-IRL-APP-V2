package uk.co.bigirl.sender

import org.junit.Assert.assertEquals
import org.junit.Test

class SrtlaStartupTest {
    @Test
    fun waitsForReceiverBeforeStartingLocalSrt() {
        assertEquals(SrtlaStartupAction.WAIT, srtlaStartupAction(0, false, 5_000, 15_000))
        assertEquals(SrtlaStartupAction.START, srtlaStartupAction(1, false, 5_000, 15_000))
        assertEquals(SrtlaStartupAction.WAIT, srtlaStartupAction(2, true, 6_000, 15_000))
    }

    @Test
    fun timesOutWhenNoReceiverLinkAppears() {
        assertEquals(SrtlaStartupAction.TIMEOUT, srtlaStartupAction(0, false, 15_000, 15_000))
        assertEquals(SrtlaStartupAction.START, srtlaStartupAction(1, false, 15_000, 15_000))
    }
}
