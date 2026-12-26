package app.pocketcalc.intro

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The welcome animation for anyone who hasn't picked their own video: a pair of eyes in a bright,
 * slowly shifting `%`/`@` field, drawn from geometry rather than footage, so it is crisp on every
 * screen size. They open, look left, blink, look right and settle on you.
 *
 * Everything is computed in screen-width units: x runs 0..1 across, y runs 0..[aspect] down, where
 * aspect is the screen's height/width, so shapes stay round whatever the phone.
 */
object DefaultWelcome {
    const val FRAMES = 40
    const val FRAME_MILLIS = 100

    private const val EYE_SPACING = 0.235f // eye centre distance from the middle
    private const val EYE_HALF_WIDTH = 0.2f
    private const val UPPER_LID = 0.118f // upper lid height at its peak, fully open
    private const val LOWER_LID = 0.085f
    private const val IRIS = 0.08f
    private const val PUPIL = 0.034f
    private const val LOOK = 0.06f // how far the gaze moves sideways

    fun clip(cols: Int, rows: Int): AsciiClip {
        val aspect = rows * 12f / (cols * 8f)
        val eyeY = aspect * 0.42f
        val cells = ByteArray(FRAMES * rows * cols)
        for (frame in 0 until FRAMES) {
            val open = openness(frame)
            val gaze = gaze(frame)
            val t = frame / FRAMES.toFloat()
            for (row in 0 until rows) {
                val y = (row + 0.5f) / rows * aspect
                for (col in 0 until cols) {
                    val x = (col + 0.5f) / cols
                    val level = level(x, y, eyeY, open, gaze, t)
                    cells[(frame * rows + row) * cols + col] = (level / 255f * 9f).roundToInt().coerceIn(0, 9).toByte()
                }
            }
        }
        return AsciiClip.of(cols, rows, FRAMES, FRAME_MILLIS, cells)
    }

    /** 0 = closed, 1 = open: open over the first frames, one blink in the middle. */
    internal fun openness(frame: Int): Float = when (frame) {
        in 0 until 3 -> 0f
        in 3 until 9 -> ease((frame - 3) / 6f)
        20 -> 0.55f
        21 -> 0.08f
        22 -> 0.45f
        23 -> 0.85f
        else -> 1f
    }

    /** Sideways gaze, -1..1: left, hold, back through the blink, right, then straight at you. */
    internal fun gaze(frame: Int): Float = when {
        frame < 10 -> 0f
        frame < 15 -> -ease((frame - 10) / 5f)
        frame < 20 -> -1f
        frame < 27 -> -1f + 2f * ease((frame - 20) / 7f)
        frame < 31 -> 1f
        frame < 36 -> 1f - ease((frame - 31) / 5f)
        else -> 0f
    }

    private fun level(x: Float, y: Float, eyeY: Float, open: Float, gaze: Float, t: Float): Float {
        // The field: calm bright skin, nearly all `%` like the prototype's wall, with a faint slow drift.
        var value = 222f + 9f * noise(x * 9f + t * 0.8f, y * 9f - t * 0.5f)
        for (side in intArrayOf(-1, 1)) {
            val cx = 0.5f + side * EYE_SPACING
            val u = (x - cx) / EYE_HALF_WIDTH
            if (abs(u) > 1.25f) continue
            value = eye(value, x, y, u, cx, eyeY, open, gaze)
        }
        return value
    }

    private fun eye(field: Float, x: Float, y: Float, u: Float, cx: Float, cy: Float, open: Float, gaze: Float): Float {
        val dy = y - cy
        // Brow: a soft dark arc above the eye.
        val browY = -0.185f + 0.05f * u * u
        if (abs(u) < 1.1f && abs(dy - browY) < 0.018f * (1.1f - abs(u))) return 85f + 30f * abs(u)

        if (abs(u) >= 1f) return field
        val shape = 1f - u * u
        val upper = -UPPER_LID * maxOf(open, 0.02f) * shape // above the centre line
        val lower = LOWER_LID * maxOf(open, 0.02f) * shape
        val lidLine = 0.009f + 0.006f * shape

        // Lashes: short dark strokes rising from the upper lid (falling when closed).
        val above = upper - dy
        if (above in 0f..0.03f * shape && sin(u * 34f) > 0.45f) return 18f
        if (abs(dy - upper) < lidLine) return 12f // upper lid line
        if (abs(dy - lower) < lidLine * 0.6f) return 70f // lower lid line
        if (dy < upper || dy > lower) return field // skin outside the eye

        // Inside the eye: iris, pupil and a catch-light, following the gaze.
        val ix = cx + gaze * LOOK
        val dx = x - ix
        val d = hypot(dx, dy)
        if (hypot(dx + 0.022f, dy + 0.022f) < 0.012f) return 255f // catch-light
        if (d < PUPIL) return 0f
        if (d < IRIS) {
            val ring = d / IRIS
            val streaks = 0.5f + 0.5f * cos(atan2(dy, dx) * 14f)
            return if (ring > 0.86f) 45f else 95f + 55f * streaks * ring
        }
        // White of the eye, a little shaded towards the lids.
        val depth = minOf(dy - upper, lower - dy) / (lower - upper)
        return 205f + 50f * minOf(1f, depth * 3f)
    }

    private fun ease(p: Float): Float = p * p * (3f - 2f * p)

    /** Smooth value noise in -1..1. */
    private fun noise(x: Float, y: Float): Float {
        val x0 = floor(x).toInt()
        val y0 = floor(y).toInt()
        val fx = ease(x - x0)
        val fy = ease(y - y0)
        fun corner(i: Int, j: Int): Float {
            var h = i * 374761393 + j * 668265263
            h = (h xor (h ushr 13)) * 1274126177
            return ((h xor (h ushr 16)) and 0xFFFF) / 32767.5f - 1f
        }
        val top = corner(x0, y0) + (corner(x0 + 1, y0) - corner(x0, y0)) * fx
        val bottom = corner(x0, y0 + 1) + (corner(x0 + 1, y0 + 1) - corner(x0, y0 + 1)) * fx
        return top + (bottom - top) * fy
    }
}
