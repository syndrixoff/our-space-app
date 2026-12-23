package app.pocketcalc.pet3d

import app.pocketcalc.pet.Anim
import app.pocketcalc.pet.BunnyFace
import app.pocketcalc.pet.BunnyPose
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/** Her bones as the stage has them this frame: scene transforms (4 x 4, column-major), read only. */
interface MochiBody {
    fun world(bone: MochiBone): FloatArray
    fun has(bone: MochiBone): Boolean
}

/** What a pass asks of her bones: per bone a linear map in scene axes about the bone's origin; the root's offset. */
class MochiChanges {
    val turns = Array(MochiBone.COUNT) { Rig.identity3(FloatArray(9)) }
    val changed = BooleanArray(MochiBone.COUNT)
    val offset = FloatArray(3)
    private val a = FloatArray(9)
    private val b = FloatArray(9)

    fun clear() {
        for (t in turns) Rig.identity3(t)
        changed.fill(false)
        offset.fill(0f)
    }

    /** Turns [bone] by [degrees] about the scene axis ([x], [y], [z]), after whatever it already has. */
    fun turn(bone: MochiBone, x: Float, y: Float, z: Float, degrees: Float) {
        if (degrees == 0f) return
        Rig.axisAngle(a, x, y, z, Math.toRadians(degrees.toDouble()).toFloat())
        multiply(bone, a)
    }

    /** Puts [m] (3 x 3, scene axes) after whatever [bone] already has. */
    fun multiply(bone: MochiBone, m: FloatArray) {
        val t = turns[bone.ordinal]
        Rig.mul3(b, m, t)
        b.copyInto(t)
        changed[bone.ordinal] = true
    }

    /** Stretches [bone] along the scene's up axis by [y], keeping its volume (the other two axes by 1/√y). */
    fun squash(bone: MochiBone, y: Float) {
        val side = 1f / kotlin.math.sqrt(y)
        Rig.identity3(a)
        a[0] = side; a[4] = y; a[8] = side
        // Squash first, then any turn already asked for, so she squashes along her own height.
        val t = turns[bone.ordinal]
        Rig.mul3(b, t, a)
        b.copyInto(t)
        changed[bone.ordinal] = true
    }
}

/**
 * Mochi's 3D acting: which clip plays (blended over [BLEND] seconds), then her live movement and physics on top, and
 * her face. Her live movement comes from the 2D engine's [pose] (BunnyMotion: moves, moods, touches, breathing,
 * blinks, where she looks), so 2D and 3D behave alike; jump, wave, eat, sleep and dance use the model's own clips.
 * Plain Kotlin, main thread only; the stage calls [advance], [live] and [physics] once a frame, in that order.
 */
class MochiActor(private val random: Random = Random.Default) {
    /** Her acting from the 2D engine (BunnyMotion), advanced by whoever owns it. Null: she just plays her clips. */
    var pose: BunnyPose? = null
    /** An extra turn of her whole body, degrees (Bunny lab, to look her over). */
    var turn = 0f

    var clipNames: List<String> = emptyList()
        private set
    private var clipLengths = FloatArray(0)
    private var idleClip = -1
    /** Scene units per 2D art unit: her height in the scene over the art's 795 from feet to ear tips. */
    private var unit = 0.002f

    /** The clip playing and where in it; while [fade] < 1 the last one ([fromClip] at [fromTime]) still blends in. */
    var clip = -1
        private set
    var clipTime = 0f
        private set
    var fromClip = -1
        private set
    var fromTime = 0f
        private set
    var fade = 1f
        private set
    private var looping = true
    private var speed = 1f

    private val moodTarget = FloatArray(MochiMoods.COUNT)
    private val moodNow = FloatArray(MochiMoods.COUNT).also { MochiMoods.of(BunnyFace.HAPPY, it) }

    /** Her face shapes this frame, by [MochiShape]; they ease toward the face asked for over about [BLEND]. */
    val weights = FloatArray(MochiShape.COUNT)
    private val faceTarget = FloatArray(MochiShape.COUNT)
    private var seconds = 0f

