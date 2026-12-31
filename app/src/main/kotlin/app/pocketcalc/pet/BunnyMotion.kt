package app.pocketcalc.pet

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/** Everything the bunny's drawing needs this frame. One instance, rewritten in place: no allocations per frame. */
class BunnyPose {
    /** Up from the ground, SVG units. */
    var lift = 0f
    /** Sideways, SVG units. */
    var shiftX = 0f
    /** Whole-body lean over the feet, degrees clockwise. */
    var tilt = 0f
    /** A whole-body flip around her middle, degrees. */
    var flip = 0f
    /** 1 facing us, -1 turned round (mirrored), in between while spinning. */
    var spinX = 1f
    /** How far round she has turned, in turns (0 facing us, 0.5 her back to us): the 3D pet really turns. */
    var spin = 0f
    var squashX = 1f
    var squashY = 1f
    /** Head: lean (degrees), nod (down, SVG units) and sideways. */
    var headTilt = 0f
    var headNod = 0f
    var headX = 0f
    /** Arms raised outward, degrees; and how far each paw is lifted to her face, 0..1. */
    var armLeft = 0f
    var armRight = 0f
    var armUpLeft = 0f
    var armUpRight = 0f
    /** Over 0.5, the arms are behind her back: drawn behind the body. */
    var armsBehind = 0f
    /** How far each ear tip has fallen outward, degrees. */
    var earLeft = 0f
    var earRight = 0f
    var tail = 0f
    var scarf = 0f
    /** Where the eyes look, -1..1. They dart; the head turns after them, more slowly ([gazeX], [gazeY]). */
    var lookX = 0f
    var lookY = 0f
    var gazeX = 0f
    var gazeY = 0f
    /** 0 open .. 1 shut. */
    var blink = 0f
    /** 0 closed .. 1 a wide yawn. */
    var mouthOpen = 0f
    var blush = 1f
    var face = BunnyFace.HAPPY
    /** Her resting mood (the face she comes back to): 3D gives it a posture too. */
    var mood = BunnyFace.HAPPY
    /** -1..1, the breathing cycle. */
    var inhale = 0f
    /** The head's bob, a beat behind the breath. */
    var headBob = 0f
    /** Her own clock, in ms: it stops while she's hidden. */
    var timeMs = 0L
}

/** One soft part: a mass-spring-damper (unit mass) pulled toward [target], never past its limits. */
class SoftPart(private val tuning: BunnyTuning.Spring) {
    var x = 0f
    var v = 0f
    var target = 0f

    /** Changes its speed at once: a touch, a flick. */
    fun push(impulse: Float) {
        v += impulse
    }

    /** Moves on by [dt] under [force]; [loose] below 1 makes it floppier (a tired bunny's ears). */
    fun step(dt: Float, force: Float, loose: Float = 1f) {
        val k = tuning.stiffness * loose
        var a = k * (target - x) - tuning.damping * v + force
        // The cushion near each limit: slows it into the stop.
        val high = tuning.max * BunnyTuning.CUSHION_FROM
        val low = tuning.min * BunnyTuning.CUSHION_FROM
        if (x > high && high > 0f) a -= tuning.stiffness * BunnyTuning.CUSHION_STIFFNESS * (x - high)
        if (x < low && low < 0f) a -= tuning.stiffness * BunnyTuning.CUSHION_STIFFNESS * (x - low)
        v += a * dt   // semi-implicit Euler: stable for these stiffnesses at 120 Hz
        x += v * dt
        if (x < tuning.min) {
            x = tuning.min
            if (v < 0f) v = 0f
        } else if (x > tuning.max) {
            x = tuning.max
            if (v > 0f) v = 0f
        }
    }

    fun reset() {
        x = 0f
        v = 0f
        target = 0f
    }
}

