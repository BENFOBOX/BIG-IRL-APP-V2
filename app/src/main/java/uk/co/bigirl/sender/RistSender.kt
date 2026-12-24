package uk.co.bigirl.sender

private const val TS_PACKET_SIZE = 188
internal const val RIST_MAX_PAYLOAD_SIZE = TS_PACKET_SIZE * 6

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
    private val onLinkMaskChanged: (Int) -> Unit,
) : TransportPacketSender {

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
