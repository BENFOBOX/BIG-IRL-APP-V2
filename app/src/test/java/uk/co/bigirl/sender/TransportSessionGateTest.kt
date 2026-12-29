package uk.co.bigirl.sender

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TransportSessionGateTest {
    @Test
    fun closedSenderFailureCannotAffectReplacement() {
        val gate = TransportSessionGate()
        val old = gate.begin()
        assertTrue(gate.canSend(old))
        gate.end()
        val replacement = gate.begin()

        assertFalse(gate.markFailed(old))
        assertFalse(gate.isCurrent(old))
        assertTrue(gate.canSend(replacement))
        assertTrue(gate.markConnected(replacement))
    }

    @Test
    fun queuedFailureAndSuccessBecomeStaleAfterStopOrRestart() {
        val gate = TransportSessionGate()
        val old = gate.begin()
        assertTrue(gate.markFailed(old))
        gate.end()
        assertFalse(gate.isCurrent(old))
        val replacement = gate.begin()

        assertFalse(gate.isCurrent(old))
        assertFalse(gate.markConnected(old))
        assertTrue(gate.isCurrent(replacement))
        assertTrue(gate.markConnected(replacement))
    }

    @Test
    fun activeFailureStillStopsSendsAndIsReportedOnlyOnce() {
        val gate = TransportSessionGate()
        val session = gate.begin()
        assertTrue(gate.markConnected(session))
        assertFalse(gate.markConnected(session))
        assertTrue(gate.markFailed(session))
        assertFalse(gate.canSend(session))
        assertFalse(gate.markFailed(session))
        assertFalse(gate.markConnected(session))
        assertTrue(gate.isCurrent(session))
    }
}
