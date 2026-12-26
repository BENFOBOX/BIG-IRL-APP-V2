package uk.co.bigirl.sender

import android.os.Handler
import android.os.Looper
import android.os.SystemClock

private const val TS_PACKET_SIZE = 188
internal const val RIST_MAX_PAYLOAD_SIZE = TS_PACKET_SIZE * 6

internal data class RistSenderStats(
    val peerId: Int,
    val rttMs: Int,
    val sentPackets: Long,
    val retransmittedPackets: Long,
    val bitrateBps: Long,
    val retryBitrateBps: Long,
    val sampledAtMs: Long,
    val pathMask: Int = 0,
)

data class RistPathRate(val bitrateKbps: Long, val sampledAtMs: Long)

internal fun freshRistPathRate(rate: RistPathRate?, nowMs: Long): Long? =
    rate?.takeIf { nowMs >= it.sampledAtMs && nowMs - it.sampledAtMs <= 3_000 }
        ?.bitrateKbps

internal fun sendRistPayloads(data: ByteArray, send: (ByteArray) -> Unit) {
    require(data.isNotEmpty() && data.size % TS_PACKET_SIZE == 0) {
        "RIST payload must contain complete MPEG-TS packets"
    }
    if (data.size <= RIST_MAX_PAYLOAD_SIZE) {
        send(data)
        return
    }
    var offset = 0
    while (offset < data.size) {
        val end = minOf(offset + RIST_MAX_PAYLOAD_SIZE, data.size)
        send(data.copyOfRange(offset, end))
        offset = end
    }
}

internal class RistSender(
    endpoint: String,
    wifiNetworkHandle: Long?,
    cellularNetworkHandle: Long,
    useActiveDefaultNetwork: Boolean,
    private val onStats: (RistSenderStats) -> Unit,
    private val onLinkMaskChanged: (Int) -> Unit,
) : TransportPacketSender {

    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile
    private var closed = false
    private var nativeHandle = 0L

    init {
        nativeHandle = RistNative.createNative(
            endpoint,
            wifiNetworkHandle ?: 0L,
            cellularNetworkHandle,
            useActiveDefaultNetwork,
            this,
        )
        check(nativeHandle != 0L) {
            RistNative.lastCreateErrorNative() ?: "Could not start the native RIST sender"
        }
    }

    fun onLinkMaskNative(connectedMask: Int) {
        if (!closed) onLinkMaskChanged(connectedMask)
    }

    fun onStatsNative(
        peerId: Int,
        rttMs: Int,
        pathMask: Int,
        sentPackets: Long,
        retransmittedPackets: Long,
        bitrateBps: Long,
        retryBitrateBps: Long,
    ) {
        if (closed) return
        val stats = RistSenderStats(
            peerId, rttMs, sentPackets, retransmittedPackets, bitrateBps,
            retryBitrateBps, SystemClock.elapsedRealtime(), pathMask,
        )
        mainHandler.post { if (!closed) onStats(stats) }
    }

    @Synchronized
    override fun send(transportStreamPacket: ByteArray) {
        check(nativeHandle != 0L) { "RIST sender is closed" }
        sendRistPayloads(transportStreamPacket) { payload ->
            val result = RistNative.sendNative(nativeHandle, payload)
            check(result >= 0) { "RIST rejected a transport-stream packet" }
        }
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        RistNative.destroyNative(nativeHandle)
        nativeHandle = 0L
    }
}

internal object RistNative {

    init {
        System.loadLibrary("bigirl_transport")
    }

    external fun createNative(
        endpoint: String,
        wifiNetworkHandle: Long,
        cellularNetworkHandle: Long,
        useActiveDefaultNetwork: Boolean,
        callback: RistSender,
    ): Long

    external fun lastCreateErrorNative(): String?
    external fun diagnosticNative(): String?

    external fun sendNative(handle: Long, payload: ByteArray): Int

    external fun destroyNative(handle: Long)
}
