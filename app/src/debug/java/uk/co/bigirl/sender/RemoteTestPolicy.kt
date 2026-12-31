package uk.co.bigirl.sender

internal fun remoteTestMustStop(
    now: Long,
    testEnd: Long,
    lastContact: Long,
    maxOffline: Long,
): Boolean = now >= testEnd || now - lastContact > maxOffline

// A running test keeps the controller session alive until the test deadline plus a short margin.
internal fun remoteSessionEnd(
    sessionEnd: Long,
    testRunning: Boolean,
    testEnd: Long,
    margin: Long = 60_000,
): Long = if (testRunning) maxOf(sessionEnd, testEnd + margin) else sessionEnd
