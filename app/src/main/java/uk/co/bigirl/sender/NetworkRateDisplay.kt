package uk.co.bigirl.sender

internal fun displayedPathTxRate(rate: PathTxRate?, lastTickMs: Long, nowMs: Long): Long? =
    freshPathTxRate(rate, maxOf(lastTickMs, nowMs))

internal fun pathRateOverlayLabel(
    wantsStreaming: Boolean,
    isStreaming: Boolean,
    selected: Boolean,
    available: Boolean,
    connected: Boolean?,
    measuredKbps: Long?,
    fallbackKbps: Long? = null,
    supportsMeasurement: Boolean = true,
): String = when {
    !wantsStreaming -> if (available) "standby" else "unavailable"
    !selected -> "not selected"
    !available -> "unavailable"
    !isStreaming -> "connecting"
    measuredKbps != null -> "${measuredKbps.coerceAtLeast(0)} Kbps"
    connected == false -> "no link"
    !supportsMeasurement -> "n/a"
    fallbackKbps != null -> "${fallbackKbps.coerceAtLeast(0)} Kbps"
    else -> "measuring"
}

internal fun receiverRateLabel(
    online: Boolean,
    connected: Boolean,
    receivedKbps: Long?,
): String = when {
    !online -> "unavailable"
    !connected -> "waiting"
    receivedKbps == null -> "n/a"
    else -> "${receivedKbps.coerceAtLeast(0)} Kbps"
}
