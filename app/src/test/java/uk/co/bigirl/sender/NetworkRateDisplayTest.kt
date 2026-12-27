package uk.co.bigirl.sender

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NetworkRateDisplayTest {
    @Test
    fun displayUsesCurrentTimeWhenSampleArrivesAfterLastUiTick() {
        val rate = PathTxRate(1234, 10_500)
        assertEquals(1234L, displayedPathTxRate(rate, 10_000, 10_600) ?: -1L)
        assertNull(displayedPathTxRate(rate, 14_000, 14_000))
    }
}
