package app.pocketcalc.ui.theme

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

// The design's motion, two kinds of it. Small flourishes (an icon rings, flips, nods) are keyframes, as the design
// draws them ([Moves]). Anything thrown, dropped or let go moves by physics: it keeps its speed, falls, bounces and
// settles on springs ([HopPhysics], [Fountain], [Jelly]), so an interrupted move carries on from where it was.

/** The design's default curve for flourishes: quick, a little past the mark, back. */
val DesignEase: Easing = CubicBezierEasing(0.3f, 1.4f, 0.5f, 1f)

/** One pose in a flourish: offsets in dp, a turn in degrees, and a scale ([sy] follows [sx] unless given). */
data class Key(val x: Float = 0f, val y: Float = 0f, val turn: Float = 0f, val sx: Float = 1f, val sy: Float = sx)

/**
 * A flourish, as the design plays one: [play] runs through its keys, evenly spaced, over the time given, on one
 * curve for the whole run (so the curve's overshoot carries the last key a little past its mark). Read only while
 * drawing ([moved]), so playing one costs no recomposition. Does nothing while [LocalCalm] is on.
 */
@Stable
class Moves internal constructor(private val scope: CoroutineScope, private val calm: Boolean) {
    private var keys: List<Key> = REST
    private var easing: Easing = DesignEase
    private val clock = Animatable(1f)

    fun play(keys: List<Key>, ms: Int, easing: Easing = DesignEase) {
        if (calm || keys.size < 2) return
        this.keys = keys
        this.easing = easing
        scope.launch {
            clock.snapTo(0f)
            clock.animateTo(1f, tween(ms, easing = LinearEasing))
        }
    }

    /** The pose now. At rest once a flourish has run out. */
    fun now(): Key {
        val t = clock.value
        if (t >= 1f) return REST_KEY
        return interpolate(keys, easing.transform(t))
    }

    companion object {
        private val REST_KEY = Key()
        private val REST = listOf(REST_KEY, REST_KEY)

        /** Where [keys] are at [p] (0 → 1, may overshoot either end): straight lines between evenly spaced keys. */
        fun interpolate(keys: List<Key>, p: Float): Key {
            val n = keys.size - 1
            val at = p * n
            val i = floor(at).toInt().coerceIn(0, n - 1)
            val f = at - i
            val a = keys[i]
            val b = keys[i + 1]
            fun mix(x: Float, y: Float) = x + (y - x) * f
            return Key(mix(a.x, b.x), mix(a.y, b.y), mix(a.turn, b.turn), mix(a.sx, b.sx), mix(a.sy, b.sy))
        }
    }
}

@Composable
fun rememberMoves(): Moves {
    val scope = rememberCoroutineScope()
    val calm = LocalCalm.current
    return remember(calm) { Moves(scope, calm) }
}

/** Plays [moves] on this element, turning and scaling about [origin]. */
fun Modifier.moved(moves: Moves, origin: TransformOrigin = TransformOrigin.Center): Modifier = graphicsLayer {
    val k = moves.now()
    translationX = k.x * density
    translationY = k.y * density
    rotationZ = k.turn
    scaleX = k.sx
    scaleY = k.sy
    transformOrigin = origin
}

/**
 * A jump, by physics: a crouch on a spring, take-off fast enough to reach the height asked for, gravity, a stretch
 * along the way up, a squash on landing that springs back like jelly, and a small rebound if it lands hard.
 * Heights and speeds in px; plain numbers, so it's tested off the phone.
 */
class HopPhysics(private val gravity: Float) {
    /** Height above the ground (up is positive). */
    var lift = 0f
        private set
    private var speed = 0f
    /** Squash: below 1 flattened, above 1 stretched; width keeps the volume. */
    var squash = 1f
        private set
    private var squashSpeed = 0f
    private var crouching = 0f
    private var launch = 0f
    private var bounced = false

    val scaleY: Float get() = squash
    val scaleX: Float get() = 1f + (1f - squash) * 0.75f
    val resting: Boolean get() = lift == 0f && speed == 0f && crouching <= 0f && abs(squash - 1f) < 0.002f && abs(squashSpeed) < 0.02f

