package app.pocketcalc.pet3d

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** One kind of spring, tuned by feel: how fast it swings (Hz) and how quickly it calms (damping ratio, 0..1). */
class SpringTuning(val name: String, val defaultHz: Float, val defaultDamping: Float) {
    var hz = defaultHz
    var damping = defaultDamping
    val omega: Float get() = 2f * PI.toFloat() * hz
}

/** Mochi's physics settings, shared by every 3D Mochi; Bunny lab has sliders for them. */
object MochiTuning {
    val ears = SpringTuning("ears", 3f, 0.35f)
    val scarf = SpringTuning("scarf", 2f, 0.3f)
    val tail = SpringTuning("tail", 5f, 0.4f)
    val squash = SpringTuning("squash", 4f, 0.3f)
    const val DEFAULT_GRAVITY = 25f
    /** Scene units per second², for her falls and how her soft parts hang. */
    var gravity = DEFAULT_GRAVITY
    val all = listOf(ears, scarf, tail, squash)

    fun reset() {
        for (t in all) {
            t.hz = t.defaultHz
            t.damping = t.defaultDamping
        }
        gravity = DEFAULT_GRAVITY
    }
}

/**
 * One soft bone (an ear segment, the tail, a scarf end): a swing about her body's sideways (X) and front-back (Z)
 * axes, radians, pulled back to where the animation put it by a damped spring, never past its limits (so an ear
 * never goes through her head, the scarf never into her body). [floppy] above 1 makes it softer (ear tips).
 */
class SoftBone(
    val bone: MochiBone,
    private val tuning: SpringTuning,
    private val floppy: Float,
    /** The segment this one hangs from (its swing whips this one on), or null. */
    val parent: SoftBone?,
    /** Lever length in scene units: how strongly a push turns it. */
    private val lever: Float,
    minX: Float, maxX: Float, minZ: Float, maxZ: Float,
) {
    private val minX = Math.toRadians(minX.toDouble()).toFloat()
    private val maxX = Math.toRadians(maxX.toDouble()).toFloat()
    private val minZ = Math.toRadians(minZ.toDouble()).toFloat()
    private val maxZ = Math.toRadians(maxZ.toDouble()).toFloat()
    var x = 0f
    var z = 0f
    var vx = 0f
    var vz = 0f
    /** Its angular acceleration last step: the next segment feels it. */
    var ax = 0f
        private set
    var az = 0f
        private set

    /**
     * One fixed step: [px], [pz] is the push (angular acceleration from her motion, gravity, tilt, a finger) in her
     * body's axes, rad/s². [loose] below 1 softens it (a sad or held bunny's ears hang looser).
     */
    fun step(dt: Float, px: Float, pz: Float, loose: Float) {
        val w = tuning.omega / sqrt(floppy) * sqrt(loose)
        val k = w * w
        val c = 2f * tuning.damping * w
        val whipX = parent?.ax ?: 0f
        val whipZ = parent?.az ?: 0f
        ax = (px / lever - whipX * WHIP - k * x - c * vx).coerceIn(-MAX_ACCEL, MAX_ACCEL)
        az = (pz / lever - whipZ * WHIP - k * z - c * vz).coerceIn(-MAX_ACCEL, MAX_ACCEL)
        vx = (vx + ax * dt).coerceIn(-MAX_SPIN, MAX_SPIN)
        vz = (vz + az * dt).coerceIn(-MAX_SPIN, MAX_SPIN)
        x += vx * dt
        z += vz * dt
        if (x < minX) { x = minX; if (vx < 0f) vx = 0f }
        if (x > maxX) { x = maxX; if (vx > 0f) vx = 0f }
        if (z < minZ) { z = minZ; if (vz < 0f) vz = 0f }
        if (z > maxZ) { z = maxZ; if (vz > 0f) vz = 0f }
        if (x.isNaN() || z.isNaN() || vx.isNaN() || vz.isNaN()) reset()
    }

    val still: Boolean get() = abs(x) < STILL && abs(z) < STILL && abs(vx) < STILL && abs(vz) < STILL

    fun reset() {
        x = 0f; z = 0f; vx = 0f; vz = 0f; ax = 0f; az = 0f
    }

    companion object {
        private const val WHIP = 0.5f
        private const val MAX_ACCEL = 3_000f
        private const val MAX_SPIN = 40f
        private const val STILL = 0.002f
    }
}

/**
 * Her whole body's physics: squash and stretch, being picked up (she hangs from the finger and swings), thrown
 * (she flies under gravity, bounces off the floor and the edges, tumbles), landing (a squash, back upright, a
 * shake) and hopping home. Scene units: her feet's home is (0, 0), up is +y. Fixed 60 Hz steps.
 */
