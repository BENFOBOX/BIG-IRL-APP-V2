package uk.co.bigirl.sender

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class RistPayloadTest {
    @Test
    fun pathRateExpiresInsteadOfShowingStaleTraffic() {
        val rate = PathTxRate(1234, 10_000)
        assertEquals(1234L, freshPathTxRate(rate, 13_000) ?: -1L)
        assertNull(freshPathTxRate(rate, 13_001))
        assertNull(freshPathTxRate(rate, 9_999))
        assertNull(freshPathTxRate(null, 10_000))
    }

    @Test
    fun displayUsesCurrentTimeWhenSampleArrivesAfterLastUiTick() {
        val rate = PathTxRate(1234, 10_500)
        assertEquals(1234L, displayedPathTxRate(rate, 10_000, 10_600) ?: -1L)
        assertNull(displayedPathTxRate(rate, 14_000, 14_000))
    }

    @Test
    fun splitsLargePayloadOnTransportPacketBoundaries() {
        val input = ByteArray(188 * 13) { it.toByte() }
        val payloads = mutableListOf<ByteArray>()

        sendRistPayloads(input) { payloads.add(it) }

        assertEquals(listOf(188 * 6, 188 * 6, 188), payloads.map { it.size })
        assertArrayEquals(input, payloads.reduce { first, second -> first + second })
    }

    @Test
    fun keepsSmallPayloadIntact() {
        val input = ByteArray(188 * 6)
        val payloads = mutableListOf<ByteArray>()

        sendRistPayloads(input) { payloads.add(it) }

        assertEquals(1, payloads.size)
        assertSame(input, payloads.single())
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsIncompleteTransportPacket() {
        sendRistPayloads(ByteArray(189)) { }
    }
}