    /** True while she's doing something that needs smooth motion (a clip that isn't Idle, a fade, physics). */
    val busy: Boolean get() = fade < 1f || (clip != idleClip && clip >= 0) || physicsBusy

    /** The clip playing now, by name, if it isn't Idle. */
    val playing: String? get() = clipNames.getOrNull(clip)?.takeIf { clip != idleClip }

    fun bindClips(names: List<String>, lengths: FloatArray, tall: Float) {
        clipNames = names
        clipLengths = lengths
        idleClip = names.indexOf("Idle")
        clip = idleClip
        clipTime = 0f
        looping = true
        unit = tall / ART_HEIGHT
        tallScene = tall
    }

    /**
     * Plays [anim] from the model's own clip if it has one, a little faster or slower each time (sleep slowly).
     * Returns how long it lasts, seconds; 0 if there's no clip for it.
     */
    fun play(anim: Anim): Float {
        val name = CLIPS[anim] ?: return 0f
        val pace = (if (anim == Anim.SLEEP) 0.6f else 0.9f) + random.nextFloat() * 0.2f
        if (!playClip(name, pace = pace)) return 0f
        return clipLengths[clip] / pace
    }

    /** Plays the clip called [name] once (or looping), blending in from what she's doing. False if there's none. */
    fun playClip(name: String, loop: Boolean = false, pace: Float = 1f): Boolean {
        val next = clipNames.indexOf(name)
        if (next < 0) return false
        blendTo(next)
        looping = loop
        speed = pace
        return true
    }

    /** Back to Idle, blending: a touch interrupts whatever clip she's in. */
    fun stopClip() {
        if (clip != idleClip) {
            blendTo(idleClip)
            looping = true
            speed = 1f
        }
    }

    private fun blendTo(next: Int) {
        fromClip = clip
        fromTime = clipTime
        clip = next
        clipTime = 0f
        fade = if (fromClip >= 0) 0f else 1f
    }

    /** Moves her clips on by [seconds] of real time. */
    fun advance(seconds: Float) {
        val dt = seconds.coerceIn(0f, MAX_FRAME)
        this.seconds = dt
        if (clip >= 0) {
            clipTime += dt * speed
            val length = clipLengths.getOrElse(clip) { 0f }
            if (length > 0f && clipTime >= length) {
                if (looping) clipTime %= length else {
                    clipTime = length
                    stopClip()
                }
            }
        }
        if (fade < 1f) {
            fade = (fade + dt / BLEND).coerceAtMost(1f)
            val fromLength = clipLengths.getOrElse(fromClip) { 0f }
            fromTime = if (fromLength > 0f) (fromTime + dt) % fromLength else 0f
        }
    }

    /** How much of her body a clip other than Idle is moving now, 0..1 (the 2D acting gives way to it). */
    private fun clipShare(): Float {
        var share = if (clip != idleClip && clip >= 0) fade else 0f
        if (fade < 1f && fromClip != idleClip && fromClip >= 0) share += 1f - fade
        return share.coerceIn(0f, 1f)
    }

