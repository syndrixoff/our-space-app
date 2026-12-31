package app.pocketcalc.ui.theme

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhysicsTest {
    private val gravity = 2600f

    /** Steps [hop] at 120 Hz until it rests or [seconds] pass; returns the highest it got and the flattest squash. */
    private fun run(hop: HopPhysics, seconds: Float): Pair<Float, Float> {
        var top = 0f
        var flattest = 1f
        var t = 0f
        while (t < seconds) {
            hop.step(1f / 120f)
            top = maxOf(top, hop.lift)
            flattest = minOf(flattest, hop.scaleY)
            t += 1f / 120f
            if (t > 0.2f && hop.resting) break
        }
        return top to flattest
    }

    @Test
    fun aHopReachesTheHeightAskedAndSettles() {
        val hop = HopPhysics(gravity)
        hop.jump(34f)
        val (top, flattest) = run(hop, 3f)
        assertEquals("peak height", 34f, top, 1.5f)
        assertTrue("it crouches and lands with a squash ($flattest)", flattest < 0.93f)
        assertTrue("it comes to rest", hop.resting)
        assertEquals(0f, hop.lift, 0f)
        assertEquals(1f, hop.scaleY, 0f)
    }

    @Test
    fun itCrouchesBeforeLeavingTheGround() {
        val hop = HopPhysics(gravity)
        hop.jump(34f)
        repeat(6) { hop.step(1f / 120f) }
        assertEquals("still on the ground 50 ms in", 0f, hop.lift, 0f)
        assertTrue("flattened in the crouch", hop.scaleY < 1f)
        assertTrue("and wider for it", hop.scaleX > 1f)
    }

    @Test
    fun aHardLandingBouncesOnceSmaller() {
        val hop = HopPhysics(gravity)
        hop.jump(100f)
        var landed = false
        var rebound = 0f
        var t = 0f
        while (t < 3f && !(landed && hop.lift == 0f && rebound > 0f)) {
            val before = hop.lift
            hop.step(1f / 240f)
            if (before > 0f && hop.lift == 0f && !landed) landed = true
            if (landed) rebound = maxOf(rebound, hop.lift)
            t += 1f / 240f
        }
        assertTrue("bounced ($rebound)", rebound > 5f)
        assertTrue("about a fifth as high ($rebound)", rebound < 30f)
    }

    @Test
    fun aJumpInMidAirGoesAgainFromThere() {
        val hop = HopPhysics(gravity)
        hop.jump(30f)
        repeat(30) { hop.step(1f / 120f) }
        val midAir = hop.lift
        assertTrue(midAir > 0f)
        hop.jump(30f)
        hop.step(1f / 120f)
        assertTrue("no crouch in the air: it rises at once", hop.lift > midAir - 1f)
    }

    @Test
    fun flourishesRunStraightBetweenEvenlySpacedKeys() {
        val keys = listOf(Key(), Key(x = 10f, turn = -20f), Key(sx = 2f))
        assertEquals(Key(), Moves.interpolate(keys, 0f))
        assertEquals(10f, Moves.interpolate(keys, 0.5f).x, 1e-4f)
        assertEquals(-10f, Moves.interpolate(keys, 0.25f).turn, 1e-4f)
        val end = Moves.interpolate(keys, 1f)
        assertEquals(2f, end.sx, 1e-4f)
        assertEquals("sy follows sx unless given", 2f, end.sy, 1e-4f)
        // A curve that overshoots would carry the last key on past its mark, the way it was heading.
        assertTrue(Moves.interpolate(keys, 1.1f).sx > 2f)
        assertTrue(Moves.interpolate(keys, -0.1f).x < 0f)
    }

    @Test
    fun theCurveStartsAndEndsGentlyAndNeverOvershoots() {
        assertTrue((0..100).all { DesignEase.transform(it / 100f) in 0f..1f })
        assertTrue(DesignEase.transform(0.1f) < 0.1f && DesignEase.transform(0.9f) > 0.9f)
        assertEquals(1f, DesignEase.transform(1f), 1e-3f)
        assertFalse(abs(DesignEase.transform(0f)) > 1e-3f)
    }
}
