package app.pocketcalc.ui

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * Her toys in the air, by physics. A carrot thrown from her bowl flies a true arc under gravity into her mouth,
 * spinning and shrinking as she gulps it. Her ball is thrown up past her, bounces on the floorboards (losing a third of
 * its height each time), rolls, knocks off the walls, then is pulled home by a spring and settles where it lives.
 * Pixels and seconds; [step] it once a frame. While something flies, the room leaves it out and the pet's canvas draws
 * it here instead.
 */
@Stable
internal class Toys(private val gravity: Float) {
    /** Bumped every frame something moved, for whatever draws the toys. */
    var frame by mutableIntStateOf(0)
        private set

    var carrotFlying = false
        private set
    var carrot = Offset.Zero
        private set
    var carrotTurn = 0f
        private set
    /** 1 as it leaves the bowl, smaller as it reaches her. */
    var carrotScale = 1f
        private set
    private var carrotFrom = Offset.Zero
    private var carrotSpeed = Offset.Zero
    private var carrotAge = 0f
    private var carrotFlight = 0f
    private var onCarrot: (() -> Unit)? = null

    var ballOut = false
        private set
    var ball = Offset.Zero
        private set
    var ballTurn = 0f
        private set
    private var ballSpeed = Offset.Zero
    private var ballHome = Offset.Zero
    private var ballRadius = 0f
    private var ballAge = 0f
    private var width = 0f

    /** Throws the carrot from [from] to land at [to] after [flight] seconds; [arrived] runs as it does. */
    fun throwCarrot(from: Offset, to: Offset, flight: Float, arrived: () -> Unit) {
        carrotFrom = from
        carrotFlight = flight
        // The one throw that lands on the spot in that time: across at an even speed, up against gravity.
        carrotSpeed = Offset((to.x - from.x) / flight, (to.y - from.y) / flight - 0.5f * gravity * flight)
        carrotAge = 0f
        carrot = from
        carrotTurn = 0f
        carrotScale = 1f
        carrotFlying = true
        onCarrot = arrived
    }

    /** Throws the ball from where it rests ([home]) up towards [toward], in a room [width] wide. */
    fun throwBall(home: Offset, toward: Offset, radius: Float, width: Float, height: Float) {
        if (!ballOut) ball = home
        ballHome = home
        ballRadius = radius
        this.width = width
        ballSpeed = Offset((toward.x - ball.x) / 0.62f, -sqrt(2f * gravity * height))
        ballAge = 0f
        ballOut = true
    }

    /** Moves everything in the air on by [dt] seconds. */
    fun step(dt: Float) {
        if (!carrotFlying && !ballOut) return
        if (carrotFlying) stepCarrot(dt)
        if (ballOut) stepBall(dt)
        frame++
    }

    private fun stepCarrot(dt: Float) {
        carrotAge += dt
        val t = carrotAge.coerceAtMost(carrotFlight)
        carrot = Offset(carrotFrom.x + carrotSpeed.x * t, carrotFrom.y + carrotSpeed.y * t + 0.5f * gravity * t * t)
        val p = t / carrotFlight
        carrotTurn = 260f * p
        carrotScale = 1f + 0.15f * (if (p < 0.5f) p * 2f else 2f - p * 2f) - 0.55f * p * p
        if (carrotAge >= carrotFlight) {
            carrotFlying = false
            onCarrot?.invoke()
            onCarrot = null
        }
    }

    private fun stepBall(dt: Float) {
        ballAge += dt
        var vx = ballSpeed.x
        var vy = ballSpeed.y + gravity * dt
        // After its flight, a spring along the floor brings it home; until then it only bounces and rolls.
        if (ballAge > HOMING_AFTER) {
            vx += (-HOME_STIFFNESS * (ball.x - ballHome.x) - HOME_DAMPING * vx) * dt
        }
        var x = ball.x + vx * dt
        var y = ball.y + vy * dt
        val floor = ballHome.y
        val onFloor = y >= floor
        if (onFloor) {
            y = floor
            // A bounce keeps about 60% of the speed (each about a third as high as the one before) and scuffs a
            // little sideways speed; too slow to bounce, it just sits on the floor and rolls.
            if (abs(vy) > gravity * 0.06f) {
                vy = -vy * RESTITUTION
                vx *= 0.9f
            } else {
                vy = 0f
            }
        }
        if (y >= floor - 0.5f && vy == 0f) vx *= exp(-ROLLING * dt)
        if (x < ballRadius && vx < 0f) {
            x = ballRadius
            vx = -vx * 0.7f
        } else if (x > width - ballRadius && vx > 0f) {
            x = width - ballRadius
            vx = -vx * 0.7f
        }
        // It rolls: turned by the distance travelled over its radius.
        ballTurn += Math.toDegrees((vx * dt / ballRadius).toDouble()).toFloat()
        ball = Offset(x, y)
        ballSpeed = Offset(vx, vy)
        val settled = ballAge > HOMING_AFTER && abs(x - ballHome.x) < 1.5f && abs(vx) < 12f && y >= floor && vy == 0f
        if (settled || ballAge > GIVE_UP) {
            ball = ballHome
            ballOut = false
        }
    }

    private companion object {
        const val RESTITUTION = 0.6f
        const val ROLLING = 1.6f
        const val HOMING_AFTER = 1.1f
        const val HOME_STIFFNESS = 24f
        const val HOME_DAMPING = 8f
        const val GIVE_UP = 6f
    }
}
