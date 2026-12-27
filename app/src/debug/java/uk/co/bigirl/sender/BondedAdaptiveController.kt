package uk.co.bigirl.sender

internal data class BondedPathFeedback(
    val pathMask: Int,
    val rttMs: Int,
    val txKbps: Long,
    val lossPermille: Int?,
    val excluded: Boolean,
    val feedbackFresh: Boolean,
    val sampledAtMs: Long,
)

internal class BondedAdaptiveController(ceilingKbps: Int) {
    private val ceiling = ceilingKbps.coerceIn(1_000, 8_000)
    var targetKbps: Int = minOf(4_000, ceiling)
        private set
    var assessment: String = "waiting for feedback"
        private set
    private val baselineRtt = mutableMapOf<Int, Int>()
    private val lastEvaluatedSample = mutableMapOf<Int, Long>()
    private var lastTickMs: Long? = null
    private var lastUsableMs: Long? = null
    private var streamingSinceMs: Long? = null
    private var lastChangeMs: Long? = null
    private var lastConnectedMask: Int? = null
    private var cleanSamples = 0
    private var congestedSamples = 0

    fun resetFeedback() {
        baselineRtt.clear()
        lastEvaluatedSample.clear()
        lastTickMs = null
        lastUsableMs = null
        streamingSinceMs = null
        cleanSamples = 0
        congestedSamples = 0
        assessment = "waiting for feedback"
        lastConnectedMask = null
    }

    fun onDisruption(nowMs: Long): Int? {
        resetFeedback()
        return change(nowMs, maxOf(1_000, targetKbps * 3 / 4))
    }

    fun tick(
        nowMs: Long,
        connectedMask: Int,
        feedback: List<BondedPathFeedback>,
        producedKbps: Long,
    ): Int? {
        if (lastTickMs?.let { nowMs - it < 1_000 } == true) return null
        lastTickMs = nowMs
        if (streamingSinceMs == null) streamingSinceMs = nowMs

        if (connectedMask != 0) {
            val lost = (lastConnectedMask ?: connectedMask) and connectedMask.inv()
            lastConnectedMask = connectedMask
            if (lost != 0) {
                cleanSamples = 0
                congestedSamples = 0
                assessment = "path lost"
                return change(nowMs, maxOf(1_000, targetKbps * 3 / 4))
            }
        }

        val selected = listOf(1, 2).filter { connectedMask and it != 0 }
        val paths = selected.mapNotNull { mask ->
            feedback.singleOrNull { it.pathMask == mask }
                ?.takeIf { nowMs - it.sampledAtMs in 0..2_000 }
        }
        val carrying = paths.filter { !it.excluded && it.txKbps >= 0 }
        val totalKbps = carrying.sumOf { it.txKbps }
        val meaningful = carrying.filter { it.txKbps >= maxOf(50, totalKbps / 5) }
        val usable = selected.isNotEmpty() && paths.size == selected.size &&
            meaningful.isNotEmpty() && meaningful.all { it.feedbackFresh && it.rttMs > 0 }
        if (!usable) {
            assessment = "feedback unavailable"
            cleanSamples = 0
            congestedSamples = 0
            val lastUsable = lastUsableMs ?: streamingSinceMs ?: nowMs
            return if (nowMs - lastUsable >= 5_000 && canChange(nowMs, 2_000)) {
                change(nowMs, maxOf(1_000, targetKbps * 3 / 4))
            } else {
                null
            }
        }

        if (meaningful.any { it.sampledAtMs <= (lastEvaluatedSample[it.pathMask] ?: Long.MIN_VALUE) }) {
            return null
        }
        meaningful.forEach { lastEvaluatedSample[it.pathMask] = it.sampledAtMs }
        lastUsableMs = nowMs
        val pressure = meaningful.map { path ->
            val baseline = minOf(baselineRtt[path.pathMask] ?: path.rttMs, path.rttMs)
            baselineRtt[path.pathMask] = baseline
            val highDelay = path.rttMs.toLong() > baseline.toLong() + 150 &&
                path.rttMs.toLong() > baseline.toLong() * 2
            highDelay || (path.lossPermille != null && path.lossPermille >= 150)
        }
        val congested = pressure.any { it }
        assessment = if (congested) "congestion" else "healthy"
        if (congested) {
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

    private fun canChange(nowMs: Long, intervalMs: Long): Boolean =
        lastChangeMs?.let { nowMs - it >= intervalMs } ?: true

    private fun change(nowMs: Long, next: Int): Int? {
        if (next == targetKbps) return null
        targetKbps = next
        lastChangeMs = nowMs
        return next
    }
}