/** The acting channels: what a planned move asks of each part, as offsets from rest. */
internal object Ch {
    const val LIFT = 0
    const val SHIFT = 1
    const val TILT = 2
    /** Turns, 0..1. */
    const val SPIN = 3
    /** Where the squash spring settles. */
    const val SQUASH = 4
    /** Where the head-lean spring settles. */
    const val HEAD_TILT = 5
    const val HEAD_NOD = 6
    const val HEAD_X = 7
    const val ARM_L = 8
    const val ARM_R = 9
    const val ARM_UP_L = 10
    const val ARM_UP_R = 11
    /** Where the ear springs settle (outward fall, degrees). */
    const val EAR_L = 12
    const val EAR_R = 13
    /** Where the tail spring settles. */
    const val TAIL = 14
    const val LOOK_X = 15
    const val LOOK_Y = 16
    const val EYES_SHUT = 17
    const val MOUTH_OPEN = 18
    const val BLUSH = 19
    /** A whole-body flip around her middle, degrees (the rare backflip). */
    const val FLIP = 20
    /** Arms tucked behind her back (drawn behind the body), 0..1. */
    const val ARMS_BEHIND = 21
    const val COUNT = 22
}

/**
 * Mochi's body: planned moves for the acting, springs for the soft parts.
 *
 * A planned move (BunnyActs) sets her lift, lean, arms and head over time, and where each soft part should settle.
 * The soft parts (ears, tail, scarf, squash, head lean, body sway, neck) are springs that also feel her real
 * movement, so a jump makes the ears lag and then settle, and touch adds force on top. Her body obeys gravity: the
 * plan can lift her, but only falling brings her down, so a jump cut short lands for real. The floppy parts feel the
 * air as she moves, the head rides on a springy neck and carries the ears, and every part slows into its limits.
 * Physics runs at a fixed 120 Hz whatever the frame rate. A new move or touch blends in from wherever she is, so
 * nothing jumps.
 *
 * Call [advance] once a frame (only while she's on screen), then draw [pose]. Main thread only.
 */
class BunnyMotion(private val random: Random = Random.Default) {
    val pose = BunnyPose()

    /** Her resting face, from her mood. */
    var mood = BunnyFace.HAPPY
    /** 0 perky ears .. 1 drooping (sad, sleepy). */
    var droop = 0f
    /** Breathing and idle speed: below 1 drowsy, above 1 bouncy. */
    var energy = 1f

    /** Sets her mood and how it moves her: excited and playful bouncy, sleepy slow and heavy, sad droopy-eared. */
    fun feel(face: BunnyFace) {
        mood = face
        droop = when (face) {
            BunnyFace.SAD -> 1f
            BunnyFace.SLEEPY -> 0.65f
            BunnyFace.HUNGRY, BunnyFace.WORRIED -> 0.3f
            else -> 0f
        }
        energy = when (face) {
            BunnyFace.EXCITED, BunnyFace.PLAYFUL -> 1.5f
            BunnyFace.SLEEPY -> 0.55f
            BunnyFace.SAD -> 0.7f
            else -> 1f
        }
    }

    private val ears = BunnyTuning.ears
    private val earLeft = SoftPart(ears)
    private val earRight = SoftPart(ears)
    private val tail = SoftPart(BunnyTuning.tail)
    private val scarf = SoftPart(BunnyTuning.scarf)
    private val squash = SoftPart(BunnyTuning.squash)
    private val head = SoftPart(BunnyTuning.head)
    private val sway = SoftPart(BunnyTuning.sway)
    private val neck = SoftPart(BunnyTuning.neck)

    private val acting = FloatArray(Ch.COUNT)
    private val from = FloatArray(Ch.COUNT)
    private val planned = FloatArray(Ch.COUNT)
    private var act: Move? = null
    private var actStart = 0f
    private var blendStart = -10f
    // This play's small differences, so no move looks the same twice.
    private var pace = 1f
    private var size = 1f
    private var delay = 0f
    private var mirror = false
    // Her own life between moves; a touch quiets it for a while.
    private var idle: Idle? = null
    private var idleStart = 0f
    private var quietUntil = 0f
    /** What the plan came from last tick: nothing, a move, or an idle activity. A change blends in. */
    private var source = SOURCE_NONE

