package uk.co.bigirl.sender

internal fun applyVideoBitrateWhenRunning(
    running: Boolean,
    bitrateKbps: Long,
    apply: (Int) -> Unit,
): Boolean {
    if (!running) return false
    apply((bitrateKbps * 1000L).toInt())
    return true
}
