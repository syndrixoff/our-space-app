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
/** Mochi's rare moments: about 1 in 30 interactions, never the same twice in a row (PetWhims). */
enum class Rare { SNEEZE, BACKFLIP, ZOOMIES, PEEKABOO, HICCUPS, BOW }

/** What she gets up to on her own while nobody is touching her (PetWhims picks one by time, energy and mood). */
enum class Idle { DAYDREAM, GROOM, HOP_ABOUT, NAP, HUM, CURIOUS, STRETCH, SNACK_HUNT }

/** Every planned move: the model's 15 animations (same order as [Anim]), then the rare moments. */
internal enum class Move {
    BOUNCE, JUMP, SPIN, WIGGLE, DANCE, NUZZLE, BLUSH, HEART_EYES, WAVE, EAT, YAWN, SLEEP, CRY, HIDE, LOOK_AROUND,
    SNEEZE, BACKFLIP, ZOOMIES, PEEKABOO, HICCUPS, BOW;

    companion object {
        fun of(anim: Anim): Move = entries[anim.ordinal]
        fun of(rare: Rare): Move = entries[Anim.entries.size + rare.ordinal]
    }
}

internal object BunnyActs {
    private const val TAU = (2 * PI).toFloat()

    fun duration(move: Move): Float = when (move) {
        Move.BOUNCE -> 0.6f
        Move.JUMP -> 0.9f
        Move.SPIN -> 1.05f
        Move.WIGGLE -> 0.75f
        Move.DANCE -> 1.9f
        Move.NUZZLE -> 1.3f
        Move.BLUSH -> 1.3f
        Move.HEART_EYES -> 1.3f
        Move.WAVE -> 1.45f
        Move.EAT -> 1.6f
        Move.YAWN -> 2.1f
        Move.SLEEP -> 2.8f
        Move.CRY -> 2.0f
        Move.HIDE -> 1.7f
        Move.LOOK_AROUND -> 1.8f
        Move.SNEEZE -> 1.5f
        Move.BACKFLIP -> 1.35f
        Move.ZOOMIES -> 1.9f
        Move.PEEKABOO -> 1.7f
        Move.HICCUPS -> 1.9f
        Move.BOW -> 2.0f
    }

    fun duration(anim: Anim): Float = duration(Move.of(anim))

    /** The face a move wears while it plays, or null to keep her own. */
    fun face(move: Move): BunnyFace? = when (move) {
        Move.JUMP, Move.SPIN, Move.DANCE -> BunnyFace.EXCITED
        Move.WIGGLE -> BunnyFace.PLAYFUL
        Move.NUZZLE -> BunnyFace.CALM
        Move.BLUSH, Move.HIDE -> BunnyFace.SHY
        Move.HEART_EYES -> BunnyFace.LOVING
        Move.EAT -> BunnyFace.EATING
        Move.YAWN, Move.SLEEP -> BunnyFace.SLEEPY
        Move.CRY -> BunnyFace.SAD
        Move.BACKFLIP, Move.ZOOMIES -> BunnyFace.EXCITED
        Move.PEEKABOO -> BunnyFace.PLAYFUL
        Move.HICCUPS -> BunnyFace.SURPRISED
        Move.BOW -> BunnyFace.HAPPY
        Move.BOUNCE, Move.WAVE, Move.LOOK_AROUND, Move.SNEEZE -> null
    }