    private var time = 0f
    private var pending = 0f
    private var breath = 0.0
    // Her root's motion last tick, to feel its acceleration.
    private var lastLift = 0f
    private var lastShift = 0f
    private var lastTilt = 0f
    private var liftSpeed = 0f
    private var shiftSpeed = 0f
    private var tiltSpeed = 0f
    // Her body's real height: it rises with the plan, but comes down no faster than she'd fall.
    private var bodyLift = 0f
    private var fallSpeed = 0f
    // The head's own motion last tick, which the ears feel.
    private var lastNeck = 0f
    private var lastHead = 0f
    private var neckSpeed = 0f
    private var headSpeed = 0f
    private var neckAccel = 0f
    private var headAccel = 0f
    // The eyes dart to a new point, then hold it with tiny flicks; the head follows them more slowly.
    private var nextFlick = 1f
    private var flickX = 0f
    private var flickY = 0f
    private var gazeX = 0f
    private var gazeY = 0f

    private var nextBlink = 2.2f
    private var doubleBlink = false
    private var driftAt = -1f
    private var nextFidget = 3f
    private var fidget = -1
    private var fidgetStart = -10f
    private var fidgetSide = 1f
    private var fidgetShift = 0f
    private var fidgetTilt = 0f
    private var fidgetHead = 0f
    private var talkUntil = -1f
    private var nextWander = 4f
    private var lookTargetX = 0f
    private var lookTargetY = 0f
    private var lookX = 0f
    private var lookY = 0f
    private var lastTouch = -10f
    private var touchFace: BunnyFace? = null
    private var touchFaceUntil = 0f
    private var holding = 0f
    private var stroking = false

    /** The move playing now, or null when she's just being herself. */
    internal val playing: Move? get() = act

    /** The idle activity she's in (paused while touched), or null. */
    val idling: Idle? get() = idle

    /**
     * Something is hidden with her for you to find: she stands with her hands behind her back, glancing about, giddy.
     * It outranks her own activity; any move still plays over it.
     */
    var hidingSomething = false

    /** Someone is typing a secret: she keeps her paws over her eyes until this is false again. */
    var coveringEyes = false
        set(value) {
            if (value && !field) {
                act = null
                coverStart = time
            }
            field = value
        }
    private var coverStart = 0f

    /**
     * The phone's "Remove animations" is on: she holds still at rest and only her face changes. A move or rare moment
     * shows just its face for as long as it would have played; her own activities, touches and breathing don't move her.
     */
    var still = false
        set(value) {
            if (value && !field) reset()
            field = value
        }

    /** True while she's moving in a way that needs smooth frames: a move, a touch just now, a hold, a fall. */
    val busy: Boolean get() = act != null || time - lastTouch < 2f || holding > 0f || stroking || bodyLift > 1f

    /** True while one of her rare moments plays: nothing ordinary should cut it short. */
    val inRareMoment: Boolean get() = (act?.ordinal ?: -1) >= Anim.entries.size

    /** Starts a planned move, blending in from wherever she is: a move in progress is interrupted smoothly. */
    fun play(anim: Anim) = play(Move.of(anim))

    /** Starts one of her rare moments, the same way. */
    fun play(rare: Rare) = play(Move.of(rare))

    internal fun play(move: Move) {
        if (still) {
            BunnyActs.face(move)?.let { showFace(it, (BunnyActs.duration(move) * 1000).toInt()) }
            return
        }
        beginBlend()
        act = move
        actStart = time
        source = SOURCE_ACT
        // A little different every time: speed, size, a moment's hesitation, and which side she favours.
        pace = 0.9f + random.nextFloat() * 0.22f
        size = 0.88f + random.nextFloat() * 0.24f
        delay = random.nextFloat() * 0.06f
        mirror = random.nextBoolean()
    }

    /** Settles into [activity] when nothing else is going on, blending over from what she was doing. */
    fun startIdle(activity: Idle?) {
        if (still || activity == idle) return
        idle = activity
        idleStart = time
        if (act == null) beginBlend()
    }

    /** Any touch pauses her own activity for a while; she picks it up again when left alone. */
    private fun touched() {
        lastTouch = time
        quietUntil = time + IDLE_PAUSE
    }

    /** Her mouth moves for the next [ms], as her words appear. */
    fun talk(ms: Int) {
        talkUntil = time + ms / 1000f
    }