class MochiBodyPhysics {
    enum class State { HOME, HELD, FLYING, SETTLING, RETURNING }

    var state = State.HOME
        private set
    /** Her feet's offset from home, and speed. */
    var x = 0f
        private set
    var y = 0f
        private set
    var vx = 0f
        private set
    var vy = 0f
        private set
    /** Her tumble about the scene's Z axis (radians, counter-clockwise as we see her), and its speed. */
    var roll = 0f
        private set
    var spin = 0f
        private set
    /** Stretch along her height: 0 at rest, + taller, - squashed; never past ±0.2. */
    var squash = 0f
        private set
    private var squashSpeed = 0f
    /** Where in her (from her feet, upright) the finger holds her, and the finger. */
    private var grabY = 0f
    private var fingerX = 0f
    private var fingerY = 0f
    private var fingerVx = 0f
    private var fingerVy = 0f
    private var lastFingerX = Float.NaN
    private var lastFingerY = Float.NaN
    private var settled = 0f
    private var homeFrom = 0f
    private var homeTime = 0f
    /** Set on the step she lands from a throw or a drop; read and cleared by [landed]. */
    private var justLanded = false
    /** How tall she is and the room she has: walls and ceiling, scene units. */
    var tall = 1.6f
    var left = -2f
    var right = 2f
    var top = 4f

    /** Picks her up by the point [heightUp] above her feet (upright), at the finger ([fx], [fy]). */
    fun grab(heightUp: Float, fx: Float, fy: Float) {
        // Lifted by the scruff, more or less: she hangs from somewhere in her upper half.
        grabY = heightUp.coerceIn(tall * 0.55f, tall * 0.95f)
        state = State.HELD
        fingerX = fx
        fingerY = fy
        lastFingerX = Float.NaN
        fingerVx = 0f
        fingerVy = 0f
        vx = 0f
        vy = 0f
    }

    /** The finger moved while she's held. */
    fun drag(fx: Float, fy: Float) {
        fingerX = fx
        fingerY = fy
    }

    /** Let go: she flies off with the finger's speed (a drop if it was still). */
    fun release() {
        if (state != State.HELD) return
        state = State.FLYING
        vx = fingerVx.coerceIn(-MAX_SPEED, MAX_SPEED)
        vy = fingerVy.coerceIn(-MAX_SPEED, MAX_SPEED)
        spin = (spin - vx * 0.9f / tall).coerceIn(-MAX_TUMBLE, MAX_TUMBLE)
    }

    /** Sends her flying from ([fx], [fy]) (her feet, off her spot) at ([fvx], [fvy]), tumbling a little. */
    fun fling(fx: Float, fy: Float, fvx: Float, fvy: Float) {
        state = State.FLYING
        x = fx
        y = fy
        vx = fvx.coerceIn(-MAX_SPEED, MAX_SPEED)
        vy = fvy.coerceIn(-MAX_SPEED, MAX_SPEED)
        spin = (-vx * 0.9f / tall).coerceIn(-MAX_TUMBLE, MAX_TUMBLE)
    }

    /** True once after she lands (for her to shake it off). */
    fun landed(): Boolean = justLanded.also { justLanded = false }

    /** A push to the squash (a landing in a clip, a poke): negative squashes. */
    fun bump(speed: Float) {
        squashSpeed += speed
    }

    /** Where she wants her squash to settle: stretched while moving fast up or down. */
    var stretchTarget = 0f

    val active: Boolean get() = state != State.HOME || abs(squash) > 0.003f || abs(squashSpeed) > 0.01f

    fun step(dt: Float, gravity: Float) {
        when (state) {
            State.HOME -> Unit
            State.HELD -> held(dt, gravity)
            State.FLYING -> fly(dt, gravity)
            State.SETTLING -> settle(dt)
            State.RETURNING -> goHome(dt)
        }
        // Squash: a spring (MochiTuning.squash) toward its target; the same volume is kept where it's drawn.
        val t = MochiTuning.squash
        val target = if (state == State.FLYING) (sqrt(vx * vx + vy * vy) * 0.012f).coerceAtMost(0.12f) else stretchTarget
        val a = t.omega * t.omega * (target - squash) - 2f * t.damping * t.omega * squashSpeed
        squashSpeed = (squashSpeed + a * dt).coerceIn(-8f, 8f)
        squash = (squash + squashSpeed * dt).coerceIn(-MochiActor.MAX_SQUASH, MochiActor.MAX_SQUASH)
        if (!x.isFinite() || !y.isFinite() || !vx.isFinite() || !vy.isFinite() || !roll.isFinite() || !spin.isFinite() || !squash.isFinite()) reset()
    }

