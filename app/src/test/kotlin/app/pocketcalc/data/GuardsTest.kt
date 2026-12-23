package app.pocketcalc.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GuardsTest {
    private class Memory : ThrottleStore {
        override var failures = 0
        override var failedAt = 0L
        override var failedInBoot = 0
    }

    private var uptime = 1_000_000L
    private var boot = 7
    private val store = Memory()
    private val throttle = UnlockThrottle(store, { uptime }, { boot })

    @Test
    fun threeWrongTriesThenTheWaitDoubles() {
        assertEquals(0L, throttle.recordFailure())
        assertEquals(0L, throttle.recordFailure())
        assertEquals(1L, throttle.recordFailure())
        assertEquals(2L, throttle.recordFailure())
        assertEquals(4L, throttle.recordFailure())
        assertEquals(4L, throttle.secondsLeft())
        uptime += 3_000
        assertEquals(1L, throttle.secondsLeft())
        uptime += 1_000
        assertEquals(0L, throttle.secondsLeft())
        repeat(20) { throttle.recordFailure() }
        assertEquals("never more than five minutes", 300L, throttle.secondsLeft())
        throttle.reset()
        assertEquals(0L, throttle.secondsLeft())
    }

    @Test
    fun changingTheClockDoesNothingAndRestartingNeverShortensTheWait() {
        repeat(10) { throttle.recordFailure() }
        val wait = UnlockThrottle.waitFor(10)
        assertEquals(wait, throttle.secondsLeft())
        // The wall clock isn't consulted at all; uptime only moves forward within a boot.
        // A restart: uptime starts again from zero in a new boot, and the whole wait runs again from boot.
        boot = 8
        uptime = 5_000
        assertEquals(wait - 5, throttle.secondsLeft())
        uptime = wait * 1000
        assertEquals(0L, throttle.secondsLeft())
    }

    @Test
    fun fiveWrongCodesAskForAFullLockAndARightOneClearsTheCount() {
        val codes = WrongCodes()
        repeat(4) { assertFalse(codes.record(right = false)) }
        assertFalse(codes.record(right = true))
        repeat(4) { assertFalse(codes.record(right = false)) }
        assertTrue(codes.record(right = false))
        // Counting starts again after the lock.
        assertFalse(codes.record(right = false))
    }
}