    /** Shows [face] for a while, over her mood and any move's face. */
    fun showFace(face: BunnyFace, ms: Int) {
        touchFace = face
        touchFaceUntil = time + ms / 1000f
    }

    /** Eyes toward a point, each -1..1 from her face's centre (a finger, usually). */
    fun lookAt(x: Float, y: Float) {
        lookTargetX = x.coerceIn(-1f, 1f)
        lookTargetY = y.coerceIn(-1f, 1f)
        driftAt = -1f
        touched()
    }

    /** The finger she was watching has gone: a moment later her head drifts back to the front. */
    fun lookDone() {
        driftAt = time + 1f
    }

    /** A tap. [side] is where on her, -1 (her right, our left) .. 1. A poke pushes her in and away from the finger. */
    fun poke(part: BunnyPart, side: Float) {
        touched()
        squash.push(-BunnyTuning.POKE_SQUASH * if (part == BunnyPart.BELLY) 1f else 0.5f)
        sway.push(-side * BunnyTuning.POKE_SWAY)
        when (part) {
            BunnyPart.EAR_LEFT -> earLeft.push(BunnyTuning.EAR_FLICK)
            BunnyPart.EAR_RIGHT -> earRight.push(BunnyTuning.EAR_FLICK)
            BunnyPart.HEAD -> {
                // A pat: the head dips into the hand and the ears fold back a little.
                head.push(side * 40f)
                earLeft.push(BunnyTuning.EAR_FLICK * 0.3f)
                earRight.push(BunnyTuning.EAR_FLICK * 0.3f)
            }
            else -> {
                earLeft.push(BunnyTuning.EAR_FLICK * 0.15f)
                earRight.push(BunnyTuning.EAR_FLICK * 0.15f)
            }
        }
    }

    /** A press held on her, 0..1 on the way to a hug; 0 when let go. She squeezes and blushes as it builds. */
    fun hold(progress: Float) {
        holding = progress.coerceIn(0f, 1f)
        if (progress > 0f) touched()
    }

    /**
     * A finger moving across her: [dx] how far this event moved it (SVG units), [fingerX] where it is (-1..1),
     * [speed] how fast (SVG units/s). Slow, she leans into the hand; fast, she wobbles.
     */
    fun stroke(dx: Float, fingerX: Float, speed: Float) {
        touched()
        if (speed > BunnyTuning.SWIPE_SPEED) {
            stroking = false
            val wobble = dx.coerceIn(-60f, 60f) * BunnyTuning.SWIPE_WOBBLE * speed / 100f
            sway.push(wobble)
            head.push(wobble * 1.4f)
            earLeft.push(-wobble * 3f)
            earRight.push(wobble * 3f)
            squash.push(-0.4f)
        } else {
            stroking = true
            sway.target = fingerX.coerceIn(-1f, 1f) * BunnyTuning.STROKE_LEAN
            head.target = fingerX.coerceIn(-1f, 1f) * BunnyTuning.STROKE_HEAD_LEAN
            scarf.push(dx * 0.8f)
        }
    }

    /** The stroke is over: she straightens up. */
    fun strokeEnd() {
        stroking = false
    }

    /** Moves her on by [seconds] of real time, in fixed 120 Hz steps. Call once a frame. */
    fun advance(seconds: Float) {
        if (still) {
            // Only time moves on, so faces shown for a while still end.
            time += min(seconds, MAX_FRAME)
            write()
            return
        }
        pending += min(seconds, MAX_FRAME)
        while (pending >= STEP) {
            tick(STEP)
            pending -= STEP
        }
        write()
    }

