package uk.co.bigirl.sender

internal class SrtlaFeedbackTracker {
    private data class Snapshot(val stats: SrtlaLinkFeedback, val advancedAtMs: Long)

    private val snapshots = mutableMapOf<Int, Snapshot>()

    fun clear() = snapshots.clear()

    fun observe(nowMs: Long, stats: List<SrtlaLinkFeedback>): List<BondedPathFeedback> =
        stats.mapNotNull { current ->
            val previous = snapshots[current.pathMask]
            if (previous == null || previous.stats.epoch != current.epoch ||
                current.queuedPackets < previous.stats.queuedPackets ||
                current.ackEntries < previous.stats.ackEntries
            ) {
                snapshots[current.pathMask] = Snapshot(current, nowMs)
                return@mapNotNull null
            }
            val progressed = current.queuedPackets > previous.stats.queuedPackets ||
                current.ackEntries > previous.stats.ackEntries
            val snapshot = if (progressed) Snapshot(current, nowMs) else previous
            snapshots[current.pathMask] = snapshot
            val age = nowMs - snapshot.advancedAtMs
            BondedPathFeedback(
                pathMask = current.pathMask,
                rttMs = snapshot.stats.rttMs,
                txKbps = snapshot.stats.txKbps,
                lossPermille = snapshot.stats.lossPermille,
                excluded = snapshot.stats.excluded,
                feedbackFresh = snapshot.stats.ackEntries > 0 &&
                    snapshot.stats.ackAgeMs in 0..2_000 &&
                    age in 0..2_000 && snapshot.stats.ackAgeMs + age <= 2_000,
                sampledAtMs = snapshot.advancedAtMs,
            )
        }
}
