package local.wearshifter.core

import org.junit.Assert.*
import org.junit.Test

class ReconnectCooldownTests {
    @Test fun failureBlocksTimerAndScanUntilTheSameDeadline() {
        val retry = ReconnectCooldown(1500)
        assertEquals(0L, retry.remainingMillis(1000))
        retry.failed(1000)
        assertEquals(1500L, retry.remainingMillis(1000))
        assertEquals(1490L, retry.remainingMillis(1010))
        assertEquals(1L, retry.remainingMillis(2499))
        assertEquals(0L, retry.remainingMillis(2500))
    }
    @Test fun anotherRealFailureStartsANewCooldown() {
        val retry = ReconnectCooldown(1500)
        retry.failed(0); retry.failed(1500)
        assertEquals(1500L, retry.remainingMillis(1500))
    }
    @Test fun successOrExplicitUserRetryClearsTheWait() {
        val retry = ReconnectCooldown(1500)
        retry.failed(10); retry.reset()
        assertEquals(0L, retry.remainingMillis(11))
    }
}