    private fun tick(dt: Float) {
        time += dt

        // The plan: a move if one is playing (a little different every time), else her own idle activity unless a
        // touch has quieted it, else rest. Whenever that changes, she blends over from wherever she was.
        planned.fill(0f)
        var now = SOURCE_NONE
        val current = act
        if (current != null) {
            val s = (time - actStart - delay) * pace
            if (s >= BunnyActs.duration(current)) {
                act = null
            } else {
                if (s > 0f) BunnyActs.pose(current, s, planned)
                vary(planned)
                now = SOURCE_ACT
            }
        }
        val activity = idle
        if (now == SOURCE_NONE && coveringEyes) {
            BunnyActs.cover(time - coverStart, planned)
            now = SOURCE_COVER
        } else if (now == SOURCE_NONE && hidingSomething) {
            BunnyActs.secret(time, planned)
            now = SOURCE_SECRET
        } else if (now == SOURCE_NONE && activity != null && time >= quietUntil) {
            BunnyActs.pose(activity, time - idleStart, planned)
            now = SOURCE_IDLE
        }
        if (now != source) {
            beginBlend()
            source = now
        }
        val w = smooth((time - blendStart) / BLEND)
        for (i in 0 until Ch.COUNT) acting[i] = from[i] + (planned[i] - from[i]) * w

        // Gravity: she rises with the plan, but if the plan drops faster than she could fall (a jump cut short in the
        // air), she falls instead, and lands when she meets it.
        val plannedLift = acting[Ch.LIFT]
        val wasAt = bodyLift
        if (plannedLift >= bodyLift) {
            bodyLift = plannedLift
        } else {
            fallSpeed += BunnyTuning.GRAVITY * dt
            bodyLift = maxOf(plannedLift, bodyLift - fallSpeed * dt)
        }
        // Her real speed down, so a fall carries on from wherever she was already heading.
        fallSpeed = ((wasAt - bodyLift) / dt).coerceAtLeast(0f)

        // How her body is really moving, swaying from a touch included: the soft parts feel its acceleration.
        val lift = bodyLift
        val shift = acting[Ch.SHIFT]
        val turn = acting[Ch.TILT] + acting[Ch.FLIP] + sway.x
        val newLiftSpeed = (lift - lastLift) / dt
        val newShiftSpeed = (shift - lastShift) / dt
        val newTiltSpeed = (turn - lastTilt) / dt
        val ay = kick(newLiftSpeed - liftSpeed, BunnyTuning.MAX_KICK) / dt
        val ax = kick(newShiftSpeed - shiftSpeed, BunnyTuning.MAX_KICK) / dt
        val at = kick(newTiltSpeed - tiltSpeed, BunnyTuning.MAX_TURN_KICK) / dt
        lastLift = lift
        lastShift = shift
        lastTilt = turn
        liftSpeed = newLiftSpeed
        shiftSpeed = newShiftSpeed
        tiltSpeed = newTiltSpeed

        // Small moves of her own between everything else (a weight shift, an ear twitch, a head tilt, a look round),
        // a few seconds apart and never the same one twice in a row.
        if (act == null && time - lastTouch > 2f && time > nextFidget) {
            var f: Int
            do f = random.nextInt(FIDGETS) while (f == fidget)
            fidget = f
            fidgetStart = time
            fidgetSide = if (random.nextBoolean()) 1f else -1f
            nextFidget = time + 2.5f + random.nextFloat() * 3.5f
            when (f) {
                FIDGET_EAR -> if (fidgetSide > 0f) earRight.push(260f) else earLeft.push(260f)
                FIDGET_LOOK -> {
                    lookTargetX = fidgetSide * (0.6f + random.nextFloat() * 0.4f)
                    lookTargetY = random.nextFloat() * 0.4f - 0.25f
                    nextWander = time + 2.5f
                }
            }
        }
        // Kept apart from the acting channels: they ride on top of whatever she's doing and end on their own.
        val fs = time - fidgetStart
        val weight = if (fidget == FIDGET_WEIGHT) bell(fs, 0f, 0.6f, 1.6f) else 0f
        fidgetShift = fidgetSide * 7f * weight
        fidgetTilt = fidgetSide * 3f * weight
        fidgetHead = if (fidget == FIDGET_HEAD) fidgetSide * 9f * bell(fs, 0f, 0.5f, 1.8f) else 0f

        // Where each soft part settles: the plan, her mood, and a finger on her.
        val droopAngle = droop * 34f
        earLeft.target = acting[Ch.EAR_L] + droopAngle - pose.headBob * 1.5f
        earRight.target = acting[Ch.EAR_R] + droopAngle - pose.headBob * 1.5f
        tail.target = acting[Ch.TAIL] + sin(time * 6.3f) * 6f * energy.coerceIn(0.4f, 1.6f)
        scarf.target = 0f
        squash.target = acting[Ch.SQUASH] - holding * 0.07f
        // While a slow stroke goes on, stroke() holds the lean toward the finger.
        if (!stroking) {
            head.target = acting[Ch.HEAD_TILT] + fidgetHead
            sway.target = 0f
        }

        val t = BunnyTuning
        // The ears ride on the head and catch the air: they lag its nods and leans, trail as she rises and stream up as
        // she falls. A tired or sad bunny's ears are floppier.
        val earsLoose = (1f - droop * 0.35f) * if (energy > 1f) 1.1f else 1f
        val earsUp = ay * t.EARS_FROM_LIFT + liftSpeed * t.EARS_DRAG - neckAccel * t.EARS_FROM_NECK
        val earsSide = at * t.EARS_FROM_TURN + ax * t.EARS_FROM_SHIFT + shiftSpeed * t.EARS_DRAG_X + headAccel * t.EARS_FROM_HEAD
        earLeft.step(dt, earsUp + earsSide, earsLoose)
        earRight.step(dt, earsUp - earsSide, earsLoose)
        tail.step(dt, ay * t.TAIL_FROM_LIFT - at * t.TAIL_FROM_TURN + liftSpeed * t.TAIL_DRAG)
        scarf.step(dt, ax * t.SCARF_FROM_SHIFT - at * t.SCARF_FROM_TURN + shiftSpeed * t.SCARF_DRAG_X)
        squash.step(dt, -ay * t.SQUASH_FROM_LIFT)
        head.step(dt, -at * t.HEAD_FROM_TURN - ax * t.HEAD_FROM_SHIFT)
        sway.step(dt, -ax * t.SWAY_FROM_SHIFT)
        neck.step(dt, ay * t.NECK_FROM_LIFT)
        // How the head itself moved this tick, for the ears next tick.
        val newNeckSpeed = (neck.x - lastNeck) / dt
        val newHeadSpeed = (head.x - lastHead) / dt
        neckAccel = kick(newNeckSpeed - neckSpeed, BunnyTuning.MAX_KICK) / dt
        headAccel = kick(newHeadSpeed - headSpeed, BunnyTuning.MAX_TURN_KICK) / dt
        neckSpeed = newNeckSpeed
        headSpeed = newHeadSpeed
        lastNeck = neck.x
        lastHead = head.x

        // Breathing, blinking and where the eyes wander.
        breath += dt * 2 * PI / (2.6 / energy.coerceIn(0.5f, 2f))
        // A blink every 2 to 6 seconds; one in four comes twice.
        if (time > nextBlink + 0.14f) {
            doubleBlink = !doubleBlink && random.nextFloat() < 0.25f
            nextBlink = time + if (doubleBlink) 0.1f else 2f + random.nextFloat() * 4f
        }
        // A finger gone, the head drifts back to the front before her eyes wander again.
        if (driftAt in 0f..time) {
            driftAt = -1f
            lookTargetX = 0f
            lookTargetY = 0.05f
            nextWander = time + 3f
        }
        if (time - lastTouch > 3f && time > nextWander) {
            nextWander = time + 4f
            lookTargetX = random.nextFloat() * 1.4f - 0.7f
            lookTargetY = random.nextFloat() * 0.6f - 0.3f
        }
        // Eyes don't glide: they dart to the new point in a few hundredths of a second, then hold it with tiny flicks.
        // The head turns after them, over a third of a second or so.
        if (time > nextFlick) {
            nextFlick = time + 0.5f + random.nextFloat() * 1.1f
            flickX = (random.nextFloat() - 0.5f) * 0.1f
            flickY = (random.nextFloat() - 0.5f) * 0.07f
        }
        lookX += (lookTargetX + flickX - lookX) * EYE_DART
        lookY += (lookTargetY + flickY - lookY) * EYE_DART
        gazeX += (lookTargetX - gazeX) * HEAD_FOLLOW
        gazeY += (lookTargetY - gazeY) * HEAD_FOLLOW
    }