    /** Her live movement on top of the clip: the 2D engine's acting, put on her bones. */
    fun live(body: MochiBody, out: MochiChanges) {
        if (turn != 0f) out.turn(MochiBone.ROOT, 0f, 1f, 0f, turn)
        val p = pose ?: return face(null)
        val own = 1f - clipShare()

        // Her whole body: lifted and shifted, turning round, leaning over her feet, flipping round her middle.
        out.offset[0] += p.shiftX * unit * own
        out.offset[1] += p.lift * unit * own
        out.turn(MochiBone.ROOT, 0f, 1f, 0f, p.spin * 360f * own)
        out.turn(MochiBone.ROOT, 0f, 0f, 1f, -p.tilt * own)
        if (p.flip != 0f) {
            // About her middle, not her feet: the offset carries her round it.
            val middle = ART_HEIGHT * 0.42f * unit
            val a = Math.toRadians((p.flip * own).toDouble())
            out.offset[1] += (middle - middle * kotlin.math.cos(a)).toFloat()
            out.offset[2] += (-middle * kotlin.math.sin(a)).toFloat()
            out.turn(MochiBone.ROOT, 1f, 0f, 0f, p.flip * own)
        }
        // Squash and stretch with the same volume, and the breath on top; never past 20%.
        val stretch = (1f + (p.squashY - 1f) * own) * (1f + p.inhale * 0.012f)
        out.squash(MochiBone.ROOT, stretch.coerceIn(1f - MAX_SQUASH, 1f + MAX_SQUASH))

        // Breathing lifts her chest a touch; the head bobs a beat behind it.
        out.turn(MochiBone.CHEST, 1f, 0f, 0f, -p.inhale * 1.2f - p.headX * 0.15f * own)
        out.turn(MochiBone.CHEST, 0f, 0f, 1f, -p.headX * 0.35f * own)

        // Her eyes can't move by themselves: she looks by turning her head, within what a neck can do.
        val yaw = (p.gazeX * 28f + (p.lookX - p.gazeX) * 6f).coerceIn(-40f, 40f)
        val pitch = (p.gazeY * 18f + p.headNod * 0.3f * own + p.headBob * 0.8f).coerceIn(-25f, 30f)
        val roll = (-p.headTilt).coerceIn(-30f, 30f)
        out.turn(MochiBone.HEAD, 0f, 1f, 0f, yaw)
        out.turn(MochiBone.HEAD, 1f, 0f, 0f, pitch)
        out.turn(MochiBone.HEAD, 0f, 0f, 1f, roll)

        // Her mood's posture, eased in as it changes: how she holds her head, ears and paws.
        MochiMoods.of(p.mood, moodTarget)
        val ease = 1f - exp(-seconds / MOOD_EASE)
        for (i in moodNow.indices) moodNow[i] += (moodTarget[i] - moodNow[i]) * ease
        out.turn(MochiBone.HEAD, 1f, 0f, 0f, moodNow[MochiMoods.HEAD_DOWN] * own)
        out.turn(MochiBone.HEAD, 0f, 0f, 1f, -moodNow[MochiMoods.HEAD_TILT] * own)
        bounce = moodNow[MochiMoods.BOUNCE]

        // Arms: out to the side, up to her face, tucked behind her back. The art's left is her right (ARM_R).
        val paws = moodNow[MochiMoods.PAWS_UP]
        val spread = moodNow[MochiMoods.ARMS_OUT]
        armPose(out, MochiBone.ARM_R, -1f, (p.armLeft + spread) * own, ((p.armUpLeft + paws) * own).coerceAtMost(1f), p.armsBehind * own)
        armPose(out, MochiBone.ARM_L, 1f, (p.armRight + spread) * own, ((p.armUpRight + paws) * own).coerceAtMost(1f), p.armsBehind * own)

        // The 2D springs' ears (mood droop included), tail and scarf set where the 3D soft parts hang from.
        val earsBack = moodNow[MochiMoods.EARS_BACK]
        out.turn(MochiBone.EAR1_R, 0f, 0f, 1f, p.earLeft + moodNow[MochiMoods.EARS_OUT])
        out.turn(MochiBone.EAR1_L, 0f, 0f, 1f, -p.earRight - moodNow[MochiMoods.EARS_OUT])
        out.turn(MochiBone.EAR1_R, 1f, 0f, 0f, -earsBack)
        out.turn(MochiBone.EAR1_L, 1f, 0f, 0f, -earsBack)
        out.turn(MochiBone.TAIL, 0f, 1f, 0f, p.tail)
        out.turn(MochiBone.SCARF1, 0f, 0f, 1f, p.scarf * 0.6f)

        face(p)
    }

    private fun armPose(out: MochiChanges, bone: MochiBone, side: Float, outward: Float, up: Float, behind: Float) {
        out.turn(bone, 0f, 0f, 1f, side * outward)
        if (up > 0f) {
            // Forward and up, then in toward her face, so the paws come in front of it.
            out.turn(bone, 1f, 0f, 0f, -up * 125f)
            out.turn(bone, 0f, 1f, 0f, -side * up * 35f)
            out.turn(bone, 0f, 0f, 1f, -side * up * 40f)
        }
        if (behind > 0f) out.turn(bone, 1f, 0f, 0f, behind * 45f)
    }

