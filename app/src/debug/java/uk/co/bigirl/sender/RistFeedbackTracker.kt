package uk.co.bigirl.sender

internal class RistFeedbackTracker {
    private val latest = mutableMapOf<Int, RistSenderStats>()
    private val lastReceived = mutableMapOf<Int, Long>()

    fun clear() {
        latest.clear()
        lastReceived.clear()
    }

    fun observe(stats: RistSenderStats) {
        if (stats.pathMask !in listOf(1, 2)) return
        if (latest[stats.pathMask]?.let { stats.sampledAtMs < it.sampledAtMs } == true) return
        if (latest[stats.pathMask]?.peerId != stats.peerId) lastReceived.remove(stats.pathMask)
        latest[stats.pathMask] = stats
        if (stats.receivedPackets > 0) lastReceived[stats.pathMask] = stats.sampledAtMs
    }

    fun feedback(nowMs: Long): List<BondedPathFeedback> = latest.values.map { stats ->
        val loss = if (stats.sentPackets >= 30 && stats.retransmittedPackets >= 0) {
            (stats.retransmittedPackets.toDouble() * 1_000 / stats.sentPackets)
                .coerceIn(0.0, 1000.0).toInt()
        } else {
            null
        }
        BondedPathFeedback(
            pathMask = stats.pathMask,
            rttMs = stats.rttMs,
            txKbps = stats.bitrateBps.coerceAtLeast(0) / 1000,
            lossPermille = loss,
            excluded = stats.rttMuted,
            feedbackFresh = lastReceived[stats.pathMask]?.let { nowMs - it in 0..3_500 } == true,
            sampledAtMs = stats.sampledAtMs,
        )
    }
}
