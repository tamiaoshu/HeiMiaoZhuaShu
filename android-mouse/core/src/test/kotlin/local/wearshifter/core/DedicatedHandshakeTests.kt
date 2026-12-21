package local.wearshifter.core

import org.junit.Assert.*
import org.junit.Test

class DedicatedHandshakeTests {
    @Test fun discoveringServicesDoesNotMeanReadyAndLateEncryptionMayFinishWithinEightSeconds() {
        val h=DedicatedHandshake(8000);assertFalse(h.ready);assertTrue(h.begin(1000))
        assertTrue(h.waiting);assertFalse(h.ready);assertEquals(6500L,h.remainingMillis(2500))
        assertTrue(h.acknowledge());assertTrue(h.ready);assertFalse(h.waiting)
    }
    @Test fun duplicateDiscoveryCannotQueueAnotherHelloOrExtendTheDeadline() {
        val h=DedicatedHandshake(8000);h.begin(1000);assertFalse(h.begin(2000))
        assertEquals(1L,h.remainingMillis(8999));assertEquals(0L,h.remainingMillis(9000))
    }
    @Test fun cancelledConnectionCannotBecomeReadyFromAnOldAck() {
        val h=DedicatedHandshake(8000);h.begin(1000);h.reset();assertFalse(h.acknowledge())
        assertFalse(h.ready);assertTrue(h.begin(2000));assertTrue(h.acknowledge());assertFalse(h.acknowledge())
    }
}
