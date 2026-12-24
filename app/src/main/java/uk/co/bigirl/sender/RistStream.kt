package uk.co.bigirl.sender

import android.content.Context
import com.pedro.common.ConnectChecker

internal class RistStream(
    context: Context,
    connectChecker: ConnectChecker,
    private val networkHandles: () -> Pair<Long?, Long?>,
    private val pathSelection: NetworkPathSelection,
    private val onLinkMaskChanged: (Int) -> Unit,
) : MpegTsStream(context, connectChecker) {

    private val appContext = context.applicationContext

    override fun createSender(endpoint: String): TransportPacketSender {
        val (wifiHandle, cellularHandle) = networkHandles()
        val selectedWifiHandle = wifiHandle.takeIf { pathSelection.usesWifi }
        val selectedCellularHandle = cellularHandle.takeIf { pathSelection.usesCellular }
        StreamDiagnostics.append(
            appContext,
            "path selection | ${pathSelection.name} " +
                "wifi=${selectedWifiHandle ?: 0L} sim=${selectedCellularHandle ?: 0L}",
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
        return createRistSender(
            endpoint,
            selectedWifiHandle,
            selectedCellularHandle ?: 0L,
        )
    }

    private fun createRistSender(
        endpoint: String,
        wifiHandle: Long?,
        cellularHandle: Long,
    ): RistSender =
        RistSender(endpoint, wifiHandle, cellularHandle) { connectedMask ->
            onLinkMaskChanged(connectedMask)
            onNativeConnectionStatus(
                connectedMask > 0,
                "RIST receiver connection timed out",
            )
        }
}
