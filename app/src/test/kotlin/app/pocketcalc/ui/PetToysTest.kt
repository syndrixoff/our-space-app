package app.pocketcalc.ui

import androidx.compose.ui.geometry.Offset
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PetToysTest {
    private val gravity = 2600f * 2.75f

    @Test
    fun aThrownCarrotLandsWhereAimedOnTime() {
        val toys = Toys(gravity)
        var arrived = 0
        val from = Offset(130f, 1500f)
        val to = Offset(540f, 1100f)
        toys.throwCarrot(from, to, 0.62f) { arrived++ }
        var highest = from.y
        var t = 0f
        while (toys.carrotFlying && t < 2f) {
            toys.step(1f / 120f)
            highest = minOf(highest, toys.carrot.y)
            t += 1f / 120f
        }
        assertEquals("in its own time", 0.62f, t, 1f / 60f)
        assertEquals(1, arrived)
        assertEquals(to.x, toys.carrot.x, 2f)
        assertEquals(to.y, toys.carrot.y, 2f)
        assertTrue("it arcs above both ends", highest < to.y - 50f)
    }

    @Test
    fun theBallBouncesRollsAndComesHome() {
        val toys = Toys(gravity)
        val home = Offset(960f, 1550f)
        toys.throwBall(home, Offset(540f, 1300f), radius = 45f, width = 1080f, height = 412f)
        var bounces = 0
        var up = false
        var t = 0f
        var wentHigh = false
        while (toys.ballOut && t < 8f) {
            toys.step(1f / 120f)
            // A bounce: back on the floor after being clearly off it.
            if (toys.ball.y < home.y - 20f) up = true
            if (up && toys.ball.y >= home.y - 0.5f) {
                bounces++
                up = false
            }
            if (toys.ball.y < home.y - 300f) wentHigh = true
            t += 1f / 120f
        }
        assertTrue("thrown up high", wentHigh)
        assertTrue("bounced on the floor ($bounces)", bounces >= 2)
        assertFalse("settled", toys.ballOut)
        assertEquals(home, toys.ball)
        assertTrue("within the room the whole time", t < 6f)
    }

    @Test
    fun theBallStaysInsideTheRoom() {
        val toys = Toys(gravity)
        val home = Offset(100f, 1500f)
        // Thrown hard at the left wall.
        toys.throwBall(home, Offset(-3000f, 1300f), radius = 45f, width = 1080f, height = 300f)
        var t = 0f
        while (toys.ballOut && t < 8f) {
            toys.step(1f / 120f)
            assertTrue("x ${toys.ball.x}", toys.ball.x >= 45f - 1e-3f && toys.ball.x <= 1080f - 45f + 1e-3f)
            assertTrue("never under the floor", toys.ball.y <= home.y + 1e-3f)
            t += 1f / 120f
        }
        assertTrue(abs(toys.ball.x - home.x) < 1e-3f)
    }
}