    /** Starts a jump up to [height]; a jump in mid-air goes again from where it is. */
    fun jump(height: Float) {
        launch = sqrt(2f * gravity * height)
        bounced = false
        if (lift > 0f) {
            speed = launch
            launch = 0f
        } else {
            crouching = CROUCH_S
            squashSpeed -= 4f
        }
    }

    fun step(dt: Float) {
        if (crouching > 0f) {
            crouching -= dt
            if (crouching <= 0f) {
                crouching = 0f
                speed = launch
                launch = 0f
                // Pushing off: the squash springs the other way.
                squashSpeed += 7f
            }
        }
        if (lift > 0f || speed > 0f) {
            // Exact under constant gravity, so it peaks at the height asked whatever the frame rate.
            lift += speed * dt - 0.5f * gravity * dt * dt
            speed -= gravity * dt
            if (lift <= 0f) {
                lift = 0f
                val impact = -speed
                speed = 0f
                squashSpeed -= (impact / gravity * 20f).coerceAtMost(4.5f)
                // A hard landing bounces once, about a fifth as high.
                if (!bounced && impact > 0f) {
                    bounced = true
                    val again = impact * 0.42f
                    if (again * again / (2f * gravity) > 2f) speed = again
                }
            }
        }
        // The squash is a spring about 1, stretched a little by the speed through the air.
        val target = 1f + (speed / (gravity * 0.25f)).coerceIn(-1f, 1f) * 0.07f
        val force = -SQUASH_STIFFNESS * (squash - target) - SQUASH_DAMPING * squashSpeed
        squashSpeed += force * dt
        squash += squashSpeed * dt
        if (resting) {
            squash = 1f
            squashSpeed = 0f
        }
    }

    private companion object {
        const val CROUCH_S = 0.09f
        const val SQUASH_STIFFNESS = 520f
        const val SQUASH_DAMPING = 17f
    }
}

/** [HopPhysics] on screen: runs frames only while it moves. */
@Stable
class Hop internal constructor(private val scope: CoroutineScope, private val calm: Boolean, gravity: Float) {
    private val physics = HopPhysics(gravity)
    internal var frame by mutableIntStateOf(0)
    private var running: Job? = null

    val lift: Float get() = physics.lift
    val scaleX: Float get() = physics.scaleX
    val scaleY: Float get() = physics.scaleY

    /** Jumps to [height] px. */
    fun jump(height: Float) {
        if (calm) return
        physics.jump(height)
        if (running?.isActive == true) return
        running = scope.launch {
            var last = -1L
            while (true) {
                val now = withFrameNanos { it }
                if (last >= 0) physics.step(((now - last) / 1e9f).coerceAtMost(0.05f))
                last = now
                frame++
                if (physics.resting) break
            }
        }
    }
}

/** A [Hop] whose gravity suits things a few centimetres tall. */
@Composable
fun rememberHop(): Hop {
    val scope = rememberCoroutineScope()
    val calm = LocalCalm.current
    val gravity = with(LocalDensity.current) { 2600f * density }
    return remember(calm, gravity) { Hop(scope, calm, gravity) }
}

/** Moves this element with [hop], squashing over its feet. */
fun Modifier.hopping(hop: Hop): Modifier = graphicsLayer {
    hop.frame
    translationY = -hop.lift
    scaleX = hop.scaleX
    scaleY = hop.scaleY
    transformOrigin = TransformOrigin(0.5f, 1f)
}

/**
 * Hearts thrown up from a point: each leaves fast, slowed by the air and lifted a little as if lighter than it,
 * swaying, spinning, growing in and fading out. [burst] takes a point on the screen (root coordinates); a
 * [HeartLayer] anywhere on the screen draws them. Frames run only while hearts are in the air.
 */
@Stable
class Fountain internal constructor(private val scope: CoroutineScope, private val calm: Boolean, private val density: Float) {
    private val sparks = ArrayList<Spark>()
    internal var frame by mutableIntStateOf(0)
    private var running: Job? = null
    private val random = Random(System.nanoTime())

