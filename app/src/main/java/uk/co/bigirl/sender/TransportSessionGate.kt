package uk.co.bigirl.sender

internal class TransportSessionGate {
    class Session internal constructor() {
        internal var failed = false
        internal var connected = false
    }

    private var current: Session? = null

    @Synchronized
    fun begin(): Session = Session().also { current = it }

    @Synchronized
    fun end() {
        current = null
    }

    @Synchronized
    fun isCurrent(session: Session): Boolean = current === session

    @Synchronized
    fun canSend(session: Session): Boolean = current === session && !session.failed

    @Synchronized
    fun markFailed(session: Session): Boolean {
        if (current !== session || session.failed) return false
        session.failed = true
        return true
    }

    @Synchronized
    fun markConnected(session: Session): Boolean {
        if (current !== session || session.failed || session.connected) return false
        session.connected = true
        return true
    }
}
