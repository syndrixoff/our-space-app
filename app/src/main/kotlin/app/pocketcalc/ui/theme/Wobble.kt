package app.pocketcalc.ui.theme

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * The design's hand-drawn shapes: an outline sampled every few dp, each point nudged in or out a little, then joined
 * with smooth curves ([smoothClosed], [smoothOpen]). Plain numbers, so it's tested off the phone.
 */
internal object Wobble {
    /**
     * Points (x0, y0, x1, y1, …) clockwise round a [w] × [h] rounded rectangle with corner radius [r] (at most half
     * the shorter side, so a circle or a pill too), about [spacing] apart, each pushed along its outward normal by up
     * to ±[jitter]. The same [seed] always gives the same shape.
     */
    fun closed(w: Float, h: Float, r: Float, spacing: Float, jitter: Float, seed: Int): FloatArray {
        val radius = r.coerceIn(0f, minOf(w, h) / 2f)
        val across = w - 2 * radius
        val down = h - 2 * radius
        val arc = (PI / 2 * radius).toFloat()
        // Clockwise from the left end of the top edge: edge, corner, edge, corner…
        val pieces = floatArrayOf(across, arc, down, arc, across, arc, down, arc)
        val perimeter = pieces.sum()
        val n = max(8, (perimeter / spacing).roundToInt())
        val random = Random(seed)
        val start = random.nextFloat() * perimeter / n
        val out = FloatArray(n * 2)
        for (i in 0 until n) {
            var d = (start + i * perimeter / n) % perimeter
            var piece = 0
            while (piece < 7 && d > pieces[piece]) {
                d -= pieces[piece]
                piece++
            }
            val x: Float
            val y: Float
            val nx: Float
            val ny: Float
            when (piece) {
                0 -> { x = radius + d; y = 0f; nx = 0f; ny = -1f }
                2 -> { x = w; y = radius + d; nx = 1f; ny = 0f }
                4 -> { x = w - radius - d; y = h; nx = 0f; ny = 1f }
                6 -> { x = 0f; y = h - radius - d; nx = -1f; ny = 0f }
                else -> {
                    // A corner: its centre, and the angle it starts from (pointing up, right, down, left).
                    val cx = if (piece == 1 || piece == 3) w - radius else radius
                    val cy = if (piece == 1 || piece == 7) radius else h - radius
                    val from = (piece - 1) / 2 * (PI / 2) - PI / 2
                    val a = from + if (radius > 0f) d / radius else 0f
                    nx = cos(a).toFloat()
                    ny = sin(a).toFloat()
                    x = cx + nx * radius
                    y = cy + ny * radius
                }
            }
            val push = (random.nextFloat() * 2f - 1f) * jitter
            out[i * 2] = x + nx * push
            out[i * 2 + 1] = y + ny * push
        }
        return out
    }

    /** Points along a line [w] long at height 0, about [spacing] apart, each moved up or down by up to ±[jitter]. */
    fun line(w: Float, spacing: Float, jitter: Float, seed: Int): FloatArray {
        val n = max(2, (w / spacing).roundToInt() + 1)
        val random = Random(seed)
        val out = FloatArray(n * 2)
        for (i in 0 until n) {
            out[i * 2] = w * i / (n - 1)
            out[i * 2 + 1] = (random.nextFloat() * 2f - 1f) * jitter
        }
        return out
    }

    /**
     * The closed curve through [points], as cubic Bézier segments: (x1, y1, x2, y2, x, y) per point, the n-th ending
     * back at the first point. Catmull-Rom, so it passes through every point with no corners.
     */
    fun smoothClosed(points: FloatArray): FloatArray {
        val n = points.size / 2
        val out = FloatArray(n * 6)
        fun px(i: Int) = points[((i % n + n) % n) * 2]
        fun py(i: Int) = points[((i % n + n) % n) * 2 + 1]
        for (i in 0 until n) {
            out[i * 6] = px(i) + (px(i + 1) - px(i - 1)) / 6f
            out[i * 6 + 1] = py(i) + (py(i + 1) - py(i - 1)) / 6f
            out[i * 6 + 2] = px(i + 1) - (px(i + 2) - px(i)) / 6f
            out[i * 6 + 3] = py(i + 1) - (py(i + 2) - py(i)) / 6f
            out[i * 6 + 4] = px(i + 1)
            out[i * 6 + 5] = py(i + 1)
        }
        return out
    }

    /** The open curve through [points], the same way: one segment fewer, and the ends simply stop. */
    fun smoothOpen(points: FloatArray): FloatArray {
        val n = points.size / 2
        val out = FloatArray((n - 1) * 6)
        fun px(i: Int) = points[i.coerceIn(0, n - 1) * 2]
        fun py(i: Int) = points[i.coerceIn(0, n - 1) * 2 + 1]
        for (i in 0 until n - 1) {
            out[i * 6] = px(i) + (px(i + 1) - px(i - 1)) / 6f
            out[i * 6 + 1] = py(i) + (py(i + 1) - py(i - 1)) / 6f
            out[i * 6 + 2] = px(i + 1) - (px(i + 2) - px(i)) / 6f
            out[i * 6 + 3] = py(i + 1) - (py(i + 2) - py(i)) / 6f
            out[i * 6 + 4] = px(i + 1)
            out[i * 6 + 5] = py(i + 1)
        }
        return out
    }
}
