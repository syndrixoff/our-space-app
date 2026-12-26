package app.pocketcalc.ui.theme

import kotlin.math.abs
import kotlin.math.hypot
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WobbleTest {
    @Test
    fun aCircleStaysRoundWithinItsJitter() {
        val points = Wobble.closed(46f, 46f, 23f, 9f, 1.1f, seed = 3)
        assertEquals("about every 9 units round a 46 circle", 16, points.size / 2)
        var wobbles = false
        for (i in points.indices step 2) {
            val r = hypot(points[i] - 23f, points[i + 1] - 23f)
            assertTrue("point ${i / 2} at radius $r", abs(r - 23f) <= 1.1f + 1e-3f)
            if (abs(r - 23f) > 0.05f) wobbles = true
        }
        assertTrue("it isn't a perfect circle", wobbles)
    }

    @Test
    fun aPillGoesRoundItsEdgeClockwise() {
        val w = 140f
        val h = 54f
        val points = Wobble.closed(w, h, 27f, 9f, 1.1f, seed = 21)
        for (i in points.indices step 2) {
            val x = points[i]
            val y = points[i + 1]
            // Every point is on the pill's outline, give or take the jitter.
            val cx = x.coerceIn(27f, w - 27f)
            val off = hypot(x - cx, y - 27f) - 27f
            assertTrue("point ${i / 2} is $off off the edge", abs(off) <= 1.1f + 1e-3f)
        }
        // Clockwise on screen (y down): the signed area is positive.
        var area = 0f
        val n = points.size / 2
        for (i in 0 until n) {
            val j = (i + 1) % n
            area += points[i * 2] * points[j * 2 + 1] - points[j * 2] * points[i * 2 + 1]
        }
        assertTrue(area > 0f)
    }

    @Test
    fun theSameSeedDrawsTheSameShapeAndAnotherDoesNot() {
        val a = Wobble.closed(100f, 40f, 12f, 9f, 1.2f, seed = 7)
        assertArrayEquals(a, Wobble.closed(100f, 40f, 12f, 9f, 1.2f, seed = 7), 0f)
        assertFalse(a.contentEquals(Wobble.closed(100f, 40f, 12f, 9f, 1.2f, seed = 8)))
    }

    @Test
    fun aLineSpansItsWidthAndStaysNearZero() {
        val line = Wobble.line(390f, 20f, 1.5f, seed = 5)
        assertEquals(0f, line[0], 0f)
        assertEquals(390f, line[line.size - 2], 1e-3f)
        for (i in 1 until line.size step 2) assertTrue(abs(line[i]) <= 1.5f)
    }

    @Test
    fun smoothCurvesPassThroughEveryPoint() {
        val points = Wobble.closed(60f, 60f, 30f, 9f, 1f, seed = 1)
        val n = points.size / 2
        val curve = Wobble.smoothClosed(points)
        assertEquals(n * 6, curve.size)
        for (i in 0 until n) {
            val next = (i + 1) % n
            assertEquals(points[next * 2], curve[i * 6 + 4], 0f)
            assertEquals(points[next * 2 + 1], curve[i * 6 + 5], 0f)
        }
        val line = Wobble.line(100f, 20f, 1f, seed = 2)
        val open = Wobble.smoothOpen(line)
        assertEquals((line.size / 2 - 1) * 6, open.size)
        assertEquals(100f, open[open.size - 2], 1e-3f)
    }
}
