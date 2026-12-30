package uk.co.bigirl.sender

import android.content.Context
import com.pedro.common.ConnectChecker
import java.util.concurrent.atomic.AtomicInteger

internal class RistStream(
    context: Context,
    connectChecker: ConnectChecker,
    private val networkHandles: () -> Pair<Long?, Long?>,
    private val activeNetworkHandle: () -> Long?,
    private val activeNetworkIsVpnOverCellular: () -> Boolean,
    private val pathSelection: NetworkPathSelection,
    private val onLinkMaskChanged: (Int) -> Unit,
    private val onStats: (RistSenderStats) -> Unit,
) : MpegTsStream(context, connectChecker, RIST_MAX_PAYLOAD_SIZE) {

    private val appContext = context.applicationContext
    private val senderCreateSequence = AtomicInteger()
    private var defaultRoutedMask = 0

    /** Changes one path without restarting the encoder or the RIST session. */
    fun setPath(pathMask: Int, networkHandle: Long?, otherNetworkHandle: Long?): Boolean {
        val sender = activeSender as? RistSender ?: return false
        if (!sender.setPath(pathMask, networkHandle)) return false
        if (defaultRoutedMask == pathMask) defaultRoutedMask = 0
        if (networkHandle == null || defaultRoutedMask == 0) return true
        // An unbound socket follows Android's default network, which may now be the new path.
        val rebound = otherNetworkHandle != null &&
            sender.setPath(defaultRoutedMask, otherNetworkHandle)
        if (rebound) defaultRoutedMask = 0
        return rebound
    }

    override fun createSender(
        endpoint: String,
        session: TransportSessionGate.Session,
    ): TransportPacketSender {
        val sequence = senderCreateSequence.incrementAndGet()
        val (wifiHandle, cellularHandle) = networkHandles()
        val selectedWifiHandle = wifiHandle.takeIf { pathSelection.usesWifi }
        val selectedCellularHandle = cellularHandle.takeIf { pathSelection.usesCellular }
        val selectedNetworkHandles = Pair(selectedWifiHandle, selectedCellularHandle)
        val activeHandle = activeNetworkHandle()
        val vpnOverCellular = activeNetworkIsVpnOverCellular()
        val useActiveDefaultNetwork = shouldUseActiveDefaultNetwork(
            selectedNetworkHandles,
            activeHandle,
            vpnOverCellular,
        )
        StreamDiagnostics.append(
            appContext,
            "RIST sender create | sequence=$sequence | path=${pathSelection.name} " +
                "wifi=${selectedWifiHandle ?: 0L} sim=${selectedCellularHandle ?: 0L} " +
                "active=${activeHandle ?: 0L} " +
                "route=${when {
                    useActiveDefaultNetwork && vpnOverCellular -> "active VPN default"
                    useActiveDefaultNetwork -> "active default"
                    else -> "explicit bind"
                }}",
            durable = true,
        )
        when (pathSelection) {
            NetworkPathSelection.WIFI_ONLY -> checkNotNull(selectedWifiHandle) {
                "Wi-Fi network is unavailable for RIST"
            }
            NetworkPathSelection.SIM_ONLY -> checkNotNull(selectedCellularHandle) {
                "Cellular network is unavailable for RIST"
            }
            NetworkPathSelection.WIFI_AND_SIM -> check(
                selectedWifiHandle != null || selectedCellularHandle != null,
            ) {
                "No selected network is available for RIST"
            }
        }
        defaultRoutedMask = when {
            !useActiveDefaultNetwork -> 0
            selectedWifiHandle != null -> 1
            else -> 2
        }
        return createRistSender(
            endpoint,
            selectedWifiHandle,
            selectedCellularHandle ?: 0L,
            useActiveDefaultNetwork,
            session,
        )
    }

    private fun createRistSender(
        endpoint: String,
        wifiHandle: Long?,
        cellularHandle: Long,
        useActiveDefaultNetwork: Boolean,
        session: TransportSessionGate.Session,
    ): RistSender =
        RistSender(
            endpoint,
            wifiHandle,
            cellularHandle,
            useActiveDefaultNetwork,
            { stats -> onCurrentSession(session) { onStats(stats) } },
        ) { connectedMask ->
            onNativeConnectionStatus(
                session,
                connectedMask > 0,
                "RIST receiver connection timed out",
            ) { onLinkMaskChanged(connectedMask) }
        }
}
