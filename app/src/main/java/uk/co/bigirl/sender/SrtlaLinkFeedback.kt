package uk.co.bigirl.sender

internal fun bytesPerSecondToKbps(bytesPerSecond: Long): Long? =
    bytesPerSecond.takeIf { it in 0..Long.MAX_VALUE / 8 }?.let { it * 8 / 1000 }

internal data class SrtlaLinkFeedback(
    val pathMask: Int,
    val rttMs: Int,
    val txKbps: Long,
    val lossPermille: Int,
    val ackAgeMs: Long,
    val queuedPackets: Long,
    val ackEntries: Long,
    val epoch: Long,
    val excluded: Boolean,
)

internal fun parseSrtlaLinkFeedback(pathMask: Int, values: LongArray?): SrtlaLinkFeedback? {
    // JNI order: RTT, bytes/s, loss, ACK age, queued, ACK entries, epoch, excluded.
    if (pathMask !in listOf(1, 2) || values == null || values.size != 8) return null
    if (values[0] !in 0..Int.MAX_VALUE.toLong() || values[1] < 0 ||
        values[2] !in 0..1000 || values[3] < -1 ||
        values[4] < 0 || values[5] < 0 || values[6] < 0 || values[7] !in 0..1
    ) return null
    return SrtlaLinkFeedback(
        pathMask, values[0].toInt(), bytesPerSecondToKbps(values[1]) ?: return null,
        values[2].toInt(), values[3], values[4], values[5], values[6], values[7] == 1L,
    )
}
