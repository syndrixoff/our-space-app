package app.pocketcalc.pet3d

import app.pocketcalc.pet.BunnyPose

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

    fun clear() {
        for (t in turns) Rig.identity3(t)
        changed.fill(false)
        offset.fill(0f)
    }

    /** The map for [bone], marked as changed: multiply into it. */
    fun of(bone: MochiBone): FloatArray {
        changed[bone.ordinal] = true
        return turns[bone.ordinal]
    }
}

/**
 * Mochi's 3D acting: which clip plays (blended over [BLEND] seconds), then her live movement and physics on top, and
 * her face. Plain Kotlin, main thread only; the stage calls [advance], [live] and [physics] once a frame, in that order.
 */
class MochiActor {
    /** Her acting from the 2D engine (BunnyMotion), advanced by whoever owns it. Null: she just plays her clips. */
    var pose: BunnyPose? = null
    /** An extra turn of her whole body, degrees (Bunny lab, to look her over). */
    var turn = 0f
    private val m = FloatArray(9)
    private val n = FloatArray(9)

    var clipNames: List<String> = emptyList()
        private set
    private var clipLengths = FloatArray(0)
    private var idleClip = -1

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

    /** Her face shapes this frame, by [MochiShape]. */
    val weights = FloatArray(MochiShape.COUNT)

    /** True while she's doing something that needs smooth motion (a clip that isn't Idle, a fade). */
    val busy: Boolean get() = fade < 1f || (clip != idleClip && clip >= 0)

    fun bindClips(names: List<String>, lengths: FloatArray) {
        clipNames = names
        clipLengths = lengths
        idleClip = names.indexOf("Idle")
        clip = idleClip
        clipTime = 0f
        looping = true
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

    /** Back to Idle, blending. */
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

    /** Her live movement on top of the clip. */
    fun live(body: MochiBody, out: MochiChanges) {
        if (turn != 0f) {
            Rig.axisAngle(m, 0f, 1f, 0f, Math.toRadians(turn.toDouble()).toFloat())
            val root = out.of(MochiBone.ROOT)
            Rig.mul3(n, m, root)
            n.copyInto(root)
        }
        val p = pose
        weights.fill(0f)
        if (p != null) {
            weights[MochiShape.BLINK_L.ordinal] = p.blink
            weights[MochiShape.BLINK_R.ordinal] = p.blink
        }
    }

    /** Her soft parts' physics, after the live movement. */
    fun physics(body: MochiBody, out: MochiChanges) = Unit

    companion object {
        /** How long a new clip takes to take over. */
        const val BLEND = 0.2f
        /** After a long pause she carries on from where she was, not in one leap. */
        const val MAX_FRAME = 0.1f
    }
}