    /** Her face: the shapes for the face asked for, eased in; blinks and an open mouth straight from the acting. */
    private fun face(p: BunnyPose?) {
        faceTarget.fill(0f)
        if (p != null) MochiFaces.of(p.face, faceTarget)
        val ease = 1f - exp(-seconds / FACE_EASE)
        for (i in weights.indices) weights[i] += (faceTarget[i] - weights[i]) * ease
        // The clips' own faces: asleep, chewing, beaming.
        val share = clipShare()
        val name = playing ?: clipNames.getOrNull(fromClip)?.takeIf { fade < 1f && fromClip != idleClip }
        if (share > 0f && name != null) {
            val t = if (playing != null) clipTime else fromTime
            when (name) {
                "Sleep" -> {
                    lift(MochiShape.BLINK_L, share); lift(MochiShape.BLINK_R, share); lift(MochiShape.MOUTH_CLOSED, share)
                }
                "Eat" -> {
                    lift(MochiShape.HAPPY_L, 0.7f * share); lift(MochiShape.HAPPY_R, 0.7f * share)
                    lift(MochiShape.MOUTH_OPEN, (0.5f + 0.5f * kotlin.math.sin(t * 16f)) * share)
                }
                "Jump", "Dance" -> {
                    lift(MochiShape.HAPPY_L, 0.6f * share); lift(MochiShape.HAPPY_R, 0.6f * share); lift(MochiShape.MOUTH_OPEN, 0.6f * share)
                }
                "Wave" -> lift(MochiShape.MOUTH_OPEN, 0.4f * share)
            }
        }
        if (p != null) {
            val blink = p.blink
            weights[MochiShape.BLINK_L.ordinal] = maxOf(weights[MochiShape.BLINK_L.ordinal], blink)
            weights[MochiShape.BLINK_R.ordinal] = maxOf(weights[MochiShape.BLINK_R.ordinal], blink)
            if (p.mouthOpen > 0f) {
                weights[MochiShape.MOUTH_OPEN.ordinal] = maxOf(weights[MochiShape.MOUTH_OPEN.ordinal], p.mouthOpen)
                weights[MochiShape.MOUTH_CLOSED.ordinal] *= 1f - p.mouthOpen
            }
        }
    }

    private fun lift(s: MochiShape, w: Float) {
        weights[s.ordinal] = maxOf(weights[s.ordinal], w)
    }

    /** Her springs and her body's flights (MochiPhysics): stepped at 60 Hz whatever the frame rate. */
    val physics = MochiPhysics()
    private val anchorX = FloatArray(MochiBone.COUNT)
    private val anchorY = FloatArray(MochiBone.COUNT)
    private val anchorZ = FloatArray(MochiBone.COUNT)
    private val speedX = FloatArray(MochiBone.COUNT)
    private val speedY = FloatArray(MochiBone.COUNT)
    private val speedZ = FloatArray(MochiBone.COUNT)
    private val pushX = FloatArray(MochiBone.COUNT)
    private val pushZ = FloatArray(MochiBone.COUNT)
    private var tracked = false
    private val bodyTurn = FloatArray(9)
    private val r = FloatArray(9)
    private val s9 = FloatArray(9)
    private val v3 = FloatArray(3)
    private var rootY = 0f
    private var rootSpeed = 0f
    private var dangle = 0f
    private var time = 0f
    private var tallScene = 1.6f
    /** How springy her soft parts are from her mood: below 1 floppier (sad, sleepy), above 1 bouncier (excited). */
    var bounce = 1f
    /** Called once each time she lands from a throw or a drop (she shakes it off). */
    var onLanded: (() -> Unit)? = null

    /** True while her body or soft parts are moving enough to need smooth frames. */
    val physicsBusy: Boolean get() = physics.body.active || physics.dizzy > 0f || physics.all.any { abs(it.vx) + abs(it.vz) > 0.6f }

    /** Picks her up at the scene point ([x], [y]) (the finger), [heightUp] above her feet. */
    fun grab(x: Float, y: Float, heightUp: Float) {
        stopClip()
        physics.wake()
        physics.body.grab(heightUp, x, y)
    }

