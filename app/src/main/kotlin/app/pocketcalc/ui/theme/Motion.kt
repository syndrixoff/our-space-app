package app.pocketcalc.ui.theme

import android.content.Context
import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlin.math.min
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// The design's motion, copied from its stylesheet and handlers (docs: "Our Space redesign - Chat.html").

/** Pressed: 70 ms down to 0.9 and a slight tilt… */
internal const val PRESS_MS = 70
internal const val PRESS_SCALE = 0.9f
internal const val PRESS_TILT = -2f

/** …then back with a springy overshoot. */
internal const val RELEASE_MS = 450
internal val SpringBack = CubicBezierEasing(0.3f, 2.1f, 0.5f, 1f)

/** A screen's sections rise 34 dp into place, one after another. */
internal const val RISE_MS = 550
internal const val RISE_STAGGER_MS = 100L
internal val RiseEasing = CubicBezierEasing(0.2f, 1.4f, 0.4f, 1f)
private val RiseDistance = 34.dp

/** The selected tab's blob grows from a fifth of its size and overshoots. */
internal const val BLOB_MS = 550
internal val BlobEasing = CubicBezierEasing(0.3f, 1.9f, 0.5f, 1f)

/** Ink lines redraw themselves after a tap, each starting a little after the one before. */
internal const val INK_LINE_MS = 520f
internal const val INK_STAGGER_MS = 70f
private val InkEasing = CubicBezierEasing(0f, 0f, 0.58f, 1f)

/** The ink's colour (cream on the dark screens) and width. */
val InkCream = Color(0xFFFFF3EA)
internal const val INK_WIDTH = 1.8f

/**
 * True when the phone's "Remove animations" is on (animator duration scale 0). Then nothing moves: presses, rises,
 * ink and the tab blob just show their end state, and the pet holds still.
 */
val LocalCalm = compositionLocalOf { false }

fun calmSetting(context: Context): Boolean =
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f

/** [calmSetting], read again whenever the screen comes back (the setting may have changed meanwhile). */
@Composable
fun rememberCalm(): Boolean {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var calm by remember { mutableStateOf(calmSetting(context)) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) calm = calmSetting(context) }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    return calm
}

/**
 * How far section [order] of a screen has risen into place: 0 → 1 (overshooting a little), starting [order] × 100 ms
 * after the screen appears. For things drawn on a canvas; [rise] does the same for a whole composable.
 */
@Composable
fun rememberRise(order: Int): Animatable<Float, *> {
    val calm = LocalCalm.current
    val shown = remember { Animatable(if (calm) 1f else 0f) }
    LaunchedEffect(Unit) {
        if (shown.value < 1f) {
            delay(order * RISE_STAGGER_MS)
            shown.animateTo(1f, tween(RISE_MS, easing = RiseEasing))
        }
    }
    return shown
}

/** Rises into place as section [order] of its screen: up from 34 dp below, fading in. It can be tapped all along. */
fun Modifier.rise(order: Int): Modifier = composed {
    val shown = rememberRise(order)
    graphicsLayer {
        val p = shown.value
        translationY = (1f - p) * RiseDistance.toPx()
        alpha = p.coerceIn(0f, 1f)
    }
}

/**
 * An item's ink, redrawn on each tap: every line draws itself in over 520 ms, each 70 ms after the one before. A new
 * tap starts it over. Read only while drawing, so a redraw costs no recomposition.
 */
@Stable
class Ink internal constructor(private val scope: CoroutineScope) {
    private val clock = Animatable(DONE)

    fun redraw() {
        scope.launch {
            clock.snapTo(0f)
            clock.animateTo(DONE, tween(DONE.toInt(), easing = LinearEasing))
        }
    }

    /** How much of line [index] shows: 0 → 1. */
    fun drawn(index: Int): Float {
        val t = (clock.value - index * INK_STAGGER_MS) / INK_LINE_MS
        return when {
            t >= 1f -> 1f
            t <= 0f -> 0f
            else -> InkEasing.transform(t)
        }
    }

    private companion object {
        /** Long enough for an item's last line (they have five at most) to finish. */
        const val DONE = INK_LINE_MS + INK_STAGGER_MS * 4
    }
}

@Composable
fun rememberInk(): Ink {
    val scope = rememberCoroutineScope()
    return remember { Ink(scope) }
}

/**
 * One ink line (an icon's strokes, or a shape's outline), measured once so it can be drawn part-way through every
 * frame without allocating. All its strokes together count as one line, drawn in order, as in the design.
 */
class InkLine(private val path: Path) {
    private val source = path.asAndroidPath()
    private val partial = Path()
    private val partialSource = partial.asAndroidPath()
    private val measure = android.graphics.PathMeasure()
    private val length: Float

    init {
        measure.setPath(source, false)
        var total = 0f
        do {
            total += measure.length
        } while (measure.nextContour())
        length = total
    }

    /** Draws the first [drawn] (0 → 1) of the line. */
    fun draw(scope: DrawScope, drawn: Float, color: Color, stroke: Stroke) {
        if (drawn >= 1f) {
            scope.drawPath(path, color, style = stroke)
            return
        }
        if (drawn <= 0f) return
        partialSource.rewind()
        measure.setPath(source, false)
        var left = length * drawn
        do {
            val piece = measure.length
            measure.getSegment(0f, min(piece, left), partialSource, true)
            left -= piece
        } while (left > 0f && measure.nextContour())
        scope.drawPath(partial, color, style = stroke)
    }

    companion object {
        fun of(svgPath: String) = InkLine(PathParser().parsePathString(svgPath).toPath())
    }
}