    private fun write() {
        val p = pose
        val inhale = sin(breath).toFloat()
        p.inhale = inhale
        p.headBob = sin(breath - 0.7).toFloat()
        p.lift = bodyLift
        p.shiftX = acting[Ch.SHIFT] + fidgetShift
        p.tilt = acting[Ch.TILT] + sway.x + fidgetTilt
        p.flip = acting[Ch.FLIP]
        p.spin = acting[Ch.SPIN]
        p.spinX = cos(p.spin * 2 * PI).toFloat()
        p.squashY = 1f + squash.x
        p.squashX = 1f - squash.x * 0.55f
        p.headTilt = head.x
        p.headNod = acting[Ch.HEAD_NOD] + neck.x
        p.headX = acting[Ch.HEAD_X]
        p.armLeft = acting[Ch.ARM_L] - inhale * 2f
        p.armRight = acting[Ch.ARM_R] - inhale * 2f
        p.armUpLeft = acting[Ch.ARM_UP_L].coerceIn(0f, 1f)
        p.armUpRight = acting[Ch.ARM_UP_R].coerceIn(0f, 1f)
        p.armsBehind = acting[Ch.ARMS_BEHIND]
        p.earLeft = earLeft.x
        p.earRight = earRight.x
        p.tail = tail.x
        p.scarf = scarf.x
        p.lookX = (lookX + acting[Ch.LOOK_X]).coerceIn(-1.2f, 1.2f)
        p.lookY = (lookY + acting[Ch.LOOK_Y]).coerceIn(-1.2f, 1.2f)
        p.gazeX = (gazeX + acting[Ch.LOOK_X]).coerceIn(-1.2f, 1.2f)
        p.gazeY = (gazeY + acting[Ch.LOOK_Y]).coerceIn(-1.2f, 1.2f)
        val blinking = if (!still && time >= nextBlink && time <= nextBlink + 0.14f) 1f else 0f
        p.blink = maxOf(blinking, acting[Ch.EYES_SHUT].coerceIn(0f, 1f))
        // Talking: the mouth opens and closes in uneven syllables.
        val talking = if (time < talkUntil) (0.15f + 0.45f * abs(sin(time * 13f) * sin(time * 5.3f + 1f))) else 0f
        p.mouthOpen = maxOf(acting[Ch.MOUTH_OPEN].coerceIn(0f, 1f), talking)
        p.blush = 1f + acting[Ch.BLUSH] + holding * 1.1f
        val face = act?.let { BunnyActs.face(it) } ?: when (source) {
            SOURCE_IDLE -> idle?.let { BunnyActs.face(it) }
            SOURCE_SECRET -> BunnyFace.PLAYFUL
            SOURCE_COVER -> BunnyFace.SHY
            else -> null
        }
        p.face = touchFace?.takeIf { time < touchFaceUntil } ?: face ?: mood
        p.mood = mood
        p.timeMs = (time * 1000).toLong()
    }