    fun drag(x: Float, y: Float) = physics.body.drag(x, y)

    fun release() {
        physics.wake()
        physics.body.release()
    }

    /** A flick to one ear ([right] is the art's right: her left), as when a finger lands on it. */
    fun flickEar(right: Boolean, strength: Float = 1f) {
        val amount = strength * (0.8f + random.nextFloat() * 0.4f)
        physics.wake()
        val first = if (right) 3 else 0
        val sign = if (right) -1f else 1f
        physics.ears[first].vz += sign * 6f * amount
        physics.ears[first + 1].vz += sign * 4f * amount
        physics.ears[first].vx -= 3f * amount
    }

    /** A poke: she squashes in, and everything soft on her jiggles. */
    fun jiggle(strength: Float = 1f) {
        val amount = strength * (0.8f + random.nextFloat() * 0.4f)
        physics.wake()
        physics.body.bump(-0.9f * amount)
        for (b in physics.all) b.vx += (random.nextFloat() - 0.5f) * 3f * amount
    }

    /** Her soft parts' physics, after the live movement. */
    fun physics(body: MochiBody, out: MochiChanges) {
        val dt = seconds
        time += dt
        val g = MochiTuning.gravity
        // The body frame: her hips' turn in the scene (upright she's unturned), so limits turn with her.
        Rig.rotationOf(bodyTurn, body.world(MochiBone.HIPS))

        // How fast each soft bone's root moves now, and how its speed changed: what the springs feel.
        var moving = false
        for (b in physics.all) {
            val i = b.bone.ordinal
            if (!body.has(b.bone)) continue
            val w = body.world(b.bone)
            pushX[i] = 0f
            pushZ[i] = 0f
            if (tracked && dt > 0f) {
                val vx = (w[12] - anchorX[i]) / dt
                val vy = (w[13] - anchorY[i]) / dt
                val vz = (w[14] - anchorZ[i]) / dt
                val ax = ((vx - speedX[i]) / dt).coerceIn(-MAX_ANCHOR, MAX_ANCHOR)
                val ay = ((vy - speedY[i]) / dt).coerceIn(-MAX_ANCHOR, MAX_ANCHOR)
                val az = ((vz - speedZ[i]) / dt).coerceIn(-MAX_ANCHOR, MAX_ANCHOR)
                speedX[i] = vx; speedY[i] = vy; speedZ[i] = vz
                if (abs(ax) + abs(ay) + abs(az) > WAKE_ACCEL) moving = true
                // The push: her motion left behind (inertia), and gravity once the phone tilts away from upright.
                val fx = -ax + g * physics.gravityPushX()
                val fy = -ay + g * physics.gravityPushY()
                val fz = -az
                // Turning push = bone direction x push, then into her body's axes.
                val dx = w[4]; val dy = w[5]; val dz = w[6]
                val n = kotlin.math.sqrt(dx * dx + dy * dy + dz * dz).takeIf { it > 1e-6f } ?: 1f
                v3[0] = (dy * fz - dz * fy) / n
                v3[1] = (dz * fx - dx * fz) / n
                v3[2] = (dx * fy - dy * fx) / n
                Rig.unturn(v3, bodyTurn, v3)
                pushX[i] = v3[0] * INERTIA
                pushZ[i] = v3[2] * INERTIA
            }
            anchorX[i] = w[12]; anchorY[i] = w[13]; anchorZ[i] = w[14]
        }
        if (dt > 0f) tracked = true

        // A clip's own jump: stretched on the way up and down, squashed on landing. (Its gravity is its own.)
        val root = body.world(MochiBone.ROOT)
        if (dt > 0f) {
            val speed = (root[13] - rootY) / dt
            if (playing != null) {
                if (rootSpeed < -1f && speed > -0.3f && root[13] < 0.08f) physics.body.bump(rootSpeed * 0.09f)
                physics.body.stretchTarget = if (root[13] > 0.03f) (abs(speed) * 0.02f).coerceAtMost(0.1f) else 0f
            } else {
                physics.body.stretchTarget = 0f
            }
            rootSpeed = speed
        }
        rootY = root[13]

        val b = physics.body
        b.tall = tallScene
        physics.settle(dt, moving)
        val steps = if (physics.asleep) 0 else physics.steps(dt)
        val held = b.state == MochiBodyPhysics.State.HELD
        val loose = (if (held) 0.4f else 1f) * bounce
        repeat(steps) {
            for (bone in physics.all) {
                val i = bone.bone.ordinal
                bone.step(MochiPhysics.STEP, pushX[i], pushZ[i], loose)
            }
            b.step(MochiPhysics.STEP, g)
        }
        if (b.landed()) onLanded?.invoke()

        // The soft bones' swings, turned with her body: bodyTurn x swing x bodyTurn^T, in scene axes.
        for (bone in physics.all) {
            if (bone.x == 0f && bone.z == 0f) continue
            Rig.rotationVector(r, bone.x, 0f, bone.z)
            Rig.mul3(s9, bodyTurn, r)
            for (c in 0 until 3) for (row in 0 until 3) {
                r[c * 3 + row] = s9[row] * bodyTurn[c] + s9[3 + row] * bodyTurn[c + 3] + s9[6 + row] * bodyTurn[c + 6]
            }
            out.multiply(bone.bone, r)
        }

        // Her whole body: squashed or stretched with the same volume, tumbled about her feet, carried off and home.
        if (b.squash != 0f) out.squash(MochiBone.ROOT, 1f + b.squash)
        if (b.roll != 0f) out.turn(MochiBone.ROOT, 0f, 0f, 1f, Math.toDegrees(b.roll.toDouble()).toFloat())
        out.offset[0] += b.x
        out.offset[1] += b.y
        // Held up, her legs and arms dangle.
        dangle += ((if (held) 1f else 0f) - dangle) * (1f - exp(-dt / 0.08f))
        if (dangle > 0.01f) {
            out.turn(MochiBone.LEG_R, 1f, 0f, 0f, 65f * dangle + sin(time * 7f) * 6f * dangle)
            out.turn(MochiBone.LEG_L, 1f, 0f, 0f, 65f * dangle + sin(time * 7f + 1.3f) * 6f * dangle)
            out.turn(MochiBone.ARM_R, 0f, 0f, 1f, -25f * dangle)
            out.turn(MochiBone.ARM_L, 0f, 0f, 1f, 25f * dangle)
        }
        // Dizzy: her head goes round and round.
        if (physics.dizzy > 0f) {
            val d = (physics.dizzy / 0.5f).coerceAtMost(1f)
            out.turn(MochiBone.HEAD, 0f, 0f, 1f, sin(time * 6f) * 11f * d)
            out.turn(MochiBone.HEAD, 1f, 0f, 0f, cos(time * 6f) * 7f * d)
        }
    }

