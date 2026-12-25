package uk.co.bigirl.sender

internal class RistAdaptiveController(
    ceilingKbps: Int,
) {
    private val ceiling = ceilingKbps.coerceIn(1_000, 8_000)
    var targetKbps: Int = minOf(4_000, ceiling)
        private set
    private var baselineRttMs: Int? = null
    private var lastSampleMs: Long? = null
    private var streamingSinceMs: Long? = null
    private var lastChangeMs = Long.MIN_VALUE
    private var cleanSamples = 0
    private var congestedSamples = 0

    fun observe(nowMs: Long, stats: RistSenderStats, producedKbps: Long): Int? {
        if (stats.rttMs <= 0 || stats.sentPackets < 0 || stats.retransmittedPackets < 0 ||
            nowMs - stats.sampledAtMs !in 0..2_000
        ) return null

        lastSampleMs = nowMs
        val baseline = minOf(baselineRttMs ?: stats.rttMs, stats.rttMs)
        baselineRttMs = baseline
        val highDelay = stats.rttMs > baseline + 150 &&
            stats.rttMs.toLong() > baseline.toLong() * 2
        val highRetries = stats.sentPackets >= 30 &&
            stats.retransmittedPackets.toDouble() / stats.sentPackets >= 0.15

        if (highDelay || highRetries) {
            cleanSamples = 0
            congestedSamples++
            if (congestedSamples >= 2 && canChange(nowMs, 2_000)) {
                congestedSamples = 0
                return change(nowMs, maxOf(1_000, targetKbps * 3 / 4))
            }
        } else {
            congestedSamples = 0
            if (producedKbps >= targetKbps * 3L / 4) {
                cleanSamples++
                if (cleanSamples >= 8 && canChange(nowMs, 8_000)) {
                    cleanSamples = 0
                    return change(nowMs, minOf(ceiling, targetKbps + 250))
                }
            } else {
                cleanSamples = 0
            }
        }
        return null
    }

    fun tick(nowMs: Long): Int? {
        if (streamingSinceMs == null) streamingSinceMs = nowMs
        val lastFeedback = lastSampleMs ?: streamingSinceMs ?: nowMs
        if (nowMs - lastFeedback < 5_000 || !canChange(nowMs, 2_000)) return null
        cleanSamples = 0
        congestedSamples = 0
        return change(nowMs, maxOf(1_000, targetKbps * 3 / 4))
    }

    private fun canChange(nowMs: Long, intervalMs: Long): Boolean =
        lastChangeMs == Long.MIN_VALUE || nowMs - lastChangeMs >= intervalMs

    private fun change(nowMs: Long, next: Int): Int? {
        if (next == targetKbps) return null
        targetKbps = next
        lastChangeMs = nowMs
        return next
    }
}