    /** Back to rest at once, springs still: for the debug lab's reset, and when she's asked to hold still. */
    fun reset() {
        act = null
        acting.fill(0f)
        from.fill(0f)
        for (part in listOf(earLeft, earRight, tail, scarf, squash, head, sway, neck)) part.reset()
        bodyLift = 0f
        fallSpeed = 0f
        lastNeck = 0f
        lastHead = 0f
        neckSpeed = 0f
        headSpeed = 0f
        neckAccel = 0f
        headAccel = 0f
        lastLift = 0f
        lastShift = 0f
        lastTilt = 0f
        liftSpeed = 0f
        shiftSpeed = 0f
        tiltSpeed = 0f
        holding = 0f
        stroking = false
        touchFace = null
        source = SOURCE_NONE
        quietUntil = 0f
        write()
    }

    /**
     * Starts blending from where she is now. A whole turn or flip looks the same as none, so a spin or flip is started
     * from its nearest equivalent (the blend then takes the short way round), and her physics' sense of turning moves
     * with it, so nothing feels a jump.
     */
    private fun beginBlend() {
        acting.copyInto(from)
        from[Ch.SPIN] -= Math.round(from[Ch.SPIN])
        val flips = Math.round(from[Ch.FLIP] / 360f) * 360f
        from[Ch.FLIP] -= flips
        lastTilt -= flips
        blendStart = time
    }