    internal class Spark(
        var x: Float, var y: Float, var vx: Float, var vy: Float,
        val delay: Float, val life: Float, val color: Color, val sway: Float, val phase: Float, val spin: Float,
    ) {
        var age = 0f
    }

    /** Throws [count] hearts up from [at] (root px). [power] scales how far they fly. */
    fun burst(at: Offset, count: Int = 6, power: Float = 1f) {
        if (calm) return
        val flip = if (random.nextBoolean()) 1f else -1f
        for (i in 0 until count) {
            // The design's six throws, mirrored at random and varied a little each time.
            val dx = SPREAD[i % SPREAD.size] * flip * (0.85f + random.nextFloat() * 0.3f)
            val dy = (-110f - (i * 37) % 70) * (0.9f + random.nextFloat() * 0.2f)
            val life = 1.1f + i * 0.09f
            // With drag k the throw covers v/k: aim it to reach (dx, dy) in about its life.
            val reach = DRAG / (1f - exp(-DRAG * life))
            sparks += Spark(
                at.x, at.y, dx * density * power * reach, dy * density * power * reach,
                delay = i * 0.06f, life = life, color = COLORS[i % COLORS.size],
                sway = (6f + random.nextFloat() * 8f) * density, phase = random.nextFloat() * 6.28f, spin = dx * 0.3f,
            )
        }
        if (running?.isActive == true) return
        running = scope.launch {
            var last = -1L
            while (sparks.isNotEmpty()) {
                val now = withFrameNanos { it }
                if (last >= 0) step(((now - last) / 1e9f).coerceAtMost(0.05f))
                last = now
                frame++
            }
            frame++
        }
    }

    private fun step(dt: Float) {
        val drag = exp(-DRAG * dt)
        val i = sparks.iterator()
        while (i.hasNext()) {
            val s = i.next()
            s.age += dt
            if (s.age < s.delay) continue
            s.vx *= drag
            s.vy = s.vy * drag - LIFT * density * dt
            s.x += s.vx * dt
            s.y += s.vy * dt
            if (s.age - s.delay >= s.life) i.remove()
        }
    }

    internal fun forEach(draw: (x: Float, y: Float, size: Float, alpha: Float, turn: Float, color: Color) -> Unit) {
        for (s in sparks) {
            val t = (s.age - s.delay) / s.life
            if (t <= 0f) continue
            // In like the design: small and clear, full and opaque by a third of the way, then fading as it shrinks.
            val grow = if (t < 0.35f) 0.2f + (1.15f - 0.2f) * (t / 0.35f) else 1.15f - 0.35f * ((t - 0.35f) / 0.65f)
            val alpha = if (t < 0.35f) t / 0.35f else 1f - (t - 0.35f) / 0.65f
            val x = s.x + sin(s.phase + s.age * 7f) * s.sway * t
            draw(x, s.y, grow, alpha.coerceIn(0f, 1f), s.spin * t * 2f, s.color)
        }
    }

    private companion object {
        val SPREAD = floatArrayOf(-52f, 40f, -18f, 62f, 6f, -70f)
        val COLORS = listOf(Color(0xFFFF7F98), Color(0xFFFFD27A), Color(0xFFFF9DB0), Color(0xFF7FD6CE), Color(0xFFF0607F), Color(0xFFFF9DB0))
        const val DRAG = 2.4f
        const val LIFT = 30f
    }
}

@Composable
fun rememberFountain(): Fountain {
    val scope = rememberCoroutineScope()
    val calm = LocalCalm.current
    val density = LocalDensity.current.density
    return remember(calm, density) { Fountain(scope, calm, density) }
}

