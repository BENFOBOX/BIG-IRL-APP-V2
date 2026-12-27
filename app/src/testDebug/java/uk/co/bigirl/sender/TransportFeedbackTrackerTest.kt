package uk.co.bigirl.sender

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TransportFeedbackTrackerTest {
    private fun srtla(queued: Long, ack: Long, epoch: Long = 1, ackAge: Long = 0) =
        SrtlaLinkFeedback(1, 50, 2_000, 10, ackAge, queued, ack, epoch, false)

    @Test
    fun srtlaNeedsProgressAndExpiresFrozenSnapshots() {
        val tracker = SrtlaFeedbackTracker()
        assertTrue(tracker.observe(0, listOf(srtla(100, 10))).isEmpty())
        val fresh = tracker.observe(1_000, listOf(srtla(110, 20))).single()
        assertTrue(fresh.feedbackFresh)
        assertEquals(1_000, fresh.sampledAtMs)
        val frozen = tracker.observe(4_000, listOf(srtla(110, 20))).single()
        assertFalse(frozen.feedbackFresh)
        assertEquals(1_000, frozen.sampledAtMs)
    }

    @Test
    fun srtlaReconnectAndCounterResetRequireNewProgress() {
        val tracker = SrtlaFeedbackTracker()
        tracker.observe(0, listOf(srtla(100, 10)))
        assertTrue(tracker.observe(1_000, listOf(srtla(110, 20, epoch = 2))).isEmpty())
        assertTrue(tracker.observe(2_000, listOf(srtla(1, 0, epoch = 2))).isEmpty())
        assertFalse(tracker.observe(3_000, listOf(srtla(2, 0, epoch = 2))).single().feedbackFresh)
        assertTrue(tracker.observe(4_000, listOf(srtla(3, 10, epoch = 2))).single().feedbackFresh)
    }

    @Test
    fun ristTracksControlFeedbackAndLossSeparatelyPerPath() {
        val tracker = RistFeedbackTracker()
        tracker.observe(RistSenderStats(1, 50, 100, 20, 2_000_000, 0, 1_000, 1, 1))
        tracker.observe(RistSenderStats(2, 300, 10, 5, 500_000, 0, 1_000, 2, 0, true))
        val paths = tracker.feedback(2_000).associateBy { it.pathMask }
        assertEquals(200, paths.getValue(1).lossPermille)
        assertTrue(paths.getValue(1).feedbackFresh)
        assertNull(paths.getValue(2).lossPermille)
        assertTrue(paths.getValue(2).excluded)
        assertFalse(paths.getValue(2).feedbackFresh)
        assertFalse(tracker.feedback(5_000).first { it.pathMask == 1 }.feedbackFresh)
    }

    @Test
    fun ristDoesNotReuseFeedbackAfterPeerReplacement() {
        val tracker = RistFeedbackTracker()
        tracker.observe(RistSenderStats(1, 50, 100, 0, 2_000_000, 0, 1_000, 1, 1))
        tracker.observe(RistSenderStats(2, 50, 100, 0, 2_000_000, 0, 2_000, 1, 0))
        assertFalse(tracker.feedback(2_000).single().feedbackFresh)
    }

    @Test
    fun nativeFeedbackParserRejectsMalformedValues() {
        assertNull(parseSrtlaLinkFeedback(1, longArrayOf(1)))
        assertNull(parseSrtlaLinkFeedback(3, LongArray(8)))
        assertNull(parseSrtlaLinkFeedback(1, longArrayOf(1, 2, 1001, 0, 0, 0, 0, 0)))
        assertNull(parseSrtlaLinkFeedback(1, longArrayOf(1, Long.MAX_VALUE, 0, 0, 0, 0, 0, 0)))
        val result = parseSrtlaLinkFeedback(2, longArrayOf(50, 250_000, 10, 100, 12, 8, 1, 1))!!
        assertEquals(2_000L, result.txKbps)
        assertTrue(result.excluded)
    }
}
