package app.pocketcalc.disguise

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LockAfterTest {
    @Test
    fun staysOpenOnlyForAsLongAsChosen() {
        assertFalse(LockAfter.MINUTE.over(1_000, 60_999))
        assertTrue(LockAfter.MINUTE.over(1_000, 61_000))
        assertFalse(LockAfter.FIVE.over(1_000, 300_999))
        assertTrue(LockAfter.FIVE.over(1_000, 301_000))
        assertTrue(LockAfter.AT_ONCE.over(1_000, 1_000))
    }

    @Test
    fun notHavingBeenAwayNeverLocks() = LockAfter.entries.forEach { assertFalse(it.over(0, 9_000_000)) }
}
