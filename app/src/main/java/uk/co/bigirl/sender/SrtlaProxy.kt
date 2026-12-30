package uk.co.bigirl.sender

import android.content.Context
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress

internal class SrtlaProxy(
    context: Context,
    config: SrtlaConfig,
    wifiIp: String?,
    wifiNetworkHandle: Long?,
    cellularIp: String?,
    cellularNetworkHandle: Long?,
    activeNetworkHandle: Long?,
    activeNetworkIsVpnOverCellular: Boolean,
) : AutoCloseable {

    private var wifiAddress = wifiIp
    private var cellularAddress = cellularIp
    val localSrtPort: Int
    var uplinkCount: Int
        private set
    private var nativeHandle = 0L
    private val defaultRouted: Boolean

    init {
        val paths = listOfNotNull(
            wifiIp?.let { it to wifiNetworkHandle },
            cellularIp?.let { it to cellularNetworkHandle },
        )
        require(paths.isNotEmpty()) { "SRTLA needs at least one available network path" }
        val selectedNetworkHandles = Pair(
            wifiIp?.let { wifiNetworkHandle },
            cellularIp?.let { cellularNetworkHandle },
        )
        val vpnOverCellular = activeNetworkIsVpnOverCellular
        val useActiveDefaultNetwork = shouldUseActiveDefaultNetwork(
            selectedNetworkHandles,
            activeNetworkHandle,
            vpnOverCellular,
        )
        require(paths.all { (_, handle) ->
            handle != null && (handle != 0L || useActiveDefaultNetwork)
        }) {
            "SRTLA network path is missing its Android network binding"
        }
        require(!useActiveDefaultNetwork || paths.size == 1) {
            "SRTLA default-route fallback requires exactly one uplink"
        }
        require(paths.map { it.first }.distinct().size == paths.size) {
            "Wi-Fi and SIM reported the same uplink address"
        }
        uplinkCount = paths.size
        defaultRouted = useActiveDefaultNetwork
        val effectiveWifiHandle =
            if (useActiveDefaultNetwork && wifiIp != null) 0L else wifiNetworkHandle ?: 0L
        val effectiveCellularHandle =
            if (useActiveDefaultNetwork && cellularIp != null) 0L else cellularNetworkHandle ?: 0L
        StreamDiagnostics.append(
            context,
            "SRTLA uplinks | count=$uplinkCount active=${activeNetworkHandle ?: 0L} " +
                "route=${when {
                    useActiveDefaultNetwork && vpnOverCellular -> "active VPN default"
                    useActiveDefaultNetwork -> "active default"
                    else -> "explicit bind"
                }}",
            durable = true,
        )
        localSrtPort = DatagramSocket(null).use { socket ->
            socket.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
            socket.localPort
        }
        nativeHandle = SrtlaNative.createNative(
            config.host,
            config.port,
            localSrtPort,
            wifiIp.orEmpty(),
            effectiveWifiHandle,
            cellularIp.orEmpty(),
            effectiveCellularHandle,
            context.cacheDir.absolutePath,
        )
        check(nativeHandle != 0L) { "Could not start the SRTLA sender" }
    }

    /** Changes paths on the running sender; false means it must be restarted instead. */
    @Synchronized
    fun updateUplinks(
        wifiIp: String?,
        wifiNetworkHandle: Long?,
        cellularIp: String?,
        cellularNetworkHandle: Long?,
    ): Boolean {
        // An unbound socket would follow Android's default network onto a new path.
        if (nativeHandle == 0L || defaultRouted) return false
        val updated = SrtlaNative.updateUplinksNative(
            nativeHandle,
            wifiIp.orEmpty(),
            wifiIp?.let { wifiNetworkHandle } ?: 0L,
            cellularIp.orEmpty(),
            cellularIp?.let { cellularNetworkHandle } ?: 0L,
        )
        if (updated) {
            wifiAddress = wifiIp
            cellularAddress = cellularIp
            uplinkCount = listOfNotNull(wifiIp, cellularIp).size
        }
        return updated
    }

    fun activeLinks(): Int =
        if (nativeHandle == 0L) -1 else SrtlaNative.activeLinksNative(nativeHandle)

    fun wifiTxRateKbps(): Long? = linkTxRateKbps(wifiAddress)

    fun cellularTxRateKbps(): Long? = linkTxRateKbps(cellularAddress)

    fun linkFeedback(): List<SrtlaLinkFeedback> = listOfNotNull(
        linkFeedback(1, wifiAddress),
        linkFeedback(2, cellularAddress),
    )

    private fun linkFeedback(pathMask: Int, address: String?): SrtlaLinkFeedback? {
        if (nativeHandle == 0L || address.isNullOrBlank()) return null
        return parseSrtlaLinkFeedback(pathMask, SrtlaNative.linkFeedbackNative(nativeHandle, address))
    }

    private fun linkTxRateKbps(address: String?): Long? {
        if (nativeHandle == 0L || address.isNullOrBlank()) return null
        val bytesPerSecond = SrtlaNative.linkBytesPerSecondNative(nativeHandle, address)
        return bytesPerSecondToKbps(bytesPerSecond)
    }

    fun error(): String? =
        if (nativeHandle == 0L) null else SrtlaNative.errorNative(nativeHandle)

    @Synchronized
    override fun close() {
        if (nativeHandle == 0L) return
        SrtlaNative.destroyNative(nativeHandle)
        nativeHandle = 0L
    }
}

private object SrtlaNative {

    init {
        System.loadLibrary("bigirl_srt_transport")
    }

    external fun createNative(
        receiverHost: String,
        receiverPort: Int,
        localSrtPort: Int,
        wifiIp: String,
        wifiNetworkHandle: Long,
        cellularIp: String,
        cellularNetworkHandle: Long,
        cacheDirectory: String,
    ): Long

    external fun updateUplinksNative(
        handle: Long,
        wifiIp: String,
        wifiNetworkHandle: Long,
        cellularIp: String,
        cellularNetworkHandle: Long,
    ): Boolean

    external fun activeLinksNative(handle: Long): Int

    external fun linkBytesPerSecondNative(handle: Long, uplinkAddress: String): Long

    external fun linkFeedbackNative(handle: Long, uplinkAddress: String): LongArray?

    external fun errorNative(handle: Long): String?

    external fun destroyNative(handle: Long)
}