    companion object {
        /** How long a new clip takes to take over. */
        const val BLEND = 0.2f
        /** After a long pause she carries on from where she was, not in one leap. */
        const val MAX_FRAME = 0.1f
        /** A new mood's posture eases in over about half a second. */
        private const val MOOD_EASE = 0.15f
        /** Face shapes ease with this time constant: about 0.2 s to settle. */
        private const val FACE_EASE = 0.07f
        /** The 2D art's height from her feet to her ear tips, in its own units. */
        const val ART_HEIGHT = 795f
        /** Squash and stretch never more than this. */
        const val MAX_SQUASH = 0.2f
        /** How strongly her motion swings her soft parts. */
        private const val INERTIA = 1.6f
        /** Root accelerations above this (scene units/s^2) wake sleeping springs. */
        private const val WAKE_ACCEL = 0.8f
        private const val MAX_ANCHOR = 400f
        /** The moves the model has its own clip for. */
        val CLIPS = mapOf(Anim.JUMP to "Jump", Anim.WAVE to "Wave", Anim.EAT to "Eat", Anim.SLEEP to "Sleep", Anim.DANCE to "Dance")
    }
}

/** Each mood's posture in 3D (degrees, or 0..1 for paws), and how springy she is in it. */
object MochiMoods {
    const val HEAD_DOWN = 0
    const val HEAD_TILT = 1
    const val EARS_OUT = 2
    const val EARS_BACK = 3
    const val PAWS_UP = 4
    const val ARMS_OUT = 5
    const val BOUNCE = 6
    const val COUNT = 7

