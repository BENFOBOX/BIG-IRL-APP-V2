package uk.co.bigirl.sender

internal data class RistSenderStats(
    val peerId: Int,
    val rttMs: Int,
    val sentPackets: Long,
    val retransmittedPackets: Long,
    val bitrateBps: Long,
    val retryBitrateBps: Long,
    val sampledAtMs: Long,
    val pathMask: Int = 0,
    val receivedPackets: Long = 0,
    val rttMuted: Boolean = false,
)
