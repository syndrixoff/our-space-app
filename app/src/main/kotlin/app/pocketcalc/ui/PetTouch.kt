package app.pocketcalc.ui

import android.os.SystemClock
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerInputScope
import app.pocketcalc.pet.BunnyPart
import kotlin.math.abs
import kotlinx.coroutines.withTimeoutOrNull

/** What a finger on her can mean; the screen decides what each one does. All on the main thread, as they happen. */
interface PetTouch {
    /** The finger landed on [part] at [at]: react at once, before knowing what kind of touch it is. */
    fun landed(part: BunnyPart, at: Offset)
    /** A press held still, 0..1 on the way to a hug; 0 when that's over. */
    fun holding(progress: Float)
    fun hugged()
    /** A finger moving across her: [delta] px in [millis]. */
    fun stroked(delta: Offset, at: Offset, millis: Long)
    fun strokeEnded()
    /** Quick back-and-forth on her belly: a tickle (called again while it goes on). */
    fun tickled()
    /** A short touch that didn't move. */
    fun tapped(part: BunnyPart)
    /** Picks her up at [at]; false where she can't be (in 2D, or the finger isn't on her). */
    fun pick(at: Offset): Boolean = false
    fun carried(at: Offset) = Unit
    /** Let go of her while carried: she falls or flies with the finger's speed. */
    fun dropped() = Unit
    /** Any finger on the screen, on her or not: where she looks. Null when it's lifted. */
    fun pointing(at: Offset?) = Unit
}

/**
 * Turns touches on her into [PetTouch] calls: tap, stroke, belly tickle, hold to hug, and pick up (hold a moment then
 * move, move off fast, or move after a hug) to carry and throw. [hit] says which part of her is under a point.
 */
suspend fun PointerInputScope.petTouches(hit: (Offset) -> BunnyPart, touch: PetTouch) = awaitEachGesture {
    val down = awaitFirstDown()
    touch.pointing(down.position)
    val part = hit(down.position)
    if (part == BunnyPart.NONE) {
        // Not on her: only follow the finger with her eyes.
        while (true) {
            val event = awaitPointerEvent()
            val change = event.changes.firstOrNull { it.id == down.id } ?: break
            if (!change.pressed) break
            touch.pointing(change.position)
        }
        touch.pointing(null)
        return@awaitEachGesture
    }
    touch.landed(part, down.position)
    var mode = TAP
    var hugged = false
    var travelled = 0f
    var lastMove = down.uptimeMillis
    var lastSign = 0
    var flips = 0
    var flipsSince = down.uptimeMillis
    var released = false
    while (!released) {
        val event = withTimeoutOrNull(16L) { awaitPointerEvent() }
        if (event != null) {
            val change = event.changes.firstOrNull { it.id == down.id }
            if (change == null || !change.pressed) {
                released = true
            } else {
                val delta = change.position - change.previousPosition
                val millis = (change.uptimeMillis - lastMove).coerceAtLeast(1L)
                touch.pointing(change.position)
                travelled += abs(delta.x) + abs(delta.y)
                if (mode == TAP && travelled > viewConfiguration.touchSlop) {
                    val held = change.uptimeMillis - down.uptimeMillis
                    val fast = (abs(delta.x) + abs(delta.y)) / millis > FLING_PX_PER_MS
                    mode = if ((held >= PICK_MS || hugged || fast) && touch.pick(change.position)) CARRY else STROKE
                    if (mode != TAP) touch.holding(0f)
                }
                when (mode) {
                    CARRY -> touch.carried(change.position)
                    STROKE, TICKLE -> {
                        change.consume()
                        touch.stroked(delta, change.position, millis)
                        // Back and forth on her belly, three turns within 0.7 s, is a tickle.
                        if (part == BunnyPart.BELLY && abs(delta.x) > 1.5f) {
                            val sign = if (delta.x > 0f) 1 else -1
                            if (lastSign != 0 && sign != lastSign) {
                                if (change.uptimeMillis - flipsSince > 700) {
                                    flips = 0
                                    flipsSince = change.uptimeMillis
                                }
                                if (++flips >= 3) {
                                    flips = 0
                                    flipsSince = change.uptimeMillis
                                    mode = TICKLE
                                    touch.tickled()
                                }
                            }
                            lastSign = sign
                        }
                    }
                }
                if (mode != TAP) lastMove = change.uptimeMillis
            }
        }
        // Holding still builds up to a hug.
        if (!released && mode == TAP && !hugged) {
            val held = SystemClock.uptimeMillis() - down.uptimeMillis
            touch.holding((held / HUG_MS.toFloat()).coerceAtMost(1f))
            if (held >= HUG_MS) {
                hugged = true
                touch.holding(0f)
                touch.hugged()
            }
        }
    }
    touch.holding(0f)
    touch.pointing(null)
    when (mode) {
        CARRY -> touch.dropped()
        STROKE, TICKLE -> touch.strokeEnded()
        else -> if (!hugged) touch.tapped(part)
    }
}

private const val TAP = 0
private const val STROKE = 1
private const val TICKLE = 2
private const val CARRY = 3
/** Held this long, then moved: she's picked up rather than stroked. */
private const val PICK_MS = 300L
/** Held this long without moving: a hug. */
private const val HUG_MS = 450L
/** A first move faster than this (px per ms) picks her up too. */
private const val FLING_PX_PER_MS = 2.2f