    /** This play's size and side: mirrored, left and right swap and turns go the other way. */
    private fun vary(p: FloatArray) {
        if (mirror) {
            swap(p, Ch.ARM_L, Ch.ARM_R)
            swap(p, Ch.ARM_UP_L, Ch.ARM_UP_R)
            swap(p, Ch.EAR_L, Ch.EAR_R)
            for (i in MIRRORED) p[i] = -p[i]
        }
        for (i in SIZED) p[i] *= size
    }

    private fun swap(p: FloatArray, a: Int, b: Int) {
        val t = p[a]
        p[a] = p[b]
        p[b] = t
    }

    // For tests: the soft parts as they are now.
    internal val earLeftAngle get() = earLeft.x
    internal val squashAmount get() = squash.x
    internal val swayAngle get() = sway.x
    internal val headAngle get() = head.x
    internal val neckDrop get() = neck.x
    internal val tailAngle get() = tail.x
    internal fun actingValue(channel: Int) = acting[channel]

    private fun kick(speedChange: Float, max: Float) = speedChange.coerceIn(-max, max)

    companion object {
        /** Physics step: 120 Hz, whatever the screen does. */
        const val STEP = 1f / 120f
        /** After a long pause (hidden, a hitch) she catches up at most this much, not in one violent leap. */
        private const val MAX_FRAME = 0.1f
        /** How long a new move takes to take over from the last. */
        const val BLEND = 0.2f
        /** How long a touch quiets her own activity. */
        const val IDLE_PAUSE = 8f
        /** Per 120 Hz step: the eyes close most of the way to a new point at once; the head follows far more slowly. */
        private const val EYE_DART = 0.35f
        private const val HEAD_FOLLOW = 0.045f

        private const val FIDGETS = 4
        private const val FIDGET_WEIGHT = 0
        private const val FIDGET_EAR = 1
        private const val FIDGET_HEAD = 2
        private const val FIDGET_LOOK = 3

        private const val SOURCE_NONE = 0
        private const val SOURCE_ACT = 1
        private const val SOURCE_IDLE = 2
        private const val SOURCE_SECRET = 3
        private const val SOURCE_COVER = 4
        /** Channels a move's size scales (not turns, flips, or 0..1 amounts like a shut eye). */
        private val SIZED = intArrayOf(
            Ch.LIFT, Ch.SHIFT, Ch.TILT, Ch.SQUASH, Ch.HEAD_TILT, Ch.HEAD_NOD, Ch.HEAD_X, Ch.ARM_L, Ch.ARM_R,
            Ch.EAR_L, Ch.EAR_R, Ch.TAIL, Ch.LOOK_X, Ch.LOOK_Y, Ch.BLUSH,
        )
        /** Channels that change sign in a mirrored move. */
        private val MIRRORED = intArrayOf(Ch.SHIFT, Ch.TILT, Ch.SPIN, Ch.FLIP, Ch.HEAD_TILT, Ch.HEAD_X, Ch.LOOK_X)

        fun smooth(x: Float): Float {
            val t = x.coerceIn(0f, 1f)
            return t * t * (3f - 2f * t)
        }

        /** 0 outside [a]..[c], rising smoothly to 1 at [b] and falling back. */
        fun bell(s: Float, a: Float, b: Float, c: Float): Float = when {
            s <= a || s >= c -> 0f
            s < b -> smooth((s - a) / (b - a))
            else -> 1f - smooth((s - b) / (c - b))
        }

        /** 0 before [a], up to 1 by [b], held, back to 0 between [c] and [d]. */
        fun hold(s: Float, a: Float, b: Float, c: Float, d: Float): Float = when {
            s <= a || s >= d -> 0f
            s < b -> smooth((s - a) / (b - a))
            s <= c -> 1f
            else -> 1f - smooth((s - c) / (d - c))
        }

        /** A hop's height: a parabola from [a] to [b], [height] at its top. */
        fun hop(s: Float, a: Float, b: Float, height: Float): Float {
            if (s <= a || s >= b) return 0f
            val u = (s - a) / (b - a)
            return 4f * height * u * (1f - u)
        }
    }
}
