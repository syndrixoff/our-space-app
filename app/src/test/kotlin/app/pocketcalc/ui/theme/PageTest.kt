package app.pocketcalc.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PageTest {
    @Test
    fun partsComeInOneAfterAnotherAndSlowDown() {
        assertEquals(0f, partShown(0, PAGE_WAIT_MS.toFloat()), 0f)
        // Halfway through its time the first is more than half in, and well ahead of the second.
        val half = PAGE_WAIT_MS + PART_MS / 2f
        assertTrue(partShown(0, half) > 0.6f)
        assertTrue(partShown(0, half) > partShown(1, half) && partShown(1, half) > partShown(2, half))
        assertEquals(1f, partShown(0, PAGE_WAIT_MS + PART_MS.toFloat()), 0f)
    }

    @Test
    fun aLongPageIsDoneInUnderTwoSeconds() = assertEquals(1f, partShown(500, 1_600f), 0f)
}
