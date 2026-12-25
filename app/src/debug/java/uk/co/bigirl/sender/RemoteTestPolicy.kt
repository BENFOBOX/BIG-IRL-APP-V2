package uk.co.bigirl.sender

internal fun remoteTestMustStop(
    now: Long,
    testEnd: Long,
    lastContact: Long,
    maxOffline: Long,
): Boolean = now >= testEnd || now - lastContact > maxOffline
