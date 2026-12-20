package uk.co.bigirl.sender

import android.content.Context
import com.pedro.common.ConnectChecker

internal class RistStream(
    context: Context,
    connectChecker: ConnectChecker,
    private val networkHandles: () -> Pair<Long?, Long?>,
    private val multipath: Boolean,
    private val onLinkMaskChanged: (Int) -> Unit,
) : MpegTsStream(context, connectChecker) {

    private val appContext = context.applicationContext

    override fun createSender(endpoint: String): TransportPacketSender {
        val (wifiHandle, cellularHandle) = networkHandles()
        StreamDiagnostics.append(
            appContext,
            "path selection | multipath=$multipath wifi=${wifiHandle ?: 0L} sim=${cellularHandle ?: 0L}",
            durable = true,
        )
        if (!multipath) {
            val cell = cellularHandle
                ?: throw IllegalStateException("Cellular network is unavailable")
            return createRistSender(endpoint, null, cell)
        }

        if (wifiHandle == null && cellularHandle == null) {
            throw IllegalStateException("No network is available for RIST")
        }
        return createRistSender(
            endpoint,
            wifiHandle,
            cellularHandle ?: 0L,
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