/** Draws [fountain]'s hearts; lay it over the screen they fly across. Draws nothing while none are in the air. */
@Composable
fun HeartLayer(fountain: Fountain, modifier: Modifier = Modifier) {
    val heart = remember { PathParser().parsePathString(HEART).toPath() }
    val origin = remember { FloatArray(2) }
    Canvas(
        modifier.onGloballyPositioned {
            val at = it.positionInRoot()
            origin[0] = at.x
            origin[1] = at.y
        },
    ) {
        fountain.frame
        val unit = 1.2f * density
        fountain.forEach { x, y, size, alpha, turn, color ->
            translate(x - origin[0], y - origin[1]) {
                rotate(turn, Offset.Zero) {
                    scale(unit * size, unit * size, Offset.Zero) {
                        translate(-12f, -12f) { drawPath(heart, color, alpha = alpha) }
                    }
                }
            }
        }
    }
}

/** The design's heart, 24 units across. */
internal const val HEART = "M12 20C5 15 3 11 4.500 7.500 6.500 4 10.500 5 12 9c1-4 6-5.500 7.800-2C21.500 11 18 15.500 12 20"

/** The centre of an element on screen (root px), kept up to date for throwing things from it. */
class Spot {
    var at = Offset.Zero
        internal set
}

fun Modifier.spot(spot: Spot): Modifier = onGloballyPositioned {
    val p = it.positionInRoot()
    spot.at = Offset(p.x + it.size.width / 2f, p.y + it.size.height / 2f)
}

/**
 * Items of a list on springs, so a scroll ripples through them: each item is held to its place by a spring, and a
 * scroll drags it along a little less the further it is from the finger, then lets it catch up and settle. Also
 * counts how far the list has moved ([travel]), for a slower wallpaper behind it. Give it to the list as its nested
 * scroll connection, tell it where the finger is ([finger]), and draw each item with [offset].
 */
@Stable
class Jelly internal constructor(private val list: LazyListState, private val scope: CoroutineScope, private val calm: Boolean, density: Float) :
    NestedScrollConnection {
    private val springs = HashMap<Any, FloatArray>()
    private val limit = 22f * density
    internal var frame by mutableIntStateOf(0)
    private var running: Job? = null
    /** How far the content has moved, in px, for parallax. */
    var travel by mutableFloatStateOf(0f)
        private set
    /** The finger's height on the list, in px from its top; the middle when unknown. */
    var finger = Float.NaN

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (consumed.y != 0f) {
            travel += consumed.y
            if (!calm) kick(consumed.y)
        }
        return Offset.Zero
    }

    private fun kick(dy: Float) {
        val info = list.layoutInfo
        val height = (info.viewportEndOffset - info.viewportStartOffset).toFloat()
        if (height <= 0f) return
        val touch = if (finger.isNaN()) height / 2f else finger
        for (item in info.visibleItemsInfo) {
            val middle = item.offset + item.size / 2f
            val onScreen = if (info.reverseLayout) height - middle else middle
            val far = (abs(onScreen - touch) / height).coerceIn(0f, 1f)
            val spring = springs.getOrPut(item.key) { FloatArray(2) }
            spring[0] = (spring[0] - dy * far * STRENGTH).coerceIn(-limit, limit)
        }
        if (running?.isActive != true) {
            running = scope.launch {
                var last = -1L
                while (springs.isNotEmpty()) {
                    val now = withFrameNanos { it }
                    if (last >= 0) step(((now - last) / 1e9f).coerceAtMost(0.05f))
                    last = now
                    frame++
                }
                frame++
            }
        }
    }

    private fun step(dt: Float) {
        val i = springs.values.iterator()
        while (i.hasNext()) {
            val s = i.next()
            val force = -STIFFNESS * s[0] - DAMPING * s[1]
            s[1] += force * dt
            s[0] += s[1] * dt
            if (abs(s[0]) < 0.3f && abs(s[1]) < 3f) i.remove()
        }
    }

    /** How far item [key] is from its place right now; read it while drawing. */
    fun offset(key: Any): Float {
        frame
        return springs[key]?.get(0) ?: 0f
    }

    private companion object {
        const val STRENGTH = 0.16f
        const val STIFFNESS = 340f
        const val DAMPING = 21f
    }
}

@Composable
fun rememberJelly(list: LazyListState): Jelly {
    val scope = rememberCoroutineScope()
    val calm = LocalCalm.current
    val density = LocalDensity.current.density
    return remember(list, calm, density) { Jelly(list, scope, calm, density) }
}
