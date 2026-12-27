package uk.co.bigirl.sender

import androidx.compose.runtime.Composable

@Composable
internal fun TestControlPanel(service: StreamingService?, streamState: StreamingService.StreamState) = Unit

internal class RemoteTestController(service: StreamingService) {
    val enabled: Boolean = false
    fun onRistStats(stats: RistSenderStats) = Unit
    fun onManualBitrateChange() = Unit
    fun close() = Unit
}
