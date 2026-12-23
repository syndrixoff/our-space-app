package app.pocketcalc.pet

import app.pocketcalc.pet.BunnyMotion.Companion.bell
import app.pocketcalc.pet.BunnyMotion.Companion.hold
import app.pocketcalc.pet.BunnyMotion.Companion.hop
import app.pocketcalc.pet.BunnyMotion.Companion.smooth
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sin

/**
 * Mochi's planned moves. Each is a wind-up, the move itself, and a soft settle back to rest, written as offsets
 * from rest over time ([s] seconds in). They set her lift, lean, arms and head directly, and where the soft parts
 * should settle (squash, head lean, ears, tail): the springs in BunnyMotion add the lag, overshoot and wobble.
 * Every channel is back at 0 by the end, so moves chain and interrupt cleanly.
 */
internal object BunnyActs {
    private const val TAU = (2 * PI).toFloat()

    fun duration(anim: Anim): Float = when (anim) {
        Anim.BOUNCE -> 0.6f
        Anim.JUMP -> 0.9f
        Anim.SPIN -> 1.05f
        Anim.WIGGLE -> 0.75f
        Anim.DANCE -> 1.9f
        Anim.NUZZLE -> 1.3f
        Anim.BLUSH -> 1.3f
        Anim.HEART_EYES -> 1.3f
        Anim.WAVE -> 1.45f
        Anim.EAT -> 1.6f
        Anim.YAWN -> 2.1f
        Anim.SLEEP -> 2.8f
        Anim.CRY -> 2.0f
        Anim.HIDE -> 1.7f
        Anim.LOOK_AROUND -> 1.8f
    }

    /** The face a move wears while it plays, or null to keep her own. */
    fun face(anim: Anim): BunnyFace? = when (anim) {
        Anim.JUMP, Anim.SPIN, Anim.DANCE -> BunnyFace.EXCITED
        Anim.WIGGLE -> BunnyFace.PLAYFUL
        Anim.NUZZLE -> BunnyFace.CALM
        Anim.BLUSH, Anim.HIDE -> BunnyFace.SHY
        Anim.HEART_EYES -> BunnyFace.LOVING
        Anim.EAT -> BunnyFace.EATING
        Anim.YAWN, Anim.SLEEP -> BunnyFace.SLEEPY
        Anim.CRY -> BunnyFace.SAD
        Anim.BOUNCE, Anim.WAVE, Anim.LOOK_AROUND -> null
    }