    /** Hanging from the finger: her body swings under it like a pendulum, and the finger's own motion swings her. */
    private fun held(dt: Float, gravity: Float) {
        if (!lastFingerX.isNaN()) {
            val nvx = (fingerX - lastFingerX) / dt
            val nvy = (fingerY - lastFingerY) / dt
            val ax = (nvx - fingerVx) / dt
            // Smoothed, for the throw.
            fingerVx += (nvx - fingerVx) * 0.35f
            fingerVy += (nvy - fingerVy) * 0.35f
            val r = grabY * 0.8f
            // Pendulum about the finger: roll 0 is hanging straight down (she's upright, the finger above).
            val accel = -(gravity / r) * sin(roll) - 6f * spin - (ax.coerceIn(-60f, 60f) / r) * cos(roll)
            spin = (spin + accel * dt).coerceIn(-MAX_TUMBLE, MAX_TUMBLE)
            // Swinging, never flipped over: a held bunny dangles.
            roll = (roll + spin * dt).coerceIn(-MAX_SWING, MAX_SWING)
            if (abs(roll) == MAX_SWING) spin = 0f
        }
        lastFingerX = fingerX
        lastFingerY = fingerY
        // Her feet hang below the finger, turned with her swing.
        x = fingerX + sin(roll) * grabY
        y = fingerY - cos(roll) * grabY
    }

    /** Flying: gravity, a little air, and bounces off the floor, the edges and the ceiling. */
    private fun fly(dt: Float, gravity: Float) {
        vy -= gravity * dt
        vx *= 1f - 0.15f * dt
        x += vx * dt
        y += vy * dt
        roll += spin * dt
        // She's about a ball this big round her middle.
        val radius = tall * 0.36f
        val middleX = x - sin(roll) * tall * 0.42f
        val middleY = y + cos(roll) * tall * 0.42f
        if (middleY - radius < 0f && vy < 0f) {
            y += radius - middleY
            val impact = -vy
            vy = if (impact > 1.2f) impact * BOUNCE else 0f
            vx *= 0.7f
            spin = spin * 0.5f - vx * 0.6f / tall
            squashSpeed -= impact * 0.11f
            if (vy == 0f) {
                state = State.SETTLING
                settled = 0f
                justLanded = true
            }
        }
        if (middleX - radius < left && vx < 0f) {
            vx = -vx * BOUNCE
            spin = -spin * 0.6f
        }
        if (middleX + radius > right && vx > 0f) {
            vx = -vx * BOUNCE
            spin = -spin * 0.6f
        }
        if (middleY + radius > top && vy > 0f) vy = -vy * BOUNCE
    }

    /** On the floor: she rolls back upright (whichever way is nearer), feet down, then hops home. */
    private fun settle(dt: Float) {
        val upright = (roll / (2f * PI.toFloat())).roundToInt() * 2f * PI.toFloat()
        val w = 14f
        val a = w * w * (upright - roll) - 2f * w * spin
        spin += a * dt
        roll += spin * dt
        vx *= 1f - 6f * dt
        x += vx * dt
        y += (0f - y) * (1f - kotlin.math.exp(-dt * 20f))
        if (abs(roll - upright) < 0.03f && abs(spin) < 0.2f) settled += dt else settled = 0f
        if (settled > 0.25f) {
            roll = 0f
            spin = 0f
            y = 0f
            state = State.RETURNING
            homeFrom = x
            homeTime = 0f
        }
    }

    /** Back to her spot in a few small hops. */
    private fun goHome(dt: Float) {
        val hops = (abs(homeFrom) / (tall * 0.25f)).coerceIn(1f, 4f).roundToInt()
        val length = hops * 0.32f
        homeTime += dt
        val s = (homeTime / length).coerceAtMost(1f)
        x = homeFrom * (1f - s)
        val phase = s * hops
        y = abs(sin(phase * PI.toFloat())) * tall * 0.07f
        if (s >= 1f) {
            x = 0f
            y = 0f
            state = State.HOME
        }
    }

    fun reset() {
        state = State.HOME
        x = 0f; y = 0f; vx = 0f; vy = 0f; roll = 0f; spin = 0f; squash = 0f; squashSpeed = 0f
    }

    companion object {
        private const val BOUNCE = 0.45f
        private const val MAX_SPEED = 30f
        private const val MAX_TUMBLE = 25f
        private const val MAX_SWING = 1.1f
    }
}

/**
 * All of Mochi's physics, stepped at a fixed 60 Hz whatever the frame rate, so she moves the same on slow and fast
 * phones. A pause longer than [MAX_GAP] (the app was hidden) is skipped, not caught up. When nothing moves, the
 * springs sleep until something does.
 */