    fun of(mood: BunnyFace, out: FloatArray) {
        out.fill(0f)
        out[BOUNCE] = 1f
        when (mood) {
            BunnyFace.EXCITED -> { out[HEAD_DOWN] = -6f; out[EARS_OUT] = -4f; out[ARMS_OUT] = 14f; out[BOUNCE] = 1.35f }
            BunnyFace.LOVING -> { out[HEAD_TILT] = 9f; out[PAWS_UP] = 0.3f }
            BunnyFace.PLAYFUL -> { out[HEAD_TILT] = -11f; out[EARS_OUT] = 6f; out[BOUNCE] = 1.2f }
            BunnyFace.SHY -> { out[HEAD_DOWN] = 11f; out[HEAD_TILT] = 7f; out[PAWS_UP] = 0.5f; out[EARS_BACK] = 12f }
            BunnyFace.CALM -> { out[HEAD_DOWN] = 4f; out[EARS_OUT] = 6f; out[BOUNCE] = 0.9f }
            BunnyFace.SLEEPY -> { out[HEAD_DOWN] = 13f; out[HEAD_TILT] = 5f; out[EARS_OUT] = 12f; out[BOUNCE] = 0.7f }
            BunnyFace.HUNGRY -> { out[HEAD_DOWN] = 9f; out[PAWS_UP] = 0.2f }
            BunnyFace.SAD -> { out[HEAD_DOWN] = 15f; out[EARS_OUT] = 14f; out[EARS_BACK] = 10f; out[BOUNCE] = 0.75f }
            BunnyFace.WORRIED -> { out[HEAD_DOWN] = -3f; out[EARS_BACK] = 16f; out[PAWS_UP] = 0.3f }
            else -> Unit
        }
    }
}

/** Each face as her face shapes (by [MochiShape]): a starting point, tuned by eye in Bunny lab. */
object MochiFaces {
    fun of(face: BunnyFace, out: FloatArray) {
        fun set(s: MochiShape, w: Float) {
            out[s.ordinal] = w
        }
        when (face) {
            BunnyFace.HAPPY -> Unit
            BunnyFace.EXCITED -> { set(MochiShape.SURPRISED, 0.35f); set(MochiShape.MOUTH_OPEN, 0.6f) }
            BunnyFace.LOVING -> { set(MochiShape.HAPPY_L, 1f); set(MochiShape.HAPPY_R, 1f); set(MochiShape.MOUTH_CLOSED, 0.3f) }
            BunnyFace.PLAYFUL -> { set(MochiShape.HAPPY_L, 1f); set(MochiShape.MOUTH_OPEN, 0.5f) }
            BunnyFace.SHY -> { set(MochiShape.HAPPY_L, 0.5f); set(MochiShape.HAPPY_R, 0.5f); set(MochiShape.MOUTH_CLOSED, 0.8f); set(MochiShape.SAD, 0.25f) }
            BunnyFace.CALM -> { set(MochiShape.SLEEPY, 0.35f); set(MochiShape.MOUTH_CLOSED, 0.7f) }
            BunnyFace.SLEEPY -> { set(MochiShape.SLEEPY, 0.9f); set(MochiShape.MOUTH_CLOSED, 0.5f) }
            BunnyFace.HUNGRY -> { set(MochiShape.MOUTH_OPEN, 0.7f); set(MochiShape.SAD, 0.3f) }
            BunnyFace.SAD -> { set(MochiShape.SAD, 1f); set(MochiShape.MOUTH_CLOSED, 0.8f) }
            BunnyFace.WORRIED -> { set(MochiShape.SAD, 0.6f); set(MochiShape.SURPRISED, 0.3f); set(MochiShape.MOUTH_CLOSED, 0.5f) }
            BunnyFace.SURPRISED -> { set(MochiShape.SURPRISED, 1f); set(MochiShape.MOUTH_OPEN, 0.8f) }
            BunnyFace.EATING -> { set(MochiShape.HAPPY_L, 0.8f); set(MochiShape.HAPPY_R, 0.8f) }
        }
    }
}
