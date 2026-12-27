package uk.co.bigirl.sender

internal enum class SrtlaStartupAction { WAIT, START, TIMEOUT }

internal fun srtlaStartupAction(
    activeLinks: Int,
    streamStarted: Boolean,
    elapsedMs: Long,
    timeoutMs: Long,
): SrtlaStartupAction = when {
    activeLinks > 0 && !streamStarted -> SrtlaStartupAction.START
    activeLinks == 0 && elapsedMs >= timeoutMs -> SrtlaStartupAction.TIMEOUT
    else -> SrtlaStartupAction.WAIT
}