class MochiPhysics {
    val ears: List<SoftBone>
    val tail: SoftBone
    val scarf: List<SoftBone>
    val all: List<SoftBone>
    val body = MochiBodyPhysics()

    /** Gravity's direction in the scene from the phone's tilt (x sideways, y up), unit length; (0, -1) upright. */
    private var gravityX = 0f
    private var gravityY = -1f
    /** Seconds left of being dizzy (after a hard shake). */
    var dizzy = 0f
        private set
    var asleep = false
        private set
    private var pending = 0f
    private var quiet = 0f

    init {
        val e = MochiTuning.ears
        // Ears: base, middle and tip, each floppier; forward/back ±35°, out up to 50°, in only a little (the head).
        val r1 = SoftBone(MochiBone.EAR1_R, e, 1f, null, 0.22f, -30f, 30f, -12f, 45f)
        val r2 = SoftBone(MochiBone.EAR2_R, e, 1.5f, r1, 0.2f, -30f, 30f, -15f, 40f)
        val r3 = SoftBone(MochiBone.EAR3_R, e, 2.2f, r2, 0.18f, -35f, 35f, -20f, 40f)
        val l1 = SoftBone(MochiBone.EAR1_L, e, 1f, null, 0.22f, -30f, 30f, -45f, 12f)
        val l2 = SoftBone(MochiBone.EAR2_L, e, 1.5f, l1, 0.2f, -30f, 30f, -40f, 15f)
        val l3 = SoftBone(MochiBone.EAR3_L, e, 2.2f, l2, 0.18f, -35f, 35f, -40f, 20f)
        val l4 = SoftBone(MochiBone.EAR4_L, e, 2.8f, l3, 0.16f, -35f, 35f, -40f, 20f)
        ears = listOf(r1, r2, r3, l1, l2, l3, l4)
        tail = SoftBone(MochiBone.TAIL, MochiTuning.tail, 1f, null, 0.1f, -25f, 25f, -25f, 25f)
        // The scarf's ends hang in front of her chest: they can swing out a long way but hardly back into her.
        val s1 = SoftBone(MochiBone.SCARF1, MochiTuning.scarf, 1f, null, 0.14f, -45f, 6f, -35f, 35f)
        val s2 = SoftBone(MochiBone.SCARF2, MochiTuning.scarf, 1.4f, s1, 0.12f, -45f, 8f, -40f, 40f)
        scarf = listOf(s1, s2)
        all = ears + tail + scarf
    }

    /** The phone's tilt: gravity in the screen's plane ([x] right, [y] up), any length; it's smoothed and normalised. */
    fun tilt(x: Float, y: Float) {
        val n = sqrt(x * x + y * y)
        if (n < 0.3f || !n.isFinite()) return
        val nx = x / n
        val ny = y / n
        if (abs(nx - gravityX) > 0.02f || abs(ny - gravityY) > 0.02f) wake()
        gravityX += (nx - gravityX) * 0.2f
        gravityY += (ny - gravityY) * 0.2f
    }

    /** A hard shake of the phone: she's dizzy for a while. */
    fun shaken() {
        dizzy = 3f
        wake()
    }

    fun wake() {
        asleep = false
        quiet = 0f
    }

    /** How much real time to step: returns the number of fixed steps to take now (0 while asleep). */
    fun steps(seconds: Float): Int {
        if (seconds > MAX_GAP || seconds < 0f || seconds.isNaN()) {
            // Back from a pause: carry on from here, without one violent catch-up.
            pending = 0f
            return 0
        }
        pending += seconds
        var n = 0
        while (pending >= STEP && n < MAX_STEPS) {
            pending -= STEP
            n++
        }
        if (n == MAX_STEPS) pending = 0f
        if (dizzy > 0f) dizzy = (dizzy - seconds).coerceAtLeast(0f)
        return n
    }

    /** Gravity's push on a bone pointing along ([dx], [dy]) in the scene, beyond what the upright pose already has. */
    fun gravityPushX(): Float = gravityX
    fun gravityPushY(): Float = gravityY + 1f

    /** Whether everything has come to rest; after half a second of rest the springs sleep. */
    fun settle(dt: Float, moving: Boolean) {
        if (moving || body.active || dizzy > 0f || all.any { !it.still }) {
            quiet = 0f
            asleep = false
        } else {
            quiet += dt
            if (quiet > 0.5f) asleep = true
        }
    }

    fun reset() {
        for (b in all) b.reset()
        body.reset()
        dizzy = 0f
        pending = 0f
        gravityX = 0f
        gravityY = -1f
        asleep = false
    }

    companion object {
        const val STEP = 1f / 60f
        /** Longer than this between frames (hidden, a long hitch) and the time is skipped. */
        const val MAX_GAP = 0.25f
        private const val MAX_STEPS = 8
    }
}
