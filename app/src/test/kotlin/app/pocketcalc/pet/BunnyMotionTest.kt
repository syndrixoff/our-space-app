package app.pocketcalc.pet

import kotlin.math.abs
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class BunnyMotionTest {
    private fun motion() = BunnyMotion(Random(7))

    /** Runs [seconds] at [fps], calling [each] after every frame. */
    private fun BunnyMotion.run(seconds: Float, fps: Int = 60, each: () -> Unit = {}) {
        repeat((seconds * fps).toInt()) {
            advance(1f / fps)
            each()
        }
    }

    private fun near(expected: Float, actual: Float, within: Float, what: String) =
        assertTrue("$what: $actual, expected about $expected", abs(actual - expected) <= within)

    @Test
    fun everyMoveEndsBackAtRest() {
        for (anim in Anim.entries) {
            val m = motion()
            m.run(0.5f)
            m.play(anim)
            m.run(BunnyActs.duration(anim) + 2.5f)
            assertEquals("$anim should be over", null, m.playing)
            for (channel in 0 until Ch.COUNT) near(0f, m.actingValue(channel), 0.001f, "$anim channel $channel")
            val p = m.pose
            near(0f, p.lift, 0.01f, "$anim lift")
            near(1f, p.spinX, 0.001f, "$anim facing us")
            near(0f, m.squashAmount, 0.01f, "$anim squash")
            near(0f, m.swayAngle, 0.3f, "$anim sway")
            near(0f, m.headAngle, 0.3f, "$anim head")
        }
    }

    @Test
    fun aJumpMakesTheEarsLagThenSettle() {
        val m = motion()
        m.run(1f)
        val rest = m.earLeftAngle
        var most = 0f
        m.play(Anim.JUMP)
        m.run(BunnyActs.duration(Anim.JUMP)) { most = maxOf(most, abs(m.earLeftAngle - rest)) }
        assertTrue("the ears should swing well past the plan (${most}°)", most > 12f)
        m.run(2f)
        assertTrue("and settle again (${m.earLeftAngle}°)", abs(m.earLeftAngle) < 3f)
    }

    @Test
    fun theLandingSquashesHerAndSheSpringsBack() {
        val m = motion()
        m.play(Anim.JUMP)
        var flattest = 0f
        var tallest = 0f
        m.run(BunnyActs.duration(Anim.JUMP)) {
            flattest = minOf(flattest, m.squashAmount)
            tallest = maxOf(tallest, m.squashAmount)
        }
        assertTrue("squashed on take-off and landing ($flattest)", flattest < -0.08f)
        assertTrue("stretched in the air ($tallest)", tallest > 0.04f)
        assertTrue("never past the limits", flattest >= BunnyTuning.squash.min && tallest <= BunnyTuning.squash.max)
    }

    @Test
    fun physicsRunsAtTheSameRateWhateverTheFrameRate() {
        val at60 = motion()
        val at30 = motion()
        val at144 = motion()
        for (m in listOf(at60, at30, at144)) m.play(Anim.DANCE)
        at60.run(1.5f, fps = 60)
        at30.run(1.5f, fps = 30)
        at144.run(1.5f, fps = 144)
        for (other in listOf(at30, at144)) {
            near(at60.pose.timeMs.toFloat(), other.pose.timeMs.toFloat(), 17f, "clock")
            near(at60.pose.tilt, other.pose.tilt, 1.5f, "tilt")
            near(at60.earLeftAngle, other.earLeftAngle, 4f, "ear")
        }
    }

    @Test
    fun aLongPauseIsNotOneHugeStep() {
        val m = motion()
        m.play(Anim.JUMP)
        m.advance(10f)   // e.g. back from the background
        assertTrue("catches up at most 0.1 s (${m.pose.timeMs} ms)", m.pose.timeMs <= 110)
    }

    @Test
    fun nothingFliesOffOrStretchesBadly() {
        val m = motion()
        repeat(200) {
            m.poke(BunnyPart.EAR_LEFT, -1f)
            m.poke(BunnyPart.BELLY, 1f)
            m.stroke(60f, 1f, 20_000f)
            m.play(Anim.entries[it % Anim.entries.size])
            m.advance(1f / 60)
            val t = BunnyTuning
            assertTrue(m.earLeftAngle in t.ears.min..t.ears.max)
            assertTrue(m.squashAmount in t.squash.min..t.squash.max)
            assertTrue(m.swayAngle in t.sway.min..t.sway.max)
            assertTrue(m.headAngle in t.head.min..t.head.max)
            assertTrue(m.neckDrop in t.neck.min..t.neck.max)
            assertTrue(m.tailAngle in t.tail.min..t.tail.max)
            assertTrue(m.pose.squashY in 0.7f..1.3f)
        }
    }

    @Test
    fun aPokePushesHerInAndAwayFromTheFinger() {
        val m = motion()
        m.run(0.5f)
        m.poke(BunnyPart.BELLY, side = -1f)   // our left
        var squashed = 0f
        var lean = 0f
        m.run(0.15f) {
            squashed = minOf(squashed, m.squashAmount)
            lean = maxOf(lean, m.swayAngle)
        }
        assertTrue("pushed in ($squashed)", squashed < -0.03f)
        assertTrue("leaning away, to our right ($lean°)", lean > 1.5f)
        m.run(2f)
        near(0f, m.squashAmount, 0.01f, "springs back")
    }

    @Test
    fun aSlowStrokePullsHerTowardTheFinger() {
        val m = motion()
        m.run(0.5f)
        repeat(60) {
            m.stroke(dx = 4f, fingerX = 1f, speed = 400f)
            m.advance(1f / 60)
        }
        assertTrue("leaning toward the finger (${m.swayAngle}°)", m.swayAngle > 5f)
        assertTrue("head too (${m.headAngle}°)", m.headAngle > 7f)
        m.strokeEnd()
        m.run(2.5f)
        near(0f, m.swayAngle, 0.5f, "straightens up after")
    }

    @Test
    fun aFastSwipeMakesHerWobble() {
        val m = motion()
        m.run(0.5f)
        m.stroke(dx = 50f, fingerX = 0.5f, speed = 6_000f)
        var crossings = 0
        var last = 0f
        m.run(1.2f) {
            if (last != 0f && (last > 0f) != (m.swayAngle > 0f)) crossings++
            last = m.swayAngle
        }
        assertTrue("a wobble swings back and forth ($crossings crossings)", crossings >= 2)
        m.run(2f)
        near(0f, m.swayAngle, 0.5f, "and settles")
    }

    @Test
    fun aNewMoveTakesOverWithoutASnap() {
        for ((first, second) in listOf(Anim.JUMP to Anim.HIDE, Anim.SPIN to Anim.WAVE, Anim.DANCE to Anim.CRY, Anim.YAWN to Anim.JUMP)) {
            val m = motion()
            m.play(first)
            m.run(BunnyActs.duration(first) * 0.45f)
            var lift = m.actingValue(Ch.LIFT)
            var tilt = m.actingValue(Ch.TILT)
            var spin = m.pose.spinX
            m.play(second)
            repeat(40) {
                m.advance(BunnyMotion.STEP)
                assertTrue("$first→$second lift jumped", abs(m.actingValue(Ch.LIFT) - lift) < 12f)
                assertTrue("$first→$second tilt jumped", abs(m.actingValue(Ch.TILT) - tilt) < 2f)
                assertTrue("$first→$second spin jumped", abs(m.pose.spinX - spin) < 0.25f)
                lift = m.actingValue(Ch.LIFT)
                tilt = m.actingValue(Ch.TILT)
                spin = m.pose.spinX
            }
        }
    }

    @Test
    fun movesUseTheArmsAndHeadNotJustTheWholeBody() {
        for (anim in listOf(Anim.WAVE, Anim.DANCE, Anim.EAT, Anim.YAWN, Anim.CRY, Anim.HIDE)) {
            val m = motion()
            m.play(anim)
            var arms = 0f
            var head = 0f
            m.run(BunnyActs.duration(anim)) {
                arms = maxOf(arms, abs(m.pose.armLeft), abs(m.pose.armRight), m.pose.armUpLeft * 100, m.pose.armUpRight * 100)
                head = maxOf(head, abs(m.pose.headNod), abs(m.pose.headTilt), abs(m.pose.headX))
            }
            assertTrue("$anim arms ($arms)", arms > 15f)
            assertTrue("$anim head ($head)", head > 4f)
        }
    }

    /** Bytes this thread has allocated so far, from the JVM running the tests (android.jar hides the API, so by reflection). */
    private val allocatedBytes: (() -> Long)? = runCatching {
        val bean = Class.forName("java.lang.management.ManagementFactory").getMethod("getThreadMXBean").invoke(null)!!
        val api = Class.forName("com.sun.management.ThreadMXBean")
        check(api.isInstance(bean) && api.getMethod("isThreadAllocatedMemorySupported").invoke(bean) == true)
        api.getMethod("setThreadAllocatedMemoryEnabled", Boolean::class.javaPrimitiveType).invoke(bean, true)
        val bytes = api.getMethod("getThreadAllocatedBytes", Long::class.javaPrimitiveType)
        val f: () -> Long = { bytes.invoke(bean, Thread.currentThread().id) as Long }
        f
    }.getOrNull()

    @Test
    fun aJumpCutShortInTheAirFallsAndLands() {
        // Where the jump peaks (the same seed plays it the same way), so she's cut short with no speed up or down.
        val probe = motion()
        probe.play(Anim.JUMP)
        var peakStep = 0
        var top = 0f
        for (step in 1..108) {
            probe.advance(1f / 120)
            if (probe.pose.lift > top) {
                top = probe.pose.lift
                peakStep = step
            }
        }
        val m = motion()
        m.play(Anim.JUMP)
        repeat(peakStep) { m.advance(1f / 120) }
        val from = m.pose.lift
        assertTrue("up in the air ($from)", from > 80f)
        // Something new that stays on the ground: the plan drops her at once, but only gravity can bring her down.
        m.play(Anim.NUZZLE)
        val dt = 1f / 120
        var t = 0f
        var landedAt = -1f
        m.run(1f, fps = 120) {
            t += dt
            val fallen = from - m.pose.lift
            // A free fall from rest, stepped at 120 Hz, allowing a step's worth of speed at the top.
            val allowed = 0.5f * BunnyTuning.GRAVITY * t * (t + dt) + BunnyTuning.GRAVITY * dt * t + 0.5f
            assertTrue("at $t s she's fallen $fallen, more than gravity allows ($allowed)", fallen <= allowed)
            if (landedAt < 0f && m.pose.lift == 0f) landedAt = t
        }
        near(kotlin.math.sqrt(2f * from / BunnyTuning.GRAVITY), landedAt, 0.03f, "lands after a free fall")
        assertTrue("and stays down", m.pose.lift == 0f)
    }

    @Test
    fun theHeadSinksOnLandingAndBobsBack() {
        val m = motion()
        m.play(Anim.JUMP)
        var deepest = 0f
        m.run(0.9f, fps = 120) { deepest = maxOf(deepest, m.neckDrop) }
        assertTrue("the head sinks onto her as she lands ($deepest)", deepest > 4f)
        m.run(1.5f)
        assertTrue("and settles back (${m.neckDrop})", abs(m.neckDrop) < 1f)
    }

    @Test
    fun theEyesDartAndTheHeadFollows() {
        val m = motion()
        m.run(0.5f)
        m.lookAt(1f, 0f)
        m.run(0.06f, fps = 120)
        assertTrue("the eyes are nearly there in 60 ms (${m.pose.lookX})", m.pose.lookX > 0.8f)
        assertTrue("the head still turning (${m.pose.gazeX})", m.pose.gazeX < 0.4f)
        m.run(1.2f)
        assertTrue("the head catches up (${m.pose.gazeX})", m.pose.gazeX > 0.9f)
    }

    @Test
    fun tiredEarsHangLooser() {
        fun swing(droop: Float): Float {
            val m = motion()
            m.droop = droop
            m.run(1f)
            m.play(Anim.JUMP)
            var widest = 0f
            var narrowest = 1000f
            m.run(1.4f, fps = 120) {
                widest = maxOf(widest, m.earLeftAngle)
                narrowest = minOf(narrowest, m.earLeftAngle)
            }
            return widest - narrowest
        }
        val perky = swing(0f)
        val tired = swing(1f)
        assertTrue("a jump swings tired ears further ($tired° vs $perky°)", tired > perky)
    }

    @Test
    fun heldStillOnlyHerFaceChanges() {
        val m = motion()
        m.play(Anim.DANCE)
        m.run(0.3f)
        m.still = true
        // Back to rest at once, and nothing moves her: not a move, an idle, a poke, a stroke or a hug building up.
        assertEquals(0f, m.pose.lift, 0f)
        m.play(Anim.JUMP)
        m.startIdle(Idle.HOP_ABOUT)
        m.poke(BunnyPart.BELLY, 0.5f)
        m.stroke(40f, 0.8f, 3000f)
        m.hold(0.8f)
        val breath = m.pose.inhale
        m.run(0.4f) {
            assertEquals(0f, m.pose.lift, 0f)
            assertEquals(0f, m.pose.tilt, 0f)
            assertEquals(1f, m.pose.squashY, 0f)
            assertEquals(0f, m.pose.earLeft, 0f)
            assertEquals(breath, m.pose.inhale, 0f)
            assertEquals(0f, m.pose.blink, 0f)
        }
        // The jump's face shows for as long as the jump would have taken, then her mood's face is back.
        assertEquals(BunnyFace.EXCITED, m.pose.face)
        m.run(0.6f)
        assertEquals(m.mood, m.pose.face)
        assertEquals(null, m.idling)
        // Let go, she moves again.
        m.still = false
        m.play(Anim.JUMP)
        var highest = 0f
        m.run(0.9f) { highest = maxOf(highest, m.pose.lift) }
        assertTrue("she jumps again", highest > 50f)
    }

    @Test
    fun aFrameAllocatesNothing() {
        val measure = allocatedBytes
        assumeTrue("needs a JVM that counts allocations", measure != null)
        val m = motion()
        // Warm up: every move, every touch, so classes are loaded and code paths are hot.
        for (anim in Anim.entries) {
            m.play(anim)
            m.poke(BunnyPart.HEAD, 0.3f)
            m.stroke(5f, 0.2f, 300f)
            m.run(0.3f)
        }
        for (idle in Idle.entries) {
            m.startIdle(idle)
            m.run(0.3f)
        }
        // And the rarer paths, so the JVM has compiled them before measuring: jumps cut short in the air (she falls),
        // hard swipes and flicks into the limits (the cushions), the eyes darting about, then a long run.
        repeat(40) {
            m.play(Anim.JUMP)
            m.run(0.2f, fps = 120)
            m.play(Anim.NUZZLE)
            m.run(0.25f, fps = 120)
            m.stroke(60f, 1f, 20_000f)
            m.poke(BunnyPart.EAR_LEFT, -1f)
            m.poke(BunnyPart.EAR_RIGHT, 1f)
            m.lookAt(if (it % 2 == 0) 1f else -1f, 0.3f)
            m.run(0.3f)
        }
        m.run(60f)
        // The measuring itself costs a few bytes; 10 s of frames must cost nothing beyond that: a move (varied, so
        // mirrored or not) and then her idle activity.
        val empty = measure!!().let { start -> measure() - start }
        m.startIdle(Idle.GROOM)
        m.play(Anim.DANCE)
        val before = measure()
        for (i in 0 until 600) m.advance(1f / 60)
        val allocated = measure() - before - empty
        assertTrue("10 s of frames allocated $allocated bytes", allocated < 256)
    }
}
