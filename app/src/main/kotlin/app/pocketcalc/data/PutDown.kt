package app.pocketcalc.data

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Tells a phone that was put down from one that's in use, from the accelerometer alone. When in doubt it says no.
 * All of these must hold:
 *
 *  - it was held first (tilted for [HELD_MS]): using it on a table from the start never counts as putting it down;
 *  - it now lies flat, face up or down;
 *  - it's been stiller than any hand can hold it for [still] ([TYPING_STILL_MS] at least with the keyboard open);
 *  - the screen hasn't been touched for as long.
 *
 * Any movement starts the wait again. No Android here.
 */
class PutDown {
    private class Sample(val at: Long, val x: Float, val y: Float, val z: Float)

    private val window = ArrayDeque<Sample>()
    private var tiltedSince: Long? = null
    private var held = false
    private var touchedAt = Long.MIN_VALUE / 2

    /** How long it has to lie there, in ms. */
    var still = STILL_MS

    /** Starts over: the app was just opened, or something it shouldn't interrupt is going on. */
    fun reset() {
        window.clear()
        tiltedSince = null
        held = false
    }

    fun touched(at: Long) {
        touchedAt = at
    }

    /** One reading, in m/s², with [at] in ms. True once, when the phone has been put down. */
    fun moved(x: Float, y: Float, z: Float, at: Long, typing: Boolean = false): Boolean {
        val g = sqrt(x * x + y * y + z * z)
        val flat = g > 1f && abs(z) / g >= FLAT
        if (!flat) {
            window.clear()
            val since = tiltedSince ?: at.also { tiltedSince = it }
            if (at - since >= HELD_MS) held = true
            return false
        }
        tiltedSince = null
        val wait = if (typing) max(still, TYPING_STILL_MS) else still
        window.addLast(Sample(at, x, y, z))
        while (at - window.first().at > wait) window.removeFirst()
        if (!held || at - touchedAt < wait || at - window.first().at < wait * 9 / 10) return false
        if (window.size < MIN_SAMPLES || shake() > STILL) return false
        reset()
        return true
    }

    /** The largest spread (standard deviation) of the three axes over the window, in m/s². */
    private fun shake(): Float = max(spread { it.x }, max(spread { it.y }, spread { it.z }))

    private inline fun spread(axis: (Sample) -> Float): Float {
        var sum = 0.0
        var squares = 0.0
        for (s in window) {
            val v = axis(s).toDouble()
            sum += v
            squares += v * v
        }
        val mean = sum / window.size
        return sqrt(max(0.0, squares / window.size - mean * mean)).toFloat()
    }

    companion object {
        /** Within about 10 degrees of level. */
        const val FLAT = 0.985f
        const val HELD_MS = 1_000L
        const val STILL_MS = 30_000L
        const val TYPING_STILL_MS = 60_000L
        /** Measured on a vivo V2422: on a table 0.01 to 0.03, in a hand 0.06 to 3.7. A noisier sensor just never locks. */
        const val STILL = 0.04f
        private const val MIN_SAMPLES = 20
    }
}
