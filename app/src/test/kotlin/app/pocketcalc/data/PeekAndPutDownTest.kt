package app.pocketcalc.data

import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PeekAndPutDownTest {
    private val now = 1_766_000_000_000L
    private val minute = 60_000L

    @Test
    fun threeWrongInARowIsSomeoneTrying() {
        val watch = PeekWatch()
        assertFalse(watch.record(false, now))
        assertFalse(watch.record(false, now + 1))
        assertTrue(watch.record(false, now + 2))
    }

    @Test
    fun aRightCodeInBetweenIsJustYouMistyping() {
        val watch = PeekWatch()
        watch.record(false, now)
        watch.record(false, now + 1)
        watch.record(true, now + 2)
        assertFalse(watch.record(false, now + 3))
        assertFalse(watch.record(false, now + 4))
    }

    @Test
    fun wrongOnesFarApartDontAddUp() {
        val watch = PeekWatch()
        for (i in 0..5) assertFalse(watch.record(false, now + i * 6 * minute))
    }

    @Test
    fun guessingOnTakesOnePhotoNotTwenty() {
        val watch = PeekWatch()
        assertEquals(1, (0 until 60).count { watch.record(false, now + it * 1_000L) })
    }

    private val random = Random(7)
    private val down = PutDown()
    private var t = 0L

    /** Feeds [ms] of readings every 60 ms, tilted by (x, y) and shaking by [shake]; the time it locked, or null. */
    private fun feed(ms: Long, x: Float = 0f, y: Float = 0f, z: Float = 9.8f, shake: Float, typing: Boolean = false): Long? {
        val start = t
        while (t < start + ms) {
            t += 60
            fun n() = (random.nextGaussian() * shake).toFloat()
            if (down.moved(x + n(), y + n(), z + n(), t, typing)) return t - start
        }
        return null
    }

    private fun hold() = assertNull(feed(3_000, y = 6f, z = 7.7f, shake = 0.2f))

    @Test
    fun putDownOnATableItLocksAfterAboutHalfAMinute() {
        hold()
        val at = feed(60_000, shake = 0.02f)!!
        assertTrue("$at", at in 27_000..32_000)
    }

    @Test
    fun heldFlatInAHandItNeverLocks() {
        hold()
        assertNull(feed(120_000, shake = 0.12f))
    }

    @Test
    fun usedOnATableFromTheStartItNeverLocks() {
        assertNull(feed(120_000, shake = 0.02f))
    }

    @Test
    fun restingTiltedItNeverLocks() {
        assertNull(feed(120_000, y = 4f, z = 8.9f, shake = 0.01f))
    }

    @Test
    fun aTouchOrANudgeStartsTheWaitAgain() {
        hold()
        assertNull(feed(25_000, shake = 0.02f))
        down.touched(t)
        assertNull(feed(25_000, shake = 0.02f))
        assertNull(feed(300, shake = 1f))
        assertNull(feed(25_000, shake = 0.02f))
        assertTrue(feed(10_000, shake = 0.02f) != null)
    }

    @Test
    fun withTheKeyboardOpenItWaitsLonger() {
        hold()
        assertNull(feed(50_000, shake = 0.02f, typing = true))
        assertTrue(feed(20_000, shake = 0.02f, typing = true) != null)
    }
}
