package app.pocketcalc.pet3d

import kotlin.math.abs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MochiPhysicsTest {
    @After
    fun defaults() = MochiTuning.reset()

    private fun ear() = SoftBone(MochiBone.EAR1_L, MochiTuning.ears, 1f, null, 0.22f, -30f, 30f, -45f, 12f)

    /** Steps [bone] for [seconds] of real time at [fps], the physics' own 60 Hz steps inside, as the app does. */
    private fun run(physics: MochiPhysics, bone: SoftBone, seconds: Float, fps: Float, push: Float = 0f) {
        var t = 0f
        while (t < seconds) {
            repeat(physics.steps(1f / fps)) { bone.step(MochiPhysics.STEP, push, push, 1f) }
            t += 1f / fps
        }
    }

    @Test
    fun aKnockedEarSettlesBackToRest() {
        val physics = MochiPhysics()
        val ear = ear()
        ear.vx = 8f
        ear.vz = -6f
        run(physics, ear, 3f, 60f)
        assertTrue("settled (${ear.x}, ${ear.z})", abs(ear.x) < 0.01f && abs(ear.z) < 0.01f)
    }

    @Test
    fun itSwingsPastRestBeforeSettling() {
        // Damping 0.35 is underdamped: a flick overshoots and comes back, it doesn't just creep home.
        val physics = MochiPhysics()
        val ear = ear()
        ear.vx = 6f
        var crossed = false
        var wasPositive = false
        var t = 0f
        while (t < 2f) {
            repeat(physics.steps(1f / 60f)) { ear.step(MochiPhysics.STEP, 0f, 0f, 1f) }
            if (ear.x > 0.01f) wasPositive = true
            if (wasPositive && ear.x < -0.005f) crossed = true
            t += 1f / 60f
        }
        assertTrue("overshoots", crossed)
    }

    @Test
    fun limitsHoldUnderAHugePush() {
        val physics = MochiPhysics()
        val ear = ear()
        run(physics, ear, 2f, 60f, push = 5_000f)
        assertTrue("forward limit ${Math.toDegrees(ear.x.toDouble())}", Math.toDegrees(ear.x.toDouble()) <= 30.001)
        assertTrue("inward limit ${Math.toDegrees(ear.z.toDouble())}", Math.toDegrees(ear.z.toDouble()) <= 12.001)
        run(physics, ear, 2f, 60f, push = -5_000f)
        assertTrue("back limit", Math.toDegrees(ear.x.toDouble()) >= -30.001)
        assertTrue("outward limit", Math.toDegrees(ear.z.toDouble()) >= -45.001)
    }

    @Test
    fun stableAt15FpsAndTheSameAsAt60() {
        // The same knock, stepped from a 15 fps screen and a 60 fps one: same fixed steps, same result, no blow-up.
        val slow = MochiPhysics()
        val fast = MochiPhysics()
        val a = ear()
        val b = ear()
        a.vx = 10f
        b.vx = 10f
        var most = 0f
        var t = 0f
        while (t < 4f) {
            repeat(slow.steps(1f / 15f)) { a.step(MochiPhysics.STEP, 0f, 0f, 1f) }
            most = maxOf(most, abs(a.x), abs(a.vx))
            t += 1f / 15f
        }
        run(fast, b, 4f, 60f)
        assertTrue("never blew up ($most)", most < 50f && a.x.isFinite())
        assertEquals("settled the same", b.x, a.x, 0.01f)
        assertTrue("settled", abs(a.x) < 0.01f)
    }

    @Test
    fun everySpringStableAtItsStiffestSettingAt15Fps() {
        for (t in MochiTuning.all) {
            t.hz = 10f
            t.damping = 0.05f
        }
        val physics = MochiPhysics()
        for (bone in physics.all) bone.vx = 20f
        var t = 0f
        while (t < 3f) {
            repeat(physics.steps(1f / 15f)) { for (bone in physics.all) bone.step(MochiPhysics.STEP, 0f, 0f, 1f) }
            t += 1f / 15f
        }
        for (bone in physics.all) assertTrue("${bone.bone} finite", bone.x.isFinite() && abs(bone.vx) <= 40f)
    }

    @Test
    fun aBadNumberIsReset() {
        val ear = ear()
        ear.vx = Float.NaN
        ear.step(MochiPhysics.STEP, 0f, 0f, 1f)
        assertEquals(0f, ear.x, 0f)
        assertEquals(0f, ear.vx, 0f)
        val body = MochiBodyPhysics()
        body.fling(0f, 1f, Float.NaN, 2f)
        body.step(MochiPhysics.STEP, 25f)
        assertTrue(body.x.isFinite() && body.y.isFinite())
        assertEquals(MochiBodyPhysics.State.HOME, body.state)
    }

    @Test
    fun aLongPauseIsSkippedNotCaughtUp() {
        val physics = MochiPhysics()
        assertEquals(0, physics.steps(5f))
        assertEquals(0, physics.steps(0.3f))
        assertEquals(1, physics.steps(1f / 60f + 0.0001f))
        // A slow frame still catches up, a few steps at most.
        assertTrue(physics.steps(0.2f) <= 8)
    }

    @Test
    fun thrownSheLandsUprightAndHopsHome() {
        val body = MochiBodyPhysics()
        body.tall = 1.6f
        body.left = -2.5f
        body.right = 2.5f
        body.top = 5f
        body.fling(0.5f, 1f, 9f, 7f)
        var landed = false
        var t = 0f
        while (t < 10f && body.state != MochiBodyPhysics.State.HOME) {
            body.step(MochiPhysics.STEP, MochiTuning.gravity)
            if (body.landed()) landed = true
            assertTrue("stays in the room (${body.x})", body.x in -4f..4f)
            assertTrue("squash within 20%", abs(body.squash) <= 0.2001f)
            t += MochiPhysics.STEP
        }
        assertTrue("landed", landed)
        assertEquals(MochiBodyPhysics.State.HOME, body.state)
        assertEquals("upright", 0f, body.roll, 0.001f)
        assertEquals("home", 0f, body.x, 0.001f)
        assertEquals("on the floor", 0f, body.y, 0.001f)
    }

    @Test
    fun heldSheHangsBelowTheFingerAndSwingsWhenItMoves() {
        val body = MochiBodyPhysics()
        body.tall = 1.6f
        body.grab(1.2f, 0f, 2f)
        var t = 0f
        while (t < 0.5f) {
            body.drag(t * 4f, 2f)
            body.step(MochiPhysics.STEP, 25f)
            t += MochiPhysics.STEP
        }
        // The finger moves right: her feet trail behind it, to the left (a clockwise swing as we see her).
        assertTrue("she swings back as the finger moves on (${body.roll})", body.roll < -0.05f)
        assertTrue("her feet trail the finger (${body.x})", body.x < 0.5f * 4f)
        assertTrue("hanging under the finger", body.y < 2f)
        body.release()
        assertEquals(MochiBodyPhysics.State.FLYING, body.state)
        assertTrue("thrown with the finger's speed (${body.vx})", body.vx > 1f)
    }

    @Test
    fun theSpringsSleepWhenStillAndWakeOnATouch() {
        val physics = MochiPhysics()
        repeat(60) { physics.settle(1f / 60f, moving = false) }
        assertTrue(physics.asleep)
        physics.wake()
        assertFalse(physics.asleep)
    }

    @Test
    fun aShakeMakesHerDizzyForAWhile() {
        val physics = MochiPhysics()
        physics.shaken()
        assertTrue(physics.dizzy > 0f)
        repeat(4) { physics.steps(0.2f) }
        repeat(20) { physics.steps(0.2f) }
        assertEquals(0f, physics.dizzy, 0f)
    }

    @Test
    fun aChangeInSceneAxesTurnsTheBoneAboutItsOwnOrigin() {
        // A bone lying along the scene's X axis (turned -90° about Z), sitting at (1, 2, 3).
        val world = FloatArray(16)
        val local = FloatArray(16)
        val turn = Rig.axisAngle(FloatArray(9), 0f, 0f, 1f, (-Math.PI / 2).toFloat())
        for (c in 0 until 3) for (r in 0 until 3) world[c * 4 + r] = turn[c * 3 + r]
        world[12] = 1f; world[13] = 2f; world[14] = 3f; world[15] = 1f
        world.copyInto(local)  // its parent is the scene itself
        // Turn it 90° about the scene's Y axis: its own Y axis (along +X in the scene) should end up along -Z.
        val change = Rig.axisAngle(FloatArray(9), 0f, 1f, 0f, (Math.PI / 2).toFloat())
        Rig.applyInScene(local, world, change, FloatArray(Rig.SCRATCH))
        assertEquals(0f, local[4], 1e-5f)
        assertEquals(0f, local[5], 1e-5f)
        assertEquals(-1f, local[6], 1e-5f)
        assertEquals("stays where it is", 1f, local[12], 0f)
    }
}