    /** Writes [anim]'s offsets at [s] seconds into [out]. [out] starts at zero. */
    fun pose(anim: Anim, s: Float, out: FloatArray) {
        when (anim) {
            Anim.BOUNCE -> {
                // A little crouch, a hop with the arms up, a squashy landing.
                out[Ch.SQUASH] = -0.08f * bell(s, 0f, 0.07f, 0.15f) + 0.05f * bell(s, 0.13f, 0.24f, 0.38f) - 0.07f * bell(s, 0.38f, 0.43f, 0.6f)
                out[Ch.LIFT] = hop(s, 0.13f, 0.42f, 44f)
                val arms = -8f * bell(s, 0f, 0.07f, 0.15f) + 22f * bell(s, 0.13f, 0.26f, 0.45f)
                out[Ch.ARM_L] = arms
                out[Ch.ARM_R] = arms
                out[Ch.HEAD_NOD] = 4f * bell(s, 0f, 0.07f, 0.15f) - 4f * bell(s, 0.13f, 0.26f, 0.42f) + 3f * bell(s, 0.4f, 0.45f, 0.6f)
                out[Ch.EAR_L] = -6f * bell(s, 0.13f, 0.25f, 0.4f)
                out[Ch.EAR_R] = out[Ch.EAR_L]
                out[Ch.TAIL] = 10f * bell(s, 0.13f, 0.3f, 0.5f)
            }
            Anim.JUMP -> {
                // Deep crouch, head down; launch with arms flung up, looking up; a big landing squash.
                out[Ch.SQUASH] = -0.14f * bell(s, 0f, 0.15f, 0.22f) + 0.09f * bell(s, 0.2f, 0.3f, 0.5f) - 0.12f * bell(s, 0.6f, 0.65f, 0.9f)
                out[Ch.LIFT] = hop(s, 0.2f, 0.64f, 120f)
                val arms = -22f * bell(s, 0f, 0.15f, 0.24f) + 70f * bell(s, 0.2f, 0.36f, 0.66f)
                out[Ch.ARM_L] = arms
                out[Ch.ARM_R] = arms
                out[Ch.HEAD_NOD] = 8f * bell(s, 0f, 0.15f, 0.22f) - 7f * bell(s, 0.2f, 0.34f, 0.6f) + 6f * bell(s, 0.62f, 0.68f, 0.9f)
                out[Ch.HEAD_TILT] = -4f * bell(s, 0.2f, 0.35f, 0.6f)
                out[Ch.EAR_L] = 8f * bell(s, 0f, 0.15f, 0.22f)
                out[Ch.EAR_R] = out[Ch.EAR_L]
                out[Ch.TAIL] = 14f * bell(s, 0.2f, 0.4f, 0.7f)
                out[Ch.LOOK_Y] = -0.5f * bell(s, 0.2f, 0.35f, 0.6f)
            }
            Anim.SPIN -> {
                // Lean back to wind up, a full turn in a small hop with arms out, a wobbly stop.
                out[Ch.TILT] = -7f * bell(s, 0f, 0.12f, 0.22f) + 5f * bell(s, 0.7f, 0.8f, 1.05f)
                out[Ch.SQUASH] = -0.07f * bell(s, 0f, 0.1f, 0.2f) + 0.05f * bell(s, 0.2f, 0.4f, 0.65f) - 0.06f * bell(s, 0.68f, 0.74f, 0.95f)
                out[Ch.SPIN] = if (s > 0.2f && s < 0.7f) smooth((s - 0.2f) / 0.5f) else 0f
                out[Ch.LIFT] = hop(s, 0.18f, 0.72f, 36f)
                val arms = -6f * bell(s, 0f, 0.1f, 0.2f) + 40f * bell(s, 0.2f, 0.45f, 0.72f)
                out[Ch.ARM_L] = arms
                out[Ch.ARM_R] = arms
                out[Ch.HEAD_TILT] = 6f * bell(s, 0.72f, 0.82f, 1.0f)
                out[Ch.TAIL] = 18f * bell(s, 0.25f, 0.45f, 0.7f)
            }
            Anim.WIGGLE -> {
                // A quick squish, then a fast happy shimmy: body, head and tail out of step.
                val on = hold(s, 0.06f, 0.16f, 0.5f, 0.68f)
                val w = sin(TAU * 7f * s)
                out[Ch.SQUASH] = -0.05f * bell(s, 0f, 0.05f, 0.1f) + 0.03f * w * on
                out[Ch.SHIFT] = 9f * w * on
                out[Ch.TILT] = 5f * sin(TAU * 7f * s + 0.8f) * on
                out[Ch.HEAD_TILT] = -6f * sin(TAU * 7f * s + 1.6f) * on
                out[Ch.TAIL] = 28f * sin(TAU * 9f * s) * on
                out[Ch.ARM_L] = (4f + 14f * max(0f, w)) * on
                out[Ch.ARM_R] = (4f + 14f * max(0f, -w)) * on
            }
            Anim.DANCE -> {
                // A dip, then side to side on the beat with little hops; arms take turns, head bobs against the body.
                val on = hold(s, 0.18f, 0.3f, 1.55f, 1.75f)
                val u = (s - 0.22f) / 0.42f * PI.toFloat()
                val side = sin(u)
                val beat = abs(side)
                out[Ch.TILT] = 9f * side * on - 3f * bell(s, 0f, 0.1f, 0.2f)
                out[Ch.SHIFT] = 12f * side * on
                out[Ch.LIFT] = 15f * beat * on
                out[Ch.SQUASH] = -0.06f * bell(s, 0f, 0.1f, 0.2f) - 0.05f * (1f - beat) * on
                out[Ch.HEAD_TILT] = -7f * side * on
                out[Ch.HEAD_NOD] = -3f * beat * on
                out[Ch.ARM_L] = (12f + 50f * max(0f, side)) * on
                out[Ch.ARM_R] = (12f + 50f * max(0f, -side)) * on
                out[Ch.EAR_L] = -6f * on
                out[Ch.EAR_R] = -6f * on
                out[Ch.TAIL] = 14f * side * on
            }
            Anim.NUZZLE -> {
                // Pulls back a touch, then leans in and rubs her head side to side, paws together, ears relaxed.
                val on = hold(s, 0.15f, 0.35f, 0.95f, 1.25f)
                val pull = bell(s, 0f, 0.08f, 0.18f)
                out[Ch.HEAD_NOD] = -5f * pull + 9f * on
                out[Ch.HEAD_X] = 8f * on
                out[Ch.HEAD_TILT] = -4f * pull + (6f + 9f * sin(TAU * 2.2f * (s - 0.3f))) * on
                out[Ch.TILT] = 4f * on
                out[Ch.SQUASH] = -0.03f * on
                out[Ch.ARM_L] = -12f * on
                out[Ch.ARM_R] = -12f * on
                out[Ch.BLUSH] = 0.5f * on
                out[Ch.EAR_L] = 10f * on
                out[Ch.EAR_R] = 10f * on
            }
            Anim.BLUSH -> {
                // Shrinks a little, then tucks her head down and aside, looks away, paws together, cheeks glowing.
                val on = hold(s, 0.12f, 0.3f, 0.95f, 1.25f)
                out[Ch.SQUASH] = -0.05f * bell(s, 0f, 0.08f, 0.18f) - 0.03f * on
                out[Ch.HEAD_TILT] = (11f + 1.5f * sin(TAU * 1.5f * s)) * on
                out[Ch.HEAD_NOD] = 7f * on
                out[Ch.LOOK_X] = -0.6f * on
                out[Ch.LOOK_Y] = 0.55f * on
                out[Ch.ARM_L] = -16f * on
                out[Ch.ARM_R] = -16f * on
                out[Ch.EAR_L] = 14f * on
                out[Ch.EAR_R] = 14f * on
                out[Ch.BLUSH] = 1f * on
                out[Ch.TILT] = 2f * sin(TAU * 1.2f * s) * on
                out[Ch.SHIFT] = -4f * on
            }
            Anim.HEART_EYES -> {
                // A dip and a little hop of delight, then a dreamy sway with paws clasped.
                val on = hold(s, 0.12f, 0.25f, 0.95f, 1.25f)
                val sway = sin(TAU * 1.4f * (s - 0.4f))
                out[Ch.SQUASH] = -0.07f * bell(s, 0f, 0.07f, 0.15f) + 0.05f * bell(s, 0.13f, 0.24f, 0.42f) - 0.05f * bell(s, 0.44f, 0.5f, 0.66f)
                out[Ch.LIFT] = hop(s, 0.13f, 0.47f, 26f)
                out[Ch.ARM_L] = -18f * on
                out[Ch.ARM_R] = -18f * on
                out[Ch.HEAD_TILT] = 7f * sway * on
                out[Ch.TILT] = 3f * sin(TAU * 1.4f * (s - 0.4f) + 0.5f) * on
                out[Ch.BLUSH] = 0.6f * on
                out[Ch.TAIL] = 15f * on
                out[Ch.EAR_L] = -5f * on
                out[Ch.EAR_R] = -5f * on
            }
            Anim.WAVE -> {
                // The arm dips, swings up and waves; she leans away from it and tilts her head toward it.
                val on = hold(s, 0.14f, 0.32f, 1.1f, 1.4f)
                val waving = hold(s, 0.3f, 0.4f, 1.0f, 1.12f)
                out[Ch.ARM_R] = -12f * bell(s, 0f, 0.08f, 0.16f) + 100f * on + 26f * sin(TAU * 3f * (s - 0.32f)) * waving
                out[Ch.ARM_L] = 6f * on
                out[Ch.TILT] = -2f * bell(s, 0f, 0.08f, 0.16f) - 4f * on
                out[Ch.HEAD_TILT] = 8f * on
                out[Ch.LIFT] = 4f * abs(sin(TAU * 1.5f * (s - 0.3f))) * waving
                out[Ch.SQUASH] = 0.02f * on
                out[Ch.SHIFT] = -3f * on
                out[Ch.EAR_R] = -8f * on
            }
            Anim.EAT -> {
                // Head back, then three bites: the head dips to her paws, held together at her mouth.
                val on = hold(s, 0.14f, 0.3f, 1.25f, 1.55f)
                val bite = sin(TAU * 2.3f * (s - 0.3f))
                out[Ch.HEAD_NOD] = -5f * bell(s, 0f, 0.08f, 0.16f) + (4f + 8f * max(0f, bite)) * on
                out[Ch.ARM_L] = (-24f + 6f * bite) * on
                out[Ch.ARM_R] = (-24f + 6f * bite) * on
                out[Ch.ARM_UP_L] = 0.18f * on
                out[Ch.ARM_UP_R] = 0.18f * on
                out[Ch.SQUASH] = -0.02f * on + 0.015f * sin(TAU * 4.6f * s) * on
                out[Ch.EAR_L] = 6f * on
                out[Ch.EAR_R] = 6f * on
                out[Ch.TAIL] = 8f * on
            }
            Anim.YAWN -> {
                // A long stretch up, arms high and head back, the mouth opening wide; then a sleepy slump.
                val stretch = bell(s, 0.05f, 0.6f, 1.15f)
                val slump = bell(s, 1.2f, 1.5f, 2.05f)
                out[Ch.SQUASH] = 0.08f * stretch - 0.06f * slump
                out[Ch.ARM_L] = 105f * stretch
                out[Ch.ARM_R] = 105f * stretch
                out[Ch.HEAD_NOD] = -9f * stretch + 6f * slump
                out[Ch.HEAD_TILT] = 4f * stretch
                out[Ch.MOUTH_OPEN] = bell(s, 0.35f, 0.8f, 1.35f)
                out[Ch.EYES_SHUT] = hold(s, 0.3f, 0.5f, 1.2f, 1.45f)
                out[Ch.EAR_L] = -10f * stretch + 14f * bell(s, 1.1f, 1.5f, 2.05f)
                out[Ch.EAR_R] = out[Ch.EAR_L]
                out[Ch.TAIL] = 10f * stretch
            }
            Anim.SLEEP -> {
                // A sigh, then she nods off: head drooping and bobbing with slow breaths, ears down; a little shake awake.
                val on = hold(s, 0.3f, 0.9f, 2.2f, 2.6f)
                val breath = sin(TAU * 0.45f * s)
                out[Ch.SQUASH] = 0.03f * bell(s, 0f, 0.15f, 0.35f) + (-0.06f + 0.015f * breath) * on
                out[Ch.HEAD_NOD] = (14f + 2.5f * breath) * on
                out[Ch.HEAD_TILT] = 11f * on - 4f * bell(s, 2.4f, 2.55f, 2.8f)
                out[Ch.TILT] = 3f * on
                out[Ch.EAR_L] = 22f * on
                out[Ch.EAR_R] = 22f * on
                out[Ch.ARM_L] = -6f * on
                out[Ch.ARM_R] = -6f * on
                out[Ch.EYES_SHUT] = on
                out[Ch.TAIL] = -10f * on
            }
            Anim.CRY -> {
                // A trembling lip, then sobs that hitch her shoulders while her paws rub her eyes; ears down.
                val on = hold(s, 0.25f, 0.45f, 1.55f, 1.95f)
                val sobs = bell(s, 0.47f, 0.55f, 0.73f) + bell(s, 0.87f, 0.95f, 1.13f) + bell(s, 1.27f, 1.35f, 1.53f)
                out[Ch.SHIFT] = 1.6f * sin(TAU * 12f * s) * bell(s, 0f, 0.12f, 0.28f)
                out[Ch.SQUASH] = -0.05f * sobs - 0.02f * on
                out[Ch.HEAD_NOD] = 5f * sobs + 4f * on
                out[Ch.LIFT] = 3f * sobs
                out[Ch.ARM_UP_L] = 0.85f * on
                out[Ch.ARM_UP_R] = 0.85f * on
                out[Ch.ARM_L] = (10f + 10f * sin(TAU * 3f * s)) * on
                out[Ch.ARM_R] = (10f - 10f * sin(TAU * 3f * s)) * on
                out[Ch.HEAD_TILT] = 3f * sin(TAU * 1.1f * s) * on
                out[Ch.EAR_L] = 24f * on
                out[Ch.EAR_R] = 24f * on
                out[Ch.TAIL] = -8f * on
            }
            Anim.HIDE -> {
                // A startled flinch, then she ducks small behind her paws, ears flat; peeks out once; pops back up.
                val flinch = bell(s, 0f, 0.06f, 0.14f)
                val on = hold(s, 0.12f, 0.3f, 1.3f, 1.62f)
                val peek = bell(s, 0.85f, 1.0f, 1.2f)
                out[Ch.LIFT] = 9f * flinch + hop(s, 1.35f, 1.62f, 10f)
                out[Ch.SQUASH] = 0.05f * flinch - 0.15f * on
                out[Ch.HEAD_NOD] = 11f * on
                out[Ch.ARM_UP_L] = on * (1f - 0.6f * peek)
                out[Ch.ARM_UP_R] = on
                out[Ch.ARM_L] = -10f * on
                out[Ch.ARM_R] = -10f * on
                out[Ch.EAR_L] = 48f * on
                out[Ch.EAR_R] = 48f * on
                out[Ch.TAIL] = -14f * on
                out[Ch.LOOK_X] = -0.5f * peek
            }
            Anim.LOOK_AROUND -> {
                // Head back a little, then a curious look left, then right: head and ears follow the eyes.
                val left = hold(s, 0.18f, 0.38f, 0.62f, 0.8f)
                val right = hold(s, 0.8f, 1.0f, 1.3f, 1.55f)
                val side = right - left
                out[Ch.HEAD_NOD] = -4f * bell(s, 0f, 0.08f, 0.18f)
                out[Ch.LOOK_X] = 1.1f * side
                out[Ch.LOOK_Y] = -0.15f * (left + right)
                out[Ch.HEAD_X] = 9f * side
                out[Ch.HEAD_TILT] = 7f * side
                out[Ch.TILT] = -2f * side
                out[Ch.EAR_L] = 6f * side
                out[Ch.EAR_R] = -6f * side
                out[Ch.TAIL] = 8f * side
                out[Ch.SQUASH] = 0.02f * (left + right)
            }
        }
    }
}
