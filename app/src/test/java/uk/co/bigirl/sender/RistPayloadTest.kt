package uk.co.bigirl.sender

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class RistPayloadTest {
    @Test
    fun pathRateExpiresInsteadOfShowingStaleTraffic() {
        val rate = RistPathRate(1234, 10_000)
        assertEquals(1234L, freshRistPathRate(rate, 13_000) ?: -1L)
        assertNull(freshRistPathRate(rate, 13_001))
        assertNull(freshRistPathRate(rate, 9_999))
        assertNull(freshRistPathRate(null, 10_000))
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