/** The closed shape through [points] ([Wobble.closed]), moved by ([dx], [dy]). */
internal fun wobblyPath(points: FloatArray, dx: Float = 0f, dy: Float = 0f): Path {
    val curve = Wobble.smoothClosed(points)
    return Path().apply {
        moveTo(points[0] + dx, points[1] + dy)
        for (i in curve.indices step 6) {
            cubicTo(curve[i] + dx, curve[i + 1] + dy, curve[i + 2] + dx, curve[i + 3] + dy, curve[i + 4] + dx, curve[i + 5] + dy)
        }
        close()
    }
}

/** The open line through [points] ([Wobble.line]), moved down by [dy]. */
internal fun wobblyLine(points: FloatArray, dy: Float): Path {
    val curve = Wobble.smoothOpen(points)
    return Path().apply {
        moveTo(points[0], points[1] + dy)
        for (i in curve.indices step 6) cubicTo(curve[i], curve[i + 1] + dy, curve[i + 2], curve[i + 3] + dy, curve[i + 4], curve[i + 5] + dy)
    }
}

/**
 * The design's hand-drawn button: a wobbly [fill] slightly off the wobbly [ink] outline, like a print a little out of
 * register. [radius] rounds the corners (half the height or more makes a pill or a circle); [seed] keeps each item's
 * wobble its own. The outline redraws with [ink] on a tap.
 */
fun Modifier.inkShape(fill: Color, inkColor: Color, ink: Ink?, radius: Dp, seed: Int): Modifier = drawWithCache {
    val r = radius.toPx()
    val step = 9.dp.toPx()
    val jitter = 1.1.dp.toPx()
    val off = 2.5.dp.toPx()
    val body = wobblyPath(Wobble.closed(size.width, size.height, r, step, jitter, seed), off, off)
    val outline = InkLine(wobblyPath(Wobble.closed(size.width, size.height, r, step, jitter, seed + 1)))
    val stroke = Stroke(width = INK_WIDTH.dp.toPx(), join = StrokeJoin.Round)
    onDrawBehind {
        drawPath(body, fill)
        outline.draw(this, ink?.drawn(0) ?: 1f, inkColor, stroke)
    }
}

/** The design's ink icons: 24-unit outlines drawn as strokes, from its tabs and buttons. */
object InkIcons {
    val Chat = arrayOf("M4 5.500c5-1 11-.8 16 0 .8 4 .6 7-.2 10.500-3 .6-6 .5-8.500.3L6.500 20c.3-1.400.2-2.600-.2-4L4 15.600c-.8-3.500-.7-7 0-10.100Z")
    val Heart = arrayOf("M12 20C5 15 3 11 4.500 7.500 6.500 4 10.500 5 12 9c1-4 6-5.500 7.800-2C21.500 11 18 15.500 12 20")
    val Paw = arrayOf(
        "M7.300 17c0-3 2.300-4.600 4.800-4.500 2.600 0 4.800 1.700 4.600 4.500-.2 3.300-9.400 3.500-9.400 0ZM4.500 9.800c1.500-.5 2.500 2.700.8 3-1.600.2-2.300-2.500-.8-3Z" +
            "M9 5c1.600-.3 2.300 3.200.6 3.500C8 8.700 7.400 5.300 9 5ZM14.800 5c1.700.2 1 3.700-.5 3.500-1.600-.2-1-3.700.5-3.500ZM19.500 9.600c1.500.6.700 3.300-.9 3-1.500-.3-.6-3.500.9-3Z",
    )
    val Pin = arrayOf("M12 21c-3.500-4-6.800-7.500-6.700-11.200C5.400 5.500 8.500 3 12.200 3.100c3.900.1 6.800 3 6.600 7C18.600 13.500 15.500 17 12 21ZM9.700 9.700c.3-2.800 4.600-2.700 4.700.1 0 3-4.900 3-4.700-.1Z")

    // Drawn in the same hand for the pet screen (her file isn't in yet): the menu's dots and the envelope.
    val More = arrayOf("M6.200 12.100l.5-.2M11.800 11.900l.5.1M17.300 12.100l.5-.1")
    val Mail = arrayOf("M3.800 6.600c5.400-.8 11-.7 16.400-.1.5 3.700.4 7.300-.1 10.900-5.300.7-10.800.6-16.200 0-.5-3.600-.6-7.200-.1-10.800Z", "M4.300 7.300c2.500 2.100 5.100 3.800 7.800 5.200 2.700-1.300 5.200-3.100 7.600-5.200")
}

/**
 * One of [InkIcons], [size] square, in [color]; its strokes redraw with [ink] after a tap, one after another, the
 * first as the item's line number [first] (1 when the item's outline is line 0). [width] is the stroke in icon units
 * (24 across).
 */
@Composable
fun InkIcon(icon: Array<String>, color: Color, ink: Ink?, modifier: Modifier = Modifier, size: Dp = 26.dp, width: Float = 2.1f, first: Int = 1) {
    Spacer(
        modifier.size(size).drawWithCache {
            val lines = icon.map { InkLine.of(it) }
            val unit = this.size.width / 24f
            val stroke = Stroke(width = width, cap = StrokeCap.Round, join = StrokeJoin.Round)
            onDrawBehind {
                scale(unit, unit, pivot = androidx.compose.ui.geometry.Offset.Zero) {
                    for (i in lines.indices) lines[i].draw(this, ink?.drawn(first + i) ?: 1f, color, stroke)
                }
            }
        },
    )
}