    /** Writes [move]'s offsets at [s] seconds into [out]. [out] starts at zero. */
    fun pose(move: Move, s: Float, out: FloatArray) {
        when (move) {
            Move.BOUNCE -> {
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
            Move.JUMP -> {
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
            Move.SPIN -> {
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
            Move.WIGGLE -> {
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
            Move.DANCE -> {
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
            Move.NUZZLE -> {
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
            Move.BLUSH -> {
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
            Move.HEART_EYES -> {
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
            Move.WAVE -> {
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
            Move.EAT -> {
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
            Move.YAWN -> {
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
            Move.SLEEP -> {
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
            Move.CRY -> {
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
            Move.HIDE -> {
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
            Move.LOOK_AROUND -> {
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
            Move.SNEEZE -> {
                // Ah… (head back, eyes squeezing, mouth opening) …choo! (a sharp jerk forward), then a dazed head shake.
                val ah = bell(s, 0.05f, 0.7f, 0.82f)
                val choo = bell(s, 0.8f, 0.86f, 1.05f)
                out[Ch.HEAD_NOD] = -10f * ah + 15f * choo
                out[Ch.HEAD_TILT] = -6f * ah + 6f * sin(TAU * 4f * s) * bell(s, 1.0f, 1.15f, 1.45f)
                out[Ch.SQUASH] = 0.05f * ah - 0.12f * choo
                out[Ch.EYES_SHUT] = hold(s, 0.45f, 0.65f, 0.95f, 1.1f)
                out[Ch.MOUTH_OPEN] = 0.7f * bell(s, 0.3f, 0.7f, 0.86f)
                out[Ch.LIFT] = 6f * choo
                out[Ch.EAR_L] = 10f * choo
                out[Ch.EAR_R] = 10f * choo
            }
            Move.BACKFLIP -> {
                // A deep crouch, a big jump with a full flip in the air, a squashy landing.
                out[Ch.SQUASH] = -0.15f * bell(s, 0f, 0.16f, 0.24f) + 0.06f * bell(s, 0.24f, 0.35f, 0.5f) - 0.13f * bell(s, 0.92f, 0.98f, 1.3f)
                out[Ch.LIFT] = hop(s, 0.22f, 0.96f, 170f)
                out[Ch.FLIP] = if (s > 0.3f && s < 0.86f) -360f * smooth((s - 0.3f) / 0.56f) else 0f
                val arms = -20f * bell(s, 0f, 0.16f, 0.24f) + 60f * bell(s, 0.24f, 0.5f, 0.9f)
                out[Ch.ARM_L] = arms
                out[Ch.ARM_R] = arms
                out[Ch.HEAD_NOD] = 8f * bell(s, 0f, 0.16f, 0.24f) + 5f * bell(s, 0.94f, 1.0f, 1.3f)
                out[Ch.TAIL] = 18f * bell(s, 0.3f, 0.6f, 0.9f)
            }
            Move.ZOOMIES -> {
                // A crouch, then a mad dash left, right and back to the middle, leaning into every turn.
                val dash = (if (s < 0.25f) 0f else if (s < 0.65f) -smooth((s - 0.25f) / 0.4f) else if (s < 1.15f) -1f + 2f * smooth((s - 0.65f) / 0.5f) else 1f - smooth((s - 1.15f) / 0.45f)) *
                    hold(s, 0.2f, 0.3f, 1.6f, 1.75f)
                out[Ch.SHIFT] = 70f * dash
                out[Ch.TILT] = 10f * sin(TAU * 1.25f * (s - 0.25f)) * hold(s, 0.25f, 0.35f, 1.4f, 1.65f)
                out[Ch.LIFT] = 10f * abs(sin(TAU * 4f * s)) * hold(s, 0.25f, 0.35f, 1.4f, 1.6f)
                out[Ch.SQUASH] = -0.08f * bell(s, 0f, 0.12f, 0.25f)
                out[Ch.EAR_L] = 20f * hold(s, 0.25f, 0.4f, 1.4f, 1.7f)
                out[Ch.EAR_R] = out[Ch.EAR_L]
                out[Ch.ARM_L] = 25f * hold(s, 0.25f, 0.4f, 1.4f, 1.7f)
                out[Ch.ARM_R] = out[Ch.ARM_L]
            }
            Move.PEEKABOO -> {
                // Paws over her eyes, head down… then she flings them wide with a hop: boo!
                val hide = hold(s, 0.1f, 0.3f, 0.9f, 1.0f)
                val boo = bell(s, 0.92f, 1.05f, 1.6f)
                out[Ch.ARM_UP_L] = hide
                out[Ch.ARM_UP_R] = hide
                out[Ch.HEAD_NOD] = 9f * hide - 4f * boo
                out[Ch.SQUASH] = -0.07f * hide + 0.06f * bell(s, 0.95f, 1.05f, 1.25f)
                out[Ch.ARM_L] = 65f * boo
                out[Ch.ARM_R] = 65f * boo
                out[Ch.LIFT] = hop(s, 0.95f, 1.3f, 26f)
                out[Ch.EAR_L] = 18f * hide - 8f * boo
                out[Ch.EAR_R] = out[Ch.EAR_L]
            }
            Move.HICCUPS -> {
                // Three surprised little hiccups that hop her off the ground.
                val hic = bell(s, 0.28f, 0.33f, 0.48f) + bell(s, 0.83f, 0.88f, 1.03f) + bell(s, 1.38f, 1.43f, 1.58f)
                out[Ch.LIFT] = 10f * hic
                out[Ch.SQUASH] = 0.07f * hic - 0.03f * bell(s, 0f, 0.12f, 0.25f)
                out[Ch.HEAD_NOD] = -6f * hic
                out[Ch.ARM_L] = -10f * hold(s, 0.1f, 0.25f, 1.6f, 1.85f)
                out[Ch.ARM_R] = out[Ch.ARM_L]
            }
            Move.BOW -> {
                // A twirl in a little hop, then a curtsy: head and body dip, one paw across, the other out.
                out[Ch.SPIN] = if (s > 0.1f && s < 0.7f) smooth((s - 0.1f) / 0.6f) else 0f
                out[Ch.LIFT] = hop(s, 0.08f, 0.72f, 18f)
                val bow = hold(s, 0.85f, 1.1f, 1.45f, 1.85f)
                out[Ch.HEAD_NOD] = 15f * bow
                out[Ch.SQUASH] = -0.06f * bow + 0.04f * bell(s, 0.1f, 0.4f, 0.7f)
                out[Ch.ARM_R] = -30f * bow
                out[Ch.ARM_L] = 45f * bow + 25f * bell(s, 0.1f, 0.4f, 0.7f)
                out[Ch.EAR_L] = 12f * bow
                out[Ch.EAR_R] = 12f * bow
                out[Ch.TAIL] = 14f * bow
            }
        }
    }

    /** Hiding something for you behind her back: hands tucked away, shifty glances, a coy sway, now and then a giddy hop. */
    fun secret(s: Float, out: FloatArray) {
        out[Ch.ARMS_BEHIND] = 1f
        out[Ch.ARM_L] = -30f
        out[Ch.ARM_R] = -30f
        val glance = sin(TAU * 0.35f * s)
        out[Ch.LOOK_X] = 0.8f * (if (glance > 0f) 1f else -1f) * smooth(abs(glance) * 3f)
        out[Ch.TILT] = 3f * sin(TAU * 0.4f * s)
        out[Ch.HEAD_TILT] = 6f * sin(TAU * 0.4f * s + 1f)
        val c = s % 4f
        out[Ch.SQUASH] = -0.04f * bell(c, 2.55f, 2.7f, 2.82f)
        out[Ch.LIFT] = hop(c, 2.8f, 3.2f, 10f)
        out[Ch.BLUSH] = 0.4f
    }

    /** Not looking: both paws over her shut eyes, head bowed, ears low, swaying a little as she waits. */
    fun cover(s: Float, out: FloatArray) {
        out[Ch.ARM_UP_L] = 1f
        out[Ch.ARM_UP_R] = 1f
        out[Ch.ARM_L] = -10f
        out[Ch.ARM_R] = -10f
        out[Ch.EYES_SHUT] = 1f
        out[Ch.HEAD_NOD] = 8f
        out[Ch.EAR_L] = 26f
        out[Ch.EAR_R] = 26f
        out[Ch.SQUASH] = -0.05f
        out[Ch.HEAD_TILT] = 4f * sin(TAU * 0.28f * s)
        out[Ch.TILT] = 1.5f * sin(TAU * 0.28f * s + 0.6f)
        out[Ch.BLUSH] = 0.3f
    }

    /** The face she wears while idling this way, or null for her own. */
    fun face(idle: Idle): BunnyFace? = when (idle) {
        Idle.NAP -> BunnyFace.SLEEPY
        Idle.DAYDREAM -> BunnyFace.CALM
        Idle.SNACK_HUNT -> BunnyFace.HUNGRY
        else -> null
    }

    /**
     * An idle activity's offsets [s] seconds after it began. They loop forever, gently: no wind-up is needed because
     * the engine blends in from wherever she was. Writes into [out], which starts at zero.
     */
    fun pose(idle: Idle, s: Float, out: FloatArray) {
        when (idle) {
            Idle.DAYDREAM -> {
                // Swaying slowly, head tilting, gazing up and away.
                out[Ch.TILT] = 3f * sin(TAU * 0.18f * s)
                out[Ch.HEAD_TILT] = 6f * sin(TAU * 0.12f * s + 1f)
                out[Ch.LOOK_X] = 0.5f * sin(TAU * 0.07f * s)
                out[Ch.LOOK_Y] = -0.4f
                out[Ch.EAR_L] = 4f
                out[Ch.EAR_R] = 4f
            }
            Idle.GROOM -> {
                // Every 6 s: paws up to her face, rubbing, eyes shut, then back down.
                val c = s % 6f
                val on = hold(c, 1.2f, 1.6f, 3.8f, 4.2f)
                out[Ch.ARM_UP_L] = 0.55f * on
                out[Ch.ARM_UP_R] = 0.55f * on
                out[Ch.ARM_L] = 8f * sin(TAU * 3f * s) * on
                out[Ch.ARM_R] = -8f * sin(TAU * 3f * s) * on
                out[Ch.HEAD_NOD] = 6f * on
                out[Ch.HEAD_TILT] = 4f * sin(TAU * 1.5f * s) * on
                out[Ch.EYES_SHUT] = on
            }
            Idle.HOP_ABOUT -> {
                // A little hop every 2.6 s, looking one way, then the other.
                val c = s % 2.6f
                val side = if ((s / 2.6f).toInt() % 2 == 0) 1f else -1f
                out[Ch.SQUASH] = -0.05f * bell(c, 0.1f, 0.24f, 0.32f) + 0.03f * bell(c, 0.3f, 0.45f, 0.65f) - 0.05f * bell(c, 0.64f, 0.7f, 0.9f)
                out[Ch.LIFT] = hop(c, 0.3f, 0.68f, 22f)
                out[Ch.LOOK_X] = 0.6f * side
                out[Ch.HEAD_TILT] = 4f * side
                out[Ch.TAIL] = 10f * side
            }
            Idle.NAP -> {
                // Dozing: head down, bobbing with slow breaths, ears down, eyes shut.
                val breath = sin(TAU * 0.3f * s)
                out[Ch.HEAD_NOD] = 14f + 2.5f * breath
                out[Ch.HEAD_TILT] = 10f
                out[Ch.TILT] = 2f
                out[Ch.SQUASH] = -0.05f + 0.012f * breath
                out[Ch.EAR_L] = 22f
                out[Ch.EAR_R] = 22f
                out[Ch.EYES_SHUT] = 1f
                out[Ch.TAIL] = -8f
            }
            Idle.HUM -> {
                // Rocking to a tune in her head: body and head out of step, arms swaying, tail keeping time.
                val beat = sin(TAU * 0.5f * s)
                out[Ch.TILT] = 5f * beat
                out[Ch.HEAD_TILT] = -6f * sin(TAU * 0.5f * s + 0.6f)
                out[Ch.HEAD_NOD] = 2f * abs(sin(TAU * 1f * s))
                out[Ch.ARM_L] = 10f + 8f * beat
                out[Ch.ARM_R] = 10f - 8f * beat
                out[Ch.TAIL] = 10f * beat
            }
            Idle.CURIOUS -> {
                // Every 7 s: a look left, a look right, a quick sniff.
                val c = s % 7f
                val left = hold(c, 1.0f, 1.3f, 2.1f, 2.4f)
                val right = hold(c, 3.4f, 3.7f, 4.5f, 4.8f)
                val side = right - left
                out[Ch.LOOK_X] = side
                out[Ch.HEAD_X] = 8f * side
                out[Ch.HEAD_TILT] = 6f * side
                out[Ch.EAR_L] = 6f * side - 5f * (left + right)
                out[Ch.EAR_R] = -6f * side - 5f * (left + right)
                out[Ch.HEAD_NOD] = 2f * sin(TAU * 7f * c) * bell(c, 5.4f, 5.8f, 6.3f)
            }
            Idle.STRETCH -> {
                // Every 9 s: a long stretch with a yawn, then a little slump.
                val c = s % 9f
                val stretch = bell(c, 1f, 2f, 3f)
                out[Ch.ARM_L] = 100f * stretch
                out[Ch.ARM_R] = 100f * stretch
                out[Ch.SQUASH] = 0.06f * stretch - 0.03f * bell(c, 3f, 3.4f, 4.2f)
                out[Ch.HEAD_NOD] = -6f * stretch
                out[Ch.MOUTH_OPEN] = bell(c, 1.6f, 2.1f, 2.6f)
                out[Ch.EYES_SHUT] = hold(c, 1.5f, 1.8f, 2.4f, 2.7f)
                out[Ch.EAR_L] = -8f * stretch
                out[Ch.EAR_R] = -8f * stretch
            }
            Idle.SNACK_HUNT -> {
                // Sniffing about: quick nose-twitch nods, looking down and to the sides.
                val c = s % 5f
                val sniff = hold(c, 0.5f, 0.6f, 1.4f, 1.5f) + hold(c, 3f, 3.1f, 3.9f, 4f)
                out[Ch.HEAD_NOD] = 4f + 3f * sin(TAU * 6f * s) * sniff
                out[Ch.LOOK_Y] = 0.6f
                out[Ch.LOOK_X] = 0.6f * sin(TAU * 0.2f * s)
                out[Ch.HEAD_X] = 6f * sin(TAU * 0.2f * s)
                out[Ch.EAR_L] = 5f * sin(TAU * 0.4f * s)
                out[Ch.EAR_R] = -5f * sin(TAU * 0.4f * s)
            }
        }
    }
}
